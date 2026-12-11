package hu.laurel.sqlpulse.ssh

import hu.laurel.sqlpulse.data.db.KnownHostEntity
import hu.laurel.sqlpulse.data.db.SqlPulseDatabase
import hu.laurel.sqlpulse.data.keys.SshKeyParser
import hu.laurel.sqlpulse.testing.EmbeddedSshServer
import hu.laurel.sqlpulse.testing.LocalServer
import hu.laurel.sqlpulse.testing.TestDatabase
import hu.laurel.sqlpulse.testing.TestKeys
import hu.laurel.sqlpulse.testing.assertNothingListensOn
import hu.laurel.sqlpulse.testing.roundTrip
import java.net.ConnectException
import java.net.Socket
import kotlinx.coroutines.runBlocking
import net.schmizz.sshj.transport.TransportException
import net.schmizz.sshj.userauth.UserAuthException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * [SshTunnel] against a real SSH server ([EmbeddedSshServer]): every auth method, the forward, the
 * jump host and the host-key pinning, with nothing mocked between sshj and the server.
 *
 * Robolectric only because the verifier fingerprints keys with `android.util.Base64` and stores
 * them through Room. The far end of each forward is a local echo server; [SshTunnelDatabaseTest]
 * forwards to real database servers.
 */
@RunWith(RobolectricTestRunner::class)
class SshTunnelTest {

    private lateinit var db: SqlPulseDatabase
    private val closeables = mutableListOf<AutoCloseable>()
    private val prompts = mutableListOf<HostKeyPrompt>()

    @Before
    fun setUp() {
        db = TestDatabase.create()
    }

    @After
    fun tearDown() {
        closeables.asReversed().forEach { runCatching { it.close() } }
        db.close()
    }

    // --- auth methods -----------------------------------------------------------------------------

    @Test
    fun `key authentication with every key type carries bytes both ways`() {
        val echo = echo()
        listOf(TestKeys.ed25519(), TestKeys.rsa(), TestKeys.ecdsa()).forEach { key ->
            val server = server(EmbeddedSshServer(authorizedKeys = listOf(key.public)))
            val tunnel = tunnel(config(server, echo.port), SshCredential.Key(key))

            tunnel.connect()
            assertTrue(tunnel.isAlive)
            val port = tunnel.startForwarding()
            assertEquals(port, tunnel.localPort)
            assertEquals("hello ${key.public.algorithm}", roundTrip(port, "hello ${key.public.algorithm}"))
            assertEquals(listOf("127.0.0.1:${echo.port}"), server.forwardRequests)
            tunnel.close()
        }
    }

    @Test
    fun `a key the server does not know is an auth failure`() {
        val server = server(EmbeddedSshServer(authorizedKeys = listOf(TestKeys.ed25519().public)))
        val tunnel = tunnel(config(server, 1), SshCredential.Key(TestKeys.ed25519()))

        assertThrows<UserAuthException> { tunnel.connect() }
        assertFalse(tunnel.isAlive)
    }

    @Test
    fun `password authentication works with the password method`() {
        val echo = echo()
        val server = server(EmbeddedSshServer(password = "s3cret"))
        val tunnel = tunnel(config(server, echo.port), SshCredential.Password("s3cret".toCharArray()))

        tunnel.connect()
        assertEquals("pw", roundTrip(tunnel.startForwarding(), "pw"))
        assertEquals(listOf(EmbeddedSshServer.USER), server.authenticated)
    }

    @Test
    fun `a host that only offers keyboard-interactive takes the same password`() {
        val echo = echo()
        val server = server(EmbeddedSshServer(password = "s3cret", passwordMethod = false, keyboardInteractive = true))
        val tunnel = tunnel(config(server, echo.port), SshCredential.Password("s3cret".toCharArray()))

        tunnel.connect()
        assertEquals("ki", roundTrip(tunnel.startForwarding(), "ki"))
    }

    @Test
    fun `a wrong password fails once, without retrying into a lockout`() {
        val server = server(EmbeddedSshServer(password = "s3cret", keyboardInteractive = true))
        val tunnel = tunnel(config(server, 1), SshCredential.Password("guess".toCharArray()))

        assertThrows<UserAuthException> { tunnel.connect() }
        assertTrue(server.authenticated.isEmpty())
    }

    // --- forwarding -----------------------------------------------------------------------------

    @Test
    fun `the forward serves several clients and goes away on close`() {
        val echo = echo()
        val key = TestKeys.ed25519()
        val server = server(EmbeddedSshServer(authorizedKeys = listOf(key.public)))
        val tunnel = tunnel(config(server, echo.port), SshCredential.Key(key))
        tunnel.connect()
        val port = tunnel.startForwarding()

        // Two clients at once, as the JDBC pool opens them.
        val first = Socket("127.0.0.1", port)
        assertEquals("b", roundTrip(port, "b"))
        first.close()

        tunnel.close()
        assertFalse(tunnel.isAlive)
        assertEquals(0, tunnel.localPort)
        assertNothingListensOn(port)
    }

    @Test(expected = IllegalStateException::class)
    fun `forwarding before connecting is a programming error`() {
        SshTunnel(TunnelConfig("h", 22, "u", "d", 1), SshCredential.Password(CharArray(0)), verifier()).startForwarding()
    }

    @Test
    fun `a server that refuses the forward closes the local connection rather than hanging`() {
        val echo = echo()
        val key = TestKeys.ed25519()
        val server = server(EmbeddedSshServer(authorizedKeys = listOf(key.public), allowForwarding = false))
        val tunnel = tunnel(config(server, echo.port), SshCredential.Key(key))
        tunnel.connect()

        assertEquals("", roundTrip(tunnel.startForwarding(), "x", timeoutMs = 5_000))
        assertEquals(0, echo.accepted.get())
    }

    // --- jump host ------------------------------------------------------------------------------

    @Test
    fun `a jump host with its own password carries the second hop`() {
        val echo = echo()
        val key = TestKeys.ed25519()
        val jump = server(EmbeddedSshServer(password = "jump-pw"))
        val target = server(EmbeddedSshServer(authorizedKeys = listOf(key.public)))
        val config = config(target, echo.port).copy(
            jumpHost = "127.0.0.1",
            jumpPort = jump.port,
            jumpUser = EmbeddedSshServer.USER,
        )
        val tunnel = tunnel(config, SshCredential.Key(key), jumpCredential = SshCredential.Password("jump-pw".toCharArray()))

        tunnel.connect()
        assertEquals("via jump", roundTrip(tunnel.startForwarding(), "via jump"))
        // The first hop only ever saw a connection to the second SSH host, never the database.
        assertEquals(listOf("127.0.0.1:${target.port}"), jump.forwardRequests)
        assertEquals(listOf("127.0.0.1:${echo.port}"), target.forwardRequests)
        // Both hops' host keys were pinned on first use.
        assertEquals(2, prompts.size)
        runBlocking {
            assertEquals(jump.hostKeyFingerprint, db.knownHosts().find("127.0.0.1", jump.port)!!.fingerprint)
            assertEquals(target.hostKeyFingerprint, db.knownHosts().find("127.0.0.1", target.port)!!.fingerprint)
        }
    }

    @Test
    fun `without a jump credential both hops use the same one`() {
        val echo = echo()
        val key = TestKeys.rsa()
        val jump = server(EmbeddedSshServer(authorizedKeys = listOf(key.public)))
        val target = server(EmbeddedSshServer(authorizedKeys = listOf(key.public)))
        val config = config(target, echo.port).copy(jumpHost = "127.0.0.1", jumpPort = jump.port, jumpUser = EmbeddedSshServer.USER)
        val tunnel = tunnel(config, SshCredential.Key(key))

        tunnel.connect()
        assertEquals("shared", roundTrip(tunnel.startForwarding(), "shared"))
        // distinct(): a public-key login is checked twice, once to ask and once to sign.
        assertEquals(listOf(EmbeddedSshServer.USER), jump.authenticated.distinct())
        assertEquals(listOf(EmbeddedSshServer.USER), target.authenticated.distinct())
    }

    @Test
    fun `a jump host that refuses forwarding fails the connect`() {
        val key = TestKeys.ed25519()
        val jump = server(EmbeddedSshServer(authorizedKeys = listOf(key.public), allowForwarding = false))
        val target = server(EmbeddedSshServer(authorizedKeys = listOf(key.public)))
        val config = config(target, 1).copy(jumpHost = "127.0.0.1", jumpPort = jump.port, jumpUser = EmbeddedSshServer.USER)

        assertThrows<Exception> { tunnel(config, SshCredential.Key(key)).connect() }
        assertTrue(target.authenticated.isEmpty())
    }

    @Test
    fun `a jump host without a user is not used`() {
        val config = TunnelConfig("h", 22, "u", "d", 1, jumpHost = "j", jumpUser = " ")
        assertFalse(config.usesJumpHost)
        assertTrue(config.copy(jumpUser = "j").usesJumpHost)
    }

    // --- host keys ------------------------------------------------------------------------------

    @Test
    fun `a first-seen host key is shown to the user and pinned when accepted`() = runBlocking {
        val key = TestKeys.ed25519()
        val server = server(EmbeddedSshServer(authorizedKeys = listOf(key.public)))

        tunnel(config(server, 1), SshCredential.Key(key)).connect()

        val prompt = prompts.single()
        assertEquals("127.0.0.1", prompt.host)
        assertEquals(server.port, prompt.port)
        assertNull(prompt.storedFingerprint)
        assertEquals(server.hostKeyFingerprint, prompt.offeredFingerprint)
        val pinned = db.knownHosts().find("127.0.0.1", server.port)!!
        assertEquals(server.hostKeyFingerprint, pinned.fingerprint)
        assertEquals(prompt.keyType, pinned.keyType)

        // The second connection is silent.
        tunnel(config(server, 1), SshCredential.Key(key)).connect()
        assertEquals(1, prompts.size)
    }

    @Test
    fun `a host key the user rejects ends the handshake and is not stored`() = runBlocking {
        val key = TestKeys.ed25519()
        val server = server(EmbeddedSshServer(authorizedKeys = listOf(key.public)))
        val verifier = PinningHostKeyVerifier(db.knownHosts()) { prompts += it; false }

        assertThrows<TransportException> { tunnel(config(server, 1), SshCredential.Key(key), verifier = verifier).connect() }
        assertNull(db.knownHosts().find("127.0.0.1", server.port))
        assertTrue(server.authenticated.isEmpty())
    }

    @Test
    fun `a changed host key is blocked without asking, and says what changed`() = runBlocking {
        val key = TestKeys.ed25519()
        val server = server(EmbeddedSshServer(authorizedKeys = listOf(key.public)))
        val oldFingerprint = SshKeyParser.fingerprintOf(EmbeddedSshServer.newRsaKey().public)
        db.knownHosts().upsert(KnownHostEntity("127.0.0.1", server.port, "ssh-rsa", oldFingerprint, 1L))
        val verifier = verifier()

        assertThrows<TransportException> { tunnel(config(server, 1), SshCredential.Key(key), verifier = verifier).connect() }

        assertTrue("the user must not be asked to accept a changed key", prompts.isEmpty())
        val blocked = verifier.blocked!!
        assertEquals(oldFingerprint, blocked.storedFingerprint)
        assertEquals(server.hostKeyFingerprint, blocked.offeredFingerprint)
        assertNotEquals(blocked.storedFingerprint, blocked.offeredFingerprint)
        // The pin is untouched: only the connection editor may lift it.
        assertEquals(oldFingerprint, db.knownHosts().find("127.0.0.1", server.port)!!.fingerprint)
        assertTrue(server.authenticated.isEmpty())
    }

    @Test
    fun `the pinned key type is what the client asks the server for`() = runBlocking {
        val verifier = verifier()
        assertEquals(emptyList<String>(), verifier.findExistingAlgorithms("db.example", 22))
        db.knownHosts().upsert(KnownHostEntity("db.example", 22, "ssh-ed25519", "SHA256:x", 1L))
        assertEquals(listOf("ssh-ed25519"), verifier.findExistingAlgorithms("db.example", 22))
        assertEquals(emptyList<String>(), verifier.findExistingAlgorithms("db.example", 2222))
    }

    @Test
    fun `an unreachable SSH host fails with a network error`() {
        val closed = java.net.ServerSocket(0).use { it.localPort }
        val config = TunnelConfig("127.0.0.1", closed, "u", "127.0.0.1", 1, connectTimeoutMs = 2_000)
        assertThrows<ConnectException> { tunnel(config, SshCredential.Password("x".toCharArray())).connect() }
    }

    // --- helpers --------------------------------------------------------------------------------

    private fun verifier() = PinningHostKeyVerifier(db.knownHosts()) { prompts += it; true }

    private fun echo() = LocalServer.echo().also(closeables::add)

    private fun server(server: EmbeddedSshServer) = server.start().also(closeables::add)

    private fun config(server: EmbeddedSshServer, dbPort: Int) = TunnelConfig(
        sshHost = "127.0.0.1",
        sshPort = server.port,
        sshUser = EmbeddedSshServer.USER,
        dbHost = "127.0.0.1",
        dbPort = dbPort,
        connectTimeoutMs = 10_000,
    )

    private fun tunnel(
        config: TunnelConfig,
        credential: SshCredential,
        jumpCredential: SshCredential? = null,
        verifier: PinningHostKeyVerifier = verifier(),
    ) = SshTunnel(config, credential, verifier, jumpCredential).also { tunnel -> closeables += AutoCloseable { tunnel.close() } }

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return
            throw AssertionError("expected ${T::class.simpleName}, got $e", e)
        }
        fail("expected ${T::class.simpleName}")
    }
}
