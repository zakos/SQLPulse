package hu.laurel.sqlpulse.data.connection

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.db.SqlPulseDatabase
import hu.laurel.sqlpulse.data.settings.Settings
import hu.laurel.sqlpulse.data.settings.SettingsRepository
import hu.laurel.sqlpulse.data.sql.SqlSessionManager
import hu.laurel.sqlpulse.data.writelog.WriteLogger
import hu.laurel.sqlpulse.testing.DocumentsOnDisk
import hu.laurel.sqlpulse.testing.SqliteFiles
import hu.laurel.sqlpulse.testing.TestDatabase
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Writing a SQLite copy back over the picked original, through a real content provider: every
 * refusal, the check that the original has not moved on, the WAL checkpoint, a provider that
 * refuses, and the write log entry each attempt leaves.
 */
@RunWith(RobolectricTestRunner::class)
class SqliteWriteBackTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val files = LocalDatabaseFiles(context)
    private lateinit var db: SqlPulseDatabase
    private val inTransaction = MutableStateFlow(false)
    private var live: ConnectionEntity? = null
    private val sessions = mockk<SqlSessionManager> {
        every { currentConnection() } answers { live }
        every { inTransaction } returns this@SqliteWriteBackTest.inTransaction
        every { database } returns MutableStateFlow<String?>(null)
    }
    private lateinit var writeBack: SqliteWriteBack
    private lateinit var original: File
    private val connection = ConnectionEntity(
        id = 3, name = "shop", color = "Amber", useSshTunnel = false, sshHost = "", sshUser = "", sshKeyId = null,
        dbHost = "", database = "main", dbUser = "", engine = "SQLITE", readOnly = false,
        fileUri = DocumentsOnDisk.uriOf("shop.db").toString(), fileName = "shop.db",
    )

    @Before
    fun setUp() {
        db = TestDatabase.create()
        val settings = mockk<SettingsRepository> { every { this@mockk.settings } returns flowOf(Settings()) }
        writeBack = SqliteWriteBack(files, sessions, WriteLogger(sessions, db.writeLog(), settings, Dispatchers.IO), Dispatchers.IO)
        DocumentsOnDisk.install(File(context.cacheDir, "documents"))
        original = SqliteFiles.create(File(DocumentsOnDisk.directory, "shop.db"))
        val staged = files.stage(DocumentsOnDisk.uriOf("shop.db"))
        files.commit(staged.file, connection.id, staged.source)
        files.rememberAccess(DocumentsOnDisk.uriOf("shop.db"))
    }

    @After
    fun tearDown() {
        files.delete(connection.id)
        db.close()
    }

    private fun changeCopy(name: String = "made on the phone") {
        Thread.sleep(1100) // whole-second file times on some file systems
        SqliteFiles.insert(files.pathFor(connection.id), name)
    }

    private fun log() = runBlocking { db.writeLog().observeAll().first() }

    @Test
    fun `status offers a write-back only for a changed SQLite copy that can be written`() = runBlocking {
        assertEquals(WriteBackStatus(dirty = false, canWrite = false), writeBack.status(connection.copy(engine = "MYSQL")))
        assertEquals(WriteBackStatus(dirty = false, canWrite = false), writeBack.status(null))
        assertFalse(writeBack.status(connection).offer)
        changeCopy()
        assertTrue(writeBack.status(connection).offer)
        assertFalse(writeBack.status(connection.copy(fileUri = null)).offer)
    }

    @Test
    fun `an unchanged copy, a missing grant, an open transaction or no baseline are refused`() = runBlocking {
        assertEquals(WriteBackResult.Refused(WriteBackRefusal.NOTHING_TO_WRITE), writeBack.write(connection, false))
        changeCopy()
        assertEquals(
            WriteBackResult.Refused(WriteBackRefusal.NO_PERMISSION),
            writeBack.write(connection.copy(fileUri = DocumentsOnDisk.uriOf("elsewhere.db").toString()), false),
        )
        assertEquals(WriteBackResult.Refused(WriteBackRefusal.NO_PERMISSION), writeBack.write(connection.copy(fileUri = null), false))

        live = connection
        inTransaction.value = true
        assertEquals(WriteBackResult.Refused(WriteBackRefusal.TRANSACTION_OPEN), writeBack.write(connection, false))
        // Another connection's transaction is not this file's business.
        live = connection.copy(id = 99)
        assertTrue(writeBack.write(connection, false) is WriteBackResult.Done)

        File(files.pathFor(connection.id).path + ".baseline").delete()
        assertEquals(WriteBackResult.Refused(WriteBackRefusal.NO_BASELINE), writeBack.write(connection, false))
        assertTrue("refusals are not writes", log().size == 1)
    }

    @Test
    fun `a changed copy is written over an unchanged original, logged, and clean afterwards`() = runBlocking {
        changeCopy()
        val result = writeBack.write(connection, confirmedOverwrite = false)

        assertEquals(WriteBackResult.Done(files.pathFor(connection.id).length()), result)
        assertArrayEquals(files.pathFor(connection.id).readBytes(), original.readBytes())
        assertEquals(4, SqliteFiles.count(original))
        assertFalse(files.isDirty(connection.id))
        val entry = log().single()
        assertEquals("WRITE_BACK", entry.source)
        assertEquals("OK", entry.outcome)
        assertTrue(entry.statement.contains("shop.db"))
        assertEquals(connection.id, entry.connectionId)
    }

    @Test
    fun `an original that changed since the copy asks first, and is replaced only when confirmed`() = runBlocking {
        changeCopy()
        Thread.sleep(1100)
        SqliteFiles.insert(original, "a change made elsewhere")
        SqliteFiles.insert(original, "and another")

        assertEquals(WriteBackResult.NeedsConfirmation(OriginalState.CHANGED), writeBack.write(connection, false))
        assertEquals(5, SqliteFiles.count(original))
        assertTrue(files.isDirty(connection.id))

        assertTrue(writeBack.write(connection, confirmedOverwrite = true) is WriteBackResult.Done)
        assertEquals(4, SqliteFiles.count(original))
    }

    @Test
    fun `a provider that reports no size or time cannot prove the original unchanged`() = runBlocking {
        changeCopy()
        DocumentsOnDisk.reportStat = false
        assertEquals(WriteBackResult.NeedsConfirmation(OriginalState.UNKNOWN), writeBack.write(connection, false))
        assertTrue(writeBack.write(connection, true) is WriteBackResult.Done)
        assertEquals(4, SqliteFiles.count(original))
    }

    @Test
    fun `a provider that refuses the write fails, keeps the copy dirty and logs the failure`() = runBlocking {
        changeCopy()
        DocumentsOnDisk.refuseWrites = true
        val result = writeBack.write(connection, false)

        assertTrue(result is WriteBackResult.Failed)
        assertTrue(files.isDirty(connection.id))
        assertEquals(3, SqliteFiles.count(original))
        val entry = log().single()
        assertEquals("FAILED", entry.outcome)
        assertNotNull(entry.error)
    }

    @Test
    fun `changes still in a WAL file are checkpointed into the copy before it is written`() = runBlocking {
        val copy = files.pathFor(connection.id)
        SqliteFiles.open(copy).use { c ->
            c.createStatement().use { it.execute("PRAGMA journal_mode=WAL") }
        }
        // An open connection keeps the WAL file and its frames; closing the last one would fold them in.
        SqliteFiles.open(copy).use { holder ->
            holder.createStatement().use { s ->
                s.execute("PRAGMA wal_autocheckpoint=0")
                s.execute("INSERT INTO t(name) VALUES ('only in the wal')")
            }
            assertTrue(File(copy.path + "-wal").length() > 0)
            assertTrue(files.isDirty(connection.id))

            val result = writeBack.write(connection, false)
            assertTrue(result.toString(), result is WriteBackResult.Done)
        }
        assertEquals(4, SqliteFiles.count(original))
        assertNull(log().single().error)
    }
}
