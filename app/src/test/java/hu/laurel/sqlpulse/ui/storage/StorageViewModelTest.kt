package hu.laurel.sqlpulse.ui.storage

import hu.laurel.sqlpulse.data.schema.StorageRepository
import hu.laurel.sqlpulse.data.schema.StorageSort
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

/** The storage page of a live SQLite file: sizes on connect, the sort, refresh, and disconnecting. */
@RunWith(RobolectricTestRunner::class)
class StorageViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private lateinit var live: LiveSqlite
    private var vm: StorageViewModel? = null

    private val script = LiveSqlite.SHOP + listOf(
        "CREATE TABLE big(id INTEGER PRIMARY KEY, v TEXT)",
        "WITH RECURSIVE n(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM n WHERE x < 2000) " +
            "INSERT INTO big SELECT x, printf('%0100d', x) FROM n",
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

    private fun TestScope.storage(): StorageViewModel {
        val connection = live.save(script = script)
        live.connect(connection)
        val created = StorageViewModel(live.context, StorageRepository(live.sessions), live.sessions).also { vm = it }
        awaitUntil(message = "the sizes") { created.uiState.value.snapshot != null && !created.uiState.value.loading }
        return created
    }

    @Test
    fun `connecting loads every table's size, biggest first`() = runTest(main.dispatcher) {
        val vm = storage()
        val state = vm.uiState.value
        assertTrue(state.connected)
        assertEquals("main", state.database)
        assertNull(state.error)
        assertEquals(setOf("big", "customer", "orders", "tag"), state.tables.map { it.name }.toSet())
        assertEquals("big", state.tables.first().name)
        assertTrue(state.totals!!.let { it.dataBytes + it.indexBytes } > 0)
    }

    @Test
    fun `the sort reorders what was loaded without asking again`() = runTest(main.dispatcher) {
        val vm = storage()
        val loaded = vm.uiState.value.snapshot
        vm.setSort(StorageSort.NAME)
        assertEquals(listOf("big", "customer", "orders", "tag"), vm.uiState.value.tables.map { it.name })
        assertTrue(loaded === vm.uiState.value.snapshot)
    }

    @Test
    fun `refresh picks up a new table, and disconnecting clears the page`() = runTest(main.dispatcher) {
        val vm = storage()
        live.execute(live.sessions.currentConnection()!!, "CREATE TABLE extra(id INTEGER PRIMARY KEY)")
        vm.refresh()
        runCurrent()
        awaitUntil { vm.uiState.value.tables.any { it.name == "extra" } && !vm.uiState.value.loading }

        live.disconnect()
        awaitUntil { !vm.uiState.value.connected }
        assertNull(vm.uiState.value.snapshot)
        assertFalse(vm.uiState.value.loading)
    }
}
