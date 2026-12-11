package hu.laurel.sqlpulse.ssh

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.connection.ConnectionRepository
import hu.laurel.sqlpulse.data.connection.LocalDatabaseFiles
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.db.KnownHostEntity
import hu.laurel.sqlpulse.data.db.SqlPulseDatabase
import hu.laurel.sqlpulse.data.keys.SshKeyParser
import hu.laurel.sqlpulse.data.keys.SshKeyRepository
import hu.laurel.sqlpulse.net.NetworkChange
import hu.laurel.sqlpulse.net.NetworkWatcher
import hu.laurel.sqlpulse.security.NoDeviceCredentialException
import hu.laurel.sqlpulse.security.UnlockCancelledException
import hu.laurel.sqlpulse.testing.EmbeddedSshServer
import hu.laurel.sqlpulse.testing.FakeKeystore
import hu.laurel.sqlpulse.testing.LocalServer
import hu.laurel.sqlpulse.testing.TestDatabase
import hu.laurel.sqlpulse.testing.assertNothingListensOn
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.net.ServerSocket
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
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
import org.robolectric.Shadows.shadowOf

/**
 * The tunnel lifecycle of §5, end to end: real repositories on an in-memory Room database, a real
 * SSH server ([EmbeddedSshServer]) and a fake MySQL greeting at the far end of the forward.
 *
 * Only the Keystore/biometric pair ([FakeKeystore]) and the network callback are stand-ins.
 */
@RunWith(RobolectricTestRunner::class)
class TunnelManagerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: SqlPulseDatabase
    private lateinit var keystore: FakeKeystore
    private lateinit var keys: SshKeyRepository
    private lateinit var connections: ConnectionRepository
    private val networkChanges = MutableSharedFlow<NetworkChange>(extraBufferCapacity = 4)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var manager: TunnelManager
    private val closeables = mutableListOf<AutoCloseable>()

    /** Every state the manager went through, in order. */
    private val states: MutableList<TunnelState> = Collections.synchronizedList(mutableListOf())

    private val mysql by lazy { LocalServer.greeting(LocalServer.mysqlHandshake("8.0.99-test")).also(closeables::add) }

    @Before
    fun setUp() {
        db = TestDatabase.create()
        keystore = FakeKeystore()
        keys = SshKeyRepository(context, db.sshKeys(), keystore.crypto, keystore.unlock, Dispatchers.IO)
        connections = newConnectionRepository(keystore)
        manager = newManager(connections, keys, scope)
        // Unconfined, so the collector runs inside each assignment to the state and sees every
        // step; on a pool thread a StateFlow hands over only the latest value and drops the rest.
        scope.launch(Dispatchers.Unconfined) { manager.state.collect { states += it } }
    }

    @After
    fun tearDown() {
        manager.disconnect()
        scope.cancel()
        closeables.asReversed().forEach { runCatching { it.close() } }
        db.close()
    }

    // --- the happy paths ------------------------------------------------------------------------

    @Test
    fun `a password tunnel asks about the new host key, then goes active through every step`() = runBlocking {
        val ssh = ssh(EmbeddedSshServer(password = "pw"))
        val id = save(tunnelled(ssh), sshPassword = "pw")

        manager.connect(id)
        val prompt = withTimeout(TIMEOUT) { manager.hostKeyPrompt.first { it != null } }!!
        assertEquals(ssh.port, prompt.port)
        assertNull(prompt.storedFingerprint)
        manager.acceptHostKey()

        val active = awaitActive()
        assertTrue(active.tunnelled)
        assertEquals("127.0.0.1", active.host)
        assertEquals("8.0.99-test", manager.serverVersion.value)
        assertEquals(listOf("127.0.0.1:${mysql.port}"), ssh.forwardRequests.distinct())
        // The forward is really there: the greeting comes through it.
        assertEquals("8.0.99-test", MysqlProbe.serverVersion(active.port))
        assertNotNull(db.connections().byId(id)!!.lastUsedAt)
        assertNotNull(db.knownHosts().find("127.0.0.1", ssh.port))
        assertEquals(
            listOf(
                TunnelState.Unlocking(id),
                TunnelState.Connecting(id, ConnectStep.SSH),
                TunnelState.Connecting(id, ConnectStep.MYSQL),
            ),
            states.distinct().filter { it !is TunnelState.Disconnected && it !is TunnelState.Active },
        )
        val service = shadowOf(context as Application).nextStartedService
        assertEquals(TunnelService::class.java.name, service.component!!.className)
        assertEquals(active.port, service.getIntExtra("local_port", -1))
    }

    @Test
    fun `a key tunnel unlocks the stored key and authenticates with it`() = runBlocking {
        val key = keys.generate("phone")
        val ssh = ssh(EmbeddedSshServer(authorizedKeys = listOf(SshKeyParser.publicKeyFrom(key.publicKey))))
        pinHostKey(ssh)
        val id = save(tunnelled(ssh).copy(sshAuthMethod = "KEY", sshKeyId = key.id))
        val promptsBefore = keystore.prompts.get()

        manager.connect(id)
        awaitActive()
        assertEquals("one biometric prompt for the key", promptsBefore + 1, keystore.prompts.get())
        assertNull("a pinned host is not asked about again", manager.hostKeyPrompt.value)
    }

    @Test
    fun `a jump host with its own password is unlocked alongside and carries the second hop`() = runBlocking {
        val key = keys.generate("target")
        val jump = ssh(EmbeddedSshServer(password = "jump-pw"))
        val target = ssh(EmbeddedSshServer(authorizedKeys = listOf(SshKeyParser.publicKeyFrom(key.publicKey))))
        pinHostKey(jump)
        pinHostKey(target)
        val connection = tunnelled(target).copy(
            sshAuthMethod = "KEY",
            sshKeyId = key.id,
            sshJumpHost = "127.0.0.1",
            sshJumpPort = jump.port,
            sshJumpUser = EmbeddedSshServer.USER,
            sshJumpAuthMethod = "PASSWORD",
        )
        val id = connections.save(connection, password = null, jumpSshPassword = "jump-pw".toCharArray()).id

        manager.connect(id)
        awaitActive()
        assertEquals(listOf("127.0.0.1:${target.port}"), jump.forwardRequests)
    }

    @Test
    fun `a direct connection probes the database itself and starts no service`() = runBlocking {
        val id = save(direct(engine = "MYSQL", port = mysql.port))

        manager.connect(id)
        val active = awaitActive()
        assertFalse(active.tunnelled)
        assertEquals(mysql.port, active.port)
        assertEquals("8.0.99-test", manager.serverVersion.value)
        assertNull(shadowOf(context as Application).nextStartedService)
    }

    @Test
    fun `an engine that does not speak first only has to accept the connection`() = runBlocking {
        val silent = LocalServer { it.getInputStream().read() }.also(closeables::add)
        val id = save(direct(engine = "POSTGRESQL", port = silent.port))

        manager.connect(id)
        awaitActive()
        assertNull(manager.serverVersion.value)
    }

    @Test
    fun `a SQLite file connection is active at once, with nothing to dial`() = runBlocking {
        val id = save(direct(engine = "SQLITE", port = 0).copy(dbHost = "", fileName = "x.sqlite"))

        manager.connect(id)
        val active = awaitActive()
        assertEquals(0, active.port)
        assertFalse(active.tunnelled)
        assertTrue(states.none { it is TunnelState.Unlocking })
    }

    // --- failures, layer by layer ---------------------------------------------------------------

    @Test
    fun `a connection that is gone fails locally`() = runBlocking {
        manager.connect(4242)
        assertEquals(FailureLayer.LOCAL, awaitFailed().failure.layer)
    }

    @Test
    fun `a password tunnel without a stored password fails at the key step`() = runBlocking {
        val ssh = ssh(EmbeddedSshServer(password = "pw"))
        val id = save(tunnelled(ssh))

        manager.connect(id)
        assertEquals(FailureLayer.KEY, awaitFailed().failure.layer)
        assertTrue(ssh.authenticated.isEmpty())
    }

    @Test
    fun `a cancelled unlock goes back to disconnected without an error`() = runBlocking {
        val key = keys.generate("k")
        val ssh = ssh(EmbeddedSshServer(authorizedKeys = listOf(SshKeyParser.publicKeyFrom(key.publicKey))))
        val id = save(tunnelled(ssh).copy(sshAuthMethod = "KEY", sshKeyId = key.id))
        // Waiting for Unlocking on the state itself would race: a StateFlow keeps only the latest
        // value, and the cancel can move it on to Disconnected before the test looks.
        val asked = CompletableDeferred<Unit>()
        coEvery { keystore.unlock.authenticate(any(), any(), any()) } answers {
            asked.complete(Unit)
            throw UnlockCancelledException()
        }

        manager.connect(id)
        withTimeout(TIMEOUT) { asked.await() }
        withTimeout(TIMEOUT) { manager.state.first { it is TunnelState.Disconnected } }
        assertTrue(states.none { it is TunnelState.Failed })
    }

    @Test
    fun `a phone without a screen lock is told so`() = runBlocking {
        val key = keys.generate("k")
        val ssh = ssh(EmbeddedSshServer(authorizedKeys = listOf(SshKeyParser.publicKeyFrom(key.publicKey))))
        val id = save(tunnelled(ssh).copy(sshAuthMethod = "KEY", sshKeyId = key.id))
        coEvery { keystore.unlock.authenticate(any(), any(), any()) } throws NoDeviceCredentialException()

        manager.connect(id)
        val failed = awaitFailed()
        assertEquals(FailureLayer.KEY, failed.failure.layer)
        assertEquals(context.getString(R.string.error_no_device_credential), failed.failure.message)
    }

    @Test
    fun `a refused password is an auth failure that does not blame a key`() = runBlocking {
        val ssh = ssh(EmbeddedSshServer(password = "right"))
        pinHostKey(ssh)
        val id = save(tunnelled(ssh), sshPassword = "wrong")

        manager.connect(id)
        val failure = awaitFailed().failure
        assertEquals(FailureLayer.SSH_AUTH, failure.layer)
        assertEquals(context.getString(R.string.error_auth_rejected_password), failure.message)
    }

    @Test
    fun `a refused key is an auth failure that names the key`() = runBlocking {
        val key = keys.generate("unknown to the server")
        val ssh = ssh(EmbeddedSshServer(password = "only-passwords"))
        pinHostKey(ssh)
        val id = save(tunnelled(ssh).copy(sshAuthMethod = "KEY", sshKeyId = key.id))

        manager.connect(id)
        val failure = awaitFailed().failure
        assertEquals(FailureLayer.SSH_AUTH, failure.layer)
        assertEquals(context.getString(R.string.error_auth_rejected), failure.message)
    }

    @Test
    fun `a changed host key blocks the connection and shows both fingerprints`() = runBlocking {
        val ssh = ssh(EmbeddedSshServer(password = "pw"))
        db.knownHosts().upsert(KnownHostEntity("127.0.0.1", ssh.port, "ssh-ed25519", "SHA256:old", 1L))
        val id = save(tunnelled(ssh), sshPassword = "pw")

        manager.connect(id)
        val failure = awaitFailed().failure
        assertEquals(FailureLayer.HOST_KEY, failure.layer)
        assertTrue(failure.message, failure.message.contains("SHA256:old"))
        assertTrue(failure.message, failure.message.contains(ssh.hostKeyFingerprint))
        assertNull("a changed key is never offered for acceptance", manager.hostKeyPrompt.value)

        // Only an explicit unblock lets it through, and then it is a first contact again.
        manager.forgetHostKey("127.0.0.1", ssh.port)
        assertNull(db.knownHosts().find("127.0.0.1", ssh.port))
    }

    @Test
    fun `a rejected host key fails the connection and pins nothing`() = runBlocking {
        val ssh = ssh(EmbeddedSshServer(password = "pw"))
        val id = save(tunnelled(ssh), sshPassword = "pw")

        manager.connect(id)
        withTimeout(TIMEOUT) { manager.hostKeyPrompt.first { it != null } }
        manager.rejectHostKey()

        assertEquals(FailureLayer.SSH_NETWORK, awaitFailed().failure.layer)
        assertNull(db.knownHosts().find("127.0.0.1", ssh.port))
        assertTrue(ssh.authenticated.isEmpty())
    }

    @Test
    fun `an SSH host that is not there is a network failure`() = runBlocking {
        val closed = ServerSocket(0).use { it.localPort }
        val id = save(tunnelled(sshPort = closed), sshPassword = "pw")

        manager.connect(id)
        val failure = awaitFailed().failure
        assertEquals(FailureLayer.SSH_NETWORK, failure.layer)
        assertEquals(context.getString(R.string.error_ssh_unreachable), failure.message)
    }

    @Test
    fun `a database that refuses the greeting fails the database step and closes the forward`() = runBlocking {
        val refusing = LocalServer.greeting(LocalServer.mysqlError(1130, "#HY000Host not allowed")).also(closeables::add)
        val ssh = ssh(EmbeddedSshServer(password = "pw"))
        pinHostKey(ssh)
        val id = save(tunnelled(ssh, dbPort = refusing.port), sshPassword = "pw")

        manager.connect(id)
        val failure = awaitFailed().failure
        assertEquals(FailureLayer.MYSQL, failure.layer)
        assertTrue(failure.message, failure.message.contains("Host not allowed"))
        assertTrue(states.contains(TunnelState.Connecting(id, ConnectStep.MYSQL)))
        assertFalse("the tunnel must not outlive a failed probe", tunnelAlive())
    }

    // --- after connecting -----------------------------------------------------------------------

    @Test
    fun `a network change tears the tunnel down and says which change it was`() = runBlocking {
        val ssh = ssh(EmbeddedSshServer(password = "pw"))
        pinHostKey(ssh)
        val id = save(tunnelled(ssh), sshPassword = "pw")
        manager.connect(id)
        val active = awaitActive()

        // Coming up is not a reason to drop anything.
        awaitNetworkWatch()
        networkChanges.emit(NetworkChange.CAME_UP)
        networkChanges.emit(NetworkChange.SWITCHED)

        val failure = awaitFailed(fromActive = true).failure
        assertEquals(FailureLayer.SSH_NETWORK, failure.layer)
        assertEquals(context.getString(R.string.network_changed), failure.message)
        assertNothingListensOn(active.port)
    }

    @Test
    fun `a lost network on a direct connection fails it too`() = runBlocking {
        val id = save(direct(engine = "MYSQL", port = mysql.port))
        manager.connect(id)
        awaitActive()

        awaitNetworkWatch()
        networkChanges.emit(NetworkChange.LOST)
        assertEquals(context.getString(R.string.network_lost), awaitFailed(fromActive = true).failure.message)
    }

    @Test
    fun `background pauses, foreground resumes a live tunnel`() = runBlocking {
        val ssh = ssh(EmbeddedSshServer(password = "pw"))
        pinHostKey(ssh)
        val id = save(tunnelled(ssh), sshPassword = "pw")
        manager.connect(id)
        val active = awaitActive()

        manager.onAppBackgrounded()
        val paused = manager.state.value as TunnelState.Paused
        assertEquals(active.port, paused.port)
        manager.onAppForegrounded()
        val resumed = manager.state.value as TunnelState.Active
        assertEquals(active.port, resumed.port)
    }

    @Test
    fun `foreground after the SSH server went away fails instead of pretending`() = runBlocking {
        val ssh = ssh(EmbeddedSshServer(password = "pw"))
        pinHostKey(ssh)
        val id = save(tunnelled(ssh), sshPassword = "pw")
        manager.connect(id)
        awaitActive()

        manager.onAppBackgrounded()
        ssh.close()
        // sshj notices the closed transport on its reader thread.
        withTimeout(TIMEOUT) { while (tunnelAlive()) kotlinx.coroutines.delay(50) }
        manager.onAppForegrounded()
        assertEquals(FailureLayer.SSH_NETWORK, (manager.state.value as TunnelState.Failed).failure.layer)
    }

    @Test
    fun `background and foreground do nothing when there is no tunnel`() {
        manager.onAppBackgrounded()
        assertEquals(TunnelState.Disconnected, manager.state.value)
        manager.onAppForegrounded()
        assertEquals(TunnelState.Disconnected, manager.state.value)
    }

    @Test
    fun `disconnect closes the forward, forgets the version and stops the service`() = runBlocking {
        val ssh = ssh(EmbeddedSshServer(password = "pw"))
        pinHostKey(ssh)
        val id = save(tunnelled(ssh), sshPassword = "pw")
        manager.connect(id)
        val active = awaitActive()

        manager.disconnect()
        assertEquals(TunnelState.Disconnected, manager.state.value)
        assertNull(manager.serverVersion.value)
        assertNothingListensOn(active.port)
        val stopped = shadowOf(context as Application).nextStoppedService
        assertEquals(TunnelService::class.java.name, stopped.component!!.className)
    }

    @Test
    fun `reconnect dials the last connection again`() = runBlocking {
        assertFalse("nothing to reconnect to yet", manager.reconnect())
        val ssh = ssh(EmbeddedSshServer(password = "pw"))
        pinHostKey(ssh)
        val id = save(tunnelled(ssh), sshPassword = "pw")
        manager.connect(id)
        awaitActive()
        manager.disconnect()

        states.clear()
        assertTrue(manager.reconnect())
        val again = awaitActive()
        assertEquals(id, again.connectionId)
        // The whole path again, unlock included (§5: the key is not kept between handshakes).
        assertTrue(states.any { it is TunnelState.Unlocking })
    }

    @Test
    fun `a second connect while one is running is ignored`() = runBlocking {
        val ssh = ssh(EmbeddedSshServer(password = "pw"))
        val id = save(tunnelled(ssh), sshPassword = "pw")
        manager.connect(id)
        withTimeout(TIMEOUT) { manager.hostKeyPrompt.first { it != null } }

        manager.connect(id)
        manager.acceptHostKey()
        awaitActive()
        assertEquals(1, states.count { it is TunnelState.Unlocking })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `five minutes in the background drop the connection`() = runTest {
        val virtualScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val manager = newManager(connections, keys, virtualScope, io = UnconfinedTestDispatcher(testScheduler))
        val id = save(direct(engine = "MYSQL", port = mysql.port))
        manager.connect(id)
        // The DAOs answer on Room's own threads, so this waits for real rather than in virtual time.
        val reached = manager.state.first { it is TunnelState.Active || it is TunnelState.Failed }
        assertTrue(reached.toString(), reached is TunnelState.Active)

        manager.onAppBackgrounded()
        advanceTimeBy(TunnelManager.BACKGROUND_GRACE_MS - 1_000)
        assertTrue(manager.state.value is TunnelState.Paused)
        advanceTimeBy(2_000)
        assertEquals(TunnelState.Disconnected, manager.state.value)
        virtualScope.cancel()
    }

    // --- helpers --------------------------------------------------------------------------------

    private fun newConnectionRepository(keystore: FakeKeystore) = ConnectionRepository(
        context = context,
        connections = db.connections(),
        credentials = db.credentials(),
        sshCredentials = db.sshCredentials(),
        sshJumpCredentials = db.sshJumpCredentials(),
        knownHosts = db.knownHosts(),
        crypto = keystore.crypto,
        unlock = keystore.unlock,
        localFiles = LocalDatabaseFiles(context),
        io = Dispatchers.IO,
    )

    private fun newManager(
        connections: ConnectionRepository,
        keys: SshKeyRepository,
        scope: CoroutineScope,
        io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
    ): TunnelManager {
        val network = mockk<NetworkWatcher> { every { changes } returns networkChanges }
        return TunnelManager(context, db.connections(), connections, db.knownHosts(), keys, network, io, scope)
    }

    private fun ssh(server: EmbeddedSshServer) = server.start().also(closeables::add)

    private suspend fun pinHostKey(server: EmbeddedSshServer) {
        db.knownHosts().upsert(
            KnownHostEntity("127.0.0.1", server.port, "ssh-rsa", SshKeyParser.fingerprintOf(server.hostKey.public), 1L),
        )
    }

    private fun tunnelled(ssh: EmbeddedSshServer? = null, sshPort: Int = ssh?.port ?: 22, dbPort: Int = mysql.port) =
        ConnectionEntity(
            name = "tunnel-${System.nanoTime()}", color = "Amber", useSshTunnel = true,
            sshHost = "127.0.0.1", sshPort = sshPort, sshUser = EmbeddedSshServer.USER,
            sshAuthMethod = "PASSWORD", sshKeyId = null,
            dbHost = "127.0.0.1", dbPort = dbPort, database = "app", dbUser = "app",
        )

    private fun direct(engine: String, port: Int) = ConnectionEntity(
        name = "direct-${System.nanoTime()}", color = "Teal", useSshTunnel = false,
        sshHost = "", sshUser = "", sshKeyId = null,
        dbHost = "127.0.0.1", dbPort = port, database = "app", dbUser = "app", engine = engine,
    )

    private suspend fun save(connection: ConnectionEntity, sshPassword: String? = null): Long =
        connections.save(connection, password = null, sshPassword = sshPassword?.toCharArray()).id

    private suspend fun awaitActive(): TunnelState.Active = withTimeout(TIMEOUT) {
        when (val state = manager.state.first { it is TunnelState.Active || it is TunnelState.Failed }) {
            is TunnelState.Active -> state
            else -> {
                fail("expected Active, got $state")
                error("unreachable")
            }
        }
    }

    /** @param fromActive the connection is up and the failure is still to come. */
    private suspend fun awaitFailed(fromActive: Boolean = false): TunnelState.Failed = withTimeout(TIMEOUT) {
        manager.state.first { it is TunnelState.Failed || (!fromActive && it is TunnelState.Active) }.let {
            it as? TunnelState.Failed ?: error("expected Failed, got $it")
        }
    }

    /** The watch starts right after Active; a change emitted before it subscribes is not seen. */
    private suspend fun awaitNetworkWatch() = withTimeout(TIMEOUT) {
        networkChanges.subscriptionCount.first { it > 0 }
    }

    private fun tunnelAlive(): Boolean {
        val field = TunnelManager::class.java.getDeclaredField("tunnel").apply { isAccessible = true }
        return (field.get(manager) as? SshTunnel)?.isAlive == true
    }


    private companion object {
        const val TIMEOUT = 20_000L
    }
}
