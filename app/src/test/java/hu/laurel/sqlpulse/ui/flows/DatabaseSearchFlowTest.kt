package hu.laurel.sqlpulse.ui.flows

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.search.SearchMode
import hu.laurel.sqlpulse.data.search.SearchRow
import hu.laurel.sqlpulse.ui.search.DatabaseSearchController
import hu.laurel.sqlpulse.ui.search.DatabaseSearchScreenContent
import hu.laurel.sqlpulse.ui.search.DatabaseSearchUiState
import hu.laurel.sqlpulse.ui.search.SkippedTable
import hu.laurel.sqlpulse.ui.search.TableHits
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Test

class DatabaseSearchFlowTest : FlowTest() {

    private val state = MutableStateFlow(DatabaseSearchUiState(connected = true, database = "billing"))
    private val controller = mockk<DatabaseSearchController>(relaxed = true) {
        every { uiState } returns state
    }
    private var backs = 0
    private val tables = mutableListOf<String>()
    private val rows = mutableListOf<Pair<String, SearchRow>>()

    private fun showSearch() = show {
        DatabaseSearchScreenContent(
            onBack = { backs++ },
            onOpenTable = { db, table -> tables += "$db.$table" },
            viewModel = controller,
            onOpenRow = { table, row -> rows += table to row },
        )
    }

    private fun chip(text: String) = compose.onNode(hasText(text) and isSelectable())

    @Test
    fun typingSetsTheTermAndStartWaitsForOne() {
        showSearch()

        text(str(R.string.dbsearch_start)).assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("Kovács")
        verify { controller.setTerm("Kovács") }

        state.update { it.copy(term = "Kovács") }
        tap(str(R.string.dbsearch_start))
        verify { controller.start() }
    }

    @Test
    fun theKeyboardSearchKeyStartsToo() {
        state.update { it.copy(term = "Kovács") }
        showSearch()

        compose.onNode(hasSetTextAction()).performImeAction()
        verify { controller.start() }
    }

    @Test
    fun theTermIsClearedWithItsCross() {
        state.update { it.copy(term = "Kovács") }
        showSearch()

        tapDescribed(str(R.string.dbsearch_clear))
        verify { controller.setTerm("") }
    }

    @Test
    fun theChipsSetModeLimitAndSize() {
        showSearch()

        chip(str(R.string.dbsearch_mode_exact)).performClick()
        chip(plural(R.plurals.dbsearch_tables_limit, 50, 50)).performClick()
        chip(str(R.string.dbsearch_skip_large)).performScrollTo().performClick()

        verify { controller.setMode(SearchMode.EXACT) }
        verify { controller.setTableLimit(50) }
        verify { controller.setSkipLargeTables(true) }
    }

    @Test
    fun aRunningSearchLocksTheControlsAndCanBeStopped() {
        state.update { it.copy(term = "Kovács", running = true, searched = true, tablesDone = 3, tablesTotal = 12, currentTable = "invoices") }
        showSearch()

        compose.onAllNodes(hasContentDescription(str(R.string.dbsearch_clear))).assertCountEquals(0)
        chip(str(R.string.dbsearch_mode_exact)).assertIsNotEnabled()
        text(str(R.string.dbsearch_reading, "invoices")).assertIsDisplayed()
        text(str(R.string.dbsearch_progress, 3, 12)).assertIsDisplayed()
        tap(str(R.string.dbsearch_stop))
        verify { controller.cancel() }
        compose.onAllNodes(hasText(str(R.string.dbsearch_start))).assertCountEquals(0)
    }

    @Test
    fun aHitOpensItsTableOrItsRow() {
        val hit = SearchRow(key = listOf("id" to "20417"), cells = listOf("ugyfel" to "Kovács Anna"))
        state.update {
            it.copy(term = "Kovács", searched = true, results = listOf(TableHits("invoices", listOf(hit), capped = false)))
        }
        showSearch()

        text(str(R.string.dbsearch_summary, 1, 1)).assertIsDisplayed()
        tap("invoices")
        tap("id = 20417")

        assertEquals(listOf("billing.invoices"), tables)
        assertEquals(listOf("invoices" to hit), rows)
    }

    @Test
    fun nothingFoundOffersTheLooserMode() {
        state.update {
            it.copy(term = "Kovacs", mode = SearchMode.EXACT, searched = true, skipped = listOf(SkippedTable("audit_log", "Access denied\nmore")))
        }
        showSearch()

        text(str(R.string.dbsearch_none_body)).assertIsDisplayed()
        // The empty state's button, not the chip of the same name.
        compose.onNode(hasText(str(R.string.dbsearch_mode_contains)) and !isSelectable()).performClick()
        verify { controller.setMode(SearchMode.CONTAINS) }
        text("audit_log — Access denied").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun productionSaysWhatTheSearchCosts() {
        state.update { it.copy(production = true) }
        showSearch()

        text(str(R.string.dbsearch_production_warning)).assertIsDisplayed()
    }

    @Test
    fun withoutASessionTheScreenOffersTheWayBack() {
        state.value = DatabaseSearchUiState()
        showSearch()

        text(str(R.string.dbsearch_no_session_title)).assertIsDisplayed()
        tap(str(R.string.cancel))
        assertEquals(1, backs)
    }
}
