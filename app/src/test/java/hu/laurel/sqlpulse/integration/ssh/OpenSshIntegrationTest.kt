package hu.laurel.sqlpulse.integration.ssh

import hu.laurel.sqlpulse.data.db.SqlPulseDatabase
import hu.laurel.sqlpulse.data.keys.SshKeyParser
import hu.laurel.sqlpulse.integration.TestServer
import hu.laurel.sqlpulse.ssh.MysqlProbe
import hu.laurel.sqlpulse.ssh.PinningHostKeyVerifier
import hu.laurel.sqlpulse.ssh.SshCredential
import hu.laurel.sqlpulse.ssh.SshTunnel
import hu.laurel.sqlpulse.ssh.TunnelConfig
import hu.laurel.sqlpulse.testing.TestDatabase
import java.io.File
import java.net.Socket
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The tunnel against a real OpenSSH server, the kind the app meets in the field.
 *
 * [hu.laurel.sqlpulse.ssh.SshTunnelTest] covers the same ground against Apache SSHD on every run;
 * this is the check that OpenSSH's own defaults (no SHA-1 RSA signatures since 8.8, its
 * keyboard-interactive prompts) agree. Skipped unless an OpenSSH server is named:
 *
 *  - `SQLPULSE_TEST_SSH_URL=ssh://user@127.0.0.1:2222`
 *  - `SQLPULSE_TEST_SSH_PASSWORD` — the account's password, for the password test
 *  - `SQLPULSE_TEST_SSH_KEYS` — comma-separated private key files listed in its authorized_keys
 *
 * The forward goes to the SSH server's own port, whose banner proves the bytes went through, and
 * to the MySQL test server when `SQLPULSE_TEST_MYSQL_URL` is set too.
 */
@RunWith(RobolectricTestRunner::class)
class OpenSshIntegrationTest {

    private lateinit var db: SqlPulseDatabase
    private lateinit var host: String
    private var port: Int = 22
    private lateinit var user: String

    @Before
    fun setUp() {
        val url = System.getenv(URL_VARIABLE)
        assumeTrue("no $URL_VARIABLE, so there is no OpenSSH server to talk to", !url.isNullOrBlank())
        val address = url!!.substringAfter("://")
        user = address.substringBefore('@')
        val hostAndPort = address.substringAfter('@').substringBefore('/')
        host = hostAndPort.substringBefore(':')
        port = hostAndPort.substringAfter(':', "22").toInt()
        db = TestDatabase.create()
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) db.close()
    }

    @Test
    fun `every key type in the key store logs in and forwards`() {
        val files = System.getenv("SQLPULSE_TEST_SSH_KEYS").orEmpty().split(',').filter { it.isNotBlank() }
        assumeTrue("no SQLPULSE_TEST_SSH_KEYS", files.isNotEmpty())
        files.forEach { path ->
            val parsed = SshKeyParser.parse(File(path).readText(), null)
            val tunnel = SshTunnel(config(), SshCredential.Key(parsed.keyPair), verifier())
            try {
                tunnel.connect()
                assertTrue("$path (${parsed.algorithm})", banner(tunnel.startForwarding()).startsWith("SSH-2.0-OpenSSH"))
            } finally {
                tunnel.close()
            }
        }
    }

    @Test
    fun `a password logs in`() {
        val password = System.getenv("SQLPULSE_TEST_SSH_PASSWORD")
        assumeTrue("no SQLPULSE_TEST_SSH_PASSWORD", !password.isNullOrBlank())
        val tunnel = SshTunnel(config(), SshCredential.Password(password!!.toCharArray()), verifier())
        try {
            tunnel.connect()
            assertTrue(banner(tunnel.startForwarding()).startsWith("SSH-2.0-OpenSSH"))
        } finally {
            tunnel.close()
        }
    }

    @Test
    fun `MySQL answers its handshake through the tunnel`() {
        val mysql = TestServer.configOrNull()
        assumeTrue("no ${TestServer.URL_VARIABLE}", mysql != null)
        val key = System.getenv("SQLPULSE_TEST_SSH_KEYS").orEmpty().split(',').firstOrNull { it.isNotBlank() }
        assumeTrue("no SQLPULSE_TEST_SSH_KEYS", key != null)
        val parsed = SshKeyParser.parse(File(key!!).readText(), null)
        val tunnel = SshTunnel(
            config().copy(dbHost = mysql!!.host, dbPort = mysql.port),
            SshCredential.Key(parsed.keyPair),
            verifier(),
        )
        try {
            tunnel.connect()
            val version = MysqlProbe.serverVersion(tunnel.startForwarding())
            assertTrue(version, version.first().isDigit())
        } finally {
            tunnel.close()
        }
    }

    private fun config() = TunnelConfig(sshHost = host, sshPort = port, sshUser = user, dbHost = host, dbPort = port)

    private fun verifier() = PinningHostKeyVerifier(db.knownHosts()) { true }

    /** The first line the server at the far end of the forward says, unprompted. */
    private fun banner(localPort: Int): String = Socket("127.0.0.1", localPort).use { socket ->
        socket.soTimeout = 10_000
        socket.getInputStream().bufferedReader().readLine().orEmpty()
    }

    private companion object {
        const val URL_VARIABLE = "SQLPULSE_TEST_SSH_URL"
    }
}
