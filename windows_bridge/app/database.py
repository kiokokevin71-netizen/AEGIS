from __future__ import annotations

import sqlite3
import threading
import time
from typing import Any, Dict, List, Optional


class BridgeDatabase:
    """Thread-safe lightweight SQLite store using parameterized queries only."""

    def __init__(self, db_path: str) -> None:
        self._db_path = db_path
        self._lock = threading.Lock()
        self._conn = sqlite3.connect(db_path, check_same_thread=False)
        self._conn.row_factory = sqlite3.Row
        self._init_schema()

    def _init_schema(self) -> None:
        with self._lock:
            cur = self._conn.cursor()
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
                    execution_status TEXT NOT NULL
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
            self._conn.commit()

    def close(self) -> None:
        with self._lock:
            self._conn.close()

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
    ) -> None:
        now = int(time.time())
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

    def save_signal(self, signal: Dict[str, Any]) -> None:
        with self._lock:
            self._conn.execute(
                """
                INSERT OR REPLACE INTO signal_history (
                    signal_id, symbol, timeframe, direction, entry_price, stop_loss, take_profit,
                    risk_reward_ratio, strategy, confidence, regime, rationale, candle_epoch,
                    created_epoch, expires_epoch, execution_status
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    signal["signal_id"],
                    signal["symbol"],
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
                    signal["created_epoch"],
                    signal["expires_epoch"],
                    signal.get("execution_status", "SCAN_ONLY"),
                ),
            )
            self._conn.commit()

    def get_recent_signals(self, limit: int = 25) -> List[Dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM signal_history ORDER BY created_epoch DESC LIMIT ?",
                (limit,),
            ).fetchall()
            return [dict(r) for r in rows]

    def get_recent_audit(self, limit: int = 50) -> List[Dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM execution_audit ORDER BY timestamp_epoch DESC LIMIT ?",
                (limit,),
            ).fetchall()
            return [dict(r) for r in rows]
