package hu.laurel.sqlpulse.ui.keys

import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.keys.SshKeyRepository
import hu.laurel.sqlpulse.testing.DocumentsOnDisk
import hu.laurel.sqlpulse.testing.LiveSqlite
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.TestKeys
import hu.laurel.sqlpulse.testing.awaitUntil
import hu.laurel.sqlpulse.testing.clearForTest
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The key store page over the real repository (keystore faked): importing, generating, the
 * passphrase question, the reasons a key is refused, the lock after five wrong passphrases,
 * deleting a key a connection still uses, and reading a key file the user picked.
 */
@RunWith(RobolectricTestRunner::class)
class KeyStoreViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private lateinit var live: LiveSqlite
    private lateinit var repository: SshKeyRepository
    private var vm: KeyStoreViewModel? = null

    @Before
    fun setUp() {
        live = LiveSqlite()
        repository = SshKeyRepository(live.context, live.db.sshKeys(), live.keystore.crypto, live.keystore.unlock, Dispatchers.IO)
        DocumentsOnDisk.install(File(live.context.cacheDir, "picked"))
    }

    @After
    fun tearDown() {
        vm?.clearForTest()
        live.close()
    }

    private fun TestScope.page(): KeyStoreViewModel {
        val created = KeyStoreViewModel(live.context, repository, Dispatchers.IO).also { vm = it }
        backgroundScope.launch { created.keys.collect {} }
        runCurrent()
        return created
    }

    private fun TestScope.settled(vm: KeyStoreViewModel): KeyImportState {
        awaitUntil(message = "the key work to finish") { !vm.importState.value.busy }
        return vm.importState.value
    }

    private fun string(id: Int, vararg args: Any) = live.context.getString(id, *args)

    @Test
    fun `an imported key is listed and its public half is shown`() = runTest(main.dispatcher) {
        val vm = page()
        val pair = TestKeys.ed25519()
        vm.import("deploy", TestKeys.openSsh(pair), null)
        val state = settled(vm)
        assertNull(state.error)
        assertFalse(state.addedKeyGenerated)
        assertTrue(state.addedPublicKey!!.startsWith("ssh-ed25519 "))
        awaitUntil { vm.keys.value.map { it.name } == listOf("deploy") }
        assertEquals(TestKeys.fingerprint(pair), vm.keys.value.single().fingerprint)

        vm.dismissImportState()
        assertEquals(KeyImportState(), vm.importState.value)

        vm.import("again", TestKeys.openSsh(pair), null)
        assertEquals(string(R.string.error_key_duplicate, "deploy"), settled(vm).error)
        vm.clearError()
        assertNull(vm.importState.value.error)
    }

    @Test
    fun `a generated key is marked as made here, and a blank name gets one`() = runTest(main.dispatcher) {
        val vm = page()
        vm.generate("  ".trim())
        val state = settled(vm)
        assertTrue(state.addedKeyGenerated)
        awaitUntil { vm.keys.value.size == 1 }
        assertTrue(vm.keys.value.single().name.startsWith("key-"))
    }

    @Test
    fun `an encrypted key asks for its passphrase, and the right one opens it`() = runTest(main.dispatcher) {
        val vm = page()
        val text = TestKeys.openSsh(TestKeys.rsa(), passphrase = "correct horse")
        vm.onKeyTextChanged(text)
        assertTrue(vm.importState.value.needsPassphrase)
        vm.onKeyTextChanged("")
        assertFalse(vm.importState.value.needsPassphrase)

        val passphrase = "correct horse".toCharArray()
        vm.import("rsa", text, passphrase)
        assertNull(settled(vm).error)
        assertTrue("the passphrase is wiped once used", passphrase.all { it == '\u0000' })
    }

    @Test
    fun `refused keys say why`() = runTest(main.dispatcher) {
        val vm = page()
        vm.import("dsa", TestKeys.pkcs8(TestKeys.dsa()), null)
        assertEquals(string(R.string.error_key_dsa), settled(vm).error)
        vm.import("junk", "not a key at all", null)
        assertEquals(string(R.string.error_key_unreadable), settled(vm).error)
        assertTrue(vm.keys.value.isEmpty())
    }

    @Test
    fun `five wrong passphrases lock the field for thirty seconds`() = runTest(main.dispatcher) {
        val vm = page()
        val text = TestKeys.openSsh(TestKeys.ed25519(), passphrase = "right")
        repeat(4) {
            vm.import("k", text, "wrong".toCharArray())
            assertEquals(string(R.string.error_passphrase), settled(vm).error)
            assertEquals(0, vm.importState.value.lockedForSeconds)
        }
        vm.import("k", text, "wrong".toCharArray())
        awaitUntil(message = "the lock") { vm.importState.value.lockedForSeconds == 30 }
        assertEquals(
            live.context.resources.getQuantityString(R.plurals.error_passphrase_backoff, 30, 30),
            vm.importState.value.error,
        )

        vm.import("k", text, "right".toCharArray())
        runCurrent()
        assertTrue("a locked field takes nothing", vm.keys.value.isEmpty())

        advanceTimeBy(29_000)
        runCurrent()
        assertEquals(1, vm.importState.value.lockedForSeconds)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(0, vm.importState.value.lockedForSeconds)
        assertNull(vm.importState.value.error)

        vm.import("k", text, "right".toCharArray())
        assertNull(settled(vm).error)
        awaitUntil { vm.keys.value.size == 1 }
    }

    @Test
    fun `a key a connection uses is not deleted, an unused one is`() = runTest(main.dispatcher) {
        val vm = page()
        val used = runBlocking { repository.import("used", TestKeys.openSsh(TestKeys.ed25519()), null) }
        val spare = runBlocking { repository.import("spare", TestKeys.openSsh(TestKeys.ed25519()), null) }
        runBlocking {
            live.connections.save(
                ConnectionEntity(
                    name = "db", color = "Blue", sshHost = "h", sshUser = "u", sshKeyId = used.id,
                    dbHost = "db", database = "app", dbUser = "app",
                ),
                password = null,
            )
        }
        awaitUntil { vm.keys.value.size == 2 }

        vm.delete(used)
        awaitUntil { vm.importState.value.error != null }
        assertEquals(live.context.resources.getQuantityString(R.plurals.key_in_use, 1, 1), vm.importState.value.error)
        vm.delete(spare)
        awaitUntil { vm.keys.value.map { it.name } == listOf("used") }
    }

    @Test
    fun `a picked key file is read, and an unreadable one says so`() = runTest(main.dispatcher) {
        val vm = page()
        val text = TestKeys.openSsh(TestKeys.ed25519(), passphrase = "p")
        File(DocumentsOnDisk.directory, "id_ed25519").writeText(text)
        var loaded: String? = null
        vm.loadFromUri(DocumentsOnDisk.uriOf("id_ed25519")) { loaded = it }
        awaitUntil { loaded != null }
        assertEquals(text, loaded)
        assertTrue(vm.importState.value.needsPassphrase)

        vm.loadFromUri(DocumentsOnDisk.uriOf("missing")) { loaded = "called" }
        assertEquals(string(R.string.error_key_unreadable), settled(vm).error.also { assertEquals(text, loaded) })
    }
}
