package com.lexora.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase as PlatformSqliteDb
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.lexora.app.security.LexoraHardwareCrypto
import kotlinx.coroutines.flow.Flow
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

@Entity(
    tableName = "logs",
    indices = [Index(value = ["time"])]
)
data class LogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val time: Long,
    val app: String,
    val title: String,
    val spoken: String,
    val priorityScore: Int,
    val categoryTag: String,
    val extractedPhone: String,
    val extractedOtp: String,
    val extractedUrl: String
)

@Fts4(contentEntity = LogEntity::class)
@Entity(tableName = "logs_fts")
data class LogFtsEntity(
    val app: String,
    val title: String,
    val spoken: String,
    val categoryTag: String
)

@Entity(
    tableName = "finance_txs",
    indices = [Index(value = ["time"])]
)
data class FinanceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val time: Long,
    val provider: String,
    val type: String,
    val amount: Double,
    val rawTitle: String
)

@Dao
interface LexoraDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertLog(entry: LogEntity): Long

    @Query("SELECT * FROM logs WHERE time >= :cutoffMs ORDER BY time DESC LIMIT :limit")
    fun getRecentLogs(cutoffMs: Long, limit: Int = 500): List<LogEntity>

    @Query("SELECT * FROM logs WHERE time >= :cutoffMs ORDER BY time DESC LIMIT :limit")
    fun observeRecentLogs(cutoffMs: Long, limit: Int = 500): Flow<List<LogEntity>>

    @Query("SELECT COUNT(*) FROM logs")
    fun observeLogCount(): Flow<Int>

    @Query(
        """
        SELECT logs.* FROM logs
        INNER JOIN logs_fts ON logs.rowid = logs_fts.rowid
        WHERE logs_fts MATCH :ftsQuery
        ORDER BY logs.time DESC
        LIMIT 120
        """
    )
    fun searchLogsFts(ftsQuery: String): List<LogEntity>

    @Query(
        """
        SELECT logs.* FROM logs
        INNER JOIN logs_fts ON logs.rowid = logs_fts.rowid
        WHERE logs_fts MATCH :ftsQuery
        ORDER BY logs.time DESC
        LIMIT 120
        """
    )
    fun searchLogsFtsFlow(ftsQuery: String): Flow<List<LogEntity>>

    @Query("DELETE FROM logs WHERE time < :cutoffMs")
    fun pruneLogsBefore(cutoffMs: Long)

    @Query("DELETE FROM logs")
    fun clearAllLogs()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertFinance(tx: FinanceEntity): Long

    @Query("SELECT * FROM finance_txs ORDER BY time DESC LIMIT :limit")
    fun getRecentFinance(limit: Int = 500): List<FinanceEntity>

    @Query("SELECT * FROM finance_txs ORDER BY time DESC LIMIT :limit")
    fun observeRecentFinance(limit: Int = 500): Flow<List<FinanceEntity>>

    @Query("DELETE FROM finance_txs")
    fun clearAllFinance()
}

@Database(
    entities = [LogEntity::class, LogFtsEntity::class, FinanceEntity::class],
    version = 1,
    exportSchema = false
)
abstract class LexoraDatabase : RoomDatabase() {
    abstract fun dao(): LexoraDao

    companion object {
        private const val LEGACY_DB_NAME = "lexora_singularity.db"
        private const val ENCRYPTED_DB_NAME = "lexora_singularity_enc.db"
        private val ftsReservedOperators = setOf("AND", "OR", "NOT", "NEAR")

        private val migrationExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "LexoraDbMigration").apply { isDaemon = true }
        }

        @Volatile
        private var instance: LexoraDatabase? = null

        @Volatile
        var isSqlCipherActive: Boolean = false
            private set

        fun get(context: Context): LexoraDatabase =
            instance ?: synchronized(this) {
                instance ?: buildEncryptedDatabase(context.applicationContext).also { instance = it }
            }

        private fun buildEncryptedDatabase(appCtx: Context): LexoraDatabase {
            val cipherLoaded = runCatching {
                System.loadLibrary("sqlcipher")
                true
            }.getOrDefault(false)

            val encFile = appCtx.getDatabasePath(ENCRYPTED_DB_NAME)
            val needsLegacyMigration = !encFile.exists() && appCtx.getDatabasePath(LEGACY_DB_NAME).exists()

            val builder = Room.databaseBuilder(
                appCtx,
                LexoraDatabase::class.java,
                ENCRYPTED_DB_NAME
            )
                .fallbackToDestructiveMigration(true)

            if (cipherLoaded) {
                val passphrase = LexoraHardwareCrypto.getOrCreateSqlCipherPassphrase(appCtx)
                builder.openHelperFactory(SupportOpenHelperFactory(passphrase))
                isSqlCipherActive = true
            }

            val db = builder.build()
            if (needsLegacyMigration) {
                migrationExecutor.execute {
                    migrateAndShredLegacyDb(appCtx, db)
                }
            }
            return db
        }

        private fun migrateAndShredLegacyDb(appCtx: Context, encryptedDb: LexoraDatabase) {
            val legacyFile = appCtx.getDatabasePath(LEGACY_DB_NAME)
            if (!legacyFile.exists()) return

            runCatching {
                val oldDb = PlatformSqliteDb.openDatabase(
                    legacyFile.absolutePath,
                    null,
                    PlatformSqliteDb.OPEN_READONLY
                )
                oldDb.use { sqlite ->
                    val dao = encryptedDb.dao()
                    runCatching {
                        sqlite.rawQuery(
                            "SELECT time, app, title, spoken, priorityScore, categoryTag, extractedPhone, extractedOtp, extractedUrl FROM logs ORDER BY time DESC LIMIT 500",
                            null
                        ).use { c ->
                            while (c.moveToNext()) {
                                dao.insertLog(
                                    LogEntity(
                                        time = c.getLong(0),
                                        app = c.getString(1) ?: "",
                                        title = c.getString(2) ?: "",
                                        spoken = c.getString(3) ?: "",
                                        priorityScore = c.getInt(4),
                                        categoryTag = c.getString(5) ?: "MESSAGE",
                                        extractedPhone = c.getString(6) ?: "",
                                        extractedOtp = c.getString(7) ?: "",
                                        extractedUrl = c.getString(8) ?: ""
                                    )
                                )
                            }
                        }
                    }
                    runCatching {
                        sqlite.rawQuery(
                            "SELECT time, provider, type, amount, rawTitle FROM finance_txs ORDER BY time DESC LIMIT 500",
                            null
                        ).use { c ->
                            while (c.moveToNext()) {
                                dao.insertFinance(
                                    FinanceEntity(
                                        time = c.getLong(0),
                                        provider = c.getString(1) ?: "Account",
                                        type = c.getString(2) ?: "IN",
                                        amount = c.getDouble(3),
                                        rawTitle = c.getString(4) ?: ""
                                    )
                                )
                            }
                        }
                    }
                }
            }

            listOf(
                legacyFile,
                File(legacyFile.absolutePath + "-wal"),
                File(legacyFile.absolutePath + "-shm"),
                File(legacyFile.absolutePath + "-journal")
            ).forEach { f ->
                runCatching {
                    if (f.exists() && f.isFile) {
                        val size = f.length().coerceAtMost(4L * 1024L * 1024L).toInt()
                        if (size > 0) f.writeBytes(ByteArray(size))
                        f.delete()
                    }
                }
            }
        }

        fun sanitizeFtsQuery(raw: String): String {
            val tokens = raw.trim()
                .split(Regex("\\s+"))
                .map { it.replace(Regex("[^\\p{L}\\p{N}_]"), "") }
                .filter { it.isNotEmpty() && it.uppercase(Locale.ENGLISH) !in ftsReservedOperators }
            return tokens.joinToString(" ") { "$it*" }
        }
    }
}
