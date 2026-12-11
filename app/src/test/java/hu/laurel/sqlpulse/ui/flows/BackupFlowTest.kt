package hu.laurel.sqlpulse.ui.flows

import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.backup.BackupMetadata
import hu.laurel.sqlpulse.data.backup.ImportOutcome
import hu.laurel.sqlpulse.data.backup.MergeDecision
import hu.laurel.sqlpulse.data.backup.MergeResolution
import hu.laurel.sqlpulse.data.backup.PassphrasePolicy
import hu.laurel.sqlpulse.ui.backup.BackupController
import hu.laurel.sqlpulse.ui.backup.BackupProblem
import hu.laurel.sqlpulse.ui.backup.BackupScreenContent
import hu.laurel.sqlpulse.ui.backup.BackupUiState
import hu.laurel.sqlpulse.ui.backup.ImportStage
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class BackupFlowTest : FlowTest() {

    private val state = MutableStateFlow(BackupUiState())
    private val controller = mockk<BackupController>(relaxed = true) {
        every { state } returns this@BackupFlowTest.state
        every { suggestedFileName() } returns "sqlpulse-2026-12-11.sqlpulse"
    }
    private var backs = 0

    private fun showBackup() = show { BackupScreenContent(onBack = { backs++ }, viewModel = controller) }

    @Test
    fun backLeavesTheScreen() {
        showBackup()
        tapDescribed(str(R.string.cancel))
        assertEquals(1, backs)
    }

    @Test
    fun theScopeCardsChooseWhetherSecretsGoIntoTheFile() {
        showBackup()

        option(str(R.string.backup_scope_settings)).assertIsSelected()
        option(str(R.string.backup_scope_secrets)).assertIsNotSelected().performClick()
        verify { controller.setIncludeSecrets(true) }

        state.value = BackupUiState(includeSecrets = true)
        option(str(R.string.backup_scope_settings)).performClick()
        verify { controller.setIncludeSecrets(false) }
    }

    @Test
    fun typingThePassphrasesReachesTheController() {
        showBackup()

        field(str(R.string.backup_passphrase)).performScrollTo().performTextInput("tavasz")
        field(str(R.string.backup_passphrase_confirm)).performScrollTo().performTextInput("nyár")

        verify { controller.setExportPassphrase("tavasz") }
        verify { controller.setExportConfirmation("nyár") }
    }

    @Test
    fun aShortPassphraseKeepsSaveOffAndSaysWhy() {
        state.value = BackupUiState(
            exportPassphrase = "rövid",
            exportConfirmation = "rövid",
            exportProblem = PassphrasePolicy.Problem.TOO_SHORT,
        )
        showBackup()

        text(str(R.string.backup_passphrase_too_short, PassphrasePolicy.MIN_LENGTH)).performScrollTo().assertIsDisplayed()
        text(str(R.string.backup_save_file)).performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun differingPassphrasesKeepSaveOffAndSaySo() {
        state.value = BackupUiState(
            exportPassphrase = "tavasz-kert-hordó",
            exportConfirmation = "tavasz-kert-hordó!",
            exportProblem = PassphrasePolicy.Problem.CONFIRMATION_DIFFERS,
        )
        showBackup()

        text(str(R.string.backup_passphrase_mismatch)).performScrollTo().assertIsDisplayed()
        text(str(R.string.backup_save_file)).performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun aGoodPassphraseSavesToTheFileTheUserCreates() {
        state.value = BackupUiState(exportPassphrase = GOOD, exportConfirmation = GOOD)
        showBackup()

        text(str(R.string.backup_save_file)).performScrollTo().assertIsEnabled().performClick()
        val launch = results.launches.single()
        assertEquals(ActivityResultContracts.CreateDocument::class, launch.contract::class)
        assertEquals("sqlpulse-2026-12-11.sqlpulse", launch.input)

        val target = Uri.parse("content://downloads/sqlpulse-2026-12-11.sqlpulse")
        results.answer(target)
        verify { controller.export(target) }
    }

    @Test
    fun aCancelledSaveWritesNothing() {
        state.value = BackupUiState(exportPassphrase = GOOD, exportConfirmation = GOOD)
        showBackup()

        scrollTap(str(R.string.backup_save_file))
        results.answer<Uri?>(null)
        verify(exactly = 0) { controller.export(any()) }
    }

    @Test
    fun whileBusyNothingCanBeStarted() {
        state.value = BackupUiState(busy = true, exportPassphrase = GOOD, exportConfirmation = GOOD)
        showBackup()

        text(str(R.string.backup_working)).assertIsDisplayed()
        text(str(R.string.backup_save_file)).performScrollTo().assertIsNotEnabled()
        text(str(R.string.backup_choose_file)).performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun aFinishedExportSaysSo() {
        state.value = BackupUiState(exported = true)
        showBackup()
        text(str(R.string.backup_export_done)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun choosingAFileOpensThePickerForAnyType() {
        showBackup()

        scrollTap(str(R.string.backup_choose_file))
        val launch = results.launches.single()
        assertEquals(ActivityResultContracts.OpenDocument::class, launch.contract::class)
        assertArrayEquals(arrayOf("*/*"), launch.input as Array<*>)

        val picked = Uri.parse("content://downloads/regi.sqlpulse")
        results.answer(picked)
        verify { controller.chooseFile(picked) }
    }

    @Test
    fun aChosenFileAsksForItsPassphraseBeforeUnlocking() {
        state.value = BackupUiState(stage = ImportStage.FILE_CHOSEN, fileMetadata = METADATA)
        showBackup()

        text(str(R.string.backup_file_with_secrets)).performScrollTo().assertIsDisplayed()
        text(str(R.string.backup_file_contents, 3, 1, 0, 5)).performScrollTo().assertIsDisplayed()
        text("0.2.0", substring = true).performScrollTo().assertIsDisplayed()
        text(str(R.string.backup_unlock)).performScrollTo().assertIsNotEnabled()

        // Two fields carry the passphrase label now (export and import); the import one comes last.
        compose.onAllNodes(hasText(str(R.string.backup_passphrase)) and hasSetText())
            .let { it[it.fetchSemanticsNodes().size - 1] }
            .performScrollTo().performTextInput("régi-jelmondat")
        verify { controller.setImportPassphrase("régi-jelmondat") }

        state.value = state.value.copy(importPassphrase = "régi-jelmondat")
        text(str(R.string.backup_unlock)).performScrollTo().assertIsEnabled().performClick()
        verify { controller.unlock() }
    }

    @Test
    fun aSettingsOnlyFileSaysSo() {
        state.value = BackupUiState(
            stage = ImportStage.FILE_CHOSEN,
            fileMetadata = METADATA.copy(containsSecrets = false),
        )
        showBackup()
        text(str(R.string.backup_file_without_secrets)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun conflictsCanBeResolvedAllAtOnceOrOneByOne() {
        state.value = PREVIEWED
        showBackup()

        text(plural(R.plurals.backup_ready, 2, 2)).performScrollTo().assertIsDisplayed()
        text(str(R.string.backup_conflicts_title)).performScrollTo().assertIsDisplayed()

        // Every "All: …" chip must be reachable on a phone; the last one used to be pushed off-screen.
        MergeResolution.entries.forEach { resolution ->
            chip(allLabel(resolution)).performScrollTo().assertIsDisplayed().performClick()
            verify { controller.setDefaultResolution(resolution) }
        }

        chip(str(R.string.backup_replace)).performScrollTo().assertIsDisplayed().performClick()
        verify { controller.setResolution("Számlázó", MergeResolution.REPLACE) }
        chip(str(R.string.backup_skip)).performScrollTo().assertIsDisplayed().performClick()
        verify { controller.setResolution("Számlázó", MergeResolution.SKIP) }
        text(str(R.string.backup_will_be_named, "Számlázó (2)")).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun eachRowSaysWhatItsChoiceWillDo() {
        state.value = PREVIEWED.copy(
            decisions = listOf(
                MergeDecision("Számlázó", true, MergeResolution.REPLACE, "Számlázó"),
                MergeDecision("Raktár", true, MergeResolution.SKIP, "Raktár"),
            ),
        )
        showBackup()

        text(str(R.string.backup_will_replace)).performScrollTo().assertIsDisplayed()
        text(str(R.string.backup_will_be_skipped)).performScrollTo().assertIsDisplayed()
        text(plural(R.plurals.backup_ready, 1, 1)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun importAndStartOverAskTheController() {
        state.value = PREVIEWED
        showBackup()

        scrollTap(str(R.string.backup_import_now))
        scrollTap(str(R.string.backup_start_over))
        verify { controller.import() }
        verify { controller.startOver() }
    }

    @Test
    fun aFileWithNothingImportableCannotBeImported() {
        state.value = BackupUiState(
            stage = ImportStage.PREVIEWED,
            decisions = listOf(MergeDecision("Számlázó", true, MergeResolution.SKIP, "Számlázó")),
        )
        showBackup()
        text(str(R.string.backup_import_now)).performScrollTo().assertIsNotEnabled()

        state.value = BackupUiState(stage = ImportStage.PREVIEWED)
        text(str(R.string.backup_nothing_inside)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theOutcomeListsWhatHappenedAndWhatIsMissing() {
        state.value = BackupUiState(
            stage = ImportStage.DONE,
            outcome = ImportOutcome(
                connectionsImported = 2,
                connectionsReplaced = 1,
                connectionsSkipped = 1,
                savedQueriesImported = 4,
                keysImported = 1,
                keysWithoutMaterial = 2,
                connectionsMissingKey = 1,
            ),
        )
        showBackup()

        text(str(R.string.backup_import_done, 2, 1, 1, 4)).performScrollTo().assertIsDisplayed()
        text(str(R.string.backup_import_keys, 1)).performScrollTo().assertIsDisplayed()
        text(str(R.string.backup_import_keys_absent, 2)).performScrollTo().assertIsDisplayed()
        text(plural(R.plurals.backup_import_missing_key, 1, 1)).performScrollTo().assertIsDisplayed()
        scrollTap(str(R.string.backup_start_over))
        verify { controller.startOver() }
    }

    @Test
    fun aProblemIsShownAndCanBeDismissed() {
        state.value = BackupUiState(problem = BackupProblem.WrongPassphrase)
        showBackup()

        text(str(R.string.backup_error_wrong_passphrase)).assertIsDisplayed()
        // "Mégse" is also the back arrow's description; the problem card's button is the one with text.
        compose.onNode(hasText(str(R.string.cancel))).performClick()
        verify { controller.dismissProblem() }

        state.value = BackupUiState(problem = BackupProblem.FutureVersion(3, 2))
        text(str(R.string.backup_error_future_version, 3, 2)).assertIsDisplayed()
        state.value = BackupUiState(problem = BackupProblem.NotABackup)
        text(str(R.string.backup_error_not_a_backup)).assertIsDisplayed()
    }

    private fun chip(label: String) = compose.onNode(hasText(label) and isSelectable())

    private fun allLabel(resolution: MergeResolution) = str(
        when (resolution) {
            MergeResolution.KEEP_BOTH -> R.string.backup_all_keep_both
            MergeResolution.REPLACE -> R.string.backup_all_replace
            MergeResolution.SKIP -> R.string.backup_all_skip
        },
    )

    private fun hasSetText() = androidx.compose.ui.test.hasSetTextAction()

    private companion object {
        const val GOOD = "tavasz-kert-hordó-vonat-kilenc"

        val METADATA = BackupMetadata(
            formatVersion = 1,
            app = "SQLPulse",
            appVersion = "0.2.0",
            createdAtEpochMs = 1_765_000_000_000,
            containsSecrets = true,
            connectionCount = 3,
            sshKeyCount = 1,
            certificateCount = 0,
            savedQueryCount = 5,
        )

        val PREVIEWED = BackupUiState(
            stage = ImportStage.PREVIEWED,
            fileMetadata = METADATA,
            decisions = listOf(
                MergeDecision("Számlázó", true, MergeResolution.KEEP_BOTH, "Számlázó (2)"),
                MergeDecision("Raktár", false, MergeResolution.KEEP_BOTH, "Raktár"),
            ),
        )
    }
}
