package hu.laurel.sqlpulse.ui.pulse

import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.schema.MetricId
import hu.laurel.sqlpulse.data.schema.MySqlPulse
import hu.laurel.sqlpulse.data.schema.ServerRepository
import hu.laurel.sqlpulse.data.schema.ServerSample
import hu.laurel.sqlpulse.data.sql.SqlSessionManager
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.data.sql.dialect.MissingPrivilegeException
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.clearForTest
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.util.ArrayDeque
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Pulse on virtual time: nothing to show from one sample, rates from the second, the interval
 * setting deciding when the server is asked, failures keeping the lines, a restart starting them
 * over, a refused permission stopping the loop, and the session going away stopping it too.
 */
class PulseViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val session = MutableStateFlow<SqlSessionState>(SqlSessionState.Closed)
    private val sessions = mockk<SqlSessionManager> { every { state } returns session }
    private val samples = ArrayDeque<() -> ServerSample>()
    private val server = mockk<ServerRepository> {
        every { pulse } returns MySqlPulse
        coEvery { sample() } answers { samples.poll()?.invoke() ?: error("no sample scripted") }
    }
    private var vm: PulseViewModel? = null

    private val connection = ConnectionEntity(
        id = 1, name = "db", color = "Blue", useSshTunnel = false, sshHost = "", sshUser = "",
        sshKeyId = null, dbHost = "db", database = "app", dbUser = "app",
    )

    @After
    fun tearDown() {
        vm?.clearForTest()
    }

    /**
     * runTest drains the scheduler once the body returns, and the sampling loop never runs dry, so
     * the loop is stopped first — as leaving the screen does.
     */
    private fun pulseTest(body: suspend TestScope.() -> Unit) = runTest(main.dispatcher) {
        try {
            body()
        } finally {
            vm?.stop()
        }
    }

    private fun sample(atMs: Long, uptime: Long, queries: Long, running: Long = 2) =
        ServerSample(atMs, uptime, mapOf("Queries" to queries, "Threads_running" to running))

    private fun script(vararg next: ServerSample) = next.forEach { s -> samples.add { s } }

    private fun TestScope.connected(): PulseViewModel {
        val created = PulseViewModel(server, sessions).also { vm = it }
        session.value = SqlSessionState.Ready(connection, "8.0")
        runCurrent()
        return created
    }

    private fun PulseViewModel.tile(id: MetricId) = uiState.value.metrics.first { it.id == id }

    @Test
    fun `the first sample shows nothing, the second shows rates, and lines grow each interval`() = pulseTest {
        script(sample(0, 100, 1_000), sample(5_000, 105, 1_500), sample(10_000, 110, 2_500, running = 4))
        val vm = connected()
        assertTrue(vm.uiState.value.connected)

        vm.start()
        runCurrent()
        assertFalse(vm.uiState.value.live)
        assertTrue(vm.uiState.value.metrics.isEmpty())

        advanceTimeBy(PulseInterval.NORMAL.millis)
        runCurrent()
        assertTrue(vm.uiState.value.live)
        assertEquals(100.0, vm.tile(MetricId.QUERIES).series.latest!!, 0.001)

        advanceTimeBy(PulseInterval.NORMAL.millis)
        runCurrent()
        assertEquals(listOf(100.0, 200.0), vm.tile(MetricId.QUERIES).series.points)
        assertEquals(listOf(2.0, 4.0), vm.tile(MetricId.THREADS_RUNNING).series.points)
        coVerify(exactly = 3) { server.sample() }
    }

    @Test
    fun `the interval decides when the server is asked, and start twice runs one loop`() = pulseTest {
        repeat(10) { i -> script(sample(i * 1_000L, 100L + i, 1_000L * i)) }
        val vm = connected()
        vm.setInterval(PulseInterval.SLOW)
        vm.start()
        vm.start()
        runCurrent()
        advanceTimeBy(PulseInterval.SLOW.millis - 1)
        runCurrent()
        coVerify(exactly = 1) { server.sample() }
        advanceTimeBy(1)
        runCurrent()
        coVerify(exactly = 2) { server.sample() }

        vm.setInterval(PulseInterval.FAST)
        advanceTimeBy(PulseInterval.SLOW.millis)
        runCurrent()
        // The delay already running finishes at the old pace; the next ones use the new one.
        coVerify(atLeast = 3) { server.sample() }
        val before = samples.size
        advanceTimeBy(PulseInterval.FAST.millis * 2)
        runCurrent()
        assertEquals(before - 2, samples.size)
    }

    @Test
    fun `stop ends the loop, and the screen asks nothing while it is away`() = pulseTest {
        script(sample(0, 100, 0), sample(5_000, 105, 500))
        val vm = connected()
        vm.start()
        runCurrent()
        vm.stop()
        advanceTimeBy(PulseInterval.SLOW.millis * 4)
        runCurrent()
        coVerify(exactly = 1) { server.sample() }
    }

    @Test
    fun `a failed sample keeps the lines and shows the error until the next good one`() = pulseTest {
        script(sample(0, 100, 0), sample(5_000, 105, 500))
        samples.add { throw IOException("tunnel hiccup") }
        script(sample(15_000, 115, 1_500))
        val vm = connected()
        vm.start()
        runCurrent()
        advanceTimeBy(PulseInterval.NORMAL.millis)
        runCurrent()
        val line = vm.tile(MetricId.QUERIES).series

        advanceTimeBy(PulseInterval.NORMAL.millis)
        runCurrent()
        assertEquals("tunnel hiccup", vm.uiState.value.error)
        assertEquals(line, vm.tile(MetricId.QUERIES).series)

        advanceTimeBy(PulseInterval.NORMAL.millis)
        runCurrent()
        assertNull(vm.uiState.value.error)
        assertEquals(listOf(100.0, 100.0), vm.tile(MetricId.QUERIES).series.points)
    }

    @Test
    fun `a restart starts the lines over and the first sample after it is the new baseline`() = pulseTest {
        script(
            sample(0, 100, 0, running = 1),
            sample(5_000, 105, 500, running = 2),
            sample(10_000, 3, 50, running = 3),
            sample(15_000, 8, 550, running = 4),
        )
        val vm = connected()
        vm.start()
        runCurrent()
        advanceTimeBy(PulseInterval.NORMAL.millis)
        runCurrent()
        assertEquals(listOf(100.0), vm.tile(MetricId.QUERIES).series.points)

        advanceTimeBy(PulseInterval.NORMAL.millis)
        runCurrent()
        assertTrue(vm.uiState.value.connected)
        assertTrue("no rate across a restart", vm.tile(MetricId.QUERIES).series.points.isEmpty())
        assertEquals("the old line is gone", listOf(3.0), vm.tile(MetricId.THREADS_RUNNING).series.points)

        advanceTimeBy(PulseInterval.NORMAL.millis)
        runCurrent()
        assertEquals(
            "the sample taken after the restart counts as the baseline, so the next interval has a rate",
            listOf(100.0),
            vm.tile(MetricId.QUERIES).series.points,
        )
    }

    @Test
    fun `a refused permission stops sampling and names it`() = pulseTest {
        samples.add { throw MissingPrivilegeException("VIEW SERVER STATE") }
        val vm = connected()
        vm.start()
        runCurrent()
        assertEquals("VIEW SERVER STATE", vm.uiState.value.missingPrivilege)
        advanceTimeBy(PulseInterval.SLOW.millis * 3)
        runCurrent()
        coVerify(exactly = 1) { server.sample() }
    }

    @Test
    fun `losing the session stops the loop and clears the tiles, keeping the interval`() = pulseTest {
        script(sample(0, 100, 0), sample(5_000, 105, 500))
        val vm = connected()
        vm.setInterval(PulseInterval.FAST)
        vm.start()
        runCurrent()
        advanceTimeBy(PulseInterval.FAST.millis)
        runCurrent()
        assertTrue(vm.uiState.value.live)

        session.value = SqlSessionState.Lost(connection, rolledBackTransaction = false)
        runCurrent()
        assertEquals(PulseUiState(interval = PulseInterval.FAST), vm.uiState.value)
        advanceTimeBy(PulseInterval.SLOW.millis)
        runCurrent()
        coVerify(exactly = 2) { server.sample() }
    }
}
