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

    class _BaseModel:
        model_fields: dict = {}

        def __init__(self, **kwargs):
            for k, v in kwargs.items():
                setattr(self, k, v)

        def __init_subclass__(cls, **kwargs):
            super().__init_subclass__(**kwargs)
            ann = {}
            for base in reversed(cls.__mro__):
                ann.update(getattr(base, "__annotations__", {}))
            cls.model_fields = ann
            for k in ann:
                if not hasattr(cls, k):
                    setattr(cls, k, None)

        def model_dump(self):
            return {k: getattr(self, k, None) for k in self.model_fields}

    def _field(*args, default=None, default_factory=None, **kwargs):
        return default_factory() if default_factory is not None else default

    def _field_validator(*args, **kwargs):
        def _dec(fn):
            return fn
        return _dec

    mod.BaseModel = _BaseModel
    mod.Field = _field
    mod.field_validator = _field_validator
    sys.modules["pydantic"] = mod


_ensure_pydantic_shim_for_unit_tests()
from app.risk_and_signals import (  # noqa: E402
    SignalScanner,
    calculate_monetary_risk,
    validate_order_safety,
    verify_broker_and_server,
)
from app.schemas import OrderValidationRequest  # noqa: E402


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

    def test_default_settings_enable_auto_scan_and_auto_execution_in_demo_mode(self) -> None:
        defaults = BridgeSettings()
        self.assertEqual(defaults.operating_mode, "DEMO_ONLY")
        self.assertTrue(defaults.scanning_enabled_default)
        self.assertTrue(defaults.execution_enabled_default)
        self.assertTrue(defaults.auto_execute_signals)

        from_env_defaults = BridgeSettings.from_env(env_file=None)
        self.assertEqual(from_env_defaults.operating_mode, "DEMO_ONLY")
        self.assertTrue(from_env_defaults.scanning_enabled_default)
        self.assertTrue(from_env_defaults.execution_enabled_default)
        self.assertTrue(from_env_defaults.auto_execute_signals)


if __name__ == "__main__":
    unittest.main()
