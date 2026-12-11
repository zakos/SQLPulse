package hu.laurel.sqlpulse.security

import hu.laurel.sqlpulse.data.export.ExportManager
import hu.laurel.sqlpulse.data.settings.Settings
import hu.laurel.sqlpulse.data.settings.SettingsRepository
import hu.laurel.sqlpulse.data.snapshot.SnapshotVault
import hu.laurel.sqlpulse.ssh.TunnelManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The idle lock of §6 on virtual time: what restarts the timer, and what locking tears down. */
@OptIn(ExperimentalCoroutinesApi::class)
class LockManagerTest {

    private val tunnel = mockk<TunnelManager>(relaxed = true)
    private val exports = mockk<ExportManager>(relaxed = true)
    private val snapshots = mockk<SnapshotVault>(relaxed = true)
    private val settings = mockk<SettingsRepository> { every { settings } returns flowOf(Settings(autoLockMinutes = 5)) }

    private fun TestScope.manager() = LockManager(tunnel, settings, exports, snapshots, backgroundScope)

    private val minute = 60_000L

    @Test
    fun `the app locks after the configured idle minutes and tears everything down`() = runTest {
        val lock = manager()
        lock.onUserInteraction()
        advanceTimeBy(5 * minute - 1)
        runCurrent()
        assertFalse(lock.locked.value)

        advanceTimeBy(2)
        runCurrent()
        assertTrue(lock.locked.value)
        verify(exactly = 1) { tunnel.disconnect() }
        verify(exactly = 1) { exports.clearExports() }
        verify(exactly = 1) { snapshots.clear() }
    }

    @Test
    fun `every interaction starts the wait again`() = runTest {
        val lock = manager()
        lock.onUserInteraction()
        repeat(4) {
            advanceTimeBy(4 * minute)
            runCurrent()
            lock.onUserInteraction()
        }
        assertFalse(lock.locked.value)
        advanceTimeBy(5 * minute + 1)
        runCurrent()
        assertTrue(lock.locked.value)
    }

    @Test
    fun `nothing happens without a first interaction, and a locked app stays locked until unlocked`() = runTest {
        val lock = manager()
        advanceTimeBy(60 * minute)
        runCurrent()
        assertFalse("the timer starts with the first touch", lock.locked.value)

        lock.lock()
        assertTrue(lock.locked.value)
        lock.onUserInteraction()
        advanceTimeBy(60 * minute)
        runCurrent()
        verify(exactly = 1) { tunnel.disconnect() }

        lock.unlock()
        assertFalse(lock.locked.value)
        advanceTimeBy(5 * minute + 1)
        runCurrent()
        assertTrue("unlocking starts the timer again", lock.locked.value)
        verify(exactly = 2) { tunnel.disconnect() }
    }

    @Test
    fun `locking by hand cancels the pending timer`() = runTest {
        val lock = manager()
        lock.onUserInteraction()
        lock.lock()
        lock.unlock()
        advanceTimeBy(4 * minute)
        runCurrent()
        assertFalse(lock.locked.value)
        verify(exactly = 1) { tunnel.disconnect() }
    }
}
