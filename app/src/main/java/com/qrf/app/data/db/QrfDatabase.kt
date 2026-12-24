package com.qrf.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import com.qrf.app.domain.model.CallDecision
import com.qrf.app.domain.model.CallListType
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.Lane
import com.qrf.app.domain.model.MatchType
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

class QrfTypeConverters {
    @TypeConverter
    fun laneToString(value: Lane): String = value.name

    @TypeConverter
    fun stringToLane(value: String): Lane = Lane.valueOf(value)

    @TypeConverter
    fun matchTypeToString(value: MatchType): String = value.name

    @TypeConverter
    fun stringToMatchType(value: String): MatchType = MatchType.valueOf(value)

    @TypeConverter
    fun callListTypeToString(value: CallListType): String = value.name

    @TypeConverter
    fun stringToCallListType(value: String): CallListType = CallListType.valueOf(value)

    @TypeConverter
    fun callModeToString(value: CallMode): String = value.name

    @TypeConverter
    fun stringToCallMode(value: String): CallMode = CallMode.valueOf(value)

    @TypeConverter
    fun callDecisionToString(value: CallDecision): String = value.name

    @TypeConverter
    fun stringToCallDecision(value: String): CallDecision = CallDecision.valueOf(value)
}

@Database(
    entities = [
        SourceAccountEntity::class,
        ConversationEntity::class,
        MessageEntity::class,
        MessageFtsEntity::class,
        TriageRuleEntity::class,
        CallEntryEntity::class,
        CallLogEntity::class
    ],
    version = QrfDatabase.SCHEMA_VERSION,
    exportSchema = true
)
@TypeConverters(QrfTypeConverters::class)
abstract class QrfDatabase : RoomDatabase() {
    abstract fun sourceAccountDao(): SourceAccountDao
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun triageRuleDao(): TriageRuleDao
    abstract fun callDao(): CallDao

    companion object {
        const val DATABASE_NAME = "qrf_vault.db"
        const val SCHEMA_VERSION = 1
        const val SCHEMA_IDENTITY_HASH = "bd86f5120b4708daaf31d0caf9850edd"

        @Volatile
        private var sqlCipherLoaded = false

        fun ensureSqlCipherLoaded() {
            if (!sqlCipherLoaded) {
                synchronized(this) {
                    if (!sqlCipherLoaded) {
                        System.loadLibrary("sqlcipher")
                        sqlCipherLoaded = true
                    }
                }
            }
        }

        /**
         * Opens the Room database backed by SQLCipher.
         * Do not zero [passphrase] after passing it here because [SupportOpenHelperFactory]
         * retains the byte array for lazy database open.
         */
        fun openEncrypted(
            context: Context,
            passphrase: ByteArray,
            dbName: String = DATABASE_NAME
        ): QrfDatabase {
            ensureSqlCipherLoaded()
            val factory = SupportOpenHelperFactory(passphrase)
            return Room.databaseBuilder(
                context.applicationContext,
                QrfDatabase::class.java,
                dbName
            )
                .openHelperFactory(factory)
                .build()
        }
    }
}
