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

internal object BackupTempCleaner {
    val DB_FILE_SUFFIXES = listOf("", "-wal", "-shm", "-journal")
    private const val EXPORT_DIR_PREFIX = "qrf_backup_export_"
    private const val RESTORE_DIR_PREFIX = "qrf_backup_restore_"
    private val RESTORE_TMP_SUFFIXES = listOf(".tmp", ".tmp-wal", ".tmp-shm", ".tmp-journal")

    fun cleanupOrphanTempFiles(
        noBackupFilesDir: File?,
        dbDir: File?,
        dbName: String,
        withRecoveryLock: (() -> Unit) -> Unit = { it() }
    ) {
        if (noBackupFilesDir != null && noBackupFilesDir.isDirectory) {
            for (child in noBackupFilesDir.listFiles().orEmpty()) {
                if (child.isDirectory &&
                    (child.name.startsWith(EXPORT_DIR_PREFIX) || child.name.startsWith(RESTORE_DIR_PREFIX))
                ) {
                    runCatching { child.deleteRecursively() }
                }
            }
        }

        if (dbDir == null || !dbDir.isDirectory) return

        for (child in dbDir.listFiles().orEmpty()) {
            if (child.name.contains(".restore_") && RESTORE_TMP_SUFFIXES.any { child.name.endsWith(it) }) {
                runCatching { child.deleteRecursively() }
            }
        }

        val liveDbFile = File(dbDir, dbName)
        val mainBackupPrefix = "$dbName.restore_bak_"
        val hasRecoverableMain = !liveDbFile.exists() && dbDir.listFiles().orEmpty().any { child ->
            child.isFile && child.name.startsWith(mainBackupPrefix) && child.name.length > mainBackupPrefix.length
        }

        if (hasRecoverableMain) {
            withRecoveryLock {
                recoverPendingRestoreIfNeeded(liveDbFile)
            }
        }

        // Only delete *.restore_bak_* once the live DB file is confirmed present.
        if (liveDbFile.exists()) {
            for (child in dbDir.listFiles().orEmpty()) {
                val isBackupFile = DB_FILE_SUFFIXES.any { suffix ->
                    val prefix = "$dbName$suffix.restore_bak_"
                    child.name.startsWith(prefix) && child.name.length > prefix.length
                }
                if (isBackupFile) {
                    runCatching { child.deleteRecursively() }
                }
            }
        }
    }

    /**
     * Synchronously promotes the newest `.restore_bak_<id>` set back to [liveDbFile] if
     * [liveDbFile] is missing (e.g. after `SIGKILL` mid-swap). Must be called while holding
     * the DB graph lock before opening Room so an empty DB is never created over a backup.
     *
     * Throws without promoting [liveDbFile] if any existing sidecar backup fails to move.
     */
    fun recoverPendingRestoreIfNeeded(liveDbFile: File): Boolean {
        if (liveDbFile.exists()) return false
        val dbDir = liveDbFile.parentFile ?: return false
        if (!dbDir.isDirectory) return false

        val dbName = liveDbFile.name
        val mainBackupPrefix = "$dbName.restore_bak_"
        val chosenMain = dbDir.listFiles().orEmpty()
            .filter { child ->
                child.isFile &&
                    child.name.startsWith(mainBackupPrefix) &&
                    child.name.length > mainBackupPrefix.length
            }
            .maxWithOrNull(compareBy<File> { it.lastModified() }.thenBy { it.name })
            ?: return false

        val chosenId = chosenMain.name.removePrefix(mainBackupPrefix)
        // Restore sidecars before the main DB file so a second crash keeps liveDbFile absent.
        // If a sidecar has no .restore_bak_<id>, leave any existing sidecar untouched because
        // SIGKILL may have occurred after moving the main file and before moving its sidecars.
        // Do not swallow sidecar move failures: promote chosenMain only if all sidecars succeed.
        val movedSidecars = ArrayList<Pair<File, File>>()
        try {
            for (suffix in DB_FILE_SUFFIXES) {
                if (suffix.isEmpty()) continue
                val sidecarBak = File(dbDir, "$dbName$suffix.restore_bak_$chosenId")
                if (sidecarBak.exists()) {
                    val sidecarDest = File(dbDir, "$dbName$suffix")
                    moveFileReplacing(sidecarBak, sidecarDest)
                    movedSidecars += sidecarDest to sidecarBak
                }
            }
        } catch (err: Throwable) {
            for ((dest, bak) in movedSidecars.asReversed()) {
                runCatching { moveFileReplacing(dest, bak) }
            }
            throw err
        }

        moveFileReplacing(chosenMain, liveDbFile)
        return true
    }
}

internal fun moveFileReplacing(source: File, destination: File) {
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

/**
 * Coordinates cross-device offline encrypted backups and atomic full-replace restores.
 *
 * Export takes a consistent single-file encrypted snapshot via `VACUUM INTO ?` on the
 * open Room database inside a non-destructive lock (zero close, zero reflection), then
 * runs `sqlcipher_export` and [EncryptedBackupCodec] outside the DB lock and deletes
 * all temp artifacts in `finally`.
 *
 * Restore decrypts and validates the bundle first, re-encrypts the SQLite snapshot with
 * this device's Keystore-wrapped SQLCipher passphrase, verifies SQLite integrity, schema
 * version, required tables, and Room `identity_hash`, closes Room, atomically swaps the
 * DB file + overwrites [QrfPreferences], and reopens Room.
 */
class BackupManager(
    context: Context,
    private val keyManager: KeystoreKeyManager,
    private val preferences: QrfPreferences,
    private val databaseProvider: () -> QrfDatabase,
    private val withDatabaseQuiesced: (block: () -> Unit) -> Unit,
    private val withDatabaseClosed: (block: () -> Boolean) -> Boolean
) {
    private val appContext: Context = context.applicationContext
    private val opMutex = Mutex()

    suspend fun cleanupOrphanTempFiles() = withContext(Dispatchers.IO) {
        opMutex.withLock {
            cleanupOrphanTempFilesLocked()
        }
    }

    suspend fun exportBackup(
        passphrase: CharArray,
        exportTimestampMs: Long = System.currentTimeMillis()
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        opMutex.withLock {
            cleanupOrphanTempFilesLocked()
            val passphraseCopy = passphrase.copyOf()
            val tempDir = File(appContext.noBackupFilesDir, "qrf_backup_export_${UUID.randomUUID()}")
            var plainBytes: ByteArray? = null
            var dbPassphrase: ByteArray? = null
            try {
                require(passphraseCopy.isNotEmpty() && passphraseCopy.any { !it.isWhitespace() }) {
                    "Backup passphrase must not be empty"
                }
                check(tempDir.mkdirs()) { "Unable to create temporary export directory" }
                QrfDatabase.ensureSqlCipherLoaded()

                val srcCopy = File(tempDir, "src.db")
                withDatabaseQuiesced {
                    val writableDb = databaseProvider().openHelper.writableDatabase
                    if (srcCopy.exists()) srcCopy.delete()
                    writableDb.execSQL("VACUUM INTO ?", arrayOf<Any>(srcCopy.absolutePath))
                    check(srcCopy.exists()) { "Database snapshot was not created" }
                }

                dbPassphrase = keyManager.getOrCreateDbPassphrase()
                val plainFile = File(tempDir, "plain.db")
                exportToPlainSqlite(
                    encryptedSrc = srcCopy,
                    plainDest = plainFile,
                    dbPassphrase = dbPassphrase
                )
                plainBytes = plainFile.readBytes()

                val prefsJson = BackupPreferencesCodec.encode(
                    preferences.settings.value.copy(lastBackupExportAtMs = exportTimestampMs)
                )
                val exported = EncryptedBackupCodec.export(
                    dbBytes = plainBytes,
                    prefsJson = prefsJson,
                    passphrase = passphraseCopy
                )
                Result.success(exported)
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                passphraseCopy.fill('\u0000')
                plainBytes?.fill(0)
                dbPassphrase?.fill(0)
                tempDir.deleteRecursively()
            }
        }
    }

    fun markBackupExported(timestampMs: Long) {
        preferences.lastBackupExportAtMs = timestampMs
    }

    suspend fun restoreBackup(
        payload: ByteArray,
        passphrase: CharArray
    ): Result<Unit> = withContext(Dispatchers.IO) {
        opMutex.withLock {
            cleanupOrphanTempFilesLocked()
            val passphraseCopy = passphrase.copyOf()
            val tempDir = File(appContext.noBackupFilesDir, "qrf_backup_restore_${UUID.randomUUID()}")
            val liveDbFile = appContext.getDatabasePath(QrfDatabase.DATABASE_NAME)
            val dbParent = liveDbFile.parentFile ?: error("Database parent directory unavailable")
            if (!dbParent.exists()) dbParent.mkdirs()
            val stagedEncFile = File(dbParent, "${QrfDatabase.DATABASE_NAME}.restore_${UUID.randomUUID()}.tmp")
            val backupSuffix = ".restore_bak_${UUID.randomUUID()}"
            var decryptedDbBytes: ByteArray? = null
            var targetPassphrase: ByteArray? = null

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

                targetPassphrase = keyManager.getOrCreateDbPassphrase()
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
                        for (suffix in BackupTempCleaner.DB_FILE_SUFFIXES) {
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
                        for (suffix in BackupTempCleaner.DB_FILE_SUFFIXES) {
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
                targetPassphrase?.fill(0)
                deleteSidecars(stagedEncFile)
                runCatching { stagedEncFile.delete() }
                tempDir.deleteRecursively()
            }
        }
    }

    private fun cleanupOrphanTempFilesLocked() {
        val liveDbFile = appContext.getDatabasePath(QrfDatabase.DATABASE_NAME)
        BackupTempCleaner.cleanupOrphanTempFiles(
            noBackupFilesDir = appContext.noBackupFilesDir,
            dbDir = liveDbFile.parentFile,
            dbName = QrfDatabase.DATABASE_NAME,
            withRecoveryLock = withDatabaseQuiesced
        )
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

            val identityHash = db.rawQuery(
                "SELECT identity_hash FROM room_master_table WHERE id = 42 LIMIT 1",
                emptyArray<String>()
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
            BackupValidator.verifyIdentityHash(identityHash, QrfDatabase.SCHEMA_IDENTITY_HASH)
        } finally {
            db.close()
        }
    }

    private fun deleteSidecars(baseFile: File) {
        for (suffix in listOf("-wal", "-shm", "-journal")) {
            runCatching { File(baseFile.absolutePath + suffix).delete() }
        }
    }

    private fun escapeSqlLiteral(value: String): String = value.replace("'", "''")
}
