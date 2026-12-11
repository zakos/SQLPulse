package hu.laurel.sqlpulse.ui.flows

import android.content.Intent
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.connection.ConnectionEnvironment
import hu.laurel.sqlpulse.data.db.WriteLogEntity
import hu.laurel.sqlpulse.data.export.ExportFormat
import hu.laurel.sqlpulse.data.writelog.WriteSource
import hu.laurel.sqlpulse.ui.writelog.WriteLogController
import hu.laurel.sqlpulse.ui.writelog.WriteLogScreenContent
import hu.laurel.sqlpulse.ui.writelog.WriteLogUiState
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Test
import org.robolectric.Shadows.shadowOf

class WriteLogFlowTest : FlowTest() {

    private val state = MutableStateFlow(WriteLogUiState(entries = listOf(ENTRY, FAILED), total = 2))
    private val controller = mockk<WriteLogController>(relaxed = true) {
        every { uiState } returns state
    }
    private var backs = 0

    private fun showLog() = show { WriteLogScreenContent(onBack = { backs++ }, viewModel = controller) }

    private fun chip(text: String) = compose.onAllNodes(hasText(text) and isSelectable())

    @Test
    fun theSearchBoxAndTheChipsFilter() {
        showLog()

        compose.onNode(hasSetTextAction()).performTextInput("invoices")
        chip(str(R.string.environment_production_short)).onFirst().performClick()
        chip(str(R.string.writelog_source_result_edit)).onFirst().performScrollTo().performClick()
        // "All" twice: once for the environment, once for the source.
        chip(str(R.string.writelog_filter_all)).onFirst().performClick()
        chip(str(R.string.writelog_filter_all)).onLast().performClick()

        verify { controller.setQuery("invoices") }
        verify { controller.setEnvironment(ConnectionEnvironment.PRODUCTION) }
        verify { controller.setSource(WriteSource.RESULT_EDIT) }
        verify { controller.setEnvironment(null) }
        verify { controller.setSource(null) }
    }

    @Test
    fun theSearchIsClearedWithItsCross() {
        state.update { it.copy(query = "invoices") }
        showLog()

        tapDescribed(str(R.string.writelog_clear_search))
        verify { controller.setQuery("") }
    }

    @Test
    fun anEntryOpensOnATapAndAFailedOneShowsItsError() {
        showLog()

        text(str(R.string.writelog_count, 2, 2)).assertIsDisplayed()
        compose.onNode(hasClickLabel(str(R.string.writelog_expand)) and hasText(ENTRY.statement, substring = true)).performClick()
        verify { controller.toggleExpanded(1) }
        text("Duplicate entry '20416' for key 'PRIMARY'").assertIsDisplayed()
    }

    @Test
    fun anOpenEntryFoldsAndExplainsAnOpenTransaction() {
        state.update { it.copy(expanded = setOf(1L), entries = listOf(ENTRY.copy(inTransaction = true))) }
        showLog()

        text(str(R.string.writelog_in_transaction_note)).assertIsDisplayed()
        compose.onNode(hasClickLabel(str(R.string.writelog_collapse))).performClick()
        verify { controller.toggleExpanded(1) }
    }

    @Test
    fun theMenuExportsAndClearsOnlyAfterAsking() {
        showLog()

        tapDescribed(str(R.string.writelog_more))
        tap(str(R.string.writelog_export_csv))
        tapDescribed(str(R.string.writelog_more))
        tap(str(R.string.writelog_export_json))
        verify { controller.export(ExportFormat.CSV) }
        verify { controller.export(ExportFormat.JSON) }

        tapDescribed(str(R.string.writelog_more))
        tap(str(R.string.writelog_clear))
        verify { controller.requestClear() }
        verify(exactly = 0) { controller.confirmClear() }

        state.update { it.copy(confirmClear = true) }
        inDialog(str(R.string.writelog_clear_title)).assertIsDisplayed()
        inDialog(str(R.string.writelog_clear_confirm)).performClick()
        inDialog(str(R.string.cancel)).performClick()
        verify { controller.confirmClear() }
        verify { controller.dismissClear() }
    }

    @Test
    fun anExportOpensTheShareSheetOnce() {
        showLog()

        state.update { it.copy(shareIntent = Intent(Intent.ACTION_SEND).setType("text/csv")) }
        compose.waitForIdle()

        val started = shadowOf(context as android.app.Application).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, started.action)
        verify { controller.shareIntentHandled() }
    }

    @Test
    fun aFailedExportSays() {
        state.update { it.copy(exportFailed = true) }
        showLog()

        text(str(R.string.writelog_export_failed)).assertIsDisplayed()
    }

    @Test
    fun theRetentionIsChosen() {
        showLog()

        option(plural(R.plurals.writelog_keep_days, 30, 30)).performScrollTo().performClick()
        verify { controller.setRetentionDays(30) }
    }

    @Test
    fun aFilterThatMatchesNothingCanBeCleared() {
        state.update { it.copy(entries = emptyList(), query = "zzz") }
        showLog()

        tap(str(R.string.writelog_no_match_action))
        verify { controller.clearFilters() }
    }

    @Test
    fun anEmptyLogSaysSoAndBackLeaves() {
        state.value = WriteLogUiState()
        showLog()

        text(str(R.string.writelog_empty_title)).assertIsDisplayed()
        compose.onAllNodes(hasText(str(R.string.writelog_no_match_action))).assertCountEquals(0)
        tapDescribed(str(R.string.cancel))
        assertEquals(1, backs)
    }

    private companion object {
        val ENTRY = WriteLogEntity(
            id = 1, time = 1_760_000_000_000, connectionId = 1, connectionName = "Számlázó (éles)",
            connectionColor = "Production", environment = "PRODUCTION", database = "billing", source = WriteSource.SQL_EDITOR.name,
            statement = "UPDATE invoices SET status = 'paid' WHERE id = 20417", affectedRows = 1, outcome = "OK",
            error = null, durationMs = 12, inTransaction = false,
        )
        val FAILED = ENTRY.copy(
            id = 2, source = WriteSource.RESULT_EDIT.name, statement = "INSERT INTO invoices (id) VALUES (20416)",
            affectedRows = null, outcome = "FAILED", error = "Duplicate entry '20416' for key 'PRIMARY'",
        )
    }
}
