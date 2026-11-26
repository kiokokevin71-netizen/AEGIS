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

@Database(
    entities = [JournalEntity::class],
    version = 1,
    exportSchema = false
)
abstract class AegisDatabase : RoomDatabase() {
    abstract fun journalDao(): JournalDao

    companion object {
        @Volatile
        private var INSTANCE: AegisDatabase? = null

        fun getInstance(context: Context): AegisDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AegisDatabase::class.java,
                    "aegis_audit.db"
                ).build().also { INSTANCE = it }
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
