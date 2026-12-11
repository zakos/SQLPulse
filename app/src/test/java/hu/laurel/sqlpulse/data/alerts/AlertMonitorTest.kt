package hu.laurel.sqlpulse.data.alerts

import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.schema.MetricId
import hu.laurel.sqlpulse.data.schema.MySqlPulse
import hu.laurel.sqlpulse.data.schema.ServerRepository
import hu.laurel.sqlpulse.data.schema.ServerSample
import hu.laurel.sqlpulse.data.sql.SqlSessionManager
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import hu.laurel.sqlpulse.data.sql.dialect.MissingPrivilegeException
import hu.laurel.sqlpulse.security.LockManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The alert loop on virtual time, against a scripted server: it samples only with a live
 * session, an enabled rule and an unlocked app, fires after the sustain count, and stops for good
 * on a missing privilege or a closed session.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AlertMonitorTest {

    private val connection = ConnectionEntity(
        id = 4, name = "billing", color = "Red", sshHost = "h", sshUser = "u", sshKeyId = null,
        dbHost = "d", database = "app", dbUser = "u",
    )
    private val state = MutableStateFlow<SqlSessionState>(SqlSessionState.Closed)
    private val sessions = mockk<SqlSessionManager> {
        every { state } returns this@AlertMonitorTest.state
        every { queryTimeoutSeconds() } returns 30
    }
    private val samples = AtomicInteger(0)

    /** Threads_running per sample; uptime grows unless [restartAt] says otherwise. */
    private var threadsRunning: (Int) -> Long = { 20 }
    private var restartAt = -1
    private var failure: (Int) -> Exception? = { null }
    private val server = mockk<ServerRepository> {
        every { pulse } returns MySqlPulse
        coEvery { sample() } answers {
            val n = samples.incrementAndGet()
            failure(n)?.let { throw it }
            ServerSample(
                takenAtMs = n * 30_000L,
                uptimeSeconds = if (restartAt in 1..n) (n - restartAt + 1).toLong() else 10_000L + n * 30,
                values = mapOf("Threads_running" to threadsRunning(n), "Threads_connected" to 5L, "Queries" to n * 100L),
            )
        }
    }
    private val threadsRule = AlertRule(MetricId.THREADS_RUNNING, threshold = 8.0, sustainSamples = 3, enabled = true)
    private val rules = MutableStateFlow(AlertCatalog.defaultRules(DatabaseEngine.MYSQL))
    private val rulesRepository = mockk<AlertRulesRepository> { every { rules(any(), any()) } returns this@AlertMonitorTest.rules }
    private val notifier = mockk<AlertNotifier>(relaxed = true)
    private val locked = MutableStateFlow(false)
    private val lock = mockk<LockManager> { every { locked } returns this@AlertMonitorTest.locked }

    private fun TestScope.monitor() = AlertMonitor(sessions, server, rulesRepository, notifier, lock, backgroundScope).also {
        it.start()
        runCurrent()
    }

    private fun TestScope.samplesFor(count: Int) {
        // The first sample is taken at once, then one every interval.
        repeat(count) {
            runCurrent()
            advanceTimeBy(AlertMonitor.INTERVAL_MS)
        }
        runCurrent()
    }

    private fun enable() {
        rules.value = rules.value.map { if (it.metric == MetricId.THREADS_RUNNING) threadsRule else it }
    }

    @Test
    fun `with every rule off nothing is sampled`() = runTest {
        val monitor = monitor()
        state.value = SqlSessionState.Ready(connection, "8.0")
        samplesFor(5)
        assertEquals(0, samples.get())
        assertEquals(AlertMonitor.Status(connectionId = 4), monitor.status.value)
    }

    @Test
    fun `a value over the threshold for the sustain count notifies once`() = runTest {
        enable()
        val monitor = monitor()
        state.value = SqlSessionState.Ready(connection, "8.0")
        runCurrent()
        assertTrue(monitor.status.value.watching)

        // Sample 1 only primes the rate; samples 2, 3 and 4 are the three over the threshold.
        samplesFor(2)
        verify(exactly = 0) { notifier.notify(any(), any(), any(), any()) }
        samplesFor(1)
        verify(exactly = 1) { notifier.notify(4, "billing", DatabaseEngine.MYSQL, match { it.rule.metric == MetricId.THREADS_RUNNING && it.value == 20.0 }) }
        assertTrue(monitor.status.value.states.getValue(MetricId.THREADS_RUNNING).firing)

        samplesFor(3)
        verify(exactly = 1) { notifier.notify(any(), any(), any(), any()) }
    }

    @Test
    fun `a calm server never notifies, and a restart starts the count again`() = runTest {
        enable()
        threadsRunning = { n -> if (n >= 3) 20 else 1 }
        restartAt = 5
        monitor()
        state.value = SqlSessionState.Ready(connection, "8.0")
        // Over at samples 3 and 4, then the restart at 5 clears the streak; 6 and 7 are over again.
        samplesFor(6)
        verify(exactly = 0) { notifier.notify(any(), any(), any(), any()) }
        samplesFor(1)
        verify(exactly = 1) { notifier.notify(any(), any(), any(), any()) }
    }

    @Test
    fun `nothing is sampled while the app is locked`() = runTest {
        enable()
        locked.value = true
        monitor()
        state.value = SqlSessionState.Ready(connection, "8.0")
        samplesFor(4)
        assertEquals(0, samples.get())
        locked.value = false
        samplesFor(1)
        assertTrue(samples.get() > 0)
    }

    @Test
    fun `a failed sample is skipped but a missing privilege ends the watching`() = runTest {
        enable()
        failure = { n -> if (n == 2) IOException("tunnel hiccup") else null }
        monitor()
        state.value = SqlSessionState.Ready(connection, "8.0")
        samplesFor(3)
        assertEquals(4, samples.get())

        failure = { MissingPrivilegeException("PROCESS") }
        samplesFor(1)
        val after = samples.get()
        samplesFor(5)
        assertEquals("no asking again after a refusal", after, samples.get())
    }

    @Test
    fun `closing the session ends the loop and clears the status`() = runTest {
        enable()
        val monitor = monitor()
        state.value = SqlSessionState.Ready(connection, "8.0")
        samplesFor(2)
        state.value = SqlSessionState.Closed
        runCurrent()
        val after = samples.get()
        samplesFor(5)
        assertEquals(after, samples.get())
        assertEquals(AlertMonitor.Status(), monitor.status.value)
        assertFalse(monitor.status.value.watching)
        coVerify(exactly = after) { server.sample() }
    }

    @Test
    fun `an engine without alerts is never sampled`() = runTest {
        enable()
        monitor()
        state.value = SqlSessionState.Ready(connection.copy(engine = "SQLITE"), null)
        samplesFor(4)
        assertEquals(0, samples.get())
    }
}
