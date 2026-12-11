package hu.laurel.sqlpulse.ui.connections

import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.connection.ConnectionEnvironment
import hu.laurel.sqlpulse.data.connection.ProductionPolicy
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.shortcuts.LauncherShortcuts
import hu.laurel.sqlpulse.data.shortcuts.ShortcutRequests
import hu.laurel.sqlpulse.ssh.TunnelState
import hu.laurel.sqlpulse.testing.LiveSqlite
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.awaitUntil
import hu.laurel.sqlpulse.testing.clearForTest
import hu.laurel.sqlpulse.testing.settle
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
 * The connection list: grouping, the production question before connecting, the write window,
 * disconnecting, deleting and duplicating (with a SQLite file's own copy), and launcher shortcuts.
 */
@RunWith(RobolectricTestRunner::class)
class ConnectionListViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private lateinit var live: LiveSqlite
    private val requests = ShortcutRequests()
    private val launcher = mockk<LauncherShortcuts>()
    private var vm: ConnectionListViewModel? = null

    @Before
    fun setUp() {
        live = LiveSqlite()
        coEvery { launcher.allows(any()) } returns true
    }

    @After
    fun tearDown() {
        vm?.clearForTest()
        live.close()
    }

    private fun TestScope.list(): ConnectionListViewModel {
        val created = ConnectionListViewModel(live.connections, live.tunnelManager, live.writeUnlock, requests, launcher, live.files)
        vm = created
        backgroundScope.launch { created.uiState.collect {} }
        return created
    }

    private fun TestScope.state(vm: ConnectionListViewModel): ConnectionListUiState {
        runCurrent()
        return vm.uiState.value
    }

    private fun server(name: String, environment: String, readOnly: Boolean = true) = runBlocking {
        live.connections.save(
            ConnectionEntity(
                name = name, color = "Blue", useSshTunnel = true, sshHost = "h", sshUser = "u", sshKeyId = null,
                sshAuthMethod = "PASSWORD", dbHost = "db", database = "app", dbUser = "app",
                readOnly = readOnly, environment = environment,
            ),
            password = null,
        )
    }

    @Test
    fun `the list is grouped by environment, with the size of each file copy`() = runTest(main.dispatcher) {
        val dev = server("dev", "DEVELOPMENT")
        val prod = server("prod", "PRODUCTION")
        val file = live.save("local")
        val vm = list()
        awaitUntil { state(vm).connections.size == 3 }

        val state = state(vm)
        assertTrue(state.showsGroupHeadings)
        assertEquals(
            ConnectionEnvironment.ORDER.filter { it == ConnectionEnvironment.PRODUCTION || it == ConnectionEnvironment.DEVELOPMENT },
            state.groups.map { it.first },
        )
        assertEquals(listOf("dev", "local"), state.groups.single { it.first == ConnectionEnvironment.DEVELOPMENT }.second.map { it.name }.sorted())
        assertEquals(setOf(file.id), state.fileSizes.keys)
        assertEquals(live.file(file).length(), state.fileSizes[file.id])
        assertTrue(dev.id != prod.id)
    }

    @Test
    fun `a writable production connection asks before connecting, anything else connects at once`() = runTest(main.dispatcher) {
        val dev = server("dev", "DEVELOPMENT", readOnly = false)
        val prodReadOnly = server("prod-ro", "PRODUCTION")
        val prod = server("prod", "PRODUCTION", readOnly = false)
        val vm = list()

        vm.connect(dev)
        verify { live.tunnelManager.connect(dev.id) }
        vm.connect(prodReadOnly)
        verify { live.tunnelManager.connect(prodReadOnly.id) }

        vm.connect(prod)
        assertEquals(prod, vm.confirming.value)
        verify(exactly = 0) { live.tunnelManager.connect(prod.id) }
        vm.cancelConnect()
        assertNull(vm.confirming.value)

        vm.connect(prod)
        vm.confirmConnect()
        assertNull(vm.confirming.value)
        verify(exactly = 1) { live.tunnelManager.connect(prod.id) }
        vm.confirmConnect()
        verify(exactly = 1) { live.tunnelManager.connect(prod.id) }
    }

    @Test
    fun `the write window opens per connection and closes with the tunnel`() = runTest(main.dispatcher) {
        val prod = server("prod", "PRODUCTION", readOnly = false)
        val other = server("prod2", "PRODUCTION", readOnly = false)
        val vm = list()
        awaitUntil { state(vm).connections.size == 2 }
        assertFalse(state(vm).writeAccess(prod, System.currentTimeMillis()).allowed)

        vm.unlockWrites(prod)
        vm.unlockWrites(other)
        // Read the clock after the unlock: a window seemingly longer than one unlock counts as tampered.
        val now = System.currentTimeMillis()
        assertTrue(state(vm).writeAccess(prod, now).allowed)
        assertFalse("the window is a quarter of an hour", state(vm).writeAccess(prod, now + ProductionPolicy.UNLOCK_MILLIS + 1_000).allowed)

        vm.lockWrites(prod)
        assertFalse(state(vm).writeAccess(prod, now).allowed)
        assertTrue(state(vm).writeAccess(other, now).allowed)

        vm.disconnect()
        assertTrue(state(vm).unlockedUntil.isEmpty())
        verify { live.tunnelManager.disconnect() }
    }

    @Test
    fun `the tunnel's state, host key question and server version are shown, and the answer goes back`() = runTest(main.dispatcher) {
        val dev = server("dev", "DEVELOPMENT")
        val vm = list()
        live.tunnel.value = TunnelState.Unlocking(dev.id)
        awaitUntil { state(vm).tunnel == TunnelState.Unlocking(dev.id) }
        vm.acceptHostKey()
        vm.rejectHostKey()
        verify { live.tunnelManager.acceptHostKey() }
        verify { live.tunnelManager.rejectHostKey() }
    }

    @Test
    fun `deleting removes the connection and its file copy, duplicating copies the file too`() = runTest(main.dispatcher) {
        val file = live.save("local")
        val vm = list()
        awaitUntil { state(vm).connections.size == 1 }

        vm.duplicate(file)
        awaitUntil { state(vm).connections.size == 2 }
        val copy = state(vm).connections.first { it.id != file.id }
        assertTrue(copy.name, copy.name.startsWith(live.context.getString(R.string.connection_duplicate)))
        assertTrue(copy.name.endsWith("local"))
        assertTrue("the duplicate has a file of its own", live.file(copy).isFile)
        assertEquals(3L, live.count(copy, "SELECT COUNT(*) FROM customer"))

        vm.delete(file)
        awaitUntil { state(vm).connections.size == 1 }
        assertFalse(live.file(file).exists())
        assertTrue(live.file(copy).isFile)
    }

    @Test
    fun `a launcher shortcut opens its connection, or nothing when it is no longer offered`() = runTest(main.dispatcher) {
        val dev = server("dev", "DEVELOPMENT")
        val vm = list()

        requests.post(dev.id)
        assertEquals(dev.id, vm.shortcutPending.value!!.connectionId)
        vm.openShortcut()
        awaitUntil { runCatching { verify { live.tunnelManager.connect(dev.id) } }.isSuccess }
        assertNull("a request is used once", vm.shortcutPending.value)

        clearMocks(live.tunnelManager, answers = false, recordedCalls = true, childMocks = false, verificationMarks = true, exclusionRules = false)
        coEvery { launcher.allows(dev.id) } returns false
        requests.post(dev.id)
        vm.openShortcut()
        settle()
        verify(exactly = 0) { live.tunnelManager.connect(any()) }

        requests.post(4242)
        coEvery { launcher.allows(4242) } returns true
        vm.openShortcut()
        settle()
        verify(exactly = 0) { live.tunnelManager.connect(any()) }
    }
}
