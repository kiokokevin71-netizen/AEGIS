from __future__ import annotations

import asyncio
import sys
import threading
import time
from contextlib import asynccontextmanager
from typing import Dict, List, Optional

from fastapi import Depends, FastAPI, HTTPException, Query, status

from .config import BridgeSettings
from .database import BridgeDatabase
from .mt5_adapter import SUPPORTED_INITIAL_SYMBOLS, MT5Gateway, RealMetaTrader5Gateway
from .risk_and_signals import SignalScanner, validate_order_safety, verify_broker_and_server
from .schemas import (
    AccountResponse,
    BridgeOperatingState,
    CandleItem,
    ControlResponse,
    ControlStartRequest,
    ControlStopRequest,
    DiagnosticsResponse,
    HealthResponse,
    HistoryDealItem,
    OrderExecuteRequest,
    OrderExecuteResponse,
    OrderItem,
    OrderValidationRequest,
    OrderValidationResponse,
    PositionActionResponse,
    PositionCloseRequest,
    PositionItem,
    PositionModifyRequest,
    QuoteResponse,
    SignalItem,
    SymbolSpecResponse,
)
from .security import configure_logging, verify_bearer_token

DEMO_AUTH_PHRASE = "AUTHORIZE_DEMO_EXECUTION"


class BridgeRuntime:
    def __init__(self, settings: BridgeSettings, gateway: MT5Gateway, db: BridgeDatabase) -> None:
        self.settings = settings
        self.gateway = gateway
        self.db = db
        self.scanner = SignalScanner(settings)
        self.started_at = time.time()
        # Safety: Execution is ALWAYS disabled at startup/restart
        self.execution_enabled: bool = False
        self.scanning_enabled: bool = settings.scanning_enabled_default
        self.last_execution_error: Optional[str] = None
        self.recent_orders: Dict[str, float] = {}
        self._exec_lock = threading.Lock()
        self._resolved_symbols: Dict[str, str] = {}

    def compute_state(
        self,
        connected: bool,
        initializing: bool = False,
        broker_ok: bool = False,
        server_ok: bool = False,
        demo_ok: bool = False,
    ) -> BridgeOperatingState:
        if initializing:
            return BridgeOperatingState.CONNECTING
        if not connected:
            return BridgeOperatingState.DISCONNECTED
        if self.last_execution_error:
            return BridgeOperatingState.EXECUTION_ERROR
        if self.execution_enabled and broker_ok and server_ok and demo_ok:
            return BridgeOperatingState.DEMO_EXECUTION_ENABLED
        if self.scanning_enabled:
            return BridgeOperatingState.SCANNING
        if not self.execution_enabled:
            return BridgeOperatingState.EXECUTION_DISABLED
        return BridgeOperatingState.CONNECTED

    def scan_once(self) -> List[SignalItem]:
        new_signals: List[SignalItem] = []
        term = self.gateway.ensure_connected()
        if not term.connected:
            return new_signals
        now = int(time.time())
        for sym in SUPPORTED_INITIAL_SYMBOLS:
            quote = self.gateway.get_quote(sym)
            if quote is None:
                continue
            self._resolved_symbols[sym] = quote.broker_symbol
            candles = self.gateway.get_candles(quote.broker_symbol, "M1", 120)
            sig = self.scanner.scan_symbol(quote, candles, timeframe="M1", now_epoch=now)
            if sig is not None:
                self.db.save_signal(sig.model_dump())
                new_signals.append(sig)
        return new_signals


def create_app(
    settings: Optional[BridgeSettings] = None,
    gateway: Optional[MT5Gateway] = None,
    db: Optional[BridgeDatabase] = None,
) -> FastAPI:
    cfg = settings or BridgeSettings.from_env()
    logger = configure_logging(cfg.log_level)
    gw = gateway or RealMetaTrader5Gateway(cfg)
    database = db or BridgeDatabase(cfg.db_path)
    runtime = BridgeRuntime(cfg, gw, database)

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        logger.info(
            "Starting AEGIS Windows Bridge on %s:%s | operating_mode=%s | execution_enabled=%s | expected_broker=%s",
            cfg.host,
            cfg.port,
            cfg.operating_mode,
            runtime.execution_enabled,
            cfg.expected_broker,
        )
        term = gw.ensure_connected()
        database.log_connection_event(
            "BRIDGE_STARTUP",
            "INFO" if term.connected else "WARNING",
            f"Terminal connected={term.connected}, execution_enabled=False, last_error={term.last_error}",
        )

        stop_event = asyncio.Event()

        async def background_loop() -> None:
            while not stop_event.is_set():
                try:
                    t = gw.ensure_connected()
                    if not t.connected and runtime.execution_enabled:
                        # Reconnection safety: disable execution automatically on terminal disconnect
                        runtime.execution_enabled = False
                        database.log_connection_event(
                            "EXECUTION_AUTO_DISABLED",
                            "WARNING",
                            "MT5 connection lost; execution automatically disabled for safety.",
                        )
                    if t.connected and runtime.scanning_enabled:
                        runtime.scan_once()
                except Exception as exc:
                    logger.exception("Background monitor error: %s", exc)
                try:
                    await asyncio.wait_for(stop_event.wait(), timeout=cfg.scan_interval_sec)
                except asyncio.TimeoutError:
                    pass

        bg_task = asyncio.create_task(background_loop())
        try:
            yield
        finally:
            stop_event.set()
            bg_task.cancel()
            gw.shutdown()
            database.close()

    app = FastAPI(
        title="AEGIS Windows MetaTrader 5 Execution Bridge",
        version="1.0.0",
        lifespan=lifespan,
    )
    app.state.bridge_token = cfg.bridge_token
    app.state.runtime = runtime
    app.state.logger = logger

    def _account_and_verification():
        term = runtime.gateway.ensure_connected()
        if not term.connected:
            return term, None, False, False, False, [term.last_error or "MT5 terminal unavailable"]
        acc = runtime.gateway.get_account()
        if acc is None:
            return term, None, False, False, False, [term.last_error or "Unable to read MT5 account"]
        b_ok, s_ok, d_ok, reasons = verify_broker_and_server(acc, runtime.settings)
        return term, acc, b_ok, s_ok, d_ok, reasons

    @app.get("/health", response_model=HealthResponse)
    async def get_health() -> HealthResponse:
        term, acc, b_ok, s_ok, d_ok, _ = await asyncio.wait_for(
            asyncio.to_thread(_account_and_verification),
            timeout=runtime.settings.order_timeout_sec,
        )
        verified = bool(acc is not None and b_ok and s_ok and d_ok)
        state_label = runtime.compute_state(term.connected, False, b_ok, s_ok, d_ok)
        return HealthResponse(
            status="ok" if term.connected else "degraded",
            mt5_connected=term.connected,
            terminal_initialized=term.initialized,
            account_verified=verified,
            broker_verified=b_ok,
            server_verified=s_ok,
            is_demo_account=d_ok,
            operating_mode=runtime.settings.operating_mode,
            scanning_enabled=runtime.scanning_enabled,
            execution_enabled=runtime.execution_enabled,
            state_label=state_label,
            last_error=term.last_error,
            timestamp_epoch=int(time.time()),
        )

    @app.get("/diagnostics", response_model=DiagnosticsResponse, dependencies=[Depends(verify_bearer_token)])
    async def get_diagnostics() -> DiagnosticsResponse:
        term, acc, b_ok, s_ok, d_ok, reasons = await asyncio.wait_for(
            asyncio.to_thread(_account_and_verification),
            timeout=runtime.settings.order_timeout_sec,
        )
        return DiagnosticsResponse(
            mt5_connected=term.connected,
            terminal_initialized=term.initialized,
            terminal_name=term.name,
            terminal_build=term.build,
            terminal_trade_allowed=term.trade_allowed,
            python_version=sys.version.split()[0],
            operating_mode=runtime.settings.operating_mode,
            expected_broker=runtime.settings.expected_broker,
            actual_broker=acc.company if acc else None,
            configured_server=runtime.settings.mt5_server or None,
            actual_server=acc.server if acc else None,
            account_login=acc.login if acc else None,
            account_type=acc.trade_mode if acc else None,
            broker_verified=b_ok,
            server_verified=s_ok,
            demo_verified=d_ok,
            scanning_enabled=runtime.scanning_enabled,
            execution_enabled=runtime.execution_enabled,
            resolved_symbols=dict(runtime._resolved_symbols),
            uptime_sec=round(time.time() - runtime.started_at, 2),
            last_error=term.last_error or (reasons[0] if reasons else None),
        )

    @app.get("/account", response_model=AccountResponse, dependencies=[Depends(verify_bearer_token)])
    async def get_account() -> AccountResponse:
        term, acc, b_ok, s_ok, d_ok, _ = await asyncio.wait_for(
            asyncio.to_thread(_account_and_verification),
            timeout=runtime.settings.order_timeout_sec,
        )
        if not term.connected or acc is None:
            raise HTTPException(
                status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
                detail=term.last_error or "MT5 terminal is unavailable or disconnected.",
            )
        state_label = runtime.compute_state(True, False, b_ok, s_ok, d_ok)
        return AccountResponse(
            connected=True,
            login=acc.login,
            broker_company=acc.company,
            server=acc.server,
            currency=acc.currency,
            balance=acc.balance,
            equity=acc.equity,
            margin=acc.margin,
            free_margin=acc.free_margin,
            margin_level=acc.margin_level,
            leverage=acc.leverage,
            trade_allowed=acc.trade_allowed,
            expert_allowed=acc.expert_allowed,
            trade_mode=acc.trade_mode,
            is_demo=d_ok,
            broker_verified=b_ok,
            server_verified=s_ok,
            operating_mode=runtime.settings.operating_mode,
            execution_enabled=runtime.execution_enabled,
            scanning_enabled=runtime.scanning_enabled,
            state_label=state_label,
            synced_epoch=int(time.time()),
        )

    @app.get("/symbols", response_model=List[SymbolSpecResponse], dependencies=[Depends(verify_bearer_token)])
    async def get_symbols() -> List[SymbolSpecResponse]:
        specs = await asyncio.wait_for(
            asyncio.to_thread(runtime.gateway.list_available_symbols),
            timeout=runtime.settings.order_timeout_sec,
        )
        if not specs:
            term = runtime.gateway.ensure_connected()
            if not term.connected:
                raise HTTPException(status_code=503, detail=term.last_error or "MT5 disconnected")
        for s in specs:
            runtime._resolved_symbols[s.requested_symbol] = s.broker_symbol
        return [
            SymbolSpecResponse(
                requested_symbol=s.requested_symbol,
                broker_symbol=s.broker_symbol,
                available=s.available,
                digits=s.digits,
                point=s.point,
                spread_points=s.spread_points,
                contract_size=s.contract_size,
                volume_min=s.volume_min,
                volume_max=s.volume_max,
                volume_step=s.volume_step,
                tick_size=s.tick_size,
                tick_value=s.tick_value,
                stops_level=s.stops_level,
                trade_mode=s.trade_mode,
                session_open=s.session_open,
            )
            for s in specs
        ]

    @app.get("/quotes/{symbol}", response_model=QuoteResponse, dependencies=[Depends(verify_bearer_token)])
    async def get_quote(symbol: str) -> QuoteResponse:
        def _fetch():
            term = runtime.gateway.ensure_connected()
            if not term.connected:
                raise HTTPException(status_code=503, detail=term.last_error or "MT5 disconnected")
            q = runtime.gateway.get_quote(symbol)
            if q is None:
                raise HTTPException(status_code=404, detail=f"Symbol '{symbol}' unavailable on MT5.")
            runtime._resolved_symbols[q.requested_symbol] = q.broker_symbol
            m1 = runtime.gateway.get_candles(q.broker_symbol, "M1", 150)
            m5 = runtime.gateway.get_candles(q.broker_symbol, "M5", 100)
            m15 = runtime.gateway.get_candles(q.broker_symbol, "M15", 80)
            return q, m1, m5, m15

        q, m1, m5, m15 = await asyncio.wait_for(asyncio.to_thread(_fetch), timeout=runtime.settings.order_timeout_sec)
        now = int(time.time())
        return QuoteResponse(
            requested_symbol=q.requested_symbol,
            broker_symbol=q.broker_symbol,
            bid=q.bid,
            ask=q.ask,
            spread_points=q.spread_points,
            digits=q.digits,
            tick_epoch=q.tick_epoch,
            quote_age_sec=max(0, now - q.tick_epoch),
            spec=SymbolSpecResponse(
                requested_symbol=q.spec.requested_symbol,
                broker_symbol=q.spec.broker_symbol,
                available=q.spec.available,
                digits=q.spec.digits,
                point=q.spec.point,
                spread_points=q.spec.spread_points,
                contract_size=q.spec.contract_size,
                volume_min=q.spec.volume_min,
                volume_max=q.spec.volume_max,
                volume_step=q.spec.volume_step,
                tick_size=q.spec.tick_size,
                tick_value=q.spec.tick_value,
                stops_level=q.spec.stops_level,
                trade_mode=q.spec.trade_mode,
                session_open=q.spec.session_open,
            ),
            candles_m1=[CandleItem(**c.__dict__) for c in m1],
            candles_m5=[CandleItem(**c.__dict__) for c in m5],
            candles_m15=[CandleItem(**c.__dict__) for c in m15],
        )

    @app.get("/positions", response_model=List[PositionItem], dependencies=[Depends(verify_bearer_token)])
    async def get_positions() -> List[PositionItem]:
        rows = await asyncio.wait_for(
            asyncio.to_thread(runtime.gateway.get_positions),
            timeout=runtime.settings.order_timeout_sec,
        )
        return [PositionItem(**p.__dict__) for p in rows]

    @app.get("/orders", response_model=List[OrderItem], dependencies=[Depends(verify_bearer_token)])
    async def get_orders() -> List[OrderItem]:
        rows = await asyncio.wait_for(
            asyncio.to_thread(runtime.gateway.get_pending_orders),
            timeout=runtime.settings.order_timeout_sec,
        )
        return [OrderItem(**o.__dict__) for o in rows]

    @app.get("/history", response_model=List[HistoryDealItem], dependencies=[Depends(verify_bearer_token)])
    async def get_history(days: int = Query(default=7, ge=1, le=90)) -> List[HistoryDealItem]:
        rows = await asyncio.wait_for(
            asyncio.to_thread(runtime.gateway.get_history_deals, days),
            timeout=runtime.settings.order_timeout_sec,
        )
        return [HistoryDealItem(**d.__dict__) for d in rows]

    @app.get("/signals", response_model=List[SignalItem], dependencies=[Depends(verify_bearer_token)])
    async def get_signals(scan_now: bool = Query(default=True)) -> List[SignalItem]:
        if scan_now and runtime.scanning_enabled:
            await asyncio.wait_for(
                asyncio.to_thread(runtime.scan_once),
                timeout=runtime.settings.order_timeout_sec,
            )
        rows = runtime.db.get_recent_signals(limit=25)
        return [SignalItem(**r) for r in rows]

    @app.post("/orders/validate", response_model=OrderValidationResponse, dependencies=[Depends(verify_bearer_token)])
    async def validate_order(req: OrderValidationRequest) -> OrderValidationResponse:
        def _val():
            term = runtime.gateway.ensure_connected()
            if not term.connected:
                return OrderValidationResponse(
                    valid=False,
                    reasons=[term.last_error or "MT5 terminal unavailable"],
                    execution_enabled=runtime.execution_enabled,
                )
            acc = runtime.gateway.get_account()
            q = runtime.gateway.get_quote(req.symbol)
            pos = runtime.gateway.get_positions()
            return validate_order_safety(
                req=req,
                account=acc,
                quote=q,
                positions=pos,
                settings=runtime.settings,
                execution_enabled=runtime.execution_enabled,
                recent_orders=runtime.recent_orders,
                require_execution_enabled=False,
            )

        return await asyncio.wait_for(asyncio.to_thread(_val), timeout=runtime.settings.order_timeout_sec)

    @app.post("/orders/execute", response_model=OrderExecuteResponse, dependencies=[Depends(verify_bearer_token)])
    async def execute_order(req: OrderExecuteRequest) -> OrderExecuteResponse:
        def _exec():
            with runtime._exec_lock:
                term = runtime.gateway.ensure_connected()
                if not term.connected:
                    raise HTTPException(status_code=503, detail=term.last_error or "MT5 terminal unavailable")
                acc = runtime.gateway.get_account()
                q = runtime.gateway.get_quote(req.symbol)
                pos = runtime.gateway.get_positions()
                validation = validate_order_safety(
                    req=req,
                    account=acc,
                    quote=q,
                    positions=pos,
                    settings=runtime.settings,
                    execution_enabled=runtime.execution_enabled,
                    recent_orders=runtime.recent_orders,
                    require_execution_enabled=True,
                )
                if not validation.valid or q is None or validation.estimated_entry is None:
                    msg = "; ".join(validation.reasons)
                    runtime.last_execution_error = msg
                    runtime.db.log_execution_audit(
                        symbol=req.symbol,
                        direction=req.direction,
                        volume=req.volume,
                        requested_sl=req.stop_loss,
                        requested_tp=req.take_profit,
                        executed=False,
                        retcode=400,
                        ticket=None,
                        filled_price=None,
                        message=msg,
                    )
                    raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=msg)

                res = runtime.gateway.send_market_order(
                    broker_symbol=q.broker_symbol,
                    direction=req.direction,
                    volume=req.volume,
                    price=validation.estimated_entry,
                    sl=req.stop_loss,
                    tp=req.take_profit,
                    comment=req.comment,
                )
                now_ts = int(time.time())
                if res.executed:
                    runtime.last_execution_error = None
                    runtime.recent_orders[f"{q.broker_symbol}:{req.direction}"] = float(now_ts)
                else:
                    runtime.last_execution_error = f"{res.retcode_label}: {res.comment}"

                runtime.db.log_execution_audit(
                    symbol=q.broker_symbol,
                    direction=req.direction,
                    volume=req.volume,
                    requested_sl=req.stop_loss,
                    requested_tp=req.take_profit,
                    executed=res.executed,
                    retcode=res.retcode,
                    ticket=res.ticket,
                    filled_price=res.filled_price,
                    message=res.comment,
                )
                if not res.executed:
                    raise HTTPException(
                        status_code=status.HTTP_502_BAD_GATEWAY,
                        detail=f"MT5 execution rejected ({res.retcode_label}): {res.comment}",
                    )
                return OrderExecuteResponse(
                    executed=True,
                    retcode=res.retcode,
                    retcode_label=res.retcode_label,
                    ticket=res.ticket,
                    deal=res.deal,
                    broker_symbol=q.broker_symbol,
                    direction=req.direction,
                    volume=req.volume,
                    filled_price=res.filled_price,
                    stop_loss=req.stop_loss,
                    take_profit=req.take_profit,
                    comment=res.comment,
                    timestamp_epoch=now_ts,
                )

        return await asyncio.wait_for(asyncio.to_thread(_exec), timeout=runtime.settings.order_timeout_sec)

    @app.post("/positions/close", response_model=PositionActionResponse, dependencies=[Depends(verify_bearer_token)])
    async def close_position(req: PositionCloseRequest) -> PositionActionResponse:
        def _close():
            res = runtime.gateway.close_position(req.ticket, req.comment)
            if not res.executed:
                raise HTTPException(status_code=400, detail=f"{res.retcode_label}: {res.comment}")
            return PositionActionResponse(
                success=True,
                ticket=req.ticket,
                retcode=res.retcode,
                message=res.comment or "Position closed",
                timestamp_epoch=int(time.time()),
            )

        return await asyncio.wait_for(asyncio.to_thread(_close), timeout=runtime.settings.order_timeout_sec)

    @app.post("/positions/modify", response_model=PositionActionResponse, dependencies=[Depends(verify_bearer_token)])
    async def modify_position(req: PositionModifyRequest) -> PositionActionResponse:
        def _mod():
            res = runtime.gateway.modify_position(req.ticket, req.sl, req.tp)
            if not res.executed:
                raise HTTPException(status_code=400, detail=f"{res.retcode_label}: {res.comment}")
            return PositionActionResponse(
                success=True,
                ticket=req.ticket,
                retcode=res.retcode,
                message=res.comment or "Position modified",
                timestamp_epoch=int(time.time()),
            )

        return await asyncio.wait_for(asyncio.to_thread(_mod), timeout=runtime.settings.order_timeout_sec)

    @app.post("/control/start", response_model=ControlResponse, dependencies=[Depends(verify_bearer_token)])
    async def control_start(req: ControlStartRequest) -> ControlResponse:
        term, acc, b_ok, s_ok, d_ok, reasons = await asyncio.wait_for(
            asyncio.to_thread(_account_and_verification),
            timeout=runtime.settings.order_timeout_sec,
        )
        if not term.connected or acc is None:
            raise HTTPException(status_code=503, detail=term.last_error or "MT5 terminal unavailable")

        if req.start_scanning:
            runtime.scanning_enabled = True
            runtime.db.log_connection_event("SCANNER_STARTED", "INFO", "Signal scanner started by remote control.")

        if req.authorize_demo_execution:
            if req.confirmation_phrase != DEMO_AUTH_PHRASE:
                raise HTTPException(
                    status_code=status.HTTP_400_BAD_REQUEST,
                    detail=f"Explicit demo authorization phrase required: '{DEMO_AUTH_PHRASE}'.",
                )
            if not (b_ok and s_ok and d_ok):
                runtime.execution_enabled = False
                raise HTTPException(
                    status_code=status.HTTP_403_FORBIDDEN,
                    detail="Cannot enable execution: " + "; ".join(reasons),
                )
            runtime.execution_enabled = True
            runtime.last_execution_error = None
            runtime.db.log_connection_event(
                "DEMO_EXECUTION_AUTHORIZED",
                "WARNING",
                f"DEMO_ONLY execution explicitly authorized for {acc.company} ({acc.server}) #{acc.login}.",
            )

        state_label = runtime.compute_state(True, False, b_ok, s_ok, d_ok)
        return ControlResponse(
            scanning_enabled=runtime.scanning_enabled,
            execution_enabled=runtime.execution_enabled,
            operating_mode=runtime.settings.operating_mode,
            state_label=state_label,
            message="Scanning / control state updated.",
            timestamp_epoch=int(time.time()),
        )

    @app.post("/control/stop", response_model=ControlResponse, dependencies=[Depends(verify_bearer_token)])
    async def control_stop(req: ControlStopRequest) -> ControlResponse:
        if req.stop_scanning:
            runtime.scanning_enabled = False
        if req.disable_execution:
            runtime.execution_enabled = False
            runtime.last_execution_error = None
        runtime.db.log_connection_event(
            "CONTROL_STOP",
            "WARNING",
            f"scanning_enabled={runtime.scanning_enabled}, execution_enabled={runtime.execution_enabled}",
        )
        term, acc, b_ok, s_ok, d_ok, _ = await asyncio.wait_for(
            asyncio.to_thread(_account_and_verification),
            timeout=runtime.settings.order_timeout_sec,
        )
        state_label = runtime.compute_state(term.connected, False, b_ok, s_ok, d_ok)
        return ControlResponse(
            scanning_enabled=runtime.scanning_enabled,
            execution_enabled=runtime.execution_enabled,
            operating_mode=runtime.settings.operating_mode,
            state_label=state_label,
            message="Emergency stop / disable applied.",
            timestamp_epoch=int(time.time()),
        )

    return app


app = create_app()
