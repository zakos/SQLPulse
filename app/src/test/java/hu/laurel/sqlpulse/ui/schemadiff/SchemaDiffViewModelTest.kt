package hu.laurel.sqlpulse.ui.schemadiff

import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.schema.DiffStatus
import hu.laurel.sqlpulse.data.schema.SchemaDiffOptions
import hu.laurel.sqlpulse.data.schema.SchemaDiffRepository
import hu.laurel.sqlpulse.testing.LiveSqlite
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.awaitUntil
import hu.laurel.sqlpulse.testing.clearForTest
import hu.laurel.sqlpulse.testing.settle
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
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
 * Comparing two SQLite files the way the app must — one live session at a time: the default pair
 * (the open connection against the other side of the production line), refreshing each side
 * while it is the open one, the difference that follows, swapping, options, and the refusal to
 * compare two engines.
 */
@RunWith(RobolectricTestRunner::class)
class SchemaDiffViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private lateinit var live: LiveSqlite
    private var vm: SchemaDiffViewModel? = null

    private val production = LiveSqlite.SHOP + listOf(
        "CREATE TABLE extra(id INTEGER PRIMARY KEY)",
        "ALTER TABLE customer ADD COLUMN email TEXT",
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

    private fun TestScope.diff(): SchemaDiffViewModel {
        val created = SchemaDiffViewModel(
            live.connections,
            SchemaDiffRepository(live.db.schemaCache(), live.schemaCache, live.sessions),
        ).also { vm = it }
        settle(100)
        return created
    }

    private fun TestScope.refreshed(vm: SchemaDiffViewModel, side: DiffSide) {
        awaitUntil(message = "$side to know its database") { vm.uiState.value.side(side).database != null && !vm.uiState.value.side(side).loading }
        vm.refresh(side)
        awaitUntil(message = "$side refreshed") {
            vm.uiState.value.side(side).let { it.progress == null && it.capture?.tablesCapturedAt != null }
        }
    }

    @Test
    fun `the open connection is compared with the other side of the production line, a side at a time`() = runTest(main.dispatcher) {
        val dev = live.save("dev")
        live.save("scratch")
        val prod = live.save("prod", environment = "PRODUCTION", script = production)
        live.connect(dev)
        val vm = diff()
        awaitUntil { vm.uiState.value.a.connectionId == dev.id && vm.uiState.value.b.connectionId == prod.id }
        assertTrue(vm.uiState.value.isLive(DiffSide.A))
        assertFalse(vm.uiState.value.isLive(DiffSide.B))

        refreshed(vm, DiffSide.A)
        assertNull("B was never read, so there is nothing to compare yet", vm.uiState.value.result)
        vm.refresh(DiffSide.B)
        settle(100)
        assertNull("only the open connection can be refreshed", vm.uiState.value.b.progress)

        live.disconnect()
        live.connect(prod)
        awaitUntil { vm.uiState.value.liveConnectionId == prod.id }
        vm.selectConnection(DiffSide.B, prod.id)
        refreshed(vm, DiffSide.B)
        awaitUntil(message = "the difference") { vm.uiState.value.result != null }

        val result = vm.uiState.value.result!!
        val byName = result.tables.associateBy { it.name }
        assertEquals(DiffStatus.ONLY_B, byName.getValue("extra").status)
        assertEquals(DiffStatus.CHANGED, byName.getValue("customer").status)
        assertEquals(listOf("email"), byName.getValue("customer").columns.map { it.name })
        assertEquals(2, result.identicalCount)

        vm.swap()
        awaitUntil { vm.uiState.value.result?.tables?.any { it.name == "extra" && it.status == DiffStatus.ONLY_A } == true }
        assertEquals(prod.id, vm.uiState.value.a.connectionId)

        vm.setOptions(SchemaDiffOptions(ignoreIdentifierCase = true))
        awaitUntil { vm.uiState.value.options.ignoreIdentifierCase && vm.uiState.value.result != null }
    }

    @Test
    fun `the cached side is still compared after its session has closed`() = runTest(main.dispatcher) {
        val dev = live.save("dev")
        val prod = live.save("prod", environment = "PRODUCTION", script = production)
        live.connect(prod)
        diff().let { first ->
            awaitUntil { first.uiState.value.a.connectionId == prod.id }
            refreshed(first, DiffSide.A)
            first.clearForTest()
        }
        live.disconnect()
        live.connect(dev)

        val vm = diff()
        awaitUntil { vm.uiState.value.a.connectionId == dev.id && vm.uiState.value.b.connectionId == prod.id }
        refreshed(vm, DiffSide.A)
        awaitUntil(message = "B from the cache") { vm.uiState.value.b.database == "main" && vm.uiState.value.result != null }
        assertEquals(DiffStatus.ONLY_B, vm.uiState.value.result!!.tables.single { it.name == "extra" }.status)
    }

    @Test
    fun `two engines are not compared`() = runTest(main.dispatcher) {
        val file = live.save("dev")
        val server = runBlocking {
            live.connections.save(
                ConnectionEntity(
                    name = "mysql", color = "Blue", useSshTunnel = false, sshHost = "", sshUser = "", sshKeyId = null,
                    dbHost = "db", database = "main", dbUser = "app", environment = "TEST",
                ),
                password = null,
            )
        }
        live.connect(file)
        val vm = diff()
        awaitUntil { vm.uiState.value.a.connectionId == file.id }
        assertNull("a different engine is never offered as the default partner", vm.uiState.value.b.connectionId)

        vm.selectConnection(DiffSide.B, server.id)
        refreshed(vm, DiffSide.A)
        settle(100)
        assertTrue(vm.uiState.value.enginesDiffer)
        assertNull(vm.uiState.value.result)
        assertNotNull(vm.uiState.value.a.capture)
    }
}
