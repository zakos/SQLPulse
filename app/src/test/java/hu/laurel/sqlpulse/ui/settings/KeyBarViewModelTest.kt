package hu.laurel.sqlpulse.ui.settings

import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.data.query.EditorPrefsRepository
import hu.laurel.sqlpulse.data.query.KeyBar
import hu.laurel.sqlpulse.data.query.KeyBarConfig
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.awaitUntil
import hu.laurel.sqlpulse.testing.clearForTest
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The key bar settings over the real DataStore: moving and hiding keys, taps that come faster
 * than the store answers, and the reset. The store is process-wide, so the test ends on a reset.
 */
@RunWith(RobolectricTestRunner::class)
class KeyBarViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    @Test
    fun `keys move and hide, quick taps all count, and reset brings the shipped bar back`() = runTest(main.dispatcher) {
        val vm = KeyBarViewModel(EditorPrefsRepository(ApplicationProvider.getApplicationContext()))
        backgroundScope.launch { vm.config.collect {} }
        try {
            vm.reset()
            awaitUntil { vm.config.value == KeyBarConfig.DEFAULT }
            val third = KeyBar.DEFAULT_ORDER[2]

            vm.move(third, -1)
            awaitUntil(message = "one place up") { vm.config.value.order.indexOf(third) == 1 }

            // Two taps before the store has answered the first: both are applied.
            vm.move(third, 1)
            vm.move(third, 1)
            awaitUntil(message = "two places down") { vm.config.value.order.indexOf(third) == 3 }

            vm.setShown(third, false)
            awaitUntil { third in vm.config.value.hidden }
            vm.setShown(third, true)
            awaitUntil { third !in vm.config.value.hidden }
            assertTrue(KeyBar.entries(vm.config.value).all { it.second })
        } finally {
            vm.reset()
            awaitUntil(message = "the shipped bar") { vm.config.value == KeyBarConfig.DEFAULT }
            assertEquals(KeyBar.DEFAULT_ORDER, vm.config.value.order)
            vm.clearForTest()
        }
    }
}
