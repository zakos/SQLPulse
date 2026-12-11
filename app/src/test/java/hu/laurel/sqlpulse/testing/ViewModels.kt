package hu.laurel.sqlpulse.testing

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/**
 * Puts a [StandardTestDispatcher] where `viewModelScope` looks for the main thread, and takes it
 * away again. Pass [dispatcher] to `runTest`, so the test body and the view model share a clock.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(val dispatcher: TestDispatcher = StandardTestDispatcher()) : TestWatcher() {
    override fun starting(description: Description) = Dispatchers.setMain(dispatcher)
    override fun finished(description: Description) = Dispatchers.resetMain()
}

/**
 * Runs the main-thread work that is due until [condition] holds, waiting in real time for work on
 * other threads (JDBC on Dispatchers.IO, Room's executors) to hand its result back.
 *
 * Virtual time does not move: a `delay` in the view model stays pending until the test advances
 * the clock itself, which is what lets a test look at an undo window before it closes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.awaitUntil(timeoutMs: Long = 15_000, message: String = "condition", condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (true) {
        runCurrent()
        if (condition()) return
        if (System.currentTimeMillis() > deadline) throw AssertionError("timed out waiting for $message")
        Thread.sleep(5)
    }
}

/**
 * Lets work on other threads land for a moment when there is no state to wait for — the proof
 * that something did *not* happen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.settle(millis: Long = 300) {
    val until = System.currentTimeMillis() + millis
    while (System.currentTimeMillis() < until) {
        runCurrent()
        Thread.sleep(5)
    }
    runCurrent()
}

/** Clears the view model the way leaving its screen does: `onCleared`, and its scope cancelled. */
fun ViewModel.clearForTest() {
    ViewModelStore().apply { put("vm", this@clearForTest) }.clear()
}
