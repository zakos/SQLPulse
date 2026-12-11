package hu.laurel.sqlpulse.ui.query

import android.content.Intent
import android.net.Uri
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.export.ExportFormat
import hu.laurel.sqlpulse.data.grid.ResultFilter
import hu.laurel.sqlpulse.data.snapshot.ComparisonOutcome
import hu.laurel.sqlpulse.data.snapshot.MatchStrategy
import hu.laurel.sqlpulse.data.snapshot.RowChangeKind
import hu.laurel.sqlpulse.data.sql.NotEditableReason
import hu.laurel.sqlpulse.data.sql.RowEditor
import hu.laurel.sqlpulse.testing.awaitUntil
import hu.laurel.sqlpulse.testing.settle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * What can be done with a result once it is on screen: editing its rows in place (with the write
 * gate and undo), sorting and filtering it, exporting it, and the time machine's snapshot and
 * comparison.
 */
@RunWith(RobolectricTestRunner::class)
class QueryEditorResultViewModelTest : QueryEditorFixture() {

    private fun TestScope.editState(vm: QueryEditorViewModel): ResultEditUiState {
        runCurrent()
        return vm.resultEditing.state.value
    }

    private fun TestScope.awaitEditable(vm: QueryEditorViewModel) =
        awaitUntil(message = "the result to be judged editable") { editState(vm).status !is ResultEditStatus.None }

    private fun read(uri: Uri) = live.context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }

    @Test
    fun `a cell of a one-table result is edited after confirmation, refreshed, and can be undone`() = runTest(main.dispatcher) {
        val (vm, connection) = editorOn()
        runSql(vm, "SELECT id, name, city FROM customer ORDER BY id")
        awaitEditable(vm)
        assertEquals("customer", editState(vm).table)
        assertTrue(editState(vm).canEdit)

        vm.resultEditing.prepareCellEdit(rowIndex = 0, columnIndex = 2, newValue = "Győr")
        val pending = editState(vm).pendingEdit!!
        assertTrue(pending.preview, pending.preview.contains("UPDATE"))
        assertEquals("not before confirming", "Budapest", live.text(connection, "SELECT city FROM customer WHERE id = 1"))

        vm.resultEditing.confirmEdit()
        awaitUntil { column(vm, "city").first() == "Győr" }
        assertEquals("Győr", live.text(connection, "SELECT city FROM customer WHERE id = 1"))
        assertNotNull(editState(vm).undoable)
        assertEquals("RESULT_EDIT", runBlocking { live.db.writeLog().observeAll().first() }.single().source)

        vm.resultEditing.undo()
        awaitUntil { column(vm, "city").first() == "Budapest" }
        assertEquals("Budapest", live.text(connection, "SELECT city FROM customer WHERE id = 1"))
    }

    @Test
    fun `the undo offer goes away when its window closes`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        runSql(vm, "SELECT id, name FROM customer ORDER BY id")
        awaitEditable(vm)
        vm.resultEditing.prepareCellEdit(2, 1, "Cili")
        vm.resultEditing.confirmEdit()
        awaitUntil { editState(vm).undoable != null }
        advanceTimeBy(RowEditor.UNDO_WINDOW_MS + 1)
        runCurrent()
        assertNull(editState(vm).undoable)
    }

    @Test
    fun `a row changed by someone else is a conflict the user resolves`() = runTest(main.dispatcher) {
        val (vm, connection) = editorOn()
        runSql(vm, "SELECT id, name FROM customer ORDER BY id")
        awaitEditable(vm)
        vm.resultEditing.prepareCellEdit(0, 1, "Anni")
        // Another client gets there first.
        hu.laurel.sqlpulse.testing.SqliteFiles.open(live.file(connection)).use { c ->
            c.createStatement().use { it.execute("UPDATE customer SET name = 'Annamária' WHERE id = 1") }
        }
        vm.resultEditing.confirmEdit()
        awaitUntil { editState(vm).conflict != null }
        assertEquals("Annamária", editState(vm).conflict!!.currentValue)
        assertEquals("Annamária", live.text(connection, "SELECT name FROM customer WHERE id = 1"))

        vm.resultEditing.overwriteConflict()
        awaitUntil { column(vm, "name").first() == "Anni" }
        assertEquals("Anni", live.text(connection, "SELECT name FROM customer WHERE id = 1"))
    }

    @Test
    fun `a production result is read-only until writes are unlocked`() = runTest(main.dispatcher) {
        val (vm, connection) = editorOn(live.save(environment = "PRODUCTION"))
        runSql(vm, "SELECT id, name FROM customer ORDER BY id")
        awaitEditable(vm)
        assertEquals(ResultEditStatus.ReadOnly(NotEditableReason.WRITES_LOCKED), editState(vm).status)
        assertTrue(editState(vm).isProduction)
        vm.resultEditing.prepareCellEdit(0, 1, "x")
        assertNull(editState(vm).pendingEdit)

        live.writeUnlock.unlock(connection.id)
        awaitUntil { editState(vm).canEdit }
        vm.resultEditing.prepareCellEdit(0, 1, "x")
        assertNotNull(editState(vm).pendingEdit)

        // The window closes while the dialog is up: the write is refused at the last moment.
        live.writeUnlock.lock(connection.id)
        vm.resultEditing.confirmEdit()
        awaitUntil { editState(vm).error != null }
        assertEquals(string(R.string.error_writes_locked), editState(vm).error)
        assertEquals("Anna", live.text(connection, "SELECT name FROM customer WHERE id = 1"))
        vm.resultEditing.dismissError()
        assertNull(editState(vm).error)
    }

    @Test
    fun `a join, a keyless table and a read-only connection cannot be edited in place`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        runSql(vm, "SELECT c.name, o.total FROM customer c JOIN orders o ON o.customer_id = c.id")
        awaitEditable(vm)
        assertTrue(editState(vm).status is ResultEditStatus.ReadOnly)

        runSql(vm, "SELECT label FROM tag")
        awaitUntil { editState(vm).status is ResultEditStatus.ReadOnly }
        assertFalse(editState(vm).canEdit)
    }

    @Test
    fun `nothing is offered for editing on a read-only connection`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn(live.save(readOnly = true))
        runSql(vm, "SELECT id, name FROM customer")
        settle()
        assertEquals(ResultEditStatus.None, editState(vm).status)
    }

    @Test
    fun `sorting and filtering work on the loaded rows, and a new run clears the filter`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        runSql(vm, "SELECT id, name, city FROM customer ORDER BY id")

        vm.sortResult("name")
        assertEquals(listOf("Anna", "Béla", "Cecil"), column(vm, "name"))
        vm.sortResult("name")
        assertEquals(listOf("Cecil", "Béla", "Anna"), column(vm, "name"))
        assertTrue(ui(vm).resultSort!!.descending)
        vm.sortResult("name")
        assertNull(ui(vm).resultSort)

        vm.setResultFilter(ResultFilter(search = "Budapest"))
        assertEquals(2, ui(vm).visibleResult!!.rowCount)
        assertEquals("the rows themselves are kept", 3, ui(vm).result!!.rowCount)
        vm.toggleFilterBar()
        assertTrue(ui(vm).filterOpen)
        vm.toggleChart()
        assertTrue(ui(vm).showChart)

        runSql(vm, "SELECT id, name, city FROM customer ORDER BY id")
        assertEquals(ResultFilter(), ui(vm).resultFilter)
        assertEquals(3, ui(vm).visibleResult!!.rowCount)
    }

    @Test
    fun `an export holds exactly the rows on screen`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        runSql(vm, "SELECT id, name, city FROM customer ORDER BY id")
        vm.setResultFilter(ResultFilter(search = "Szeged"))
        vm.export(ExportFormat.CSV)
        awaitUntil { ui(vm).shareIntent != null }

        @Suppress("DEPRECATION")
        val csv = read(ui(vm).shareIntent!!.getParcelableExtra(Intent.EXTRA_STREAM)!!)
        assertTrue(csv, csv.contains("Béla"))
        assertFalse(csv, csv.contains("Anna"))
        vm.shareIntentHandled()
        assertNull(ui(vm).shareIntent)
    }

    @Test
    fun `a result cut by the row limit can be exported whole, a write cannot`() = runTest(main.dispatcher) {
        live.settingsFlow.value = live.settingsFlow.value.copy(defaultRowLimit = 1)
        val (vm, _) = editorOn()
        awaitUntil { ui(vm).rowLimit == 1 }
        runSql(vm, "SELECT id, name FROM customer ORDER BY id")
        assertEquals(1, ui(vm).result!!.rowCount)
        assertTrue(vm.canExportFull())

        vm.exportFull(ExportFormat.CSV)
        awaitUntil { ui(vm).shareIntent != null && ui(vm).fullExport == null }
        @Suppress("DEPRECATION")
        val csv = read(ui(vm).shareIntent!!.getParcelableExtra(Intent.EXTRA_STREAM)!!)
        assertTrue(csv, csv.contains("Anna") && csv.contains("Béla") && csv.contains("Cecil"))
        assertNull(ui(vm).exportNotice)

        runSql(vm, "INSERT INTO tag(label) VALUES ('x')")
        vm.confirmWrite()
        awaitUntil { ui(vm).updateCount == 1 }
        assertFalse(vm.canExportFull())
    }

    @Test
    fun `a snapshot is compared with a later run of the same query, row by key`() = runTest(main.dispatcher) {
        val (vm, connection) = editorOn()
        runSql(vm, "SELECT id, name, city FROM customer ORDER BY id")
        vm.takeSnapshot()
        awaitUntil { ui(vm).snapshotNotice != null }
        assertEquals(SnapshotNotice.Taken(rows = 3, trimmedFrom = null, sourceTruncated = false), ui(vm).snapshotNotice)
        assertNotNull("kept across connections", vault.snapshot)
        assertEquals(MatchStrategy.PrimaryKey(listOf("id")), vault.snapshot!!.strategy)
        vm.dismissSnapshotNotice()

        hu.laurel.sqlpulse.testing.SqliteFiles.open(live.file(connection)).use { c ->
            c.createStatement().use {
                it.execute("UPDATE customer SET city = 'Eger' WHERE id = 2")
                it.execute("DELETE FROM customer WHERE id = 3")
                it.execute("INSERT INTO customer(id, name, city) VALUES (4, 'Dóra', 'Pécs')")
            }
        }
        runSql(vm, "SELECT id, name, city FROM customer ORDER BY id")
        vm.compareWithSnapshot()
        val diff = (ui(vm).comparison as ComparisonOutcome.Compared).diff
        assertEquals(1, diff.changedCount)
        assertEquals(1, diff.addedCount)
        assertEquals(1, diff.removedCount)
        assertEquals(1, diff.unchangedCount)
        assertEquals("Eger", diff.rows.single { it.kind == RowChangeKind.CHANGED }.cells.single().after.text())
        vm.dismissComparison()
        assertNull(ui(vm).comparison)

        vm.discardSnapshot()
        assertNull(ui(vm).snapshot)
        assertNull(vault.snapshot)
    }

    @Test
    fun `a snapshot needs a result, and the tab's own one dies with the tab`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        vm.takeSnapshot()
        assertEquals(SnapshotNotice.NoResult, ui(vm).snapshotNotice)

        runSql(vm, "SELECT label FROM tag")
        vm.takeSnapshot()
        awaitUntil { ui(vm).snapshots.isNotEmpty() }
        val tab = ui(vm).activeTabId
        vm.newTab()
        vm.closeTab(tab)
        assertTrue(ui(vm).snapshots.isEmpty())
        // What stays is the process-wide copy, kept for a comparison across connections.
        assertEquals(vault.snapshot, ui(vm).snapshot)
        vm.discardSnapshot()
        assertNull(ui(vm).snapshot)
    }

    @Test
    fun `a snapshot taken on another screen is offered to a new editor`() = runTest(main.dispatcher) {
        val (first, _) = editorOn()
        runSql(first, "SELECT label FROM tag ORDER BY label")
        first.takeSnapshot()
        awaitUntil { vault.snapshot != null }

        val second = newViewModel()
        runCurrent()
        assertEquals(vault.snapshot, ui(second).carriedSnapshot)
        runSql(second, "SELECT label FROM tag ORDER BY label")
        second.compareWithSnapshot()
        assertTrue((ui(second).comparison as ComparisonOutcome.Compared).diff.identical)
    }
}
