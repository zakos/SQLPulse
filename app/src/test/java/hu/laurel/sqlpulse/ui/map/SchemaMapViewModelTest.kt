package hu.laurel.sqlpulse.ui.map

import hu.laurel.sqlpulse.testing.LiveSqlite
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.awaitUntil
import hu.laurel.sqlpulse.testing.clearForTest
import kotlinx.coroutines.test.TestScope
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
 * The schema map of a live SQLite file: declared foreign keys, links guessed from column names
 * when there are none (and hidden on request), selection, views left out, and no session.
 */
@RunWith(RobolectricTestRunner::class)
class SchemaMapViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private lateinit var live: LiveSqlite
    private var vm: SchemaMapViewModel? = null

    @Before
    fun setUp() {
        live = LiveSqlite()
    }

    @After
    fun tearDown() {
        vm?.clearForTest()
        live.close()
    }

    private fun TestScope.map(script: List<String>? = null): SchemaMapViewModel {
        live.connect(if (script == null) live.save() else live.save(script = script))
        val created = SchemaMapViewModel(live.schema, live.sessions).also { vm = it }
        awaitUntil(message = "the map") { !created.uiState.value.loading }
        return created
    }

    @Test
    fun `declared foreign keys are drawn and nothing is guessed`() = runTest(main.dispatcher) {
        val vm = map(LiveSqlite.SHOP + "CREATE VIEW big_orders AS SELECT * FROM orders WHERE total > 50")
        val state = vm.uiState.value
        assertNull(state.error)
        assertEquals("main", state.database)
        assertEquals(1, state.declaredCount)
        assertEquals(0, state.guessedCount)
        assertFalse(state.hasNoDeclaredLinks)
        assertEquals(setOf("customer", "orders", "tag"), state.graph.nodes.map { it.table }.toSet())
        val edge = state.graph.edges.single()
        assertEquals("orders" to "customer", edge.from to edge.to)
        assertFalse(edge.guessed)

        vm.select("orders")
        assertEquals("orders", vm.uiState.value.selected)
        vm.select(null)
        assertNull(vm.uiState.value.selected)
    }

    @Test
    fun `without foreign keys the links are read off the column names and can be hidden`() = runTest(main.dispatcher) {
        val vm = map(
            listOf(
                "CREATE TABLE customer(id INTEGER PRIMARY KEY, name TEXT)",
                "CREATE TABLE orders(id INTEGER PRIMARY KEY, customer_id INTEGER, total REAL)",
            ),
        )
        val state = vm.uiState.value
        assertTrue(state.hasNoDeclaredLinks)
        assertEquals(1, state.guessedCount)
        assertTrue(state.graph.edges.single().guessed)

        vm.setShowGuesses(false)
        assertFalse(vm.uiState.value.graph.hasLinks)
        assertEquals(2, vm.uiState.value.graph.nodes.size)
        vm.setShowGuesses(true)
        assertTrue(vm.uiState.value.graph.hasLinks)
    }

    @Test
    fun `without a session there is no map`() = runTest(main.dispatcher) {
        val created = SchemaMapViewModel(live.schema, live.sessions).also { vm = it }
        assertFalse(created.uiState.value.loading)
        assertNull(created.uiState.value.database)
        assertTrue(created.uiState.value.graph.isEmpty)
    }
}
