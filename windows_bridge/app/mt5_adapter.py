from __future__ import annotations

import logging
import threading
import time
from dataclasses import dataclass
from typing import Any, Dict, List, Optional, Protocol

from .config import BridgeSettings

logger = logging.getLogger("aegis.bridge.mt5")

SUPPORTED_INITIAL_SYMBOLS = ("XAUUSD", "EURUSD", "GBPUSD", "BTCUSD")

# MT5 return codes whose fill state is uncertain and must be reconciled against terminal state.
AMBIGUOUS_RETCODES = {
    -1,
    10008,  # TRADE_RETCODE_PLACED
    10012,  # TRADE_RETCODE_TIMEOUT
    10031,  # TRADE_RETCODE_CONNECTION
}


@dataclass
class TerminalSnapshot:
    initialized: bool
    connected: bool
    name: Optional[str] = None
    build: Optional[int] = None
    trade_allowed: bool = False
    last_error: Optional[str] = None


@dataclass
class AccountSnapshot:
    login: int
    company: str
    server: str
    currency: str
    balance: float
    equity: float
    margin: float
    free_margin: float
    margin_level: float
    leverage: int
    trade_allowed: bool
    expert_allowed: bool
    trade_mode: str  # "DEMO", "REAL", "CONTEST"


@dataclass
class SymbolSpecSnapshot:
    requested_symbol: str
    broker_symbol: str
    available: bool
    digits: int
    point: float
    spread_points: float
    contract_size: float
    volume_min: float
    volume_max: float
    volume_step: float
    tick_size: float
    tick_value: float
    stops_level: int
    trade_mode: str
    session_open: bool
    filling_mode: int = 0


@dataclass
class QuoteSnapshot:
    requested_symbol: str
    broker_symbol: str
    bid: float
    ask: float
    spread_points: float
    digits: int
    tick_epoch: int
    spec: SymbolSpecSnapshot


@dataclass
class CandleSnapshot:
    time: int
    open: float
    high: float
    low: float
    close: float
    tick_volume: int = 0


@dataclass
class PositionSnapshot:
    ticket: int
    symbol: str
    direction: str
    volume: float
    entry_price: float
    current_price: float
    sl: Optional[float]
    tp: Optional[float]
    profit: float
    swap: float
    open_time: int
    magic: int
    comment: str


@dataclass
class OrderSnapshot:
    ticket: int
    symbol: str
    order_type: str
    volume: float
    price_open: float
    sl: Optional[float]
    tp: Optional[float]
    setup_time: int
    comment: str


@dataclass
class DealSnapshot:
    deal_id: int
    order_id: int
    symbol: str
    direction: str
    volume: float
    entry_price: float
    exit_price: float
    profit: float
    commission: float
    swap: float
    close_time: int
    comment: str


@dataclass
class ExecutionResult:
    executed: bool
    retcode: int
    retcode_label: str
    ticket: Optional[int]
    deal: Optional[int]
    filled_price: Optional[float]
    comment: str
    ambiguous: bool = False


class MT5Gateway(Protocol):
    def ensure_connected(self) -> TerminalSnapshot: ...
    def shutdown(self) -> None: ...
    def get_account(self) -> Optional[AccountSnapshot]: ...
    def resolve_symbol(self, requested_symbol: str) -> Optional[str]: ...
    def list_available_symbols(self) -> List[SymbolSpecSnapshot]: ...
    def get_quote(self, requested_symbol: str) -> Optional[QuoteSnapshot]: ...
    def get_candles(self, broker_symbol: str, timeframe: str, count: int) -> List[CandleSnapshot]: ...
    def get_positions(self) -> List[PositionSnapshot]: ...
    def get_pending_orders(self) -> List[OrderSnapshot]: ...
    def get_history_deals(self, days: int = 7) -> List[DealSnapshot]: ...
    def send_market_order(
        self,
        broker_symbol: str,
        direction: str,
        volume: float,
        price: float,
        sl: Optional[float],
        tp: Optional[float],
        comment: str,
    ) -> ExecutionResult: ...
    def close_position(self, ticket: int, comment: str) -> ExecutionResult: ...
    def modify_position(self, ticket: int, sl: Optional[float], tp: Optional[float]) -> ExecutionResult: ...


class RealMetaTrader5Gateway:
    """Thread-safe MetaTrader 5 desktop terminal integration (Windows host)."""

    def __init__(self, settings: BridgeSettings) -> None:
        self._settings = settings
        self._mt5: Any = None
        self._initialized: bool = False
        self._resolved_cache: Dict[str, str] = {}
        self._last_error: Optional[str] = None
        self._ipc_lock = threading.RLock()

    def _import_mt5(self) -> Any:
        if self._mt5 is None:
            try:
                import MetaTrader5 as mt5  # type: ignore
                self._mt5 = mt5
            except ImportError as exc:
                self._last_error = (
                    "MetaTrader5 Python package is unavailable. Install on Windows Python 3.11+: "
                    "pip install MetaTrader5"
                )
                raise RuntimeError(self._last_error) from exc
        return self._mt5

    def ensure_connected(self) -> TerminalSnapshot:
        with self._ipc_lock:
            try:
                mt5 = self._import_mt5()
            except RuntimeError as exc:
                return TerminalSnapshot(initialized=False, connected=False, last_error=str(exc))

            if not self._initialized:
                kwargs: Dict[str, Any] = {}
                if self._settings.mt5_path:
                    kwargs["path"] = self._settings.mt5_path
                if self._settings.mt5_login is not None and self._settings.mt5_password:
                    kwargs["login"] = self._settings.mt5_login
                    kwargs["password"] = self._settings.mt5_password
                    if self._settings.mt5_server:
                        kwargs["server"] = self._settings.mt5_server

                ok = mt5.initialize(**kwargs) if kwargs else mt5.initialize()
                if not ok:
                    err = mt5.last_error()
                    self._last_error = f"MT5 initialize failed: {err}"
                    return TerminalSnapshot(initialized=False, connected=False, last_error=self._last_error)
                self._initialized = True

            term = mt5.terminal_info()
            if term is None:
                self._initialized = False
                err = mt5.last_error()
                self._last_error = f"MT5 terminal_info unavailable: {err}"
                return TerminalSnapshot(initialized=False, connected=False, last_error=self._last_error)

            if not bool(getattr(term, "connected", False)):
                self._last_error = "MT5 terminal is open but disconnected from broker trade server."
                return TerminalSnapshot(
                    initialized=True,
                    connected=False,
                    name=getattr(term, "name", None),
                    build=getattr(term, "build", None),
                    trade_allowed=bool(getattr(term, "trade_allowed", False)),
                    last_error=self._last_error,
                )

            if self._settings.mt5_login is not None and self._settings.mt5_password:
                acc = mt5.account_info()
                if acc is None or int(getattr(acc, "login", 0)) != self._settings.mt5_login:
                    login_kwargs: Dict[str, Any] = {
                        "login": self._settings.mt5_login,
                        "password": self._settings.mt5_password,
                    }
                    if self._settings.mt5_server:
                        login_kwargs["server"] = self._settings.mt5_server
                    if not mt5.login(**login_kwargs):
                        err = mt5.last_error()
                        self._last_error = f"MT5 login failed: {err}"
                        return TerminalSnapshot(
                            initialized=True,
                            connected=False,
                            name=getattr(term, "name", None),
                            build=getattr(term, "build", None),
                            last_error=self._last_error,
                        )

            self._last_error = None
            return TerminalSnapshot(
                initialized=True,
                connected=True,
                name=getattr(term, "name", None),
                build=getattr(term, "build", None),
                trade_allowed=bool(getattr(term, "trade_allowed", False)),
                last_error=None,
            )

    def shutdown(self) -> None:
        with self._ipc_lock:
            if self._mt5 is not None and self._initialized:
                try:
                    self._mt5.shutdown()
                except Exception:
                    pass
            self._initialized = False

    def get_account(self) -> Optional[AccountSnapshot]:
        with self._ipc_lock:
            term = self.ensure_connected()
            if not term.connected:
                return None
            mt5 = self._mt5
            acc = mt5.account_info()
            if acc is None:
                self._last_error = f"MT5 account_info failed: {mt5.last_error()}"
                return None

            mode_code = int(getattr(acc, "trade_mode", 0))
            if mode_code == getattr(mt5, "ACCOUNT_TRADE_MODE_DEMO", 0):
                mode_str = "DEMO"
            elif mode_code == getattr(mt5, "ACCOUNT_TRADE_MODE_CONTEST", 1):
                mode_str = "CONTEST"
            else:
                mode_str = "REAL"

            return AccountSnapshot(
                login=int(getattr(acc, "login", 0)),
                company=str(getattr(acc, "company", "")),
                server=str(getattr(acc, "server", "")),
                currency=str(getattr(acc, "currency", "USD") or "USD"),
                balance=float(getattr(acc, "balance", 0.0)),
                equity=float(getattr(acc, "equity", 0.0)),
                margin=float(getattr(acc, "margin", 0.0)),
                free_margin=float(getattr(acc, "margin_free", 0.0)),
                margin_level=float(getattr(acc, "margin_level", 0.0)),
                leverage=int(getattr(acc, "leverage", 0)),
                trade_allowed=bool(getattr(acc, "trade_allowed", False)),
                expert_allowed=bool(getattr(acc, "trade_expert", False)),
                trade_mode=mode_str,
            )

    def resolve_symbol(self, requested_symbol: str) -> Optional[str]:
        with self._ipc_lock:
            term = self.ensure_connected()
            if not term.connected:
                return None
            mt5 = self._mt5
            req = requested_symbol.upper().strip()

            mapped = self._settings.symbol_map.get(req)
            if mapped:
                info = mt5.symbol_info(mapped)
                if info is not None:
                    mt5.symbol_select(mapped, True)
                    self._resolved_cache[req] = mapped
                    return mapped

            if req in self._resolved_cache:
                cached = self._resolved_cache[req]
                if mt5.symbol_info(cached) is not None:
                    mt5.symbol_select(cached, True)
                    return cached

            direct = mt5.symbol_info(req)
            if direct is not None:
                mt5.symbol_select(req, True)
                self._resolved_cache[req] = direct.name
                return str(direct.name)

            all_symbols = mt5.symbols_get() or []
            req_clean = req.replace("/", "").replace("_", "")
            candidates: List[str] = []
            for s in all_symbols:
                name = str(getattr(s, "name", ""))
                clean = name.upper().replace("/", "").replace("_", "")
                if clean == req_clean or clean.startswith(req_clean):
                    candidates.append(name)
            if not candidates and req_clean == "XAUUSD":
                for s in all_symbols:
                    name = str(getattr(s, "name", ""))
                    if "XAU" in name.upper() and "USD" in name.upper():
                        candidates.append(name)
            if candidates:
                chosen = sorted(candidates, key=len)[0]
                mt5.symbol_select(chosen, True)
                self._resolved_cache[req] = chosen
                return chosen

            return None

    def _build_symbol_spec(self, requested: str, broker_symbol: str) -> Optional[SymbolSpecSnapshot]:
        mt5 = self._mt5
        info = mt5.symbol_info(broker_symbol)
        if info is None:
            return None
        tick = mt5.symbol_info_tick(broker_symbol)
        point = float(getattr(info, "point", 0.01) or 0.01)
        bid = float(getattr(tick, "bid", 0.0)) if tick else 0.0
        ask = float(getattr(tick, "ask", 0.0)) if tick else 0.0
        spread_pts = ((ask - bid) / point) if (tick and point > 0 and ask >= bid > 0) else float(getattr(info, "spread", 0))
        trade_mode_val = int(getattr(info, "trade_mode", 0))
        tradable = trade_mode_val != getattr(mt5, "SYMBOL_TRADE_MODE_DISABLED", 0)
        tick_time = int(getattr(tick, "time", 0)) if tick else 0
        session_open = tradable and (tick is not None) and (time.time() - tick_time <= 300 or tick_time == 0)

        return SymbolSpecSnapshot(
            requested_symbol=requested,
            broker_symbol=broker_symbol,
            available=True,
            digits=int(getattr(info, "digits", 2)),
            point=point,
            spread_points=round(spread_pts, 2),
            contract_size=float(getattr(info, "trade_contract_size", 1.0)),
            volume_min=float(getattr(info, "volume_min", 0.01)),
            volume_max=float(getattr(info, "volume_max", 100.0)),
            volume_step=float(getattr(info, "volume_step", 0.01)),
            tick_size=float(getattr(info, "trade_tick_size", point)),
            tick_value=float(getattr(info, "trade_tick_value", 1.0)),
            stops_level=int(getattr(info, "trade_stops_level", 0)),
            trade_mode="FULL" if tradable else "DISABLED",
            session_open=session_open,
            filling_mode=int(getattr(info, "filling_mode", 0)),
        )

    def list_available_symbols(self) -> List[SymbolSpecSnapshot]:
        with self._ipc_lock:
            term = self.ensure_connected()
            if not term.connected:
                return []
            specs: List[SymbolSpecSnapshot] = []
            for sym in SUPPORTED_INITIAL_SYMBOLS:
                resolved = self.resolve_symbol(sym)
                if resolved:
                    spec = self._build_symbol_spec(sym, resolved)
                    if spec:
                        specs.append(spec)
            return specs

    def get_quote(self, requested_symbol: str) -> Optional[QuoteSnapshot]:
        with self._ipc_lock:
            resolved = self.resolve_symbol(requested_symbol)
            if not resolved:
                return None
            mt5 = self._mt5
            tick = mt5.symbol_info_tick(resolved)
            spec = self._build_symbol_spec(requested_symbol.upper(), resolved)
            if tick is None or spec is None:
                return None
            bid = float(getattr(tick, "bid", 0.0))
            ask = float(getattr(tick, "ask", 0.0))
            if bid <= 0.0 or ask <= 0.0:
                return None
            spread_pts = (ask - bid) / spec.point if spec.point > 0 else 0.0
            return QuoteSnapshot(
                requested_symbol=requested_symbol.upper(),
                broker_symbol=resolved,
                bid=bid,
                ask=ask,
                spread_points=round(spread_pts, 2),
                digits=spec.digits,
                tick_epoch=int(getattr(tick, "time", int(time.time()))),
                spec=spec,
            )

    def get_candles(self, broker_symbol: str, timeframe: str, count: int) -> List[CandleSnapshot]:
        with self._ipc_lock:
            term = self.ensure_connected()
            if not term.connected:
                return []
            mt5 = self._mt5
            tf_map = {
                "M1": getattr(mt5, "TIMEFRAME_M1", 1),
                "M5": getattr(mt5, "TIMEFRAME_M5", 5),
                "M15": getattr(mt5, "TIMEFRAME_M15", 15),
            }
            tf_const = tf_map.get(timeframe.upper(), getattr(mt5, "TIMEFRAME_M1", 1))
            rates = mt5.copy_rates_from_pos(broker_symbol, tf_const, 0, count)
            if rates is None:
                return []
            out: List[CandleSnapshot] = []
            for r in rates:
                out.append(
                    CandleSnapshot(
                        time=int(r["time"]),
                        open=float(r["open"]),
                        high=float(r["high"]),
                        low=float(r["low"]),
                        close=float(r["close"]),
                        tick_volume=int(r["tick_volume"]),
                    )
                )
            return out

    def get_positions(self) -> List[PositionSnapshot]:
        with self._ipc_lock:
            term = self.ensure_connected()
            if not term.connected:
                return []
            mt5 = self._mt5
            rows = mt5.positions_get() or []
            out: List[PositionSnapshot] = []
            for p in rows:
                ptype = int(getattr(p, "type", 0))
                out.append(
                    PositionSnapshot(
                        ticket=int(getattr(p, "ticket", 0)),
                        symbol=str(getattr(p, "symbol", "")),
                        direction="BUY" if ptype == 0 else "SELL",
                        volume=float(getattr(p, "volume", 0.0)),
                        entry_price=float(getattr(p, "price_open", 0.0)),
                        current_price=float(getattr(p, "price_current", 0.0)),
                        sl=float(getattr(p, "sl", 0.0)) or None,
                        tp=float(getattr(p, "tp", 0.0)) or None,
                        profit=float(getattr(p, "profit", 0.0)),
                        swap=float(getattr(p, "swap", 0.0)),
                        open_time=int(getattr(p, "time", 0)),
                        magic=int(getattr(p, "magic", 0)),
                        comment=str(getattr(p, "comment", "")),
                    )
                )
            return out

    def get_pending_orders(self) -> List[OrderSnapshot]:
        with self._ipc_lock:
            term = self.ensure_connected()
            if not term.connected:
                return []
            mt5 = self._mt5
            rows = mt5.orders_get() or []
            type_names = {
                2: "BUY_LIMIT",
                3: "SELL_LIMIT",
                4: "BUY_STOP",
                5: "SELL_STOP",
                6: "BUY_STOP_LIMIT",
                7: "SELL_STOP_LIMIT",
            }
            out: List[OrderSnapshot] = []
            for o in rows:
                otype = int(getattr(o, "type", 0))
                out.append(
                    OrderSnapshot(
                        ticket=int(getattr(o, "ticket", 0)),
                        symbol=str(getattr(o, "symbol", "")),
                        order_type=type_names.get(otype, f"TYPE_{otype}"),
                        volume=float(getattr(o, "volume_initial", 0.0)),
                        price_open=float(getattr(o, "price_open", 0.0)),
                        sl=float(getattr(o, "sl", 0.0)) or None,
                        tp=float(getattr(o, "tp", 0.0)) or None,
                        setup_time=int(getattr(o, "time_setup", 0)),
                        comment=str(getattr(o, "comment", "")),
                    )
                )
            return out

    def get_history_deals(self, days: int = 7) -> List[DealSnapshot]:
        with self._ipc_lock:
            term = self.ensure_connected()
            if not term.connected:
                return []
            mt5 = self._mt5
            from datetime import datetime, timedelta, timezone

            now = datetime.now(timezone.utc)
            window_start = now - timedelta(days=days)
            lookup_start = now - timedelta(days=days + 14)
            deals = mt5.history_deals_get(lookup_start, now) or []

            # Pair opening DEAL_ENTRY_IN deals by position_id to recover real entry prices
            entry_by_position: Dict[int, Tuple[float, str]] = {}
            for d in deals:
                entry_kind = int(getattr(d, "entry", 0))
                if entry_kind == 0:
                    pos_id = int(getattr(d, "position_id", 0) or getattr(d, "order", 0) or 0)
                    price = float(getattr(d, "price", 0.0))
                    dtype = int(getattr(d, "type", 0))
                    if pos_id > 0 and price > 0:
                        entry_by_position[pos_id] = (price, "BUY" if dtype == 0 else "SELL")

            cutoff_epoch = int(window_start.timestamp())
            out: List[DealSnapshot] = []
            for d in deals:
                entry_kind = int(getattr(d, "entry", 0))
                if entry_kind not in (1, 2):
                    continue
                close_ts = int(getattr(d, "time", 0))
                if close_ts < cutoff_epoch:
                    continue
                pos_id = int(getattr(d, "position_id", 0) or 0)
                exit_price = float(getattr(d, "price", 0.0))
                in_info = entry_by_position.get(pos_id)
                entry_price = in_info[0] if in_info is not None else exit_price
                dtype = int(getattr(d, "type", 0))
                direction = in_info[1] if in_info is not None else ("SELL" if dtype == 0 else "BUY")
                out.append(
                    DealSnapshot(
                        deal_id=int(getattr(d, "ticket", 0)),
                        order_id=int(getattr(d, "order", 0)),
                        symbol=str(getattr(d, "symbol", "")),
                        direction=direction,
                        volume=float(getattr(d, "volume", 0.0)),
                        entry_price=entry_price,
                        exit_price=exit_price,
                        profit=float(getattr(d, "profit", 0.0)),
                        commission=float(getattr(d, "commission", 0.0)),
                        swap=float(getattr(d, "swap", 0.0)),
                        close_time=close_ts,
                        comment=str(getattr(d, "comment", "")),
                    )
                )
            out.sort(key=lambda x: x.close_time, reverse=True)
            return out[:100]

    def _pick_filling_mode(self, mt5: Any, broker_symbol: str) -> int:
        info = mt5.symbol_info(broker_symbol)
        mask = int(getattr(info, "filling_mode", 0)) if info else 0
        if mask & 1:
            return int(getattr(mt5, "ORDER_FILLING_FOK", 0))
        if mask & 2:
            return int(getattr(mt5, "ORDER_FILLING_IOC", 1))
        return int(getattr(mt5, "ORDER_FILLING_RETURN", 2))

    def send_market_order(
        self,
        broker_symbol: str,
        direction: str,
        volume: float,
        price: float,
        sl: Optional[float],
        tp: Optional[float],
        comment: str,
    ) -> ExecutionResult:
        with self._ipc_lock:
            term = self.ensure_connected()
            if not term.connected:
                return ExecutionResult(
                    False, -1, "TERMINAL_UNAVAILABLE", None, None, None,
                    term.last_error or "Disconnected", ambiguous=False,
                )
            mt5 = self._mt5
            order_type = mt5.ORDER_TYPE_BUY if direction == "BUY" else mt5.ORDER_TYPE_SELL
            req: Dict[str, Any] = {
                "action": mt5.TRADE_ACTION_DEAL,
                "symbol": broker_symbol,
                "volume": volume,
                "type": order_type,
                "price": price,
                "deviation": 25,
                "magic": 202611,
                "comment": comment[:31],
                "type_time": mt5.ORDER_TIME_GTC,
                "type_filling": self._pick_filling_mode(mt5, broker_symbol),
            }
            if sl is not None:
                req["sl"] = sl
            if tp is not None:
                req["tp"] = tp

            check = mt5.order_check(req)
            if check is not None and int(getattr(check, "retcode", 0)) != 0:
                return ExecutionResult(
                    executed=False,
                    retcode=int(getattr(check, "retcode", -1)),
                    retcode_label="ORDER_CHECK_REJECTED",
                    ticket=None,
                    deal=None,
                    filled_price=None,
                    comment=str(getattr(check, "comment", "order_check failed")),
                    ambiguous=False,
                )

            res = mt5.order_send(req)
            if res is None:
                err = mt5.last_error()
                return ExecutionResult(
                    False, -1, "ORDER_SEND_NONE", None, None, None,
                    f"order_send returned None: {err}", ambiguous=True,
                )

            code = int(getattr(res, "retcode", -1))
            done_codes = {
                int(getattr(mt5, "TRADE_RETCODE_DONE", 10009)),
                int(getattr(mt5, "TRADE_RETCODE_DONE_PARTIAL", 10010)),
            }
            ok = code in done_codes
            is_ambiguous = (not ok) and (code in AMBIGUOUS_RETCODES)
            return ExecutionResult(
                executed=ok,
                retcode=code,
                retcode_label="TRADE_RETCODE_DONE" if ok else f"RETCODE_{code}",
                ticket=int(getattr(res, "order", 0)) or None,
                deal=int(getattr(res, "deal", 0)) or None,
                filled_price=float(getattr(res, "price", 0.0)) or None,
                comment=str(getattr(res, "comment", "")),
                ambiguous=is_ambiguous,
            )

    def close_position(self, ticket: int, comment: str) -> ExecutionResult:
        with self._ipc_lock:
            term = self.ensure_connected()
            if not term.connected:
                return ExecutionResult(False, -1, "TERMINAL_UNAVAILABLE", None, None, None, term.last_error or "Disconnected")
            mt5 = self._mt5
            positions = mt5.positions_get(ticket=ticket)
            if not positions:
                return ExecutionResult(False, 404, "POSITION_NOT_FOUND", ticket, None, None, f"Ticket {ticket} not open")
            pos = positions[0]
            sym = str(pos.symbol)
            tick = mt5.symbol_info_tick(sym)
            if tick is None:
                return ExecutionResult(False, -1, "NO_TICK", ticket, None, None, f"No tick for {sym}")

            is_buy = int(pos.type) == 0
            close_type = mt5.ORDER_TYPE_SELL if is_buy else mt5.ORDER_TYPE_BUY
            close_price = float(tick.bid if is_buy else tick.ask)

            req = {
                "action": mt5.TRADE_ACTION_DEAL,
                "symbol": sym,
                "volume": float(pos.volume),
                "type": close_type,
                "position": int(pos.ticket),
                "price": close_price,
                "deviation": 25,
                "magic": 202611,
                "comment": comment[:31],
                "type_time": mt5.ORDER_TIME_GTC,
                "type_filling": self._pick_filling_mode(mt5, sym),
            }
            res = mt5.order_send(req)
            if res is None:
                return ExecutionResult(False, -1, "CLOSE_NONE", ticket, None, None, f"order_send failed: {mt5.last_error()}", ambiguous=True)
            code = int(getattr(res, "retcode", -1))
            ok = code == int(getattr(mt5, "TRADE_RETCODE_DONE", 10009))
            return ExecutionResult(
                executed=ok,
                retcode=code,
                retcode_label="TRADE_RETCODE_DONE" if ok else f"RETCODE_{code}",
                ticket=int(getattr(res, "order", ticket)),
                deal=int(getattr(res, "deal", 0)) or None,
                filled_price=float(getattr(res, "price", close_price)),
                comment=str(getattr(res, "comment", "")),
                ambiguous=(not ok) and (code in AMBIGUOUS_RETCODES),
            )

    def modify_position(self, ticket: int, sl: Optional[float], tp: Optional[float]) -> ExecutionResult:
        with self._ipc_lock:
            term = self.ensure_connected()
            if not term.connected:
                return ExecutionResult(False, -1, "TERMINAL_UNAVAILABLE", None, None, None, term.last_error or "Disconnected")
            mt5 = self._mt5
            positions = mt5.positions_get(ticket=ticket)
            if not positions:
                return ExecutionResult(False, 404, "POSITION_NOT_FOUND", ticket, None, None, f"Ticket {ticket} not open")
            pos = positions[0]
            req = {
                "action": mt5.TRADE_ACTION_SLTP,
                "symbol": str(pos.symbol),
                "position": int(pos.ticket),
                "sl": sl if sl is not None else float(pos.sl),
                "tp": tp if tp is not None else float(pos.tp),
            }
            res = mt5.order_send(req)
            if res is None:
                return ExecutionResult(False, -1, "MODIFY_NONE", ticket, None, None, f"order_send failed: {mt5.last_error()}")
            code = int(getattr(res, "retcode", -1))
            ok = code == int(getattr(mt5, "TRADE_RETCODE_DONE", 10009))
            return ExecutionResult(
                executed=ok,
                retcode=code,
                retcode_label="TRADE_RETCODE_DONE" if ok else f"RETCODE_{code}",
                ticket=int(pos.ticket),
                deal=None,
                filled_price=None,
                comment=str(getattr(res, "comment", "")),
            )
