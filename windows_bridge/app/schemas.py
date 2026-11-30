from __future__ import annotations

from enum import Enum
from typing import Dict, List, Optional

from pydantic import BaseModel, Field, field_validator


class BridgeOperatingState(str, Enum):
    DISCONNECTED = "DISCONNECTED"
    CONNECTING = "CONNECTING"
    CONNECTED = "CONNECTED"
    SCANNING = "SCANNING"
    EXECUTION_DISABLED = "EXECUTION_DISABLED"
    DEMO_EXECUTION_ENABLED = "DEMO_EXECUTION_ENABLED"
    EXECUTION_ERROR = "EXECUTION_ERROR"


class SignalStatus(str, Enum):
    DETECTED = "DETECTED"
    VALIDATED = "VALIDATED"
    QUEUED = "QUEUED"
    EXECUTING = "EXECUTING"
    EXECUTED = "EXECUTED"
    REJECTED = "REJECTED"
    EXPIRED = "EXPIRED"
    CANCELLED = "CANCELLED"
    UNKNOWN = "UNKNOWN"


class AlertCategory(str, Enum):
    CRITICAL = "CRITICAL"
    WARNING = "WARNING"
    TRADE = "TRADE"
    INFO = "INFO"


class AlertSeverity(str, Enum):
    CRITICAL = "CRITICAL"
    WARNING = "WARNING"
    INFO = "INFO"


class HealthResponse(BaseModel):
    status: str
    mt5_connected: bool
    terminal_initialized: bool
    account_verified: bool
    broker_verified: bool
    server_verified: bool
    is_demo_account: bool
    operating_mode: str
    scanning_enabled: bool
    execution_enabled: bool
    state_label: BridgeOperatingState
    last_error: Optional[str] = None
    timestamp_epoch: int
    selected_instrument: str = "XAUUSD"
    supported_instruments: List[str] = Field(default_factory=lambda: ["XAUUSD", "BTCUSD", "EURUSD", "GBPUSD"])
    hard_lock_enforced: bool = True
    instrument_lock_generation: int = 1
    selected_broker_symbol: Optional[str] = None
    selected_instrument_available: bool = False
    open_positions_for_instrument: int = 0
    pending_execution_intents: int = 0
    switch_eligible: bool = False
    switch_blocked_reason: Optional[str] = None


class DiagnosticsResponse(BaseModel):
    mt5_connected: bool
    terminal_initialized: bool
    terminal_name: Optional[str] = None
    terminal_build: Optional[int] = None
    terminal_trade_allowed: bool = False
    python_version: str
    operating_mode: str
    expected_broker: str
    actual_broker: Optional[str] = None
    configured_server: Optional[str] = None
    actual_server: Optional[str] = None
    account_login: Optional[int] = None
    account_type: Optional[str] = None
    broker_verified: bool = False
    server_verified: bool = False
    demo_verified: bool = False
    scanning_enabled: bool = False
    execution_enabled: bool = False
    selected_instrument: str = "XAUUSD"
    supported_instruments: List[str] = Field(default_factory=lambda: ["XAUUSD", "BTCUSD", "EURUSD", "GBPUSD"])
    hard_lock_enforced: bool = True
    instrument_lock_generation: int = 1
    selected_broker_symbol: Optional[str] = None
    selected_instrument_available: bool = False
    open_positions_for_instrument: int = 0
    pending_execution_intents: int = 0
    switch_eligible: bool = False
    switch_blocked_reason: Optional[str] = None
    resolved_symbols: Dict[str, str] = Field(default_factory=dict)
    uptime_sec: float
    last_error: Optional[str] = None


class AccountResponse(BaseModel):
    connected: bool
    login: int
    broker_company: str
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
    trade_mode: str
    is_demo: bool
    broker_verified: bool
    server_verified: bool
    operating_mode: str
    execution_enabled: bool
    scanning_enabled: bool
    state_label: BridgeOperatingState
    synced_epoch: int
    daily_start_equity: Optional[float] = None
    peak_equity: Optional[float] = None
    daily_drawdown_pct: Optional[float] = None
    peak_drawdown_pct: Optional[float] = None
    max_daily_drawdown_pct: Optional[float] = None
    max_peak_drawdown_pct: Optional[float] = None
    selected_instrument: str = "XAUUSD"
    supported_instruments: List[str] = Field(default_factory=lambda: ["XAUUSD", "BTCUSD", "EURUSD", "GBPUSD"])
    hard_lock_enforced: bool = True
    instrument_lock_generation: int = 1
    selected_broker_symbol: Optional[str] = None
    selected_instrument_available: bool = False


class SymbolSpecResponse(BaseModel):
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
    is_selected: bool = False


class CandleItem(BaseModel):
    time: int
    open: float
    high: float
    low: float
    close: float
    tick_volume: int = 0


class QuoteResponse(BaseModel):
    requested_symbol: str
    broker_symbol: str
    bid: float
    ask: float
    spread_points: float
    digits: int
    tick_epoch: int
    quote_age_sec: int
    spec: SymbolSpecResponse
    candles_m1: List[CandleItem] = Field(default_factory=list)
    candles_m5: List[CandleItem] = Field(default_factory=list)
    candles_m15: List[CandleItem] = Field(default_factory=list)


class PositionItem(BaseModel):
    ticket: int
    symbol: str
    direction: str
    volume: float
    entry_price: float
    current_price: float
    sl: Optional[float] = None
    tp: Optional[float] = None
    profit: float
    swap: float = 0.0
    open_time: int
    magic: int = 0
    comment: str = ""


class OrderItem(BaseModel):
    ticket: int
    symbol: str
    order_type: str
    volume: float
    price_open: float
    sl: Optional[float] = None
    tp: Optional[float] = None
    setup_time: int
    comment: str = ""


class HistoryDealItem(BaseModel):
    deal_id: int
    order_id: int
    symbol: str
    direction: str
    volume: float
    entry_price: float
    exit_price: float
    profit: float
    commission: float = 0.0
    swap: float = 0.0
    close_time: int
    comment: str = ""


class SignalItem(BaseModel):
    signal_id: str
    symbol: str
    timeframe: str
    direction: str
    entry_price: float
    stop_loss: Optional[float] = None
    take_profit: Optional[float] = None
    risk_reward_ratio: Optional[float] = None
    strategy: str
    confidence: float
    regime: str
    rationale: str
    candle_epoch: int
    created_epoch: int
    expires_epoch: int
    execution_status: str = "DETECTED"
    status: str = "DETECTED"
    ema9: Optional[float] = None
    ema21: Optional[float] = None
    ema50: Optional[float] = None
    rsi14: Optional[float] = None
    atr14: Optional[float] = None
    spread_points: Optional[float] = None
    quote_age_sec: Optional[int] = None
    validation_passed: Optional[bool] = None
    validation_reasons: List[str] = Field(default_factory=list)
    rejection_reason: Optional[str] = None
    updated_epoch: Optional[int] = None
    created_utc: Optional[str] = None
    updated_utc: Optional[str] = None
    expires_utc: Optional[str] = None
    execution_ticket: Optional[int] = None
    execution_intent_id: Optional[str] = None
    execution_error: Optional[str] = None
    instrument_lock_generation: int = 1
    lock_version: int = 1
    archived: bool = False
    invalidated_reason: Optional[str] = None


class SignalDetailResponse(SignalItem):
    source_broker: str = "Deriv.com Limited"


class PaginatedSignalsResponse(BaseModel):
    items: List[SignalItem] = Field(default_factory=list)
    total: int
    limit: int
    offset: int
    has_more: bool


class AlertItem(BaseModel):
    alert_id: str
    dedup_key: str
    category: AlertCategory
    severity: AlertSeverity
    source: str
    symbol: Optional[str] = None
    signal_id: Optional[str] = None
    ticket: Optional[int] = None
    message: str
    created_epoch: int
    created_utc: str
    acknowledged: bool = False
    acknowledged_epoch: Optional[int] = None
    acknowledged_utc: Optional[str] = None
    acknowledged_by: Optional[str] = None


class PaginatedAlertsResponse(BaseModel):
    items: List[AlertItem] = Field(default_factory=list)
    total: int
    unread_count: int
    limit: int
    offset: int
    has_more: bool


class UnreadAlertCountResponse(BaseModel):
    unread_count: int
    critical_unread_count: int
    timestamp_epoch: int


class AcknowledgeAlertRequest(BaseModel):
    acknowledged_by: str = Field(default="android_operator", min_length=1, max_length=64)


class AcknowledgeAlertResponse(BaseModel):
    success: bool
    alert: Optional[AlertItem] = None
    acknowledged_count: int = 0
    unread_count: int


class OrderValidationRequest(BaseModel):
    symbol: str = Field(..., min_length=2, max_length=32)
    direction: str = Field(..., pattern="^(BUY|SELL|buy|sell)$")
    volume: float = Field(..., gt=0.0)
    stop_loss: Optional[float] = Field(default=None, gt=0.0)
    take_profit: Optional[float] = Field(default=None, gt=0.0)
    signal_id: Optional[str] = None
    comment: str = Field(default="AEGIS_DEMO", max_length=31)

    @field_validator("direction")
    @classmethod
    def normalize_dir(cls, v: str) -> str:
        return v.upper().strip()

    @field_validator("symbol")
    @classmethod
    def normalize_sym(cls, v: str) -> str:
        return v.upper().strip()


class OrderValidationResponse(BaseModel):
    valid: bool
    reasons: List[str] = Field(default_factory=list)
    broker_symbol: Optional[str] = None
    normalized_volume: Optional[float] = None
    estimated_entry: Optional[float] = None
    spread_points: Optional[float] = None
    execution_enabled: bool = False
    estimated_risk_amount: Optional[float] = None
    estimated_risk_pct: Optional[float] = None
    total_open_risk_pct: Optional[float] = None
    daily_drawdown_pct: Optional[float] = None
    peak_drawdown_pct: Optional[float] = None


class OrderExecuteRequest(OrderValidationRequest):
    pass


class OrderExecuteResponse(BaseModel):
    executed: bool
    retcode: int
    retcode_label: str
    ticket: Optional[int] = None
    deal: Optional[int] = None
    broker_symbol: str
    direction: str
    volume: float
    filled_price: Optional[float] = None
    stop_loss: Optional[float] = None
    take_profit: Optional[float] = None
    comment: str
    timestamp_epoch: int


class ExecutionIntentItem(BaseModel):
    intent_id: str
    signal_id: Optional[str] = None
    symbol: str
    direction: str
    volume: float
    requested_sl: Optional[float] = None
    requested_tp: Optional[float] = None
    comment: str
    status: str
    retcode: Optional[int] = None
    ticket: Optional[int] = None
    deal: Optional[int] = None
    filled_price: Optional[float] = None
    created_epoch: int
    updated_epoch: int
    reconciled: bool
    error_message: Optional[str] = None


class ReconcileResponse(BaseModel):
    checked_count: int
    resolved_count: int
    remaining_ambiguous: int
    resolved_intent_ids: List[str] = Field(default_factory=list)
    timestamp_epoch: int


class PositionCloseRequest(BaseModel):
    ticket: int = Field(..., gt=0)
    comment: str = Field(default="AEGIS_CLOSE", max_length=31)


class PositionModifyRequest(BaseModel):
    ticket: int = Field(..., gt=0)
    sl: Optional[float] = Field(default=None, gt=0.0)
    tp: Optional[float] = Field(default=None, gt=0.0)


class PositionActionResponse(BaseModel):
    success: bool
    ticket: int
    retcode: int
    message: str
    timestamp_epoch: int


class ControlStartRequest(BaseModel):
    start_scanning: bool = True
    authorize_demo_execution: bool = False
    confirmation_phrase: Optional[str] = None


class ControlStopRequest(BaseModel):
    stop_scanning: bool = True
    disable_execution: bool = True


class ControlResponse(BaseModel):
    scanning_enabled: bool
    execution_enabled: bool
    operating_mode: str
    state_label: BridgeOperatingState
    message: str
    timestamp_epoch: int
    selected_instrument: str = "XAUUSD"
    hard_lock_enforced: bool = True
    instrument_lock_generation: int = 1


class InstrumentSelectRequest(BaseModel):
    instrument: str = Field(..., min_length=1, max_length=64)


class InstrumentSwitchEligibility(BaseModel):
    eligible: bool
    selected_instrument: str
    lock_generation: int
    mt5_connected: bool
    selected_instrument_available: bool
    selected_broker_symbol: Optional[str] = None
    open_positions_for_instrument: int = 0
    pending_execution_intents: int = 0
    unresolved_orders_count: int = 0
    blocked_reasons: List[str] = Field(default_factory=list)


class InstrumentLockStatusResponse(BaseModel):
    selected_instrument: str
    supported_instruments: List[str] = Field(default_factory=lambda: ["XAUUSD", "BTCUSD", "EURUSD", "GBPUSD"])
    hard_lock_enforced: bool = True
    instrument_lock_generation: int = 1
    selected_broker_symbol: Optional[str] = None
    selected_instrument_available: bool = False
    scanning_enabled: bool = False
    execution_enabled: bool = False
    open_positions_for_instrument: int = 0
    pending_execution_intents: int = 0
    ambiguous_orders_count: int = 0
    switch_eligible: bool = False
    switch_blocked_reason: Optional[str] = None
    message: Optional[str] = None
    timestamp_epoch: int


class SignalIngestRequest(BaseModel):
    signal_id: Optional[str] = None
    symbol: str = Field(..., min_length=1, max_length=64)
    timeframe: str = Field(default="M1", min_length=1, max_length=16)
    direction: str = Field(..., pattern="^(BUY|SELL|buy|sell)$")
    entry_price: float = Field(..., gt=0.0)
    stop_loss: float = Field(..., gt=0.0)
    take_profit: float = Field(..., gt=0.0)
    risk_reward_ratio: Optional[float] = None
    strategy: str = Field(default="EXTERNAL_SIGNAL", min_length=1, max_length=64)
    confidence: float = Field(default=0.75, ge=0.0, le=1.0)
    regime: str = Field(default="TRENDING", min_length=1, max_length=32)
    rationale: str = Field(default="Ingested signal")
    candle_epoch: Optional[int] = None
    expires_epoch: Optional[int] = None
    instrument_lock_generation: Optional[int] = None

    @field_validator("direction")
    @classmethod
    def normalize_ingest_dir(cls, v: str) -> str:
        return v.upper().strip()

    @field_validator("symbol")
    @classmethod
    def normalize_ingest_sym(cls, v: str) -> str:
        return v.upper().strip()

