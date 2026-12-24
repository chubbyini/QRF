package com.qrf.app.data

import com.qrf.app.data.db.QrfDatabase
import com.qrf.app.data.security.BackupTempCleaner
import com.qrf.app.data.security.BackupValidator
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BackupSafetyAndSchemaTest {

    private lateinit var rootDir: File
    private lateinit var noBackupDir: File
    private lateinit var dbDir: File

    @Before
    fun setUp() {
        rootDir = Files.createTempDirectory("qrf_backup_safety_test").toFile()
        noBackupDir = File(rootDir, "no_backup").apply { mkdirs() }
        dbDir = File(rootDir, "databases").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        rootDir.deleteRecursively()
    }

    @Test
    fun `cleanup deletes orphan export and restore dirs and tmp files while preserving live db`() {
        val exportDir = File(noBackupDir, "qrf_backup_export_abc").apply {
            mkdirs()
            File(this, "plain.db").writeText("secret")
        }
        val restoreDir = File(noBackupDir, "qrf_backup_restore_def").apply {
            mkdirs()
            File(this, "restore_plain.db").writeText("secret")
        }
        val unrelatedDir = File(noBackupDir, "androidx_work_keep").apply {
            mkdirs()
            File(this, "state").writeText("ok")
        }

        val liveDb = File(dbDir, QrfDatabase.DATABASE_NAME).apply { writeText("live-db") }
        val liveWal = File(dbDir, "${QrfDatabase.DATABASE_NAME}-wal").apply { writeText("live-wal") }
        val tmpMain = File(dbDir, "${QrfDatabase.DATABASE_NAME}.restore_111.tmp").apply { writeText("tmp") }
        val tmpWal = File(dbDir, "${QrfDatabase.DATABASE_NAME}.restore_111.tmp-wal").apply { writeText("tmp-wal") }
        val tmpShm = File(dbDir, "${QrfDatabase.DATABASE_NAME}.restore_111.tmp-shm").apply { writeText("tmp-shm") }
        val tmpJournal = File(dbDir, "${QrfDatabase.DATABASE_NAME}.restore_111.tmp-journal").apply { writeText("tmp-j") }
        val bakMain = File(dbDir, "${QrfDatabase.DATABASE_NAME}.restore_bak_222").apply { writeText("old-bak") }
        val bakWal = File(dbDir, "${QrfDatabase.DATABASE_NAME}-wal.restore_bak_222").apply { writeText("old-bak-wal") }
        val unrelatedFile = File(dbDir, "other.db").apply { writeText("keep") }

        BackupTempCleaner.cleanupOrphanTempFiles(
            noBackupFilesDir = noBackupDir,
            dbDir = dbDir,
            dbName = QrfDatabase.DATABASE_NAME
        )

        assertFalse(exportDir.exists())
        assertFalse(restoreDir.exists())
        assertTrue(unrelatedDir.exists())

        assertFalse(tmpMain.exists())
        assertFalse(tmpWal.exists())
        assertFalse(tmpShm.exists())
        assertFalse(tmpJournal.exists())
        assertFalse(bakMain.exists())
        assertFalse(bakWal.exists())

        assertEquals("live-db", liveDb.readText())
        assertEquals("live-wal", liveWal.readText())
        assertEquals("keep", unrelatedFile.readText())
    }

    @Test
    fun `cleanup recovers restore_bak set when live db is missing and cleans older backup sets`() {
        val olderBak = File(dbDir, "${QrfDatabase.DATABASE_NAME}.restore_bak_older").apply {
            writeText("older-db")
            setLastModified(1_000L)
        }
        val newerBak = File(dbDir, "${QrfDatabase.DATABASE_NAME}.restore_bak_newer").apply {
            writeText("real-user-db")
            setLastModified(2_000L)
        }
        val newerBakWal = File(dbDir, "${QrfDatabase.DATABASE_NAME}-wal.restore_bak_newer").apply {
            writeText("real-user-wal")
            setLastModified(2_000L)
        }
        val newerBakShm = File(dbDir, "${QrfDatabase.DATABASE_NAME}-shm.restore_bak_newer").apply {
            writeText("real-user-shm")
            setLastModified(2_000L)
        }
        val orphanTmp = File(dbDir, "${QrfDatabase.DATABASE_NAME}.restore_999.tmp").apply {
            writeText("partial-staged")
        }

        var lockInvoked = false
        BackupTempCleaner.cleanupOrphanTempFiles(
            noBackupFilesDir = noBackupDir,
            dbDir = dbDir,
            dbName = QrfDatabase.DATABASE_NAME,
            withRecoveryLock = { block ->
                lockInvoked = true
                block()
            }
        )

        val liveDb = File(dbDir, QrfDatabase.DATABASE_NAME)
        val liveWal = File(dbDir, "${QrfDatabase.DATABASE_NAME}-wal")
        val liveShm = File(dbDir, "${QrfDatabase.DATABASE_NAME}-shm")

        assertTrue(lockInvoked)
        assertTrue(liveDb.exists())
        assertEquals("real-user-db", liveDb.readText())
        assertEquals("real-user-wal", liveWal.readText())
        assertEquals("real-user-shm", liveShm.readText())

        assertFalse(orphanTmp.exists())
        assertFalse(olderBak.exists())
        assertFalse(newerBak.exists())
        assertFalse(newerBakWal.exists())
        assertFalse(newerBakShm.exists())
    }

    @Test
    fun `cleanup preserves unmoved wal during mid-swap crash recovery`() {
        File(dbDir, "${QrfDatabase.DATABASE_NAME}.restore_bak_crash1").apply {
            writeText("main-before-crash")
        }
        val unmovedWal = File(dbDir, "${QrfDatabase.DATABASE_NAME}-wal").apply {
            writeText("wal-before-crash")
        }

        BackupTempCleaner.cleanupOrphanTempFiles(
            noBackupFilesDir = noBackupDir,
            dbDir = dbDir,
            dbName = QrfDatabase.DATABASE_NAME
        )

        assertEquals("main-before-crash", File(dbDir, QrfDatabase.DATABASE_NAME).readText())
        assertEquals("wal-before-crash", unmovedWal.readText())
        assertFalse(File(dbDir, "${QrfDatabase.DATABASE_NAME}.restore_bak_crash1").exists())
    }

    @Test
    fun `cleanup never deletes restore_bak sidecars when live db and main bak are missing`() {
        val orphanBakWal = File(dbDir, "${QrfDatabase.DATABASE_NAME}-wal.restore_bak_onlysidecar").apply {
            writeText("sidecar-only")
        }

        BackupTempCleaner.cleanupOrphanTempFiles(
            noBackupFilesDir = noBackupDir,
            dbDir = dbDir,
            dbName = QrfDatabase.DATABASE_NAME
        )

        assertTrue(orphanBakWal.exists())
        assertEquals("sidecar-only", orphanBakWal.readText())
    }

    @Test
    fun `schema identity hash constant matches exported Room schema 1 json`() {
        val schemaFile = File("schemas/com.qrf.app.data.db.QrfDatabase/1.json")
        assertTrue("Room schema 1.json must exist at ${schemaFile.path}", schemaFile.exists())

        val schemaJson = schemaFile.readText()
        val match = Regex(""""identityHash"\s*:\s*"([^"]+)"""").findAll(schemaJson).toList()
        assertEquals("Expected exactly one identityHash in 1.json", 1, match.size)
        val schemaHash = match.single().groupValues[1]

        assertEquals(schemaHash, QrfDatabase.SCHEMA_IDENTITY_HASH)
        assertTrue(
            "Expected room_master_table setup query to contain identity hash",
            schemaJson.contains("VALUES(42, '${QrfDatabase.SCHEMA_IDENTITY_HASH}')")
        )
    }

    @Test
    fun `verifyIdentityHash accepts exact match and rejects mismatched or missing hash`() {
        BackupValidator.verifyIdentityHash(
            actualHash = QrfDatabase.SCHEMA_IDENTITY_HASH,
            expectedHash = QrfDatabase.SCHEMA_IDENTITY_HASH
        )

        assertThrows(IllegalStateException::class.java) {
            BackupValidator.verifyIdentityHash(
                actualHash = "00000000000000000000000000000000",
                expectedHash = QrfDatabase.SCHEMA_IDENTITY_HASH
            )
        }
        assertThrows(IllegalStateException::class.java) {
            BackupValidator.verifyIdentityHash(
                actualHash = null,
                expectedHash = QrfDatabase.SCHEMA_IDENTITY_HASH
            )
        }
        assertThrows(IllegalStateException::class.java) {
            BackupValidator.verifyIdentityHash(
                actualHash = "   ",
                expectedHash = QrfDatabase.SCHEMA_IDENTITY_HASH
            )
        }
    }

    @Test
    fun `recoverPendingRestoreIfNeeded returns false when live db exists and recovers when missing`() {
        val liveDb = File(dbDir, QrfDatabase.DATABASE_NAME).apply { writeText("existing-db") }
        val bak = File(dbDir, "${QrfDatabase.DATABASE_NAME}.restore_bak_unused").apply { writeText("bak-db") }

        assertFalse(BackupTempCleaner.recoverPendingRestoreIfNeeded(liveDb))
        assertEquals("existing-db", liveDb.readText())
        assertTrue(bak.exists())

        assertTrue(liveDb.delete())
        assertTrue(BackupTempCleaner.recoverPendingRestoreIfNeeded(liveDb))
        assertEquals("bak-db", liveDb.readText())
        assertFalse(bak.exists())
    }

    @Test
    fun `sidecar restore failure aborts main promotion and rolls back moved sidecars`() {
        val bakMain = File(dbDir, "${QrfDatabase.DATABASE_NAME}.restore_bak_fail1").apply {
            writeText("main-before-crash")
        }
        val bakWal = File(dbDir, "${QrfDatabase.DATABASE_NAME}-wal.restore_bak_fail1").apply {
            writeText("wal-before-crash")
        }
        val bakShm = File(dbDir, "${QrfDatabase.DATABASE_NAME}-shm.restore_bak_fail1").apply {
            writeText("shm-before-crash")
        }
        // Non-empty directory blocks Files.move(..., REPLACE_EXISTING) deterministically.
        val blockingDir = File(dbDir, "${QrfDatabase.DATABASE_NAME}-shm").apply {
            mkdirs()
            File(this, "blocker.txt").writeText("locked")
        }

        assertThrows(IOException::class.java) {
            BackupTempCleaner.cleanupOrphanTempFiles(
                noBackupFilesDir = noBackupDir,
                dbDir = dbDir,
                dbName = QrfDatabase.DATABASE_NAME
            )
        }

        assertFalse(File(dbDir, QrfDatabase.DATABASE_NAME).exists())
        assertTrue(bakMain.exists())
        assertTrue(bakWal.exists())
        assertEquals("wal-before-crash", bakWal.readText())
        assertTrue(bakShm.exists())
        assertTrue(blockingDir.isDirectory)
    }
}
