package hu.laurel.sqlpulse.ui.flows

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.ssh.ConnectStep
import hu.laurel.sqlpulse.ssh.FailureLayer
import hu.laurel.sqlpulse.ssh.HostKeyPrompt
import hu.laurel.sqlpulse.ssh.TunnelFailure
import hu.laurel.sqlpulse.ssh.TunnelState
import hu.laurel.sqlpulse.ui.connections.ConnectionListActions
import hu.laurel.sqlpulse.ui.connections.ConnectionListContent
import hu.laurel.sqlpulse.ui.connections.ConnectionListUiState
import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionListFlowTest : FlowTest() {

    private val calls = mutableListOf<String>()
    private var state by mutableStateOf(ConnectionListUiState(connections = listOf(SHOP, BILLING, REPORTS)))
    private var confirming by mutableStateOf<ConnectionEntity?>(null)

    private val actions = ConnectionListActions(
        onCreate = { calls += "create" },
        onEdit = { calls += "edit $it" },
        onOpenKeyStore = { calls += "keys" },
        onOpenSchema = { calls += "schema" },
        onOpenQuery = { calls += "query" },
        onOpenSettings = { calls += "settings" },
        onOpenSchemaDiff = { calls += "diff" },
        onConnect = { calls += "connect ${it.id}" },
        onConfirmConnect = { calls += "confirm" },
        onCancelConnect = { calls += "cancel" },
        onAcceptHostKey = { calls += "accept key" },
        onRejectHostKey = { calls += "reject key" },
        onUnlockWrites = { calls += "unlock ${it.id}" },
        onLockWrites = { calls += "lock ${it.id}" },
        onDisconnect = { calls += "disconnect" },
        onDuplicate = { calls += "duplicate ${it.id}" },
        onDelete = { calls += "delete ${it.id}" },
    )

    private fun showList() = show {
        ConnectionListContent(state = state, confirming = confirming, now = NOW, actions = actions)
    }

    private fun longPress(name: String) {
        text(name).performTouchInput { longClick() }
        compose.waitForIdle()
    }

    @Test
    fun anEmptyListOffersTheFirstConnection() {
        state = ConnectionListUiState()
        showList()

        tap(str(R.string.connections_empty_action))

        assertEquals(listOf("create"), calls)
        // Nothing to compare and nothing to add from the corner yet.
        compose.onAllNodesWithText(str(R.string.connection_new)).assertCountEquals(0)
        compose.onAllNodes(hasText(str(R.string.schemadiff_title))).assertCountEquals(0)
    }

    @Test
    fun theTopBarOpensKeysSettingsAndTheComparison() {
        showList()

        tapDescribed(str(R.string.keys_title))
        tapDescribed(str(R.string.settings_title))
        tapDescribed(str(R.string.schemadiff_title))
        // The extended button draws its label outside its merged node.
        compose.onNodeWithText(str(R.string.connection_new), useUnmergedTree = true).performClick()

        assertEquals(listOf("keys", "settings", "diff", "create"), calls)
    }

    @Test
    fun aTapConnectsAndAnOpenConnectionGoesToItsSchema() {
        showList()
        // The query shortcut only exists while a connection is open.
        compose.onAllNodes(hasText(str(R.string.query_title))).assertCountEquals(0)

        tap(BILLING.name)
        assertEquals(listOf("connect 2"), calls)

        state = state.copy(tunnel = TunnelState.Active(2, "127.0.0.1", 40001, NOW, tunnelled = true))
        tap(BILLING.name)
        tapDescribed(str(R.string.query_title))
        assertEquals(listOf("connect 2", "schema", "query"), calls)
    }

    @Test
    fun theEnvironmentChipsNarrowTheList() {
        showList()

        compose.onNode(hasText(str(R.string.environment_test)) and isSelectable()).performClick()
        text(BILLING.name).assertIsDisplayed()
        compose.onAllNodesWithText(SHOP.name).assertCountEquals(0)
        compose.onAllNodesWithText(REPORTS.name).assertCountEquals(0)

        // The same chip again shows everything.
        compose.onNode(hasText(str(R.string.environment_test)) and isSelectable()).performClick()
        text(SHOP.name).assertIsDisplayed()
        text(REPORTS.name).assertIsDisplayed()
    }

    @Test
    fun theLongPressMenuEditsAndDuplicates() {
        showList()

        longPress(REPORTS.name)
        // Not connected: nothing to disconnect.
        compose.onAllNodesWithText(str(R.string.connection_disconnect)).assertCountEquals(0)
        tap(str(R.string.connection_edit))
        longPress(REPORTS.name)
        tap(str(R.string.connection_duplicate))

        assertEquals(listOf("edit 3", "duplicate 3"), calls)
    }

    @Test
    fun anOpenConnectionCanBeDisconnectedFromItsMenu() {
        state = state.copy(tunnel = TunnelState.Active(3, "reports.dev", 3306, NOW, tunnelled = false))
        showList()

        longPress(REPORTS.name)
        tap(str(R.string.connection_disconnect))

        assertEquals(listOf("disconnect"), calls)
    }

    @Test
    fun deletingAsksFirst() {
        showList()

        longPress(BILLING.name)
        tap(str(R.string.connection_delete))
        inDialog(str(R.string.connection_delete_title)).assertIsDisplayed()
        inDialog(str(R.string.connection_delete_body, BILLING.name)).assertIsDisplayed()
        inDialog(str(R.string.cancel)).performClick()
        assertEquals(emptyList<String>(), calls)
        compose.onAllNodes(hasText(str(R.string.connection_delete_title))).assertCountEquals(0)

        longPress(BILLING.name)
        tap(str(R.string.connection_delete))
        inDialog(str(R.string.connection_delete)).performClick()
        assertEquals(listOf("delete 2"), calls)
        compose.onAllNodes(hasText(str(R.string.connection_delete_title))).assertCountEquals(0)
    }

    @Test
    fun aDeletedFileConnectionSaysTheOriginalStays() {
        val file = REPORTS.copy(engine = "SQLITE", fileName = "leltar.sqlite3")
        state = state.copy(connections = listOf(file))
        showList()

        longPress(file.name)
        tap(str(R.string.connection_delete))

        inDialog(str(R.string.connection_delete_body_file, file.name)).assertIsDisplayed()
    }

    @Test
    fun aWritableProductionConnectionUnlocksAndLocksFromItsMenu() {
        showList()
        text(str(R.string.write_unlock_locked)).assertIsDisplayed()

        longPress(SHOP.name)
        tap(str(R.string.write_unlock_action))
        assertEquals(listOf("unlock 1"), calls)

        state = state.copy(unlockedUntil = mapOf(1L to NOW + 10 * 60_000))
        text(str(R.string.write_unlock_remaining, 10)).assertIsDisplayed()
        longPress(SHOP.name)
        compose.onAllNodesWithText(str(R.string.write_unlock_action)).assertCountEquals(0)
        tap(str(R.string.write_unlock_extend))
        longPress(SHOP.name)
        tap(str(R.string.write_unlock_lock_now))

        assertEquals(listOf("unlock 1", "unlock 1", "lock 1"), calls)
    }

    @Test
    fun aReadOnlyOrNonProductionConnectionHasNoWriteUnlock() {
        state = state.copy(connections = listOf(SHOP.copy(readOnly = true), BILLING))
        showList()

        text(str(R.string.write_unlock_read_only)).assertIsDisplayed()
        longPress(SHOP.name)
        compose.onAllNodesWithText(str(R.string.write_unlock_action)).assertCountEquals(0)
        tap(str(R.string.connection_edit))
        longPress(BILLING.name)
        compose.onAllNodesWithText(str(R.string.write_unlock_action)).assertCountEquals(0)
    }

    @Test
    fun aProductionConnectionIsConfirmedBeforeItOpens() {
        confirming = SHOP
        showList()

        inDialog(str(R.string.production_confirm_title)).assertIsDisplayed()
        inDialog(str(R.string.production_confirm_open)).performClick()
        inDialog(str(R.string.cancel)).performClick()

        assertEquals(listOf("confirm", "cancel"), calls)
    }

    @Test
    fun aNewHostKeyIsAcceptedOrRejected() {
        state = state.copy(hostKeyPrompt = HostKeyPrompt("jump.test.local", 22, "ssh-ed25519", "SHA256:abc", null))
        showList()

        inDialog(str(R.string.host_key_new_title)).assertIsDisplayed()
        inDialog(str(R.string.host_key_accept)).performClick()
        inDialog(str(R.string.host_key_reject)).performClick()

        assertEquals(listOf("accept key", "reject key"), calls)
    }

    @Test
    fun aChangedHostKeyCannotBeAccepted() {
        state = state.copy(
            hostKeyPrompt = HostKeyPrompt("jump.test.local", 22, "ssh-ed25519", "SHA256:new", "SHA256:old"),
        )
        showList()

        inDialog(str(R.string.host_key_changed_title)).assertIsDisplayed()
        compose.onAllNodes(hasText(str(R.string.host_key_accept))).assertCountEquals(0)
        inDialog(str(R.string.host_key_reject)).performClick()
        assertEquals(listOf("reject key"), calls)
    }

    @Test
    fun aFailedConnectionSaysWhatBroke() {
        state = state.copy(
            tunnel = TunnelState.Failed(2, TunnelFailure(FailureLayer.SSH_AUTH, "Az SSH-kulcsot elutasította a szerver.")),
        )
        showList()

        text("Az SSH-kulcsot elutasította a szerver.").assertIsDisplayed()

        state = state.copy(tunnel = TunnelState.Connecting(2, ConnectStep.SSH))
        compose.onAllNodesWithText("Az SSH-kulcsot elutasította a szerver.").assertCountEquals(0)
    }

    private companion object {
        const val NOW = 1_790_000_000_000L

        fun connection(id: Long, name: String, environment: String, readOnly: Boolean) = ConnectionEntity(
            id = id,
            name = name,
            color = "Blue",
            useSshTunnel = true,
            sshHost = "jump.test.local",
            sshUser = "deploy",
            sshKeyId = null,
            dbHost = "10.0.4.12",
            database = "billing",
            dbUser = "app",
            readOnly = readOnly,
            environment = environment,
            lastUsedAt = NOW - id * 3_600_000,
        )

        val SHOP = connection(1, "Webshop", "PRODUCTION", readOnly = false)
        val BILLING = connection(2, "Számlázó", "TEST", readOnly = false)
        val REPORTS = connection(3, "Riport replika", "DEVELOPMENT", readOnly = true)
    }
}
