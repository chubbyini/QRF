package com.qrf.app.data.security

import android.content.Context
import com.qrf.app.data.db.QrfDatabase
import com.qrf.app.data.prefs.QrfPreferences
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.zetetic.database.sqlcipher.SQLiteDatabase

/**
 * Coordinates cross-device offline encrypted backups and atomic full-replace restores.
 *
 * Export produces a portable unencrypted SQLite snapshot inside a temp file via
 * `sqlcipher_export`, seals it together with preferences JSON using [EncryptedBackupCodec],
 * and deletes all temp artifacts in `finally`.
 *
 * Restore decrypts and validates the bundle first, re-encrypts the SQLite snapshot with
 * this device's Keystore-wrapped SQLCipher passphrase, verifies SQLite integrity + schema,
 * closes Room, atomically swaps the DB file + overwrites [QrfPreferences], and reopens Room.
 */
class BackupManager(
    context: Context,
    private val keyManager: KeystoreKeyManager,
    private val preferences: QrfPreferences,
    private val databaseProvider: () -> QrfDatabase,
    private val withDatabaseClosed: (block: () -> Boolean) -> Boolean
) {
    private val appContext: Context = context.applicationContext
    private val opMutex = Mutex()

    suspend fun exportBackup(passphrase: CharArray): Result<ByteArray> = withContext(Dispatchers.IO) {
        opMutex.withLock {
            val passphraseCopy = passphrase.copyOf()
            val tempDir = File(appContext.noBackupFilesDir, "qrf_backup_export_${UUID.randomUUID()}")
            var plainBytes: ByteArray? = null
            try {
                require(passphraseCopy.isNotEmpty() && passphraseCopy.any { !it.isWhitespace() }) {
                    "Backup passphrase must not be empty"
                }
                check(tempDir.mkdirs()) { "Unable to create temporary export directory" }
                QrfDatabase.ensureSqlCipherLoaded()

                val liveDb = databaseProvider()
                // Ensure the DB exists on disk and flush committed WAL frames into the main file.
                liveDb.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(FULL)").use { it.moveToFirst() }

                val liveDbFile = appContext.getDatabasePath(QrfDatabase.DATABASE_NAME)
                check(liveDbFile.exists()) { "Encrypted database file does not exist" }

                val srcCopy = File(tempDir, "src.db")
                liveDbFile.copyTo(srcCopy, overwrite = true)
                copySidecarIfPresent(liveDbFile, srcCopy, "-wal")
                copySidecarIfPresent(liveDbFile, srcCopy, "-shm")

                val plainFile = File(tempDir, "plain.db")
                exportToPlainSqlite(
                    encryptedSrc = srcCopy,
                    plainDest = plainFile,
                    dbPassphrase = keyManager.getOrCreateDbPassphrase()
                )
                plainBytes = plainFile.readBytes()

                val prefsJson = BackupPreferencesCodec.encode(preferences.settings.value)
                Result.success(
                    EncryptedBackupCodec.export(
                        dbBytes = plainBytes,
                        prefsJson = prefsJson,
                        passphrase = passphraseCopy
                    )
                )
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                passphraseCopy.fill('\u0000')
                plainBytes?.fill(0)
                tempDir.deleteRecursively()
            }
        }
    }

    suspend fun restoreBackup(
        payload: ByteArray,
        passphrase: CharArray
    ): Result<Unit> = withContext(Dispatchers.IO) {
        opMutex.withLock {
            val passphraseCopy = passphrase.copyOf()
            val tempDir = File(appContext.noBackupFilesDir, "qrf_backup_restore_${UUID.randomUUID()}")
            val liveDbFile = appContext.getDatabasePath(QrfDatabase.DATABASE_NAME)
            val dbParent = liveDbFile.parentFile ?: error("Database parent directory unavailable")
            if (!dbParent.exists()) dbParent.mkdirs()
            val stagedEncFile = File(dbParent, "${QrfDatabase.DATABASE_NAME}.restore_${UUID.randomUUID()}.tmp")
            val backupSuffix = ".restore_bak_${UUID.randomUUID()}"
            var decryptedDbBytes: ByteArray? = null

            try {
                val bundle = EncryptedBackupCodec.importAndValidate(payload, passphraseCopy).getOrThrow()
                decryptedDbBytes = bundle.dbBytes
                require(BackupValidator.hasSqliteMagic(bundle.dbBytes)) {
                    "Backup does not contain a valid SQLite 3 database"
                }
                val restoredSettings = BackupPreferencesCodec.decode(bundle.prefsJson).getOrThrow()

                check(tempDir.mkdirs()) { "Unable to create temporary restore directory" }
                QrfDatabase.ensureSqlCipherLoaded()

                val plainFile = File(tempDir, "restore_plain.db")
                plainFile.writeBytes(bundle.dbBytes)

                val targetPassphrase = keyManager.getOrCreateDbPassphrase()
                reencryptPlainSqlite(
                    plainSrc = plainFile,
                    encryptedDest = stagedEncFile,
                    targetPassphrase = targetPassphrase
                )
                verifyRestoredDatabase(stagedEncFile, targetPassphrase)
                deleteSidecars(stagedEncFile)

                val previousSettings = preferences.settings.value
                var swapError: Throwable? = null

                withDatabaseClosed {
                    val movedOriginals = LinkedHashMap<File, File>()
                    var swapCommitted = false
                    try {
                        for (suffix in DB_FILE_SUFFIXES) {
                            val existing = File(dbParent, "${QrfDatabase.DATABASE_NAME}$suffix")
                            if (existing.exists()) {
                                val backup = File(dbParent, "${QrfDatabase.DATABASE_NAME}$suffix$backupSuffix")
                                moveFileReplacing(existing, backup)
                                movedOriginals[existing] = backup
                            }
                        }

                        moveFileReplacing(stagedEncFile, liveDbFile)
                        preferences.replaceSettings(restoredSettings)
                        swapCommitted = true
                    } catch (err: Throwable) {
                        swapError = err
                        // Roll back DB files and preferences if atomic swap or prefs commit failed.
                        runCatching { liveDbFile.delete() }
                        for (suffix in DB_FILE_SUFFIXES) {
                            runCatching { File(dbParent, "${QrfDatabase.DATABASE_NAME}$suffix").delete() }
                        }
                        for ((original, backup) in movedOriginals) {
                            runCatching { moveFileReplacing(backup, original) }
                        }
                        runCatching { preferences.replaceSettings(previousSettings) }
                    } finally {
                        if (swapCommitted) {
                            for (backup in movedOriginals.values) {
                                runCatching { backup.delete() }
                            }
                        }
                    }
                    swapCommitted
                }
                swapError?.let { throw it }

                Result.success(Unit)
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                passphraseCopy.fill('\u0000')
                decryptedDbBytes?.fill(0)
                deleteSidecars(stagedEncFile)
                runCatching { stagedEncFile.delete() }
                tempDir.deleteRecursively()
            }
        }
    }

    private fun exportToPlainSqlite(
        encryptedSrc: File,
        plainDest: File,
        dbPassphrase: ByteArray
    ) {
        val db = SQLiteDatabase.openDatabase(
            encryptedSrc.absolutePath,
            dbPassphrase,
            null,
            SQLiteDatabase.OPEN_READWRITE,
            null
        )
        try {
            val userVersion = db.rawQuery("PRAGMA main.user_version", emptyArray<String>()).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else QrfDatabase.SCHEMA_VERSION
            }
            db.execSQL("ATTACH DATABASE '${escapeSqlLiteral(plainDest.absolutePath)}' AS plaintext KEY ''")
            try {
                db.rawQuery("SELECT sqlcipher_export('plaintext')", emptyArray<String>()).use { it.moveToFirst() }
                db.execSQL("PRAGMA plaintext.user_version = $userVersion")
            } finally {
                runCatching { db.execSQL("DETACH DATABASE plaintext") }
            }
        } finally {
            db.close()
        }
    }

    private fun reencryptPlainSqlite(
        plainSrc: File,
        encryptedDest: File,
        targetPassphrase: ByteArray
    ) {
        val encDb = SQLiteDatabase.openOrCreateDatabase(
            encryptedDest,
            targetPassphrase,
            null,
            null
        )
        try {
            encDb.execSQL("ATTACH DATABASE '${escapeSqlLiteral(plainSrc.absolutePath)}' AS plaintext KEY ''")
            try {
                val userVersion = encDb.rawQuery("PRAGMA plaintext.user_version", emptyArray<String>()).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getInt(0) else QrfDatabase.SCHEMA_VERSION
                }
                encDb.rawQuery("SELECT sqlcipher_export('main', 'plaintext')", emptyArray<String>()).use {
                    it.moveToFirst()
                }
                encDb.execSQL("PRAGMA main.user_version = $userVersion")
            } finally {
                runCatching { encDb.execSQL("DETACH DATABASE plaintext") }
            }
        } finally {
            encDb.close()
        }
    }

    private fun verifyRestoredDatabase(dbFile: File, passphrase: ByteArray) {
        val db = SQLiteDatabase.openDatabase(
            dbFile.absolutePath,
            passphrase,
            null,
            SQLiteDatabase.OPEN_READONLY,
            null
        )
        try {
            val integrity = db.rawQuery("PRAGMA integrity_check", emptyArray<String>()).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
            check(integrity.equals("ok", ignoreCase = true)) {
                "Restored database failed integrity check: ${integrity ?: "empty"}"
            }

            val userVersion = db.rawQuery("PRAGMA user_version", emptyArray<String>()).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else -1
            }
            check(userVersion == QrfDatabase.SCHEMA_VERSION) {
                "Unsupported database schema version in backup: $userVersion"
            }

            val presentTables = HashSet<String>()
            db.rawQuery(
                "SELECT name FROM sqlite_master WHERE type IN ('table', 'view')",
                emptyArray<String>()
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    cursor.getString(0)?.let { presentTables += it }
                }
            }
            val missing = BackupValidator.REQUIRED_TABLES - presentTables
            check(missing.isEmpty()) {
                "Backup database is missing required tables: ${missing.sorted().joinToString()}"
            }
        } finally {
            db.close()
        }
    }

    private fun copySidecarIfPresent(srcDb: File, dstDb: File, suffix: String) {
        val sidecar = File(srcDb.absolutePath + suffix)
        if (sidecar.exists()) {
            sidecar.copyTo(File(dstDb.absolutePath + suffix), overwrite = true)
        }
    }

    private fun deleteSidecars(baseFile: File) {
        for (suffix in listOf("-wal", "-shm", "-journal")) {
            runCatching { File(baseFile.absolutePath + suffix).delete() }
        }
    }

    private fun moveFileReplacing(source: File, destination: File) {
        try {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    private fun escapeSqlLiteral(value: String): String = value.replace("'", "''")

    private companion object {
        val DB_FILE_SUFFIXES = listOf("", "-wal", "-shm", "-journal")
    }
}
