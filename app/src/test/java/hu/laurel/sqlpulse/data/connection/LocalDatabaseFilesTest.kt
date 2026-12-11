package hu.laurel.sqlpulse.data.connection

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.testing.DocumentsOnDisk
import hu.laurel.sqlpulse.testing.SqliteFiles
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The private copy of a picked SQLite file: staging through a real content provider, committing,
 * the write-back baseline, duplicates and clean-up. The provider is [DocumentsOnDisk].
 */
@RunWith(RobolectricTestRunner::class)
class LocalDatabaseFilesTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val files = LocalDatabaseFiles(context)
    private lateinit var picked: File

    @Before
    fun setUp() {
        DocumentsOnDisk.install(File(context.cacheDir, "documents"))
        picked = SqliteFiles.create(File(DocumentsOnDisk.directory, "shop.db"))
    }

    private val sqliteDir get() = File(context.filesDir, "sqlite")

    @Test
    fun `a picked database is staged with its name, size and the original's stat`() {
        val staged = files.stage(DocumentsOnDisk.uriOf("shop.db"))

        assertEquals("shop.db", staged.name)
        assertEquals(picked.length(), staged.info.sizeBytes)
        assertFalse(staged.info.walMode)
        assertEquals(SourceStat(picked.length(), picked.lastModified()), staged.source)
        assertEquals(sqliteDir, staged.file.parentFile)
        assertTrue(staged.file.name.endsWith(".part"))
        assertEquals(3, SqliteFiles.count(staged.file))
    }

    @Test
    fun `a file that is not a database is refused and leaves nothing behind`() {
        File(DocumentsOnDisk.directory, "notes.txt").writeText("hello, not a database at all")
        try {
            files.stage(DocumentsOnDisk.uriOf("notes.txt"))
            fail("a text file must be refused")
        } catch (expected: SqliteFile.NotSqliteException) {
            assertFalse(expected.empty)
        }
        File(DocumentsOnDisk.directory, "empty.db").writeBytes(ByteArray(0))
        try {
            files.stage(DocumentsOnDisk.uriOf("empty.db"))
            fail("an empty file must be refused")
        } catch (expected: SqliteFile.NotSqliteException) {
            assertTrue(expected.empty)
        }
        assertTrue(sqliteDir.listFiles().orEmpty().none { it.name.endsWith(".part") })
    }

    @Test(expected = IOException::class)
    fun `a document that is gone is an IO error`() {
        files.stage(DocumentsOnDisk.uriOf("missing.db"))
    }

    @Test
    fun `a staging file left by a crash a day ago is cleared on the next stage`() {
        sqliteDir.mkdirs()
        val stale = File(sqliteDir, "staging-1.part").apply { writeText("x"); setLastModified(System.currentTimeMillis() - 25 * 3600_000L) }
        val recent = File(sqliteDir, "staging-2.part").apply { writeText("x") }

        files.stage(DocumentsOnDisk.uriOf("shop.db"))
        assertFalse(stale.exists())
        assertTrue("a stage that may still be in use is kept", recent.exists())
    }

    @Test
    fun `commit puts the copy in place with a baseline, and a write makes it dirty`() {
        val staged = files.stage(DocumentsOnDisk.uriOf("shop.db"))
        files.commit(staged.file, 4, staged.source)

        assertFalse(staged.file.exists())
        assertTrue(files.pathFor(4).isFile)
        assertEquals(files.pathFor(4).length(), files.sizeOf(4))
        assertNotNull(files.baseline(4))
        assertEquals(picked.length(), files.baseline(4)!!.sourceSize)
        assertFalse(files.isDirty(4))

        Thread.sleep(1100) // file times can be whole seconds
        SqliteFiles.insert(files.pathFor(4), "changed on the phone")
        assertTrue(files.isDirty(4))
    }

    @Test
    fun `commit replaces an older copy and drops the old file's journal files`() {
        val first = files.stage(DocumentsOnDisk.uriOf("shop.db"))
        files.commit(first.file, 4, first.source)
        val wal = File(files.pathFor(4).path + "-wal").apply { writeText("old changes") }
        val shm = File(files.pathFor(4).path + "-shm").apply { writeText("old index") }

        SqliteFiles.insert(picked, "newer original")
        val second = files.stage(DocumentsOnDisk.uriOf("shop.db"))
        files.commit(second.file, 4, null)

        assertFalse(wal.exists())
        assertFalse(shm.exists())
        assertEquals(4, SqliteFiles.count(files.pathFor(4)))
        assertNull("no source, no baseline", files.baseline(4))
        assertFalse("a copy without a baseline is never called dirty", files.isDirty(4))
    }

    @Test
    fun `info reads the header, including WAL mode`() {
        assertNull(files.info(9))
        val walFile = SqliteFiles.create(File(DocumentsOnDisk.directory, "wal.db"), wal = true)
        assertTrue(walFile.isFile)
        val staged = files.stage(DocumentsOnDisk.uriOf("wal.db"))
        assertTrue(staged.info.walMode)
        files.commit(staged.file, 9)
        assertTrue(files.info(9)!!.walMode)
    }

    @Test
    fun `a duplicate gets its own copy, clean if the original copy was clean, dirty if it was dirty`() {
        val staged = files.stage(DocumentsOnDisk.uriOf("shop.db"))
        files.commit(staged.file, 1, staged.source)

        files.duplicate(1, 2)
        assertTrue(files.pathFor(2).isFile)
        assertFalse(files.isDirty(2))
        SqliteFiles.insert(files.pathFor(2), "only in the duplicate")
        assertEquals(3, SqliteFiles.count(files.pathFor(1)))

        Thread.sleep(1100)
        SqliteFiles.insert(files.pathFor(1), "dirty")
        files.duplicate(1, 3)
        assertTrue(files.isDirty(3))

        files.duplicate(42, 43)
        assertFalse("nothing to copy from", files.pathFor(43).exists())
    }

    @Test
    fun `delete removes the copy, its journal files and its baseline`() {
        val staged = files.stage(DocumentsOnDisk.uriOf("shop.db"))
        files.commit(staged.file, 5, staged.source)
        val wal = File(files.pathFor(5).path + "-wal").apply { writeText("x") }
        val journal = File(files.pathFor(5).path + "-journal").apply { writeText("x") }

        files.delete(5)
        assertFalse(files.pathFor(5).exists())
        assertFalse(wal.exists())
        assertFalse(journal.exists())
        assertNull(files.baseline(5))
        assertNull(files.copyState(5))
    }

    @Test
    fun `a persisted grant is what makes refresh and write-back possible`() {
        val uri = DocumentsOnDisk.uriOf("shop.db")
        assertFalse(files.canRefresh(uri.toString()))
        assertFalse(files.canRefresh(null))
        assertFalse(files.canWriteBack(""))

        files.rememberAccess(uri)
        assertTrue(files.canRefresh(uri.toString()))
        assertTrue(files.canWriteBack(uri.toString()))
        assertFalse(files.canRefresh(DocumentsOnDisk.uriOf("other.db").toString()))

        context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertTrue(files.canRefresh(uri.toString()))
        assertFalse(files.canWriteBack(uri.toString()))
    }

    @Test
    fun `the source stat of a provider that knows nothing is empty, not zero`() {
        DocumentsOnDisk.reportStat = false
        val staged = files.stage(DocumentsOnDisk.uriOf("shop.db"))
        assertEquals(SourceStat(null, null), staged.source)
        assertNull(files.sourceFor(DocumentsOnDisk.uriOf("missing.db")).stat())
    }
}
