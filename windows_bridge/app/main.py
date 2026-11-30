from __future__ import annotations

import asyncio
import hashlib
import json
import logging
import math
import sys
import threading
import time
import uuid
from contextlib import asynccontextmanager
from typing import Any, Dict, List, Optional, Set, Tuple

from fastapi import Depends, FastAPI, HTTPException, Query, WebSocket, WebSocketDisconnect, status

from .config import SUPPORTED_INSTRUMENTS, BridgeSettings, validate_single_instrument
from .database import BridgeDatabase, normalize_signal_status
from .mt5_adapter import MT5Gateway, RealMetaTrader5Gateway, SymbolSpecSnapshot
from .risk_and_signals import (
    SignalScanner,
    is_symbol_locked_match,
    validate_order_safety,
    verify_broker_and_server,
)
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
    InstrumentLockStatusResponse,
    InstrumentSelectRequest,
    InstrumentSwitchEligibility,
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
    SignalIngestRequest,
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
        lock_state = db.get_or_init_instrument_lock(settings.selected_instrument)
        self.selected_instrument: str = validate_single_instrument(lock_state["selected_instrument"])
        self.lock_generation: int = int(lock_state["lock_generation"] or 1)
        self.scanner = SignalScanner(settings, lock_generation=self.lock_generation)
        # Seed persistent deduplication and duplicate-order cooldowns from SQLite across restarts
        self.scanner.configure_lock(
            self.selected_instrument,
            self.lock_generation,
            db.get_known_signal_keys(symbol=self.selected_instrument, lock_generation=self.lock_generation),
        )
        self.started_at = time.time()
        self._runtime_boot_id = uuid.uuid4().hex[:8]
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

    def _selected_broker_symbol(self) -> Optional[str]:
        cached = self._resolved_symbols.get(self.selected_instrument)
        if cached:
            return cached
        try:
            term = self.gateway.ensure_connected()
            if not term.connected:
                return None
            resolved = self.gateway.resolve_symbol(self.selected_instrument)
            if resolved:
                self._resolved_symbols[self.selected_instrument] = resolved
            return resolved
        except Exception:
            return None

    @staticmethod
    def _is_aegis_managed_position(pos: Any) -> bool:
        magic = int(getattr(pos, "magic", 0) or 0)
        comment = str(getattr(pos, "comment", "") or "").strip().upper()
        return magic == 202611 or comment.startswith("AEGIS")

    @staticmethod
    def _is_aegis_pending_order(order: Any) -> bool:
        comment = str(getattr(order, "comment", "") or "").strip().upper()
        return comment.startswith("AEGIS")

    def _is_signal_active_for_lock(self, signal_dict: Optional[Dict[str, Any]]) -> bool:
        if not signal_dict:
            return False
        sig_sym = str(signal_dict.get("symbol") or "").strip().upper()
        sig_gen = int(signal_dict.get("instrument_lock_generation") or signal_dict.get("lock_version") or 1)
        if signal_dict.get("archived"):
            return False
        return sig_sym == self.selected_instrument and sig_gen == self.lock_generation

    def publish_signal(self, signal_dict: Optional[Dict[str, Any]]) -> None:
        if self._is_signal_active_for_lock(signal_dict):
            self.broadcaster.publish("signal", signal_dict)

    def handle_mt5_disconnected(self, err_msg: Optional[str] = None, now_epoch: Optional[int] = None) -> None:
        now = now_epoch if now_epoch is not None else int(time.time())
        prev_connected = self._last_mt5_connected
        if prev_connected is not False:
            self._mt5_disconnect_episode += 1
            clean_err = (err_msg or "").strip()
            if not clean_err:
                alert_msg = "MT5 terminal disconnected; scanning and automated execution paused."
            elif "disconnect" in clean_err.lower():
                alert_msg = clean_err
            else:
                alert_msg = f"MT5 terminal disconnected: {clean_err}"
            self.emit_alert(
                category=AlertCategory.CRITICAL.value,
                severity=AlertSeverity.CRITICAL.value,
                source="mt5_terminal",
                symbol=self.selected_instrument,
                message=alert_msg,
                dedup_key=f"mt5_disconnected:{self._runtime_boot_id}:{self._mt5_disconnect_episode}",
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
        if self.scanning_enabled:
            self.scanning_enabled = False
            self.db.log_connection_event(
                "SCANNER_PAUSED",
                "WARNING",
                "MT5 connection lost; scanning automatically paused for safety.",
            )

    def evaluate_switch_eligibility(self, check_broker_specs: bool = True) -> InstrumentSwitchEligibility:
        blocked: List[str] = []
        term = self.gateway.ensure_connected()
        mt5_ok = bool(term.connected)
        broker_sym: Optional[str] = self._resolved_symbols.get(self.selected_instrument)
        available = False
        open_pos_count = 0
        pending_intents_count = 0
        unresolved_list = self.db.get_unresolved_intents()
        unresolved_count = len(unresolved_list)

        if not mt5_ok:
            blocked.append("MT5 terminal is disconnected; cannot verify open positions or instrument availability.")
        else:
            resolved = self.gateway.resolve_symbol(self.selected_instrument)
            if resolved:
                broker_sym = resolved
                self._resolved_symbols[self.selected_instrument] = resolved
            if check_broker_specs:
                specs = self._collect_specs()
                spec = specs.get(self.selected_instrument) or (specs.get(broker_sym.upper()) if broker_sym else None)
                available = bool(resolved and spec is not None and spec.available and spec.trade_mode != "DISABLED")
            else:
                available = bool(resolved)

            positions = self.gateway.get_positions()
            aegis_positions = [
                p
                for p in positions
                if self._is_aegis_managed_position(p)
                and is_symbol_locked_match(p.symbol, self.selected_instrument, broker_sym)
            ]
            open_pos_count = len(aegis_positions)
            if open_pos_count > 0:
                blocked.append(
                    f"{open_pos_count} open AEGIS position(s) on {self.selected_instrument} must be closed before switching."
                )

            pending_orders = self.gateway.get_pending_orders()
            aegis_pending = [
                o
                for o in pending_orders
                if self._is_aegis_pending_order(o)
                and is_symbol_locked_match(o.symbol, self.selected_instrument, broker_sym)
            ]
            pending_intents_count = unresolved_count + len(aegis_pending)
            if len(aegis_pending) > 0:
                blocked.append(
                    f"{len(aegis_pending)} pending AEGIS order(s) on {self.selected_instrument} remain active."
                )
        if not mt5_ok:
            pending_intents_count = unresolved_count
        if unresolved_count > 0:
            blocked.append(
                f"{unresolved_count} unresolved/ambiguous execution intent(s) awaiting reconciliation."
            )

        return InstrumentSwitchEligibility(
            eligible=len(blocked) == 0,
            selected_instrument=self.selected_instrument,
            lock_generation=self.lock_generation,
            mt5_connected=mt5_ok,
            selected_instrument_available=available,
            selected_broker_symbol=broker_sym,
            open_positions_for_instrument=open_pos_count,
            pending_execution_intents=pending_intents_count,
            unresolved_orders_count=unresolved_count,
            blocked_reasons=blocked,
        )

    def get_instrument_status(self, message: Optional[str] = None) -> InstrumentLockStatusResponse:
        elig = self.evaluate_switch_eligibility()
        return InstrumentLockStatusResponse(
            selected_instrument=self.selected_instrument,
            supported_instruments=list(SUPPORTED_INSTRUMENTS),
            hard_lock_enforced=True,
            instrument_lock_generation=self.lock_generation,
            selected_broker_symbol=elig.selected_broker_symbol,
            selected_instrument_available=elig.selected_instrument_available,
            scanning_enabled=self.scanning_enabled,
            execution_enabled=self.execution_enabled,
            open_positions_for_instrument=elig.open_positions_for_instrument,
            pending_execution_intents=elig.pending_execution_intents,
            ambiguous_orders_count=elig.unresolved_orders_count,
            switch_eligible=elig.eligible,
            switch_blocked_reason="; ".join(elig.blocked_reasons) if elig.blocked_reasons else None,
            message=message,
            timestamp_epoch=int(time.time()),
        )

    def select_instrument(self, raw_instrument: str) -> InstrumentLockStatusResponse:
        try:
            target = validate_single_instrument(raw_instrument)
        except ValueError as exc:
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc

        with self._exec_lock:
            term = self.gateway.ensure_connected()
            if not term.connected:
                raise HTTPException(
                    status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
                    detail="Cannot switch instrument while MT5 terminal is disconnected.",
                )

            if target == self.selected_instrument:
                resolved_cur = self.gateway.resolve_symbol(target)
                if not resolved_cur:
                    raise HTTPException(
                        status_code=status.HTTP_400_BAD_REQUEST,
                        detail=f"Selected instrument '{target}' is unavailable on connected MT5 terminal.",
                    )
                self._resolved_symbols[target] = resolved_cur
                return self.get_instrument_status(message=f"Instrument remains hard-locked to {target}.")

            self.reconcile_unresolved_intents()
            elig = self.evaluate_switch_eligibility()
            if not elig.eligible:
                reason = "; ".join(elig.blocked_reasons)
                self.db.log_connection_event("INSTRUMENT_SWITCH_REJECTED", "WARNING", f"Target={target}: {reason}")
                self.emit_alert(
                    category=AlertCategory.WARNING.value,
                    severity=AlertSeverity.WARNING.value,
                    source="instrument_lock",
                    symbol=self.selected_instrument,
                    message=f"Instrument switch to {target} rejected: {reason}",
                    dedup_key=f"switch_rejected:{self.selected_instrument}:{target}:{int(time.time() // 5)}",
                )
                raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=reason)

            # Verify target instrument specifications BEFORE committing switch
            new_broker_sym = self.gateway.resolve_symbol(target)
            new_quote = self.gateway.get_quote(target) if new_broker_sym else None
            if (
                not new_broker_sym
                or new_quote is None
                or not new_quote.spec.available
                or new_quote.spec.trade_mode == "DISABLED"
            ):
                err = (
                    f"Cannot switch to '{target}': symbol or tradable MT5 specifications are unavailable "
                    f"(strict hard lock never falls back to another instrument)."
                )
                self.db.log_connection_event("INSTRUMENT_SWITCH_REJECTED", "WARNING", err)
                raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=err)

            prev_sym = self.selected_instrument
            prev_gen = self.lock_generation
            new_gen = prev_gen + 1
            now = int(time.time())
            switch_reason = f"Instrument hard lock switched from {prev_sym} to {target} (gen {new_gen})"

            self.db.invalidate_and_archive_signals_for_switch(
                previous_symbol=prev_sym,
                previous_generation=prev_gen,
                reason=switch_reason,
                now_epoch=now,
            )
            self.db.set_instrument_lock(target, new_gen, switch_reason, now_epoch=now)

            self.selected_instrument = target
            self.lock_generation = new_gen
            self._resolved_symbols[target] = new_broker_sym
            self.last_execution_error = None
            self.scanner.configure_lock(
                target,
                new_gen,
                self.db.get_known_signal_keys(symbol=target, lock_generation=new_gen),
            )

            self.db.log_connection_event("INSTRUMENT_SWITCHED", "INFO", switch_reason)
            resp = self.get_instrument_status(message=switch_reason)
            self.broadcaster.publish("instrument_changed", resp.model_dump())
            self.emit_alert(
                category=AlertCategory.INFO.value,
                severity=AlertSeverity.INFO.value,
                source="instrument_lock",
                symbol=target,
                message=f"Active instrument switched to {target} ({new_broker_sym}, lock generation {new_gen}).",
                dedup_key=f"instrument_switched:{target}:{new_gen}",
                now_epoch=now,
            )
            return resp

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
                f"DEMO_ONLY execution auto-enabled on {reason} for {acc.company} ({acc.server}) #{acc.login} [{self.selected_instrument}].",
            )
            self.emit_alert(
                category=AlertCategory.INFO.value,
                severity=AlertSeverity.INFO.value,
                source="execution_control",
                symbol=self.selected_instrument,
                message=f"DEMO execution auto-enabled on {reason} for {acc.company} ({acc.server}) #{acc.login} [{self.selected_instrument}].",
                dedup_key=f"demo_exec_auto_{reason}:{self._runtime_boot_id}",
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
        if symbol is not None:
            broker_sym = self._resolved_symbols.get(self.selected_instrument)
            if not is_symbol_locked_match(symbol, self.selected_instrument, broker_sym):
                return None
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
            self.handle_mt5_disconnected(term.last_error, now_epoch=now)
            return

        if prev_connected is False:
            self.emit_alert(
                category=AlertCategory.INFO.value,
                severity=AlertSeverity.INFO.value,
                source="mt5_terminal",
                message="MT5 terminal reconnected. Automated execution remains disabled until explicitly authorized.",
                dedup_key=f"mt5_reconnected:{self._runtime_boot_id}:{self._mt5_disconnect_episode}",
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
                        or (
                            not d.comment
                            and d.symbol == symbol
                            and d.direction == direction
                            and abs(float(d.volume) - float(intent["volume"])) < 1e-6
                            and d.close_time >= created_epoch - 5
                        )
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
                        self.publish_signal(updated_sig)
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
                        self.publish_signal(updated_sig)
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
                        self.publish_signal(updated_sig)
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
                        self.publish_signal(updated_sig)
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
            self.publish_signal(row)

        term = self.gateway.ensure_connected()
        if not term.connected:
            self.handle_mt5_disconnected(term.last_error, now_epoch=now)
            return new_signals

        sym = self.selected_instrument
        acc = self.gateway.get_account()
        daily_start_eq, peak_eq = self._sync_account_equity(acc, now)
        positions = self.gateway.get_positions()
        specs = self._collect_specs()
        unresolved = self.db.get_unresolved_intents()
        bucket = now // 300

        # Single-Instrument Hard Lock: monitor and scan ONLY self.selected_instrument.
        resolved = self.gateway.resolve_symbol(sym)
        quote = self.gateway.get_quote(sym) if resolved else None
        if (
            not resolved
            or quote is None
            or not quote.spec.available
            or quote.spec.trade_mode == "DISABLED"
        ):
            err_msg = (
                f"Selected instrument '{sym}' cannot be retrieved or is disabled on MT5; "
                "scanning paused (hard lock preserved; auto-switch disabled)."
            )
            self.scanning_enabled = False
            self.last_execution_error = err_msg
            self.db.log_connection_event("SCANNER_PAUSED", "CRITICAL", err_msg)
            self.emit_alert(
                category=AlertCategory.CRITICAL.value,
                severity=AlertSeverity.CRITICAL.value,
                source="scanner",
                symbol=sym,
                message=err_msg,
                dedup_key=f"symbol_unavailable:{sym}:{bucket}",
                now_epoch=now,
            )
            return new_signals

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
        if sig is None:
            rej_reason = self.scanner.last_rejection_reason
            if rej_reason:
                logging.getLogger("aegis_bridge").warning(rej_reason)
                self.db.log_connection_event("SIGNAL_REJECTED_PRICE_INTEGRITY", "WARNING", rej_reason)
                self.emit_alert(
                    category=AlertCategory.WARNING.value,
                    severity=AlertSeverity.WARNING.value,
                    source="scanner",
                    symbol=sym,
                    message=rej_reason,
                    dedup_key=f"price_integrity:{sym}:{bucket}",
                    now_epoch=now,
                )
            return new_signals

        if (
            sig.entry_price <= 0.0
            or sig.stop_loss is None
            or sig.stop_loss <= 0.0
            or sig.take_profit is None
            or sig.take_profit <= 0.0
        ):
            rej_msg = (
                f"Rejected invalid {sig.direction} signal prices for {sym}: "
                f"entry={sig.entry_price}, sl={sig.stop_loss}, tp={sig.take_profit}."
            )
            logging.getLogger("aegis_bridge").warning(rej_msg)
            self.db.log_connection_event("SIGNAL_REJECTED_PRICE_INTEGRITY", "WARNING", rej_msg)
            return new_signals

        sig_dict = sig.model_dump()
        if self.db.save_signal(sig_dict):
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
                signal_record=sig_dict,
                unresolved_intents=unresolved,
                selected_instrument=sym,
                lock_generation=self.lock_generation,
                selected_broker_symbol=quote.broker_symbol,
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
                self.publish_signal(updated_row)
            else:
                new_signals.append(sig)
                self.publish_signal(sig_dict)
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

            # Hard Lock boundary BEFORE reconciliation/claiming/MT5 adapter:
            locked_sym = self.selected_instrument
            locked_broker = self._selected_broker_symbol()
            if not is_symbol_locked_match(req.symbol, locked_sym, locked_broker):
                msg = (
                    f"Instrument hard lock rejected order for '{req.symbol}': "
                    f"active instrument is '{locked_sym}' (no fallback allowed)."
                )
                self.last_execution_error = msg
                self.db.log_execution_audit(
                    symbol=req.symbol,
                    direction=req.direction,
                    volume=req.volume,
                    requested_sl=req.stop_loss,
                    requested_tp=req.take_profit,
                    executed=False,
                    retcode=403,
                    ticket=None,
                    filled_price=None,
                    message=msg,
                    timestamp_epoch=now,
                )
                self.db.log_connection_event("INSTRUMENT_LOCK_VIOLATION", "WARNING", msg)
                raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail=msg)

            if req.signal_id:
                existing_sig = pre_claimed_signal or self.db.get_signal(req.signal_id)
                if existing_sig is not None:
                    sig_sym = str(existing_sig.get("symbol") or "").strip().upper()
                    sig_gen = int(existing_sig.get("instrument_lock_generation") or existing_sig.get("lock_version") or 1)
                    if sig_sym != locked_sym:
                        msg = (
                            f"Instrument hard lock rejected signal '{req.signal_id}' for '{sig_sym}': "
                            f"active locked instrument is '{locked_sym}'."
                        )
                        self.last_execution_error = msg
                        self.db.log_execution_audit(
                            symbol=req.symbol,
                            direction=req.direction,
                            volume=req.volume,
                            requested_sl=req.stop_loss,
                            requested_tp=req.take_profit,
                            executed=False,
                            retcode=403,
                            ticket=None,
                            filled_price=None,
                            message=msg,
                            timestamp_epoch=now,
                        )
                        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail=msg)
                    if existing_sig.get("archived") or sig_gen != self.lock_generation:
                        msg = (
                            f"Stale signal '{req.signal_id}' (lock generation {sig_gen}, archived={bool(existing_sig.get('archived'))}) "
                            f"rejected after switch (active generation={self.lock_generation})."
                        )
                        self.last_execution_error = msg
                        self.db.log_execution_audit(
                            symbol=req.symbol,
                            direction=req.direction,
                            volume=req.volume,
                            requested_sl=req.stop_loss,
                            requested_tp=req.take_profit,
                            executed=False,
                            retcode=403,
                            ticket=None,
                            filled_price=None,
                            message=msg,
                            timestamp_epoch=now,
                        )
                        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail=msg)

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
                self.handle_mt5_disconnected(term.last_error, now_epoch=now)
                raise HTTPException(status_code=503, detail=term.last_error or "MT5 terminal unavailable")

            acc = self.gateway.get_account()
            daily_start_eq, peak_eq = self._sync_account_equity(acc, now)
            q = self.gateway.get_quote(locked_sym)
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
                    self.publish_signal(row)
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
                self.publish_signal(claimed_row)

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
                selected_instrument=locked_sym,
                lock_generation=self.lock_generation,
                selected_broker_symbol=q.broker_symbol if q else locked_broker,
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
                        self.publish_signal(updated_sig)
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
                        self.publish_signal(updated_sig)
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
                reconciled_after = self.reconcile_unresolved_intents(now_epoch=int(time.time()))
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
                            timestamp_epoch=int(time.time()),
                        )
                    raise HTTPException(status_code=status.HTTP_502_BAD_GATEWAY, detail=err_msg) from exc
                raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=err_msg) from exc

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
                        self.publish_signal(updated_sig)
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
                        self.publish_signal(updated_sig)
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
                        self.publish_signal(updated_sig)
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
        """Authoritative 14-step bridge auto-execution under DEMO_ONLY & Single-Instrument Hard Lock."""
        with self._exec_lock:
            if not (self.execution_enabled and self.scanning_enabled and self.settings.auto_execute_signals):
                return
            if self.settings.operating_mode != "DEMO_ONLY":
                self.execution_enabled = False
                return

            # Step 1: Verify MT5 connection
            term = self.gateway.ensure_connected()
            if not term.connected:
                self.handle_mt5_disconnected(term.last_error)
                return
            acc = self.gateway.get_account()
            if acc is None:
                return

            # Steps 2-4: Verify broker identity, server identity, and demo-account status
            b_ok, s_ok, d_ok, reasons = verify_broker_and_server(acc, self.settings)
            if not (b_ok and s_ok and d_ok) or reasons:
                self.execution_enabled = False
                self.db.log_connection_event(
                    "EXECUTION_AUTO_DISABLED",
                    "ERROR",
                    "Verification failed before auto-execution: " + "; ".join(reasons),
                )
                return

            # Steps 5-6: Verify selected instrument and its MT5 specifications
            if self.selected_instrument not in SUPPORTED_INSTRUMENTS:
                return
            quote = self.gateway.get_quote(self.selected_instrument)
            if quote is None or not quote.spec.available or quote.spec.trade_mode == "DISABLED":
                return
            self._resolved_symbols[self.selected_instrument] = quote.broker_symbol

            # Step 11: Reconcile outstanding execution intents
            now = int(time.time())
            reconcile_res = self.reconcile_unresolved_intents(now_epoch=now)
            if reconcile_res.remaining_ambiguous > 0:
                return

            # Steps 7-10 & 12-14: Inspect only active locked-instrument signals from current generation
            recent, _ = self.db.list_signals(
                symbol=self.selected_instrument,
                lock_generation=self.lock_generation,
                include_archived=False,
                limit=10,
                offset=0,
            )
            for sig in recent:
                if not self._is_signal_active_for_lock(sig):
                    continue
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
            runtime.handle_mt5_disconnected(term.last_error, now_epoch=now)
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
        def _build():
            term, acc, b_ok, s_ok, d_ok, reasons = _account_and_verification()
            elig = runtime.evaluate_switch_eligibility(check_broker_specs=True)
            return term, acc, b_ok, s_ok, d_ok, reasons, elig

        term, acc, b_ok, s_ok, d_ok, reasons, elig = await asyncio.wait_for(
            asyncio.to_thread(_build),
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
            selected_instrument=runtime.selected_instrument,
            supported_instruments=list(SUPPORTED_INSTRUMENTS),
            hard_lock_enforced=True,
            instrument_lock_generation=runtime.lock_generation,
            selected_broker_symbol=elig.selected_broker_symbol,
            selected_instrument_available=elig.selected_instrument_available,
            open_positions_for_instrument=elig.open_positions_for_instrument,
            pending_execution_intents=elig.pending_execution_intents,
            switch_eligible=elig.eligible,
            switch_blocked_reason="; ".join(elig.blocked_reasons) if elig.blocked_reasons else None,
        )

    @app.get("/diagnostics", response_model=DiagnosticsResponse, dependencies=[Depends(verify_bearer_token)])
    async def get_diagnostics() -> DiagnosticsResponse:
        def _build():
            term, acc, b_ok, s_ok, d_ok, reasons = _account_and_verification()
            elig = runtime.evaluate_switch_eligibility(check_broker_specs=True)
            return term, acc, b_ok, s_ok, d_ok, reasons, elig

        term, acc, b_ok, s_ok, d_ok, reasons, elig = await asyncio.wait_for(
            asyncio.to_thread(_build),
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
            selected_instrument=runtime.selected_instrument,
            supported_instruments=list(SUPPORTED_INSTRUMENTS),
            hard_lock_enforced=True,
            instrument_lock_generation=runtime.lock_generation,
            selected_broker_symbol=elig.selected_broker_symbol,
            selected_instrument_available=elig.selected_instrument_available,
            open_positions_for_instrument=elig.open_positions_for_instrument,
            pending_execution_intents=elig.pending_execution_intents,
            switch_eligible=elig.eligible,
            switch_blocked_reason="; ".join(elig.blocked_reasons) if elig.blocked_reasons else None,
            resolved_symbols=dict(runtime._resolved_symbols),
            uptime_sec=round(time.time() - runtime.started_at, 2),
            last_error=term.last_error or (reasons[0] if reasons else None),
        )

    @app.get("/instrument", response_model=InstrumentLockStatusResponse, dependencies=[Depends(verify_bearer_token)])
    async def get_instrument_lock() -> InstrumentLockStatusResponse:
        return await asyncio.wait_for(
            asyncio.to_thread(runtime.get_instrument_status),
            timeout=runtime.settings.order_timeout_sec,
        )

    @app.post("/instrument/select", response_model=InstrumentLockStatusResponse, dependencies=[Depends(verify_bearer_token)])
    async def post_select_instrument(req: InstrumentSelectRequest) -> InstrumentLockStatusResponse:
        return await asyncio.wait_for(
            asyncio.to_thread(runtime.select_instrument, req.instrument),
            timeout=runtime.settings.order_timeout_sec,
        )

    @app.get("/account", response_model=AccountResponse, dependencies=[Depends(verify_bearer_token)])
    async def get_account() -> AccountResponse:
        def _build():
            res = _account_and_verification_with_equity()
            elig = runtime.evaluate_switch_eligibility(check_broker_specs=True)
            return res, elig

        (term, acc, b_ok, s_ok, d_ok, reasons, daily_start_eq, peak_eq, now), elig = await asyncio.wait_for(
            asyncio.to_thread(_build),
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
            selected_instrument=runtime.selected_instrument,
            supported_instruments=list(SUPPORTED_INSTRUMENTS),
            hard_lock_enforced=True,
            instrument_lock_generation=runtime.lock_generation,
            selected_broker_symbol=elig.selected_broker_symbol,
            selected_instrument_available=elig.selected_instrument_available,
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
                is_selected=(s.requested_symbol.strip().upper() == runtime.selected_instrument),
            )
            for s in specs
        ]

    @app.get("/quotes/{symbol}", response_model=QuoteResponse, dependencies=[Depends(verify_bearer_token)])
    async def get_quote(symbol: str) -> QuoteResponse:
        def _fetch():
            req_sym = symbol.strip().upper()
            locked_sym = runtime.selected_instrument
            locked_broker = runtime._selected_broker_symbol()
            if req_sym in SUPPORTED_INSTRUMENTS and not is_symbol_locked_match(req_sym, locked_sym, locked_broker):
                raise HTTPException(
                    status_code=status.HTTP_403_FORBIDDEN,
                    detail=f"Instrument hard lock: active instrument is {locked_sym}; quotes for '{req_sym}' are restricted.",
                )
            term = runtime.gateway.ensure_connected()
            if not term.connected:
                raise HTTPException(status_code=503, detail=term.last_error or "MT5 disconnected")
            q = runtime.gateway.get_quote(symbol)
            if q is None:
                raise HTTPException(status_code=404, detail=f"Symbol '{symbol}' unavailable on MT5.")
            if not is_symbol_locked_match(q.requested_symbol, locked_sym, locked_broker) and req_sym != locked_sym:
                raise HTTPException(
                    status_code=status.HTTP_403_FORBIDDEN,
                    detail=f"Instrument hard lock: active instrument is {locked_sym}; quotes for '{symbol}' are restricted.",
                )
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
                is_selected=True,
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

    @app.post("/signals/ingest", response_model=SignalItem, dependencies=[Depends(verify_bearer_token)])
    async def ingest_signal(req: SignalIngestRequest) -> SignalItem:
        now = int(time.time())
        locked_sym = runtime.selected_instrument
        if req.symbol != locked_sym:
            msg = (
                f"Instrument hard lock rejected incoming signal for '{req.symbol}': "
                f"active instrument is '{locked_sym}'."
            )
            runtime.db.log_connection_event("SIGNAL_REJECTED_HARD_LOCK", "WARNING", msg)
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail=msg)
        if req.instrument_lock_generation is not None and req.instrument_lock_generation != runtime.lock_generation:
            msg = (
                f"Stale incoming signal lock generation {req.instrument_lock_generation} rejected "
                f"(active generation={runtime.lock_generation})."
            )
            runtime.db.log_connection_event("SIGNAL_REJECTED_STALE_GEN", "WARNING", msg)
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail=msg)
        if (
            not all(math.isfinite(v) and v > 0.0 for v in (req.entry_price, req.stop_loss, req.take_profit))
            or (req.direction == "BUY" and not (req.stop_loss < req.entry_price < req.take_profit))
            or (req.direction == "SELL" and not (req.take_profit < req.entry_price < req.stop_loss))
        ):
            raise HTTPException(
                status_code=status.HTTP_400_BAD_REQUEST,
                detail=(
                    f"Invalid {req.direction} signal price placement for {locked_sym}: "
                    f"entry={req.entry_price}, stop_loss={req.stop_loss}, take_profit={req.take_profit}."
                ),
            )

        candle_ep = req.candle_epoch or now
        sig_id = req.signal_id or f"{locked_sym}:{req.timeframe}:{req.direction}:{candle_ep}"
        exp_ep = req.expires_epoch or (now + runtime.settings.signal_ttl_sec)
        rr = req.risk_reward_ratio
        if rr is None:
            sl_dist = abs(req.entry_price - req.stop_loss)
            tp_dist = abs(req.take_profit - req.entry_price)
            rr = round(tp_dist / max(sl_dist, 1e-9), 2)

        sig = SignalItem(
            signal_id=sig_id,
            symbol=locked_sym,
            timeframe=req.timeframe.upper().strip(),
            direction=req.direction,
            entry_price=req.entry_price,
            stop_loss=req.stop_loss,
            take_profit=req.take_profit,
            risk_reward_ratio=rr,
            strategy=req.strategy,
            confidence=req.confidence,
            regime=req.regime,
            rationale=req.rationale,
            candle_epoch=candle_ep,
            created_epoch=now,
            expires_epoch=exp_ep,
            execution_status="DETECTED",
            status="DETECTED",
            instrument_lock_generation=runtime.lock_generation,
            lock_version=runtime.lock_generation,
            archived=False,
        )
        sig_dict = sig.model_dump()
        runtime.db.save_signal(sig_dict)
        runtime.publish_signal(sig_dict)
        return sig

    @app.get("/signals", response_model=List[SignalItem], dependencies=[Depends(verify_bearer_token)])
    async def get_signals(
        scan_now: bool = Query(default=True),
        symbol: Optional[str] = Query(default=None),
        direction: Optional[str] = Query(default=None),
        timeframe: Optional[str] = Query(default=None),
        status_filter: Optional[str] = Query(default=None, alias="status"),
        limit: int = Query(default=50, ge=1, le=200),
    ) -> List[SignalItem]:
        if symbol and symbol.strip().upper() != runtime.selected_instrument:
            raise HTTPException(
                status_code=status.HTTP_403_FORBIDDEN,
                detail=f"Instrument hard lock: active instrument is {runtime.selected_instrument}; signals for '{symbol}' are isolated.",
            )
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
            symbol=runtime.selected_instrument,
            direction=direction,
            timeframe=timeframe,
            status=status_filter,
            lock_generation=runtime.lock_generation,
            include_archived=False,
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
        if symbol and symbol.strip().upper() != runtime.selected_instrument:
            raise HTTPException(
                status_code=status.HTTP_403_FORBIDDEN,
                detail=f"Instrument hard lock: active instrument is {runtime.selected_instrument}; '{symbol}' signals are archived.",
            )
        runtime.db.expire_stale_signals()
        rows, total = runtime.db.list_signals(
            symbol=runtime.selected_instrument,
            direction=direction,
            timeframe=timeframe,
            status=status_filter,
            lock_generation=runtime.lock_generation,
            include_archived=False,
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

    @app.get("/signals/archive", response_model=PaginatedSignalsResponse, dependencies=[Depends(verify_bearer_token)])
    async def get_signals_archive(
        symbol: Optional[str] = Query(default=None),
        direction: Optional[str] = Query(default=None),
        timeframe: Optional[str] = Query(default=None),
        limit: int = Query(default=25, ge=1, le=200),
        offset: int = Query(default=0, ge=0),
    ) -> PaginatedSignalsResponse:
        rows, total = runtime.db.list_signals(
            symbol=symbol,
            direction=direction,
            timeframe=timeframe,
            archived_only=True,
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
        if not runtime._is_signal_active_for_lock(row):
            raise HTTPException(
                status_code=status.HTTP_403_FORBIDDEN,
                detail=(
                    f"Signal '{signal_id}' belongs to unselected or superseded/archived instrument state "
                    f"(active={runtime.selected_instrument}, gen={runtime.lock_generation})."
                ),
            )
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
                        "selected_instrument": runtime.selected_instrument,
                        "instrument_lock_generation": runtime.lock_generation,
                        "hard_lock_enforced": True,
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
                selected_instrument=runtime.selected_instrument,
                lock_generation=runtime.lock_generation,
                selected_broker_symbol=runtime._selected_broker_symbol(),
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
            sym = runtime.selected_instrument
            resolved_sym = await asyncio.to_thread(runtime.gateway.resolve_symbol, sym)
            q_sym = await asyncio.to_thread(runtime.gateway.get_quote, sym) if resolved_sym else None
            if not resolved_sym or q_sym is None or not q_sym.spec.available or q_sym.spec.trade_mode == "DISABLED":
                runtime.scanning_enabled = False
                raise HTTPException(
                    status_code=status.HTTP_400_BAD_REQUEST,
                    detail=f"Cannot start scanning: locked instrument '{sym}' is unavailable on MT5.",
                )
            runtime._resolved_symbols[sym] = q_sym.broker_symbol
            was_scanning = runtime.scanning_enabled
            runtime.scanning_enabled = True
            runtime.db.log_connection_event("SCANNER_STARTED", "INFO", f"Signal scanner started for locked instrument {sym}.")
            if not was_scanning:
                runtime.emit_alert(
                    category=AlertCategory.INFO.value,
                    severity=AlertSeverity.INFO.value,
                    source="scanner",
                    symbol=sym,
                    message=f"MT5 market scanner started for locked instrument {sym}.",
                    dedup_key=f"scanner_started:{sym}:{int(time.time() * 10)}",
                )
                await asyncio.to_thread(runtime.scan_once)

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
                f"DEMO_ONLY execution explicitly authorized for {acc.company} ({acc.server}) #{acc.login} [{runtime.selected_instrument}].",
            )
            runtime.emit_alert(
                category=AlertCategory.WARNING.value,
                severity=AlertSeverity.WARNING.value,
                source="execution_control",
                symbol=runtime.selected_instrument,
                message=f"DEMO execution explicitly authorized for {acc.company} ({acc.server}) #{acc.login} [{runtime.selected_instrument}].",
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
            selected_instrument=runtime.selected_instrument,
            hard_lock_enforced=True,
            instrument_lock_generation=runtime.lock_generation,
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
                    symbol=runtime.selected_instrument,
                    message=f"MT5 market scanner stopped by operator [{runtime.selected_instrument}].",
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
                    symbol=runtime.selected_instrument,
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
            selected_instrument=runtime.selected_instrument,
            hard_lock_enforced=True,
            instrument_lock_generation=runtime.lock_generation,
        )

    return app


app = create_app()
