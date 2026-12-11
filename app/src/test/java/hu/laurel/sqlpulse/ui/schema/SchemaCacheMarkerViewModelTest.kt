package hu.laurel.sqlpulse.ui.schema

import hu.laurel.sqlpulse.testing.LiveSqlite
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.awaitUntil
import hu.laurel.sqlpulse.testing.clearForTest
import hu.laurel.sqlpulse.testing.settle
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The "captured at" marker follows the database on screen and the cache under it. */
@RunWith(RobolectricTestRunner::class)
class SchemaCacheMarkerViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private lateinit var live: LiveSqlite

    @Before
    fun setUp() {
        live = LiveSqlite()
    }

    @After
    fun tearDown() = live.close()

    @Test
    fun `nothing is shown until the database's list is captured, and nothing for another database`() = runTest(main.dispatcher) {
        val connection = live.connect(live.save())
        val vm = SchemaCacheMarkerViewModel(live.schemaCache)
        backgroundScope.launch { vm.capturedAt.collect {} }
        vm.watch(connection.id, "main")
        settle(100)
        assertNull(vm.capturedAt.value)

        runBlocking { live.schemaCache.tables(connection.id, "main") }
        awaitUntil(message = "the capture time") { vm.capturedAt.value != null }

        vm.watch(connection.id, "other")
        awaitUntil { vm.capturedAt.value == null }
        vm.watch(connection.id, "main")
        awaitUntil { vm.capturedAt.value != null }
        vm.watch(null, "main")
        awaitUntil { vm.capturedAt.value == null }
        vm.clearForTest()
    }
}
