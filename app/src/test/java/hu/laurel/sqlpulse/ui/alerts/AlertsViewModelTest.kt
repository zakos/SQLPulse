package hu.laurel.sqlpulse.ui.alerts

import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.data.alerts.AlertCatalog
import hu.laurel.sqlpulse.data.alerts.AlertMonitor
import hu.laurel.sqlpulse.data.alerts.AlertNotifier
import hu.laurel.sqlpulse.data.alerts.AlertRulesRepository
import hu.laurel.sqlpulse.data.alerts.AlertState
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.schema.MetricId
import hu.laurel.sqlpulse.data.sql.SqlSessionManager
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.awaitUntil
import hu.laurel.sqlpulse.testing.clearForTest
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The alert rules sheet over the real rule store: rules per connection and engine, a saved change
 * coming back, the monitor's state for this connection only, nothing for SQLite or without a
 * session, and the notification permission.
 */
@RunWith(RobolectricTestRunner::class)
class AlertsViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val session = MutableStateFlow<SqlSessionState>(SqlSessionState.Closed)
    private val sessions = mockk<SqlSessionManager> { every { state } returns session }
    private val rules = AlertRulesRepository(ApplicationProvider.getApplicationContext())
    private val status = MutableStateFlow(AlertMonitor.Status())
    private val monitor = mockk<AlertMonitor> { every { status } returns this@AlertsViewModelTest.status }
    private var canNotify = true
    private val notifier = mockk<AlertNotifier> { every { canNotify() } answers { canNotify } }
    private var vm: AlertsViewModel? = null

    // A connection id no other test uses: the rule store is a process-wide DataStore.
    private val billing = ConnectionEntity(
        id = 9_001, name = "billing", color = "Red", useSshTunnel = false, sshHost = "", sshUser = "",
        sshKeyId = null, dbHost = "db", database = "app", dbUser = "app", engine = DatabaseEngine.POSTGRESQL.name,
    )

    @After
    fun tearDown() {
        vm?.clearForTest()
    }

    private fun kotlinx.coroutines.test.TestScope.sheet(): AlertsViewModel {
        val created = AlertsViewModel(sessions, rules, monitor, notifier).also { vm = it }
        backgroundScope.launch { created.uiState.collect {} }
        runCurrent()
        return created
    }

    @Test
    fun `the open connection's rules are listed, start off, and a saved change comes back`() = runTest(main.dispatcher) {
        val vm = sheet()
        assertNull(vm.uiState.value.connectionName)

        session.value = SqlSessionState.Ready(billing, "16")
        awaitUntil { vm.uiState.value.rules.isNotEmpty() }
        val state = vm.uiState.value
        assertEquals("billing", state.connectionName)
        assertEquals(DatabaseEngine.POSTGRESQL, state.engine)
        assertEquals(AlertCatalog.defaultRules(DatabaseEngine.POSTGRESQL).map { it.metric }, state.rules.map { it.metric })

        val rule = state.rules.first()
        vm.save(rule.copy(enabled = true, threshold = rule.threshold + 1))
        awaitUntil(message = "the saved rule") { vm.uiState.value.rules.first().enabled }
        assertEquals(rule.threshold + 1, vm.uiState.value.rules.first().threshold, 0.0001)

        vm.save(rule)
        awaitUntil(message = "the rule switched off again") { !vm.uiState.value.rules.first().enabled }
    }

    @Test
    fun `the monitor's state shows only for the connection it watches`() = runTest(main.dispatcher) {
        val vm = sheet()
        session.value = SqlSessionState.Ready(billing, "16")
        awaitUntil { vm.uiState.value.rules.isNotEmpty() }

        status.value = AlertMonitor.Status(connectionId = 1, states = mapOf(MetricId.THREADS_RUNNING to AlertState(streak = 2)))
        runCurrent()
        assertTrue(vm.uiState.value.states.isEmpty())
        status.value = AlertMonitor.Status(connectionId = billing.id, states = mapOf(MetricId.THREADS_RUNNING to AlertState(streak = 2)))
        runCurrent()
        assertEquals(2, vm.uiState.value.states.getValue(MetricId.THREADS_RUNNING).streak)
    }

    @Test
    fun `a SQLite file has no alerts, and a save without a session goes nowhere`() = runTest(main.dispatcher) {
        val vm = sheet()
        vm.save(AlertCatalog.defaultRules(DatabaseEngine.MYSQL).first().copy(enabled = true))
        session.value = SqlSessionState.Ready(billing.copy(engine = DatabaseEngine.SQLITE.name), null)
        runCurrent()
        assertEquals(AlertsUiState(), vm.uiState.value)
    }

    @Test
    fun `the notification permission is read again when asked`() = runTest(main.dispatcher) {
        canNotify = false
        val vm = sheet()
        assertFalse(vm.uiState.value.notificationsAllowed)
        canNotify = true
        vm.refreshPermission()
        runCurrent()
        assertTrue(vm.uiState.value.notificationsAllowed)
    }
}
