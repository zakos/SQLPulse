package hu.laurel.sqlpulse.ui.flows

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.performClick
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.sql.CellType
import hu.laurel.sqlpulse.data.sql.CellValue
import hu.laurel.sqlpulse.data.sql.ColumnMeta
import hu.laurel.sqlpulse.data.sql.ResultTable
import hu.laurel.sqlpulse.data.schema.ReplicationReport
import hu.laurel.sqlpulse.data.schema.ReplicationStatus
import hu.laurel.sqlpulse.data.schema.SlowSort
import hu.laurel.sqlpulse.data.schema.SlowStatement
import hu.laurel.sqlpulse.data.schema.SlowStatementsReport
import hu.laurel.sqlpulse.data.sql.dialect.KillAction
import hu.laurel.sqlpulse.data.sql.dialect.ServerCapabilities
import hu.laurel.sqlpulse.ui.server.AccountGrants
import hu.laurel.sqlpulse.ui.server.ServerController
import hu.laurel.sqlpulse.ui.server.ServerPanel
import hu.laurel.sqlpulse.ui.server.ServerScreenContent
import hu.laurel.sqlpulse.ui.server.ServerUiState
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerFlowTest : FlowTest() {

    private val state = MutableStateFlow(ServerUiState(connected = true, processes = PROCESSES))
    private val controller = mockk<ServerController>(relaxed = true) {
        every { uiState } returns state
    }
    private var backs = 0
    private val opened = mutableListOf<String>()

    private fun showServer() = show {
        ServerScreenContent(onBack = { backs++ }, viewModel = controller, onOpenInEditor = { opened += it })
    }

    private fun chip(label: Int) = compose.onNode(hasText(str(label)) and isSelectable())

    @Test
    fun withoutAConnectionTheScreenOffersTheWayBack() {
        state.value = ServerUiState(connected = false)
        showServer()

        described(str(R.string.refresh)).assertIsNotEnabled()
        tap(str(R.string.cancel))
        assertEquals(1, backs)
    }

    @Test
    fun theChipsChooseThePanelAndRefreshReloads() {
        showServer()

        chip(R.string.server_panel_transactions).performClick()
        chip(R.string.server_panel_locks).performClick()
        tapDescribed(str(R.string.refresh))

        verify { controller.selectPanel(ServerPanel.TRANSACTIONS) }
        verify { controller.selectPanel(ServerPanel.LOCKS) }
        verify { controller.refresh() }
    }

    @Test
    fun aRunningStatementIsStoppedOnlyAfterTheConfirmation() {
        showServer()

        tap(str(R.string.server_kill))
        verify(exactly = 0) { controller.kill(any()) }
        inDialog(str(R.string.server_kill_title, 4711L)).assertIsDisplayed()
        inDialog(str(R.string.server_kill)).performClick()
        verify { controller.kill(4711) }

        tap(str(R.string.server_kill))
        inDialog(str(R.string.cancel)).performClick()
        verify(exactly = 1) { controller.kill(any()) }
        // MySQL has no separate "end the session".
        compose.onAllNodes(hasText(str(R.string.server_terminate))).assertCountEquals(0)
    }

    @Test
    fun whereBothExistTheSessionCanBeEndedInstead() {
        state.update {
            it.copy(capabilities = ServerCapabilities(setOf(KillAction.CANCEL, KillAction.TERMINATE), idleFilter = true))
        }
        showServer()

        tap(str(R.string.server_kill))
        inDialog(str(R.string.server_terminate_note)).assertIsDisplayed()
        inDialog(str(R.string.server_terminate)).performClick()
        verify { controller.terminate(4711) }
        verify(exactly = 0) { controller.kill(any()) }
    }

    @Test
    fun whereOnlyTheSessionCanEndTheButtonSaysSo() {
        state.update { it.copy(capabilities = ServerCapabilities(setOf(KillAction.TERMINATE))) }
        showServer()

        tap(str(R.string.server_terminate))
        inDialog(str(R.string.server_terminate_title, 4711L)).assertIsDisplayed()
        inDialog(str(R.string.server_terminate)).performClick()
        verify { controller.kill(4711) }
    }

    @Test
    fun aStatementOpensInTheEditorAsText() {
        showServer()

        tapDescribed(str(R.string.server_open_in_editor))
        assertEquals(listOf("SELECT * FROM invoices WHERE id = ?"), opened)
        verify(exactly = 0) { controller.kill(any()) }
    }

    @Test
    fun idleSessionsAreShownOnRequestWhereTheEngineHidesThem() {
        showServer()
        compose.onAllNodes(hasText(str(R.string.server_show_idle))).assertCountEquals(0)

        state.update { it.copy(capabilities = ServerCapabilities(idleFilter = true)) }
        chip(R.string.server_show_idle).performClick()
        verify { controller.setShowIdle(true) }
    }

    @Test
    fun anEmptyPanelAndAMissingPrivilegeOfferARefresh() {
        state.update { it.copy(processes = ResultTable(PROCESSES.columns, emptyList())) }
        showServer()
        text(str(R.string.server_nothing_body)).assertIsDisplayed()
        tap(str(R.string.refresh))

        state.update { it.copy(missingPrivilege = "PROCESS") }
        text(str(R.string.server_needs_privilege, "PROCESS")).assertIsDisplayed()
        tap(str(R.string.refresh))

        verify(exactly = 2) { controller.refresh() }
    }

    @Test
    fun anErrorNamesTheMissingGrant() {
        state.update { it.copy(error = "Access denied; you need the PROCESS privilege") }
        showServer()

        text("Access denied; you need the PROCESS privilege").assertIsDisplayed()
        text(str(R.string.server_process_privilege)).assertIsDisplayed()
    }

    @Test
    fun anAccountShowsItsGrants() {
        state.update {
            it.copy(
                panel = ServerPanel.USERS,
                users = ResultTable(
                    listOf(ColumnMeta("Account", CellType.TEXT, "VARCHAR", null)),
                    listOf(listOf(CellValue.Text("'app'@'%'"))),
                ),
            )
        }
        showServer()

        tap("'app'@'%'")
        verify { controller.showGrants("'app'@'%'") }

        state.update { it.copy(grants = AccountGrants("'app'@'%'", listOf("GRANT SELECT ON `billing`.* TO `app`@`%`"))) }
        inDialog("GRANT SELECT ON `billing`.* TO `app`@`%`").assertIsDisplayed()
        inDialog(str(R.string.dialog_close)).performClick()
        verify { controller.dismissGrants() }
    }

    @Test
    fun replicationSwitchesToTheRawTable() {
        state.update {
            it.copy(
                panel = ServerPanel.REPLICATION,
                replication = ReplicationReport.Channels(
                    ReplicationStatus.parse(
                        listOf(mapOf("Channel_Name" to "", "Source_Host" to "db-primary.internal", "Replica_IO_Running" to "Yes", "Replica_SQL_Running" to "Yes", "Seconds_Behind_Source" to "2")),
                    ),
                    ResultTable.EMPTY,
                ),
            )
        }
        showServer()

        chip(R.string.repl_raw).performClick()
        verify { controller.setReplicationRaw(true) }
    }

    @Test
    fun aReplicaWithoutThePrivilegeSaysSo() {
        state.update { it.copy(panel = ServerPanel.REPLICATION, replication = ReplicationReport.NoPrivilege) }
        showServer()

        text(str(R.string.repl_no_privilege_body)).assertIsDisplayed()
        tap(str(R.string.refresh))
        verify { controller.refresh() }
    }

    @Test
    fun slowStatementsSortAndOpenWithNamedParameters() {
        state.update {
            it.copy(
                panel = ServerPanel.SLOW,
                slow = SlowStatementsReport.Rows(
                    listOf(
                        SlowStatement(
                            "UPDATE `invoices` SET `status` = ? WHERE `id` = ?",
                            "shop", 48_210, 912_000_000_000_000, 18_900_000_000, 48_210, 48_210, 0, 0,
                            "2026-09-12 08:14:02.118233", "2026-10-02 07:59:55.730001",
                        ),
                    ),
                    SlowSort.TOTAL,
                ),
            )
        }
        showServer()

        chip(R.string.slow_sort_average).performClick()
        verify { controller.setSlowSort(SlowSort.AVERAGE) }

        tap("UPDATE", substring = true)
        // Nothing runs: the statement goes to the editor, its `?` turned into named parameters.
        val sql = opened.single()
        assertTrue(sql, ":p1" in sql && ":p2" in sql && "?" !in sql)

        tapDescribed(str(R.string.slow_copy))
        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
        assertTrue(clipboard.primaryClip?.getItemAt(0)?.text.toString().startsWith("UPDATE"))
    }

    @Test
    fun aServerWithoutPerformanceSchemaSaysHowToTurnItOn() {
        state.update { it.copy(panel = ServerPanel.SLOW, slow = SlowStatementsReport.PerformanceSchemaOff) }
        showServer()

        text(str(R.string.slow_off_body)).assertIsDisplayed()
        compose.onAllNodes(hasContentDescription(str(R.string.slow_copy))).assertCountEquals(0)
    }

    private companion object {
        val PROCESSES = ResultTable(
            columns = listOf("Id", "User", "Host", "db", "Command", "Time", "State", "Info").map {
                ColumnMeta(it, if (it == "Id" || it == "Time") CellType.NUMBER else CellType.TEXT, "VARCHAR", null)
            },
            rows = listOf(
                listOf(
                    CellValue.Number("4711"), CellValue.Text("app"), CellValue.Text("10.0.4.20:51234"),
                    CellValue.Text("billing"), CellValue.Text("Query"), CellValue.Number("42"),
                    CellValue.Text("Sending data"), CellValue.Text("SELECT * FROM invoices WHERE id = ?"),
                ),
            ),
        )
    }
}
