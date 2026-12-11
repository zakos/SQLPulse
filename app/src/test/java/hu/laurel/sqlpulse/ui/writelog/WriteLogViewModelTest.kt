package hu.laurel.sqlpulse.ui.writelog

import android.content.Intent
import hu.laurel.sqlpulse.data.connection.ConnectionEnvironment
import hu.laurel.sqlpulse.data.db.WriteLogEntity
import hu.laurel.sqlpulse.data.export.ExportFormat
import hu.laurel.sqlpulse.data.export.ExportManager
import hu.laurel.sqlpulse.data.writelog.WriteSource
import hu.laurel.sqlpulse.testing.LiveSqlite
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.awaitUntil
import hu.laurel.sqlpulse.testing.clearForTest
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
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
 * The write log page over the real Room table: filtering by environment, source and text,
 * expanding a row, the retention setting, clearing behind a confirmation, and exporting what is
 * shown (and only that).
 */
@RunWith(RobolectricTestRunner::class)
class WriteLogViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private lateinit var live: LiveSqlite
    private var vm: WriteLogViewModel? = null

    @Before
    fun setUp() {
        live = LiveSqlite()
        runBlocking {
            log(1, "billing", "PRODUCTION", WriteSource.SQL_EDITOR, "UPDATE invoice SET paid = 1 WHERE id = 4")
            log(2, "billing", "PRODUCTION", WriteSource.ROW_EDIT, "UPDATE customer SET name = 'Anna' WHERE id = 1")
            log(3, "scratch", "DEVELOPMENT", WriteSource.CSV_IMPORT, "INSERT INTO tag (label) VALUES ('red')", error = "UNIQUE constraint failed")
        }
    }

    @After
    fun tearDown() {
        vm?.clearForTest()
        live.close()
    }

    private suspend fun log(time: Long, name: String, environment: String, source: WriteSource, statement: String, error: String? = null) {
        live.db.writeLog().insert(
            WriteLogEntity(
                time = time, connectionId = time, connectionName = name, connectionColor = "Blue",
                environment = environment, database = "app", source = source.name, statement = statement,
                affectedRows = if (error == null) 1 else null, outcome = if (error == null) "OK" else "FAILED",
                error = error, durationMs = 3, inTransaction = false,
            ),
        )
    }

    private fun TestScope.page(exports: ExportManager = live.exports): WriteLogViewModel {
        val created = WriteLogViewModel(live.db.writeLog(), live.settings, exports).also { vm = it }
        backgroundScope.launch { created.uiState.collect {} }
        awaitUntil { created.uiState.value.total == 3 }
        return created
    }

    private fun TestScope.state(vm: WriteLogViewModel): WriteLogUiState {
        runCurrent()
        return vm.uiState.value
    }

    @Test
    fun `filters narrow the list and clear together`() = runTest(main.dispatcher) {
        val vm = page()
        assertEquals(3, state(vm).entries.size)

        vm.setEnvironment(ConnectionEnvironment.PRODUCTION)
        assertEquals(2, state(vm).entries.size)
        vm.setSource(WriteSource.ROW_EDIT)
        assertEquals(listOf("UPDATE customer SET name = 'Anna' WHERE id = 1"), state(vm).entries.map { it.statement })
        assertEquals(3, state(vm).total)

        vm.clearFilters()
        vm.setQuery("unique")
        assertEquals("the error text is searched too", listOf("scratch"), state(vm).entries.map { it.connectionName })
        vm.setQuery("BILLING")
        assertEquals(2, state(vm).entries.size)
        vm.clearFilters()
        assertEquals(3, state(vm).entries.size)
        assertNull(state(vm).environment)
        assertEquals("", state(vm).query)
    }

    @Test
    fun `a row expands and collapses`() = runTest(main.dispatcher) {
        val vm = page()
        val id = state(vm).entries.first().id
        vm.toggleExpanded(id)
        assertEquals(setOf(id), state(vm).expanded)
        vm.toggleExpanded(id)
        assertTrue(state(vm).expanded.isEmpty())
    }

    @Test
    fun `retention is stored in the settings and shown back`() = runTest(main.dispatcher) {
        val vm = page()
        vm.setRetentionDays(30)
        awaitUntil { state(vm).retentionDays == 30 }
        assertEquals(30, live.settingsFlow.value.writeLogDays)
    }

    @Test
    fun `clearing asks first, and only a confirmation empties the log`() = runTest(main.dispatcher) {
        val vm = page()
        vm.requestClear()
        assertTrue(state(vm).confirmClear)
        vm.dismissClear()
        assertFalse(state(vm).confirmClear)
        assertEquals(3, state(vm).total)

        vm.requestClear()
        vm.confirmClear()
        awaitUntil { state(vm).total == 0 }
        assertFalse(state(vm).confirmClear)
    }

    @Test
    fun `export shares what the filter shows and is handled once`() = runTest(main.dispatcher) {
        val vm = page()
        vm.setEnvironment(ConnectionEnvironment.DEVELOPMENT)
        runCurrent()
        vm.export(ExportFormat.CSV)
        awaitUntil { state(vm).shareIntent != null }
        val intent = state(vm).shareIntent!!
        assertEquals(Intent.ACTION_SEND, intent.action)
        val uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java)!!
        val csv = live.context.contentResolver.openInputStream(uri)!!.bufferedReader().readText()
        assertTrue(csv, "INSERT INTO tag" in csv)
        assertFalse(csv, "invoice" in csv)

        vm.shareIntentHandled()
        assertNull(state(vm).shareIntent)
    }

    @Test
    fun `a failed export says so instead of sharing`() = runTest(main.dispatcher) {
        val broken = mockk<ExportManager> { coEvery { shareIntent(any(), any(), any(), any(), any()) } throws IOException("disk full") }
        val vm = page(broken)
        vm.export(ExportFormat.JSON)
        awaitUntil { state(vm).exportFailed }
        assertNull(state(vm).shareIntent)
        vm.shareIntentHandled()
        assertFalse(state(vm).exportFailed)
    }
}
