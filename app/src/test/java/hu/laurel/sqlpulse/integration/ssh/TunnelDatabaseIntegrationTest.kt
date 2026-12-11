package hu.laurel.sqlpulse.integration.ssh

import hu.laurel.sqlpulse.data.db.SqlPulseDatabase
import hu.laurel.sqlpulse.data.sql.JdbcConfig
import hu.laurel.sqlpulse.data.sql.SqlSession
import hu.laurel.sqlpulse.data.sql.SslMode
import hu.laurel.sqlpulse.data.sql.dialect.MySqlDialect
import hu.laurel.sqlpulse.integration.TestServer
import hu.laurel.sqlpulse.integration.postgres.PostgresTestServer
import hu.laurel.sqlpulse.integration.sqlserver.SqlServerTestServer
import hu.laurel.sqlpulse.ssh.MysqlProbe
import hu.laurel.sqlpulse.ssh.PinningHostKeyVerifier
import hu.laurel.sqlpulse.ssh.SshCredential
import hu.laurel.sqlpulse.ssh.SshTunnel
import hu.laurel.sqlpulse.ssh.TunnelConfig
import hu.laurel.sqlpulse.testing.EmbeddedSshServer
import hu.laurel.sqlpulse.testing.TestDatabase
import hu.laurel.sqlpulse.testing.TestKeys
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The whole connection path of §4 short of the phone: the app's [SqlSession] on 127.0.0.1, an sshj
 * port forward, an SSH server (Apache SSHD, in the JVM), and a real database behind it.
 *
 * Each engine is skipped without its `SQLPULSE_TEST_*_URL`, like every integration test. What this
 * adds over the direct-connection tests: the session's `tunnelled` path (a MySQL 8 password is
 * only sent over loopback), several pooled connections multiplexed over one SSH connection, TLS
 * end to end through the forward, and the MySQL probe reading a real greeting through it.
 */
@RunWith(RobolectricTestRunner::class)
class TunnelDatabaseIntegrationTest {

    private lateinit var db: SqlPulseDatabase
    private val key = TestKeys.ed25519()
    private lateinit var ssh: EmbeddedSshServer
    private var tunnel: SshTunnel? = null

    @Before
    fun setUp() {
        db = TestDatabase.create()
        ssh = EmbeddedSshServer(authorizedKeys = listOf(key.public)).start()
    }

    @After
    fun tearDown() {
        tunnel?.close()
        ssh.close()
        db.close()
    }

    @Test
    fun `MySQL through the tunnel - probe, pooled session, and a write`() {
        val config = TestServer.configOrNull()
        assumeTrue("no ${TestServer.URL_VARIABLE}", config != null)
        val port = forwardTo(config!!.host, config.port)

        val version = MysqlProbe.serverVersion(port)
        withSession(config.copy(host = "127.0.0.1", port = port, tunnelled = true)) { session ->
            assertEquals(version, scalar(session, "SELECT VERSION()"))
            val table = "tunnel_it_${System.nanoTime()}"
            session.use { connection ->
                connection.createStatement().use {
                    it.execute("CREATE TABLE ${MySqlDialect.quoteIdentifier(table)} (id INT PRIMARY KEY, v VARCHAR(20))")
                    it.execute("INSERT INTO ${MySqlDialect.quoteIdentifier(table)} VALUES (1, 'árvíztűrő')")
                }
            }
            try {
                // UTF-8 survives the forward byte for byte.
                assertEquals("árvíztűrő", scalar(session, "SELECT v FROM ${MySqlDialect.quoteIdentifier(table)}"))
                assertPoolSharesTheTunnel(session, "SELECT CONNECTION_ID()")
            } finally {
                session.use { c -> c.createStatement().use { it.execute("DROP TABLE ${MySqlDialect.quoteIdentifier(table)}") } }
            }
        }
        assertEquals(listOf("${config.host}:${config.port}"), ssh.forwardRequests.distinct())
    }

    @Test
    fun `PostgreSQL through the tunnel, in the clear and with a verified certificate`() {
        val config = PostgresTestServer.configOrNull()
        assumeTrue("no ${PostgresTestServer.URL_VARIABLE}", config != null)
        val port = forwardTo(config!!.host, config.port)
        val local = config.copy(host = "127.0.0.1", port = port, tunnelled = true)

        withSession(local.copy(sslMode = SslMode.DISABLED)) { session ->
            assertTrue(scalar(session, "SELECT version()")!!.startsWith("PostgreSQL"))
            assertEquals("f", scalar(session, "SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()"))
            assertPoolSharesTheTunnel(session, "SELECT pg_backend_pid()")
        }

        val ca = System.getenv("SQLPULSE_TEST_POSTGRES_SSL_CA")?.takeIf { it.isNotBlank() }
        assumeTrue("no SQLPULSE_TEST_POSTGRES_SSL_CA", ca != null)
        // The certificate names 127.0.0.1, which is also where the forward listens: TLS runs end to
        // end inside the SSH channel, and the name check still holds.
        withSession(local.copy(sslMode = SslMode.VERIFY_IDENTITY, caCertificatePath = ca)) { session ->
            assertEquals("t", scalar(session, "SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()"))
        }
    }

    @Test
    fun `SQL Server through the tunnel, encrypted, and the forced-TLS server with its CA`() {
        val config = SqlServerTestServer.configOrNull()
        assumeTrue("no ${SqlServerTestServer.URL_VARIABLE}", config != null)
        SqlServerTestServer.ensureDatabase(config!!)
        val port = forwardTo(config.host, config.port)

        withSession(config.copy(host = "127.0.0.1", port = port, tunnelled = true)) { session ->
            assertTrue(scalar(session, "SELECT @@VERSION")!!.contains("SQL Server"))
            assertPoolSharesTheTunnel(session, "SELECT @@SPID")
        }

        val tlsUrl = System.getenv("SQLPULSE_TEST_MSSQL_TLS_URL")?.takeIf { it.isNotBlank() }
        val ca = System.getenv("SQLPULSE_TEST_MSSQL_CA")?.takeIf { it.isNotBlank() }
        assumeTrue("no forced-TLS SQL Server", tlsUrl != null && ca != null)
        val address = tlsUrl!!.substringAfter("://").substringBefore('/')
        tunnel?.close()
        val tlsPort = forwardTo(address.substringBefore(':'), address.substringAfter(':').toInt())
        val tls = config.copy(host = "127.0.0.1", port = tlsPort, database = "master", tunnelled = true,
            sslMode = SslMode.VERIFY_IDENTITY, caCertificatePath = ca)
        withSession(tls) { session ->
            assertEquals("TRUE", scalar(session, "SELECT encrypt_option FROM sys.dm_exec_connections WHERE session_id = @@SPID"))
        }
    }

    /** Starts a tunnel through the embedded SSH server to [host]:[port]; returns the local port. */
    private fun forwardTo(host: String, port: Int): Int {
        val config = TunnelConfig(
            sshHost = "127.0.0.1",
            sshPort = ssh.port,
            sshUser = EmbeddedSshServer.USER,
            dbHost = host,
            dbPort = port,
        )
        val fresh = SshTunnel(config, SshCredential.Key(key), PinningHostKeyVerifier(db.knownHosts()) { true })
        tunnel = fresh
        fresh.connect()
        return fresh.startForwarding()
    }

    /**
     * Three statements at once on the pool's three connections: three server sessions, each its own
     * channel inside the one SSH connection.
     */
    private fun assertPoolSharesTheTunnel(session: SqlSession, idQuery: String) {
        val pool = Executors.newFixedThreadPool(SqlSession.MAX_CONNECTIONS)
        try {
            val latch = java.util.concurrent.CyclicBarrier(SqlSession.MAX_CONNECTIONS)
            val ids = (1..SqlSession.MAX_CONNECTIONS).map {
                pool.submit<String> {
                    session.use { connection ->
                        latch.await(30, TimeUnit.SECONDS)
                        connection.createStatement().use { s -> s.executeQuery(idQuery).use { r -> r.next(); r.getString(1) } }
                    }
                }
            }.map { it.get(60, TimeUnit.SECONDS) }
            assertEquals(ids.toString(), SqlSession.MAX_CONNECTIONS, ids.toSet().size)
        } finally {
            pool.shutdownNow()
        }
    }

    /** SqlSession's own `use` borrows a connection, so the session is closed by hand. */
    private fun withSession(config: JdbcConfig, block: (SqlSession) -> Unit) {
        val session = SqlSession(config)
        try {
            block(session)
        } finally {
            session.close()
        }
    }

    private fun scalar(session: SqlSession, sql: String): String? = session.use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { rows -> if (rows.next()) rows.getString(1) else null }
        }
    }
}
