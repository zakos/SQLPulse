package hu.laurel.sqlpulse.data.csv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.data.connection.WriteUnlockStore
import hu.laurel.sqlpulse.data.schema.SchemaColumn
import hu.laurel.sqlpulse.data.sql.SqlSession
import hu.laurel.sqlpulse.data.sql.WriteGate
import hu.laurel.sqlpulse.data.sql.dialect.SqliteDialect
import hu.laurel.sqlpulse.data.writelog.WriteLogger
import hu.laurel.sqlpulse.data.writelog.WriteSource
import hu.laurel.sqlpulse.integration.IntegrationSessions
import hu.laurel.sqlpulse.integration.sqlite.SqliteFixture
import hu.laurel.sqlpulse.testing.DocumentsOnDisk
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A CSV file picked through a content provider, planned against a table and written into a real
 * SQLite database: the separator guess, the header match, the row ceiling, and the one transaction.
 */
@RunWith(RobolectricTestRunner::class)
class CsvImporterTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val database = File.createTempFile("import", ".sqlite").apply { delete() }
    private lateinit var session: SqlSession
    private val writeLog = mockk<WriteLogger>(relaxed = true)
    private lateinit var importer: CsvImporter

    private val columns = listOf(
        SchemaColumn("id", "INTEGER", nullable = false, defaultValue = null, isPrimaryKey = true, extra = null, comment = null),
        SchemaColumn("név", "TEXT", nullable = true, defaultValue = null, isPrimaryKey = false, extra = null, comment = null),
    )

    @Before
    fun setUp() {
        DocumentsOnDisk.install(File(context.cacheDir, "documents"))
        SqliteFixture.create(database, listOf("CREATE TABLE people (id INTEGER PRIMARY KEY, \"név\" TEXT)", "INSERT INTO people VALUES (1, 'existing')"))
        session = SqliteFixture.session(database)
        val manager = IntegrationSessions.manager(session, "main", dialect = SqliteDialect)
        val unlock = mockk<WriteUnlockStore> { every { writeAccess(any(), any(), any(), any()) } returns hu.laurel.sqlpulse.data.connection.WriteAccess.Open }
        importer = CsvImporter(context, manager, WriteGate(manager, unlock), writeLog, Dispatchers.IO)
    }

    @After
    fun tearDown() {
        session.close()
        database.delete()
    }

    private fun file(name: String, text: String, bom: Boolean = false) = DocumentsOnDisk.uriOf(name).also {
        val bytes = text.toByteArray(Charsets.UTF_8)
        File(DocumentsOnDisk.directory, name).writeBytes(if (bom) byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + bytes else bytes)
    }

    private fun names(): List<String?> = session.use { c ->
        c.createStatement().use { s -> s.executeQuery("SELECT \"név\" FROM people ORDER BY id").use { r -> buildList { while (r.next()) add(r.getString(1)) } } }
    }

    @Test
    fun `a semicolon file is read, matched by name and written in one go`() = runBlocking {
        val plan = importer.plan(file("people.csv", "id;név\n2;Ádám\n3;\"Éva; the second\"\n"), columns)
        assertEquals(';', plan.separator)
        assertEquals(mapOf("id" to "id", "név" to "név"), plan.match.matched)
        assertTrue(plan.canImport)
        assertEquals(2, plan.rowCount)

        assertEquals(2, importer.execute("main", "people", plan))
        assertEquals(listOf("existing", "Ádám", "Éva; the second"), names())
        coVerify { writeLog.record(WriteSource.CSV_IMPORT, any(), 2, null, any(), any(), false, any()) }
    }

    @Test
    fun `a file saved by a spreadsheet with a byte order mark still matches its first column`() = runBlocking {
        val plan = importer.plan(file("excel.csv", "id,név\r\n2,Béla\r\n", bom = true), columns)
        assertEquals(listOf("id", "név"), plan.table.header)
        assertEquals(mapOf("id" to "id", "név" to "név"), plan.match.matched)
    }

    @Test
    fun `a duplicate key rolls the whole file back`() = runBlocking {
        val plan = importer.plan(file("dup.csv", "id,név\n5,first\n1,clashes\n"), columns)
        try {
            importer.execute("main", "people", plan)
            fail("the second row clashes with an existing key")
        } catch (expected: Exception) {
        }
        assertEquals(listOf("existing"), names())
        coVerify { writeLog.record(WriteSource.CSV_IMPORT, any(), 0, any(), any(), any(), false, any()) }
    }

    @Test
    fun `rows past the ceiling refuse the file and say how big it was`() = runBlocking {
        val text = buildString {
            append("id,név\n")
            (1..5_001).forEach { append("${it + 10},n$it\n") }
        }
        try {
            importer.plan(file("big.csv", text), columns)
            fail("five thousand rows is the limit")
        } catch (expected: ImportTooLargeException) {
            assertEquals(5_001, expected.rows)
            assertEquals(5_000, expected.limit)
        }
    }

    @Test
    fun `rows with the wrong number of fields are counted`() = runBlocking {
        val plan = importer.plan(file("ragged.csv", "id,név\n2,ok\n3\n4,a,b\n"), columns)
        assertEquals(2, plan.table.malformedRows)
    }
}
