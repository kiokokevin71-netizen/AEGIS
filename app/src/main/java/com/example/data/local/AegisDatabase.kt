package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.domain.model.AegisAlert
import com.example.domain.model.AlertCategory
import com.example.domain.model.AlertSeverity
import com.example.domain.model.JournalCategory
import com.example.domain.model.JournalEntry
import com.example.domain.model.JournalSeverity
import com.example.domain.model.MarketRegime
import com.example.domain.model.ScannedSignal
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray

@Entity(tableName = "journal_entries")
data class JournalEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long,
    val category: String,
    val severity: String,
    val title: String,
    val details: String
)

@Entity(tableName = "signal_history")
data class SignalHistoryEntity(
    @PrimaryKey val signalId: String,
    val symbol: String,
    val timeframe: String,
    val direction: String,
    val confidence: Double,
    val entryPrice: Double,
    val stopLoss: Double?,
    val takeProfit: Double?,
    val riskRewardRatio: Double?,
    val regime: String,
    val sourceBroker: String,
    val winningAgent: String,
    val rationale: String,
    val candleEpochSec: Long,
    val createdAtMs: Long,
    val expiresEpochSec: Long?,
    val executionStatus: String,
    val strategy: String,
    val status: String = "DETECTED",
    val ema9: Double? = null,
    val ema21: Double? = null,
    val ema50: Double? = null,
    val rsi14: Double? = null,
    val atr14: Double? = null,
    val spreadPoints: Double? = null,
    val quoteAgeSec: Int? = null,
    val validationPassed: Boolean? = null,
    val validationReasonsJson: String? = null,
    val rejectionReason: String? = null,
    val updatedAtMs: Long = createdAtMs,
    val executionTicket: Long? = null,
    val executionIntentId: String? = null,
    val executionError: String? = null,
    val instrumentLockGeneration: Int = 1,
    val archived: Boolean = false,
    val invalidatedReason: String? = null
)

@Entity(tableName = "execution_history")
data class ExecutionHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long,
    val symbol: String,
    val direction: String,
    val volume: Double,
    val entryPrice: Double?,
    val stopLoss: Double?,
    val takeProfit: Double?,
    val executed: Boolean,
    val retcode: Int,
    val ticket: Long?,
    val message: String
)

@Entity(
    tableName = "alerts",
    indices = [
        Index(value = ["dedupKey"], unique = true),
        Index(value = ["createdEpochSec"])
    ]
)
data class AlertEntity(
    @PrimaryKey val alertId: String,
    val dedupKey: String,
    val category: String,
    val severity: String,
    val source: String,
    val symbol: String?,
    val signalId: String?,
    val ticket: Long?,
    val message: String,
    val createdEpochSec: Long,
    val createdUtc: String,
    val acknowledged: Boolean,
    val acknowledgedEpochSec: Long?,
    val acknowledgedUtc: String?,
    val acknowledgedBy: String?
)

@Dao
interface JournalDao {
    @Query("SELECT * FROM journal_entries ORDER BY timestampMs DESC LIMIT 250")
    fun observeRecentEntries(): Flow<List<JournalEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: JournalEntity): Long

    @Query("DELETE FROM journal_entries WHERE timestampMs < :cutoffMs")
    suspend fun pruneOlderThan(cutoffMs: Long)

    @Query("DELETE FROM journal_entries")
    suspend fun clearAll()
}

@Dao
interface SignalHistoryDao {
    @Query("SELECT * FROM signal_history ORDER BY createdAtMs DESC LIMIT 200")
    fun observeRecentSignals(): Flow<List<SignalHistoryEntity>>

    @Query(
        """
        SELECT * FROM signal_history
        WHERE archived = 0 AND UPPER(symbol) = UPPER(:symbol) AND instrumentLockGeneration = :generation
        ORDER BY createdAtMs DESC
        LIMIT 200
        """
    )
    fun observeActiveSignalsForLock(symbol: String, generation: Int): Flow<List<SignalHistoryEntity>>

    @Query("SELECT * FROM signal_history WHERE archived = 1 ORDER BY createdAtMs DESC LIMIT 200")
    fun observeArchivedSignals(): Flow<List<SignalHistoryEntity>>

    @Query(
        """
        UPDATE signal_history
        SET archived = 1,
            status = CASE WHEN status IN ('EXECUTED', 'REJECTED', 'EXPIRED', 'CANCELLED') THEN status ELSE 'CANCELLED' END,
            executionStatus = CASE WHEN status IN ('EXECUTED', 'REJECTED', 'EXPIRED', 'CANCELLED') THEN executionStatus ELSE 'CANCELLED' END,
            invalidatedReason = COALESCE(invalidatedReason, :reason),
            updatedAtMs = :updatedAtMs
        WHERE archived = 0 AND (UPPER(symbol) != UPPER(:newSymbol) OR instrumentLockGeneration < :newGeneration)
        """
    )
    suspend fun invalidateAndArchiveSignalsBeforeSwitch(
        newSymbol: String,
        newGeneration: Int,
        reason: String,
        updatedAtMs: Long = System.currentTimeMillis()
    )

    @Query("SELECT * FROM signal_history WHERE signalId = :signalId LIMIT 1")
    suspend fun getById(signalId: String): SignalHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(signals: List<SignalHistoryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(signal: SignalHistoryEntity)

    @Query("DELETE FROM signal_history")
    suspend fun clearAll()
}

@Dao
interface ExecutionHistoryDao {
    @Query("SELECT * FROM execution_history ORDER BY timestampMs DESC LIMIT 100")
    fun observeRecentExecutions(): Flow<List<ExecutionHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: ExecutionHistoryEntity): Long

    @Query("DELETE FROM execution_history")
    suspend fun clearAll()
}

@Dao
interface AlertDao {
    @Query("SELECT * FROM alerts ORDER BY createdEpochSec DESC")
    fun observeAllAlerts(): Flow<List<AlertEntity>>

    @Query("SELECT COUNT(*) FROM alerts WHERE acknowledged = 0")
    fun observeUnreadCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM alerts WHERE acknowledged = 0 AND severity = 'CRITICAL'")
    fun observeCriticalUnreadCount(): Flow<Int>

    @Query("SELECT * FROM alerts WHERE alertId = :alertId LIMIT 1")
    suspend fun getById(alertId: String): AlertEntity?

    @Query("SELECT * FROM alerts WHERE dedupKey = :dedupKey LIMIT 1")
    suspend fun getByDedupKey(dedupKey: String): AlertEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfNew(alert: AlertEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(alert: AlertEntity)

    /**
     * Upsert authoritative alert state from bridge/Firestore without overwriting local acknowledgement
     * or duplicating rows when the same dedupKey arrives across reconnects.
     */
    @Transaction
    suspend fun upsertAuthoritative(alerts: List<AlertEntity>): List<AlertEntity> {
        val newlyInserted = mutableListOf<AlertEntity>()
        for (incoming in alerts) {
            val existing = getById(incoming.alertId) ?: getByDedupKey(incoming.dedupKey)
            if (existing == null) {
                val insertedId = insertIfNew(incoming)
                if (insertedId != -1L) {
                    newlyInserted.add(incoming)
                }
            } else {
                val acked = existing.acknowledged || incoming.acknowledged
                val merged = existing.copy(
                    category = incoming.category,
                    severity = incoming.severity,
                    message = incoming.message,
                    acknowledged = acked,
                    acknowledgedEpochSec = existing.acknowledgedEpochSec ?: incoming.acknowledgedEpochSec,
                    acknowledgedUtc = existing.acknowledgedUtc ?: incoming.acknowledgedUtc,
                    acknowledgedBy = existing.acknowledgedBy ?: incoming.acknowledgedBy
                )
                upsert(merged)
            }
        }
        return newlyInserted
    }

    @Query(
        """
        UPDATE alerts
        SET acknowledged = 1,
            acknowledgedEpochSec = COALESCE(acknowledgedEpochSec, :epochSec),
            acknowledgedUtc = COALESCE(acknowledgedUtc, :utc),
            acknowledgedBy = COALESCE(acknowledgedBy, :by)
        WHERE alertId = :alertId
        """
    )
    suspend fun markAcknowledged(alertId: String, epochSec: Long, utc: String, by: String)

    @Query(
        """
        UPDATE alerts
        SET acknowledged = 1,
            acknowledgedEpochSec = COALESCE(acknowledgedEpochSec, :epochSec),
            acknowledgedUtc = COALESCE(acknowledgedUtc, :utc),
            acknowledgedBy = COALESCE(acknowledgedBy, :by)
        WHERE acknowledged = 0
        """
    )
    suspend fun markAllAcknowledged(epochSec: Long, utc: String, by: String)
}

@Database(
    entities = [
        JournalEntity::class,
        SignalHistoryEntity::class,
        ExecutionHistoryEntity::class,
        AlertEntity::class
    ],
    version = 4,
    exportSchema = false
)
abstract class AegisDatabase : RoomDatabase() {
    abstract fun journalDao(): JournalDao
    abstract fun signalHistoryDao(): SignalHistoryDao
    abstract fun executionHistoryDao(): ExecutionHistoryDao
    abstract fun alertDao(): AlertDao

    companion object {
        @Volatile
        private var INSTANCE: AegisDatabase? = null

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE signal_history ADD COLUMN status TEXT NOT NULL DEFAULT 'DETECTED'")
                db.execSQL("ALTER TABLE signal_history ADD COLUMN ema9 REAL")
                db.execSQL("ALTER TABLE signal_history ADD COLUMN ema21 REAL")
                db.execSQL("ALTER TABLE signal_history ADD COLUMN ema50 REAL")
                db.execSQL("ALTER TABLE signal_history ADD COLUMN rsi14 REAL")
                db.execSQL("ALTER TABLE signal_history ADD COLUMN atr14 REAL")
                db.execSQL("ALTER TABLE signal_history ADD COLUMN spreadPoints REAL")
                db.execSQL("ALTER TABLE signal_history ADD COLUMN quoteAgeSec INTEGER")
                db.execSQL("ALTER TABLE signal_history ADD COLUMN validationPassed INTEGER")
                db.execSQL("ALTER TABLE signal_history ADD COLUMN validationReasonsJson TEXT")
                db.execSQL("ALTER TABLE signal_history ADD COLUMN rejectionReason TEXT")
                db.execSQL("ALTER TABLE signal_history ADD COLUMN updatedAtMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE signal_history ADD COLUMN executionTicket INTEGER")
                db.execSQL("ALTER TABLE signal_history ADD COLUMN executionIntentId TEXT")
                db.execSQL("ALTER TABLE signal_history ADD COLUMN executionError TEXT")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS alerts (
                        alertId TEXT NOT NULL PRIMARY KEY,
                        dedupKey TEXT NOT NULL,
                        category TEXT NOT NULL,
                        severity TEXT NOT NULL,
                        source TEXT NOT NULL,
                        symbol TEXT,
                        signalId TEXT,
                        ticket INTEGER,
                        message TEXT NOT NULL,
                        createdEpochSec INTEGER NOT NULL,
                        createdUtc TEXT NOT NULL,
                        acknowledged INTEGER NOT NULL,
                        acknowledgedEpochSec INTEGER,
                        acknowledgedUtc TEXT,
                        acknowledgedBy TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_alerts_dedupKey ON alerts(dedupKey)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_alerts_createdEpochSec ON alerts(createdEpochSec)")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE signal_history ADD COLUMN instrumentLockGeneration INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE signal_history ADD COLUMN archived INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE signal_history ADD COLUMN invalidatedReason TEXT")
            }
        }

        fun getInstance(context: Context): AegisDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AegisDatabase::class.java,
                    "aegis_audit.db"
                )
                    .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}

fun JournalEntity.toDomain(): JournalEntry {
    return JournalEntry(
        id = id,
        timestampMs = timestampMs,
        category = runCatching { JournalCategory.valueOf(category) }.getOrDefault(JournalCategory.SYSTEM),
        severity = runCatching { JournalSeverity.valueOf(severity) }.getOrDefault(JournalSeverity.INFO),
        title = title,
        details = details
    )
}

fun Flow<List<JournalEntity>>.mapToDomain(): Flow<List<JournalEntry>> =
    map { list -> list.map { it.toDomain() } }

fun SignalHistoryEntity.toDomain(): ScannedSignal {
    val parsedReasons = if (!validationReasonsJson.isNullOrBlank()) {
        runCatching {
            val arr = JSONArray(validationReasonsJson)
            (0 until arr.length()).mapNotNull { idx -> arr.optString(idx).takeIf { it.isNotBlank() } }
        }.getOrDefault(emptyList())
    } else {
        emptyList()
    }
    val resolvedStatus = SignalStatus.fromRaw(status.ifBlank { executionStatus })
    return ScannedSignal(
        id = signalId,
        symbol = symbol,
        timeframe = timeframe,
        direction = runCatching { SignalDirection.valueOf(direction) }.getOrDefault(SignalDirection.NO_TRADE),
        confidence = confidence,
        entryPrice = entryPrice,
        stopLoss = stopLoss,
        takeProfit = takeProfit,
        regime = runCatching { MarketRegime.valueOf(regime) }.getOrDefault(MarketRegime.NO_DATA),
        sourceBroker = sourceBroker,
        winningAgent = winningAgent,
        rationale = rationale,
        candleEpochSec = candleEpochSec,
        createdAtMs = createdAtMs,
        executionStatus = executionStatus,
        riskRewardRatio = riskRewardRatio,
        expiresEpochSec = expiresEpochSec,
        strategy = strategy,
        status = resolvedStatus,
        ema9 = ema9,
        ema21 = ema21,
        ema50 = ema50,
        rsi14 = rsi14,
        atr14 = atr14,
        spreadPoints = spreadPoints,
        quoteAgeSec = quoteAgeSec,
        validationPassed = validationPassed,
        validationReasons = parsedReasons,
        rejectionReason = rejectionReason,
        updatedAtMs = if (updatedAtMs > 0L) updatedAtMs else createdAtMs,
        executionTicket = executionTicket,
        executionIntentId = executionIntentId,
        executionError = executionError,
        instrumentLockGeneration = instrumentLockGeneration.coerceAtLeast(1),
        archived = archived,
        invalidatedReason = invalidatedReason
    )
}

fun ScannedSignal.toEntity(): SignalHistoryEntity {
    val reasonsJson = if (validationReasons.isNotEmpty()) {
        JSONArray(validationReasons).toString()
    } else {
        null
    }
    return SignalHistoryEntity(
        signalId = id,
        symbol = symbol,
        timeframe = timeframe,
        direction = direction.name,
        confidence = confidence,
        entryPrice = entryPrice,
        stopLoss = stopLoss,
        takeProfit = takeProfit,
        riskRewardRatio = riskRewardRatio,
        regime = regime.name,
        sourceBroker = sourceBroker,
        winningAgent = winningAgent,
        rationale = rationale,
        candleEpochSec = candleEpochSec,
        createdAtMs = createdAtMs,
        expiresEpochSec = expiresEpochSec,
        executionStatus = status.label,
        strategy = strategy,
        status = status.name,
        ema9 = ema9,
        ema21 = ema21,
        ema50 = ema50,
        rsi14 = rsi14,
        atr14 = atr14,
        spreadPoints = spreadPoints,
        quoteAgeSec = quoteAgeSec,
        validationPassed = validationPassed,
        validationReasonsJson = reasonsJson,
        rejectionReason = rejectionReason,
        updatedAtMs = updatedAtMs,
        executionTicket = executionTicket,
        executionIntentId = executionIntentId,
        executionError = executionError,
        instrumentLockGeneration = instrumentLockGeneration.coerceAtLeast(1),
        archived = archived,
        invalidatedReason = invalidatedReason
    )
}

fun AlertEntity.toDomain(): AegisAlert {
    return AegisAlert(
        id = alertId,
        dedupKey = dedupKey,
        category = AlertCategory.fromRaw(category),
        severity = AlertSeverity.fromRaw(severity),
        source = source,
        symbol = symbol,
        signalId = signalId,
        ticket = ticket,
        message = message,
        createdEpochSec = createdEpochSec,
        createdUtc = createdUtc,
        acknowledged = acknowledged,
        acknowledgedEpochSec = acknowledgedEpochSec,
        acknowledgedUtc = acknowledgedUtc,
        acknowledgedBy = acknowledgedBy
    )
}

fun AegisAlert.toEntity(): AlertEntity {
    return AlertEntity(
        alertId = id,
        dedupKey = dedupKey,
        category = category.name,
        severity = severity.name,
        source = source,
        symbol = symbol,
        signalId = signalId,
        ticket = ticket,
        message = message,
        createdEpochSec = createdEpochSec,
        createdUtc = createdUtc,
        acknowledged = acknowledged,
        acknowledgedEpochSec = acknowledgedEpochSec,
        acknowledgedUtc = acknowledgedUtc,
        acknowledgedBy = acknowledgedBy
    )
}
