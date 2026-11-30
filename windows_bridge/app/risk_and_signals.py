from __future__ import annotations

import math
import time
from typing import Any, Dict, List, Optional, Tuple

from .config import SUPPORTED_INSTRUMENTS, BridgeSettings, validate_single_instrument
from .database import epoch_to_utc, normalize_signal_status
from .mt5_adapter import AccountSnapshot, CandleSnapshot, PositionSnapshot, QuoteSnapshot, SymbolSpecSnapshot
from .schemas import OrderValidationRequest, OrderValidationResponse, SignalItem


def is_symbol_locked_match(
    candidate_symbol: Optional[str],
    locked_instrument: str,
    locked_broker_symbol: Optional[str] = None,
) -> bool:
    cand = (candidate_symbol or "").strip().upper()
    if not cand:
        return False
    locked = locked_instrument.strip().upper()
    if cand == locked:
        return True
    if locked_broker_symbol and cand == locked_broker_symbol.strip().upper():
        return True
    return False


def _normalize_entity(value: str) -> str:
    return " ".join(value.lower().split())


def verify_broker_and_server(account: AccountSnapshot, settings: BridgeSettings) -> Tuple[bool, bool, bool, List[str]]:
    """Strictly verify broker legal entity, configured server/login, and DEMO_ONLY account type."""
    reasons: List[str] = []
    expected_broker = _normalize_entity(settings.expected_broker)
    actual_broker = _normalize_entity(account.company)

    # Explicitly reject Deriv (SVG) LLC and empty or partial/short entity spoofing.
    if actual_broker == "deriv (svg) llc":
        broker_ok = False
    else:
        broker_ok = bool(actual_broker) and bool(expected_broker) and (actual_broker == expected_broker)

    if not broker_ok:
        reasons.append(
            f"Broker mismatch: expected '{settings.expected_broker}', MT5 returned '{account.company or 'EMPTY'}'."
        )

    configured_server = settings.mt5_server.strip()
    if configured_server:
        server_ok = _normalize_entity(account.server) == _normalize_entity(configured_server)
        if not server_ok:
            reasons.append(
                f"Server mismatch: configured '{configured_server}', MT5 returned '{account.server or 'EMPTY'}'."
            )
    else:
        server_ok = bool(account.server.strip())
        if not server_ok:
            reasons.append("MT5 terminal did not report a connected server name.")

    if settings.mt5_login is not None and account.login != settings.mt5_login:
        reasons.append(
            f"Login mismatch: configured MT5 login {settings.mt5_login}, terminal active login is #{account.login}."
        )

    demo_ok = account.trade_mode == "DEMO"
    if not demo_ok:
        reasons.append(
            f"Live-account execution rejected: operating mode is {settings.operating_mode}, "
            f"but MT5 account #{account.login} is '{account.trade_mode}'."
        )

    return broker_ok, server_ok, demo_ok, reasons


def calculate_monetary_risk(
    entry_price: float,
    stop_loss: Optional[float],
    volume: float,
    spec: Optional[SymbolSpecSnapshot],
) -> Optional[float]:
    """Compute monetary risk in account currency from SL distance, tick value, and lot size."""
    if stop_loss is None or stop_loss <= 0.0 or entry_price <= 0.0 or volume <= 0.0:
        return None
    sl_dist = abs(entry_price - stop_loss)
    if spec is not None and spec.tick_size > 0.0 and spec.tick_value > 0.0:
        risk = (sl_dist / spec.tick_size) * spec.tick_value * volume
    elif spec is not None and spec.contract_size > 0.0:
        risk = sl_dist * spec.contract_size * volume
    else:
        risk = sl_dist * 100.0 * volume
    return round(max(0.0, risk), 2)


def estimate_open_positions_risk(
    positions: List[PositionSnapshot],
    specs_by_symbol: Optional[Dict[str, SymbolSpecSnapshot]] = None,
) -> float:
    """Sum monetary stop-loss risk across all open positions (breakeven/trailing SL in profit counts as 0)."""
    total = 0.0
    specs = specs_by_symbol or {}
    for pos in positions:
        if pos.sl is None or pos.sl <= 0.0:
            # Conservative fallback for unprotected open positions
            total += max(0.0, -pos.profit) + (pos.volume * 100.0)
            continue
        if pos.direction == "BUY" and pos.sl >= pos.entry_price:
            continue
        if pos.direction == "SELL" and pos.sl <= pos.entry_price:
            continue
        spec = specs.get(pos.symbol.upper()) or specs.get(pos.symbol)
        risk = calculate_monetary_risk(pos.entry_price, pos.sl, pos.volume, spec)
        if risk is not None:
            total += risk
    return round(total, 2)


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
    daily_start_equity: Optional[float] = None,
    peak_equity: Optional[float] = None,
    specs_by_symbol: Optional[Dict[str, SymbolSpecSnapshot]] = None,
    signal_record: Optional[Dict[str, Any]] = None,
    unresolved_intents: Optional[List[Dict[str, Any]]] = None,
    selected_instrument: Optional[str] = None,
    lock_generation: Optional[int] = None,
    selected_broker_symbol: Optional[str] = None,
) -> OrderValidationResponse:
    now = now_epoch if now_epoch is not None else int(time.time())
    reasons: List[str] = []

    target_instrument = (selected_instrument or settings.selected_instrument).strip().upper()
    if target_instrument not in SUPPORTED_INSTRUMENTS:
        reasons.append(f"Invalid active hard-lock instrument '{target_instrument}'.")

    req_sym = req.symbol.strip().upper()
    if not is_symbol_locked_match(req_sym, target_instrument, selected_broker_symbol):
        reasons.append(
            f"Instrument hard lock violation: active instrument is {target_instrument}, "
            f"order request for '{req.symbol}' is rejected."
        )

    if require_execution_enabled and not execution_enabled:
        reasons.append("Execution is DISABLED by safety policy. Explicitly authorize DEMO execution first.")

    if unresolved_intents:
        reasons.append(
            f"Execution paused: {len(unresolved_intents)} ambiguous MT5 order intent(s) awaiting reconciliation."
        )

    if signal_record is not None:
        sig_sym = str(signal_record.get("symbol") or "").strip().upper()
        if sig_sym and sig_sym != target_instrument:
            reasons.append(
                f"Instrument hard lock violation: signal '{signal_record.get('signal_id')}' targets '{sig_sym}' "
                f"(active={target_instrument})."
            )
        if signal_record.get("archived"):
            reasons.append(
                f"Stale signal '{signal_record.get('signal_id')}' is archived and invalidated after instrument switch."
            )
        if lock_generation is not None:
            sig_gen = int(signal_record.get("instrument_lock_generation") or signal_record.get("lock_version") or 1)
            if sig_gen != int(lock_generation):
                reasons.append(
                    f"Stale signal '{signal_record.get('signal_id')}' from lock generation {sig_gen} rejected "
                    f"(active generation={lock_generation})."
                )
        raw_sig_status = str(signal_record.get("status") or signal_record.get("execution_status") or "")
        sig_status = normalize_signal_status(raw_sig_status)
        sig_exp = int(signal_record.get("expires_epoch", 0))
        if sig_exp < now or sig_status == "EXPIRED":
            reasons.append(f"Signal '{signal_record.get('signal_id')}' has expired (TTL exceeded).")
        elif sig_status not in ("DETECTED", "VALIDATED", "QUEUED", "EXECUTING"):
            reasons.append(
                f"Signal '{signal_record.get('signal_id')}' already consumed (status={sig_status})."
            )

    if account is None:
        reasons.append("MT5 terminal/account is unavailable or disconnected.")
        return OrderValidationResponse(valid=False, reasons=reasons, execution_enabled=execution_enabled)

    _, _, _, acct_reasons = verify_broker_and_server(account, settings)
    reasons.extend(acct_reasons)

    if not account.trade_allowed:
        reasons.append("Account trading is disabled on this MT5 account.")

    if account.equity <= 0.0:
        reasons.append("Account equity is zero or negative.")
    if account.free_margin <= 0.0:
        reasons.append("Insufficient free margin on MT5 account.")
    if account.margin > 0.0 and account.margin_level < settings.min_margin_level_pct:
        reasons.append(
            f"Margin level {account.margin_level:.1f}% is below minimum {settings.min_margin_level_pct:.1f}%."
        )

    daily_dd_pct = 0.0
    if daily_start_equity is not None and daily_start_equity > 0.0:
        daily_dd_pct = round(max(0.0, ((daily_start_equity - account.equity) / daily_start_equity) * 100.0), 3)
        if daily_dd_pct >= settings.max_daily_drawdown_pct:
            reasons.append(
                f"Daily drawdown limit reached ({daily_dd_pct:.2f}% >= {settings.max_daily_drawdown_pct:.2f}%)."
            )

    peak_dd_pct = 0.0
    if peak_equity is not None and peak_equity > 0.0:
        peak_dd_pct = round(max(0.0, ((peak_equity - account.equity) / peak_equity) * 100.0), 3)
        if peak_dd_pct >= settings.max_peak_drawdown_pct:
            reasons.append(
                f"Peak equity drawdown limit reached ({peak_dd_pct:.2f}% >= {settings.max_peak_drawdown_pct:.2f}%)."
            )

    if quote is None:
        reasons.append(f"Symbol '{req.symbol}' is unavailable or has no live market quote on MT5.")
        return OrderValidationResponse(
            valid=False,
            reasons=reasons,
            execution_enabled=execution_enabled,
            daily_drawdown_pct=daily_dd_pct,
            peak_drawdown_pct=peak_dd_pct,
        )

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

    # Portfolio lot & concurrent count limits
    if len(positions) >= settings.max_concurrent_positions:
        reasons.append(
            f"Max concurrent positions reached ({len(positions)}/{settings.max_concurrent_positions})."
        )
    aggregate_lots = sum(p.volume for p in positions) + req.volume
    if aggregate_lots > settings.max_total_exposure_lots + 1e-9:
        reasons.append(
            f"Total exposure {aggregate_lots:.2f} lots exceeds max {settings.max_total_exposure_lots:.2f} lots."
        )

    if not math.isfinite(quote.bid) or not math.isfinite(quote.ask) or quote.bid <= 0.0 or quote.ask <= 0.0 or quote.ask < quote.bid:
        reasons.append(f"Invalid market quote prices for {spec.broker_symbol}: bid={quote.bid}, ask={quote.ask}.")

    # Entry, Stop-Loss, Take-Profit validation
    entry = quote.ask if req.direction == "BUY" else quote.bid
    min_stop_dist = max(spec.stops_level * spec.point, spec.point * 2.0)

    if req.stop_loss is None:
        reasons.append("Stop-loss is mandatory for all automated or validated orders.")
    elif not math.isfinite(req.stop_loss) or req.stop_loss <= 0.0:
        reasons.append(f"Invalid stop-loss {req.stop_loss}: must be strictly positive (> 0).")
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
        if not math.isfinite(req.take_profit) or req.take_profit <= 0.0:
            reasons.append(f"Invalid take-profit {req.take_profit}: must be strictly positive (> 0).")
        elif req.direction == "BUY" and req.take_profit <= entry + min_stop_dist:
            reasons.append(
                f"Invalid BUY take-profit {req.take_profit:.{spec.digits}f}: must be above Ask {entry:.{spec.digits}f}."
            )
        elif req.direction == "SELL" and req.take_profit >= entry - min_stop_dist:
            reasons.append(
                f"Invalid SELL take-profit {req.take_profit:.{spec.digits}f}: must be below Bid {entry:.{spec.digits}f}."
            )

    # Monetary SL risk & aggregate portfolio risk validation
    merged_specs: Dict[str, SymbolSpecSnapshot] = dict(specs_by_symbol or {})
    merged_specs[spec.broker_symbol.upper()] = spec
    merged_specs[spec.broker_symbol] = spec
    open_risk_amount = estimate_open_positions_risk(positions, merged_specs)
    trade_risk_amount = calculate_monetary_risk(entry, req.stop_loss, req.volume, spec)
    trade_risk_pct: Optional[float] = None
    total_open_risk_pct: Optional[float] = None

    if trade_risk_amount is not None and account.equity > 0.0:
        trade_risk_pct = round((trade_risk_amount / account.equity) * 100.0, 3)
        total_open_risk_pct = round(((open_risk_amount + trade_risk_amount) / account.equity) * 100.0, 3)
        if trade_risk_pct > settings.max_risk_per_trade_pct + 1e-6:
            reasons.append(
                f"Trade monetary risk {trade_risk_pct:.2f}% (${trade_risk_amount:.2f}) exceeds max {settings.max_risk_per_trade_pct:.2f}% per trade."
            )
        if total_open_risk_pct > settings.max_total_open_risk_pct + 1e-6:
            reasons.append(
                f"Total open monetary risk {total_open_risk_pct:.2f}% exceeds max {settings.max_total_open_risk_pct:.2f}%."
            )

    # Duplicate-order cooldown protection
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
        estimated_risk_amount=trade_risk_amount,
        estimated_risk_pct=trade_risk_pct,
        total_open_risk_pct=total_open_risk_pct,
        daily_drawdown_pct=daily_dd_pct,
        peak_drawdown_pct=peak_dd_pct,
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
    """Scans real MT5 OHLC candles strictly for the locked single instrument across restarts."""

    def __init__(self, settings: BridgeSettings, lock_generation: int = 1) -> None:
        self._settings = settings
        self._selected_instrument: str = validate_single_instrument(settings.selected_instrument)
        self._lock_generation: int = max(1, int(lock_generation))
        self._seen_signal_keys: Dict[str, int] = {}
        self.last_rejection_reason: Optional[str] = None

    @property
    def selected_instrument(self) -> str:
        return self._selected_instrument

    @property
    def lock_generation(self) -> int:
        return self._lock_generation

    def configure_lock(
        self,
        selected_instrument: str,
        lock_generation: int,
        known_keys: Optional[Dict[str, int]] = None,
    ) -> None:
        self._selected_instrument = validate_single_instrument(selected_instrument)
        self._lock_generation = max(1, int(lock_generation))
        self._seen_signal_keys = dict(known_keys or {})
        self.last_rejection_reason = None

    def seed_seen_keys(self, keys: Dict[str, int]) -> None:
        if keys:
            self._seen_signal_keys.update(keys)

    def scan_symbol(
        self,
        quote: QuoteSnapshot,
        candles: List[CandleSnapshot],
        timeframe: str = "M1",
        now_epoch: Optional[int] = None,
    ) -> Optional[SignalItem]:
        self.last_rejection_reason = None
        now = now_epoch if now_epoch is not None else int(time.time())
        if quote is None:
            return None
        req_sym = (quote.requested_symbol or "").strip().upper()
        if req_sym != self._selected_instrument:
            return None
        if not quote.spec.available or quote.spec.trade_mode == "DISABLED":
            return None
        if (
            not math.isfinite(quote.bid)
            or not math.isfinite(quote.ask)
            or quote.bid <= 0.0
            or quote.ask <= 0.0
            or quote.ask < quote.bid
        ):
            self.last_rejection_reason = (
                f"Rejected {req_sym} scan: invalid live quote bid={quote.bid}, ask={quote.ask}."
            )
            return None

        quote_age = max(0, now - quote.tick_epoch)
        if quote_age > self._settings.max_quote_age_sec:
            return None
        if quote.spread_points > self._settings.max_spread_points:
            return None
        if len(candles) < 55:
            return None

        for c in candles[-55:]:
            vals = (c.open, c.high, c.low, c.close)
            if not all(math.isfinite(v) and v > 0.0 for v in vals) or c.high < c.low:
                self.last_rejection_reason = (
                    f"Rejected {req_sym} scan: non-positive or malformed OHLC candle at epoch {c.time}."
                )
                return None

        last_candle = candles[-1]
        prev_candle = candles[-2]
        if max(0, now - last_candle.time) > 300:
            # Avoid generating stale signals on closed weekend/idle feeds
            return None

        mid = (quote.bid + quote.ask) * 0.5
        close_diff_ratio = abs(last_candle.close - mid) / max(mid, 1e-12)
        if close_diff_ratio > 0.15:
            self.last_rejection_reason = (
                f"Rejected {req_sym} scan: candle close {last_candle.close} diverges "
                f"{close_diff_ratio * 100:.1f}% from live mid {mid}."
            )
            return None

        closes = [c.close for c in candles]
        ema9 = _ema_series(closes, 9)[-1]
        ema21 = _ema_series(closes, 21)[-1]
        ema50 = _ema_series(closes, 50)[-1]
        atr = _atr_latest(candles, 14)
        rsi = _rsi_latest(closes, 14)
        if (
            atr is None
            or not math.isfinite(atr)
            or atr <= 0.0
            or rsi is None
            or not math.isfinite(rsi)
        ):
            return None

        if atr > mid * 0.25:
            self.last_rejection_reason = (
                f"Rejected {req_sym} scan: ATR(14)={atr} exceeds 25% sanity bound for mid={mid}."
            )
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

        digits = max(0, int(quote.digits))
        point = quote.spec.point if quote.spec.point and quote.spec.point > 0.0 else (10.0 ** (-digits))
        tick = quote.spec.tick_size if quote.spec.tick_size and quote.spec.tick_size > 0.0 else point

        def _quantize(val: float) -> float:
            if tick > 0.0:
                val = round(val / tick) * tick
            return round(val, digits)

        entry = _quantize(quote.ask if direction == "BUY" else quote.bid)
        min_stop_dist = max(float(quote.spec.stops_level) * point, point * 2.0, tick)
        sl_dist = max(atr * 1.5, min_stop_dist * 1.5)
        tp_dist = sl_dist * 1.8
        sl = _quantize(entry - sl_dist if direction == "BUY" else entry + sl_dist)
        tp = _quantize(entry + tp_dist if direction == "BUY" else entry - tp_dist)

        if not all(math.isfinite(v) and v > 0.0 for v in (entry, sl, tp)):
            self.last_rejection_reason = (
                f"Rejected invalid {direction} signal on {req_sym}: non-positive price values "
                f"(entry={entry}, sl={sl}, tp={tp})."
            )
            return None

        eps = point * 0.1
        if direction == "BUY":
            if sl >= entry - min_stop_dist + eps or tp <= entry + min_stop_dist - eps:
                self.last_rejection_reason = (
                    f"Rejected invalid BUY signal on {req_sym}: entry={entry:.{digits}f}, "
                    f"sl={sl:.{digits}f}, tp={tp:.{digits}f}, min_stop_dist={min_stop_dist:.{digits}f}."
                )
                return None
        else:
            if sl <= entry + min_stop_dist - eps or tp >= entry - min_stop_dist + eps:
                self.last_rejection_reason = (
                    f"Rejected invalid SELL signal on {req_sym}: entry={entry:.{digits}f}, "
                    f"sl={sl:.{digits}f}, tp={tp:.{digits}f}, min_stop_dist={min_stop_dist:.{digits}f}."
                )
                return None

        self._seen_signal_keys[dedup_key] = now
        rr = round(abs(tp - entry) / max(abs(entry - sl), 1e-9), 2)

        trend_strength = min(0.25, (abs(ema9 - ema21) / max(atr, 1e-9)) * 0.15)
        rsi_score = 0.15 if (45.0 <= rsi <= 68.0 if direction == "BUY" else 32.0 <= rsi <= 55.0) else 0.08
        disp_score = min(0.15, (body / max(atr, 1e-9)) * 0.10)
        confidence = round(min(0.95, 0.45 + trend_strength + rsi_score + disp_score), 3)

        regime = "STRONG_BULLISH" if direction == "BUY" else "STRONG_BEARISH"
        rationale = (
            f"EMA9/21/50 aligned {direction}, RSI(14)={rsi:.1f}, ATR(14)={atr:.{digits}f}, "
            f"Spread={quote.spread_points:.1f} pts."
        )
        expires_epoch = now + self._settings.signal_ttl_sec

        return SignalItem(
            signal_id=dedup_key,
            symbol=quote.requested_symbol,
            timeframe=timeframe,
            direction=direction,
            entry_price=entry,
            stop_loss=sl,
            take_profit=tp,
            risk_reward_ratio=rr,
            strategy="EMA_MOMENTUM_ATR_V1",
            confidence=confidence,
            regime=regime,
            rationale=rationale,
            candle_epoch=last_candle.time,
            created_epoch=now,
            expires_epoch=expires_epoch,
            execution_status="DETECTED",
            status="DETECTED",
            ema9=round(ema9, digits),
            ema21=round(ema21, digits),
            ema50=round(ema50, digits),
            rsi14=round(rsi, 2),
            atr14=round(atr, digits),
            spread_points=round(quote.spread_points, 2),
            quote_age_sec=quote_age,
            validation_passed=None,
            validation_reasons=[],
            updated_epoch=now,
            created_utc=epoch_to_utc(now),
            updated_utc=epoch_to_utc(now),
            expires_utc=epoch_to_utc(expires_epoch),
            instrument_lock_generation=self._lock_generation,
            lock_version=self._lock_generation,
            archived=False,
        )
