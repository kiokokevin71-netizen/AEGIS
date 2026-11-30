from __future__ import annotations

import json
import sqlite3
import threading
import time
import uuid
from typing import Any, Dict, List, Optional, Tuple


CANONICAL_SIGNAL_STATUSES = {
    "DETECTED",
    "VALIDATED",
    "QUEUED",
    "EXECUTING",
    "EXECUTED",
    "REJECTED",
    "EXPIRED",
    "CANCELLED",
    "UNKNOWN",
}


def epoch_to_utc(epoch: Optional[int]) -> Optional[str]:
    if epoch is None:
        return None
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(int(epoch)))


def normalize_signal_status(raw: Optional[str]) -> str:
    val = (raw or "").strip().upper()
    mapping = {
        "SCAN_ONLY": "DETECTED",
        "CLAIMED": "EXECUTING",
        "PENDING": "QUEUED",
        "AMBIGUOUS": "UNKNOWN",
    }
    val = mapping.get(val, val)
    return val if val in CANONICAL_SIGNAL_STATUSES else "UNKNOWN"


class BridgeDatabase:
    """Thread-safe SQLite store with atomic signal claiming, persistent alerts, execution intents, and equity state."""

    def __init__(self, db_path: str) -> None:
        self._db_path = db_path
        self._lock = threading.Lock()
        self._conn = sqlite3.connect(db_path, check_same_thread=False)
        self._conn.row_factory = sqlite3.Row
        self._init_schema()

    def _init_schema(self) -> None:
        with self._lock:
            cur = self._conn.cursor()
            cur.execute("PRAGMA journal_mode=WAL")
            cur.execute(
                """
                CREATE TABLE IF NOT EXISTS execution_audit (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    timestamp_epoch INTEGER NOT NULL,
                    symbol TEXT NOT NULL,
                    direction TEXT NOT NULL,
                    volume REAL NOT NULL,
                    requested_sl REAL,
                    requested_tp REAL,
                    executed INTEGER NOT NULL,
                    retcode INTEGER NOT NULL,
                    ticket INTEGER,
                    filled_price REAL,
                    message TEXT NOT NULL
                )
                """
            )
            cur.execute(
                """
                CREATE TABLE IF NOT EXISTS signal_history (
                    signal_id TEXT PRIMARY KEY,
                    symbol TEXT NOT NULL,
                    timeframe TEXT NOT NULL,
                    direction TEXT NOT NULL,
                    entry_price REAL NOT NULL,
                    stop_loss REAL,
                    take_profit REAL,
                    risk_reward_ratio REAL,
                    strategy TEXT NOT NULL,
                    confidence REAL NOT NULL,
                    regime TEXT NOT NULL,
                    rationale TEXT NOT NULL,
                    candle_epoch INTEGER NOT NULL,
                    created_epoch INTEGER NOT NULL,
                    expires_epoch INTEGER NOT NULL,
                    execution_status TEXT NOT NULL,
                    claimed_by TEXT,
                    claimed_epoch INTEGER,
                    updated_epoch INTEGER,
                    execution_intent_id TEXT,
                    execution_ticket INTEGER,
                    execution_error TEXT,
                    ema9 REAL,
                    ema21 REAL,
                    ema50 REAL,
                    rsi14 REAL,
                    atr14 REAL,
                    spread_points REAL,
                    quote_age_sec INTEGER,
                    validation_passed INTEGER,
                    validation_reasons_json TEXT,
                    rejection_reason TEXT,
                    created_utc TEXT,
                    updated_utc TEXT,
                    expires_utc TEXT,
                    instrument_lock_generation INTEGER NOT NULL DEFAULT 1,
                    archived INTEGER NOT NULL DEFAULT 0,
                    invalidated_reason TEXT
                )
                """
            )
            self._migrate_signal_columns(cur)
            cur.execute(
                """
                CREATE TABLE IF NOT EXISTS instrument_lock_state (
                    id INTEGER PRIMARY KEY CHECK (id = 1),
                    selected_instrument TEXT NOT NULL,
                    lock_generation INTEGER NOT NULL DEFAULT 1,
                    updated_epoch INTEGER NOT NULL,
                    updated_reason TEXT NOT NULL
                )
                """
            )
            cur.execute(
                """
                CREATE TABLE IF NOT EXISTS execution_intents (
                    intent_id TEXT PRIMARY KEY,
                    signal_id TEXT,
                    symbol TEXT NOT NULL,
                    direction TEXT NOT NULL,
                    volume REAL NOT NULL,
                    requested_sl REAL,
                    requested_tp REAL,
                    comment TEXT NOT NULL,
                    status TEXT NOT NULL,
                    retcode INTEGER,
                    ticket INTEGER,
                    deal INTEGER,
                    filled_price REAL,
                    created_epoch INTEGER NOT NULL,
                    updated_epoch INTEGER NOT NULL,
                    reconciled INTEGER NOT NULL DEFAULT 0,
                    error_message TEXT
                )
                """
            )
            cur.execute(
                """
                CREATE TABLE IF NOT EXISTS account_equity_state (
                    account_key TEXT PRIMARY KEY,
                    day_key TEXT NOT NULL,
                    daily_start_equity REAL NOT NULL,
                    peak_equity REAL NOT NULL,
                    updated_epoch INTEGER NOT NULL
                )
                """
            )
            cur.execute(
                """
                CREATE TABLE IF NOT EXISTS connection_events (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    timestamp_epoch INTEGER NOT NULL,
                    event_type TEXT NOT NULL,
                    severity TEXT NOT NULL,
                    details TEXT NOT NULL
                )
                """
            )
            cur.execute(
                """
                CREATE TABLE IF NOT EXISTS alerts (
                    alert_id TEXT PRIMARY KEY,
                    dedup_key TEXT NOT NULL UNIQUE,
                    category TEXT NOT NULL,
                    severity TEXT NOT NULL,
                    source TEXT NOT NULL,
                    symbol TEXT,
                    signal_id TEXT,
                    ticket INTEGER,
                    message TEXT NOT NULL,
                    created_epoch INTEGER NOT NULL,
                    created_utc TEXT NOT NULL,
                    acknowledged INTEGER NOT NULL DEFAULT 0,
                    acknowledged_epoch INTEGER,
                    acknowledged_utc TEXT,
                    acknowledged_by TEXT
                )
                """
            )
            cur.execute("CREATE INDEX IF NOT EXISTS idx_signals_created ON signal_history(created_epoch DESC)")
            cur.execute("CREATE INDEX IF NOT EXISTS idx_signals_status ON signal_history(execution_status)")
            cur.execute("CREATE INDEX IF NOT EXISTS idx_alerts_created ON alerts(created_epoch DESC)")
            cur.execute("CREATE INDEX IF NOT EXISTS idx_alerts_filter ON alerts(category, severity, acknowledged)")
            self._conn.commit()

    def _migrate_signal_columns(self, cur: sqlite3.Cursor) -> None:
        existing = {row[1] for row in cur.execute("PRAGMA table_info(signal_history)").fetchall()}
        migrations = [
            ("claimed_by", "TEXT"),
            ("claimed_epoch", "INTEGER"),
            ("updated_epoch", "INTEGER"),
            ("execution_intent_id", "TEXT"),
            ("execution_ticket", "INTEGER"),
            ("execution_error", "TEXT"),
            ("ema9", "REAL"),
            ("ema21", "REAL"),
            ("ema50", "REAL"),
            ("rsi14", "REAL"),
            ("atr14", "REAL"),
            ("spread_points", "REAL"),
            ("quote_age_sec", "INTEGER"),
            ("validation_passed", "INTEGER"),
            ("validation_reasons_json", "TEXT"),
            ("rejection_reason", "TEXT"),
            ("created_utc", "TEXT"),
            ("updated_utc", "TEXT"),
            ("expires_utc", "TEXT"),
            ("instrument_lock_generation", "INTEGER DEFAULT 1"),
            ("archived", "INTEGER DEFAULT 0"),
            ("invalidated_reason", "TEXT"),
        ]
        for col, col_type in migrations:
            if col not in existing:
                cur.execute(f"ALTER TABLE signal_history ADD COLUMN {col} {col_type}")

    def close(self) -> None:
        with self._lock:
            self._conn.close()

    def get_or_init_instrument_lock(
        self,
        default_instrument: str = "XAUUSD",
        now_epoch: Optional[int] = None,
    ) -> Dict[str, Any]:
        now = now_epoch if now_epoch is not None else int(time.time())
        clean_default = default_instrument.strip().upper() or "XAUUSD"
        with self._lock:
            row = self._conn.execute(
                "SELECT selected_instrument, lock_generation, updated_epoch, updated_reason FROM instrument_lock_state WHERE id = 1"
            ).fetchone()
            if row is not None:
                return {
                    "selected_instrument": str(row["selected_instrument"]).strip().upper(),
                    "lock_generation": int(row["lock_generation"] or 1),
                    "updated_epoch": int(row["updated_epoch"] or now),
                    "updated_reason": str(row["updated_reason"] or "persisted"),
                }
            self._conn.execute(
                """
                INSERT INTO instrument_lock_state (
                    id, selected_instrument, lock_generation, updated_epoch, updated_reason
                ) VALUES (1, ?, 1, ?, 'startup_default')
                """,
                (clean_default, now),
            )
            self._conn.commit()
            return {
                "selected_instrument": clean_default,
                "lock_generation": 1,
                "updated_epoch": now,
                "updated_reason": "startup_default",
            }

    def set_instrument_lock(
        self,
        selected_instrument: str,
        lock_generation: int,
        reason: str,
        now_epoch: Optional[int] = None,
    ) -> Dict[str, Any]:
        now = now_epoch if now_epoch is not None else int(time.time())
        clean_sym = selected_instrument.strip().upper()
        gen = max(1, int(lock_generation))
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO instrument_lock_state (
                    id, selected_instrument, lock_generation, updated_epoch, updated_reason
                ) VALUES (1, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    selected_instrument = excluded.selected_instrument,
                    lock_generation = excluded.lock_generation,
                    updated_epoch = excluded.updated_epoch,
                    updated_reason = excluded.updated_reason
                """,
                (clean_sym, gen, now, reason),
            )
            self._conn.commit()
            return {
                "selected_instrument": clean_sym,
                "lock_generation": gen,
                "updated_epoch": now,
                "updated_reason": reason,
            }

    def _row_to_signal_dict(self, row: sqlite3.Row) -> Dict[str, Any]:
        d = dict(row)
        canonical = normalize_signal_status(d.get("execution_status"))
        d["execution_status"] = canonical
        d["status"] = canonical
        raw_reasons = d.get("validation_reasons_json")
        if raw_reasons:
            try:
                parsed = json.loads(raw_reasons)
                d["validation_reasons"] = [str(x) for x in parsed] if isinstance(parsed, list) else []
            except Exception:
                d["validation_reasons"] = []
        else:
            d["validation_reasons"] = []
        vp = d.get("validation_passed")
        d["validation_passed"] = None if vp is None else bool(vp)
        d["created_utc"] = d.get("created_utc") or epoch_to_utc(d.get("created_epoch"))
        d["updated_utc"] = d.get("updated_utc") or epoch_to_utc(d.get("updated_epoch") or d.get("created_epoch"))
        d["expires_utc"] = d.get("expires_utc") or epoch_to_utc(d.get("expires_epoch"))
        lock_gen = int(d.get("instrument_lock_generation") or 1)
        d["instrument_lock_generation"] = lock_gen
        d["lock_version"] = lock_gen
        d["archived"] = bool(d.get("archived") or 0)
        return d

    def _row_to_alert_dict(self, row: sqlite3.Row) -> Dict[str, Any]:
        d = dict(row)
        d["acknowledged"] = bool(d.get("acknowledged", 0))
        return d

    def log_connection_event(self, event_type: str, severity: str, details: str) -> None:
        now = int(time.time())
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO connection_events (timestamp_epoch, event_type, severity, details)
                VALUES (?, ?, ?, ?)
                """,
                (now, event_type, severity, details),
            )
            self._conn.commit()

    def log_execution_audit(
        self,
        symbol: str,
        direction: str,
        volume: float,
        requested_sl: Optional[float],
        requested_tp: Optional[float],
        executed: bool,
        retcode: int,
        ticket: Optional[int],
        filled_price: Optional[float],
        message: str,
        timestamp_epoch: Optional[int] = None,
    ) -> None:
        now = timestamp_epoch if timestamp_epoch is not None else int(time.time())
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO execution_audit (
                    timestamp_epoch, symbol, direction, volume, requested_sl, requested_tp,
                    executed, retcode, ticket, filled_price, message
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    now,
                    symbol,
                    direction,
                    volume,
                    requested_sl,
                    requested_tp,
                    1 if executed else 0,
                    retcode,
                    ticket,
                    filled_price,
                    message,
                ),
            )
            self._conn.commit()

    def save_signal(self, signal: Dict[str, Any]) -> bool:
        """Persist new signal only once (ON CONFLICT DO NOTHING) so execution state is never clobbered."""
        now = int(signal.get("created_epoch") or time.time())
        canonical_status = normalize_signal_status(signal.get("status") or signal.get("execution_status") or "DETECTED")
        reasons_list = signal.get("validation_reasons") or []
        reasons_json = json.dumps(reasons_list) if reasons_list else None
        vp = signal.get("validation_passed")
        vp_int = None if vp is None else (1 if vp else 0)
        created_epoch = int(signal["created_epoch"])
        expires_epoch = int(signal["expires_epoch"])
        created_utc = signal.get("created_utc") or epoch_to_utc(created_epoch)
        updated_utc = signal.get("updated_utc") or epoch_to_utc(now)
        expires_utc = signal.get("expires_utc") or epoch_to_utc(expires_epoch)
        lock_gen = int(signal.get("instrument_lock_generation") or signal.get("lock_version") or 1)
        archived_int = 1 if signal.get("archived") else 0
        invalidated_reason = signal.get("invalidated_reason")
        with self._lock:
            cur = self._conn.execute(
                """
                INSERT INTO signal_history (
                    signal_id, symbol, timeframe, direction, entry_price, stop_loss, take_profit,
                    risk_reward_ratio, strategy, confidence, regime, rationale, candle_epoch,
                    created_epoch, expires_epoch, execution_status, updated_epoch,
                    ema9, ema21, ema50, rsi14, atr14, spread_points, quote_age_sec,
                    validation_passed, validation_reasons_json, rejection_reason,
                    created_utc, updated_utc, expires_utc,
                    instrument_lock_generation, archived, invalidated_reason
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(signal_id) DO NOTHING
                """,
                (
                    signal["signal_id"],
                    str(signal["symbol"]).strip().upper(),
                    signal["timeframe"],
                    signal["direction"],
                    signal["entry_price"],
                    signal.get("stop_loss"),
                    signal.get("take_profit"),
                    signal.get("risk_reward_ratio"),
                    signal["strategy"],
                    signal["confidence"],
                    signal["regime"],
                    signal["rationale"],
                    signal["candle_epoch"],
                    created_epoch,
                    expires_epoch,
                    canonical_status,
                    now,
                    signal.get("ema9"),
                    signal.get("ema21"),
                    signal.get("ema50"),
                    signal.get("rsi14"),
                    signal.get("atr14"),
                    signal.get("spread_points"),
                    signal.get("quote_age_sec"),
                    vp_int,
                    reasons_json,
                    signal.get("rejection_reason"),
                    created_utc,
                    updated_utc,
                    expires_utc,
                    lock_gen,
                    archived_int,
                    invalidated_reason,
                ),
            )
            self._conn.commit()
            return cur.rowcount > 0

    def update_signal_validation(
        self,
        signal_id: str,
        validation_passed: bool,
        validation_reasons: List[str],
        status: Optional[str] = None,
        rejection_reason: Optional[str] = None,
        now_epoch: Optional[int] = None,
    ) -> Optional[Dict[str, Any]]:
        now = now_epoch if now_epoch is not None else int(time.time())
        canonical_status = normalize_signal_status(status or ("VALIDATED" if validation_passed else "REJECTED"))
        reasons_json = json.dumps(validation_reasons or [])
        with self._lock:
            self._conn.execute(
                """
                UPDATE signal_history
                SET execution_status = ?,
                    validation_passed = ?,
                    validation_reasons_json = ?,
                    rejection_reason = COALESCE(?, rejection_reason),
                    updated_epoch = ?,
                    updated_utc = ?
                WHERE signal_id = ?
                  AND execution_status IN ('DETECTED', 'VALIDATED', 'QUEUED', 'SCAN_ONLY')
                """,
                (
                    canonical_status,
                    1 if validation_passed else 0,
                    reasons_json,
                    rejection_reason,
                    now,
                    epoch_to_utc(now),
                    signal_id,
                ),
            )
            row = self._conn.execute(
                "SELECT * FROM signal_history WHERE signal_id = ?",
                (signal_id,),
            ).fetchone()
            self._conn.commit()
            return self._row_to_signal_dict(row) if row is not None else None

    def expire_stale_signals(self, now_epoch: Optional[int] = None) -> List[Dict[str, Any]]:
        now = now_epoch if now_epoch is not None else int(time.time())
        utc_now = epoch_to_utc(now)
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT signal_id FROM signal_history
                WHERE execution_status IN ('DETECTED', 'VALIDATED', 'QUEUED', 'SCAN_ONLY')
                  AND expires_epoch < ?
                """,
                (now,),
            ).fetchall()
            if not rows:
                return []
            ids = [str(r["signal_id"]) for r in rows]
            placeholders = ",".join("?" for _ in ids)
            self._conn.execute(
                f"""
                UPDATE signal_history
                SET execution_status = 'EXPIRED',
                    rejection_reason = COALESCE(rejection_reason, 'Signal TTL expired before execution'),
                    execution_error = COALESCE(execution_error, 'Signal TTL expired before execution'),
                    updated_epoch = ?,
                    updated_utc = ?
                WHERE signal_id IN ({placeholders})
                """,
                (now, utc_now, *ids),
            )
            updated_rows = self._conn.execute(
                f"SELECT * FROM signal_history WHERE signal_id IN ({placeholders})",
                tuple(ids),
            ).fetchall()
            self._conn.commit()
            return [self._row_to_signal_dict(r) for r in updated_rows]

    def invalidate_and_archive_signals_for_switch(
        self,
        previous_symbol: Optional[str] = None,
        previous_generation: Optional[int] = None,
        reason: str = "Instrument hard lock switched; prior signals invalidated and archived",
        now_epoch: Optional[int] = None,
    ) -> int:
        now = now_epoch if now_epoch is not None else int(time.time())
        utc_now = epoch_to_utc(now)
        where = ["COALESCE(archived, 0) = 0"]
        params: List[Any] = []
        if previous_symbol and previous_generation is not None:
            where.append("(UPPER(symbol) = ? OR COALESCE(instrument_lock_generation, 1) <= ?)")
            params.extend([previous_symbol.strip().upper(), int(previous_generation)])
        elif previous_symbol:
            where.append("UPPER(symbol) = ?")
            params.append(previous_symbol.strip().upper())
        elif previous_generation is not None:
            where.append("COALESCE(instrument_lock_generation, 1) <= ?")
            params.append(int(previous_generation))

        where_sql = " AND ".join(where)
        with self._lock:
            cur1 = self._conn.execute(
                f"""
                UPDATE signal_history
                SET execution_status = 'CANCELLED',
                    archived = 1,
                    invalidated_reason = ?,
                    rejection_reason = COALESCE(rejection_reason, ?),
                    execution_error = COALESCE(execution_error, ?),
                    updated_epoch = ?,
                    updated_utc = ?
                WHERE {where_sql}
                  AND execution_status IN ('DETECTED', 'VALIDATED', 'QUEUED', 'SCAN_ONLY', 'EXECUTING', 'CLAIMED')
                """,
                (reason, reason, reason, now, utc_now, *params),
            )
            cur2 = self._conn.execute(
                f"""
                UPDATE signal_history
                SET archived = 1,
                    invalidated_reason = COALESCE(invalidated_reason, ?),
                    updated_epoch = ?,
                    updated_utc = ?
                WHERE {where_sql}
                """,
                (reason, now, utc_now, *params),
            )
            self._conn.commit()
            return int(cur1.rowcount or 0) + int(cur2.rowcount or 0)

    def get_known_signal_keys(
        self,
        limit: int = 500,
        symbol: Optional[str] = None,
        lock_generation: Optional[int] = None,
    ) -> Dict[str, int]:
        where = ["COALESCE(archived, 0) = 0"]
        params: List[Any] = []
        if symbol:
            where.append("UPPER(symbol) = ?")
            params.append(symbol.strip().upper())
        if lock_generation is not None:
            where.append("COALESCE(instrument_lock_generation, 1) = ?")
            params.append(int(lock_generation))
        where_sql = "WHERE " + " AND ".join(where)
        with self._lock:
            rows = self._conn.execute(
                f"SELECT signal_id, created_epoch FROM signal_history {where_sql} ORDER BY created_epoch DESC LIMIT ?",
                tuple(params + [limit]),
            ).fetchall()
            return {str(r["signal_id"]): int(r["created_epoch"]) for r in rows}

    def get_signal(self, signal_id: str) -> Optional[Dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM signal_history WHERE signal_id = ?",
                (signal_id,),
            ).fetchone()
            return self._row_to_signal_dict(row) if row is not None else None

    def claim_signal(
        self,
        signal_id: str,
        claimed_by: str,
        now_epoch: Optional[int] = None,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        """Atomically transition an unexpired claimable signal to EXECUTING."""
        now = now_epoch if now_epoch is not None else int(time.time())
        utc_now = epoch_to_utc(now)
        with self._lock:
            self._conn.execute("BEGIN IMMEDIATE")
            try:
                row = self._conn.execute(
                    "SELECT * FROM signal_history WHERE signal_id = ?",
                    (signal_id,),
                ).fetchone()
                if row is None:
                    self._conn.commit()
                    return "NOT_FOUND", None

                current_status = normalize_signal_status(str(row["execution_status"]))
                expires_epoch = int(row["expires_epoch"])
                claimable = current_status in ("DETECTED", "VALIDATED", "QUEUED")
                if claimable and expires_epoch < now:
                    self._conn.execute(
                        """
                        UPDATE signal_history
                        SET execution_status = 'EXPIRED',
                            updated_epoch = ?,
                            updated_utc = ?,
                            rejection_reason = 'Signal TTL expired before execution',
                            execution_error = 'Signal TTL expired before execution'
                        WHERE signal_id = ?
                          AND execution_status IN ('DETECTED', 'VALIDATED', 'QUEUED', 'SCAN_ONLY')
                        """,
                        (now, utc_now, signal_id),
                    )
                    updated = self._conn.execute(
                        "SELECT * FROM signal_history WHERE signal_id = ?",
                        (signal_id,),
                    ).fetchone()
                    self._conn.commit()
                    return "EXPIRED", self._row_to_signal_dict(updated) if updated else self._row_to_signal_dict(row)

                cur = self._conn.execute(
                    """
                    UPDATE signal_history
                    SET execution_status = 'EXECUTING',
                        claimed_by = ?,
                        claimed_epoch = ?,
                        updated_epoch = ?,
                        updated_utc = ?
                    WHERE signal_id = ?
                      AND execution_status IN ('DETECTED', 'VALIDATED', 'QUEUED', 'SCAN_ONLY')
                      AND expires_epoch >= ?
                    """,
                    (claimed_by, now, now, utc_now, signal_id, now),
                )
                updated = self._conn.execute(
                    "SELECT * FROM signal_history WHERE signal_id = ?",
                    (signal_id,),
                ).fetchone()
                self._conn.commit()
                if cur.rowcount == 1:
                    return "CLAIMED", self._row_to_signal_dict(updated) if updated else None
                loser_status = "ALREADY_CLAIMED" if current_status == "EXECUTING" else current_status
                return loser_status, self._row_to_signal_dict(updated) if updated else self._row_to_signal_dict(row)
            except Exception:
                self._conn.rollback()
                raise

    def update_signal_status(
        self,
        signal_id: str,
        status: str,
        intent_id: Optional[str] = None,
        ticket: Optional[int] = None,
        error: Optional[str] = None,
        now_epoch: Optional[int] = None,
    ) -> Optional[Dict[str, Any]]:
        now = now_epoch if now_epoch is not None else int(time.time())
        canonical_status = normalize_signal_status(status)
        utc_now = epoch_to_utc(now)
        rejection = error if canonical_status in ("REJECTED", "EXPIRED", "CANCELLED") and error else None
        with self._lock:
            self._conn.execute(
                """
                UPDATE signal_history
                SET execution_status = ?,
                    updated_epoch = ?,
                    updated_utc = ?,
                    execution_intent_id = COALESCE(?, execution_intent_id),
                    execution_ticket = COALESCE(?, execution_ticket),
                    execution_error = ?,
                    rejection_reason = COALESCE(?, rejection_reason)
                WHERE signal_id = ?
                """,
                (canonical_status, now, utc_now, intent_id, ticket, error, rejection, signal_id),
            )
            row = self._conn.execute(
                "SELECT * FROM signal_history WHERE signal_id = ?",
                (signal_id,),
            ).fetchone()
            self._conn.commit()
            return self._row_to_signal_dict(row) if row is not None else None

    def list_signals(
        self,
        symbol: Optional[str] = None,
        direction: Optional[str] = None,
        timeframe: Optional[str] = None,
        status: Optional[str] = None,
        lock_generation: Optional[int] = None,
        include_archived: bool = False,
        archived_only: bool = False,
        limit: int = 50,
        offset: int = 0,
    ) -> Tuple[List[Dict[str, Any]], int]:
        where: List[str] = []
        params: List[Any] = []
        if archived_only:
            where.append("COALESCE(archived, 0) = 1")
        elif not include_archived:
            where.append("COALESCE(archived, 0) = 0")
        if lock_generation is not None:
            where.append("COALESCE(instrument_lock_generation, 1) = ?")
            params.append(int(lock_generation))
        if symbol:
            where.append("UPPER(symbol) = ?")
            params.append(symbol.strip().upper())
        if direction:
            where.append("UPPER(direction) = ?")
            params.append(direction.strip().upper())
        if timeframe:
            where.append("UPPER(timeframe) = ?")
            params.append(timeframe.strip().upper())
        if status:
            norm = normalize_signal_status(status)
            if norm == "DETECTED":
                where.append("UPPER(execution_status) IN ('DETECTED', 'SCAN_ONLY')")
            elif norm == "EXECUTING":
                where.append("UPPER(execution_status) IN ('EXECUTING', 'CLAIMED')")
            elif norm == "UNKNOWN":
                where.append("UPPER(execution_status) IN ('UNKNOWN', 'AMBIGUOUS')")
            elif norm == "QUEUED":
                where.append("UPPER(execution_status) IN ('QUEUED', 'PENDING')")
            else:
                where.append("UPPER(execution_status) = ?")
                params.append(norm)

        where_sql = ("WHERE " + " AND ".join(where)) if where else ""
        with self._lock:
            total_row = self._conn.execute(
                f"SELECT COUNT(*) AS cnt FROM signal_history {where_sql}",
                tuple(params),
            ).fetchone()
            total = int(total_row["cnt"]) if total_row is not None else 0
            rows = self._conn.execute(
                f"""
                SELECT * FROM signal_history
                {where_sql}
                ORDER BY created_epoch DESC
                LIMIT ? OFFSET ?
                """,
                tuple(params + [limit, offset]),
            ).fetchall()
            return [self._row_to_signal_dict(r) for r in rows], total

    def create_alert_if_new(
        self,
        category: str,
        severity: str,
        source: str,
        message: str,
        dedup_key: str,
        symbol: Optional[str] = None,
        signal_id: Optional[str] = None,
        ticket: Optional[int] = None,
        created_epoch: Optional[int] = None,
    ) -> Optional[Dict[str, Any]]:
        now = created_epoch if created_epoch is not None else int(time.time())
        created_utc = epoch_to_utc(now) or ""
        alert_id = f"alt_{uuid.uuid4().hex[:12]}"
        cat = category.strip().upper()
        sev = severity.strip().upper()
        with self._lock:
            cur = self._conn.execute(
                """
                INSERT INTO alerts (
                    alert_id, dedup_key, category, severity, source, symbol, signal_id, ticket,
                    message, created_epoch, created_utc, acknowledged
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)
                ON CONFLICT(dedup_key) DO NOTHING
                """,
                (alert_id, dedup_key, cat, sev, source, symbol, signal_id, ticket, message, now, created_utc),
            )
            if cur.rowcount == 0:
                self._conn.commit()
                return None
            row = self._conn.execute(
                "SELECT * FROM alerts WHERE alert_id = ?",
                (alert_id,),
            ).fetchone()
            self._conn.commit()
            return self._row_to_alert_dict(row) if row is not None else None

    def list_alerts(
        self,
        category: Optional[str] = None,
        severity: Optional[str] = None,
        symbol: Optional[str] = None,
        date_utc: Optional[str] = None,
        acknowledged: Optional[bool] = None,
        limit: int = 50,
        offset: int = 0,
    ) -> Tuple[List[Dict[str, Any]], int]:
        where: List[str] = []
        params: List[Any] = []
        if category:
            where.append("UPPER(category) = ?")
            params.append(category.strip().upper())
        if severity:
            where.append("UPPER(severity) = ?")
            params.append(severity.strip().upper())
        if symbol:
            where.append("UPPER(symbol) = ?")
            params.append(symbol.strip().upper())
        if date_utc:
            where.append("SUBSTR(created_utc, 1, 10) = ?")
            params.append(date_utc.strip()[:10])
        if acknowledged is not None:
            where.append("acknowledged = ?")
            params.append(1 if acknowledged else 0)

        where_sql = ("WHERE " + " AND ".join(where)) if where else ""
        with self._lock:
            total_row = self._conn.execute(
                f"SELECT COUNT(*) AS cnt FROM alerts {where_sql}",
                tuple(params),
            ).fetchone()
            total = int(total_row["cnt"]) if total_row is not None else 0
            rows = self._conn.execute(
                f"""
                SELECT * FROM alerts
                {where_sql}
                ORDER BY created_epoch DESC, rowid DESC
                LIMIT ? OFFSET ?
                """,
                tuple(params + [limit, offset]),
            ).fetchall()
            return [self._row_to_alert_dict(r) for r in rows], total

    def get_unread_alert_counts(self) -> Tuple[int, int]:
        with self._lock:
            row = self._conn.execute(
                """
                SELECT
                    COUNT(*) AS unread_cnt,
                    COALESCE(SUM(CASE WHEN UPPER(severity) = 'CRITICAL' THEN 1 ELSE 0 END), 0) AS critical_cnt
                FROM alerts
                WHERE acknowledged = 0
                """
            ).fetchone()
            if row is None:
                return 0, 0
            return int(row["unread_cnt"]), int(row["critical_cnt"])

    def acknowledge_alert(
        self,
        alert_id: str,
        acknowledged_by: str = "android_operator",
        now_epoch: Optional[int] = None,
    ) -> Optional[Dict[str, Any]]:
        """Mark an alert acknowledged while preserving its permanent history row."""
        now = now_epoch if now_epoch is not None else int(time.time())
        utc_now = epoch_to_utc(now)
        with self._lock:
            self._conn.execute(
                """
                UPDATE alerts
                SET acknowledged = 1,
                    acknowledged_epoch = COALESCE(acknowledged_epoch, ?),
                    acknowledged_utc = COALESCE(acknowledged_utc, ?),
                    acknowledged_by = COALESCE(acknowledged_by, ?)
                WHERE alert_id = ?
                """,
                (now, utc_now, acknowledged_by, alert_id),
            )
            row = self._conn.execute(
                "SELECT * FROM alerts WHERE alert_id = ?",
                (alert_id,),
            ).fetchone()
            self._conn.commit()
            return self._row_to_alert_dict(row) if row is not None else None

    def acknowledge_all_alerts(
        self,
        acknowledged_by: str = "android_operator",
        now_epoch: Optional[int] = None,
    ) -> int:
        now = now_epoch if now_epoch is not None else int(time.time())
        utc_now = epoch_to_utc(now)
        with self._lock:
            cur = self._conn.execute(
                """
                UPDATE alerts
                SET acknowledged = 1,
                    acknowledged_epoch = ?,
                    acknowledged_utc = ?,
                    acknowledged_by = ?
                WHERE acknowledged = 0
                """,
                (now, utc_now, acknowledged_by),
            )
            self._conn.commit()
            return int(cur.rowcount)

    def create_intent(
        self,
        intent_id: str,
        signal_id: Optional[str],
        symbol: str,
        direction: str,
        volume: float,
        requested_sl: Optional[float],
        requested_tp: Optional[float],
        comment: str,
        status: str = "SUBMITTING",
        now_epoch: Optional[int] = None,
    ) -> None:
        now = now_epoch if now_epoch is not None else int(time.time())
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO execution_intents (
                    intent_id, signal_id, symbol, direction, volume, requested_sl, requested_tp,
                    comment, status, created_epoch, updated_epoch, reconciled
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)
                """,
                (
                    intent_id,
                    signal_id,
                    symbol,
                    direction,
                    volume,
                    requested_sl,
                    requested_tp,
                    comment,
                    status,
                    now,
                    now,
                ),
            )
            self._conn.commit()

    def update_intent(
        self,
        intent_id: str,
        status: str,
        reconciled: bool,
        retcode: Optional[int] = None,
        ticket: Optional[int] = None,
        deal: Optional[int] = None,
        filled_price: Optional[float] = None,
        error_message: Optional[str] = None,
        now_epoch: Optional[int] = None,
    ) -> None:
        now = now_epoch if now_epoch is not None else int(time.time())
        with self._lock:
            self._conn.execute(
                """
                UPDATE execution_intents
                SET status = ?,
                    reconciled = ?,
                    retcode = COALESCE(?, retcode),
                    ticket = COALESCE(?, ticket),
                    deal = COALESCE(?, deal),
                    filled_price = COALESCE(?, filled_price),
                    error_message = ?,
                    updated_epoch = ?
                WHERE intent_id = ?
                """,
                (
                    status,
                    1 if reconciled else 0,
                    retcode,
                    ticket,
                    deal,
                    filled_price,
                    error_message,
                    now,
                    intent_id,
                ),
            )
            self._conn.commit()

    def get_unresolved_intents(self) -> List[Dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT * FROM execution_intents
                WHERE reconciled = 0 AND status IN ('SUBMITTING', 'AMBIGUOUS')
                ORDER BY created_epoch ASC
                """
            ).fetchall()
            return [dict(r) for r in rows]

    def get_recent_intents(self, limit: int = 30) -> List[Dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM execution_intents ORDER BY created_epoch DESC LIMIT ?",
                (limit,),
            ).fetchall()
            return [dict(r) for r in rows]

    def get_recent_execution_timestamps(
        self,
        window_sec: int,
        now_epoch: Optional[int] = None,
    ) -> Dict[str, float]:
        now = now_epoch if now_epoch is not None else int(time.time())
        cutoff = now - max(1, window_sec)
        recent: Dict[str, float] = {}
        with self._lock:
            audit_rows = self._conn.execute(
                """
                SELECT symbol, direction, MAX(timestamp_epoch) AS last_ts
                FROM execution_audit
                WHERE executed = 1 AND timestamp_epoch >= ?
                GROUP BY symbol, direction
                """,
                (cutoff,),
            ).fetchall()
            for r in audit_rows:
                key = f"{r['symbol']}:{r['direction']}"
                recent[key] = float(r["last_ts"])

            intent_rows = self._conn.execute(
                """
                SELECT symbol, direction, MAX(created_epoch) AS last_ts
                FROM execution_intents
                WHERE status IN ('SUBMITTING', 'AMBIGUOUS', 'EXECUTED', 'RECONCILED_FILLED')
                  AND created_epoch >= ?
                GROUP BY symbol, direction
                """,
                (cutoff,),
            ).fetchall()
            for r in intent_rows:
                key = f"{r['symbol']}:{r['direction']}"
                ts = float(r["last_ts"])
                if ts > recent.get(key, 0.0):
                    recent[key] = ts
        return recent

    def sync_equity_state(
        self,
        account_key: str,
        day_key: str,
        current_equity: float,
        now_epoch: Optional[int] = None,
    ) -> Tuple[float, float]:
        """Persist daily start equity & high-water peak equity across bridge restarts."""
        now = now_epoch if now_epoch is not None else int(time.time())
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM account_equity_state WHERE account_key = ?",
                (account_key,),
            ).fetchone()
            if row is None:
                self._conn.execute(
                    """
                    INSERT INTO account_equity_state (
                        account_key, day_key, daily_start_equity, peak_equity, updated_epoch
                    ) VALUES (?, ?, ?, ?, ?)
                    """,
                    (account_key, day_key, current_equity, current_equity, now),
                )
                self._conn.commit()
                return current_equity, current_equity

            prev_day = str(row["day_key"])
            prev_daily = float(row["daily_start_equity"])
            prev_peak = float(row["peak_equity"])
            daily_start = current_equity if prev_day != day_key else prev_daily
            peak_equity = max(prev_peak, current_equity)

            if prev_day != day_key or peak_equity > prev_peak:
                self._conn.execute(
                    """
                    UPDATE account_equity_state
                    SET day_key = ?, daily_start_equity = ?, peak_equity = ?, updated_epoch = ?
                    WHERE account_key = ?
                    """,
                    (day_key, daily_start, peak_equity, now, account_key),
                )
                self._conn.commit()
            return daily_start, peak_equity

    def get_recent_signals(self, limit: int = 25) -> List[Dict[str, Any]]:
        rows, _ = self.list_signals(limit=limit, offset=0)
        return rows

    def get_recent_audit(self, limit: int = 50) -> List[Dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM execution_audit ORDER BY timestamp_epoch DESC LIMIT ?",
                (limit,),
            ).fetchall()
            return [dict(r) for r in rows]
