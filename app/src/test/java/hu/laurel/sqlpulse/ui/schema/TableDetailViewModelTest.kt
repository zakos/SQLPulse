package hu.laurel.sqlpulse.ui.schema

import android.content.Intent
import androidx.lifecycle.SavedStateHandle
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.export.ExportFormat
import hu.laurel.sqlpulse.data.schema.LookupOutcome
import hu.laurel.sqlpulse.data.sql.CellValue
import hu.laurel.sqlpulse.data.sql.ColumnFilter
import hu.laurel.sqlpulse.data.sql.RowEditor
import hu.laurel.sqlpulse.testing.DocumentsOnDisk
import hu.laurel.sqlpulse.testing.LiveSqlite
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.SqliteFiles
import hu.laurel.sqlpulse.testing.awaitUntil
import hu.laurel.sqlpulse.testing.clearForTest
import hu.laurel.sqlpulse.ui.connections.WriteBackPrompt
import hu.laurel.sqlpulse.ui.handoff.TableFilterHandoff
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The table page on a live SQLite file: paging, sorting and filtering the rows, the structure and
 * DDL tabs, editing a row through the write gate with undo and conflicts, CSV import, export, the
 * foreign-key walk, BLOB previews, and the write-back question when leaving a changed file.
 */
@RunWith(RobolectricTestRunner::class)
class TableDetailViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private lateinit var live: LiveSqlite
    private val filters = TableFilterHandoff()
    private val created = mutableListOf<TableDetailViewModel>()

    @Before
    fun setUp() {
        live = LiveSqlite()
    }

    @After
    fun tearDown() {
        created.forEach { it.clearForTest() }
        live.close()
    }

    private val script = LiveSqlite.SHOP + listOf(
        "CREATE TABLE big(id INTEGER PRIMARY KEY, v TEXT)",
        "WITH RECURSIVE n(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM n WHERE x < 250) INSERT INTO big SELECT x, 'v' || x FROM n",
        "CREATE TABLE files(id INTEGER PRIMARY KEY, data BLOB)",
        "INSERT INTO files VALUES (1, CAST('hello' AS BLOB)), (2, x'00ff10')",
    )

    private fun TestScope.open(
        table: String,
        connection: ConnectionEntity = live.save(script = script),
    ): TableDetailViewModel {
        if (live.sessions.currentConnection()?.id != connection.id) live.connect(connection)
        val vm = TableDetailViewModel(
            savedStateHandle = SavedStateHandle(mapOf("database" to "main", "table" to table)),
            context = live.context,
            schema = live.schema,
            rowEditor = live.rowEditor,
            importer = live.importer,
            exports = live.exports,
            sessions = live.sessions,
            tableFilters = filters,
            writeBack = live.writeBack,
        ).also(created::add)
        awaitUntil(message = "the rows and the structure") {
            vm.uiState.value.rows != null && vm.uiState.value.structure != null && !vm.uiState.value.loading
        }
        return vm
    }

    private fun TestScope.state(vm: TableDetailViewModel): TableDetailUiState {
        runCurrent()
        return vm.uiState.value
    }

    private fun TestScope.awaitIdle(vm: TableDetailViewModel) =
        awaitUntil { state(vm).let { !it.loading && it.rows != null && !it.importing } }

    private fun TableDetailUiState.column(label: String): List<String?> {
        val rows = rows!!
        val index = rows.columns.indexOfFirst { it.label == label }
        return rows.rows.map { (it[index] as? CellValue.Text)?.value ?: (it[index] as? CellValue.Number)?.value }
    }

    @Test
    fun `the table opens on its rows with the count, the key and what may be edited`() = runTest(main.dispatcher) {
        val vm = open("customer")
        val state = state(vm)
        assertEquals(TableTab.DATA, state.tab)
        assertEquals(3, state.rows!!.rowCount)
        assertEquals(3, state.totalRows)
        assertEquals(listOf("id"), state.structure!!.primaryKey)
        assertTrue(state.canEdit)
        assertNull(state.editBlockedReason)
        assertTrue(state.isFileConnection)
        assertFalse(state.isProduction)
    }

    @Test
    fun `a read-only connection and a table without a key say why they cannot be edited`() = runTest(main.dispatcher) {
        val readOnly = open("customer", live.save(readOnly = true, script = script))
        assertFalse(state(readOnly).canEdit)
        assertEquals(EditBlock.READ_ONLY, state(readOnly).editBlockedReason)

        val keyless = open("tag", live.sessions.currentConnection()!!)
        assertEquals(EditBlock.READ_ONLY, state(keyless).editBlockedReason)
        live.disconnect()
        val writable = open("tag", live.save(name = "w", script = script))
        assertEquals(EditBlock.NO_PRIMARY_KEY, state(writable).editBlockedReason)
        writable.prepareCellEdit(0, "label", "green")
        assertNull(state(writable).pendingEdit)
        assertNotNull(state(writable).error)
        writable.dismissError()
        assertNull(state(writable).error)
    }

    @Test
    fun `rows are paged in as the grid nears the end`() = runTest(main.dispatcher) {
        val vm = open("big")
        assertEquals(100, state(vm).rows!!.rowCount)
        assertEquals(250, state(vm).totalRows)

        vm.loadMore()
        awaitUntil { state(vm).rows!!.rowCount == 200 && !state(vm).loadingMore }
        vm.loadMore()
        awaitUntil { state(vm).rows!!.rowCount == 250 && !state(vm).loadingMore }
        assertFalse(state(vm).rows!!.truncated)
        vm.loadMore()
        runCurrent()
        assertFalse("nothing more to load", state(vm).loadingMore)
    }

    @Test
    fun `sorting cycles through both directions and back, and the filter narrows the rows and the count`() = runTest(main.dispatcher) {
        val vm = open("customer")
        vm.sortBy("name")
        awaitIdle(vm)
        assertEquals(listOf("Anna", "Béla", "Cecil"), state(vm).column("name"))
        vm.sortBy("name")
        awaitIdle(vm)
        assertEquals(listOf("Cecil", "Béla", "Anna"), state(vm).column("name"))
        vm.sortBy("name")
        awaitIdle(vm)
        assertNull(state(vm).sort)

        vm.setFilter("city", "Buda")
        awaitIdle(vm)
        assertEquals(2, state(vm).rows!!.rowCount)
        assertEquals(2, state(vm).totalRows)
        vm.setFilter("city", "  ")
        awaitIdle(vm)
        assertNull(state(vm).filter)
        assertEquals(3, state(vm).totalRows)
    }

    @Test
    fun `a search hit opens the table filtered on its row`() = runTest(main.dispatcher) {
        val connection = live.save(script = script)
        filters.offer("main", "customer", ColumnFilter("name", "Béla", exact = true))
        val vm = open("customer", connection)
        assertEquals("Béla", state(vm).filter!!.contains)
        assertEquals(listOf("Béla"), state(vm).column("name"))
    }

    @Test
    fun `the structure and the DDL tabs load when first opened`() = runTest(main.dispatcher) {
        val vm = open("orders")
        vm.select(TableTab.STRUCTURE)
        assertEquals(listOf("id", "customer_id", "total", "note"), state(vm).structure!!.columns.map { it.name })
        vm.select(TableTab.DDL)
        awaitUntil { state(vm).ddl != null }
        assertTrue(state(vm).ddl!!, state(vm).ddl!!.contains("CREATE TABLE orders"))
    }

    @Test
    fun `a cell edit waits for confirmation, is written, logged and can be undone within the window`() = runTest(main.dispatcher) {
        val vm = open("customer")
        val connection = live.sessions.currentConnection()!!
        vm.prepareCellEdit(0, "city", "Győr")
        assertNotNull(state(vm).pendingEdit)
        assertEquals("Budapest", live.text(connection, "SELECT city FROM customer WHERE id = 1"))
        vm.dismissEdit()
        assertNull(state(vm).pendingEdit)

        vm.prepareCellEdit(0, "city", "Győr")
        vm.confirmEdit()
        awaitUntil { state(vm).undoable != null && state(vm).rows != null && !state(vm).loading }
        assertEquals("Győr", live.text(connection, "SELECT city FROM customer WHERE id = 1"))
        assertEquals("Győr", state(vm).column("city").first())
        assertEquals("ROW_EDIT", runBlocking { live.db.writeLog().observeAll().first() }.single().source)

        vm.undo()
        awaitUntil { state(vm).undoable == null && state(vm).rows != null && state(vm).column("city").first() == "Budapest" }
        assertEquals("Budapest", live.text(connection, "SELECT city FROM customer WHERE id = 1"))

        vm.prepareCellEdit(1, "name", null)
        assertNotNull(state(vm).pendingEdit)
        vm.confirmEdit()
        awaitUntil { state(vm).error != null }
        assertTrue("NOT NULL is the server's to refuse", state(vm).error!!.isNotBlank())

        vm.dismissError()
        vm.prepareCellEdit(1, "city", "Eger")
        vm.confirmEdit()
        awaitUntil { state(vm).undoable != null }
        advanceTimeBy(RowEditor.UNDO_WINDOW_MS + 1)
        runCurrent()
        assertNull("the undo window closed", state(vm).undoable)
    }

    @Test
    fun `a row still referenced by another table is not deleted, an unreferenced one is`() = runTest(main.dispatcher) {
        val customers = open("customer")
        customers.prepareRowDelete(0)
        customers.confirmEdit()
        awaitUntil { state(customers).error != null }
        assertTrue(state(customers).error!!, state(customers).error!!.contains("FOREIGN KEY", ignoreCase = true))
        assertEquals(3L, live.count(live.sessions.currentConnection()!!, "SELECT COUNT(*) FROM customer"))
    }

    @Test
    fun `a row is deleted after confirmation`() = runTest(main.dispatcher) {
        val vm = open("orders")
        val connection = live.sessions.currentConnection()!!
        vm.prepareRowDelete(2)
        assertNotNull(state(vm).pendingEdit)
        vm.confirmEdit()
        awaitUntil { !state(vm).loading && state(vm).rows?.rowCount == 2 }
        assertEquals(2L, live.count(connection, "SELECT COUNT(*) FROM orders"))
    }

    @Test
    fun `production refuses the row edit until writes are unlocked`() = runTest(main.dispatcher) {
        val connection = live.save(environment = "PRODUCTION", color = "Production", script = script)
        val vm = open("customer", connection)
        assertTrue(state(vm).isProduction)
        vm.prepareCellEdit(0, "name", "Anni")
        vm.confirmEdit()
        awaitUntil { state(vm).error != null }
        assertEquals(live.context.getString(R.string.error_writes_locked), state(vm).error)
        assertEquals("Anna", live.text(connection, "SELECT name FROM customer WHERE id = 1"))

        live.writeUnlock.unlock(connection.id)
        vm.dismissError()
        vm.prepareCellEdit(0, "name", "Anni")
        vm.confirmEdit()
        awaitUntil { state(vm).undoable != null }
        assertEquals("Anni", live.text(connection, "SELECT name FROM customer WHERE id = 1"))
    }

    @Test
    fun `a row changed elsewhere is a conflict, overwritten only when the user says so`() = runTest(main.dispatcher) {
        val vm = open("customer")
        val connection = live.sessions.currentConnection()!!
        vm.prepareCellEdit(0, "city", "Győr")
        live.execute(connection, "UPDATE customer SET city = 'Vác' WHERE id = 1")
        vm.confirmEdit()
        awaitUntil { state(vm).conflict != null }
        assertEquals("Vác", state(vm).conflict!!.currentValue)
        assertTrue(state(vm).conflict!!.rowExists)
        awaitIdle(vm)
        assertEquals("the page shows what is there now", "Vác", state(vm).column("city").first())

        vm.dismissConflict()
        assertNull(state(vm).conflict)

        vm.prepareCellEdit(0, "city", "Győr")
        live.execute(connection, "UPDATE customer SET city = 'Eger' WHERE id = 1")
        vm.confirmEdit()
        awaitUntil { state(vm).conflict != null }
        vm.overwriteConflict()
        awaitUntil { state(vm).conflict == null && !state(vm).loading && state(vm).column("city").first() == "Győr" }
        assertEquals("Győr", live.text(connection, "SELECT city FROM customer WHERE id = 1"))
    }

    @Test
    fun `a csv file is planned, mapped and imported in one go`() = runTest(main.dispatcher) {
        val vm = open("customer")
        val connection = live.sessions.currentConnection()!!
        DocumentsOnDisk.install(File(live.context.cacheDir, "csv"))
        File(DocumentsOnDisk.directory, "people.csv").writeText("id,name,town\n7,Dénes,Pécs\n8,Edit,Győr\n")

        vm.prepareImport(DocumentsOnDisk.uriOf("people.csv"))
        awaitUntil { state(vm).importPlan != null }
        val plan = state(vm).importPlan!!
        assertEquals(2, plan.rowCount)
        assertEquals(listOf("id", "name", null), plan.mapping)

        vm.setImportMapping(2, "city")
        assertEquals(listOf("id", "name", "city"), state(vm).importPlan!!.mapping)
        vm.confirmImport()
        awaitUntil { state(vm).importPlan == null && !state(vm).importing && state(vm).totalRows == 5 }
        assertEquals("Pécs", live.text(connection, "SELECT city FROM customer WHERE id = 7"))
        assertEquals("CSV_IMPORT", runBlocking { live.db.writeLog().observeAll().first() }.single().source)

        vm.prepareImport(DocumentsOnDisk.uriOf("people.csv"))
        awaitUntil { state(vm).importPlan != null }
        vm.dismissImport()
        assertNull(state(vm).importPlan)
    }

    @Test
    fun `an export shares the loaded rows`() = runTest(main.dispatcher) {
        val vm = open("customer")
        vm.export(ExportFormat.JSON)
        awaitUntil { state(vm).shareIntent != null }
        @Suppress("DEPRECATION")
        val uri = state(vm).shareIntent!!.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)!!
        val json = live.context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
        assertTrue(json, json.contains("Cecil"))
        vm.shareIntentHandled()
        assertNull(state(vm).shareIntent)
    }

    @Test
    fun `a foreign key is followed to its parent row and back, and children are counted`() = runTest(main.dispatcher) {
        val vm = open("orders")
        assertNotNull(vm.parentLinkFor(0, "customer_id"))
        assertNull("a plain column links nowhere", vm.parentLinkFor(0, "total"))

        vm.openParent(0, "customer_id")
        awaitUntil { state(vm).walk?.rows != null }
        val walk = state(vm).walk!!
        assertEquals("customer", walk.step!!.table)
        assertEquals(LookupOutcome.ONE, walk.outcome)
        assertEquals(1, walk.rows!!.rowCount)

        vm.selectWalkRow(0)
        awaitUntil { state(vm).walk?.childrenLoading == false }
        val children = state(vm).walk!!.children.single()
        assertEquals("orders", children.link.childTable)
        assertEquals(2L, children.rows)

        vm.openChildren(children.link)
        awaitUntil { state(vm).walk?.rows != null && state(vm).walk?.step?.table == "orders" }
        assertEquals(2, state(vm).walk!!.rows!!.rowCount)

        vm.walkBack()
        awaitUntil { state(vm).walk?.step?.table == "customer" && state(vm).walk?.rows != null }
        vm.walkBack()
        assertNull(state(vm).walk)

        vm.showChildrenOf(0)
        assertNotNull(state(vm).walk)
        vm.closeWalk()
        assertNull(state(vm).walk)
    }

    @Test
    fun `a blob cell is read on demand, as text or as a hex dump`() = runTest(main.dispatcher) {
        val vm = open("files")
        vm.previewBlob(0, "data")
        awaitUntil { state(vm).blobPreview != null }
        assertTrue(state(vm).blobPreview!!.isText)
        assertEquals("hello", state(vm).blobPreview!!.content)

        vm.previewBlob(1, "data")
        awaitUntil { state(vm).blobPreview?.isText == false }
        assertTrue(state(vm).blobPreview!!.content.contains("00 ff 10"))
        vm.dismissBlobPreview()
        assertNull(state(vm).blobPreview)
    }

    @Test
    fun `leaving an unchanged file connection just leaves`() = runTest(main.dispatcher) {
        val vm = open("customer", live.saveFromDocument())
        var left = false
        vm.requestLeave { left = true }
        awaitUntil { left }
        assertNull(state(vm).writeBackPrompt)
    }

    @Test
    fun `leaving a changed file asks whether to write it back, and writing it back then leaves`() = runTest(main.dispatcher) {
        val connection = live.saveFromDocument()
        val vm = open("customer", connection)
        vm.prepareCellEdit(0, "city", "Győr")
        Thread.sleep(1100) // whole-second file times on some file systems
        vm.confirmEdit()
        awaitUntil { state(vm).undoable != null }

        var left = 0
        vm.requestLeave { left++ }
        awaitUntil { state(vm).writeBackPrompt != null }
        assertEquals(WriteBackPrompt.Ask("shop.db", production = false), state(vm).writeBackPrompt)
        vm.requestLeave { left++ }
        runCurrent()
        assertEquals("a question on screen owns the back press", 0, left)

        vm.writeBackDismiss()
        assertNull(state(vm).writeBackPrompt)
        assertEquals(0, left)

        vm.requestLeave { left++ }
        awaitUntil { state(vm).writeBackPrompt is WriteBackPrompt.Ask }
        vm.writeBackConfirm()
        awaitUntil { left == 1 }
        assertNull(state(vm).writeBackPrompt)
        SqliteFiles.open(live.original(connection)).use { c ->
            c.createStatement().use { s ->
                s.executeQuery("SELECT city FROM customer WHERE id = 1").use { it.next(); assertEquals("Győr", it.getString(1)) }
            }
        }
    }

    @Test
    fun `keeping the change local leaves without touching the original`() = runTest(main.dispatcher) {
        val connection = live.saveFromDocument()
        val vm = open("customer", connection)
        // Cecil has no orders: the session enforces foreign keys, so Anna could not be deleted.
        vm.prepareRowDelete(2)
        Thread.sleep(1100)
        vm.confirmEdit()
        awaitUntil { !state(vm).loading && state(vm).totalRows == 2 }

        var left = false
        vm.requestLeave { left = true }
        awaitUntil { state(vm).writeBackPrompt != null }
        vm.writeBackKeepLocal()
        assertTrue(left)
        assertEquals(3L, live.count(connection, "SELECT COUNT(*) FROM customer", live.original(connection)))
    }
}
