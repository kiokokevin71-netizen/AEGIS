from __future__ import annotations

import math
import time
from typing import Dict, List, Optional, Tuple

from .config import BridgeSettings
from .mt5_adapter import AccountSnapshot, CandleSnapshot, PositionSnapshot, QuoteSnapshot
from .schemas import OrderValidationRequest, OrderValidationResponse, SignalItem


def verify_broker_and_server(account: AccountSnapshot, settings: BridgeSettings) -> Tuple[bool, bool, bool, List[str]]:
    """Verify broker legal entity, optional configured server, and DEMO_ONLY account type."""
    reasons: List[str] = []
    expected_broker = settings.expected_broker.lower().strip()
    actual_broker = account.company.lower().strip()

    broker_ok = bool(actual_broker) and (expected_broker in actual_broker or actual_broker in expected_broker)
    if not broker_ok:
        reasons.append(
            f"Broker mismatch: expected '{settings.expected_broker}', MT5 returned '{account.company or 'EMPTY'}'."
        )

    configured_server = settings.mt5_server.strip()
    if configured_server:
        server_ok = account.server.strip().lower() == configured_server.lower()
        if not server_ok:
            reasons.append(
                f"Server mismatch: configured '{configured_server}', MT5 returned '{account.server or 'EMPTY'}'."
            )
    else:
        server_ok = bool(account.server.strip())
        if not server_ok:
            reasons.append("MT5 terminal did not report a connected server name.")

    demo_ok = account.trade_mode == "DEMO"
    if not demo_ok:
        reasons.append(
            f"Live-account execution rejected: operating mode is {settings.operating_mode}, "
            f"but MT5 account #{account.login} is '{account.trade_mode}'."
        )

    return broker_ok, server_ok, demo_ok, reasons


def validate_order_safety(
    req: OrderValidationRequest,
    account: Optional[AccountSnapshot],
    quote: Optional[QuoteSnapshot],
    positions: List[PositionSnapshot],
    settings: BridgeSettings,
    execution_enabled: bool,
    recent_orders: Dict[str, float],
    now_epoch: Optional[int] = None,
    require_execution_enabled: bool = True,
) -> OrderValidationResponse:
    now = now_epoch if now_epoch is not None else int(time.time())
    reasons: List[str] = []

    if require_execution_enabled and not execution_enabled:
        reasons.append("Execution is DISABLED by safety policy. Explicitly authorize DEMO execution first.")

    if account is None:
        reasons.append("MT5 terminal/account is unavailable or disconnected.")
        return OrderValidationResponse(valid=False, reasons=reasons, execution_enabled=execution_enabled)

    _, _, _, acct_reasons = verify_broker_and_server(account, settings)
    reasons.extend(acct_reasons)

    if not account.trade_allowed:
        reasons.append("Account trading is disabled on this MT5 account.")

    if quote is None:
        reasons.append(f"Symbol '{req.symbol}' is unavailable or has no live market quote on MT5.")
        return OrderValidationResponse(valid=False, reasons=reasons, execution_enabled=execution_enabled)

    spec = quote.spec
    if not spec.available or spec.trade_mode == "DISABLED":
        reasons.append(f"Symbol '{spec.broker_symbol}' is not tradable on MT5.")

    quote_age = max(0, now - quote.tick_epoch)
    if quote_age > settings.max_quote_age_sec:
        reasons.append(f"Stale market quote ({quote_age}s old > {settings.max_quote_age_sec}s limit).")

    if quote.spread_points > settings.max_spread_points:
        reasons.append(
            f"Spread {quote.spread_points:.1f} pts exceeds max allowed {settings.max_spread_points:.1f} pts."
        )

    # Volume validation (min, max, step)
    if req.volume < spec.volume_min - 1e-9:
        reasons.append(f"Volume {req.volume} is below minimum {spec.volume_min} lots.")
    if req.volume > spec.volume_max + 1e-9:
        reasons.append(f"Volume {req.volume} exceeds maximum {spec.volume_max} lots.")
    if spec.volume_step > 0:
        steps = (req.volume - spec.volume_min) / spec.volume_step
        if abs(steps - round(steps)) > 1e-5:
            reasons.append(
                f"Volume {req.volume} does not align with symbol step {spec.volume_step} (min {spec.volume_min})."
            )

    # Portfolio exposure limits
    if len(positions) >= settings.max_concurrent_positions:
        reasons.append(
            f"Max concurrent positions reached ({len(positions)}/{settings.max_concurrent_positions})."
        )
    aggregate_lots = sum(p.volume for p in positions) + req.volume
    if aggregate_lots > settings.max_total_exposure_lots + 1e-9:
        reasons.append(
            f"Total exposure {aggregate_lots:.2f} lots exceeds max {settings.max_total_exposure_lots:.2f} lots."
        )

    # Entry, Stop-Loss, Take-Profit validation
    entry = quote.ask if req.direction == "BUY" else quote.bid
    min_stop_dist = max(spec.stops_level * spec.point, spec.point * 2.0)

    if req.stop_loss is None:
        reasons.append("Stop-loss is mandatory for all automated or validated orders.")
    else:
        if req.direction == "BUY":
            if req.stop_loss >= entry - min_stop_dist:
                reasons.append(
                    f"Invalid BUY stop-loss {req.stop_loss:.{spec.digits}f}: must be below Ask {entry:.{spec.digits}f} by at least {min_stop_dist:.{spec.digits}f}."
                )
        else:
            if req.stop_loss <= entry + min_stop_dist:
                reasons.append(
                    f"Invalid SELL stop-loss {req.stop_loss:.{spec.digits}f}: must be above Bid {entry:.{spec.digits}f} by at least {min_stop_dist:.{spec.digits}f}."
                )

    if req.take_profit is not None:
        if req.direction == "BUY" and req.take_profit <= entry + min_stop_dist:
            reasons.append(
                f"Invalid BUY take-profit {req.take_profit:.{spec.digits}f}: must be above Ask {entry:.{spec.digits}f}."
            )
        if req.direction == "SELL" and req.take_profit >= entry - min_stop_dist:
            reasons.append(
                f"Invalid SELL take-profit {req.take_profit:.{spec.digits}f}: must be below Bid {entry:.{spec.digits}f}."
            )

    # Duplicate-order protection
    dedup_key = f"{spec.broker_symbol}:{req.direction}"
    last_ts = recent_orders.get(dedup_key)
    if last_ts is not None and (now - last_ts) < settings.duplicate_order_window_sec:
        reasons.append(
            f"Duplicate order blocked for {dedup_key} within {settings.duplicate_order_window_sec}s window."
        )

    return OrderValidationResponse(
        valid=len(reasons) == 0,
        reasons=reasons,
        broker_symbol=spec.broker_symbol,
        normalized_volume=round(req.volume, 4),
        estimated_entry=round(entry, spec.digits),
        spread_points=quote.spread_points,
        execution_enabled=execution_enabled,
    )


def _ema_series(values: List[float], period: int) -> List[float]:
    if not values:
        return []
    k = 2.0 / (period + 1.0)
    out = [values[0]]
    for v in values[1:]:
        out.append(v * k + out[-1] * (1.0 - k))
    return out


def _atr_latest(candles: List[CandleSnapshot], period: int = 14) -> Optional[float]:
    if len(candles) < period + 1:
        return None
    trs: List[float] = []
    for i in range(1, len(candles)):
        cur = candles[i]
        prev_close = candles[i - 1].close
        tr = max(cur.high - cur.low, abs(cur.high - prev_close), abs(cur.low - prev_close))
        trs.append(tr)
    if len(trs) < period:
        return None
    atr = sum(trs[:period]) / period
    for tr in trs[period:]:
        atr = ((atr * (period - 1)) + tr) / period
    return atr


def _rsi_latest(closes: List[float], period: int = 14) -> Optional[float]:
    if len(closes) < period + 1:
        return None
    gains = 0.0
    losses = 0.0
    for i in range(1, period + 1):
        delta = closes[i] - closes[i - 1]
        if delta >= 0:
            gains += delta
        else:
            losses += abs(delta)
    avg_gain = gains / period
    avg_loss = losses / period
    for i in range(period + 1, len(closes)):
        delta = closes[i] - closes[i - 1]
        g = delta if delta > 0 else 0.0
        l = abs(delta) if delta < 0 else 0.0
        avg_gain = ((avg_gain * (period - 1)) + g) / period
        avg_loss = ((avg_loss * (period - 1)) + l) / period
    if avg_loss == 0.0:
        return 100.0
    rs = avg_gain / avg_loss
    return 100.0 - (100.0 / (1.0 + rs))


class SignalScanner:
    """Scans real MT5 OHLC candles; strictly decoupled from order execution."""

    def __init__(self, settings: BridgeSettings) -> None:
        self._settings = settings
        self._seen_signal_keys: Dict[str, int] = {}

    def scan_symbol(
        self,
        quote: QuoteSnapshot,
        candles: List[CandleSnapshot],
        timeframe: str = "M1",
        now_epoch: Optional[int] = None,
    ) -> Optional[SignalItem]:
        now = now_epoch if now_epoch is not None else int(time.time())
        if quote is None or not quote.spec.available or quote.spec.trade_mode == "DISABLED":
            return None
        if max(0, now - quote.tick_epoch) > self._settings.max_quote_age_sec:
            return None
        if quote.spread_points > self._settings.max_spread_points:
            return None
        if len(candles) < 55:
            return None

        last_candle = candles[-1]
        prev_candle = candles[-2]
        if max(0, now - last_candle.time) > 300:
            # Avoid generating stale signals on closed weekend/idle feeds
            return None

        closes = [c.close for c in candles]
        ema9 = _ema_series(closes, 9)[-1]
        ema21 = _ema_series(closes, 21)[-1]
        ema50 = _ema_series(closes, 50)[-1]
        atr = _atr_latest(candles, 14)
        rsi = _rsi_latest(closes, 14)
        if atr is None or atr <= 0.0 or rsi is None:
            return None

        body = abs(last_candle.close - last_candle.open)
        bullish = ema9 > ema21 > ema50 and last_candle.close > prev_candle.close and body >= atr * 0.15 and 48.0 <= rsi <= 73.0
        bearish = ema9 < ema21 < ema50 and last_candle.close < prev_candle.close and body >= atr * 0.15 and 27.0 <= rsi <= 52.0

        if not bullish and not bearish:
            return None

        direction = "BUY" if bullish else "SELL"
        dedup_key = f"{quote.requested_symbol}:{timeframe}:{direction}:{last_candle.time}"
        if dedup_key in self._seen_signal_keys:
            return None
        self._seen_signal_keys[dedup_key] = now

        entry = quote.ask if direction == "BUY" else quote.bid
        sl_dist = max(atr * 1.5, quote.spec.stops_level * quote.spec.point * 1.5)
        tp_dist = sl_dist * 1.8
        sl = round(entry - sl_dist if direction == "BUY" else entry + sl_dist, quote.digits)
        tp = round(entry + tp_dist if direction == "BUY" else entry - tp_dist, quote.digits)
        rr = round(abs(tp - entry) / max(abs(entry - sl), 1e-9), 2)

        trend_strength = min(0.25, (abs(ema9 - ema21) / max(atr, 1e-9)) * 0.15)
        rsi_score = 0.15 if (45.0 <= rsi <= 68.0 if direction == "BUY" else 32.0 <= rsi <= 55.0) else 0.08
        disp_score = min(0.15, (body / max(atr, 1e-9)) * 0.10)
        confidence = round(min(0.95, 0.45 + trend_strength + rsi_score + disp_score), 3)

        regime = "STRONG_BULLISH" if direction == "BUY" else "STRONG_BEARISH"
        rationale = (
            f"EMA9/21/50 aligned {direction}, RSI(14)={rsi:.1f}, ATR(14)={atr:.{quote.digits}f}, "
            f"Spread={quote.spread_points:.1f} pts."
        )

        return SignalItem(
            signal_id=dedup_key,
            symbol=quote.requested_symbol,
            timeframe=timeframe,
            direction=direction,
            entry_price=round(entry, quote.digits),
            stop_loss=sl,
            take_profit=tp,
            risk_reward_ratio=rr,
            strategy="EMA_MOMENTUM_ATR_V1",
            confidence=confidence,
            regime=regime,
            rationale=rationale,
            candle_epoch=last_candle.time,
            created_epoch=now,
            expires_epoch=now + self._settings.signal_ttl_sec,
            execution_status="SCAN_ONLY",
        )
