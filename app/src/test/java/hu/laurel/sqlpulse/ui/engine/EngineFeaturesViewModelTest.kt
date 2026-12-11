package hu.laurel.sqlpulse.ui.engine

import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.sql.SqlSessionManager
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import hu.laurel.sqlpulse.data.sql.dialect.EngineFeature
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.clearForTest
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Which screens are offered: the open (or lost) connection's engine decides, no session offers all. */
class EngineFeaturesViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    @Test
    fun `the features follow the session's engine and survive a lost connection`() = runTest(main.dispatcher) {
        val session = MutableStateFlow<SqlSessionState>(SqlSessionState.Closed)
        val vm = EngineFeaturesViewModel(mockk<SqlSessionManager> { every { state } returns session })
        runCurrent()
        assertEquals(EngineFeatures.ALL, vm.features.value)

        val file = ConnectionEntity(
            id = 3, name = "f", color = "Blue", useSshTunnel = false, sshHost = "", sshUser = "", sshKeyId = null,
            dbHost = "", database = "main", dbUser = "", engine = DatabaseEngine.SQLITE.name,
        )
        session.value = SqlSessionState.Ready(file, null)
        runCurrent()
        assertEquals(DatabaseEngine.SQLITE, vm.features.value.engine)
        assertFalse("a file has no server to watch", vm.features.value.has(EngineFeature.PULSE))
        assertTrue(vm.features.value.has(EngineFeature.SCHEMA_MAP))

        session.value = SqlSessionState.Lost(file, rolledBackTransaction = false)
        runCurrent()
        assertEquals("a lost session keeps its screens while it comes back", DatabaseEngine.SQLITE, vm.features.value.engine)

        session.value = SqlSessionState.Ready(file.copy(engine = DatabaseEngine.MYSQL.name), "8.0")
        runCurrent()
        assertTrue(vm.features.value.has(EngineFeature.PULSE))

        session.value = SqlSessionState.Closed
        runCurrent()
        assertEquals(EngineFeatures.ALL, vm.features.value)
        vm.clearForTest()
    }
}
