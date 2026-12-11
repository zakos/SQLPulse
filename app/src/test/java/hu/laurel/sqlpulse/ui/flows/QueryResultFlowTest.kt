package hu.laurel.sqlpulse.ui.flows

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.db.QueryHistoryEntity
import hu.laurel.sqlpulse.data.db.SavedQueryEntity
import hu.laurel.sqlpulse.data.export.ExportFormat
import hu.laurel.sqlpulse.data.snapshot.MatchStrategy
import hu.laurel.sqlpulse.data.snapshot.ResultSnapshot
import hu.laurel.sqlpulse.ui.flows.fakes.QueryEditorFake
import hu.laurel.sqlpulse.ui.query.FullExportProgress
import hu.laurel.sqlpulse.ui.query.QueryEditorContent
import hu.laurel.sqlpulse.ui.query.QueryPanel
import hu.laurel.sqlpulse.ui.query.SnapshotNotice
import hu.laurel.sqlpulse.ui.query.StatementRun
import io.mockk.every
import io.mockk.verify
import org.junit.Test

/** The reading half of the query screen: the panels, the result's tools and what the run reports. */
class QueryResultFlowTest : FlowTest() {

    private val fake = QueryEditorFake()
    private val vm get() = fake.controller

    private fun showEditor() = show { QueryEditorContent(onBack = {}, viewModel = vm) }

    private fun withResult() = fake.updateActive {
        it.copy(
            result = QueryEditorFake.RESULT,
            editorCollapsed = true,
            statements = listOf(StatementRun(sql = it.sql, table = QueryEditorFake.RESULT)),
        )
    }

    @Test
    fun beforeTheFirstRunTheResultSaysWhatToDo() {
        showEditor()
        text(str(R.string.query_no_result_yet)).assertIsDisplayed()
        fake.updateActive { it.copy(updateCount = 3) }
        text(str(R.string.query_rows_changed)).assertIsDisplayed()
    }

    @Test
    fun theResultShowsItsRowsAndCount() {
        withResult()
        showEditor()
        text(str(R.string.query_result_summary, 3, 38)).assertIsDisplayed()
        text(str(R.string.grid_limit_added)).assertIsDisplayed()
        text("Kovács Anna").assertIsDisplayed()
    }

    @Test
    fun panelsSwitch() {
        showEditor()
        tap(str(R.string.query_panel_history))
        verify { vm.selectPanel(QueryPanel.HISTORY) }
        tap(str(R.string.query_panel_favourites))
        verify { vm.selectPanel(QueryPanel.FAVOURITES) }
    }

    @Test
    fun historyLoadsAnEarlierQuery() {
        fake.updateActive { it.copy(panel = QueryPanel.HISTORY) }
        showEditor()
        text(str(R.string.query_history_empty)).assertIsDisplayed()
        fake.history.value = listOf(
            QueryHistoryEntity(id = 1, connectionId = 7, sql = "SELECT 1 FROM dual", executedAt = 0, durationMs = 4, rowCount = 1),
        )
        tap("SELECT 1 FROM dual")
        verify { vm.load("SELECT 1 FROM dual", saved = false) }
    }

    @Test
    fun favouritesLoadAndDelete() {
        fake.updateActive { it.copy(panel = QueryPanel.FAVOURITES) }
        showEditor()
        text(str(R.string.query_favourites_empty)).assertIsDisplayed()
        val favourite = SavedQueryEntity(id = 4, connectionId = 7, name = "nyitott rendelések", sql = "SELECT * FROM orders", parameters = "")
        fake.favourites.value = listOf(favourite)
        tap("nyitott rendelések")
        verify { vm.load("SELECT * FROM orders", saved = true) }
        tapDescribed(str(R.string.connection_delete))
        verify { vm.deleteFavourite(favourite) }
    }

    @Test
    fun aScriptsStatementsCanBeChosen() {
        fake.updateActive {
            it.copy(
                statements = listOf(
                    StatementRun(sql = "UPDATE a SET x = 1 WHERE id = 1", updateCount = 1),
                    StatementRun(sql = "SELECT nope", error = "Unknown column"),
                ),
            )
        }
        showEditor()
        tap("2 · " + str(R.string.query_statement_failed))
        verify { vm.selectStatement(1) }
    }

    @Test
    fun anErrorShowsItsDetailOnRequest() {
        fake.updateActive { it.copy(error = "Hozzáférés megtagadva", errorDetail = "SQLSTATE 42000 / 1142") }
        showEditor()
        text("Hozzáférés megtagadva").assertIsDisplayed()
        text("SQLSTATE 42000 / 1142").assertDoesNotExist()
        tap(str(R.string.error_details))
        text("SQLSTATE 42000 / 1142").assertIsDisplayed()
    }

    @Test
    fun aDatabaseSwitchIsReported() {
        fake.updateActive { it.copy(switchedTo = "shop") }
        showEditor()
        text(str(R.string.query_switched_database, "shop")).assertIsDisplayed()
    }

    @Test
    fun filterAndChartToggle() {
        withResult()
        showEditor()
        tapDescribed(str(R.string.filter_show))
        verify { vm.toggleFilterBar() }
        tapDescribed(str(R.string.chart_show))
        verify { vm.toggleChart() }
        // Opened, they say so and offer to close.
        fake.updateActive { it.copy(filterOpen = true, showChart = true) }
        described(str(R.string.filter_hide)).assertExists()
        described(str(R.string.chart_hide)).assertExists()
    }

    @Test
    fun theFilterBarNarrowsTheRows() {
        withResult()
        fake.updateActive { it.copy(filterOpen = true) }
        showEditor()
        compose.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText(str(R.string.filter_search_hint))).performTextInput("Nagy")
        verify { vm.setResultFilter(match { it.search == "Nagy" }) }
        fake.updateActive { it.copy(resultFilter = it.resultFilter.copy(search = "Nagy")) }
        text("Kovács Anna").assertDoesNotExist()
        text("Nagy Péter").assertIsDisplayed()
        text(str(R.string.filter_shown, 1, 3), substring = true).assertIsDisplayed()
    }

    @Test
    fun aColumnHeaderSorts() {
        withResult()
        showEditor()
        compose.onNode(hasClickLabel(str(R.string.grid_sort_none, "ugyfel")), useUnmergedTree = true).performClick()
        verify { vm.sortResult("ugyfel") }
    }

    @Test
    fun snapshotMenuTakesComparesAndDiscards() {
        withResult()
        showEditor()
        tapDescribed(str(R.string.snapshot_menu))
        text(str(R.string.snapshot_compare)).assertIsNotEnabled()
        tap(str(R.string.snapshot_take))
        verify { vm.takeSnapshot() }

        fake.state.value = fake.state.value.copy(snapshots = mapOf(1L to snapshot()))
        text(str(R.string.snapshot_state, "@", 0).substringAfter("@"), substring = true).assertExists()
        tapDescribed(str(R.string.snapshot_menu))
        tap(str(R.string.snapshot_compare))
        verify { vm.compareWithSnapshot() }
        tapDescribed(str(R.string.snapshot_menu))
        text(str(R.string.snapshot_retake)).assertIsEnabled()
        tap(str(R.string.snapshot_discard))
        verify { vm.discardSnapshot() }
    }

    @Test
    fun aSnapshotSaysHowMuchItKept() {
        withResult()
        fake.state.value = fake.state.value.copy(snapshotNotice = SnapshotNotice.Taken(rows = 2000, trimmedFrom = 4000, sourceTruncated = false))
        showEditor()
        text(str(R.string.snapshot_notice_trimmed, 4000, 2000), substring = true).assertIsDisplayed()
        tap(str(R.string.snapshot_close))
        verify { vm.dismissSnapshotNotice() }
    }

    @Test
    fun exportSharesTheChosenFormat() {
        withResult()
        showEditor()
        tapDescribed(str(R.string.export))
        tap("JSON")
        tap(str(R.string.export_share))
        verify { vm.export(ExportFormat.JSON) }
        verify(exactly = 0) { vm.exportFull(any()) }
    }

    @Test
    fun exportOffersTheFullResultWhenTheAppCutIt() {
        withResult()
        every { vm.canExportFull() } returns true
        showEditor()
        tapDescribed(str(R.string.export))
        tap(str(R.string.export_scope_full))
        tap(str(R.string.export_share))
        verify { vm.exportFull(ExportFormat.CSV) }
    }

    @Test
    fun aFullExportCanBeStopped() {
        withResult()
        fake.state.value = fake.state.value.copy(fullExport = FullExportProgress(rows = 1200, bytes = 40_000))
        showEditor()
        text(str(R.string.export_full_title)).assertIsDisplayed()
        tap(str(R.string.cancel))
        verify { vm.cancelFullExport() }
    }

    private fun snapshot() = ResultSnapshot(
        columns = listOf("id", "ugyfel", "osszeg"),
        rows = emptyList(),
        strategy = MatchStrategy.WholeRow,
        takenAt = 0,
        sourceRowCount = 3,
        sourceTruncated = false,
    )
}
