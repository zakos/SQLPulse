package hu.laurel.sqlpulse.ui.schema

import hu.laurel.sqlpulse.data.schema.ObjectKind
import hu.laurel.sqlpulse.data.schema.RoutineKind
import hu.laurel.sqlpulse.data.schema.SchemaRoutine
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.testing.LiveSqlite
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.awaitUntil
import hu.laurel.sqlpulse.testing.clearForTest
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
 * The schema browser on a live SQLite file: what it lists, filters and refreshes, and what it
 * falls back to — the offline cache — when the session is lost rather than closed.
 */
@RunWith(RobolectricTestRunner::class)
class SchemaBrowserViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private lateinit var live: LiveSqlite
    private var vm: SchemaBrowserViewModel? = null

    private val script = LiveSqlite.SHOP + listOf(
        "CREATE VIEW big_orders AS SELECT * FROM orders WHERE total > 50",
        "CREATE TRIGGER orders_note AFTER INSERT ON orders BEGIN UPDATE orders SET note = 'new' WHERE id = NEW.id AND note IS NULL; END",
    )

    @Before
    fun setUp() {
        live = LiveSqlite()
    }

    @After
    fun tearDown() {
        vm?.clearForTest()
        live.close()
    }

    private fun TestScope.browser(): SchemaBrowserViewModel {
        val created = SchemaBrowserViewModel(live.context, live.schema, live.schemaCache, live.sessions)
        vm = created
        return created
    }

    private fun TestScope.state(vm: SchemaBrowserViewModel): SchemaBrowserUiState {
        runCurrent()
        return vm.uiState.value
    }

    private fun TestScope.awaitTables(vm: SchemaBrowserViewModel) =
        awaitUntil(message = "the tables") { state(vm).tables.isNotEmpty() && !state(vm).loading }

    @Test
    fun `a live session lists its databases and tables, starting on the connection's own`() = runTest(main.dispatcher) {
        live.connect(live.save(script = script))
        val vm = browser()
        awaitTables(vm)
        val state = state(vm)
        assertEquals(listOf("main"), state.databases)
        assertEquals("main", state.selectedDatabase)
        assertFalse("read off the server", state.cached)
        assertTrue(state.session is SqlSessionState.Ready)
        assertEquals(listOf("customer", "orders", "tag"), state.visibleTables.map { it.name })
        assertFalse(state.isEmpty)
    }

    @Test
    fun `views, triggers and the name filter each narrow what is shown`() = runTest(main.dispatcher) {
        live.connect(live.save(script = script))
        val vm = browser()
        awaitTables(vm)

        vm.selectObjectKind(ObjectKind.VIEWS)
        assertEquals(listOf("big_orders"), state(vm).visibleTables.map { it.name })

        vm.selectObjectKind(ObjectKind.TRIGGERS)
        awaitUntil { state(vm).triggers.isNotEmpty() }
        assertEquals("orders_note", state(vm).visibleTriggers.single().name)

        vm.selectObjectKind(ObjectKind.TABLES)
        vm.setFilter("OR")
        assertEquals(listOf("orders"), state(vm).visibleTables.map { it.name })
        vm.setFilter("nothing like it")
        assertTrue(state(vm).isEmpty)
    }

    @Test
    fun `refresh goes back to the server for what changed`() = runTest(main.dispatcher) {
        val connection = live.connect(live.save(script = script))
        val vm = browser()
        awaitTables(vm)
        live.execute(connection, "CREATE TABLE invoice(id INTEGER PRIMARY KEY)")

        vm.refresh()
        awaitUntil { state(vm).tables.any { it.name == "invoice" } && !state(vm).loading }
        assertFalse(state(vm).cached)
    }

    @Test
    fun `picking a database moves the session with it`() = runTest(main.dispatcher) {
        live.connect(live.save(script = script))
        val vm = browser()
        awaitTables(vm)
        vm.selectDatabase("main")
        assertEquals("main", live.sessions.database.value)
        awaitTables(vm)
    }

    @Test
    fun `a lost session is browsed from the cache, marked as such`() = runTest(main.dispatcher) {
        val connection = live.connect(live.save(script = script))
        val vm = browser()
        awaitTables(vm)

        live.lose(connection)
        awaitUntil(message = "the cached lists") { state(vm).session is SqlSessionState.Lost && state(vm).cached && !state(vm).loading }
        assertEquals(listOf("main"), state(vm).databases)
        assertEquals(listOf("customer", "orders", "tag"), state(vm).visibleTables.map { it.name })
        assertNull(state(vm).error)
    }

    @Test
    fun `disconnecting clears the lists`() = runTest(main.dispatcher) {
        live.connect(live.save(script = script))
        val vm = browser()
        awaitTables(vm)

        live.disconnect()
        awaitUntil { state(vm).session == SqlSessionState.Closed }
        val state = state(vm)
        assertTrue(state.databases.isEmpty())
        assertTrue(state.tables.isEmpty())
        assertNull(state.selectedDatabase)
        assertFalse(state.cached)
    }

    @Test
    fun `a routine the engine cannot show is an error, not a crash`() = runTest(main.dispatcher) {
        live.connect(live.save(script = script))
        val vm = browser()
        awaitTables(vm)
        vm.showRoutine(SchemaRoutine(name = "nope", kind = RoutineKind.PROCEDURE, returns = null, comment = null))
        awaitUntil { state(vm).error != null || state(vm).routineDefinition != null }
        vm.dismissRoutine()
        assertNull(state(vm).routineDefinition)
    }
}
