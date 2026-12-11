package hu.laurel.sqlpulse.ui.backup

import hu.laurel.sqlpulse.data.backup.BackupRepository
import hu.laurel.sqlpulse.data.backup.MergeResolution
import hu.laurel.sqlpulse.data.backup.PassphrasePolicy
import hu.laurel.sqlpulse.data.connection.CertificateStore
import hu.laurel.sqlpulse.data.keys.SshKeyRepository
import hu.laurel.sqlpulse.testing.DocumentsOnDisk
import hu.laurel.sqlpulse.testing.LiveSqlite
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.awaitUntil
import hu.laurel.sqlpulse.testing.clearForTest
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
 * The backup page over the real repository and file format: the passphrase rules before export,
 * the file written, and a restore walked stage by stage — the header, a wrong passphrase, the
 * merge plan with its conflicts and resolutions, and the import itself.
 */
@RunWith(RobolectricTestRunner::class)
class BackupViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private lateinit var live: LiveSqlite
    private lateinit var repository: BackupRepository
    private var vm: BackupViewModel? = null
    private val passphrase = "correct horse battery"

    @Before
    fun setUp() {
        live = LiveSqlite()
        val keys = SshKeyRepository(live.context, live.db.sshKeys(), live.keystore.crypto, live.keystore.unlock, Dispatchers.IO)
        val db = live.db
        repository = BackupRepository(
            live.context, db, db.connections(), db.credentials(), db.sshCredentials(), db.sshJumpCredentials(),
            db.savedQueries(), db.sshKeys(), keys, live.connections, CertificateStore(live.context, Dispatchers.IO), Dispatchers.IO,
        )
        DocumentsOnDisk.install(File(live.context.cacheDir, "backups"))
    }

    @After
    fun tearDown() {
        vm?.clearForTest()
        live.close()
    }

    private fun page() = BackupViewModel(repository).also { vm = it }

    private fun TestScope.idle(vm: BackupViewModel): BackupUiState {
        awaitUntil(message = "the backup work") { !vm.state.value.busy }
        return vm.state.value
    }

    private fun names() = runBlocking { live.db.connections().observeAll().first().map { it.name }.sorted() }

    private fun TestScope.exported(vm: BackupViewModel, file: String) {
        vm.setExportPassphrase(passphrase)
        vm.setExportConfirmation(passphrase)
        vm.export(DocumentsOnDisk.uriOf(file))
        assertTrue(idle(vm).exported)
    }

    @Test
    fun `a weak or mistyped passphrase is refused before anything is written`() = runTest(main.dispatcher) {
        val vm = page()
        assertFalse(vm.state.value.includeSecrets)
        vm.setExportPassphrase("short")
        vm.setExportConfirmation("short")
        assertFalse(vm.state.value.canExport)
        vm.export(DocumentsOnDisk.uriOf("weak.sqlpulse"))
        assertEquals(PassphrasePolicy.Problem.TOO_SHORT, vm.state.value.exportProblem)

        vm.setExportPassphrase(passphrase)
        assertNull("typing clears the old complaint", vm.state.value.exportProblem)
        vm.setExportConfirmation("$passphrase!")
        vm.export(DocumentsOnDisk.uriOf("weak.sqlpulse"))
        assertEquals(PassphrasePolicy.Problem.CONFIRMATION_DIFFERS, vm.state.value.exportProblem)
        assertFalse(File(DocumentsOnDisk.directory, "weak.sqlpulse").exists())
        assertTrue(vm.suggestedFileName().isNotBlank())
    }

    @Test
    fun `an export writes the file and forgets the passphrase`() = runTest(main.dispatcher) {
        live.save("alpha")
        val vm = page()
        vm.setIncludeSecrets(true)
        exported(vm, "all.sqlpulse")
        val state = vm.state.value
        assertEquals("", state.exportPassphrase)
        assertEquals("", state.exportConfirmation)
        assertNull(state.problem)
        assertTrue(File(DocumentsOnDisk.directory, "all.sqlpulse").length() > 0)
    }

    @Test
    fun `a restore shows the header, refuses a wrong passphrase, plans the merge and imports`() = runTest(main.dispatcher) {
        live.save("alpha")
        live.save("beta")
        val vm = page()
        exported(vm, "phone.sqlpulse")
        runBlocking { live.connections.delete(live.db.connections().observeAll().first().single { it.name == "beta" }) }
        assertEquals(listOf("alpha"), names())

        vm.chooseFile(DocumentsOnDisk.uriOf("phone.sqlpulse"))
        var state = idle(vm)
        assertEquals(ImportStage.FILE_CHOSEN, state.stage)
        assertEquals(2, state.fileMetadata!!.connectionCount)
        assertFalse(state.fileMetadata!!.containsSecrets)

        vm.setImportPassphrase("not the passphrase")
        vm.unlock()
        state = idle(vm)
        assertEquals(BackupProblem.WrongPassphrase, state.problem)
        assertEquals(ImportStage.FILE_CHOSEN, state.stage)
        vm.dismissProblem()

        vm.setImportPassphrase(passphrase)
        vm.unlock()
        state = idle(vm)
        assertEquals(ImportStage.PREVIEWED, state.stage)
        assertEquals("", state.importPassphrase)
        assertEquals(listOf("alpha"), state.conflicts.map { it.sourceName })
        assertEquals(2, state.importable)
        assertTrue(state.conflicts.single().finalName != "alpha")

        vm.setResolution("alpha", MergeResolution.SKIP)
        state = idle(vm)
        assertEquals(1, state.importable)
        assertEquals(MergeResolution.SKIP, state.conflicts.single().resolution)

        vm.setDefaultResolution(MergeResolution.REPLACE)
        state = idle(vm)
        assertEquals(MergeResolution.REPLACE, state.defaultResolution)
        assertEquals(MergeResolution.REPLACE, state.conflicts.single().resolution)

        vm.import()
        state = idle(vm)
        assertNull(state.problem)
        assertEquals(ImportStage.DONE, state.stage)
        assertEquals(1, state.outcome!!.connectionsReplaced)
        assertEquals(listOf("alpha", "beta"), names())

        vm.setIncludeSecrets(true)
        vm.startOver()
        assertEquals(BackupUiState(includeSecrets = true), vm.state.value)
    }

    @Test
    fun `a file that is not a backup is named as such`() = runTest(main.dispatcher) {
        File(DocumentsOnDisk.directory, "photo.jpg").writeBytes(ByteArray(64) { it.toByte() })
        val vm = page()
        vm.chooseFile(DocumentsOnDisk.uriOf("photo.jpg"))
        val state = idle(vm)
        assertEquals(BackupProblem.NotABackup, state.problem)
        assertEquals(ImportStage.NOTHING_CHOSEN, state.stage)
        vm.unlock()
        assertFalse("nothing to unlock without a file", vm.state.value.busy)
    }
}
