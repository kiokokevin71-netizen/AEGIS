from __future__ import annotations

import asyncio
import hashlib
import json
import sys
import threading
import time
import uuid
from contextlib import asynccontextmanager
from typing import Any, Dict, List, Optional, Set, Tuple

from fastapi import Depends, FastAPI, HTTPException, Query, WebSocket, WebSocketDisconnect, status

from .config import BridgeSettings
from .database import BridgeDatabase, normalize_signal_status
from .mt5_adapter import SUPPORTED_INITIAL_SYMBOLS, MT5Gateway, RealMetaTrader5Gateway, SymbolSpecSnapshot
from .risk_and_signals import SignalScanner, validate_order_safety, verify_broker_and_server
from .schemas import (
    AccountResponse,
    AcknowledgeAlertRequest,
    AcknowledgeAlertResponse,
    AlertCategory,
    AlertItem,
    AlertSeverity,
    BridgeOperatingState,
    CandleItem,
    ControlResponse,
    ControlStartRequest,
    ControlStopRequest,
    DiagnosticsResponse,
    ExecutionIntentItem,
    HealthResponse,
    HistoryDealItem,
    OrderExecuteRequest,
    OrderExecuteResponse,
    OrderItem,
    OrderValidationRequest,
    OrderValidationResponse,
    PaginatedAlertsResponse,
    PaginatedSignalsResponse,
    PositionActionResponse,
    PositionCloseRequest,
    PositionItem,
    PositionModifyRequest,
    QuoteResponse,
    ReconcileResponse,
    SignalDetailResponse,
    SignalItem,
    SymbolSpecResponse,
    UnreadAlertCountResponse,
)
from .security import configure_logging, verify_bearer_token, verify_ws_token

DEMO_AUTH_PHRASE = "AUTHORIZE_DEMO_EXECUTION"


class EventBroadcaster:
    """Thread-safe async WebSocket broadcaster for live signals, alerts, and bridge state events."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._loop: Optional[asyncio.AbstractEventLoop] = None
        self._subscribers: Set[asyncio.Queue[str]] = set()

    def attach_loop(self, loop: asyncio.AbstractEventLoop) -> None:
        with self._lock:
            self._loop = loop

    def subscribe(self) -> asyncio.Queue[str]:
        q: asyncio.Queue[str] = asyncio.Queue(maxsize=200)
        with self._lock:
            self._subscribers.add(q)
        return q

    def unsubscribe(self, q: asyncio.Queue[str]) -> None:
        with self._lock:
            self._subscribers.discard(q)

    def publish(self, event_type: str, data: Any) -> None:
        payload = json.dumps({"type": event_type, "data": data, "timestamp_epoch": int(time.time())})
        with self._lock:
            loop = self._loop
            targets = list(self._subscribers)
        if not targets:
            return
        if loop is not None and loop.is_running():
            def _push_all() -> None:
                for q in targets:
                    if q.full():
                        try:
                            q.get_nowait()
                        except asyncio.QueueEmpty:
                            pass
                    try:
                        q.put_nowait(payload)
                    except asyncio.QueueFull:
                        pass

            loop.call_soon_threadsafe(_push_all)


class BridgeRuntime:
    def __init__(
        self,
        settings: BridgeSettings,
        gateway: MT5Gateway,
        db: BridgeDatabase,
        broadcaster: Optional[EventBroadcaster] = None,
    ) -> None:
        self.settings = settings
        self.gateway = gateway
        self.db = db
        self.broadcaster = broadcaster or EventBroadcaster()
        self.scanner = SignalScanner(settings)
        # Seed persistent deduplication and duplicate-order cooldowns from SQLite across restarts
        self.scanner.seed_seen_keys(db.get_known_signal_keys())
        self.started_at = time.time()
        # Execution always begins False until verify_broker_and_server + reconciliation pass on startup
        self.execution_enabled: bool = False
        self.scanning_enabled: bool = settings.scanning_enabled_default
        self._startup_auto_arm_pending: bool = settings.execution_enabled_default
        self._operator_disabled_execution: bool = False
        self.last_execution_error: Optional[str] = None
        self.recent_orders: Dict[str, float] = db.get_recent_execution_timestamps(settings.duplicate_order_window_sec)
        self._exec_lock = threading.RLock()
        self._resolved_symbols: Dict[str, str] = {}
        self._last_mt5_connected: Optional[bool] = None
        self._mt5_disconnect_episode: int = 0
        self._last_broker_verif_error: Optional[str] = None
        self._known_open_positions: Dict[int, str] = {}

    def try_auto_enable_demo_execution(self, reason: str = "startup") -> bool:
        """Arm DEMO_ONLY execution automatically when configured and strict safety verification passes."""
        with self._exec_lock:
            if (
                not self.settings.execution_enabled_default
                or self._operator_disabled_execution
                or self.settings.operating_mode != "DEMO_ONLY"
            ):
                self._startup_auto_arm_pending = False
                return False

            term = self.gateway.ensure_connected()
            if not term.connected:
                self.execution_enabled = False
                return False

            acc = self.gateway.get_account()
            if acc is None:
                self.execution_enabled = False
                return False

            b_ok, s_ok, d_ok, reasons = verify_broker_and_server(acc, self.settings)
            if not (b_ok and s_ok and d_ok) or reasons:
                self.execution_enabled = False
                self._startup_auto_arm_pending = False
                err_detail = "; ".join(reasons) if reasons else "Broker/demo verification failed"
                self.db.log_connection_event(
                    "EXECUTION_AUTO_DISABLED",
                    "WARNING",
                    f"Startup auto-execution blocked: {err_detail}",
                )
                return False

            reconcile_res = self.reconcile_unresolved_intents()
            if reconcile_res.remaining_ambiguous > 0:
                self.execution_enabled = False
                self.db.log_connection_event(
                    "EXECUTION_AUTO_DISABLED",
                    "WARNING",
                    f"Startup auto-execution deferred: {reconcile_res.remaining_ambiguous} ambiguous intent(s).",
                )
                return False

            self.execution_enabled = True
            self.last_execution_error = None
            self._startup_auto_arm_pending = False
            self.db.log_connection_event(
                "DEMO_EXECUTION_AUTHORIZED",
                "INFO",
                f"DEMO_ONLY execution auto-enabled on {reason} for {acc.company} ({acc.server}) #{acc.login}.",
            )
            self.emit_alert(
                category=AlertCategory.INFO.value,
                severity=AlertSeverity.INFO.value,
                source="execution_control",
                message=f"DEMO execution auto-enabled on {reason} for {acc.company} ({acc.server}) #{acc.login}.",
                dedup_key=f"demo_exec_auto_{reason}:{int(self.started_at)}",
            )
            return True

    def emit_alert(
        self,
        category: str,
        severity: str,
        source: str,
        message: str,
        dedup_key: str,
        symbol: Optional[str] = None,
        signal_id: Optional[str] = None,
        ticket: Optional[int] = None,
        now_epoch: Optional[int] = None,
    ) -> Optional[Dict[str, Any]]:
        alert = self.db.create_alert_if_new(
            category=category,
            severity=severity,
            source=source,
            message=message,
            dedup_key=dedup_key,
            symbol=symbol,
            signal_id=signal_id,
            ticket=ticket,
            created_epoch=now_epoch,
        )
        if alert is not None:
            self.broadcaster.publish("alert", alert)
        return alert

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

    def _collect_specs(self) -> Dict[str, SymbolSpecSnapshot]:
        specs: Dict[str, SymbolSpecSnapshot] = {}
        try:
            for s in self.gateway.list_available_symbols():
                specs[s.broker_symbol] = s
                specs[s.broker_symbol.upper()] = s
                specs[s.requested_symbol.upper()] = s
        except Exception:
            pass
        return specs

    def _sync_account_equity(self, acc: Any, now: int) -> Tuple[Optional[float], Optional[float]]:
        if acc is None:
            return None, None
        account_key = f"{acc.login}:{acc.server}"
        day_key = time.strftime("%Y-%m-%d", time.gmtime(now))
        return self.db.sync_equity_state(account_key, day_key, acc.equity, now_epoch=now)

    def evaluate_telemetry_alerts(self, now_epoch: Optional[int] = None) -> None:
        """Emit edge-triggered alerts for MT5 connection transitions, broker mismatches, drawdowns, and closed positions."""
        now = now_epoch if now_epoch is not None else int(time.time())
        term = self.gateway.ensure_connected()
        prev_connected = self._last_mt5_connected

        if not term.connected:
            if prev_connected is not False:
                self._mt5_disconnect_episode += 1
                self.emit_alert(
                    category=AlertCategory.CRITICAL.value,
                    severity=AlertSeverity.CRITICAL.value,
                    source="mt5_terminal",
                    message=term.last_error or "MT5 terminal disconnected; automated execution disabled.",
                    dedup_key=f"mt5_disconnected:{int(self.started_at)}:{self._mt5_disconnect_episode}",
                    now_epoch=now,
                )
            self._last_mt5_connected = False
            if self.execution_enabled:
                self.execution_enabled = False
                self.db.log_connection_event(
                    "EXECUTION_AUTO_DISABLED",
                    "WARNING",
                    "MT5 connection lost; execution automatically disabled for safety.",
                )
            return

        if prev_connected is False:
            self.emit_alert(
                category=AlertCategory.INFO.value,
                severity=AlertSeverity.INFO.value,
                source="mt5_terminal",
                message="MT5 terminal reconnected. Automated execution remains disabled until explicitly authorized.",
                dedup_key=f"mt5_reconnected:{int(self.started_at)}:{self._mt5_disconnect_episode}",
                now_epoch=now,
            )
        self._last_mt5_connected = True

        acc = self.gateway.get_account()
        if acc is None:
            return
        daily_start_eq, peak_eq = self._sync_account_equity(acc, now)
        b_ok, s_ok, d_ok, reasons = verify_broker_and_server(acc, self.settings)
        if not (b_ok and s_ok and d_ok) or reasons:
            err = "; ".join(reasons)
            if err != self._last_broker_verif_error:
                self._last_broker_verif_error = err
                err_hash = hashlib.sha256(err.encode("utf-8")).hexdigest()[:10]
                day_key = time.strftime("%Y-%m-%d", time.gmtime(now))
                self.emit_alert(
                    category=AlertCategory.CRITICAL.value,
                    severity=AlertSeverity.CRITICAL.value,
                    source="broker_verifier",
                    message=f"Broker/account verification failed: {err}",
                    dedup_key=f"broker_verif_fail:{day_key}:{err_hash}",
                    now_epoch=now,
                )
        else:
            self._last_broker_verif_error = None
            if (
                self._startup_auto_arm_pending
                and not self.execution_enabled
                and not self._operator_disabled_execution
            ):
                self.try_auto_enable_demo_execution(reason="startup_mt5_ready")

        day_key = time.strftime("%Y-%m-%d", time.gmtime(now))
        if daily_start_eq is not None and daily_start_eq > 0.0:
            daily_dd = max(0.0, ((daily_start_eq - acc.equity) / daily_start_eq) * 100.0)
            if daily_dd >= self.settings.max_daily_drawdown_pct:
                self.emit_alert(
                    category=AlertCategory.CRITICAL.value,
                    severity=AlertSeverity.CRITICAL.value,
                    source="risk_monitor",
                    message=(
                        f"Daily drawdown limit breached ({daily_dd:.2f}% >= {self.settings.max_daily_drawdown_pct:.2f}%)."
                    ),
                    dedup_key=f"daily_dd_breach:{acc.login}:{day_key}",
                    now_epoch=now,
                )
            elif daily_dd >= self.settings.max_daily_drawdown_pct * 0.8:
                self.emit_alert(
                    category=AlertCategory.WARNING.value,
                    severity=AlertSeverity.WARNING.value,
                    source="risk_monitor",
                    message=(
                        f"Daily drawdown approaching limit ({daily_dd:.2f}% / {self.settings.max_daily_drawdown_pct:.2f}%)."
                    ),
                    dedup_key=f"daily_dd_warn:{acc.login}:{day_key}",
                    now_epoch=now,
                )

        if peak_eq is not None and peak_eq > 0.0:
            peak_dd = max(0.0, ((peak_eq - acc.equity) / peak_eq) * 100.0)
            if peak_dd >= self.settings.max_peak_drawdown_pct:
                self.emit_alert(
                    category=AlertCategory.CRITICAL.value,
                    severity=AlertSeverity.CRITICAL.value,
                    source="risk_monitor",
                    message=(
                        f"Peak drawdown limit breached ({peak_dd:.2f}% >= {self.settings.max_peak_drawdown_pct:.2f}%)."
                    ),
                    dedup_key=f"peak_dd_breach:{acc.login}:{day_key}",
                    now_epoch=now,
                )

        # Detect closed positions by comparing live tickets with previously tracked open tickets
        try:
            current_positions = self.gateway.get_positions()
        except Exception:
            return
        current_map = {int(p.ticket): str(p.symbol) for p in current_positions}
        closed_tickets = [t for t in self._known_open_positions if t not in current_map]
        if closed_tickets:
            deals = self.gateway.get_history_deals(days=2)
            deals_by_order = {int(d.order_id): d for d in deals}
            for tkt in closed_tickets:
                sym = self._known_open_positions.get(tkt)
                deal = deals_by_order.get(tkt)
                if deal is not None:
                    msg = (
                        f"Position #{tkt} ({deal.symbol} {deal.direction}) closed at {deal.exit_price:.2f} "
                        f"| PnL {deal.profit:+.2f}"
                    )
                else:
                    msg = f"Position #{tkt} ({sym or 'MT5'}) closed on MT5."
                self.emit_alert(
                    category=AlertCategory.TRADE.value,
                    severity=AlertSeverity.INFO.value,
                    source="position_monitor",
                    symbol=sym,
                    ticket=tkt,
                    message=msg,
                    dedup_key=f"position_closed:{tkt}",
                    now_epoch=now,
                )
        self._known_open_positions = current_map

    def reconcile_unresolved_intents(self, now_epoch: Optional[int] = None) -> ReconcileResponse:
        """Reconcile SUBMITTING/AMBIGUOUS execution intents against live MT5 positions, pending orders, and history."""
        with self._exec_lock:
            now = now_epoch if now_epoch is not None else int(time.time())
            unresolved = self.db.get_unresolved_intents()
            if not unresolved:
                return ReconcileResponse(
                    checked_count=0,
                    resolved_count=0,
                    remaining_ambiguous=0,
                    resolved_intent_ids=[],
                    timestamp_epoch=now,
                )

            term = self.gateway.ensure_connected()
            if not term.connected:
                return ReconcileResponse(
                    checked_count=len(unresolved),
                    resolved_count=0,
                    remaining_ambiguous=len(unresolved),
                    resolved_intent_ids=[],
                    timestamp_epoch=now,
                )

            positions = self.gateway.get_positions()
            pending = self.gateway.get_pending_orders()
            deals = self.gateway.get_history_deals(days=3)
            resolved_ids: List[str] = []

            for intent in unresolved:
                intent_id = str(intent["intent_id"])
                sig_id = intent.get("signal_id")
                comment = str(intent["comment"])
                symbol = str(intent["symbol"])
                direction = str(intent["direction"])
                intent_ticket = intent.get("ticket")
                created_epoch = int(intent["created_epoch"])

                matched_pos = next(
                    (
                        p
                        for p in positions
                        if (p.comment and p.comment == comment)
                        or (intent_ticket is not None and p.ticket == int(intent_ticket))
                        or (
                            p.symbol == symbol
                            and p.direction == direction
                            and p.open_time >= created_epoch - 5
                        )
                    ),
                    None,
                )
                matched_deal = next(
                    (
                        d
                        for d in deals
                        if (d.comment and d.comment == comment)
                        or (intent_ticket is not None and d.order_id == int(intent_ticket))
                    ),
                    None,
                )
                matched_order = next(
                    (
                        o
                        for o in pending
                        if (o.comment and o.comment == comment)
                        or (intent_ticket is not None and o.ticket == int(intent_ticket))
                    ),
                    None,
                )

                if matched_pos is not None:
                    self.db.update_intent(
                        intent_id=intent_id,
                        status="RECONCILED_FILLED",
                        reconciled=True,
                        retcode=10009,
                        ticket=matched_pos.ticket,
                        filled_price=matched_pos.entry_price,
                        error_message="Reconciled against active MT5 position",
                        now_epoch=now,
                    )
                    self.recent_orders[f"{symbol}:{direction}"] = float(now)
                    self.db.log_execution_audit(
                        symbol=symbol,
                        direction=direction,
                        volume=float(intent["volume"]),
                        requested_sl=intent.get("requested_sl"),
                        requested_tp=intent.get("requested_tp"),
                        executed=True,
                        retcode=10009,
                        ticket=matched_pos.ticket,
                        filled_price=matched_pos.entry_price,
                        message=f"Reconciled open position #{matched_pos.ticket} ({intent_id})",
                        timestamp_epoch=now,
                    )
                    if sig_id:
                        updated_sig = self.db.update_signal_status(
                            sig_id, "EXECUTED", intent_id=intent_id, ticket=matched_pos.ticket, now_epoch=now
                        )
                        if updated_sig:
                            self.broadcaster.publish("signal", updated_sig)
                    self.emit_alert(
                        category=AlertCategory.TRADE.value,
                        severity=AlertSeverity.INFO.value,
                        source="reconciler",
                        symbol=symbol,
                        signal_id=sig_id,
                        ticket=matched_pos.ticket,
                        message=(
                            f"Ambiguous intent {intent_id} reconciled as FILLED: "
                            f"{direction} {symbol} #{matched_pos.ticket} @ {matched_pos.entry_price:.2f}"
                        ),
                        dedup_key=f"reconciled_filled:{intent_id}",
                        now_epoch=now,
                    )
                    self.last_execution_error = None
                    resolved_ids.append(intent_id)
                elif matched_deal is not None:
                    self.db.update_intent(
                        intent_id=intent_id,
                        status="RECONCILED_FILLED",
                        reconciled=True,
                        retcode=10009,
                        ticket=matched_deal.order_id,
                        deal=matched_deal.deal_id,
                        filled_price=matched_deal.entry_price,
                        error_message="Reconciled against closed MT5 history deal",
                        now_epoch=now,
                    )
                    self.recent_orders[f"{symbol}:{direction}"] = float(now)
                    self.db.log_execution_audit(
                        symbol=symbol,
                        direction=direction,
                        volume=float(intent["volume"]),
                        requested_sl=intent.get("requested_sl"),
                        requested_tp=intent.get("requested_tp"),
                        executed=True,
                        retcode=10009,
                        ticket=matched_deal.order_id,
                        filled_price=matched_deal.entry_price,
                        message=f"Reconciled history deal #{matched_deal.deal_id} ({intent_id})",
                        timestamp_epoch=now,
                    )
                    if sig_id:
                        updated_sig = self.db.update_signal_status(
                            sig_id, "EXECUTED", intent_id=intent_id, ticket=matched_deal.order_id, now_epoch=now
                        )
                        if updated_sig:
                            self.broadcaster.publish("signal", updated_sig)
                    self.emit_alert(
                        category=AlertCategory.TRADE.value,
                        severity=AlertSeverity.INFO.value,
                        source="reconciler",
                        symbol=symbol,
                        signal_id=sig_id,
                        ticket=matched_deal.order_id,
                        message=(
                            f"Ambiguous intent {intent_id} reconciled from deal history "
                            f"#{matched_deal.deal_id} ({direction} {symbol})"
                        ),
                        dedup_key=f"reconciled_filled:{intent_id}",
                        now_epoch=now,
                    )
                    self.last_execution_error = None
                    resolved_ids.append(intent_id)
                elif matched_order is not None:
                    self.db.update_intent(
                        intent_id=intent_id,
                        status="RECONCILED_PENDING",
                        reconciled=True,
                        retcode=10008,
                        ticket=matched_order.ticket,
                        filled_price=matched_order.price_open,
                        error_message="Reconciled as active MT5 pending order",
                        now_epoch=now,
                    )
                    if sig_id:
                        updated_sig = self.db.update_signal_status(
                            sig_id, "QUEUED", intent_id=intent_id, ticket=matched_order.ticket, now_epoch=now
                        )
                        if updated_sig:
                            self.broadcaster.publish("signal", updated_sig)
                    self.last_execution_error = None
                    resolved_ids.append(intent_id)
                elif (now - created_epoch) >= self.settings.reconcile_grace_sec:
                    self.db.update_intent(
                        intent_id=intent_id,
                        status="RECONCILED_NOT_FILLED",
                        reconciled=True,
                        error_message="Order absent from MT5 positions, pending orders, and deals after grace window",
                        now_epoch=now,
                    )
                    if sig_id:
                        updated_sig = self.db.update_signal_status(
                            sig_id,
                            "REJECTED",
                            intent_id=intent_id,
                            error="Ambiguous order did not appear on MT5 within grace window",
                            now_epoch=now,
                        )
                        if updated_sig:
                            self.broadcaster.publish("signal", updated_sig)
                    self.emit_alert(
                        category=AlertCategory.WARNING.value,
                        severity=AlertSeverity.WARNING.value,
                        source="reconciler",
                        symbol=symbol,
                        signal_id=sig_id,
                        message=(
                            f"Ambiguous intent {intent_id} ({direction} {symbol}) was NOT filled on MT5 "
                            "within grace window."
                        ),
                        dedup_key=f"reconciled_not_filled:{intent_id}",
                        now_epoch=now,
                    )
                    resolved_ids.append(intent_id)

            remaining = len(self.db.get_unresolved_intents())
            if resolved_ids:
                self.db.log_connection_event(
                    "ORDER_RECONCILIATION",
                    "INFO",
                    f"Reconciled {len(resolved_ids)} intent(s); remaining_ambiguous={remaining}.",
                )
            return ReconcileResponse(
                checked_count=len(unresolved),
                resolved_count=len(resolved_ids),
                remaining_ambiguous=remaining,
                resolved_intent_ids=resolved_ids,
                timestamp_epoch=now,
            )

    def scan_once(self) -> List[SignalItem]:
        new_signals: List[SignalItem] = []
        now = int(time.time())
        expired_rows = self.db.expire_stale_signals(now_epoch=now)
        for row in expired_rows:
            self.broadcaster.publish("signal", row)

        term = self.gateway.ensure_connected()
        if not term.connected:
            return new_signals

        acc = self.gateway.get_account()
        daily_start_eq, peak_eq = self._sync_account_equity(acc, now)
        positions = self.gateway.get_positions()
        specs = self._collect_specs()
        unresolved = self.db.get_unresolved_intents()
        bucket = now // 300

        for sym in SUPPORTED_INITIAL_SYMBOLS:
            quote = self.gateway.get_quote(sym)
            if quote is None:
                continue
            self._resolved_symbols[sym] = quote.broker_symbol

            quote_age = max(0, now - quote.tick_epoch)
            if quote_age > self.settings.max_quote_age_sec:
                self.emit_alert(
                    category=AlertCategory.WARNING.value,
                    severity=AlertSeverity.WARNING.value,
                    source="market_feed",
                    symbol=sym,
                    message=f"Stale MT5 quote on {sym}: {quote_age}s old (limit {self.settings.max_quote_age_sec}s).",
                    dedup_key=f"stale_quote:{sym}:{bucket}",
                    now_epoch=now,
                )
            if quote.spread_points > self.settings.max_spread_points:
                self.emit_alert(
                    category=AlertCategory.WARNING.value,
                    severity=AlertSeverity.WARNING.value,
                    source="market_feed",
                    symbol=sym,
                    message=(
                        f"High spread on {sym}: {quote.spread_points:.1f} pts > "
                        f"{self.settings.max_spread_points:.1f} pts limit."
                    ),
                    dedup_key=f"high_spread:{sym}:{bucket}",
                    now_epoch=now,
                )

            candles = self.gateway.get_candles(quote.broker_symbol, "M1", 120)
            sig = self.scanner.scan_symbol(quote, candles, timeframe="M1", now_epoch=now)
            if sig is not None:
                if self.db.save_signal(sig.model_dump()):
                    req = OrderValidationRequest(
                        symbol=sig.symbol,
                        direction=sig.direction,
                        volume=self.settings.default_lot_size,
                        stop_loss=sig.stop_loss,
                        take_profit=sig.take_profit,
                        signal_id=sig.signal_id,
                        comment=f"AEGIS_{sig.timeframe}",
                    )
                    validation = validate_order_safety(
                        req=req,
                        account=acc,
                        quote=quote,
                        positions=positions,
                        settings=self.settings,
                        execution_enabled=self.execution_enabled,
                        recent_orders=self.recent_orders,
                        now_epoch=now,
                        require_execution_enabled=False,
                        daily_start_equity=daily_start_eq,
                        peak_equity=peak_eq,
                        specs_by_symbol=specs,
                        signal_record=sig.model_dump(),
                        unresolved_intents=unresolved,
                    )
                    target_status = "VALIDATED" if validation.valid else "REJECTED"
                    rejection_text = "; ".join(validation.reasons) if not validation.valid else None
                    updated_row = self.db.update_signal_validation(
                        signal_id=sig.signal_id,
                        validation_passed=validation.valid,
                        validation_reasons=validation.reasons,
                        status=target_status,
                        rejection_reason=rejection_text,
                        now_epoch=now,
                    )
                    if updated_row is not None:
                        sig_out = SignalItem(**{k: updated_row[k] for k in SignalItem.model_fields if k in updated_row})
                        new_signals.append(sig_out)
                        self.broadcaster.publish("signal", updated_row)
                    else:
                        new_signals.append(sig)
                        self.broadcaster.publish("signal", sig.model_dump())
        return new_signals

    def execute_order_sync(
        self,
        req: OrderExecuteRequest,
        pre_claimed_signal: Optional[Dict[str, Any]] = None,
        claimer: str = "api_execute",
    ) -> OrderExecuteResponse:
        with self._exec_lock:
            now = int(time.time())
            self.db.expire_stale_signals(now_epoch=now)
            # Refresh reconciliation state before permitting any new execution
            reconcile_summary = self.reconcile_unresolved_intents(now_epoch=now)
            if reconcile_summary.remaining_ambiguous > 0:
                msg = (
                    f"Execution blocked: {reconcile_summary.remaining_ambiguous} ambiguous MT5 execution "
                    "intent(s) awaiting reconciliation."
                )
                self.last_execution_error = msg
                raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=msg)

            term = self.gateway.ensure_connected()
            if not term.connected:
                raise HTTPException(status_code=503, detail=term.last_error or "MT5 terminal unavailable")

            acc = self.gateway.get_account()
            daily_start_eq, peak_eq = self._sync_account_equity(acc, now)
            q = self.gateway.get_quote(req.symbol)
            pos = self.gateway.get_positions()
            specs = self._collect_specs()

            claimed_row = pre_claimed_signal
            if req.signal_id and claimed_row is None:
                claim_status, row = self.db.claim_signal(req.signal_id, claimer, now_epoch=now)
                if claim_status == "NOT_FOUND":
                    raise HTTPException(
                        status_code=status.HTTP_404_NOT_FOUND,
                        detail=f"Signal '{req.signal_id}' was not found on the bridge.",
                    )
                if claim_status == "EXPIRED":
                    if row is not None:
                        self.broadcaster.publish("signal", row)
                    raise HTTPException(
                        status_code=status.HTTP_409_CONFLICT,
                        detail=f"Signal '{req.signal_id}' expired before execution.",
                    )
                if claim_status != "CLAIMED" or row is None:
                    raise HTTPException(
                        status_code=status.HTTP_409_CONFLICT,
                        detail=f"Signal '{req.signal_id}' already processed (status={claim_status}).",
                    )
                claimed_row = row
                self.broadcaster.publish("signal", claimed_row)

            validation = validate_order_safety(
                req=req,
                account=acc,
                quote=q,
                positions=pos,
                settings=self.settings,
                execution_enabled=self.execution_enabled,
                recent_orders=self.recent_orders,
                now_epoch=now,
                require_execution_enabled=True,
                daily_start_equity=daily_start_eq,
                peak_equity=peak_eq,
                specs_by_symbol=specs,
                signal_record=claimed_row,
                unresolved_intents=self.db.get_unresolved_intents(),
            )
            if not validation.valid or q is None or validation.estimated_entry is None:
                msg = "; ".join(validation.reasons)
                self.last_execution_error = msg
                if claimed_row is not None:
                    new_sig_status = "EXPIRED" if "expired" in msg.lower() else "REJECTED"
                    updated_sig = self.db.update_signal_status(
                        str(claimed_row["signal_id"]),
                        new_sig_status,
                        error=msg,
                        now_epoch=now,
                    )
                    if updated_sig is not None:
                        self.broadcaster.publish("signal", updated_sig)
                self.db.log_execution_audit(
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
                    timestamp_epoch=now,
                )
                msg_hash = hashlib.sha256(msg.encode("utf-8")).hexdigest()[:8]
                self.emit_alert(
                    category=AlertCategory.WARNING.value,
                    severity=AlertSeverity.WARNING.value,
                    source="risk_gate",
                    symbol=req.symbol,
                    signal_id=req.signal_id,
                    message=f"Order validation blocked {req.direction} {req.symbol}: {msg}",
                    dedup_key=f"risk_blocked:{req.symbol}:{msg_hash}:{now // 60}",
                    now_epoch=now,
                )
                raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=msg)

            intent_id = f"int_{uuid.uuid4().hex[:10]}"
            broker_comment = f"{req.comment[:18]}_{intent_id[-8:]}"[:31]
            self.db.create_intent(
                intent_id=intent_id,
                signal_id=req.signal_id,
                symbol=q.broker_symbol,
                direction=req.direction,
                volume=req.volume,
                requested_sl=req.stop_loss,
                requested_tp=req.take_profit,
                comment=broker_comment,
                status="SUBMITTING",
                now_epoch=now,
            )

            try:
                res = self.gateway.send_market_order(
                    broker_symbol=q.broker_symbol,
                    direction=req.direction,
                    volume=req.volume,
                    price=validation.estimated_entry,
                    sl=req.stop_loss,
                    tp=req.take_profit,
                    comment=broker_comment,
                )
            except Exception as exc:
                err_msg = f"Unexpected MT5 order_send exception (reconciliation required): {exc}"
                self.last_execution_error = err_msg
                self.db.update_intent(
                    intent_id=intent_id,
                    status="AMBIGUOUS",
                    reconciled=False,
                    error_message=err_msg,
                    now_epoch=now,
                )
                if claimed_row is not None:
                    updated_sig = self.db.update_signal_status(
                        str(claimed_row["signal_id"]),
                        "UNKNOWN",
                        intent_id=intent_id,
                        error=err_msg,
                        now_epoch=now,
                    )
                    if updated_sig is not None:
                        self.broadcaster.publish("signal", updated_sig)
                self.emit_alert(
                    category=AlertCategory.CRITICAL.value,
                    severity=AlertSeverity.CRITICAL.value,
                    source="execution_engine",
                    symbol=q.broker_symbol,
                    signal_id=req.signal_id,
                    message=f"Ambiguous execution exception on {req.direction} {q.broker_symbol}: {err_msg}",
                    dedup_key=f"ambiguous_execution:{intent_id}",
                    now_epoch=now,
                )
                self.reconcile_unresolved_intents(now_epoch=int(time.time()))
                raise HTTPException(status_code=status.HTTP_502_BAD_GATEWAY, detail=err_msg) from exc

            done_ts = int(time.time())
            if res.executed:
                self.last_execution_error = None
                self.recent_orders[f"{q.broker_symbol}:{req.direction}"] = float(done_ts)
                self.db.update_intent(
                    intent_id=intent_id,
                    status="EXECUTED",
                    reconciled=True,
                    retcode=res.retcode,
                    ticket=res.ticket,
                    deal=res.deal,
                    filled_price=res.filled_price,
                    error_message=res.comment,
                    now_epoch=done_ts,
                )
                if claimed_row is not None:
                    updated_sig = self.db.update_signal_status(
                        str(claimed_row["signal_id"]),
                        "EXECUTED",
                        intent_id=intent_id,
                        ticket=res.ticket,
                        now_epoch=done_ts,
                    )
                    if updated_sig is not None:
                        self.broadcaster.publish("signal", updated_sig)
                self.emit_alert(
                    category=AlertCategory.TRADE.value,
                    severity=AlertSeverity.INFO.value,
                    source="execution_engine",
                    symbol=q.broker_symbol,
                    signal_id=req.signal_id,
                    ticket=res.ticket,
                    message=(
                        f"Demo order executed: {req.direction} {req.volume:.2f} {q.broker_symbol} "
                        f"@ {res.filled_price or validation.estimated_entry:.2f} (ticket #{res.ticket})"
                    ),
                    dedup_key=f"order_executed:{intent_id}",
                    now_epoch=done_ts,
                )
            elif res.ambiguous:
                err_msg = f"Ambiguous MT5 response ({res.retcode_label}): {res.comment}"
                self.last_execution_error = err_msg
                self.db.update_intent(
                    intent_id=intent_id,
                    status="AMBIGUOUS",
                    reconciled=False,
                    retcode=res.retcode,
                    ticket=res.ticket,
                    deal=res.deal,
                    filled_price=res.filled_price,
                    error_message=err_msg,
                    now_epoch=done_ts,
                )
                if claimed_row is not None:
                    updated_sig = self.db.update_signal_status(
                        str(claimed_row["signal_id"]),
                        "UNKNOWN",
                        intent_id=intent_id,
                        ticket=res.ticket,
                        error=err_msg,
                        now_epoch=done_ts,
                    )
                    if updated_sig is not None:
                        self.broadcaster.publish("signal", updated_sig)
                self.emit_alert(
                    category=AlertCategory.CRITICAL.value,
                    severity=AlertSeverity.CRITICAL.value,
                    source="execution_engine",
                    symbol=q.broker_symbol,
                    signal_id=req.signal_id,
                    ticket=res.ticket,
                    message=f"Ambiguous execution outcome on {req.direction} {q.broker_symbol}: {err_msg}",
                    dedup_key=f"ambiguous_execution:{intent_id}",
                    now_epoch=done_ts,
                )
                self.db.log_execution_audit(
                    symbol=q.broker_symbol,
                    direction=req.direction,
                    volume=req.volume,
                    requested_sl=req.stop_loss,
                    requested_tp=req.take_profit,
                    executed=False,
                    retcode=res.retcode,
                    ticket=res.ticket,
                    filled_price=res.filled_price,
                    message=err_msg,
                    timestamp_epoch=done_ts,
                )
                reconciled_after = self.reconcile_unresolved_intents(now_epoch=done_ts)
                if reconciled_after.remaining_ambiguous == 0:
                    updated_intent = next(
                        (x for x in self.db.get_recent_intents(10) if x["intent_id"] == intent_id),
                        None,
                    )
                    if updated_intent and updated_intent["status"] == "RECONCILED_FILLED":
                        return OrderExecuteResponse(
                            executed=True,
                            retcode=10009,
                            retcode_label="RECONCILED_FILLED",
                            ticket=updated_intent.get("ticket"),
                            deal=updated_intent.get("deal"),
                            broker_symbol=q.broker_symbol,
                            direction=req.direction,
                            volume=req.volume,
                            filled_price=updated_intent.get("filled_price"),
                            stop_loss=req.stop_loss,
                            take_profit=req.take_profit,
                            comment=broker_comment,
                            timestamp_epoch=done_ts,
                        )
                raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=err_msg)
            else:
                err_msg = f"{res.retcode_label}: {res.comment}"
                self.last_execution_error = err_msg
                self.db.update_intent(
                    intent_id=intent_id,
                    status="REJECTED",
                    reconciled=True,
                    retcode=res.retcode,
                    ticket=res.ticket,
                    deal=res.deal,
                    filled_price=res.filled_price,
                    error_message=err_msg,
                    now_epoch=done_ts,
                )
                if claimed_row is not None:
                    updated_sig = self.db.update_signal_status(
                        str(claimed_row["signal_id"]),
                        "REJECTED",
                        intent_id=intent_id,
                        error=err_msg,
                        now_epoch=done_ts,
                    )
                    if updated_sig is not None:
                        self.broadcaster.publish("signal", updated_sig)
                self.emit_alert(
                    category=AlertCategory.WARNING.value,
                    severity=AlertSeverity.WARNING.value,
                    source="execution_engine",
                    symbol=q.broker_symbol,
                    signal_id=req.signal_id,
                    message=f"MT5 execution failed for {req.direction} {q.broker_symbol}: {err_msg}",
                    dedup_key=f"order_failed:{intent_id}",
                    now_epoch=done_ts,
                )

            self.db.log_execution_audit(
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
                timestamp_epoch=done_ts,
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
                timestamp_epoch=done_ts,
            )

    def auto_execute_claimed_signals_once(self) -> None:
        """Authoritative bridge-side auto-execution when DEMO_ONLY execution is explicitly enabled."""
        if not (self.execution_enabled and self.scanning_enabled and self.settings.auto_execute_signals):
            return
        term = self.gateway.ensure_connected()
        if not term.connected:
            return
        acc = self.gateway.get_account()
        if acc is None:
            return
        b_ok, s_ok, d_ok, reasons = verify_broker_and_server(acc, self.settings)
        if not (b_ok and s_ok and d_ok) or reasons:
            self.execution_enabled = False
            self.db.log_connection_event(
                "EXECUTION_AUTO_DISABLED",
                "ERROR",
                "Verification failed before auto-execution: " + "; ".join(reasons),
            )
            return

        now = int(time.time())
        reconcile_res = self.reconcile_unresolved_intents(now_epoch=now)
        if reconcile_res.remaining_ambiguous > 0:
            return

        recent = self.db.get_recent_signals(limit=10)
        for sig in recent:
            if normalize_signal_status(sig.get("status") or sig.get("execution_status")) not in ("DETECTED", "VALIDATED"):
                continue
            claim_status, claimed = self.db.claim_signal(str(sig["signal_id"]), "bridge_auto_executor", now_epoch=now)
            if claim_status != "CLAIMED" or claimed is None:
                continue
            req = OrderExecuteRequest(
                symbol=str(claimed["symbol"]),
                direction=str(claimed["direction"]),
                volume=self.settings.default_lot_size,
                stop_loss=claimed.get("stop_loss"),
                take_profit=claimed.get("take_profit"),
                signal_id=str(claimed["signal_id"]),
                comment=f"AEGIS_{claimed['timeframe']}",
            )
            try:
                self.execute_order_sync(req, pre_claimed_signal=claimed, claimer="bridge_auto_executor")
                break
            except HTTPException:
                break


def create_app(
    settings: Optional[BridgeSettings] = None,
    gateway: Optional[MT5Gateway] = None,
    db: Optional[BridgeDatabase] = None,
) -> FastAPI:
    cfg = settings or BridgeSettings.from_env()
    logger = configure_logging(cfg.log_level)
    gw = gateway or RealMetaTrader5Gateway(cfg)
    database = db or BridgeDatabase(cfg.db_path)
    broadcaster = EventBroadcaster()
    runtime = BridgeRuntime(cfg, gw, database, broadcaster=broadcaster)

    def _to_signal_item(row: Dict[str, Any]) -> SignalItem:
        return SignalItem(**{k: row[k] for k in SignalItem.model_fields if k in row})

    def _to_signal_detail(row: Dict[str, Any]) -> SignalDetailResponse:
        fields = {k: row[k] for k in SignalDetailResponse.model_fields if k in row}
        fields["source_broker"] = cfg.expected_broker
        return SignalDetailResponse(**fields)

    def _to_alert_item(row: Dict[str, Any]) -> AlertItem:
        return AlertItem(**{k: row[k] for k in AlertItem.model_fields if k in row})

    def _background_tick() -> None:
        now = int(time.time())
        runtime.evaluate_telemetry_alerts(now_epoch=now)
        t = gw.ensure_connected()
        if t.connected:
            runtime.reconcile_unresolved_intents(now_epoch=now)
            if runtime.scanning_enabled:
                try:
                    runtime.scan_once()
                except Exception as scan_exc:
                    runtime.emit_alert(
                        category=AlertCategory.WARNING.value,
                        severity=AlertSeverity.WARNING.value,
                        source="scanner",
                        message=f"Scanner tick error: {scan_exc}",
                        dedup_key=f"scanner_error:{now // 300}",
                        now_epoch=now,
                    )
                    raise
                if runtime.execution_enabled:
                    runtime.auto_execute_claimed_signals_once()

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        broadcaster.attach_loop(asyncio.get_running_loop())
        logger.info(
            "Starting AEGIS Windows Bridge on %s:%s | operating_mode=%s | execution_enabled=%s | expected_broker=%s",
            cfg.host,
            cfg.port,
            cfg.operating_mode,
            runtime.execution_enabled,
            cfg.expected_broker,
        )
        term = await asyncio.to_thread(gw.ensure_connected)
        if term.connected:
            await asyncio.to_thread(runtime.reconcile_unresolved_intents)
            await asyncio.to_thread(runtime.try_auto_enable_demo_execution, "startup")
        await asyncio.to_thread(runtime.evaluate_telemetry_alerts)
        database.log_connection_event(
            "BRIDGE_STARTUP",
            "INFO" if term.connected else "WARNING",
            f"Terminal connected={term.connected}, scanning_enabled={runtime.scanning_enabled}, execution_enabled={runtime.execution_enabled}, last_error={term.last_error}",
        )
        runtime.emit_alert(
            category=AlertCategory.INFO.value if term.connected else AlertCategory.WARNING.value,
            severity=AlertSeverity.INFO.value if term.connected else AlertSeverity.WARNING.value,
            source="bridge_lifecycle",
            message=(
                f"AEGIS Bridge online ({cfg.operating_mode}, scanning={runtime.scanning_enabled}, demo_execution={runtime.execution_enabled})."
                if term.connected
                else f"AEGIS Bridge started while MT5 unavailable (scanning={runtime.scanning_enabled}, execution paused): {term.last_error or 'disconnected'}"
            ),
            dedup_key=f"bridge_startup:{int(runtime.started_at)}",
        )

        stop_event = asyncio.Event()

        async def background_loop() -> None:
            while not stop_event.is_set():
                try:
                    await asyncio.to_thread(_background_tick)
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
            await asyncio.to_thread(gw.shutdown)
            database.close()

    app = FastAPI(
        title="AEGIS Windows MetaTrader 5 Execution Bridge",
        version="1.2.0",
        lifespan=lifespan,
    )
    app.state.bridge_token = cfg.bridge_token
    app.state.runtime = runtime
    app.state.logger = logger

    def _account_and_verification_with_equity():
        now = int(time.time())
        term = runtime.gateway.ensure_connected()
        if not term.connected:
            return term, None, False, False, False, [term.last_error or "MT5 terminal unavailable"], None, None, now
        acc = runtime.gateway.get_account()
        if acc is None:
            return term, None, False, False, False, [term.last_error or "Unable to read MT5 account"], None, None, now
        daily_start_eq, peak_eq = runtime._sync_account_equity(acc, now)
        b_ok, s_ok, d_ok, reasons = verify_broker_and_server(acc, runtime.settings)
        return term, acc, b_ok, s_ok, d_ok, reasons, daily_start_eq, peak_eq, now

    def _account_and_verification():
        term, acc, b_ok, s_ok, d_ok, reasons, _, _, _ = _account_and_verification_with_equity()
        return term, acc, b_ok, s_ok, d_ok, reasons

    @app.get("/health", response_model=HealthResponse)
    async def get_health() -> HealthResponse:
        term, acc, b_ok, s_ok, d_ok, reasons = await asyncio.wait_for(
            asyncio.to_thread(_account_and_verification),
            timeout=runtime.settings.order_timeout_sec,
        )
        verified = bool(acc is not None and b_ok and s_ok and d_ok and not reasons)
        state_label = runtime.compute_state(term.connected, False, b_ok, s_ok, d_ok and not reasons)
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
            last_error=term.last_error or (reasons[0] if reasons else None),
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
        term, acc, b_ok, s_ok, d_ok, reasons, daily_start_eq, peak_eq, now = await asyncio.wait_for(
            asyncio.to_thread(_account_and_verification_with_equity),
            timeout=runtime.settings.order_timeout_sec,
        )
        if not term.connected or acc is None:
            raise HTTPException(
                status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
                detail=term.last_error or "MT5 terminal is unavailable or disconnected.",
            )
        daily_dd_pct = 0.0
        if daily_start_eq is not None and daily_start_eq > 0.0:
            daily_dd_pct = round(max(0.0, ((daily_start_eq - acc.equity) / daily_start_eq) * 100.0), 3)
        peak_dd_pct = 0.0
        if peak_eq is not None and peak_eq > 0.0:
            peak_dd_pct = round(max(0.0, ((peak_eq - acc.equity) / peak_eq) * 100.0), 3)

        state_label = runtime.compute_state(True, False, b_ok, s_ok, d_ok and not reasons)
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
            synced_epoch=now,
            daily_start_equity=daily_start_eq,
            peak_equity=peak_eq,
            daily_drawdown_pct=daily_dd_pct,
            peak_drawdown_pct=peak_dd_pct,
            max_daily_drawdown_pct=runtime.settings.max_daily_drawdown_pct,
            max_peak_drawdown_pct=runtime.settings.max_peak_drawdown_pct,
        )

    @app.get("/symbols", response_model=List[SymbolSpecResponse], dependencies=[Depends(verify_bearer_token)])
    async def get_symbols() -> List[SymbolSpecResponse]:
        specs = await asyncio.wait_for(
            asyncio.to_thread(runtime.gateway.list_available_symbols),
            timeout=runtime.settings.order_timeout_sec,
        )
        if not specs:
            term = await asyncio.to_thread(runtime.gateway.ensure_connected)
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
    async def get_signals(
        scan_now: bool = Query(default=True),
        symbol: Optional[str] = Query(default=None),
        direction: Optional[str] = Query(default=None),
        timeframe: Optional[str] = Query(default=None),
        status_filter: Optional[str] = Query(default=None, alias="status"),
        limit: int = Query(default=50, ge=1, le=200),
    ) -> List[SignalItem]:
        if scan_now and runtime.scanning_enabled:
            def _scan_and_maybe_exec():
                runtime.scan_once()
                if runtime.execution_enabled:
                    runtime.auto_execute_claimed_signals_once()

            await asyncio.wait_for(
                asyncio.to_thread(_scan_and_maybe_exec),
                timeout=runtime.settings.order_timeout_sec,
            )
        else:
            runtime.db.expire_stale_signals()
        rows, _ = runtime.db.list_signals(
            symbol=symbol,
            direction=direction,
            timeframe=timeframe,
            status=status_filter,
            limit=limit,
            offset=0,
        )
        return [_to_signal_item(r) for r in rows]

    @app.get("/signals/history", response_model=PaginatedSignalsResponse, dependencies=[Depends(verify_bearer_token)])
    async def get_signals_history(
        symbol: Optional[str] = Query(default=None),
        direction: Optional[str] = Query(default=None),
        timeframe: Optional[str] = Query(default=None),
        status_filter: Optional[str] = Query(default=None, alias="status"),
        limit: int = Query(default=25, ge=1, le=200),
        offset: int = Query(default=0, ge=0),
    ) -> PaginatedSignalsResponse:
        runtime.db.expire_stale_signals()
        rows, total = runtime.db.list_signals(
            symbol=symbol,
            direction=direction,
            timeframe=timeframe,
            status=status_filter,
            limit=limit,
            offset=offset,
        )
        return PaginatedSignalsResponse(
            items=[_to_signal_item(r) for r in rows],
            total=total,
            limit=limit,
            offset=offset,
            has_more=(offset + len(rows)) < total,
        )

    @app.get("/signals/{signal_id:path}", response_model=SignalDetailResponse, dependencies=[Depends(verify_bearer_token)])
    async def get_signal_detail(signal_id: str) -> SignalDetailResponse:
        runtime.db.expire_stale_signals()
        row = runtime.db.get_signal(signal_id)
        if row is None:
            raise HTTPException(status_code=404, detail=f"Signal '{signal_id}' not found.")
        return _to_signal_detail(row)

    @app.get("/alerts", response_model=PaginatedAlertsResponse, dependencies=[Depends(verify_bearer_token)])
    async def get_alerts(
        category: Optional[str] = Query(default=None),
        severity: Optional[str] = Query(default=None),
        symbol: Optional[str] = Query(default=None),
        date_utc: Optional[str] = Query(default=None),
        acknowledged: Optional[bool] = Query(default=None),
        limit: int = Query(default=50, ge=1, le=200),
        offset: int = Query(default=0, ge=0),
    ) -> PaginatedAlertsResponse:
        rows, total = runtime.db.list_alerts(
            category=category,
            severity=severity,
            symbol=symbol,
            date_utc=date_utc,
            acknowledged=acknowledged,
            limit=limit,
            offset=offset,
        )
        unread_count, _ = runtime.db.get_unread_alert_counts()
        return PaginatedAlertsResponse(
            items=[_to_alert_item(r) for r in rows],
            total=total,
            unread_count=unread_count,
            limit=limit,
            offset=offset,
            has_more=(offset + len(rows)) < total,
        )

    @app.get("/alerts/unread-count", response_model=UnreadAlertCountResponse, dependencies=[Depends(verify_bearer_token)])
    async def get_unread_alert_count() -> UnreadAlertCountResponse:
        unread, critical_unread = runtime.db.get_unread_alert_counts()
        return UnreadAlertCountResponse(
            unread_count=unread,
            critical_unread_count=critical_unread,
            timestamp_epoch=int(time.time()),
        )

    @app.post("/alerts/acknowledge-all", response_model=AcknowledgeAlertResponse, dependencies=[Depends(verify_bearer_token)])
    async def acknowledge_all_alerts(
        req: Optional[AcknowledgeAlertRequest] = None,
    ) -> AcknowledgeAlertResponse:
        by = req.acknowledged_by if req else "android_operator"
        ack_count = runtime.db.acknowledge_all_alerts(acknowledged_by=by)
        unread, _ = runtime.db.get_unread_alert_counts()
        runtime.broadcaster.publish("alerts_ack_all", {"acknowledged_count": ack_count, "unread_count": unread})
        return AcknowledgeAlertResponse(
            success=True,
            alert=None,
            acknowledged_count=ack_count,
            unread_count=unread,
        )

    @app.post("/alerts/{alert_id}/acknowledge", response_model=AcknowledgeAlertResponse, dependencies=[Depends(verify_bearer_token)])
    async def acknowledge_alert(
        alert_id: str,
        req: Optional[AcknowledgeAlertRequest] = None,
    ) -> AcknowledgeAlertResponse:
        by = req.acknowledged_by if req else "android_operator"
        row = runtime.db.acknowledge_alert(alert_id, acknowledged_by=by)
        if row is None:
            raise HTTPException(status_code=404, detail=f"Alert '{alert_id}' not found.")
        unread, _ = runtime.db.get_unread_alert_counts()
        runtime.broadcaster.publish("alert", row)
        return AcknowledgeAlertResponse(
            success=True,
            alert=_to_alert_item(row),
            acknowledged_count=1,
            unread_count=unread,
        )

    @app.websocket("/ws/stream")
    async def websocket_stream(websocket: WebSocket) -> None:
        if not await verify_ws_token(websocket):
            return
        await websocket.accept()
        queue = runtime.broadcaster.subscribe()
        try:
            unread, critical_unread = runtime.db.get_unread_alert_counts()
            await websocket.send_json(
                {
                    "type": "connected",
                    "data": {
                        "unread_count": unread,
                        "critical_unread_count": critical_unread,
                        "scanning_enabled": runtime.scanning_enabled,
                        "execution_enabled": runtime.execution_enabled,
                        "mt5_connected": bool(runtime._last_mt5_connected),
                    },
                    "timestamp_epoch": int(time.time()),
                }
            )
            while True:
                try:
                    msg = await asyncio.wait_for(queue.get(), timeout=20.0)
                    await websocket.send_text(msg)
                except asyncio.TimeoutError:
                    await websocket.send_json({"type": "heartbeat", "timestamp_epoch": int(time.time())})
        except WebSocketDisconnect:
            pass
        finally:
            runtime.broadcaster.unsubscribe(queue)

    @app.post("/orders/validate", response_model=OrderValidationResponse, dependencies=[Depends(verify_bearer_token)])
    async def validate_order(req: OrderValidationRequest) -> OrderValidationResponse:
        def _val():
            now = int(time.time())
            runtime.db.expire_stale_signals(now_epoch=now)
            term = runtime.gateway.ensure_connected()
            if not term.connected:
                return OrderValidationResponse(
                    valid=False,
                    reasons=[term.last_error or "MT5 terminal unavailable"],
                    execution_enabled=runtime.execution_enabled,
                )
            acc = runtime.gateway.get_account()
            daily_start_eq, peak_eq = runtime._sync_account_equity(acc, now)
            q = runtime.gateway.get_quote(req.symbol)
            pos = runtime.gateway.get_positions()
            specs = runtime._collect_specs()
            sig_row = runtime.db.get_signal(req.signal_id) if req.signal_id else None
            return validate_order_safety(
                req=req,
                account=acc,
                quote=q,
                positions=pos,
                settings=runtime.settings,
                execution_enabled=runtime.execution_enabled,
                recent_orders=runtime.recent_orders,
                now_epoch=now,
                require_execution_enabled=False,
                daily_start_equity=daily_start_eq,
                peak_equity=peak_eq,
                specs_by_symbol=specs,
                signal_record=sig_row,
                unresolved_intents=runtime.db.get_unresolved_intents(),
            )

        return await asyncio.wait_for(asyncio.to_thread(_val), timeout=runtime.settings.order_timeout_sec)

    @app.post("/orders/execute", response_model=OrderExecuteResponse, dependencies=[Depends(verify_bearer_token)])
    async def execute_order(req: OrderExecuteRequest) -> OrderExecuteResponse:
        return await asyncio.wait_for(
            asyncio.to_thread(runtime.execute_order_sync, req),
            timeout=runtime.settings.order_timeout_sec,
        )

    @app.post("/orders/reconcile", response_model=ReconcileResponse, dependencies=[Depends(verify_bearer_token)])
    async def reconcile_orders() -> ReconcileResponse:
        return await asyncio.wait_for(
            asyncio.to_thread(runtime.reconcile_unresolved_intents),
            timeout=runtime.settings.order_timeout_sec,
        )

    @app.get("/orders/intents", response_model=List[ExecutionIntentItem], dependencies=[Depends(verify_bearer_token)])
    async def get_execution_intents(limit: int = Query(default=30, ge=1, le=100)) -> List[ExecutionIntentItem]:
        rows = runtime.db.get_recent_intents(limit=limit)
        out: List[ExecutionIntentItem] = []
        for r in rows:
            item = dict(r)
            item["reconciled"] = bool(item.get("reconciled", 0))
            out.append(ExecutionIntentItem(**item))
        return out

    @app.post("/positions/close", response_model=PositionActionResponse, dependencies=[Depends(verify_bearer_token)])
    async def close_position(req: PositionCloseRequest) -> PositionActionResponse:
        def _close():
            res = runtime.gateway.close_position(req.ticket, req.comment)
            if not res.executed:
                raise HTTPException(status_code=400, detail=f"{res.retcode_label}: {res.comment}")
            runtime.emit_alert(
                category=AlertCategory.TRADE.value,
                severity=AlertSeverity.INFO.value,
                source="position_manager",
                ticket=req.ticket,
                message=f"Position #{req.ticket} closed: {res.comment or 'closed at market'}",
                dedup_key=f"position_closed:{req.ticket}",
            )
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
            runtime.emit_alert(
                category=AlertCategory.TRADE.value,
                severity=AlertSeverity.INFO.value,
                source="position_manager",
                ticket=req.ticket,
                message=f"SL/TP updated on position #{req.ticket} (SL={req.sl}, TP={req.tp})",
                dedup_key=f"position_sltp:{req.ticket}:{req.sl}:{req.tp}:{int(time.time() // 5)}",
            )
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
            was_scanning = runtime.scanning_enabled
            runtime.scanning_enabled = True
            runtime.db.log_connection_event("SCANNER_STARTED", "INFO", "Signal scanner started by remote control.")
            if not was_scanning:
                runtime.emit_alert(
                    category=AlertCategory.INFO.value,
                    severity=AlertSeverity.INFO.value,
                    source="scanner",
                    message="MT5 market scanner started.",
                    dedup_key=f"scanner_started:{int(time.time() * 10)}",
                )

        if req.authorize_demo_execution:
            if req.confirmation_phrase != DEMO_AUTH_PHRASE:
                raise HTTPException(
                    status_code=status.HTTP_400_BAD_REQUEST,
                    detail=f"Explicit demo authorization phrase required: '{DEMO_AUTH_PHRASE}'.",
                )
            if not (b_ok and s_ok and d_ok) or reasons:
                runtime.execution_enabled = False
                raise HTTPException(
                    status_code=status.HTTP_403_FORBIDDEN,
                    detail="Cannot enable execution: " + "; ".join(reasons),
                )
            reconcile_check = await asyncio.to_thread(runtime.reconcile_unresolved_intents)
            if reconcile_check.remaining_ambiguous > 0:
                runtime.execution_enabled = False
                raise HTTPException(
                    status_code=status.HTTP_409_CONFLICT,
                    detail="Cannot enable execution while ambiguous execution intents remain unresolved.",
                )
            runtime.execution_enabled = True
            runtime._operator_disabled_execution = False
            runtime._startup_auto_arm_pending = False
            runtime.last_execution_error = None
            runtime.db.log_connection_event(
                "DEMO_EXECUTION_AUTHORIZED",
                "WARNING",
                f"DEMO_ONLY execution explicitly authorized for {acc.company} ({acc.server}) #{acc.login}.",
            )
            runtime.emit_alert(
                category=AlertCategory.WARNING.value,
                severity=AlertSeverity.WARNING.value,
                source="execution_control",
                message=f"DEMO execution explicitly authorized for {acc.company} ({acc.server}) #{acc.login}.",
                dedup_key=f"demo_exec_auth:{int(time.time() * 10)}",
            )

        state_label = runtime.compute_state(True, False, b_ok, s_ok, d_ok and not reasons)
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
            was_scanning = runtime.scanning_enabled
            runtime.scanning_enabled = False
            if was_scanning:
                runtime.emit_alert(
                    category=AlertCategory.WARNING.value,
                    severity=AlertSeverity.WARNING.value,
                    source="scanner",
                    message="MT5 market scanner stopped by operator.",
                    dedup_key=f"scanner_stopped:{int(time.time() * 10)}",
                )
        if req.disable_execution:
            was_exec = runtime.execution_enabled
            runtime.execution_enabled = False
            runtime._operator_disabled_execution = True
            runtime._startup_auto_arm_pending = False
            runtime.last_execution_error = None
            if was_exec:
                runtime.emit_alert(
                    category=AlertCategory.WARNING.value,
                    severity=AlertSeverity.WARNING.value,
                    source="execution_control",
                    message="Demo execution disabled by emergency/operator stop.",
                    dedup_key=f"demo_exec_stopped:{int(time.time() * 10)}",
                )
        runtime.db.log_connection_event(
            "CONTROL_STOP",
            "WARNING",
            f"scanning_enabled={runtime.scanning_enabled}, execution_enabled={runtime.execution_enabled}",
        )
        term, acc, b_ok, s_ok, d_ok, reasons = await asyncio.wait_for(
            asyncio.to_thread(_account_and_verification),
            timeout=runtime.settings.order_timeout_sec,
        )
        state_label = runtime.compute_state(term.connected, False, b_ok, s_ok, d_ok and not reasons)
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
