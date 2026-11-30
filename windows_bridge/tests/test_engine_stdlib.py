from __future__ import annotations

import concurrent.futures
import os
import sys
import tempfile
import time
import types
import unittest
from pathlib import Path

BRIDGE_ROOT = Path(__file__).resolve().parent.parent
if str(BRIDGE_ROOT) not in sys.path:
    sys.path.insert(0, str(BRIDGE_ROOT))

# Direct stdlib-safe imports of database, config, and mt5_adapter
from app.config import BridgeSettings
from app.database import BridgeDatabase
from app.mt5_adapter import (
    AccountSnapshot,
    CandleSnapshot,
    PositionSnapshot,
    QuoteSnapshot,
    RealMetaTrader5Gateway,
    SymbolSpecSnapshot,
)


def _ensure_pydantic_shim_for_unit_tests() -> None:
    """Allow importing risk_and_signals in minimal stdlib-only Python containers."""
    if "pydantic" in sys.modules:
        return
    try:
        import pydantic  # noqa: F401
        return
    except ImportError:
        pass

    mod = types.ModuleType("pydantic")

    class _FieldSpec:
        def __init__(self, default=None, default_factory=None, gt=None, ge=None, le=None):
            self.default = default
            self.default_factory = default_factory
            self.gt = gt
            self.ge = ge
            self.le = le

    class _BaseModel:
        model_fields: dict = {}
        _field_specs: dict = {}

        def __init__(self, **kwargs):
            for fname, spec in self._field_specs.items():
                if fname not in kwargs:
                    val = spec.default_factory() if spec.default_factory is not None else spec.default
                    setattr(self, fname, val)
            for k, v in kwargs.items():
                spec = self._field_specs.get(k)
                if spec is not None and v is not None and isinstance(v, (int, float)):
                    if spec.gt is not None and not (v > spec.gt):
                        raise ValueError(f"{k} must be > {spec.gt}, got {v}")
                    if spec.ge is not None and not (v >= spec.ge):
                        raise ValueError(f"{k} must be >= {spec.ge}, got {v}")
                    if spec.le is not None and not (v <= spec.le):
                        raise ValueError(f"{k} must be <= {spec.le}, got {v}")
                setattr(self, k, v)

        def __init_subclass__(cls, **kwargs):
            super().__init_subclass__(**kwargs)
            ann = {}
            specs = {}
            for base in reversed(cls.__mro__):
                ann.update(getattr(base, "__annotations__", {}))
                specs.update(getattr(base, "_field_specs", {}))
            for k in ann:
                if k in cls.__dict__:
                    attr_val = cls.__dict__[k]
                    if isinstance(attr_val, _FieldSpec):
                        specs[k] = attr_val
                        resolved = attr_val.default_factory() if attr_val.default_factory is not None else attr_val.default
                        setattr(cls, k, resolved)
                elif not hasattr(cls, k):
                    setattr(cls, k, None)
            cls.model_fields = ann
            cls._field_specs = specs

        def model_dump(self):
            return {k: getattr(self, k, None) for k in self.model_fields}

    def _field(*args, default=None, default_factory=None, gt=None, ge=None, le=None, **kwargs):
        return _FieldSpec(default=default, default_factory=default_factory, gt=gt, ge=ge, le=le)

    def _field_validator(*args, **kwargs):
        def _dec(fn):
            return fn
        return _dec

    mod.BaseModel = _BaseModel
    mod.Field = _field
    mod.field_validator = _field_validator
    sys.modules["pydantic"] = mod


_ensure_pydantic_shim_for_unit_tests()
from app.config import SUPPORTED_INSTRUMENTS, validate_single_instrument  # noqa: E402
from app.mt5_adapter import (  # noqa: E402
    DealSnapshot,
    ExecutionResult,
    OrderSnapshot,
    TerminalSnapshot,
)
from app.risk_and_signals import (  # noqa: E402
    SignalScanner,
    calculate_monetary_risk,
    validate_order_safety,
    verify_broker_and_server,
)
from app.schemas import OrderExecuteRequest, OrderValidationRequest  # noqa: E402


def _ensure_fastapi_shim_for_unit_tests() -> None:
    """Allow importing app.main.BridgeRuntime in minimal stdlib-only Python containers."""
    if "fastapi" in sys.modules:
        return
    try:
        import fastapi  # noqa: F401
        return
    except ImportError:
        pass

    fa = types.ModuleType("fastapi")
    fa_sec = types.ModuleType("fastapi.security")

    class _HTTPException(Exception):
        def __init__(self, status_code: int = 400, detail: str = "", headers=None):
            super().__init__(detail)
            self.status_code = status_code
            self.detail = detail
            self.headers = headers

    class _Status:
        HTTP_400_BAD_REQUEST = 400
        HTTP_401_UNAUTHORIZED = 401
        HTTP_403_FORBIDDEN = 403
        HTTP_404_NOT_FOUND = 404
        HTTP_409_CONFLICT = 409
        HTTP_502_BAD_GATEWAY = 502
        HTTP_503_SERVICE_UNAVAILABLE = 503
        WS_1008_POLICY_VIOLATION = 1008
        WS_1013_TRY_AGAIN_LATER = 1013

    class _DummyRouter:
        def __init__(self, *args, **kwargs):
            self.state = types.SimpleNamespace()

        def _dec(self, *args, **kwargs):
            return lambda fn: fn

        get = post = websocket = _dec

    fa.Depends = lambda x=None: x
    fa.FastAPI = _DummyRouter
    fa.HTTPException = _HTTPException
    fa.Query = lambda *args, default=None, **kwargs: default
    fa.Request = object
    fa.WebSocket = object
    fa.WebSocketDisconnect = Exception
    fa.status = _Status

    class _HTTPBearer:
        def __init__(self, *args, **kwargs):
            pass

    fa_sec.HTTPAuthorizationCredentials = object
    fa_sec.HTTPBearer = _HTTPBearer

    sys.modules["fastapi"] = fa
    sys.modules["fastapi.security"] = fa_sec


_ensure_fastapi_shim_for_unit_tests()
from app.main import BridgeRuntime  # noqa: E402


class RecordingBroadcaster:
    def __init__(self) -> None:
        self.events = []

    def publish(self, event_type: str, data) -> None:
        self.events.append((event_type, data))


class MockMT5Gateway:
    """In-memory deterministic MT5 stub strictly for offline automated tests."""

    def __init__(self, trade_mode: str = "DEMO") -> None:
        now = int(time.time())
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
            equity=10000.0,
            margin=0.0,
            free_margin=10000.0,
            margin_level=10000.0,
            leverage=500,
            trade_allowed=True,
            expert_allowed=True,
            trade_mode=trade_mode,
        )
        self.specs = {
            "XAUUSD": SymbolSpecSnapshot("XAUUSD", "XAUUSD", True, 2, 0.01, 20.0, 100.0, 0.01, 20.0, 0.01, 0.01, 1.0, 10, "FULL", True),
            "BTCUSD": SymbolSpecSnapshot("BTCUSD", "BTCUSD", True, 2, 0.01, 45.0, 1.0, 0.01, 10.0, 0.01, 0.01, 0.01, 20, "FULL", True),
            "EURUSD": SymbolSpecSnapshot("EURUSD", "EURUSD", True, 5, 0.00001, 12.0, 100000.0, 0.01, 50.0, 0.01, 0.00001, 1.0, 5, "FULL", True),
            "GBPUSD": SymbolSpecSnapshot("GBPUSD", "GBPUSD", True, 5, 0.00001, 15.0, 100000.0, 0.01, 50.0, 0.01, 0.00001, 1.0, 5, "FULL", True),
        }
        self.quotes = {
            "XAUUSD": QuoteSnapshot("XAUUSD", "XAUUSD", 2700.00, 2700.20, 20.0, 2, now, self.specs["XAUUSD"]),
            "BTCUSD": QuoteSnapshot("BTCUSD", "BTCUSD", 94100.00, 94100.45, 45.0, 2, now, self.specs["BTCUSD"]),
            "EURUSD": QuoteSnapshot("EURUSD", "EURUSD", 1.08400, 1.08412, 12.0, 5, now, self.specs["EURUSD"]),
            "GBPUSD": QuoteSnapshot("GBPUSD", "GBPUSD", 1.26500, 1.26515, 15.0, 5, now, self.specs["GBPUSD"]),
        }
        self.candles = {
            sym: self._make_candles(now, bullish=(sym != "EURUSD"), symbol=sym)
            for sym in SUPPORTED_INSTRUMENTS
        }
        self.positions: list[PositionSnapshot] = []
        self.pending_orders: list[OrderSnapshot] = []
        self.deals: list[DealSnapshot] = []
        self.sent_orders: list[dict] = []
        self.candle_calls: list[str] = []
        self.close_calls: list[int] = []
        self.next_ticket = 90001

    @staticmethod
    def _make_candles(now: int, bullish: bool = True, symbol: str = "XAUUSD") -> list[CandleSnapshot]:
        rows = []
        sym = symbol.upper().strip()
        if sym == "EURUSD":
            scale, digits, anchor = 0.0002, 5, 1.08400
            p = (anchor - 0.00520) if bullish else (anchor + 0.00520)
        elif sym == "GBPUSD":
            scale, digits, anchor = 0.0002, 5, 1.26500
            p = (anchor - 0.00520) if bullish else (anchor + 0.00520)
        elif sym == "BTCUSD":
            scale, digits, anchor = 30.0, 2, 94100.00
            p = (anchor - 780.0) if bullish else (anchor + 780.0)
        else:
            scale, digits = 1.0, 2
            p = 2650.0 if bullish else 2700.0
        sign = 1.0 if bullish else -1.0
        for i in range(120):
            if i >= 118:
                step = 1.2 * scale * sign
            elif i % 2 == 1:
                step = -0.85 * scale * sign
            else:
                step = 1.25 * scale * sign
            o = p
            c = p + step
            rows.append(
                CandleSnapshot(
                    time=now - ((120 - i) * 60),
                    open=round(o, digits),
                    high=round(max(o, c) + (0.5 * scale), digits),
                    low=round(min(o, c) - (0.4 * scale), digits),
                    close=round(c, digits),
                    tick_volume=150 + i,
                )
            )
            p = c
        return rows

    def ensure_connected(self) -> TerminalSnapshot:
        return self.terminal

    def shutdown(self) -> None:
        pass

    def get_account(self):
        return self.account if self.terminal.connected else None

    def resolve_symbol(self, requested_symbol: str):
        if not self.terminal.connected:
            return None
        spec = self.specs.get(requested_symbol.upper().strip())
        if spec is None or not spec.available:
            return None
        return spec.broker_symbol

    def list_available_symbols(self):
        return list(self.specs.values()) if self.terminal.connected else []

    def get_quote(self, requested_symbol: str):
        if not self.terminal.connected:
            return None
        key = requested_symbol.upper().strip()
        spec = self.specs.get(key)
        if spec is None or not spec.available:
            return None
        return self.quotes.get(key)

    def get_candles(self, broker_symbol: str, timeframe: str, count: int):
        if not self.terminal.connected:
            return []
        self.candle_calls.append(broker_symbol)
        return self.candles.get(broker_symbol, [])[-count:]

    def get_positions(self):
        return list(self.positions) if self.terminal.connected else []

    def get_pending_orders(self):
        return list(self.pending_orders) if self.terminal.connected else []

    def get_history_deals(self, days: int = 7):
        return list(self.deals) if self.terminal.connected else []

    def send_market_order(self, broker_symbol, direction, volume, price, sl, tp, comment):
        if not self.terminal.connected:
            return ExecutionResult(False, -1, "TERMINAL_UNAVAILABLE", None, None, None, "Disconnected")
        ticket = self.next_ticket
        self.next_ticket += 1
        self.sent_orders.append({"ticket": ticket, "symbol": broker_symbol, "direction": direction, "volume": volume})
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
        return ExecutionResult(True, 10009, "TRADE_RETCODE_DONE", ticket, ticket + 100, price, "Executed")

    def close_position(self, ticket: int, comment: str):
        self.close_calls.append(ticket)
        for i, pos in enumerate(self.positions):
            if pos.ticket == ticket:
                self.positions.pop(i)
                return ExecutionResult(True, 10009, "TRADE_RETCODE_DONE", ticket, ticket + 200, pos.current_price, "Closed")
        return ExecutionResult(False, 404, "POSITION_NOT_FOUND", ticket, None, None, "Not found")


class BridgeEngineStdlibTests(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp_dir = tempfile.mkdtemp(prefix="aegis_stdlib_test_")
        self.db_path = os.path.join(self.tmp_dir, "bridge_test.db")
        self.settings = BridgeSettings(
            bridge_token="test-token-123456",
            expected_broker="Deriv.com Limited",
            mt5_server="Deriv-Server-Actual-01",
            mt5_login=40192831,
            operating_mode="DEMO_ONLY",
            max_concurrent_positions=3,
            max_total_exposure_lots=0.30,
            max_risk_per_trade_pct=0.50,
            max_total_open_risk_pct=1.00,
            max_daily_drawdown_pct=2.0,
            max_peak_drawdown_pct=5.0,
            min_margin_level_pct=150.0,
            max_spread_points=85.0,
            max_quote_age_sec=15,
            duplicate_order_window_sec=30,
            reconcile_grace_sec=15,
            db_path=self.db_path,
        )
        self.db = BridgeDatabase(self.db_path)

    def tearDown(self) -> None:
        self.db.close()

    def _account(self, equity: float = 10000.0, trade_mode: str = "DEMO", company: str = "Deriv.com Limited") -> AccountSnapshot:
        return AccountSnapshot(
            login=40192831,
            company=company,
            server="Deriv-Server-Actual-01",
            currency="USD",
            balance=10000.0,
            equity=equity,
            margin=100.0,
            free_margin=max(0.0, equity - 100.0),
            margin_level=(equity / 100.0) * 100.0,
            leverage=500,
            trade_allowed=True,
            expert_allowed=True,
            trade_mode=trade_mode,
        )

    def _quote(self, now: int) -> QuoteSnapshot:
        spec = SymbolSpecSnapshot(
            requested_symbol="XAUUSD",
            broker_symbol="XAUUSD",
            available=True,
            digits=2,
            point=0.01,
            spread_points=20.0,
            contract_size=100.0,
            volume_min=0.01,
            volume_max=20.0,
            volume_step=0.01,
            tick_size=0.01,
            tick_value=1.0,
            stops_level=10,
            trade_mode="FULL",
            session_open=True,
        )
        return QuoteSnapshot(
            requested_symbol="XAUUSD",
            broker_symbol="XAUUSD",
            bid=2700.00,
            ask=2700.20,
            spread_points=20.0,
            digits=2,
            tick_epoch=now,
            spec=spec,
        )

    def test_atomic_signal_claiming_concurrency_and_expiry(self) -> None:
        now = int(time.time())
        sig = {
            "signal_id": "XAUUSD:M1:BUY:1001",
            "symbol": "XAUUSD",
            "timeframe": "M1",
            "direction": "BUY",
            "entry_price": 2700.2,
            "stop_loss": 2695.2,
            "take_profit": 2709.2,
            "risk_reward_ratio": 1.8,
            "strategy": "EMA_MOMENTUM_ATR_V1",
            "confidence": 0.85,
            "regime": "STRONG_BULLISH",
            "rationale": "Test alignment",
            "candle_epoch": now - 60,
            "created_epoch": now,
            "expires_epoch": now + 180,
            "execution_status": "SCAN_ONLY",
        }
        self.assertTrue(self.db.save_signal(sig))
        # Second save_signal must NOT overwrite existing row
        sig_copy = dict(sig)
        sig_copy["confidence"] = 0.11
        self.assertFalse(self.db.save_signal(sig_copy))

        with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
            statuses = list(
                pool.map(
                    lambda idx: self.db.claim_signal(sig["signal_id"], f"thread_{idx}", now_epoch=now)[0],
                    range(8),
                )
            )
        self.assertEqual(statuses.count("CLAIMED"), 1)
        self.assertEqual(len([s for s in statuses if s != "CLAIMED"]), 7)

        # Expired signal transitions cleanly to EXPIRED and cannot be claimed
        exp = dict(sig)
        exp["signal_id"] = "XAUUSD:M1:BUY:expired"
        exp["expires_epoch"] = now - 5
        self.assertTrue(self.db.save_signal(exp))
        claim_status, row = self.db.claim_signal(exp["signal_id"], "worker", now_epoch=now)
        self.assertEqual(claim_status, "EXPIRED")
        self.assertIsNotNone(row)
        self.assertEqual(row["execution_status"], "EXPIRED")

    def test_persistent_dedup_duplicate_cooldown_and_equity_state_across_restart(self) -> None:
        now = int(time.time())
        candles = []
        p = 2650.0
        for i in range(60):
            o = p
            if i == 59:
                step = 1.1
            elif i % 3 == 1:
                step = -0.8
            else:
                step = 1.0
            c = p + step
            candles.append(
                CandleSnapshot(
                    time=now - ((60 - i) * 60),
                    open=o,
                    high=max(o, c) + 0.5,
                    low=min(o, c) - 0.4,
                    close=c,
                )
            )
            p = c
        scanner1 = SignalScanner(self.settings)
        q = self._quote(now)
        s1 = scanner1.scan_symbol(q, candles, timeframe="M1", now_epoch=now)
        self.assertIsNotNone(s1)
        self.assertTrue(self.db.save_signal(s1.model_dump()))

        # Simulate restart: new scanner seeded from SQLite must ignore already persisted signal
        scanner2 = SignalScanner(self.settings)
        scanner2.seed_seen_keys(self.db.get_known_signal_keys())
        self.assertIsNone(scanner2.scan_symbol(q, candles, timeframe="M1", now_epoch=now))

        # Persistent duplicate cooldown via execution_intents / execution_audit
        self.db.create_intent(
            intent_id="int_1",
            signal_id=s1.signal_id,
            symbol="XAUUSD",
            direction="BUY",
            volume=0.01,
            requested_sl=2695.0,
            requested_tp=2710.0,
            comment="AEGIS_M1_int_1",
            status="EXECUTED",
            now_epoch=now,
        )
        recent = self.db.get_recent_execution_timestamps(self.settings.duplicate_order_window_sec, now_epoch=now + 5)
        self.assertIn("XAUUSD:BUY", recent)

        # Daily start & peak equity survive restarts
        daily1, peak1 = self.db.sync_equity_state("40192831:Deriv-Server-Actual-01", "2026-11-27", 10000.0, now)
        self.assertEqual((daily1, peak1), (10000.0, 10000.0))
        daily2, peak2 = self.db.sync_equity_state("40192831:Deriv-Server-Actual-01", "2026-11-27", 10600.0, now + 60)
        self.assertEqual((daily2, peak2), (10000.0, 10600.0))

        self.db.close()
        reopened = BridgeDatabase(self.db_path)
        daily3, peak3 = reopened.sync_equity_state("40192831:Deriv-Server-Actual-01", "2026-11-27", 9900.0, now + 120)
        self.assertEqual((daily3, peak3), (10000.0, 10600.0))
        reopened.close()
        self.db = BridgeDatabase(self.db_path)

    def test_strict_broker_server_login_and_monetary_drawdown_risk_validation(self) -> None:
        now = int(time.time())
        q = self._quote(now)

        # Reject Deriv (SVG) LLC and short fragments
        b_ok, _, _, reasons = verify_broker_and_server(self._account(company="Deriv (SVG) LLC"), self.settings)
        self.assertFalse(b_ok)
        self.assertTrue(any("Broker mismatch" in r for r in reasons))

        b_short, _, _, _ = verify_broker_and_server(self._account(company="Deriv"), self.settings)
        self.assertFalse(b_short)

        # Reject LIVE/REAL account
        _, _, d_ok, d_reasons = verify_broker_and_server(self._account(trade_mode="REAL"), self.settings)
        self.assertFalse(d_ok)
        self.assertTrue(any("Live-account" in r for r in d_reasons))

        # Verify monetary SL risk math: entry=2700.20, sl=2695.20 -> $5/pt * 0.01 lot = $5.00 (0.05%)
        risk_amt = calculate_monetary_risk(2700.20, 2695.20, 0.01, q.spec)
        self.assertEqual(risk_amt, 5.0)

        # Valid order within all monetary & drawdown bounds
        req_ok = OrderValidationRequest(symbol="XAUUSD", direction="BUY", volume=0.01, stop_loss=2695.20, take_profit=2710.20)
        res_ok = validate_order_safety(
            req=req_ok,
            account=self._account(equity=10000.0),
            quote=q,
            positions=[],
            settings=self.settings,
            execution_enabled=True,
            recent_orders={},
            now_epoch=now,
            daily_start_equity=10000.0,
            peak_equity=10000.0,
        )
        self.assertTrue(res_ok.valid)

        # Unresolved ambiguous intent blocks validation
        res_amb = validate_order_safety(
            req=req_ok,
            account=self._account(equity=10000.0),
            quote=q,
            positions=[],
            settings=self.settings,
            execution_enabled=True,
            recent_orders={},
            now_epoch=now,
            unresolved_intents=[{"intent_id": "int_pending"}],
        )
        self.assertFalse(res_amb.valid)
        self.assertTrue(any("reconciliation" in r.lower() for r in res_amb.reasons))

        # Peak equity drawdown > 5% blocks validation even if daily drawdown is 0%
        res_peak = validate_order_safety(
            req=req_ok,
            account=self._account(equity=9400.0),
            quote=q,
            positions=[],
            settings=self.settings,
            execution_enabled=True,
            recent_orders={},
            now_epoch=now,
            daily_start_equity=9400.0,
            peak_equity=10000.0,
        )
        self.assertFalse(res_peak.valid)
        self.assertTrue(any("peak equity drawdown" in r.lower() for r in res_peak.reasons))

    def test_mt5_history_deals_pairs_entry_in_price_correctly(self) -> None:
        class FakeMT5Module:
            TIMEFRAME_M1 = 1
            ACCOUNT_TRADE_MODE_DEMO = 0
            ACCOUNT_TRADE_MODE_CONTEST = 1

            @staticmethod
            def initialize(**kwargs):
                return True

            @staticmethod
            def terminal_info():
                return types.SimpleNamespace(connected=True, name="MT5", build=4620, trade_allowed=True)

            @staticmethod
            def history_deals_get(start, end):
                now_ts = int(time.time())
                # Opening DEAL_ENTRY_IN (entry=0, BUY at 2685.50) + closing DEAL_ENTRY_OUT (entry=1, SELL at 2692.25)
                d_in = types.SimpleNamespace(
                    ticket=1001, order=5001, position_id=8001, entry=0, type=0,
                    symbol="XAUUSD", volume=0.02, price=2685.50, profit=0.0,
                    commission=-0.20, swap=0.0, time=now_ts - 600, comment="AEGIS_IN"
                )
                d_out = types.SimpleNamespace(
                    ticket=1002, order=5002, position_id=8001, entry=1, type=1,
                    symbol="XAUUSD", volume=0.02, price=2692.25, profit=135.0,
                    commission=-0.20, swap=-0.10, time=now_ts - 60, comment="AEGIS_OUT"
                )
                return [d_in, d_out]

        gw = RealMetaTrader5Gateway(self.settings)
        gw._mt5 = FakeMT5Module()
        gw._initialized = True
        deals = gw.get_history_deals(days=7)
        self.assertEqual(len(deals), 1)
        self.assertEqual(deals[0].entry_price, 2685.50)
        self.assertEqual(deals[0].exit_price, 2692.25)
        self.assertEqual(deals[0].direction, "BUY")
        self.assertEqual(deals[0].profit, 135.0)

    def test_signal_telemetry_filtering_pagination_and_status_transitions(self) -> None:
        now = int(time.time())
        sig_row = {
            "signal_id": "XAUUSD:M1:BUY:2002",
            "symbol": "XAUUSD",
            "timeframe": "M1",
            "direction": "BUY",
            "entry_price": 2700.20,
            "stop_loss": 2694.50,
            "take_profit": 2710.50,
            "risk_reward_ratio": 1.81,
            "strategy": "EMA_MOMENTUM_ATR_V1",
            "confidence": 0.87,
            "regime": "STRONG_BULLISH",
            "rationale": "EMA9/21/50 aligned BUY",
            "candle_epoch": now - 60,
            "created_epoch": now,
            "expires_epoch": now + 180,
            "execution_status": "DETECTED",
            "ema9": 2700.1,
            "ema21": 2698.4,
            "ema50": 2694.0,
            "rsi14": 61.2,
            "atr14": 3.8,
            "spread_points": 20.0,
            "quote_age_sec": 2,
        }
        self.assertTrue(self.db.save_signal(sig_row))
        updated = self.db.update_signal_validation(
            signal_id=sig_row["signal_id"],
            validation_passed=True,
            validation_reasons=[],
            status="VALIDATED",
            now_epoch=now + 1,
        )
        self.assertIsNotNone(updated)
        self.assertEqual(updated["status"], "VALIDATED")
        self.assertAlmostEqual(updated["ema9"], 2700.1)
        self.assertAlmostEqual(updated["rsi14"], 61.2)

        items, total = self.db.list_signals(symbol="XAUUSD", direction="BUY", timeframe="M1", status="VALIDATED")
        self.assertEqual(total, 1)
        self.assertEqual(len(items), 1)
        self.assertEqual(items[0]["signal_id"], sig_row["signal_id"])

        # Expired signal transitions automatically without duplicating row
        exp_row = dict(sig_row)
        exp_row["signal_id"] = "XAUUSD:M5:SELL:2003"
        exp_row["timeframe"] = "M5"
        exp_row["direction"] = "SELL"
        exp_row["expires_epoch"] = now - 5
        self.assertTrue(self.db.save_signal(exp_row))
        expired = self.db.expire_stale_signals(now_epoch=now)
        self.assertEqual(len(expired), 1)
        self.assertEqual(expired[0]["status"], "EXPIRED")
        all_items, all_total = self.db.list_signals()
        self.assertEqual(all_total, 2)

    def test_alerts_persistence_dedup_acknowledge_preserves_history_across_restarts(self) -> None:
        now = int(time.time())
        a1 = self.db.create_alert_if_new(
            category="CRITICAL",
            severity="CRITICAL",
            source="mt5_terminal",
            message="MT5 disconnected",
            dedup_key="mt5_disc_ep_1",
            created_epoch=now,
        )
        self.assertIsNotNone(a1)
        # Reconnect / repeated poll with same dedup_key MUST NOT duplicate alert
        a1_dup = self.db.create_alert_if_new(
            category="CRITICAL",
            severity="CRITICAL",
            source="mt5_terminal",
            message="MT5 disconnected",
            dedup_key="mt5_disc_ep_1",
            created_epoch=now + 5,
        )
        self.assertIsNone(a1_dup)

        a2 = self.db.create_alert_if_new(
            category="TRADE",
            severity="INFO",
            source="execution_engine",
            symbol="XAUUSD",
            ticket=50001,
            message="Demo BUY filled",
            dedup_key="trade_50001",
            created_epoch=now + 10,
        )
        self.assertIsNotNone(a2)
        self.assertEqual(self.db.get_unread_alert_counts(), (2, 1))

        # Acknowledge preserves alert history
        acked = self.db.acknowledge_alert(a1["alert_id"], acknowledged_by="test_user", now_epoch=now + 20)
        self.assertIsNotNone(acked)
        self.assertTrue(acked["acknowledged"])
        self.assertEqual(self.db.get_unread_alert_counts(), (1, 0))

        # Reopen SQLite DB simulating bridge restart -> alerts & ack state survive
        self.db.close()
        reopened = BridgeDatabase(self.db_path)
        alerts, total = reopened.list_alerts()
        self.assertEqual(total, 2)
        self.assertEqual(reopened.get_unread_alert_counts(), (1, 0))
        by_id = {x["alert_id"]: x for x in alerts}
        self.assertTrue(by_id[a1["alert_id"]]["acknowledged"])
        self.assertFalse(by_id[a2["alert_id"]]["acknowledged"])
        reopened.close()
        self.db = BridgeDatabase(self.db_path)

    def test_default_settings_enable_auto_scan_and_auto_execution_in_demo_mode_preserving_risk_limits(self) -> None:
        defaults = BridgeSettings()
        self.assertEqual(defaults.operating_mode, "DEMO_ONLY")
        self.assertEqual(defaults.selected_instrument, "XAUUSD")
        self.assertTrue(defaults.scanning_enabled_default)
        self.assertTrue(defaults.execution_enabled_default)
        self.assertTrue(defaults.auto_execute_signals)
        # Preserve existing configured risk parameters unchanged
        self.assertEqual(defaults.max_risk_per_trade_pct, 0.50)
        self.assertEqual(defaults.max_total_open_risk_pct, 1.50)
        self.assertEqual(defaults.max_daily_drawdown_pct, 2.0)
        self.assertEqual(defaults.max_peak_drawdown_pct, 5.0)
        self.assertEqual(defaults.max_spread_points, 85.0)
        self.assertEqual(defaults.max_concurrent_positions, 3)
        self.assertEqual(defaults.max_total_exposure_lots, 0.30)

        from_env_defaults = BridgeSettings.from_env(env_file=None)
        self.assertEqual(from_env_defaults.operating_mode, "DEMO_ONLY")
        self.assertEqual(from_env_defaults.selected_instrument, "XAUUSD")
        self.assertTrue(from_env_defaults.scanning_enabled_default)
        self.assertTrue(from_env_defaults.execution_enabled_default)
        self.assertTrue(from_env_defaults.auto_execute_signals)

    def test_single_instrument_validation_and_runtime_hard_lock_isolation(self) -> None:
        self.assertEqual(validate_single_instrument("xauusd"), "XAUUSD")
        self.assertEqual(validate_single_instrument("BTCUSD"), "BTCUSD")
        self.assertEqual(validate_single_instrument("EURUSD"), "EURUSD")
        self.assertEqual(validate_single_instrument("GBPUSD"), "GBPUSD")
        for bad in ("", "XAUUSD,BTCUSD", "XAUUSD;EURUSD", "XAUUSD|GBPUSD", "USDJPY", "XAUUSD BTCUSD"):
            with self.assertRaises(ValueError):
                validate_single_instrument(bad)

        gw = MockMT5Gateway()
        broadcaster = RecordingBroadcaster()
        runtime = BridgeRuntime(self.settings, gw, self.db, broadcaster=broadcaster)
        self.assertEqual(runtime.selected_instrument, "XAUUSD")
        self.assertEqual(runtime.lock_generation, 1)

        # Scanner monitors ONLY XAUUSD and never touches BTCUSD/EURUSD/GBPUSD candles
        sigs = runtime.scan_once()
        self.assertGreaterEqual(len(sigs), 1)
        self.assertTrue(all(s.symbol == "XAUUSD" and s.instrument_lock_generation == 1 for s in sigs))
        self.assertEqual(set(gw.candle_calls), {"XAUUSD"})

        # Scanner refuses an unselected quote directly
        now = int(time.time())
        self.assertIsNone(runtime.scanner.scan_symbol(gw.quotes["BTCUSD"], gw.candles["BTCUSD"], timeframe="M1", now_epoch=now))

        # Broadcast & notification isolation drops unselected symbols and stale generations
        runtime.publish_signal({"signal_id": "BTCUSD:M1:BUY:1", "symbol": "BTCUSD", "instrument_lock_generation": 1})
        runtime.publish_signal({"signal_id": "XAUUSD:M1:BUY:0", "symbol": "XAUUSD", "instrument_lock_generation": 0})
        self.assertIsNone(
            runtime.emit_alert("TRADE", "INFO", "execution_engine", "Unselected alert", "drop_btc", symbol="BTCUSD")
        )
        ws_signal_syms = [d["symbol"] for et, d in broadcaster.events if et == "signal"]
        self.assertTrue(all(s == "XAUUSD" for s in ws_signal_syms))
        ws_alert_syms = [d.get("symbol") for et, d in broadcaster.events if et == "alert" and d.get("symbol")]
        self.assertTrue(all(s == "XAUUSD" for s in ws_alert_syms))

    def test_execution_rejects_unselected_and_stale_signals_and_runs_14_step_demo_auto_exec(self) -> None:
        gw = MockMT5Gateway()
        runtime = BridgeRuntime(self.settings, gw, self.db, broadcaster=RecordingBroadcaster())
        self.assertTrue(runtime.try_auto_enable_demo_execution("unit_test"))
        self.assertTrue(runtime.execution_enabled)

        # Manual/API execution request for unselected BTCUSD is rejected BEFORE MT5 adapter
        with self.assertRaises(Exception) as ctx:
            runtime.execute_order_sync(
                OrderExecuteRequest(symbol="BTCUSD", direction="BUY", volume=0.01, stop_loss=93900.0, take_profit=94500.0)
            )
        self.assertEqual(getattr(ctx.exception, "status_code", None), 403)
        self.assertEqual(len(gw.sent_orders), 0)

        # Auto scan + auto execution submits XAUUSD order automatically in DEMO_ONLY
        sigs = runtime.scan_once()
        self.assertGreaterEqual(len(sigs), 1)
        runtime.auto_execute_claimed_signals_once()
        self.assertEqual(len(gw.sent_orders), 1)
        self.assertEqual(gw.sent_orders[0]["symbol"], "XAUUSD")
        sig_id = sigs[0].signal_id
        self.assertEqual(self.db.get_signal(sig_id)["status"], "EXECUTED")

        # Repeated auto-exec tick & restarted runtime on same DB must NOT double-execute
        runtime.auto_execute_claimed_signals_once()
        self.assertEqual(len(gw.sent_orders), 1)
        restarted = BridgeRuntime(self.settings, gw, self.db, broadcaster=RecordingBroadcaster())
        restarted.try_auto_enable_demo_execution("restart_check")
        restarted.scan_once()
        restarted.auto_execute_claimed_signals_once()
        self.assertEqual(len(gw.sent_orders), 1)

    def test_switching_safety_blocks_positions_pending_unresolved_and_persists_restart(self) -> None:
        gw = MockMT5Gateway()
        broadcaster = RecordingBroadcaster()
        runtime = BridgeRuntime(self.settings, gw, self.db, broadcaster=broadcaster)
        self.assertTrue(runtime.try_auto_enable_demo_execution("unit_test"))

        # Generate and record active XAUUSD signal in generation 1
        sigs = runtime.scan_once()
        self.assertGreaterEqual(len(sigs), 1)
        old_sig_id = sigs[0].signal_id

        # 1. Open AEGIS position on XAUUSD blocks switch and NEVER auto-closes
        now = int(time.time())
        gw.positions.append(
            PositionSnapshot(55001, "XAUUSD", "BUY", 0.01, 2700.0, 2701.0, 2695.0, 2710.0, 1.0, 0.0, now, 202611, "AEGIS_M1")
        )
        with self.assertRaises(Exception) as pos_ctx:
            runtime.select_instrument("EURUSD")
        self.assertEqual(getattr(pos_ctx.exception, "status_code", None), 409)
        self.assertEqual(len(gw.close_calls), 0)
        self.assertEqual(len(gw.positions), 1)
        self.assertEqual(runtime.selected_instrument, "XAUUSD")
        gw.positions.clear()

        # 2. Unresolved ambiguous execution intent blocks switch
        self.db.create_intent("int_amb_1", old_sig_id, "XAUUSD", "BUY", 0.01, 2695.0, 2710.0, "AEGIS_AMB", "AMBIGUOUS", now_epoch=now)
        with self.assertRaises(Exception) as amb_ctx:
            runtime.select_instrument("EURUSD")
        self.assertEqual(getattr(amb_ctx.exception, "status_code", None), 409)
        self.assertEqual(runtime.selected_instrument, "XAUUSD")
        self.db.update_intent("int_amb_1", "RECONCILED_NOT_FILLED", reconciled=True, now_epoch=now + 1)

        # 3. Clean switch XAUUSD -> EURUSD succeeds, bumps generation, archives/cancels old signals
        res = runtime.select_instrument("EURUSD")
        self.assertEqual(res.selected_instrument, "EURUSD")
        self.assertEqual(res.instrument_lock_generation, 2)
        self.assertEqual(runtime.lock_generation, 2)

        active_items, active_total = self.db.list_signals(
            symbol=runtime.selected_instrument,
            lock_generation=runtime.lock_generation,
            include_archived=False,
        )
        self.assertEqual(active_total, 0)
        self.assertEqual(active_items, [])

        archived_items, archived_total = self.db.list_signals(archived_only=True)
        self.assertGreaterEqual(archived_total, 1)
        self.assertTrue(any(item["signal_id"] == old_sig_id and item["status"] == "CANCELLED" for item in archived_items))

        # 4. Old/stale XAUUSD signal cannot be executed after switch
        with self.assertRaises(Exception) as stale_ctx:
            runtime.execute_order_sync(
                OrderExecuteRequest(
                    symbol="EURUSD",
                    direction="BUY",
                    volume=0.01,
                    stop_loss=1.0800,
                    take_profit=1.0900,
                    signal_id=old_sig_id,
                )
            )
        self.assertEqual(getattr(stale_ctx.exception, "status_code", None), 403)

        # 5. Scanner now scans EURUSD only
        gw.candle_calls.clear()
        eur_sigs = runtime.scan_once()
        self.assertGreaterEqual(len(eur_sigs), 1)
        self.assertTrue(all(s.symbol == "EURUSD" and s.instrument_lock_generation == 2 for s in eur_sigs))
        self.assertEqual(set(gw.candle_calls), {"EURUSD"})

        # 6. Restart persistence: new DB + new Runtime preserves EURUSD gen=2 lock
        self.db.close()
        reopened_db = BridgeDatabase(self.db_path)
        restarted_runtime = BridgeRuntime(self.settings, gw, reopened_db, broadcaster=RecordingBroadcaster())
        self.assertEqual(restarted_runtime.selected_instrument, "EURUSD")
        self.assertEqual(restarted_runtime.lock_generation, 2)
        reopened_db.close()
        self.db = BridgeDatabase(self.db_path)

    def test_mt5_disconnect_symbol_unavailable_and_live_account_blocks(self) -> None:
        # 1. MT5 disconnect pauses both scanning and execution
        gw = MockMT5Gateway()
        runtime = BridgeRuntime(self.settings, gw, self.db, broadcaster=RecordingBroadcaster())
        self.assertTrue(runtime.try_auto_enable_demo_execution("unit_test"))
        self.assertTrue(runtime.scanning_enabled)
        self.assertTrue(runtime.execution_enabled)

        gw.terminal.connected = False
        gw.terminal.last_error = "MT5 disconnected"
        runtime.scan_once()
        self.assertFalse(runtime.scanning_enabled)
        self.assertFalse(runtime.execution_enabled)

        # 2. Unavailable locked symbol pauses scanning and NEVER auto-switches to another symbol
        gw.terminal.connected = True
        gw.specs["XAUUSD"].available = False
        runtime.scanning_enabled = True
        runtime.scan_once()
        self.assertEqual(runtime.selected_instrument, "XAUUSD")
        self.assertFalse(runtime.scanning_enabled)
        self.assertIsNotNone(runtime.last_execution_error)

        # 3. Live (REAL) account can NEVER activate demo execution
        gw_live = MockMT5Gateway(trade_mode="REAL")
        db_live = BridgeDatabase(os.path.join(self.tmp_dir, "live_check.db"))
        runtime_live = BridgeRuntime(self.settings, gw_live, db_live, broadcaster=RecordingBroadcaster())
        self.assertFalse(runtime_live.try_auto_enable_demo_execution("unit_test_live"))
        self.assertFalse(runtime_live.execution_enabled)
        db_live.close()

    def test_price_integrity_rejects_mismatched_candles_and_non_positive_stops(self) -> None:
        now = int(time.time())
        gw = MockMT5Gateway()
        broadcaster = RecordingBroadcaster()
        runtime = BridgeRuntime(self.settings, gw, self.db, broadcaster=broadcaster)
        runtime.select_instrument("EURUSD")
        runtime.scanning_enabled = True

        # Mismatched XAUUSD-scale candles (~2650) with EURUSD quote (~1.084) MUST NOT create stop_loss=-1.86229
        gw.candles["EURUSD"] = gw._make_candles(now, bullish=True, symbol="XAUUSD")
        bad_sigs = runtime.scan_once()
        self.assertEqual(bad_sigs, [])
        self.assertTrue(runtime.scanning_enabled)
        self.assertIsNotNone(runtime.scanner.last_rejection_reason)
        items, total = self.db.list_signals(symbol="EURUSD")
        self.assertEqual(total, 0)
        self.assertEqual(items, [])

        # Extreme stops_level that would produce negative SL must reject safely without silent SL clamping
        gw.candles["EURUSD"] = gw._make_candles(now, bullish=True, symbol="EURUSD")
        gw.specs["EURUSD"] = SymbolSpecSnapshot("EURUSD", "EURUSD", True, 5, 0.00001, 12.0, 100000.0, 0.01, 50.0, 0.01, 0.00001, 1.0, 200000, "FULL", True)
        gw.quotes["EURUSD"] = QuoteSnapshot("EURUSD", "EURUSD", 1.08400, 1.08412, 12.0, 5, now, gw.specs["EURUSD"])
        extreme_sigs = runtime.scan_once()
        self.assertEqual(extreme_sigs, [])
        self.assertTrue(runtime.scanning_enabled)

        # Restoring valid specs & EURUSD candles succeeds cleanly with positive valid SL/TP
        gw.specs["EURUSD"] = SymbolSpecSnapshot("EURUSD", "EURUSD", True, 5, 0.00001, 12.0, 100000.0, 0.01, 50.0, 0.01, 0.00001, 1.0, 5, "FULL", True)
        gw.quotes["EURUSD"] = QuoteSnapshot("EURUSD", "EURUSD", 1.08400, 1.08412, 12.0, 5, now, gw.specs["EURUSD"])
        good_sigs = runtime.scan_once()
        self.assertGreaterEqual(len(good_sigs), 1)
        s = good_sigs[0]
        self.assertGreater(s.entry_price, 0.0)
        self.assertGreater(s.stop_loss, 0.0)
        self.assertGreater(s.take_profit, 0.0)
        self.assertLess(s.stop_loss, s.entry_price)
        self.assertGreater(s.take_profit, s.entry_price)

    def test_disconnect_alert_wording_restart_isolation_and_switch_events(self) -> None:
        now = int(time.time())
        gw = MockMT5Gateway()
        broadcaster = RecordingBroadcaster()
        runtime = BridgeRuntime(self.settings, gw, self.db, broadcaster=broadcaster)

        # Unrelated alert must not suppress CRITICAL disconnect alert
        runtime.emit_alert("WARNING", "WARNING", "risk_monitor", "Spread notice", "unrelated_spread_1", symbol="XAUUSD", now_epoch=now)
        runtime.evaluate_telemetry_alerts(now_epoch=now)

        gw.terminal.connected = False
        gw.terminal.last_error = "Terminal link lost"
        runtime.evaluate_telemetry_alerts(now_epoch=now + 1)
        runtime.evaluate_telemetry_alerts(now_epoch=now + 2)

        alerts, _ = self.db.list_alerts(severity="CRITICAL")
        disc_alerts = [a for a in alerts if "disconnected" in a["message"].lower()]
        self.assertEqual(len(disc_alerts), 1)
        self.assertIn("Terminal link lost", disc_alerts[0]["message"])

        # Same-second restart on same DB must still emit a fresh disconnect alert on reconnect->disconnect
        runtime2 = BridgeRuntime(self.settings, gw, self.db, broadcaster=RecordingBroadcaster())
        gw.terminal.connected = True
        gw.terminal.last_error = None
        runtime2.evaluate_telemetry_alerts(now_epoch=now + 3)
        gw.terminal.connected = False
        gw.terminal.last_error = "Bridge socket closed"
        runtime2.evaluate_telemetry_alerts(now_epoch=now + 4)
        alerts_after, _ = self.db.list_alerts(severity="CRITICAL")
        disc_after = [a for a in alerts_after if "disconnected" in a["message"].lower()]
        self.assertEqual(len(disc_after), 2)

        # Switch emits BOTH instrument_changed AND alert onto broadcaster + audit event
        gw.terminal.connected = True
        gw.terminal.last_error = None
        bc_switch = RecordingBroadcaster()
        rt_sw = BridgeRuntime(self.settings, gw, self.db, broadcaster=bc_switch)
        rt_sw.select_instrument("GBPUSD")
        ev_types = [t for t, _ in bc_switch.events]
        self.assertIn("instrument_changed", ev_types)
        self.assertIn("alert", ev_types)

    def test_ambiguous_execution_blocks_retry_until_deal_reconciled_and_dedups_restart(self) -> None:
        class AmbiguousOnlyGateway(MockMT5Gateway):
            def __init__(self) -> None:
                super().__init__()
                self.calls = 0

            def send_market_order(self, broker_symbol, direction, volume, price, sl, tp, comment):
                self.calls += 1
                return ExecutionResult(False, 10012, "RETCODE_10012_AMBIGUOUS", None, None, None, "Timeout", ambiguous=True)

        now = int(time.time())
        gw = AmbiguousOnlyGateway()
        runtime = BridgeRuntime(self.settings, gw, self.db, broadcaster=RecordingBroadcaster())
        self.assertTrue(runtime.try_auto_enable_demo_execution("unit_test"))

        with self.assertRaises(Exception) as ctx1:
            runtime.execute_order_sync(
                OrderExecuteRequest(symbol="XAUUSD", direction="BUY", volume=0.01, stop_loss=2694.0, take_profit=2714.0)
            )
        self.assertEqual(getattr(ctx1.exception, "status_code", None), 409)
        self.assertEqual(gw.calls, 1)

        # Retry MUST be blocked without calling send_market_order again
        with self.assertRaises(Exception) as ctx2:
            runtime.execute_order_sync(
                OrderExecuteRequest(symbol="XAUUSD", direction="BUY", volume=0.01, stop_loss=2694.0, take_profit=2714.0)
            )
        self.assertEqual(getattr(ctx2.exception, "status_code", None), 409)
        self.assertEqual(gw.calls, 1)

        intents = self.db.get_recent_intents(5)
        gw.deals.append(
            DealSnapshot(
                deal_id=88101,
                order_id=77101,
                symbol="XAUUSD",
                direction="BUY",
                volume=0.01,
                entry_price=2700.20,
                exit_price=2704.00,
                profit=38.0,
                commission=0.0,
                swap=0.0,
                close_time=now,
                comment=intents[0]["comment"],
            )
        )
        rec = runtime.reconcile_unresolved_intents(now_epoch=now)
        self.assertEqual(rec.resolved_count, 1)
        self.assertEqual(rec.remaining_ambiguous, 0)
        self.assertEqual(self.db.get_recent_intents(5)[0]["status"], "RECONCILED_FILLED")


if __name__ == "__main__":
    unittest.main()

