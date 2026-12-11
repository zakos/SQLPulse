package hu.laurel.sqlpulse.ui.diagnostics

import hu.laurel.sqlpulse.data.diagnostics.DiagnosticsSection
import hu.laurel.sqlpulse.data.schema.ServerRepository
import hu.laurel.sqlpulse.data.sql.SqlFailures
import hu.laurel.sqlpulse.data.sql.SqlSessionManager
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.testing.LiveSqlite
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.awaitUntil
import hu.laurel.sqlpulse.testing.clearForTest
import io.mockk.every
import io.mockk.mockk
import java.sql.SQLException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The bug report: what it says with and without a live session, the last connection error, the
 * copied mark — and that nothing the user typed (names, paths, data) gets into it.
 */
@RunWith(RobolectricTestRunner::class)
class DiagnosticsViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private lateinit var live: LiveSqlite
    private val created = mutableListOf<DiagnosticsViewModel>()

    @Before
    fun setUp() {
        live = LiveSqlite()
    }

    @After
    fun tearDown() {
        created.forEach { it.clearForTest() }
        live.close()
    }

    private fun TestScope.report(sessions: SqlSessionManager = live.sessions): DiagnosticsViewModel {
        val vm = DiagnosticsViewModel(live.context, sessions, ServerRepository(sessions)).also(created::add)
        awaitUntil(message = "the report") { !vm.uiState.value.loading }
        return vm
    }

    @Test
    fun `a live file connection is described by what it is, never by name, path or data`() = runTest(main.dispatcher) {
        val connection = live.connect(live.save("secret-ledger"))
        val vm = report()
        val state = vm.uiState.value
        assertTrue(state.connected)
        val report = state.report!!
        assertTrue(report.linesIn(DiagnosticsSection.CONNECTION).isNotEmpty())
        val text = report.asText()
        listOf("secret-ledger", live.file(connection).absolutePath, "Budapest", "Anna").forEach {
            assertFalse("the report must not say $it:\n$text", text.contains(it))
        }
    }

    @Test
    fun `without a session the report covers the app and the device only`() = runTest(main.dispatcher) {
        val vm = report()
        assertFalse(vm.uiState.value.connected)
        val report = vm.uiState.value.report!!
        assertTrue(report.linesIn(DiagnosticsSection.APP).isNotEmpty())
        assertTrue(report.linesIn(DiagnosticsSection.CONNECTION).isEmpty())
        assertTrue(report.linesIn(DiagnosticsSection.SERVER).isEmpty())

        vm.markCopied()
        assertTrue(vm.uiState.value.copied)
        vm.refresh()
        runCurrent()
        awaitUntil { !vm.uiState.value.loading }
        assertFalse("a new report has not been copied yet", vm.uiState.value.copied)
    }

    @Test
    fun `the last connection error is in the report, without the server's own words`() = runTest(main.dispatcher) {
        val failure = SqlFailures.of(SQLException("Access denied for user 'payroll_admin'@'10.1.2.3'", "28000", 1045))
        val sessions = mockk<SqlSessionManager>(relaxed = true) {
            every { state } returns MutableStateFlow(SqlSessionState.Failed("denied", failure = failure))
            every { currentConnection() } returns null
        }
        val vm = report(sessions)
        val report = vm.uiState.value.report!!
        assertTrue(report.linesIn(DiagnosticsSection.LAST_ERROR).isNotEmpty())
        val text = report.asText()
        assertTrue(text, text.contains("1045"))
        assertFalse(text, text.contains("payroll_admin"))
        assertFalse(text, text.contains("10.1.2.3"))
    }
}
