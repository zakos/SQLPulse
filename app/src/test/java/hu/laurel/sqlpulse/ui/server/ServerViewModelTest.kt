package hu.laurel.sqlpulse.ui.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.schema.ReplicationReport
import hu.laurel.sqlpulse.data.schema.ServerFact
import hu.laurel.sqlpulse.data.schema.ServerRepository
import hu.laurel.sqlpulse.data.schema.SlowSort
import hu.laurel.sqlpulse.data.schema.SlowStatementsReport
import hu.laurel.sqlpulse.data.sql.CellType
import hu.laurel.sqlpulse.data.sql.CellValue
import hu.laurel.sqlpulse.data.sql.ColumnMeta
import hu.laurel.sqlpulse.data.sql.ResultTable
import hu.laurel.sqlpulse.data.sql.SqlSessionManager
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.data.sql.dialect.KillAction
import hu.laurel.sqlpulse.data.sql.dialect.MissingPrivilegeException
import hu.laurel.sqlpulse.data.sql.dialect.OwnSessionException
import hu.laurel.sqlpulse.data.sql.dialect.ServerCapabilities
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.clearForTest
import hu.laurel.sqlpulse.ui.handoff.EditorHandoff
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.sql.SQLException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The Server screen against a scripted server: which panel loads when, killing and terminating
 * (including the statement that has already finished and the app's own session), the missing
 * permission shown by name, grants, the slow-statement order and idle sessions, and the hand-off
 * of a statement to the editor.
 *
 * SQLite has no server, so the repository is a mock; the engine catalogs behind it have their own
 * integration tests against real servers.
 */
@RunWith(RobolectricTestRunner::class)
class ServerViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val session = MutableStateFlow<SqlSessionState>(SqlSessionState.Closed)
    private val sessions = mockk<SqlSessionManager> { every { state } returns session }
    private val server = mockk<ServerRepository>()
    private val handoff = EditorHandoff()
    private var vm: ServerViewModel? = null

    private val connection = ConnectionEntity(
        id = 7, name = "db", color = "Blue", useSshTunnel = false, sshHost = "", sshUser = "",
        sshKeyId = null, dbHost = "db", database = "app", dbUser = "app",
    )

    private fun table(vararg ids: Long) = ResultTable(
        columns = listOf(ColumnMeta("Id", CellType.NUMBER, "BIGINT", null)),
        rows = ids.map { listOf(CellValue.Text(it.toString())) },
    )

    init {
        every { server.capabilities } returns ServerCapabilities.MYSQL
        coEvery { server.overview() } returns listOf(ServerFact("Version", "8.0"))
        coEvery { server.processList(any()) } returns table(1, 2)
        coEvery { server.transactions() } returns table(3)
        coEvery { server.lockWaits() } returns table()
        coEvery { server.replication() } returns ReplicationReport.NotReplica
        coEvery { server.slowStatements(any()) } answers { SlowStatementsReport.Rows(emptyList(), firstArg()) }
        coEvery { server.users() } returns table(4)
    }

    @After
    fun tearDown() {
        vm?.clearForTest()
    }

    private fun newViewModel() = ServerViewModel(context, server, sessions, handoff).also { vm = it }

    @Test
    fun `connecting loads the process list and the overview, and disconnecting empties the panels`() = runTest(main.dispatcher) {
        val vm = newViewModel()
        runCurrent()
        assertFalse(vm.uiState.value.connected)
        coVerify(exactly = 0) { server.processList(any()) }

        session.value = SqlSessionState.Ready(connection, "8.0")
        runCurrent()
        val state = vm.uiState.value
        assertTrue(state.connected)
        assertEquals(2, state.table?.rowCount)
        assertEquals(listOf(ServerFact("Version", "8.0")), state.facts)
        assertFalse(state.loading)

        session.value = SqlSessionState.Closed
        runCurrent()
        assertFalse(vm.uiState.value.connected)
        assertNull(vm.uiState.value.processes)
        assertFalse(vm.uiState.value.panelLoaded)
    }

    @Test
    fun `a panel is fetched the first time it is shown and only refreshed on request after that`() = runTest(main.dispatcher) {
        val vm = newViewModel()
        session.value = SqlSessionState.Ready(connection, "8.0")
        runCurrent()

        vm.selectPanel(ServerPanel.TRANSACTIONS)
        runCurrent()
        assertEquals(1, vm.uiState.value.table?.rowCount)
        vm.selectPanel(ServerPanel.QUERIES)
        vm.selectPanel(ServerPanel.TRANSACTIONS)
        runCurrent()
        coVerify(exactly = 1) { server.transactions() }

        vm.refresh()
        runCurrent()
        coVerify(exactly = 2) { server.transactions() }
        coVerify(exactly = 1) { server.processList(any()) }

        vm.selectPanel(ServerPanel.REPLICATION)
        runCurrent()
        assertEquals(ReplicationReport.NotReplica, vm.uiState.value.replication)
        assertTrue(vm.uiState.value.panelLoaded)
        vm.setReplicationRaw(true)
        assertTrue(vm.uiState.value.replicationRaw)

        vm.selectPanel(ServerPanel.USERS)
        runCurrent()
        assertEquals(1, vm.uiState.value.users?.rowCount)
    }

    @Test
    fun `a broken overview still shows the list`() = runTest(main.dispatcher) {
        coEvery { server.overview() } throws SQLException("Access denied", "42000", 1227)
        val vm = newViewModel()
        session.value = SqlSessionState.Ready(connection, "8.0")
        runCurrent()
        assertEquals(2, vm.uiState.value.processes?.rowCount)
        assertTrue(vm.uiState.value.facts.isEmpty())
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `a missing permission is named instead of an error, and a server refusal is explained`() = runTest(main.dispatcher) {
        coEvery { server.lockWaits() } throws MissingPrivilegeException("VIEW SERVER STATE")
        coEvery { server.transactions() } throws SQLException("Access denied; you need the PROCESS privilege", "42000", 1227)
        val vm = newViewModel()
        session.value = SqlSessionState.Ready(connection, "8.0")
        runCurrent()

        vm.selectPanel(ServerPanel.LOCKS)
        runCurrent()
        assertEquals("VIEW SERVER STATE", vm.uiState.value.missingPrivilege)
        assertNull(vm.uiState.value.error)
        assertFalse(vm.uiState.value.loading)

        vm.selectPanel(ServerPanel.TRANSACTIONS)
        runCurrent()
        assertNull("a new load clears the old permission note", vm.uiState.value.missingPrivilege)
        assertNotNull(vm.uiState.value.error)
        vm.dismissError()
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `kill uses the engine's gentle action, terminate ends the session, and the list reloads`() = runTest(main.dispatcher) {
        coEvery { server.stop(any(), any()) } returns true
        val vm = newViewModel()
        session.value = SqlSessionState.Ready(connection, "8.0")
        runCurrent()

        vm.kill(2)
        runCurrent()
        coVerify { server.stop(2, KillAction.CANCEL) }
        coVerify(exactly = 2) { server.processList(any()) }
        assertNull(vm.uiState.value.error)

        vm.terminate(1)
        runCurrent()
        coVerify { server.stop(1, KillAction.TERMINATE) }

        // An engine that can only end whole sessions (SQL Server) does that on "Kill".
        every { server.capabilities } returns ServerCapabilities(killActions = setOf(KillAction.TERMINATE))
        session.value = SqlSessionState.Closed
        runCurrent()
        session.value = SqlSessionState.Ready(connection, "16")
        runCurrent()
        vm.kill(5)
        runCurrent()
        coVerify { server.stop(5, KillAction.TERMINATE) }
    }

    @Test
    fun `a session that has already finished is reported, and the fresh list keeps that message`() = runTest(main.dispatcher) {
        coEvery { server.stop(any(), any()) } returns false
        val vm = newViewModel()
        session.value = SqlSessionState.Ready(connection, "8.0")
        runCurrent()

        vm.kill(42)
        runCurrent()
        assertEquals(context.getString(R.string.server_kill_gone, 42L), vm.uiState.value.error)
        coVerify(exactly = 2) { server.processList(any()) }
    }

    @Test
    fun `killing the app's own session or without the permission says why`() = runTest(main.dispatcher) {
        coEvery { server.stop(9, any()) } throws OwnSessionException(9)
        coEvery { server.stop(10, any()) } throws MissingPrivilegeException("PROCESS")
        val vm = newViewModel()
        session.value = SqlSessionState.Ready(connection, "8.0")
        runCurrent()

        vm.kill(9)
        runCurrent()
        assertEquals(context.getString(R.string.server_kill_own), vm.uiState.value.error)
        vm.kill(10)
        runCurrent()
        assertEquals(context.getString(R.string.server_needs_privilege, "PROCESS"), vm.uiState.value.error)
    }

    @Test
    fun `a new slow order asks the server again, the same order does not`() = runTest(main.dispatcher) {
        val vm = newViewModel()
        session.value = SqlSessionState.Ready(connection, "8.0")
        runCurrent()
        vm.selectPanel(ServerPanel.SLOW)
        runCurrent()
        assertEquals(SlowStatementsReport.Rows(emptyList(), SlowSort.TOTAL), vm.uiState.value.slow)

        vm.setSlowSort(SlowSort.TOTAL)
        vm.setSlowSort(SlowSort.COUNT)
        runCurrent()
        coVerify(exactly = 1) { server.slowStatements(SlowSort.TOTAL) }
        coVerify(exactly = 1) { server.slowStatements(SlowSort.COUNT) }
        assertEquals(SlowStatementsReport.Rows(emptyList(), SlowSort.COUNT), vm.uiState.value.slow)
    }

    @Test
    fun `idle sessions are asked for only when the switch changes`() = runTest(main.dispatcher) {
        every { server.capabilities } returns ServerCapabilities(idleFilter = true)
        val vm = newViewModel()
        session.value = SqlSessionState.Ready(connection, "16")
        runCurrent()
        assertTrue(vm.uiState.value.capabilities.idleFilter)

        vm.setShowIdle(false)
        vm.setShowIdle(true)
        runCurrent()
        coVerify(exactly = 1) { server.processList(false) }
        coVerify(exactly = 1) { server.processList(true) }
    }

    @Test
    fun `grants are shown for one account and dismissed, a refusal becomes an error`() = runTest(main.dispatcher) {
        coEvery { server.grants("'app'@'%'") } returns listOf("GRANT SELECT ON *.* TO 'app'@'%'")
        coEvery { server.grants("'root'@'%'") } throws SQLException("denied", "42000", 1044)
        val vm = newViewModel()
        session.value = SqlSessionState.Ready(connection, "8.0")
        runCurrent()

        vm.showGrants("'app'@'%'")
        runCurrent()
        assertEquals(AccountGrants("'app'@'%'", listOf("GRANT SELECT ON *.* TO 'app'@'%'")), vm.uiState.value.grants)
        vm.dismissGrants()
        assertNull(vm.uiState.value.grants)

        vm.showGrants("'root'@'%'")
        runCurrent()
        assertNull(vm.uiState.value.grants)
        assertNotNull(vm.uiState.value.error)
    }

    @Test
    fun `a statement is handed to the editor, never run here`() = runTest(main.dispatcher) {
        val vm = newViewModel()
        vm.openInEditor("SELECT * FROM big WHERE id = :p1")
        assertEquals("SELECT * FROM big WHERE id = :p1", handoff.take())
        coVerify(exactly = 0) { server.processList(any()) }
    }
}
