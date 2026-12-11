package hu.laurel.sqlpulse.data.schema

import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.db.SqlPulseDatabase
import hu.laurel.sqlpulse.data.sql.SqlSessionManager
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.testing.TestDatabase
import io.mockk.coEvery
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The offline schema (§11) end to end on Room: what a live read writes, what the same calls
 * return once the session is gone, and that the cache follows the server when things are dropped.
 * The server is a mocked [SchemaRepository]; the session state is a plain flow.
 */
@RunWith(RobolectricTestRunner::class)
class SchemaCacheRepositoryTest {

    private lateinit var db: SqlPulseDatabase
    private lateinit var repository: SchemaCacheRepository
    private val schema = mockk<SchemaRepository>()
    private val state = MutableStateFlow<SqlSessionState>(SqlSessionState.Closed)
    private var connectionId = 0L
    private lateinit var connection: ConnectionEntity

    @Before
    fun setUp() = runBlocking {
        db = TestDatabase.create()
        val sessions = mockk<SqlSessionManager>()
        every { sessions.state } returns state
        repository = SchemaCacheRepository(db, db.schemaCache(), schema, sessions)
        connection = ConnectionEntity(
            name = "c", color = "Amber", sshHost = "h", sshUser = "u", sshKeyId = null,
            dbHost = "127.0.0.1", database = "app", dbUser = "app",
        )
        connectionId = db.connections().insert(connection)
    }

    @After
    fun tearDown() = db.close()

    private fun online() {
        state.value = SqlSessionState.Ready(connection.copy(id = connectionId), "8.0")
    }

    private fun offline() {
        state.value = SqlSessionState.Closed
    }

    @Test
    fun `with no session and nothing captured there is nothing to show`() = runBlocking {
        assertFalse(repository.online)
        assertEquals(SchemaView.Absent, repository.databases(connectionId))
        assertNull(repository.observeDatabasesCapturedAt(connectionId).first())
    }

    @Test
    fun `a live database list is captured and shown, marked as cached, once the session is gone`() = runBlocking {
        online()
        coEvery { schema.databases() } returns listOf("app", "audit")
        assertEquals(SchemaView.Live(listOf("app", "audit")), repository.databases(connectionId))
        assertNotNull(repository.observeDatabasesCapturedAt(connectionId).first())

        offline()
        val cached = repository.databases(connectionId) as SchemaView.Cached
        assertEquals(listOf("app", "audit"), cached.value)
        assertFalse(cached.stale)
    }

    @Test
    fun `a fresh capture is not rewritten until it is stale or the user asks`() = runBlocking {
        online()
        coEvery { schema.databases() } returns listOf("app")
        repository.databases(connectionId)
        coEvery { schema.databases() } returns listOf("app", "later")

        repository.databases(connectionId)
        offline()
        assertEquals(listOf("app"), (repository.databases(connectionId) as SchemaView.Cached).value)

        online()
        repository.databases(connectionId, userAsked = true)
        offline()
        assertEquals(listOf("app", "later"), (repository.databases(connectionId) as SchemaView.Cached).value)
    }

    @Test
    fun `a dropped database leaves the cache on the next asked-for refresh`() = runBlocking {
        online()
        coEvery { schema.databases() } returns listOf("app", "gone")
        repository.databases(connectionId)
        coEvery { schema.databases() } returns listOf("app")
        repository.databases(connectionId, userAsked = true)

        offline()
        assertEquals(listOf("app"), (repository.databases(connectionId) as SchemaView.Cached).value)
    }

    @Test
    fun `tables and their structure survive the session, and a dropped table takes its structure along`() = runBlocking {
        online()
        coEvery { schema.tables("app", any()) } returns listOf(table("orders"), table("users"), table("recent", TableKind.VIEW))
        coEvery { schema.structure("app", "orders", any()) } returns ordersStructure
        coEvery { schema.structure("app", "users", any()) } returns usersStructure
        repository.tables(connectionId, "app")
        assertTrue(repository.structure(connectionId, "app", "orders") is SchemaView.Live)
        repository.structure(connectionId, "app", "users")

        offline()
        val tables = repository.tables(connectionId, "app") as SchemaView.Cached
        assertEquals(listOf("orders", "recent", "users"), tables.value.map { it.name })
        assertEquals(TableKind.VIEW, tables.value.single { it.name == "recent" }.kind)
        assertEquals(1200L, tables.value.single { it.name == "orders" }.approximateRows)
        val orders = repository.structure(connectionId, "app", "orders") as SchemaView.Cached
        assertEquals(ordersStructure.columns, orders.value.columns)
        assertEquals(ordersStructure.indexes, orders.value.indexes)
        assertEquals(ordersStructure.foreignKeys, orders.value.foreignKeys)
        assertEquals(ordersStructure.checks, orders.value.checks)
        assertEquals(listOf("id"), orders.value.primaryKey)

        online()
        coEvery { schema.tables("app", any()) } returns listOf(table("orders"), table("recent", TableKind.VIEW))
        repository.tables(connectionId, "app", userAsked = true)
        offline()
        assertEquals(listOf("orders", "recent"), (repository.tables(connectionId, "app") as SchemaView.Cached).value.map { it.name })
        assertTrue(db.schemaCache().columns(connectionId, "app", "users").isEmpty())
        assertEquals(SchemaView.Absent, repository.structure(connectionId, "app", "users"))
        // The surviving table keeps the structure it had.
        assertTrue(repository.structure(connectionId, "app", "orders") is SchemaView.Cached)
    }

    @Test
    fun `rewriting the table list keeps the date each structure was read`() = runBlocking {
        online()
        coEvery { schema.tables("app", any()) } returns listOf(table("orders"))
        coEvery { schema.structure("app", "orders", any()) } returns ordersStructure
        repository.tables(connectionId, "app")
        repository.structure(connectionId, "app", "orders")
        val before = db.schemaCache().structureCapturedAt(connectionId, "app", "orders")
        assertNotNull(before)

        repository.tables(connectionId, "app", userAsked = true)
        assertEquals(before, db.schemaCache().structureCapturedAt(connectionId, "app", "orders"))
    }

    @Test
    fun `a structure read before the table list is linked to its table and survives the list arriving`() = runBlocking {
        online()
        coEvery { schema.tables("app", any()) } returns listOf(table("orders"), table("users"))
        coEvery { schema.structure("app", "orders", any()) } returns ordersStructure
        // The table is opened before its database's table list was ever captured.
        repository.structure(connectionId, "app", "orders")
        val captured = db.schemaCache().structureCapturedAt(connectionId, "app", "orders")
        assertNotNull("the capture is dated on its table", captured)

        Thread.sleep(5)
        repository.structure(connectionId, "app", "orders")
        assertEquals("a fresh capture is not rewritten on every open", captured, db.schemaCache().structureCapturedAt(connectionId, "app", "orders"))

        offline()
        val offline = repository.structure(connectionId, "app", "orders") as SchemaView.Cached
        assertEquals(ordersStructure.columns, offline.value.columns)
        assertEquals("no list was captured, so none is made up", SchemaView.Absent, repository.tables(connectionId, "app"))

        online()
        repository.tables(connectionId, "app")
        assertEquals(captured, db.schemaCache().structureCapturedAt(connectionId, "app", "orders"))
        offline()
        assertEquals(listOf("orders", "users"), (repository.tables(connectionId, "app") as SchemaView.Cached).value.map { it.name })
        assertTrue(repository.structure(connectionId, "app", "orders") is SchemaView.Cached)
    }

    @Test
    fun `a table opened after the list was captured shows in the list offline, dated by the list`() = runBlocking {
        online()
        coEvery { schema.tables("app", any()) } returns listOf(table("users"))
        repository.tables(connectionId, "app")
        val listedAt = repository.observeTablesCapturedAt(connectionId, "app").first()
        // Created on the server since, and opened from a query result.
        coEvery { schema.structure("app", "orders", any()) } returns ordersStructure
        Thread.sleep(5)
        repository.structure(connectionId, "app", "orders")

        assertEquals("the list was not re-read", listedAt, repository.observeTablesCapturedAt(connectionId, "app").first())
        offline()
        val tables = repository.tables(connectionId, "app") as SchemaView.Cached
        assertEquals(listOf("orders", "users"), tables.value.map { it.name })
        assertEquals(listedAt, tables.capturedAt)
        assertTrue(repository.structure(connectionId, "app", "orders") is SchemaView.Cached)
    }

    @Test
    fun `views and triggers are captured as a set and read back offline`() = runBlocking {
        online()
        coEvery { schema.viewDefinitions("app") } returns mapOf("recent" to "select 1", "old" to "select 2")
        coEvery { schema.triggerDefinitions("app") } returns listOf(
            SchemaTrigger(name = "audit_orders", table = "orders", event = "INSERT", timing = "AFTER", body = "BEGIN END"),
            SchemaTrigger(name = "no_body", table = "orders", event = "DELETE", timing = "BEFORE", body = null),
        )
        assertTrue(repository.objects(connectionId, "app") is SchemaView.Live)

        offline()
        val cached = (repository.objects(connectionId, "app") as SchemaView.Cached).value
        assertEquals(mapOf("old" to "select 2", "recent" to "select 1"), cached.views)
        assertEquals(listOf("audit_orders", "no_body"), cached.triggers.map { it.name })
        assertEquals("", cached.triggers.single { it.name == "no_body" }.body)

        online()
        coEvery { schema.viewDefinitions("app") } returns mapOf("recent" to "select 1")
        coEvery { schema.triggerDefinitions("app") } returns emptyList()
        repository.objects(connectionId, "app", userAsked = true)
        offline()
        val after = (repository.objects(connectionId, "app") as SchemaView.Cached).value
        assertEquals(setOf("recent"), after.views.keys)
        assertTrue(after.triggers.isEmpty())
    }

    @Test
    fun `forget drops every level for that connection only`() = runBlocking {
        val other = db.connections().insert(connection.copy(name = "other"))
        online()
        coEvery { schema.databases() } returns listOf("app")
        coEvery { schema.tables("app", any()) } returns listOf(table("orders"))
        coEvery { schema.structure("app", "orders", any()) } returns ordersStructure
        coEvery { schema.viewDefinitions("app") } returns mapOf("v" to "select 1")
        coEvery { schema.triggerDefinitions("app") } returns emptyList()
        for (id in listOf(connectionId, other)) {
            repository.databases(id)
            repository.tables(id, "app")
            repository.structure(id, "app", "orders")
            repository.objects(id, "app")
        }

        repository.forget(connectionId)
        offline()
        assertEquals(SchemaView.Absent, repository.databases(connectionId))
        assertEquals(SchemaView.Absent, repository.tables(connectionId, "app"))
        assertEquals(SchemaView.Absent, repository.structure(connectionId, "app", "orders"))
        assertEquals(SchemaView.Absent, repository.objects(connectionId, "app"))
        assertTrue(db.schemaCache().columnsOfDatabase(connectionId, "app").isEmpty())

        assertTrue(repository.databases(other) is SchemaView.Cached)
        assertTrue(repository.structure(other, "app", "orders") is SchemaView.Cached)
        assertTrue(repository.objects(other, "app") is SchemaView.Cached)
    }

    private fun table(name: String, kind: TableKind = TableKind.TABLE) = SchemaTable(
        database = "app", name = name, kind = kind, approximateRows = if (name == "orders") 1200 else null,
        comment = if (kind == TableKind.TABLE) "the $name" else null, engine = "InnoDB",
        collation = "utf8mb4_general_ci", dataBytes = 16384, indexBytes = 0,
    )

    private val ordersStructure = TableStructure(
        columns = listOf(
            SchemaColumn("id", "bigint", nullable = false, defaultValue = null, isPrimaryKey = true, extra = "auto_increment", comment = null),
            SchemaColumn("user_id", "bigint", nullable = false, defaultValue = null, isPrimaryKey = false, extra = null, comment = "buyer"),
            SchemaColumn("note", "varchar(200)", nullable = true, defaultValue = "''", isPrimaryKey = false, extra = null, comment = null),
        ),
        indexes = listOf(
            SchemaIndex("PRIMARY", unique = true, columns = listOf("id")),
            SchemaIndex("by_user_note", unique = false, columns = listOf("user_id", "note")),
        ),
        foreignKeys = listOf(
            ForeignKey("orders_user", "user_id", "app", "users", "id", onDelete = "CASCADE", onUpdate = "RESTRICT"),
        ),
        checks = listOf(CheckConstraint("note_not_blank", "note <> ' '", enforced = false)),
    )

    private val usersStructure = TableStructure(
        columns = listOf(SchemaColumn("id", "bigint", false, null, true, null, null)),
        indexes = emptyList(),
        foreignKeys = emptyList(),
    )
}
