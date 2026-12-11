package hu.laurel.sqlpulse.data.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.data.sql.CellType
import hu.laurel.sqlpulse.data.sql.CellValue
import hu.laurel.sqlpulse.data.sql.ColumnMeta
import hu.laurel.sqlpulse.data.sql.ResultTable
import hu.laurel.sqlpulse.data.sql.dialect.PostgresDialect
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The share sheet's side of an export, through the app's real FileProvider declaration: the file
 * lands in the export cache, the intent grants read access to it, and a lock wipes it.
 */
@RunWith(RobolectricTestRunner::class)
class ExportManagerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val exports = ExportManager(context, Dispatchers.IO)
    private val exportDir = File(context.cacheDir, "exports")

    private val table = ResultTable(
        columns = listOf(ColumnMeta("id", CellType.NUMBER, "INT", "orders"), ColumnMeta("note", CellType.TEXT, "TEXT", "orders")),
        rows = listOf(listOf(CellValue.Number("1"), CellValue.Text("it's ok"))),
    )

    @Before
    fun forgetProviderRoots() {
        // FileProvider caches its roots per authority in a static map; Robolectric gives every
        // test a new data directory, so a root cached by an earlier test points somewhere else.
        FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
            .let { (it.get(null) as MutableMap<*, *>).clear() }
    }

    private fun Intent.stream(): Uri = @Suppress("DEPRECATION") getParcelableExtra(Intent.EXTRA_STREAM)!!

    private fun read(uri: Uri) = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }

    @Test
    fun `a result is shared as a granted content URI of a file in the export cache`() = runBlocking {
        val intent = exports.shareIntent(table, ExportFormat.CSV, "orders")

        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("text/csv", intent.type)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val uri = intent.stream()
        assertEquals("content", uri.scheme)
        assertEquals("${context.packageName}.exports", uri.authority)
        assertEquals("id,note\r\n1,it's ok\r\n", read(uri))
        assertTrue(exportDir.listFiles()!!.single().name.matches(Regex("orders-\\d+\\.csv")))
    }

    @Test
    fun `an INSERT export names the table it was given and quotes for the engine`() = runBlocking {
        val sql = read(exports.shareIntent(table, ExportFormat.SQL, "query", tableName = "Orders", syntax = PostgresDialect).stream())
        assertTrue(sql, sql.contains("INSERT INTO \"Orders\""))
        assertTrue(sql, sql.contains("'it''s ok'"))
    }

    @Test
    fun `the file name keeps only safe characters`() {
        val file = exports.newFile("../../etc/pässwd and more text than forty characters fit", ExportFormat.JSON)
        assertEquals(exportDir, file.parentFile)
        assertTrue(file.name, file.name.matches(Regex("[A-Za-z0-9_-]{1,40}-\\d+\\.json")))
        assertTrue(exports.newFile(" ", ExportFormat.TSV).name.startsWith("export-"))
        assertTrue(exports.newFile("", ExportFormat.TSV).name.startsWith("export-"))
    }

    @Test
    fun `short SQL is shared as text, a long script as a file`() = runBlocking {
        val short = exports.sqlIntent("SELECT 1")
        assertEquals("SELECT 1", short.getStringExtra(Intent.EXTRA_TEXT))
        assertNull(@Suppress("DEPRECATION") short.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))

        val script = "SELECT 1;\n".repeat(6_000)
        val long = exports.sqlIntent(script)
        assertNull(long.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(script, read(long.stream()))
    }

    @Test
    fun `clearing removes every export`() = runBlocking {
        exports.shareIntent(table, ExportFormat.CSV, "a")
        exports.shareIntent(table, ExportFormat.JSON, "b")
        assertEquals(2, exportDir.listFiles()!!.size)
        exports.clearExports()
        assertFalse(exportDir.exists())
        exports.clearExports()
    }
}
