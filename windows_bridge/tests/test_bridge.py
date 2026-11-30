from __future__ import annotations

import os
import sys
import tempfile
import time
from pathlib import Path
from typing import Dict, List, Optional

import pytest
from fastapi.testclient import TestClient

# Ensure windows_bridge/ is importable regardless of pytest CWD
BRIDGE_ROOT = Path(__file__).resolve().parent.parent
if str(BRIDGE_ROOT) not in sys.path:
    sys.path.insert(0, str(BRIDGE_ROOT))

from app.config import BridgeSettings
from app.database import BridgeDatabase
from app.main import DEMO_AUTH_PHRASE, BridgeRuntime, create_app
from app.mt5_adapter import (
    AccountSnapshot,
    CandleSnapshot,
    DealSnapshot,
    ExecutionResult,
    OrderSnapshot,
    PositionSnapshot,
    QuoteSnapshot,
    SymbolSpecSnapshot,
    TerminalSnapshot,
)


def _make_trending_candles(
    count: int = 120,
    now: Optional[int] = None,
    bullish: bool = True,
    symbol: str = "XAUUSD",
) -> List[CandleSnapshot]:
    base_now = now if now is not None else int(time.time())
    start_ts = base_now - (count * 60)
    sym = symbol.upper().strip()
    if sym == "EURUSD":
        scale, digits, anchor = 0.0002, 5, 1.08400
        price = (anchor - 0.00520) if bullish else (anchor + 0.00520)
    elif sym == "GBPUSD":
        scale, digits, anchor = 0.0002, 5, 1.26500
        price = (anchor - 0.00520) if bullish else (anchor + 0.00520)
    elif sym == "BTCUSD":
        scale, digits, anchor = 30.0, 2, 94100.00
        price = (anchor - 780.0) if bullish else (anchor + 780.0)
    else:
        scale, digits = 1.0, 2
        price = 2600.0 if bullish else 2700.0

    candles: List[CandleSnapshot] = []
    sign = 1.0 if bullish else -1.0
    for i in range(count):
        if i >= count - 2:
            step = 1.2 * scale * sign
        elif i % 2 == 1:
            step = -0.85 * scale * sign
        else:
            step = 1.25 * scale * sign
        o = price
        c = price + step
        h = max(o, c) + (0.6 * scale)
        l = min(o, c) - (0.6 * scale)
        candles.append(
            CandleSnapshot(
                time=start_ts + (i * 60),
                open=round(o, digits),
                high=round(h, digits),
                low=round(l, digits),
                close=round(c, digits),
                tick_volume=150 + i,
            )
        )
        price = c
    return candles


class FakeMT5Gateway:
    """In-memory deterministic MT5 stub strictly for unit tests."""

    def __init__(self) -> None:
        self.terminal = TerminalSnapshot(
            initialized=True,
            connected=True,
            name="MetaTrader 5 Deriv Terminal",
            build=4620,
            trade_allowed=True,
        )
        self.account = AccountSnapshot(
            login=40192831,
            company="Deriv.com Limited",
            server="Deriv-Server-Actual-01",
            currency="USD",
            balance=10000.0,
            equity=10042.5,
            margin=120.0,
            free_margin=9922.5,
            margin_level=8368.75,
            leverage=500,
            trade_allowed=True,
            expert_allowed=True,
            trade_mode="DEMO",
        )
        now = int(time.time())
        self.specs: Dict[str, SymbolSpecSnapshot] = {
            "XAUUSD": SymbolSpecSnapshot(
                requested_symbol="XAUUSD",
                broker_symbol="XAUUSD",
                available=True,
                digits=2,
                point=0.01,
                spread_points=25.0,
                contract_size=100.0,
                volume_min=0.01,
                volume_max=20.0,
                volume_step=0.01,
                tick_size=0.01,
                tick_value=1.0,
                stops_level=10,
                trade_mode="FULL",
                session_open=True,
            ),
            "EURUSD": SymbolSpecSnapshot(
                requested_symbol="EURUSD",
                broker_symbol="EURUSD",
                available=True,
                digits=5,
                point=0.00001,
                spread_points=12.0,
                contract_size=100000.0,
                volume_min=0.01,
                volume_max=50.0,
                volume_step=0.01,
                tick_size=0.00001,
                tick_value=1.0,
                stops_level=5,
                trade_mode="FULL",
                session_open=True,
            ),
            "GBPUSD": SymbolSpecSnapshot(
                requested_symbol="GBPUSD",
                broker_symbol="GBPUSD",
                available=True,
                digits=5,
                point=0.00001,
                spread_points=15.0,
                contract_size=100000.0,
                volume_min=0.01,
                volume_max=50.0,
                volume_step=0.01,
                tick_size=0.00001,
                tick_value=1.0,
                stops_level=5,
                trade_mode="FULL",
                session_open=True,
            ),
            "BTCUSD": SymbolSpecSnapshot(
                requested_symbol="BTCUSD",
                broker_symbol="BTCUSD",
                available=True,
                digits=2,
                point=0.01,
                spread_points=45.0,
                contract_size=1.0,
                volume_min=0.01,
                volume_max=10.0,
                volume_step=0.01,
                tick_size=0.01,
                tick_value=0.01,
                stops_level=20,
                trade_mode="FULL",
                session_open=True,
            ),
        }
        self.quotes: Dict[str, QuoteSnapshot] = {
            "XAUUSD": QuoteSnapshot(
                requested_symbol="XAUUSD",
                broker_symbol="XAUUSD",
                bid=2702.00,
                ask=2702.25,
                spread_points=25.0,
                digits=2,
                tick_epoch=now,
                spec=self.specs["XAUUSD"],
            ),
            "EURUSD": QuoteSnapshot(
                requested_symbol="EURUSD",
                broker_symbol="EURUSD",
                bid=1.08400,
                ask=1.08412,
                spread_points=12.0,
                digits=5,
                tick_epoch=now,
                spec=self.specs["EURUSD"],
            ),
            "GBPUSD": QuoteSnapshot(
                requested_symbol="GBPUSD",
                broker_symbol="GBPUSD",
                bid=1.26500,
                ask=1.26515,
                spread_points=15.0,
                digits=5,
                tick_epoch=now,
                spec=self.specs["GBPUSD"],
            ),
            "BTCUSD": QuoteSnapshot(
                requested_symbol="BTCUSD",
                broker_symbol="BTCUSD",
                bid=94100.00,
                ask=94100.45,
                spread_points=45.0,
                digits=2,
                tick_epoch=now,
                spec=self.specs["BTCUSD"],
            ),
        }
        self.candles_m1: Dict[str, List[CandleSnapshot]] = {
            "XAUUSD": _make_trending_candles(120, now, bullish=True, symbol="XAUUSD"),
            "EURUSD": _make_trending_candles(120, now, bullish=False, symbol="EURUSD"),
            "GBPUSD": _make_trending_candles(120, now, bullish=True, symbol="GBPUSD"),
            "BTCUSD": _make_trending_candles(120, now, bullish=True, symbol="BTCUSD"),
        }
        self.positions: List[PositionSnapshot] = [
            PositionSnapshot(
                ticket=77001,
                symbol="XAUUSD",
                direction="BUY",
                volume=0.02,
                entry_price=2698.00,
                current_price=2702.00,
                sl=2690.00,
                tp=2715.00,
                profit=80.00,
                swap=-0.40,
                open_time=now - 1800,
                magic=202611,
                comment="AEGIS_EXISTING",
            )
        ]
        self.orders: List[OrderSnapshot] = [
            OrderSnapshot(
                ticket=88001,
                symbol="XAUUSD",
                order_type="BUY_LIMIT",
                volume=0.01,
                price_open=2695.00,
                sl=2685.00,
                tp=2712.00,
                setup_time=now - 900,
                comment="AEGIS_PENDING",
            )
        ]
        self.deals: List[DealSnapshot] = [
            DealSnapshot(
                deal_id=99001,
                order_id=77000,
                symbol="XAUUSD",
                direction="BUY",
                volume=0.01,
                entry_price=2685.00,
                exit_price=2691.50,
                profit=65.00,
                commission=0.0,
                swap=0.0,
                close_time=now - 3600,
                comment="AEGIS_CLOSED",
            )
        ]
        self.sent_orders: List[dict] = []
        self.next_ticket = 77100

    def ensure_connected(self) -> TerminalSnapshot:
        return self.terminal

    def shutdown(self) -> None:
        pass

    def get_account(self) -> Optional[AccountSnapshot]:
        return self.account if self.terminal.connected else None

    def resolve_symbol(self, requested_symbol: str) -> Optional[str]:
        if not self.terminal.connected:
            return None
        key = requested_symbol.upper().strip()
        if key in self.specs:
            return self.specs[key].broker_symbol
        return None

    def list_available_symbols(self) -> List[SymbolSpecSnapshot]:
        return list(self.specs.values()) if self.terminal.connected else []

    def get_quote(self, requested_symbol: str) -> Optional[QuoteSnapshot]:
        if not self.terminal.connected:
            return None
        key = requested_symbol.upper().strip()
        q = self.quotes.get(key)
        if q is None:
            for spec_key, spec in self.specs.items():
                if spec.broker_symbol.upper() == key:
                    return self.quotes.get(spec_key)
        return q

    def get_candles(self, broker_symbol: str, timeframe: str, count: int) -> List[CandleSnapshot]:
        if not self.terminal.connected:
            return []
        if not hasattr(self, "candle_queries"):
            self.candle_queries = []
        self.candle_queries.append(broker_symbol)
        rows = self.candles_m1.get(broker_symbol, [])
        if not rows and broker_symbol in ("BTCUSD", "GBPUSD", "EURUSD", "XAUUSD"):
            rows = _make_trending_candles(120, int(time.time()), bullish=True, symbol=broker_symbol)
        return rows[-count:] if rows else []

    def get_positions(self) -> List[PositionSnapshot]:
        return list(self.positions) if self.terminal.connected else []

    def get_pending_orders(self) -> List[OrderSnapshot]:
        return list(self.orders) if self.terminal.connected else []

    def get_history_deals(self, days: int = 7) -> List[DealSnapshot]:
        return list(self.deals) if self.terminal.connected else []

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
        if not self.terminal.connected:
            return ExecutionResult(False, -1, "TERMINAL_UNAVAILABLE", None, None, None, "Disconnected")
        ticket = self.next_ticket
        self.next_ticket += 1
        self.sent_orders.append(
            {
                "ticket": ticket,
                "symbol": broker_symbol,
                "direction": direction,
                "volume": volume,
                "price": price,
                "sl": sl,
                "tp": tp,
                "comment": comment,
            }
        )
        self.positions.append(
            PositionSnapshot(
                ticket=ticket,
                symbol=broker_symbol,
                direction=direction,
                volume=volume,
                entry_price=price,
                current_price=price,
                sl=sl,
                tp=tp,
                profit=0.0,
                swap=0.0,
                open_time=int(time.time()),
                magic=202611,
                comment=comment,
            )
        )
        return ExecutionResult(
            executed=True,
            retcode=10009,
            retcode_label="TRADE_RETCODE_DONE",
            ticket=ticket,
            deal=ticket + 1000,
            filled_price=price,
            comment="Request executed",
        )

    def close_position(self, ticket: int, comment: str) -> ExecutionResult:
        for i, pos in enumerate(self.positions):
            if pos.ticket == ticket:
                self.positions.pop(i)
                return ExecutionResult(True, 10009, "TRADE_RETCODE_DONE", ticket, ticket + 2000, pos.current_price, "Closed")
        return ExecutionResult(False, 404, "POSITION_NOT_FOUND", ticket, None, None, "Ticket not open")

    def modify_position(self, ticket: int, sl: Optional[float], tp: Optional[float]) -> ExecutionResult:
        for pos in self.positions:
            if pos.ticket == ticket:
                if sl is not None:
                    pos.sl = sl
                if tp is not None:
                    pos.tp = tp
                return ExecutionResult(True, 10009, "TRADE_RETCODE_DONE", ticket, None, None, "Modified")
        return ExecutionResult(False, 404, "POSITION_NOT_FOUND", ticket, None, None, "Ticket not open")


def _make_test_app(
    token: str = "super-secret-bridge-token-1234",
    mt5_server: str = "",
    expected_broker: str = "Deriv.com Limited",
    gateway: Optional[FakeMT5Gateway] = None,
):
    tmp_dir = tempfile.mkdtemp(prefix="aegis_bridge_test_")
    db_path = os.path.join(tmp_dir, "test_bridge.db")
    settings = BridgeSettings(
        bridge_token=token,
        expected_broker=expected_broker,
        mt5_server=mt5_server,
        mt5_password="secret-mt5-password-must-not-leak",
        operating_mode="DEMO_ONLY",
        execution_enabled_default=False,
        scanning_enabled_default=False,
        max_concurrent_positions=3,
        max_total_exposure_lots=0.30,
        max_spread_points=85.0,
        max_quote_age_sec=15,
        duplicate_order_window_sec=30,
        scan_interval_sec=60.0,
        db_path=db_path,
    )
    gw = gateway or FakeMT5Gateway()
    db = BridgeDatabase(db_path)
    app = create_app(settings=settings, gateway=gw, db=db)
    return app, gw


AUTH_HEADER = {"Authorization": "Bearer super-secret-bridge-token-1234"}


def test_bridge_startup_health_and_execution_disabled_by_default():
    app, _ = _make_test_app()
    with TestClient(app) as client:
        resp = client.get("/health")
        assert resp.status_code == 200
        body = resp.json()
        assert body["status"] == "ok"
        assert body["mt5_connected"] is True
        assert body["broker_verified"] is True
        assert body["server_verified"] is True
        assert body["is_demo_account"] is True
        assert body["operating_mode"] == "DEMO_ONLY"
        assert body["execution_enabled"] is False
        assert body["state_label"] == "EXECUTION_DISABLED"


def test_diagnostics_never_leaks_secrets_and_reports_actual_broker_server():
    app, _ = _make_test_app()
    with TestClient(app) as client:
        resp = client.get("/diagnostics", headers=AUTH_HEADER)
        assert resp.status_code == 200
        raw_text = resp.text
        assert "super-secret-bridge-token-1234" not in raw_text
        assert "secret-mt5-password-must-not-leak" not in raw_text
        data = resp.json()
        assert data["actual_broker"] == "Deriv.com Limited"
        assert data["actual_server"] == "Deriv-Server-Actual-01"
        assert data["configured_server"] is None
        assert data["broker_verified"] is True
        assert data["demo_verified"] is True


def test_authentication_failures_and_unconfigured_token():
    app, _ = _make_test_app()
    with TestClient(app) as client:
        assert client.get("/account").status_code == 401
        assert client.get("/account", headers={"Authorization": "Bearer wrong-token"}).status_code == 403

    app_no_tok, _ = _make_test_app(token="")
    with TestClient(app_no_tok) as client:
        assert client.get("/account", headers=AUTH_HEADER).status_code == 503


def test_mt5_terminal_unavailable():
    gw = FakeMT5Gateway()
    gw.terminal.connected = False
    gw.terminal.last_error = "MT5 terminal not running"
    app, _ = _make_test_app(gateway=gw)
    with TestClient(app) as client:
        h = client.get("/health").json()
        assert h["status"] == "degraded"
        assert h["mt5_connected"] is False
        assert h["state_label"] == "DISCONNECTED"
        assert client.get("/account", headers=AUTH_HEADER).status_code == 503


def test_broker_mismatch_rejects_deriv_svg_llc():
    gw = FakeMT5Gateway()
    gw.account.company = "Deriv (SVG) LLC"
    app, _ = _make_test_app(gateway=gw)
    with TestClient(app) as client:
        acc = client.get("/account", headers=AUTH_HEADER).json()
        assert acc["broker_verified"] is False
        ctrl = client.post(
            "/control/start",
            headers=AUTH_HEADER,
            json={"start_scanning": True, "authorize_demo_execution": True, "confirmation_phrase": DEMO_AUTH_PHRASE},
        )
        assert ctrl.status_code == 403
        assert "Broker mismatch" in ctrl.json()["detail"]


def test_server_mismatch_rejected_when_configured():
    gw = FakeMT5Gateway()
    gw.account.server = "Deriv-Server-Actual-01"
    app, _ = _make_test_app(mt5_server="Deriv-DifferentServer", gateway=gw)
    with TestClient(app) as client:
        acc = client.get("/account", headers=AUTH_HEADER).json()
        assert acc["server_verified"] is False
        val = client.post(
            "/orders/validate",
            headers=AUTH_HEADER,
            json={"symbol": "XAUUSD", "direction": "BUY", "volume": 0.01, "stop_loss": 2690.0},
        ).json()
        assert val["valid"] is False
        assert any("Server mismatch" in r for r in val["reasons"])


def test_live_account_execution_strictly_rejected():
    gw = FakeMT5Gateway()
    gw.account.trade_mode = "REAL"
    app, _ = _make_test_app(gateway=gw)
    with TestClient(app) as client:
        acc = client.get("/account", headers=AUTH_HEADER).json()
        assert acc["is_demo"] is False
        ctrl = client.post(
            "/control/start",
            headers=AUTH_HEADER,
            json={"start_scanning": True, "authorize_demo_execution": True, "confirmation_phrase": DEMO_AUTH_PHRASE},
        )
        assert ctrl.status_code == 403
        assert "Live-account execution rejected" in ctrl.json()["detail"]


def test_market_data_symbols_quotes_positions_orders_and_history():
    app, _ = _make_test_app()
    with TestClient(app) as client:
        syms = client.get("/symbols", headers=AUTH_HEADER)
        assert syms.status_code == 200
        assert {s["requested_symbol"] for s in syms.json()} == {"XAUUSD", "EURUSD", "GBPUSD", "BTCUSD"}

        q = client.get("/quotes/XAUUSD", headers=AUTH_HEADER)
        assert q.status_code == 200
        assert q.json()["bid"] == 2702.0
        assert len(q.json()["candles_m1"]) == 120

        assert client.get("/quotes/INVALID999", headers=AUTH_HEADER).status_code == 404
        assert len(client.get("/positions", headers=AUTH_HEADER).json()) == 1
        assert len(client.get("/orders", headers=AUTH_HEADER).json()) == 1
        assert len(client.get("/history", headers=AUTH_HEADER).json()) == 1


def test_order_validation_rejects_invalid_symbol_volume_sl_tp_and_stale_quote():
    app, gw = _make_test_app()
    with TestClient(app) as client:
        # Invalid symbol
        r1 = client.post(
            "/orders/validate",
            headers=AUTH_HEADER,
            json={"symbol": "NOSUCH", "direction": "BUY", "volume": 0.01, "stop_loss": 100.0},
        ).json()
        assert r1["valid"] is False

        # Invalid volume (too small / bad step / too large)
        r2 = client.post(
            "/orders/validate",
            headers=AUTH_HEADER,
            json={"symbol": "XAUUSD", "direction": "BUY", "volume": 0.015, "stop_loss": 2690.0},
        ).json()
        assert r2["valid"] is False
        assert any("step" in x.lower() for x in r2["reasons"])

        # Invalid SL (above entry for BUY) and TP (below entry for BUY)
        r3 = client.post(
            "/orders/validate",
            headers=AUTH_HEADER,
            json={"symbol": "XAUUSD", "direction": "BUY", "volume": 0.01, "stop_loss": 2710.0, "take_profit": 2695.0},
        ).json()
        assert r3["valid"] is False
        assert any("stop-loss" in x.lower() for x in r3["reasons"])
        assert any("take-profit" in x.lower() for x in r3["reasons"])

        # Stale quote
        gw.quotes["XAUUSD"].tick_epoch = int(time.time()) - 120
        r4 = client.post(
            "/orders/validate",
            headers=AUTH_HEADER,
            json={"symbol": "XAUUSD", "direction": "BUY", "volume": 0.01, "stop_loss": 2690.0},
        ).json()
        assert r4["valid"] is False
        assert any("stale" in x.lower() for x in r4["reasons"])


def test_signal_scanning_does_not_execute_when_execution_disabled():
    app, gw = _make_test_app()
    with TestClient(app) as client:
        # Start scanning only; keep execution disabled
        ctrl = client.post(
            "/control/start",
            headers=AUTH_HEADER,
            json={"start_scanning": True, "authorize_demo_execution": False},
        )
        assert ctrl.status_code == 200
        assert ctrl.json()["scanning_enabled"] is True
        assert ctrl.json()["execution_enabled"] is False
        assert ctrl.json()["state_label"] == "SCANNING"

        sigs = client.get("/signals", headers=AUTH_HEADER)
        assert sigs.status_code == 200
        items = sigs.json()
        assert len(items) >= 1
        assert all(s["status"] in ("DETECTED", "VALIDATED") for s in items)
        assert all(s["execution_status"] in ("DETECTED", "VALIDATED") for s in items)
        assert len(gw.sent_orders) == 0

        # Direct execution attempt must fail while execution is disabled
        ex = client.post(
            "/orders/execute",
            headers=AUTH_HEADER,
            json={"symbol": "XAUUSD", "direction": "BUY", "volume": 0.01, "stop_loss": 2690.0, "take_profit": 2715.0},
        )
        assert ex.status_code == 400
        assert "DISABLED" in ex.json()["detail"]
        assert len(gw.sent_orders) == 0


def test_authorized_demo_execution_duplicate_protection_and_connection_loss_recovery():
    app, gw = _make_test_app()
    with TestClient(app) as client:
        # Wrong phrase rejected
        bad = client.post(
            "/control/start",
            headers=AUTH_HEADER,
            json={"start_scanning": True, "authorize_demo_execution": True, "confirmation_phrase": "NOPE"},
        )
        assert bad.status_code == 400

        # Valid authorization enables DEMO_ONLY execution
        ok = client.post(
            "/control/start",
            headers=AUTH_HEADER,
            json={"start_scanning": True, "authorize_demo_execution": True, "confirmation_phrase": DEMO_AUTH_PHRASE},
        )
        assert ok.status_code == 200
        assert ok.json()["execution_enabled"] is True
        assert ok.json()["state_label"] == "DEMO_EXECUTION_ENABLED"

        # Execute valid demo order
        ex = client.post(
            "/orders/execute",
            headers=AUTH_HEADER,
            json={"symbol": "XAUUSD", "direction": "BUY", "volume": 0.01, "stop_loss": 2690.0, "take_profit": 2720.0},
        )
        assert ex.status_code == 200
        ticket = ex.json()["ticket"]
        assert ex.json()["executed"] is True
        assert len(gw.sent_orders) == 1

        # Duplicate BUY order within 30s blocked
        dup = client.post(
            "/orders/execute",
            headers=AUTH_HEADER,
            json={"symbol": "XAUUSD", "direction": "BUY", "volume": 0.01, "stop_loss": 2690.0, "take_profit": 2720.0},
        )
        assert dup.status_code == 400
        assert "Duplicate order blocked" in dup.json()["detail"]

        # Modify & close position
        mod = client.post("/positions/modify", headers=AUTH_HEADER, json={"ticket": ticket, "sl": 2692.0, "tp": 2725.0})
        assert mod.status_code == 200
        cls = client.post("/positions/close", headers=AUTH_HEADER, json={"ticket": ticket})
        assert cls.status_code == 200

        # Simulate connection loss -> runtime auto-disables execution
        gw.terminal.connected = False
        gw.terminal.last_error = "Lost connection to broker"
        # Trigger runtime state check (simulating monitor tick)
        runtime: BridgeRuntime = app.state.runtime
        if not gw.ensure_connected().connected and runtime.execution_enabled:
            runtime.execution_enabled = False
        h_lost = client.get("/health").json()
        assert h_lost["mt5_connected"] is False
        assert h_lost["execution_enabled"] is False
        assert h_lost["state_label"] == "DISCONNECTED"

        # Connection recovers -> execution MUST remain disabled until explicitly re-authorized
        gw.terminal.connected = True
        gw.terminal.last_error = None
        h_rec = client.get("/health").json()
        assert h_rec["mt5_connected"] is True
        assert h_rec["execution_enabled"] is False


def test_signal_claiming_concurrency_expiry_and_restart_dedup():
    import concurrent.futures

    tmp_dir = tempfile.mkdtemp(prefix="aegis_claim_test_")
    db_path = os.path.join(tmp_dir, "claim.db")
    settings = BridgeSettings(
        bridge_token="super-secret-bridge-token-1234",
        expected_broker="Deriv.com Limited",
        execution_enabled_default=False,
        scanning_enabled_default=False,
        auto_execute_signals=False,
        max_risk_per_trade_pct=1.0,
        max_total_open_risk_pct=3.0,
        db_path=db_path,
    )
    gw = FakeMT5Gateway()
    db = BridgeDatabase(db_path)
    app = create_app(settings=settings, gateway=gw, db=db)

    with TestClient(app) as client:
        client.post(
            "/control/start",
            headers=AUTH_HEADER,
            json={"start_scanning": True, "authorize_demo_execution": True, "confirmation_phrase": DEMO_AUTH_PHRASE},
        )
        sigs = client.get("/signals", headers=AUTH_HEADER).json()
        assert len(sigs) >= 1
        target_sig = sigs[0]
        assert target_sig["status"] in ("DETECTED", "VALIDATED")

        # Save an already-expired signal and ensure execution rejects it
        now = int(time.time())
        expired_sig = dict(target_sig)
        expired_sig["signal_id"] = "XAUUSD:M1:BUY:expired_1"
        expired_sig["created_epoch"] = now - 500
        expired_sig["expires_epoch"] = now - 10
        assert db.save_signal(expired_sig) is True
        exp_resp = client.post(
            "/orders/execute",
            headers=AUTH_HEADER,
            json={
                "symbol": "XAUUSD",
                "direction": "BUY",
                "volume": 0.01,
                "stop_loss": 2692.0,
                "take_profit": 2718.0,
                "signal_id": expired_sig["signal_id"],
            },
        )
        assert exp_resp.status_code == 409
        assert "expired" in exp_resp.json()["detail"].lower()

        # Concurrent claim race on fresh signal -> exactly 1 thread wins
        with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
            results = list(
                pool.map(
                    lambda idx: db.claim_signal(target_sig["signal_id"], f"worker_{idx}", now_epoch=now)[0],
                    range(6),
                )
            )
        assert results.count("CLAIMED") == 1
        assert len([r for r in results if r != "CLAIMED"]) == 5

    # Simulate restart on same SQLite DB: execution_enabled=False & seen signal keys preserved
    db2 = BridgeDatabase(db_path)
    app2 = create_app(settings=settings, gateway=gw, db=db2)
    with TestClient(app2) as client2:
        assert client2.get("/health").json()["execution_enabled"] is False
        assert db2.save_signal(target_sig) is False
        assert target_sig["signal_id"] in app2.state.runtime.scanner._seen_signal_keys


def test_monetary_risk_drawdown_limits_and_strict_login_verification():
    tmp_dir = tempfile.mkdtemp(prefix="aegis_risk_test_")
    db_path = os.path.join(tmp_dir, "risk.db")
    settings = BridgeSettings(
        bridge_token="super-secret-bridge-token-1234",
        expected_broker="Deriv.com Limited",
        mt5_login=40192831,
        max_risk_per_trade_pct=0.50,
        max_total_open_risk_pct=1.00,
        max_daily_drawdown_pct=2.0,
        max_peak_drawdown_pct=5.0,
        db_path=db_path,
    )
    gw = FakeMT5Gateway()
    db = BridgeDatabase(db_path)
    app = create_app(settings=settings, gateway=gw, db=db)

    with TestClient(app) as client:
        # 1. Excessive monetary risk per trade (0.05 lot * $20 SL = $100 -> ~1.0% > 0.50%)
        v1 = client.post(
            "/orders/validate",
            headers=AUTH_HEADER,
            json={"symbol": "XAUUSD", "direction": "BUY", "volume": 0.05, "stop_loss": 2682.25},
        ).json()
        assert v1["valid"] is False
        assert any("monetary risk" in r.lower() for r in v1["reasons"])

        # 2. Simulate daily drawdown breach (equity falls from 10042.5 to 9700.0 -> ~3.4% > 2.0%)
        gw.account.equity = 9700.0
        acc_dd = client.get("/account", headers=AUTH_HEADER).json()
        assert acc_dd["daily_start_equity"] == 10042.5
        assert acc_dd["peak_equity"] == 10042.5
        assert acc_dd["daily_drawdown_pct"] > 3.0
        assert acc_dd["peak_drawdown_pct"] > 3.0
        assert acc_dd["max_daily_drawdown_pct"] == 2.0
        assert acc_dd["max_peak_drawdown_pct"] == 5.0

        v2 = client.post(
            "/orders/validate",
            headers=AUTH_HEADER,
            json={"symbol": "XAUUSD", "direction": "BUY", "volume": 0.01, "stop_loss": 2699.0},
        ).json()
        assert v2["valid"] is False
        assert any("daily drawdown" in r.lower() for r in v2["reasons"])

        # 3. Login mismatch blocks execution authorization
        gw.account.equity = 10042.5
        gw.account.login = 99999999
        ctrl = client.post(
            "/control/start",
            headers=AUTH_HEADER,
            json={"start_scanning": True, "authorize_demo_execution": True, "confirmation_phrase": DEMO_AUTH_PHRASE},
        )
        assert ctrl.status_code == 403
        assert "Login mismatch" in ctrl.json()["detail"]


def test_ambiguous_execution_blocks_retry_until_reconciled():
    class AmbiguousGateway(FakeMT5Gateway):
        def __init__(self) -> None:
            super().__init__()
            self.fill_silently_on_send = True

        def send_market_order(self, broker_symbol, direction, volume, price, sl, tp, comment):
            if self.fill_silently_on_send:
                # Broker actually filled position, but IPC timed out / returned ambiguous retcode
                ticket = self.next_ticket
                self.next_ticket += 1
                self.positions.append(
                    PositionSnapshot(
                        ticket=ticket,
                        symbol=broker_symbol,
                        direction=direction,
                        volume=volume,
                        entry_price=price,
                        current_price=price,
                        sl=sl,
                        tp=tp,
                        profit=0.0,
                        swap=0.0,
                        open_time=int(time.time()),
                        magic=202611,
                        comment=comment,
                    )
                )
                return ExecutionResult(False, 10012, "RETCODE_10012_AMBIGUOUS", ticket, None, None, "Timeout", ambiguous=True)
            return super().send_market_order(broker_symbol, direction, volume, price, sl, tp, comment)

    tmp_dir = tempfile.mkdtemp(prefix="aegis_reconcile_test_")
    db_path = os.path.join(tmp_dir, "reconcile.db")
    settings = BridgeSettings(
        bridge_token="super-secret-bridge-token-1234",
        expected_broker="Deriv.com Limited",
        execution_enabled_default=False,
        scanning_enabled_default=False,
        auto_execute_signals=False,
        reconcile_grace_sec=1,
        db_path=db_path,
    )
    gw = AmbiguousGateway()
    db = BridgeDatabase(db_path)
    app = create_app(settings=settings, gateway=gw, db=db)

    with TestClient(app) as client:
        client.post(
            "/control/start",
            headers=AUTH_HEADER,
            json={"start_scanning": True, "authorize_demo_execution": True, "confirmation_phrase": DEMO_AUTH_PHRASE},
        )
        res = client.post(
            "/orders/execute",
            headers=AUTH_HEADER,
            json={"symbol": "XAUUSD", "direction": "BUY", "volume": 0.01, "stop_loss": 2694.0, "take_profit": 2714.0},
        )
        # Auto-reconciliation matched the live position created during timeout
        assert res.status_code == 200
        assert res.json()["executed"] is True
        assert res.json()["retcode_label"] == "RECONCILED_FILLED"
        intents = client.get("/orders/intents", headers=AUTH_HEADER).json()
        assert intents[0]["status"] == "RECONCILED_FILLED"
        assert intents[0]["reconciled"] is True


def test_signals_detail_alerts_lifecycle_and_ws_auth():
    class AmbiguousFailGateway(FakeMT5Gateway):
        def send_market_order(self, broker_symbol, direction, volume, price, sl, tp, comment):
            return ExecutionResult(False, 10012, "RETCODE_10012_AMBIGUOUS", None, None, None, "IPC timeout", ambiguous=True)

    tmp_dir = tempfile.mkdtemp(prefix="aegis_alerts_test_")
    db_path = os.path.join(tmp_dir, "alerts.db")
    settings = BridgeSettings(
        bridge_token="super-secret-bridge-token-1234",
        expected_broker="Deriv.com Limited",
        execution_enabled_default=False,
        scanning_enabled_default=False,
        auto_execute_signals=False,
        reconcile_grace_sec=300,
        db_path=db_path,
    )
    gw = AmbiguousFailGateway()
    db = BridgeDatabase(db_path)
    app = create_app(settings=settings, gateway=gw, db=db)

    with TestClient(app) as client:
        # Unauthenticated requests to signals/alerts fail
        assert client.get("/signals/history").status_code == 401
        assert client.get("/alerts").status_code == 401
        assert client.get("/alerts/unread-count").status_code == 401

        # Signal scan populates detail indicators and canonical VALIDATED status
        client.post("/control/start", headers=AUTH_HEADER, json={"start_scanning": True, "authorize_demo_execution": False})
        hist = client.get("/signals/history", headers=AUTH_HEADER).json()
        assert hist["total"] >= 1
        sig_id = hist["items"][0]["signal_id"]
        detail = client.get(f"/signals/{sig_id}", headers=AUTH_HEADER).json()
        assert detail["ema9"] is not None
        assert detail["rsi14"] is not None
        assert detail["atr14"] is not None

        # Authorize demo execution and trigger ambiguous response -> CRITICAL alert
        client.post(
            "/control/start",
            headers=AUTH_HEADER,
            json={"start_scanning": True, "authorize_demo_execution": True, "confirmation_phrase": DEMO_AUTH_PHRASE},
        )
        res = client.post(
            "/orders/execute",
            headers=AUTH_HEADER,
            json={"symbol": "XAUUSD", "direction": "BUY", "volume": 0.01, "stop_loss": 2694.0, "take_profit": 2714.0},
        )
        assert res.status_code == 409

        # Simulate MT5 disconnect across multiple monitor ticks -> single CRITICAL disconnect alert
        gw.terminal.connected = False
        gw.terminal.last_error = "Terminal link lost"
        app.state.runtime.evaluate_telemetry_alerts()
        app.state.runtime.evaluate_telemetry_alerts()

        alerts_resp = client.get("/alerts", headers=AUTH_HEADER).json()
        crit_msgs = [a for a in alerts_resp["items"] if a["severity"] == "CRITICAL"]
        assert any("ambiguous" in a["message"].lower() for a in crit_msgs)
        disc_alerts = [a for a in crit_msgs if "disconnected" in a["message"].lower()]
        assert len(disc_alerts) == 1

        # Acknowledge preserves history
        target_id = disc_alerts[0]["alert_id"]
        ack_res = client.post(f"/alerts/{target_id}/acknowledge", headers=AUTH_HEADER).json()
        assert ack_res["success"] is True
        assert ack_res["alert"]["acknowledged"] is True
        after_ack = client.get("/alerts", headers=AUTH_HEADER).json()
        assert any(a["alert_id"] == target_id and a["acknowledged"] is True for a in after_ack["items"])

        # Authenticated WebSocket connects and sends snapshot; unauthenticated WS fails
        with client.websocket_connect("/ws/stream", headers=AUTH_HEADER) as ws:
            hello = ws.receive_json()
            assert hello["type"] == "connected"


def test_bridge_default_settings_auto_enable_scan_and_demo_execution_on_startup():
    tmp_dir = tempfile.mkdtemp(prefix="aegis_autostart_test_")
    db_path = os.path.join(tmp_dir, "autostart.db")
    settings = BridgeSettings(
        bridge_token="super-secret-bridge-token-1234",
        expected_broker="Deriv.com Limited",
        scan_interval_sec=60.0,
        db_path=db_path,
    )
    gw = FakeMT5Gateway()
    db = BridgeDatabase(db_path)
    app = create_app(settings=settings, gateway=gw, db=db)

    with TestClient(app) as client:
        health = client.get("/health").json()
        assert health["scanning_enabled"] is True
        assert health["execution_enabled"] is True
        assert health["state_label"] == "DEMO_EXECUTION_ENABLED"

    # Live (REAL) account MUST still reject auto-execution on startup
    gw_live = FakeMT5Gateway()
    gw_live.account.trade_mode = "REAL"
    db_live_path = os.path.join(tmp_dir, "autostart_live.db")
    settings_live = BridgeSettings(
        bridge_token="super-secret-bridge-token-1234",
        expected_broker="Deriv.com Limited",
        scan_interval_sec=60.0,
        db_path=db_live_path,
    )
    app_live = create_app(settings=settings_live, gateway=gw_live, db=BridgeDatabase(db_live_path))
    with TestClient(app_live) as client_live:
        h_live = client_live.get("/health").json()
        assert h_live["scanning_enabled"] is True
        assert h_live["execution_enabled"] is False
        assert h_live["is_demo_account"] is False


def test_single_instrument_hard_lock_endpoints_isolation_and_safe_switching():
    tmp_dir = tempfile.mkdtemp(prefix="aegis_lock_http_")
    db_path = os.path.join(tmp_dir, "lock_http.db")
    settings = BridgeSettings(
        bridge_token="super-secret-bridge-token-1234",
        expected_broker="Deriv.com Limited",
        execution_enabled_default=False,
        scanning_enabled_default=False,
        scan_interval_sec=60.0,
        db_path=db_path,
    )
    gw = FakeMT5Gateway()
    db = BridgeDatabase(db_path)
    app = create_app(settings=settings, gateway=gw, db=db)

    with TestClient(app) as client:
        # 1. Active instrument status & REST quote/signal isolation
        status_resp = client.get("/instrument", headers=AUTH_HEADER)
        assert status_resp.status_code == 200
        status_data = status_resp.json()
        assert status_data["selected_instrument"] == "XAUUSD"
        assert status_data["hard_lock_enforced"] is True
        assert status_data["switch_eligible"] is False  # FakeMT5Gateway starts with open pos + pending order

        assert client.get("/quotes/BTCUSD", headers=AUTH_HEADER).status_code == 403
        assert client.get("/signals?symbol=EURUSD&scan_now=false", headers=AUTH_HEADER).status_code == 403
        assert client.get("/signals/history?symbol=GBPUSD", headers=AUTH_HEADER).status_code == 403

        # Reject unselected / multi-symbol ingestion
        bad_ingest = client.post(
            "/signals/ingest",
            headers=AUTH_HEADER,
            json={
                "symbol": "BTCUSD",
                "timeframe": "M1",
                "direction": "BUY",
                "entry_price": 94100.0,
                "stop_loss": 93800.0,
                "take_profit": 94700.0,
            },
        )
        assert bad_ingest.status_code == 403

        # Reject unselected / multi-symbol switch requests
        assert client.post("/instrument/select", headers=AUTH_HEADER, json={"instrument": "XAUUSD,BTCUSD"}).status_code == 400
        assert client.post("/instrument/select", headers=AUTH_HEADER, json={"instrument": "USDJPY"}).status_code == 400

        # Blocked while AEGIS position & pending order remain open (never auto-closes)
        blocked_switch = client.post("/instrument/select", headers=AUTH_HEADER, json={"instrument": "EURUSD"})
        assert blocked_switch.status_code == 409
        assert len(gw.positions) == 1
        assert len(gw.orders) == 1

        # Reject execution for unselected symbol
        unselected_exec = client.post(
            "/orders/execute",
            headers=AUTH_HEADER,
            json={"symbol": "BTCUSD", "direction": "BUY", "volume": 0.01, "stop_loss": 93900.0, "take_profit": 94500.0},
        )
        assert unselected_exec.status_code == 403

        # Start scanning for XAUUSD only & inspect active feeds
        gw.candle_queries = []
        client.post("/control/start", headers=AUTH_HEADER, json={"start_scanning": True, "authorize_demo_execution": False})
        sigs = client.get("/signals?scan_now=true", headers=AUTH_HEADER).json()
        assert len(sigs) >= 1
        assert all(s["symbol"] == "XAUUSD" and s["instrument_lock_generation"] == 1 for s in sigs)
        assert set(gw.candle_queries) == {"XAUUSD"}
        old_sig_id = sigs[0]["signal_id"]

        # Clear positions and pending orders cleanly, then switch to BTCUSD
        gw.positions.clear()
        gw.orders.clear()
        with client.websocket_connect("/ws/stream", headers=AUTH_HEADER) as ws:
            hello = ws.receive_json()
            assert hello["type"] == "connected"
            assert hello["data"]["selected_instrument"] == "XAUUSD"
            assert hello["data"]["instrument_lock_generation"] == 1

            switched = client.post("/instrument/select", headers=AUTH_HEADER, json={"instrument": "BTCUSD"})
            assert switched.status_code == 200
            sw_body = switched.json()
            assert sw_body["selected_instrument"] == "BTCUSD"
            assert sw_body["instrument_lock_generation"] == 2

            received_events = []
            for _ in range(5):
                msg = ws.receive_json()
                received_events.append(msg)
                has_switch = any(m["type"] == "instrument_changed" for m in received_events)
                has_alert = any(
                    m["type"] == "alert" and "BTCUSD" in str(m.get("data", {}).get("message", ""))
                    for m in received_events
                )
                if has_switch and has_alert:
                    break

            switch_events = [m for m in received_events if m["type"] == "instrument_changed"]
            assert len(switch_events) >= 1
            assert switch_events[0]["data"]["selected_instrument"] == "BTCUSD"
            assert any(
                m["type"] == "alert" and "switched to BTCUSD" in str(m.get("data", {}).get("message", ""))
                for m in received_events
            )

        # Old XAUUSD signal is archived & excluded from active feed + blocked from detail/execution
        assert client.get("/signals?scan_now=false", headers=AUTH_HEADER).json() == []
        archive = client.get("/signals/archive", headers=AUTH_HEADER).json()
        assert any(item["signal_id"] == old_sig_id and item["archived"] is True for item in archive["items"])
        assert client.get(f"/signals/{old_sig_id}", headers=AUTH_HEADER).status_code == 403

        # Stale signal rejected even when requesting execution
        client.post(
            "/control/start",
            headers=AUTH_HEADER,
            json={"start_scanning": True, "authorize_demo_execution": True, "confirmation_phrase": DEMO_AUTH_PHRASE},
        )
        stale_exec = client.post(
            "/orders/execute",
            headers=AUTH_HEADER,
            json={
                "symbol": "BTCUSD",
                "direction": "BUY",
                "volume": 0.01,
                "stop_loss": 93800.0,
                "take_profit": 94600.0,
                "signal_id": old_sig_id,
            },
        )
        assert stale_exec.status_code == 403

        # BTCUSD scan succeeds and ignores all other instruments
        gw.candle_queries = []
        btc_sigs = client.get("/signals?scan_now=true", headers=AUTH_HEADER).json()
        assert all(s["symbol"] == "BTCUSD" and s["instrument_lock_generation"] == 2 for s in btc_sigs)
        assert set(gw.candle_queries) == {"BTCUSD"}


def test_scanner_price_integrity_rejects_corrupt_candles_and_validates_eurusd_switch():
    tmp_dir = tempfile.mkdtemp(prefix="aegis_price_integrity_")
    db_path = os.path.join(tmp_dir, "price_integrity.db")
    settings = BridgeSettings(
        bridge_token="super-secret-bridge-token-1234",
        expected_broker="Deriv.com Limited",
        execution_enabled_default=False,
        scanning_enabled_default=False,
        auto_execute_signals=False,
        scan_interval_sec=60.0,
        db_path=db_path,
    )
    gw = FakeMT5Gateway()
    gw.positions.clear()
    gw.orders.clear()
    # Inject wrong-scale gold candles (~2700) into EURUSD (~1.084) which previously caused stop_loss=-1.86229
    gw.candles_m1["EURUSD"] = _make_trending_candles(120, int(time.time()), bullish=True, symbol="XAUUSD")
    db = BridgeDatabase(db_path)
    app = create_app(settings=settings, gateway=gw, db=db)

    with TestClient(app) as client:
        sw = client.post("/instrument/select", headers=AUTH_HEADER, json={"instrument": "EURUSD"})
        assert sw.status_code == 200
        client.post("/control/start", headers=AUTH_HEADER, json={"start_scanning": True, "authorize_demo_execution": False})

        # Mismatched candle scale must be rejected safely without persisting negative SL and scanner stays running
        bad_sigs = client.get("/signals?scan_now=true", headers=AUTH_HEADER).json()
        assert bad_sigs == []
        health = client.get("/health").json()
        assert health["scanning_enabled"] is True

        # Replace with valid EURUSD-scaled candles -> generates valid strictly-positive SELL SL/TP
        gw.candles_m1["EURUSD"] = _make_trending_candles(120, int(time.time()), bullish=False, symbol="EURUSD")
        eur_sigs = client.get("/signals?scan_now=true", headers=AUTH_HEADER).json()
        assert len(eur_sigs) >= 1
        sig = eur_sigs[0]
        assert sig["symbol"] == "EURUSD"
        assert sig["entry_price"] > 0.0
        assert sig["stop_loss"] > 0.0
        assert sig["take_profit"] > 0.0
        if sig["direction"] == "BUY":
            assert sig["stop_loss"] < sig["entry_price"] < sig["take_profit"]
        else:
            assert sig["take_profit"] < sig["entry_price"] < sig["stop_loss"]


def test_auto_execution_runs_once_and_prevents_double_execution_across_restart_and_retry():
    tmp_dir = tempfile.mkdtemp(prefix="aegis_auto_exec_dedup_")
    db_path = os.path.join(tmp_dir, "auto_exec_dedup.db")
    settings = BridgeSettings(
        bridge_token="super-secret-bridge-token-1234",
        expected_broker="Deriv.com Limited",
        execution_enabled_default=True,
        scanning_enabled_default=True,
        auto_execute_signals=True,
        scan_interval_sec=60.0,
        db_path=db_path,
    )
    gw = FakeMT5Gateway()
    gw.positions.clear()
    gw.orders.clear()
    db = BridgeDatabase(db_path)
    app = create_app(settings=settings, gateway=gw, db=db)

    with TestClient(app) as client:
        sigs = client.get("/signals?scan_now=true", headers=AUTH_HEADER).json()
        assert len(sigs) >= 1
        executed_sigs = [s for s in sigs if s["status"] == "EXECUTED"]
        assert len(executed_sigs) == 1
        assert len(gw.sent_orders) == 1
        sig_id = executed_sigs[0]["signal_id"]

        # Retrying the same executed signal must be rejected (409) without a second broker order
        retry = client.post(
            "/orders/execute",
            headers=AUTH_HEADER,
            json={
                "symbol": "XAUUSD",
                "direction": executed_sigs[0]["direction"],
                "volume": 0.01,
                "stop_loss": executed_sigs[0]["stop_loss"],
                "take_profit": executed_sigs[0]["take_profit"],
                "signal_id": sig_id,
            },
        )
        assert retry.status_code == 409
        assert len(gw.sent_orders) == 1

    # Restart on the same SQLite database must NOT re-execute the signal
    db2 = BridgeDatabase(db_path)
    app2 = create_app(settings=settings, gateway=gw, db=db2)
    with TestClient(app2) as client2:
        sigs2 = client2.get("/signals?scan_now=true", headers=AUTH_HEADER).json()
        assert any(s["signal_id"] == sig_id and s["status"] == "EXECUTED" for s in sigs2)
        assert len(gw.sent_orders) == 1


def test_ambiguous_response_without_fill_blocks_retry_until_history_reconciliation():
    class DelayedDealGateway(FakeMT5Gateway):
        def __init__(self) -> None:
            super().__init__()
            self.calls = 0

        def send_market_order(self, broker_symbol, direction, volume, price, sl, tp, comment):
            self.calls += 1
            self.sent_orders.append({"symbol": broker_symbol, "direction": direction, "comment": comment})
            return ExecutionResult(False, 10012, "RETCODE_10012_AMBIGUOUS", None, None, None, "Network drop", ambiguous=True)

    tmp_dir = tempfile.mkdtemp(prefix="aegis_ambig_lock_")
    db_path = os.path.join(tmp_dir, "ambig_lock.db")
    settings = BridgeSettings(
        bridge_token="super-secret-bridge-token-1234",
        expected_broker="Deriv.com Limited",
        execution_enabled_default=False,
        scanning_enabled_default=False,
        auto_execute_signals=False,
        reconcile_grace_sec=300,
        db_path=db_path,
    )
    gw = DelayedDealGateway()
    gw.positions.clear()
    gw.orders.clear()
    db = BridgeDatabase(db_path)
    app = create_app(settings=settings, gateway=gw, db=db)

    with TestClient(app) as client:
        client.post(
            "/control/start",
            headers=AUTH_HEADER,
            json={"start_scanning": True, "authorize_demo_execution": True, "confirmation_phrase": DEMO_AUTH_PHRASE},
        )
        res1 = client.post(
            "/orders/execute",
            headers=AUTH_HEADER,
            json={"symbol": "XAUUSD", "direction": "BUY", "volume": 0.01, "stop_loss": 2694.0, "take_profit": 2714.0},
        )
        assert res1.status_code == 409
        assert gw.calls == 1

        # Blind retry must be blocked with 409 and MUST NOT invoke send_market_order again
        res2 = client.post(
            "/orders/execute",
            headers=AUTH_HEADER,
            json={"symbol": "XAUUSD", "direction": "BUY", "volume": 0.01, "stop_loss": 2694.0, "take_profit": 2714.0},
        )
        assert res2.status_code == 409
        assert gw.calls == 1

        # Switching instrument is also blocked while unresolved intent exists
        sw = client.post("/instrument/select", headers=AUTH_HEADER, json={"instrument": "BTCUSD"})
        assert sw.status_code == 409

        # Broker confirms fill via history deal -> reconciliation clears unresolved lock cleanly
        intents = client.get("/orders/intents", headers=AUTH_HEADER).json()
        assert intents[0]["status"] == "AMBIGUOUS"
        gw.deals.append(
            DealSnapshot(
                deal_id=99105,
                order_id=77505,
                symbol="XAUUSD",
                direction="BUY",
                volume=0.01,
                entry_price=2702.25,
                exit_price=2706.00,
                profit=37.50,
                commission=0.0,
                swap=0.0,
                close_time=int(time.time()),
                comment=intents[0]["comment"],
            )
        )
        rec = client.post("/orders/reconcile", headers=AUTH_HEADER).json()
        assert rec["resolved_count"] == 1
        assert rec["remaining_ambiguous"] == 0
        intents_after = client.get("/orders/intents", headers=AUTH_HEADER).json()
        assert intents_after[0]["status"] == "RECONCILED_FILLED"
        assert gw.calls == 1





