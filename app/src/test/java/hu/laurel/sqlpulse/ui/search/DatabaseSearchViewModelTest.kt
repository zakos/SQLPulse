package hu.laurel.sqlpulse.ui.search

import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.search.DatabaseSearchRepository
import hu.laurel.sqlpulse.data.search.SearchMode
import hu.laurel.sqlpulse.data.sql.ColumnFilter
import hu.laurel.sqlpulse.testing.LiveSqlite
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.awaitUntil
import hu.laurel.sqlpulse.testing.clearForTest
import hu.laurel.sqlpulse.ui.handoff.TableFilterHandoff
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Searching the whole database of a live SQLite file: hits per table, exact versus contains, the
 * production defaults, the table limit, cancelling, the lost session, and a hit handed on to the
 * table screen as a filter that opens on that row.
 */
@RunWith(RobolectricTestRunner::class)
class DatabaseSearchViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private lateinit var live: LiveSqlite
    private val filters = TableFilterHandoff()
    private val created = mutableListOf<DatabaseSearchViewModel>()

    @Before
    fun setUp() {
        live = LiveSqlite()
    }

    @After
    fun tearDown() {
        created.forEach { it.clearForTest() }
        live.close()
    }

    private fun TestScope.search(environment: String = "DEVELOPMENT"): DatabaseSearchViewModel {
        live.connect(live.save(environment = environment))
        return DatabaseSearchViewModel(
            live.context, live.schema, DatabaseSearchRepository(live.sessions), live.sessions, filters,
        ).also(created::add)
    }

    private fun TestScope.runSearch(vm: DatabaseSearchViewModel, term: String, mode: SearchMode = SearchMode.CONTAINS): DatabaseSearchUiState {
        vm.setTerm(term)
        vm.setMode(mode)
        vm.start()
        runCurrent()
        awaitUntil(message = "the search to finish") { !vm.uiState.value.running }
        return vm.uiState.value
    }

    @Test
    fun `a term is found in every table that holds it, with the row's key`() = runTest(main.dispatcher) {
        val vm = search()
        val idle = vm.uiState.value
        assertTrue(idle.connected)
        assertEquals("main", idle.database)
        assertFalse(idle.production)
        assertEquals(0, idle.tableLimit)
        assertFalse("nothing to look for yet", idle.canStart)

        val state = runSearch(vm, "Budapest")
        assertTrue(state.searched)
        assertNull(state.error)
        assertEquals(listOf("customer"), state.results.map { it.table })
        assertEquals(2, state.matchCount)
        assertEquals(listOf(listOf("id" to "1"), listOf("id" to "3")), state.results.single().rows.map { it.key })
        assertEquals(state.tablesTotal, state.tablesDone)
        assertEquals(3, state.tablesTotal)
        assertNull(state.currentTable)
    }

    @Test
    fun `exact needs the whole value, contains finds a part of it`() = runTest(main.dispatcher) {
        val vm = search()
        assertEquals(2, runSearch(vm, "uda").matchCount)
        val exact = runSearch(vm, "uda", SearchMode.EXACT)
        assertTrue(exact.searched)
        assertEquals(0, exact.matchCount)
        assertEquals(1, runSearch(vm, "red", SearchMode.EXACT).matchCount)
    }

    @Test
    fun `a blank term does not start`() = runTest(main.dispatcher) {
        val vm = search()
        vm.setTerm("   ")
        vm.start()
        runCurrent()
        assertFalse(vm.uiState.value.searched)
    }

    @Test
    fun `production starts with fewer rows per table, a table limit and large tables skipped`() = runTest(main.dispatcher) {
        val vm = search(environment = "PRODUCTION")
        val state = vm.uiState.value
        assertTrue(state.production)
        assertEquals(DatabaseSearchViewModel.PRODUCTION_TABLE_LIMIT, state.tableLimit)
        assertTrue(state.skipLargeTables)
        assertEquals(DatabaseSearchViewModel.PRODUCTION_ROWS_PER_TABLE, state.rowsPerTable)
    }

    @Test
    fun `the table limit leaves the rest unsearched and says how many`() = runTest(main.dispatcher) {
        val vm = search()
        vm.setTableLimit(1)
        vm.setSkipLargeTables(true)
        val state = runSearch(vm, "e")
        assertEquals(1, state.tablesTotal)
        assertEquals(1, state.tablesDone)
        assertEquals(2, state.notSearched)
    }

    @Test
    fun `cancel stops the search without an error`() = runTest(main.dispatcher) {
        val vm = search()
        vm.setTerm("a")
        vm.start()
        // On the device the search starts at once (Main.immediate); here it is let run to its first read.
        runCurrent()
        assertTrue(vm.uiState.value.running)
        vm.cancel()
        awaitUntil { !vm.uiState.value.running }
        assertNull(vm.uiState.value.error)
        assertTrue(vm.uiState.value.skipped.isEmpty())
    }

    @Test
    fun `a session that went away is said plainly`() = runTest(main.dispatcher) {
        val vm = search()
        live.disconnect()
        val state = runSearch(vm, "Anna")
        assertEquals(live.context.getString(R.string.dbsearch_no_session), state.error)
        assertTrue(state.results.isEmpty())
    }

    @Test
    fun `a hit is handed to its table as a filter on the row's key`() = runTest(main.dispatcher) {
        val vm = search()
        val state = runSearch(vm, "big")
        val hits = state.results.single()
        assertEquals("orders", hits.table)

        vm.offerRowFilter(hits.table, hits.rows.single())
        assertNull("only the table that was tapped gets it", filters.take("main", "customer"))
        assertEquals(ColumnFilter(column = "id", contains = "12", exact = true), filters.take("main", "orders"))
        assertNull("taken once", filters.take("main", "orders"))
    }

    @Test
    fun `a hit in a table without a key filters on the cell that matched`() = runTest(main.dispatcher) {
        val vm = search()
        val state = runSearch(vm, "blu")
        val hits = state.results.single()
        assertEquals("tag", hits.table)
        vm.offerRowFilter(hits.table, hits.rows.single())
        assertEquals(ColumnFilter(column = "label", contains = "blue", exact = true), filters.take("main", "tag"))
    }
}
