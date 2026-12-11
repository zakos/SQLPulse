package hu.laurel.sqlpulse.ui.flows

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.diagnostics.DiagnosticsField
import hu.laurel.sqlpulse.data.diagnostics.DiagnosticsLine
import hu.laurel.sqlpulse.data.diagnostics.DiagnosticsReport
import hu.laurel.sqlpulse.data.diagnostics.DiagnosticsValue
import hu.laurel.sqlpulse.ui.diagnostics.DiagnosticsController
import hu.laurel.sqlpulse.ui.diagnostics.DiagnosticsScreenContent
import hu.laurel.sqlpulse.ui.diagnostics.DiagnosticsUiState
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test

class DiagnosticsFlowTest : FlowTest() {

    private val state = MutableStateFlow(DiagnosticsUiState())
    private val controller = mockk<DiagnosticsController>(relaxed = true) {
        every { uiState } returns state
    }
    private var backs = 0

    private fun showScreen() = show { DiagnosticsScreenContent(onBack = { backs++ }, viewModel = controller) }

    private val report = DiagnosticsReport(
        listOf(DiagnosticsLine(DiagnosticsField.APP_VERSION, DiagnosticsValue.Token.of("0.2.0"))),
    )

    @Test
    fun copyWaitsForTheReport() {
        showScreen()
        compose.onNodeWithText(str(R.string.diag_copy)).assertIsNotEnabled()
        state.value = DiagnosticsUiState(report = report, loading = false)
        compose.onNodeWithText(str(R.string.diag_copy)).assertIsEnabled()
    }

    @Test
    fun copyPutsTheShownReportOnTheClipboard() {
        state.value = DiagnosticsUiState(report = report, loading = false, connected = true)
        showScreen()
        compose.onNodeWithText(report.asText()).assertIsDisplayed()
        compose.onNodeWithText(str(R.string.diag_copy)).performClick()
        verify { controller.markCopied() }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(report.asText(), clipboard.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test
    fun saysWhenThereIsNoConnectionAndWhenCopied() {
        state.value = DiagnosticsUiState(report = report, loading = false, connected = false)
        showScreen()
        compose.onNodeWithText(str(R.string.diag_no_connection)).assertExists()
        compose.onNodeWithText(str(R.string.diag_copied)).assertDoesNotExist()
        state.value = state.value.copy(copied = true)
        compose.onNodeWithText(str(R.string.diag_copied)).assertExists()
    }

    @Test
    fun backLeaves() {
        showScreen()
        compose.onNodeWithContentDescription(str(R.string.diag_close)).performClick()
        assertEquals(1, backs)
    }
}
