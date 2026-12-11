package hu.laurel.sqlpulse.net

import android.content.Context
import android.net.ConnectivityManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetwork

/**
 * The default-network callback, driven through Robolectric's ConnectivityManager: registered on
 * the first collector, unregistered a while after the last, and translated into transitions.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class NetworkWatcherTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val shadow = shadowOf(manager)

    private fun callbacks() = shadow.networkCallbacks

    @Test
    fun `transitions are reported, not states, and the callback goes when nobody listens`() = runTest(UnconfinedTestDispatcher()) {
        val watcher = NetworkWatcher(context, backgroundScope)
        assertTrue("nothing registered before a collector", callbacks().isEmpty())

        val changes = mutableListOf<NetworkChange>()
        val job = launch { watcher.changes.toList(changes) }
        runCurrent()
        val callback = callbacks().single()

        val wifi = ShadowNetwork.newInstance(100)
        val mobile = ShadowNetwork.newInstance(200)
        callback.onAvailable(wifi)
        callback.onAvailable(wifi)
        callback.onAvailable(mobile)
        callback.onLost(mobile)
        callback.onLost(mobile)
        callback.onAvailable(wifi)
        runCurrent()

        assertEquals(
            listOf(NetworkChange.CAME_UP, NetworkChange.SWITCHED, NetworkChange.LOST, NetworkChange.CAME_UP),
            changes,
        )
        assertEquals(NetworkStatus.Available(wifi.networkHandle), watcher.state.value)

        job.cancel()
        advanceTimeBy(4_000)
        runCurrent()
        assertEquals("kept a little past the last collector", 1, callbacks().size)
        advanceTimeBy(2_000)
        runCurrent()
        assertTrue(callbacks().isEmpty())
    }
}
