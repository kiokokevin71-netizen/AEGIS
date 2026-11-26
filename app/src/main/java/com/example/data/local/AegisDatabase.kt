package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.domain.model.JournalCategory
import com.example.domain.model.JournalEntry
import com.example.domain.model.JournalSeverity
import com.example.domain.model.MarketRegime
import com.example.domain.model.ScannedSignal
import com.example.domain.model.SignalDirection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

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
    val strategy: String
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
    @Query("SELECT * FROM signal_history ORDER BY createdAtMs DESC LIMIT 50")
    fun observeRecentSignals(): Flow<List<SignalHistoryEntity>>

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

@Database(
    entities = [
        JournalEntity::class,
        SignalHistoryEntity::class,
        ExecutionHistoryEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class AegisDatabase : RoomDatabase() {
    abstract fun journalDao(): JournalDao
    abstract fun signalHistoryDao(): SignalHistoryDao
    abstract fun executionHistoryDao(): ExecutionHistoryDao

    companion object {
        @Volatile
        private var INSTANCE: AegisDatabase? = null

        fun getInstance(context: Context): AegisDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AegisDatabase::class.java,
                    "aegis_audit.db"
                )
                    .fallbackToDestructiveMigration(true)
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
        strategy = strategy
    )
}

fun ScannedSignal.toEntity(): SignalHistoryEntity {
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
        executionStatus = executionStatus,
        strategy = strategy
    )
}
