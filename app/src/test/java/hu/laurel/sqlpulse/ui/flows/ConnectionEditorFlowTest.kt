package hu.laurel.sqlpulse.ui.flows

import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.connection.ConnectionEnvironment
import hu.laurel.sqlpulse.data.db.KeyMaterialFormat
import hu.laurel.sqlpulse.data.db.SshKeyAlgorithm
import hu.laurel.sqlpulse.data.db.SshKeyEntity
import hu.laurel.sqlpulse.data.sql.SslMode
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import hu.laurel.sqlpulse.ssh.FailureLayer
import hu.laurel.sqlpulse.ssh.HostKeyPrompt
import hu.laurel.sqlpulse.ssh.SshAuthMethod
import hu.laurel.sqlpulse.ssh.TunnelFailure
import hu.laurel.sqlpulse.ssh.TunnelState
import hu.laurel.sqlpulse.ui.connections.ConnectionEditorController
import hu.laurel.sqlpulse.ui.connections.ConnectionEditorScreenContent
import hu.laurel.sqlpulse.ui.connections.ConnectionForm
import hu.laurel.sqlpulse.ui.connections.WriteBackPrompt
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionEditorFlowTest : FlowTest() {

    private val form = MutableStateFlow(COMPLETE)
    private val keys = MutableStateFlow(listOf(KEY_A, KEY_B))
    private val tunnel = MutableStateFlow<TunnelState>(TunnelState.Disconnected)
    private val serverVersion = MutableStateFlow<String?>(null)
    private val error = MutableStateFlow<String?>(null)
    private val readOnlyOffer = MutableStateFlow(false)
    private val hostKeyPrompt = MutableStateFlow<HostKeyPrompt?>(null)
    private val writeBackPrompt = MutableStateFlow<WriteBackPrompt?>(null)

    /** The form really changes, as the ViewModel's does, so a typed value shows up in the field. */
    private val controller = mockk<ConnectionEditorController>(relaxed = true) {
        every { this@mockk.form } returns this@ConnectionEditorFlowTest.form
        every { this@mockk.keys } returns this@ConnectionEditorFlowTest.keys
        every { this@mockk.tunnel } returns this@ConnectionEditorFlowTest.tunnel
        every { this@mockk.serverVersion } returns this@ConnectionEditorFlowTest.serverVersion
        every { this@mockk.error } returns this@ConnectionEditorFlowTest.error
        every { this@mockk.readOnlyOffer } returns this@ConnectionEditorFlowTest.readOnlyOffer
        every { this@mockk.hostKeyPrompt } returns this@ConnectionEditorFlowTest.hostKeyPrompt
        every { this@mockk.writeBackPrompt } returns this@ConnectionEditorFlowTest.writeBackPrompt
        every { update(any()) } answers { this@ConnectionEditorFlowTest.form.update(firstArg()) }
        every { save(any()) } answers { firstArg<(Long) -> Unit>()(12L) }
    }

    private var backs = 0
    private var keyStores = 0

    private fun showEditor() = show {
        ConnectionEditorScreenContent(onBack = { backs++ }, onOpenKeyStore = { keyStores++ }, viewModel = controller)
    }

    @Test
    fun aNewConnectionIsTitledNewAndAnOldOneEdit() {
        form.value = ConnectionForm()
        showEditor()
        text(str(R.string.connection_new)).assertIsDisplayed()

        form.value = COMPLETE.copy(id = 3)
        text(str(R.string.connection_edit)).assertIsDisplayed()
        tapDescribed(str(R.string.cancel))
        assertEquals(1, backs)
    }

    @Test
    fun saveWaitsForANameAndThenGoesBack() {
        form.value = COMPLETE.copy(name = "")
        showEditor()
        text(str(R.string.connection_save)).assertIsNotEnabled()
        text(str(R.string.connection_test)).assertIsNotEnabled()

        field(str(R.string.connection_name)).performTextInput("Számlázó")
        assertEquals("Számlázó", form.value.name)

        text(str(R.string.connection_save)).assertIsEnabled().performClick()
        verify { controller.save(any()) }
        assertEquals(1, backs)
    }

    @Test
    fun testingTriesTheLinkAndStopsAnOpenOne() {
        showEditor()

        tap(str(R.string.connection_test))
        verify { controller.test() }

        tunnel.value = TunnelState.Active(0, "127.0.0.1", 40001, 0L, tunnelled = true)
        serverVersion.value = "8.0.39"
        text("${str(R.string.state_active)} · 127.0.0.1:40001 · MySQL 8.0.39").performScrollTo().assertIsDisplayed()
        tap(str(R.string.connection_test))
        verify { controller.stopTest() }
    }

    @Test
    fun aFailedTestShowsItsCauseOnlyBehindDetails() {
        tunnel.value = TunnelState.Failed(0, TunnelFailure(FailureLayer.MYSQL, "A MySQL nem fogadta el a jelszót.", "Access denied for user 'app'"))
        showEditor()

        text("A MySQL nem fogadta el a jelszót.").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("Access denied for user 'app'").assertCountEquals(0)
        scrollTap(str(R.string.error_details))
        text("Access denied for user 'app'").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theEngineAndTheEnvironmentAreChosenFromTheirGroups() {
        showEditor()

        option(str(R.string.engine_postgresql)).performClick()
        verify { controller.setEngine(DatabaseEngine.POSTGRESQL) }

        option(str(R.string.environment_test_short)).performScrollTo().performClick()
        verify { controller.setEnvironment(ConnectionEnvironment.TEST) }
    }

    @Test
    fun aWritableProductionConnectionSaysItWillAsk() {
        form.value = COMPLETE.copy(environment = ConnectionEnvironment.PRODUCTION, readOnly = false)
        showEditor()

        text(str(R.string.environment_production_writable_note)).performScrollTo().assertIsDisplayed()
        form.update { it.copy(readOnly = true) }
        text(str(R.string.environment_production_note)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theTunnelSwitchHidesTheSshFields() {
        showEditor()

        switchBeside(str(R.string.ssh_use_tunnel)).performScrollTo().assertIsOn().performClick()
        verify { controller.setUseSsh(false) }

        form.update { it.copy(useSsh = false) }
        text(str(R.string.ssh_direct_note)).performScrollTo().assertIsDisplayed()
        compose.onAllNodes(hasText(str(R.string.ssh_host))).assertCountEquals(0)
        // The database address is now the phone's view of it, not the SSH host's.
        text(str(R.string.db_host_direct)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theSshFieldsAndKeyAreTypedAndPicked() {
        showEditor()

        field(str(R.string.ssh_host)).performScrollTo().performTextReplacement("bastion.laurel.hu")
        field(str(R.string.ssh_user)).performScrollTo().performTextReplacement("ops")
        scrollTap(KEY_B.name)

        assertEquals("bastion.laurel.hu", form.value.sshHost)
        assertEquals("ops", form.value.sshUser)
        assertEquals(KEY_B.id, form.value.sshKeyId)
    }

    @Test
    fun withNoKeysTheEditorPointsToTheKeyStore() {
        keys.value = emptyList()
        showEditor()

        scrollTap(str(R.string.keys_empty_action))
        assertEquals(1, keyStores)
    }

    @Test
    fun aPasswordSignInAsksForThePassword() {
        showEditor()

        option(str(R.string.ssh_auth_password)).performScrollTo().performClick()
        assertEquals(SshAuthMethod.PASSWORD, form.value.sshAuthMethod)

        field(str(R.string.ssh_password)).performScrollTo().performTextInput("titok")
        assertEquals("titok", form.value.sshPassword)
        assertEquals(true, form.value.sshPasswordTouched)
    }

    @Test
    fun theServerFieldsAndReadOnlySwitchFollowTheForm() {
        showEditor()

        field(str(R.string.db_name)).performScrollTo().performTextReplacement("shop")
        field(str(R.string.db_password)).performScrollTo().performTextInput("pw")
        switchBeside(str(R.string.db_read_only)).performScrollTo().assertIsOn().performClick()

        assertEquals("shop", form.value.database)
        assertEquals("pw", form.value.password)
        assertEquals(false, form.value.readOnly)
        switchBeside(str(R.string.db_read_only)).assertIsOff()
    }

    @Test
    fun aTimeoutTakesOnlyDigits() {
        showEditor()

        field(str(R.string.timeout_connect)).performScrollTo().performTextReplacement("3a0")
        assertEquals("30", form.value.connectTimeout)
    }

    @Test
    fun aVerifyingTlsModeAsksForTheCaFile() {
        showEditor()

        option(str(R.string.tls_verify_ca_short)).performScrollTo().performClick()
        assertEquals(SslMode.VERIFY_CA, form.value.sslMode)
        text(str(R.string.tls_ca_required)).performScrollTo().assertIsDisplayed()
        // Without the CA a verifying mode would only fail at connect time.
        text(str(R.string.connection_save)).assertIsNotEnabled()

        scrollTap(str(R.string.tls_import_ca))
        val launch = results.launches.single()
        assertEquals(ActivityResultContracts.OpenDocument::class, launch.contract::class)
        assertArrayEquals(arrayOf("*/*"), launch.input as Array<*>)
        val picked = Uri.parse("content://downloads/ca-bundle.pem")
        results.answer(picked)
        verify { controller.importCertificate(picked, "ca-bundle.pem") }
    }

    @Test
    fun anImportedCaCanBeRemoved() {
        form.value = COMPLETE.copy(sslMode = SslMode.VERIFY_IDENTITY, caCertificate = "laurel-ca.pem")
        showEditor()

        text("laurel-ca.pem").performScrollTo().assertIsDisplayed()
        compose.onAllNodes(hasText(str(R.string.tls_ca_required))).assertCountEquals(0)
        scrollTap(str(R.string.cancel))
        verify { controller.clearCertificate() }
    }

    @Test
    fun anErrorIsShownUnderTheForm() {
        showEditor()
        error.value = "Ilyen nevű kapcsolat már van."

        text("Ilyen nevű kapcsolat már van.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theHostKeyIsAcceptedOrRejectedFromTheEditor() {
        hostKeyPrompt.value = HostKeyPrompt("bastion.laurel.hu", 22, "ssh-ed25519", "SHA256:abc", null)
        showEditor()

        inDialog(str(R.string.host_key_accept)).performClick()
        inDialog(str(R.string.host_key_reject)).performClick()

        verify { controller.acceptHostKey() }
        verify { controller.rejectHostKey() }
    }

    @Test
    fun theReadOnlyOfferIsAcceptedOrDeclined() {
        readOnlyOffer.value = true
        showEditor()

        inDialog(str(R.string.policy_read_only_offer_accept)).performClick()
        inDialog(str(R.string.policy_read_only_offer_decline)).performClick()

        verify { controller.acceptReadOnlyOffer() }
        verify { controller.dismissReadOnlyOffer() }
    }

    @Test
    fun aFileConnectionChoosesItsFileAndHasNothingToTest() {
        form.value = FILE.copy(fileName = null, fileSize = null)
        showEditor()

        compose.onAllNodes(hasText(str(R.string.connection_test))).assertCountEquals(0)
        compose.onAllNodes(hasText(str(R.string.ssh_use_tunnel))).assertCountEquals(0)
        text(str(R.string.engine_file_none)).assertIsDisplayed()
        text(str(R.string.connection_save)).assertIsNotEnabled()

        scrollTap(str(R.string.engine_file_choose))
        val picked = Uri.parse("content://com.android.externalstorage/document/leltar.sqlite3")
        results.answer(picked)
        verify { controller.chooseFile(picked) }
    }

    @Test
    fun refreshingAChangedCopyAsksFirst() {
        form.value = FILE.copy(fileCanRefresh = true, fileDirty = true, fileCanWrite = true)
        showEditor()

        scrollTap(str(R.string.sqlite_file_refresh))
        verify(exactly = 0) { controller.refreshFile() }
        inDialog(str(R.string.sqlite_refresh_confirm)).performClick()
        verify { controller.refreshFile() }

        scrollTap(str(R.string.writeback_button))
        verify { controller.writeBackToOriginal() }
    }

    @Test
    fun anUnchangedCopyRefreshesAtOnceAndCannotBeWrittenBack() {
        form.value = FILE.copy(fileCanRefresh = true)
        showEditor()

        scrollTap(str(R.string.sqlite_file_refresh))
        verify { controller.refreshFile() }
        compose.onAllNodes(hasText(str(R.string.writeback_button))).assertCountEquals(0)
    }

    @Test
    fun withoutWritePermissionTheWriteBackIsOff() {
        form.value = FILE.copy(fileDirty = true, fileCanWrite = false)
        showEditor()

        text(str(R.string.writeback_button)).performScrollTo().assertIsNotEnabled()
        text(str(R.string.writeback_no_permission_note)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theWriteBackDialogOffersItsThreeWaysOut() {
        form.value = FILE
        writeBackPrompt.value = WriteBackPrompt.Ask("leltar.sqlite3", production = false)
        showEditor()

        inDialog(str(R.string.writeback_confirm)).performClick()
        inDialog(str(R.string.writeback_keep_local)).performClick()
        verify { controller.writeBackToOriginal() }
        verify { controller.writeBackDismiss() }

        writeBackPrompt.value = WriteBackPrompt.Changed("leltar.sqlite3", production = false, unknown = false)
        inDialog(str(R.string.writeback_overwrite)).performClick()
        verify { controller.writeBackOverwrite() }

        writeBackPrompt.value = WriteBackPrompt.Done("leltar.sqlite3")
        inDialog(str(R.string.writeback_close)).performClick()
        verify(exactly = 2) { controller.writeBackDismiss() }
    }

    @Test
    fun theFileReadOnlySwitchChangesTheForm() {
        form.value = FILE
        showEditor()

        text(str(R.string.sqlite_read_only_on)).performScrollTo().assertIsDisplayed()
        switchBeside(str(R.string.db_read_only)).performScrollTo().performClick()
        assertEquals(false, form.value.readOnly)
        text(str(R.string.sqlite_read_only_off)).performScrollTo().assertIsDisplayed()
        assertNull(form.value.sshKeyId)
    }

    private companion object {
        val KEY_A = SshKeyEntity(
            id = 1, name = "laptop-ed25519", algorithm = SshKeyAlgorithm.ED25519, bits = 256,
            fingerprint = "SHA256:aaaa", materialFormat = KeyMaterialFormat.ED25519_SEED,
            sealedPrivateKey = ByteArray(0), publicKey = "ssh-ed25519 AAAA", createdAt = 0,
        )
        val KEY_B = KEY_A.copy(id = 2, name = "ops-rsa", fingerprint = "SHA256:bbbb")

        val COMPLETE = ConnectionForm(
            name = "Számlázó",
            sshHost = "jump.test.local",
            sshUser = "deploy",
            sshKeyId = 1,
            dbHost = "10.0.4.12",
            database = "billing",
            dbUser = "app",
        )

        val FILE = ConnectionForm(
            engine = DatabaseEngine.SQLITE,
            name = "Leltár",
            fileName = "leltar.sqlite3",
            fileSize = 2_048_000,
            fileCopiedAt = 0,
        )
    }
}
