package hu.laurel.sqlpulse.data.schema

import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.db.SqlPulseDatabase
import hu.laurel.sqlpulse.data.sql.SqlSessionManager
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import hu.laurel.sqlpulse.testing.TestDatabase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The two sides of a schema comparison, read from the Room cache: which databases a side offers,
 * the refresh of the live side (only the wanted structures, objects allowed to fail) and how a
 * side reports what it does and does not know.
 */
@RunWith(RobolectricTestRunner::class)
class SchemaDiffRepositoryTest {

    private lateinit var db: SqlPulseDatabase
    private val schema = mockk<SchemaRepository>()
    private val state = MutableStateFlow<SqlSessionState>(SqlSessionState.Closed)
    private lateinit var diff: SchemaDiffRepository
    private var a = 0L
    private var b = 0L
    private lateinit var connection: ConnectionEntity

    @Before
    fun setUp(): Unit = runBlocking {
        db = TestDatabase.create()
        val sessions = mockk<SqlSessionManager> { every { state } returns this@SchemaDiffRepositoryTest.state }
        val cacheRepository = SchemaCacheRepository(db, db.schemaCache(), schema, sessions)
        diff = SchemaDiffRepository(db.schemaCache(), cacheRepository, sessions)
        connection = ConnectionEntity(
            name = "a", color = "Amber", sshHost = "h", sshUser = "u", sshKeyId = null,
            dbHost = "d", database = "app", dbUser = "u",
        )
        a = db.connections().insert(connection)
        b = db.connections().insert(connection.copy(name = "b"))

        coEvery { schema.databases() } returns listOf("app", "mysql", "information_schema", "Archive")
        coEvery { schema.tables("app", any()) } returns listOf(table("orders"), table("users"), table("audit"))
        coEvery { schema.structure("app", any(), any()) } answers {
            val name = secondArg<String>()
            TableStructure(
                columns = listOf(SchemaColumn("id", "int", false, null, true, null, null)),
                indexes = listOf(SchemaIndex("PRIMARY", true, listOf("id"))),
                foreignKeys = emptyList(),
                checks = if (name == "orders") listOf(CheckConstraint("positive", "id > 0")) else emptyList(),
            )
        }
        coEvery { schema.viewDefinitions("app") } returns mapOf("recent" to "select 1")
        coEvery { schema.triggerDefinitions("app") } returns listOf(SchemaTrigger("t1", "orders", "INSERT", "AFTER", "BEGIN END"))
    }

    @After
    fun tearDown() = db.close()

    private fun table(name: String) = SchemaTable("app", name, TableKind.TABLE, 1, null)

    private fun goLive(id: Long) {
        state.value = SqlSessionState.Ready(connection.copy(id = id), "8.0")
    }

    @Test
    fun `the live side lists the server's databases without its own schemas`() = runBlocking {
        goLive(a)
        assertEquals(a, diff.liveConnectionId())
        assertEquals(a, diff.liveConnection.first())
        assertEquals(listOf("app", "Archive"), diff.databases(a, DatabaseEngine.MYSQL))

        state.value = SqlSessionState.Closed
        assertNull(diff.liveConnectionId())
        assertEquals("what was listed, sorted", listOf("app", "Archive"), diff.databases(a, DatabaseEngine.MYSQL))
        assertTrue("never listed, never browsed", diff.databases(b).isEmpty())
    }

    @Test
    fun `only the open connection can be refreshed`() = runBlocking {
        try {
            diff.refresh(a, "app")
            fail("no session at all")
        } catch (expected: SchemaDiffRepository.NotLiveException) {
        }
        goLive(b)
        try {
            diff.refresh(a, "app")
            fail("the session belongs to the other side")
        } catch (expected: SchemaDiffRepository.NotLiveException) {
        }
    }

    @Test
    fun `a refresh reads only the wanted structures and says how complete the side is`() = runBlocking {
        goLive(a)
        val progress = mutableListOf<Pair<Int, Int>>()
        val capture = diff.refresh(a, "app", wanted = { it != "audit" }, onProgress = { done, total -> progress += done to total })

        assertEquals(listOf(0 to 2, 1 to 2, 2 to 2), progress)
        coVerify(exactly = 0) { schema.structure("app", "audit", any()) }
        assertEquals(3, capture.tableCount)
        assertEquals(2, capture.structuresCaptured)
        assertFalse(capture.complete)
        assertNotNull(capture.tablesCapturedAt)
        assertNotNull(capture.oldestStructureAt)
        assertEquals(setOf("orders", "users"), capture.side.structures.keys)
        assertEquals(listOf(CachedCheck("positive", "id > 0", true)), capture.side.structures.getValue("orders").checks)
        assertEquals(emptyList<CachedCheck>(), capture.side.structures.getValue("users").checks)
        assertEquals(mapOf("recent" to "select 1"), capture.side.viewDefinitions)
        assertEquals(listOf("t1"), capture.side.triggers!!.map { it.name })
        assertNotNull(capture.objectsCapturedAt)

        // The same side, read back later without a session, is the same side.
        state.value = SqlSessionState.Closed
        assertEquals(capture, diff.load(a, "app"))
    }

    @Test
    fun `a server that refuses views and triggers still yields the structures`() = runBlocking {
        coEvery { schema.triggerDefinitions("app") } throws IllegalStateException("no TRIGGER privilege")
        goLive(a)
        val capture = diff.refresh(a, "app")
        assertEquals(3, capture.structuresCaptured)
        assertTrue(capture.complete)
        assertNull("never captured, not empty", capture.side.triggers)
        assertNull(capture.objectsCapturedAt)
    }

    @Test
    fun `a database never browsed loads as an empty, unknown side`() = runBlocking {
        val capture = diff.load(b, "app", DatabaseEngine.POSTGRESQL)
        assertEquals(0, capture.tableCount)
        assertTrue(capture.complete)
        assertNull(capture.tablesCapturedAt)
        assertNull(capture.side.triggers)
        assertEquals(DatabaseEngine.POSTGRESQL, capture.side.engine)
    }
}
