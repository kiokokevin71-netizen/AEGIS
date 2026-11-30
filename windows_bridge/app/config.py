from __future__ import annotations

import json
import os
from dataclasses import dataclass, field
from typing import Dict, Optional

try:
    from dotenv import load_dotenv
except ImportError:  # pragma: no cover - optional in bare stdlib test environments
    load_dotenv = None


SUPPORTED_INSTRUMENTS = ("XAUUSD", "BTCUSD", "EURUSD", "GBPUSD")


def validate_single_instrument(raw: Optional[str]) -> str:
    text = (raw or "").strip()
    if not text:
        raise ValueError(
            f"Trading instrument cannot be empty. Select exactly one of: {', '.join(SUPPORTED_INSTRUMENTS)}."
        )
    if any(sep in text for sep in (",", ";", "|", "/", "\\", " ", "\t", "\n")):
        raise ValueError(
            f"Multiple simultaneous or compound instruments ('{text}') are prohibited. "
            f"Select exactly one of: {', '.join(SUPPORTED_INSTRUMENTS)}."
        )
    normalized = text.upper()
    if normalized not in SUPPORTED_INSTRUMENTS:
        raise ValueError(
            f"Unsupported instrument '{text}'. Allowed instruments: {', '.join(SUPPORTED_INSTRUMENTS)}."
        )
    return normalized


def _parse_bool(val: Optional[str], default: bool) -> bool:
    if val is None or val.strip() == "":
        return default
    return val.strip().lower() in {"1", "true", "yes", "on"}


def _parse_symbol_map(raw: Optional[str]) -> Dict[str, str]:
    if not raw or raw.strip() == "":
        return {}
    try:
        parsed = json.loads(raw)
        if isinstance(parsed, dict):
            return {str(k).upper().strip(): str(v).strip() for k, v in parsed.items() if str(v).strip()}
    except Exception:
        pass
    return {}


@dataclass(frozen=True)
class BridgeSettings:
    host: str = "127.0.0.1"
    port: int = 8000
    bridge_token: str = ""
    expected_broker: str = "Deriv.com Limited"
    mt5_server: str = ""
    mt5_login: Optional[int] = None
    mt5_password: str = ""
    mt5_path: Optional[str] = None
    operating_mode: str = "DEMO_ONLY"
    selected_instrument: str = "XAUUSD"
    execution_enabled_default: bool = True
    scanning_enabled_default: bool = True
    auto_execute_signals: bool = True
    default_lot_size: float = 0.01
    max_concurrent_positions: int = 3
    max_total_exposure_lots: float = 0.30
    max_risk_per_trade_pct: float = 0.50
    max_total_open_risk_pct: float = 1.50
    max_daily_drawdown_pct: float = 2.0
    max_peak_drawdown_pct: float = 5.0
    min_margin_level_pct: float = 150.0
    max_spread_points: float = 85.0
    max_quote_age_sec: int = 15
    duplicate_order_window_sec: int = 30
    order_timeout_sec: float = 10.0
    reconcile_grace_sec: int = 15
    scan_interval_sec: float = 5.0
    signal_ttl_sec: int = 180
    symbol_map: Dict[str, str] = field(default_factory=dict)
    db_path: str = "aegis_bridge.db"
    log_level: str = "INFO"

    def __post_init__(self) -> None:
        normalized = validate_single_instrument(self.selected_instrument)
        object.__setattr__(self, "selected_instrument", normalized)

    @classmethod
    def from_env(cls, env_file: Optional[str] = ".env") -> "BridgeSettings":
        if load_dotenv is not None and env_file and os.path.exists(env_file):
            load_dotenv(env_file, override=False)

        login_raw = os.getenv("AEGIS_MT5_LOGIN", "").strip()
        mt5_login = int(login_raw) if login_raw.isdigit() else None
        mt5_path = os.getenv("AEGIS_MT5_PATH", "").strip() or None
        raw_instrument = os.getenv("AEGIS_SELECTED_INSTRUMENT", "XAUUSD").strip() or "XAUUSD"

        return cls(
            host=os.getenv("AEGIS_HOST", "127.0.0.1").strip() or "127.0.0.1",
            port=int(os.getenv("AEGIS_PORT", "8000").strip() or "8000"),
            bridge_token=os.getenv("AEGIS_BRIDGE_TOKEN", "").strip(),
            expected_broker=os.getenv("AEGIS_EXPECTED_BROKER", "Deriv.com Limited").strip() or "Deriv.com Limited",
            mt5_server=os.getenv("AEGIS_MT5_SERVER", "").strip(),
            mt5_login=mt5_login,
            mt5_password=os.getenv("AEGIS_MT5_PASSWORD", ""),
            mt5_path=mt5_path,
            operating_mode="DEMO_ONLY",  # Enforced during development
            selected_instrument=validate_single_instrument(raw_instrument),
            execution_enabled_default=_parse_bool(os.getenv("AEGIS_EXECUTION_ENABLED_DEFAULT"), True),
            scanning_enabled_default=_parse_bool(os.getenv("AEGIS_SCANNING_ENABLED_DEFAULT"), True),
            auto_execute_signals=_parse_bool(os.getenv("AEGIS_AUTO_EXECUTE_SIGNALS"), True),
            default_lot_size=max(0.01, float(os.getenv("AEGIS_DEFAULT_LOT_SIZE", "0.01") or "0.01")),
            max_concurrent_positions=max(1, int(os.getenv("AEGIS_MAX_CONCURRENT_POSITIONS", "3") or "3")),
            max_total_exposure_lots=max(0.01, float(os.getenv("AEGIS_MAX_TOTAL_EXPOSURE_LOTS", "0.30") or "0.30")),
            max_risk_per_trade_pct=max(0.05, float(os.getenv("AEGIS_MAX_RISK_PER_TRADE_PCT", "0.50") or "0.50")),
            max_total_open_risk_pct=max(0.10, float(os.getenv("AEGIS_MAX_TOTAL_OPEN_RISK_PCT", "1.50") or "1.50")),
            max_daily_drawdown_pct=max(0.25, float(os.getenv("AEGIS_MAX_DAILY_DRAWDOWN_PCT", "2.0") or "2.0")),
            max_peak_drawdown_pct=max(0.50, float(os.getenv("AEGIS_MAX_PEAK_DRAWDOWN_PCT", "5.0") or "5.0")),
            min_margin_level_pct=max(100.0, float(os.getenv("AEGIS_MIN_MARGIN_LEVEL_PCT", "150.0") or "150.0")),
            max_spread_points=max(1.0, float(os.getenv("AEGIS_MAX_SPREAD_POINTS", "85.0") or "85.0")),
            max_quote_age_sec=max(1, int(os.getenv("AEGIS_MAX_QUOTE_AGE_SEC", "15") or "15")),
            duplicate_order_window_sec=max(1, int(os.getenv("AEGIS_DUPLICATE_ORDER_WINDOW_SEC", "30") or "30")),
            order_timeout_sec=max(1.0, float(os.getenv("AEGIS_ORDER_TIMEOUT_SEC", "10.0") or "10.0")),
            reconcile_grace_sec=max(1, int(os.getenv("AEGIS_RECONCILE_GRACE_SEC", "15") or "15")),
            scan_interval_sec=max(1.0, float(os.getenv("AEGIS_SCAN_INTERVAL_SEC", "5.0") or "5.0")),
            signal_ttl_sec=max(30, int(os.getenv("AEGIS_SIGNAL_TTL_SEC", "180") or "180")),
            symbol_map=_parse_symbol_map(os.getenv("AEGIS_SYMBOL_MAP")),
            db_path=os.getenv("AEGIS_DB_PATH", "aegis_bridge.db").strip() or "aegis_bridge.db",
            log_level=os.getenv("AEGIS_LOG_LEVEL", "INFO").strip().upper() or "INFO",
        )
