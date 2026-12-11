package hu.laurel.sqlpulse.data.db

import android.database.sqlite.SQLiteConstraintException
import hu.laurel.sqlpulse.testing.TestDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Every DAO's SQL, on Room over a real SQLite: ordering, conflict handling, the foreign keys the
 * §9 rules rest on (a key in use cannot go, a deleted connection takes its history with it), and
 * the write log's retention queries. The schema cache DAO is covered through its repository
 * (SchemaCacheRepositoryTest).
 */
@RunWith(RobolectricTestRunner::class)
class DaosTest {

    private lateinit var db: SqlPulseDatabase

    @Before
    fun setUp() {
        db = TestDatabase.create()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `ssh keys are listed newest first and found by id and fingerprint`() = runBlocking {
        val dao = db.sshKeys()
        val older = dao.insert(key("older", "SHA256:a", createdAt = 1))
        val newer = dao.insert(key("newer", "SHA256:b", createdAt = 2))

        assertEquals(listOf("newer", "older"), dao.observeAll().first().map { it.name })
        assertEquals("older", dao.byId(older)!!.name)
        assertEquals(newer, dao.byFingerprint("SHA256:b")!!.id)
        assertNull(dao.byFingerprint("SHA256:none"))

        dao.delete(older)
        assertNull(dao.byId(older))
    }

    @Test
    fun `a key counts the connections that use it, as the key or as the jump key`() = runBlocking {
        val keyId = db.sshKeys().insert(key("k", "SHA256:k"))
        db.connections().insert(connection("one", keyId = keyId))
        db.connections().insert(connection("two", keyId = null, jumpKeyId = keyId))
        db.connections().insert(connection("three", keyId = null))

        assertEquals(2, db.sshKeys().connectionsUsing(keyId))
    }

    @Test
    fun `a key a connection still points at cannot be deleted underneath it`() = runBlocking {
        val keyId = db.sshKeys().insert(key("k", "SHA256:k"))
        db.connections().insert(connection("uses it", keyId = keyId))

        try {
            db.sshKeys().delete(keyId)
            fail("the foreign key must refuse")
        } catch (expected: SQLiteConstraintException) {
        }
        assertNotNull(db.sshKeys().byId(keyId))
    }

    @Test
    fun `connections are listed by last use, then by name, and touch moves one up`() = runBlocking {
        val dao = db.connections()
        val b = dao.insert(connection("b"))
        val a = dao.insert(connection("a"))
        val c = dao.insert(connection("c").copy(lastUsedAt = 5))

        assertEquals(listOf("c", "a", "b"), dao.observeAll().first().map { it.name })
        dao.touch(b, 10)
        assertEquals(listOf("b", "c", "a"), dao.observeAll().first().map { it.name })
        assertEquals(10L, dao.byId(b)!!.lastUsedAt)

        dao.update(dao.byId(a)!!.copy(name = "renamed"))
        assertEquals("renamed", dao.observe(a).first()!!.name)
        dao.delete(dao.byId(c)!!)
        assertNull(dao.observe(c).first())
    }

    @Test
    fun `a new connection gets every column's default`() = runBlocking {
        val id = db.connections().insert(connection("defaults"))
        val stored = db.connections().byId(id)!!
        assertEquals(22, stored.sshPort)
        assertEquals(3306, stored.dbPort)
        assertEquals("MYSQL", stored.engine)
        assertEquals("DISABLED", stored.sslMode)
        assertEquals("UNSET", stored.environment)
        assertTrue(stored.readOnly)
    }

    @Test
    fun `the three credential tables keep one row per connection, replaced on upsert`() = runBlocking {
        val id = db.connections().insert(connection("c"))

        db.credentials().upsert(DbCredentialEntity(id, byteArrayOf(1)))
        db.credentials().upsert(DbCredentialEntity(id, byteArrayOf(2)))
        assertEquals(2.toByte(), db.credentials().byConnection(id)!!.sealedPassword.single())
        db.credentials().delete(id)
        assertNull(db.credentials().byConnection(id))

        db.sshCredentials().upsert(SshCredentialEntity(id, byteArrayOf(3)))
        db.sshCredentials().upsert(SshCredentialEntity(id, byteArrayOf(4)))
        assertEquals(4.toByte(), db.sshCredentials().byConnection(id)!!.sealedPassword.single())
        db.sshCredentials().delete(id)
        assertNull(db.sshCredentials().byConnection(id))

        db.sshJumpCredentials().upsert(SshJumpCredentialEntity(id, byteArrayOf(5)))
        db.sshJumpCredentials().upsert(SshJumpCredentialEntity(id, byteArrayOf(6)))
        assertEquals(6.toByte(), db.sshJumpCredentials().byConnection(id)!!.sealedPassword.single())
        db.sshJumpCredentials().delete(id)
        assertNull(db.sshJumpCredentials().byConnection(id))
    }

    @Test
    fun `a known host is keyed by host and port, and re-pinning replaces it`() = runBlocking {
        val dao = db.knownHosts()
        dao.upsert(KnownHostEntity("db.example", 22, "ssh-ed25519", "SHA256:one", 1))
        dao.upsert(KnownHostEntity("db.example", 2222, "ssh-rsa", "SHA256:two", 1))
        dao.upsert(KnownHostEntity("db.example", 22, "ssh-ed25519", "SHA256:three", 2))

        assertEquals("SHA256:three", dao.find("db.example", 22)!!.fingerprint)
        assertEquals("SHA256:two", dao.find("db.example", 2222)!!.fingerprint)
        dao.delete("db.example", 22)
        assertNull(dao.find("db.example", 22))
        assertNotNull(dao.find("db.example", 2222))
    }

    @Test
    fun `history is per connection, newest first, limited, and expires`() = runBlocking {
        val dao = db.queryHistory()
        val one = db.connections().insert(connection("one"))
        val two = db.connections().insert(connection("two"))
        (1..5).forEach { dao.insert(QueryHistoryEntity(connectionId = one, sql = "SELECT $it", executedAt = it.toLong(), durationMs = 1, rowCount = 1)) }
        dao.insert(QueryHistoryEntity(connectionId = two, sql = "SELECT other", executedAt = 9, durationMs = 1, rowCount = 0))

        assertEquals(listOf("SELECT 5", "SELECT 4", "SELECT 3"), dao.observeRecent(one, 3).first().map { it.sql })
        dao.deleteOlderThan(4)
        assertEquals(listOf("SELECT 5", "SELECT 4"), dao.observeRecent(one, 10).first().map { it.sql })
        assertEquals(1, dao.observeRecent(two, 10).first().size)
    }

    @Test
    fun `deleting a connection takes its history, saved queries and cached schema with it`() = runBlocking {
        val id = db.connections().insert(connection("doomed"))
        db.queryHistory().insert(QueryHistoryEntity(connectionId = id, sql = "SELECT 1", executedAt = 1, durationMs = 1, rowCount = 1))
        db.savedQueries().upsert(SavedQueryEntity(connectionId = id, name = "q", sql = "SELECT 1", parameters = ""))
        db.schemaCache().upsertDatabases(listOf(CachedDatabaseEntity(id, "app", 1)))

        db.connections().delete(db.connections().byId(id)!!)

        assertTrue(db.queryHistory().observeRecent(id, 10).first().isEmpty())
        assertTrue(db.savedQueries().observeAll(id).first().isEmpty())
        assertTrue(db.schemaCache().databases(id).isEmpty())
    }

    @Test
    fun `saved queries are per connection, by name, and replaced by id`() = runBlocking {
        val dao = db.savedQueries()
        val id = db.connections().insert(connection("c"))
        dao.upsert(SavedQueryEntity(connectionId = id, name = "zeta", sql = "SELECT 1", parameters = ""))
        dao.upsert(SavedQueryEntity(connectionId = id, name = "alpha", sql = "SELECT 2", parameters = "{}"))

        val stored = dao.observeAll(id).first()
        assertEquals(listOf("alpha", "zeta"), stored.map { it.name })
        dao.upsert(stored.first().copy(sql = "SELECT 3"))
        assertEquals("SELECT 3", dao.observeAll(id).first().first().sql)
        dao.delete(stored.last().id)
        assertEquals(listOf("alpha"), dao.observeAll(id).first().map { it.name })
    }

    @Test
    fun `the write log keeps the newest entries and drops old ones, with a stable order inside a millisecond`() = runBlocking {
        val dao = db.writeLog()
        (1..6).forEach { dao.insert(logEntry(time = if (it <= 3) 100L else it * 1000L, statement = "UPDATE $it")) }

        assertEquals(listOf("UPDATE 6", "UPDATE 5", "UPDATE 4", "UPDATE 3", "UPDATE 2", "UPDATE 1"), dao.observeAll().first().map { it.statement })
        dao.trimToNewest(5)
        assertEquals(listOf("UPDATE 6", "UPDATE 5", "UPDATE 4", "UPDATE 3", "UPDATE 2"), dao.observeAll().first().map { it.statement })
        dao.deleteOlderThan(4_000)
        assertEquals(listOf("UPDATE 6", "UPDATE 5", "UPDATE 4"), dao.observeAll().first().map { it.statement })
        dao.deleteAll()
        assertTrue(dao.observeAll().first().isEmpty())
    }

    @Test
    fun `the write log outlives the connection it names`() = runBlocking {
        val id = db.connections().insert(connection("gone soon"))
        db.writeLog().insert(logEntry(time = 1, statement = "DELETE FROM t WHERE id = 1", connectionId = id))

        db.connections().delete(db.connections().byId(id)!!)
        assertEquals(id, db.writeLog().observeAll().first().single().connectionId)
    }

    private fun key(name: String, fingerprint: String, createdAt: Long = 0) = SshKeyEntity(
        name = name, algorithm = SshKeyAlgorithm.ED25519, bits = 256, fingerprint = fingerprint,
        materialFormat = KeyMaterialFormat.ED25519_SEED, sealedPrivateKey = byteArrayOf(0),
        publicKey = "ssh-ed25519 AAAA", createdAt = createdAt,
    )

    private fun connection(name: String, keyId: Long? = null, jumpKeyId: Long? = null) = ConnectionEntity(
        name = name, color = "Amber", sshHost = "ssh.example", sshUser = "u", sshKeyId = keyId,
        sshJumpKeyId = jumpKeyId, dbHost = "127.0.0.1", database = "app", dbUser = "app",
    )

    private fun logEntry(time: Long, statement: String, connectionId: Long? = null) = WriteLogEntity(
        time = time, connectionId = connectionId, connectionName = "c", connectionColor = "Amber",
        environment = "UNSET", database = "app", source = "SQL_EDITOR", statement = statement,
        affectedRows = 1, outcome = "OK", error = null, durationMs = 1, inTransaction = false,
    )
}
