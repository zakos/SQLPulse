package hu.laurel.sqlpulse.data.connection

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.data.crypto.Sealed
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.db.KnownHostEntity
import hu.laurel.sqlpulse.data.db.QueryHistoryEntity
import hu.laurel.sqlpulse.data.db.SqlPulseDatabase
import hu.laurel.sqlpulse.data.db.SshKeyAlgorithm
import hu.laurel.sqlpulse.data.db.SshKeyEntity
import hu.laurel.sqlpulse.data.db.KeyMaterialFormat
import hu.laurel.sqlpulse.testing.DocumentsOnDisk
import hu.laurel.sqlpulse.testing.FakeKeystore
import hu.laurel.sqlpulse.testing.SqliteFiles
import hu.laurel.sqlpulse.testing.TestDatabase
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import org.robolectric.annotation.Config

/**
 * Connection profiles on Room with the keystore faked: the save rules (§5, production policy),
 * the three sealed passwords, the authorisation window, delete and duplicate including a SQLite
 * file's private copy.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en")
class ConnectionRepositoryTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: SqlPulseDatabase
    private val keystore = FakeKeystore()
    private val files = LocalDatabaseFiles(context)
    private lateinit var repository: ConnectionRepository
    private var keyId = 0L

    @Before
    fun setUp() = runBlocking {
        db = TestDatabase.create()
        repository = ConnectionRepository(
            context, db.connections(), db.credentials(), db.sshCredentials(), db.sshJumpCredentials(),
            db.knownHosts(), keystore.crypto, keystore.unlock, files, Dispatchers.IO,
        )
        keyId = db.sshKeys().insert(
            SshKeyEntity(
                name = "laptop", algorithm = SshKeyAlgorithm.ED25519, bits = 256, fingerprint = "SHA256:k",
                materialFormat = KeyMaterialFormat.ED25519_SEED, sealedPrivateKey = byteArrayOf(1),
                publicKey = "ssh-ed25519 AAAA", createdAt = 1,
            ),
        )
    }

    @After
    fun tearDown() = db.close()

    private fun connection(name: String = "reporting") = ConnectionEntity(
        name = name, color = "Amber", sshHost = "bastion.example", sshUser = "deploy", sshKeyId = keyId,
        dbHost = "10.0.0.7", database = "app", dbUser = "reader",
    )

    @Test
    fun `save inserts, then updates, and the passwords come back as typed`() = runBlocking {
        val saved = repository.save(connection(), "db sécret".toCharArray())
        assertTrue(saved.id > 0)
        assertEquals("reporting", repository.byId(saved.id)!!.name)

        repository.save(saved.copy(name = "renamed", sshAuthMethod = "PASSWORD", sshKeyId = null), null, sshPassword = "ssh pw".toCharArray())
        assertEquals("renamed", repository.observe(saved.id).first()!!.name)
        assertEquals(1, repository.observeAll().first().size)

        assertEquals("db sécret", String(repository.password(saved.id, "renamed")!!))
        assertEquals("ssh pw", String(repository.sshPassword(saved.id, "renamed")!!))
        assertNull(repository.jumpSshPassword(saved.id, "renamed"))
        assertTrue(repository.hasPassword(saved.id))
        assertTrue(repository.hasSshPassword(saved.id))
        assertFalse(repository.hasJumpSshPassword(saved.id))
    }

    @Test
    fun `passwords are stored sealed, never as text`() = runBlocking {
        val saved = repository.save(connection(), "plain-text-password".toCharArray())
        val stored = db.credentials().byConnection(saved.id)!!.sealedPassword
        assertFalse(String(stored, Charsets.ISO_8859_1).contains("plain-text-password"))
        assertEquals(12, Sealed.decode(stored).iv.size)
    }

    @Test
    fun `the password array handed in is wiped after saving`() = runBlocking {
        val typed = "wipe me".toCharArray()
        repository.save(connection(), typed)
        assertTrue(typed.all { it == '\u0000' })
    }

    @Test
    fun `null keeps a stored password and an empty one clears it`() = runBlocking {
        val saved = repository.save(connection(), "first".toCharArray(), jumpSshPassword = "jump".toCharArray())
        repository.save(saved, null)
        assertEquals("first", String(repository.password(saved.id, "c")!!))
        assertEquals("jump", String(repository.jumpSshPassword(saved.id, "c")!!))

        repository.save(saved, CharArray(0), jumpSshPassword = CharArray(0))
        assertFalse(repository.hasPassword(saved.id))
        assertFalse(repository.hasJumpSshPassword(saved.id))
        assertNull(repository.password(saved.id, "c"))
    }

    @Test
    fun `a lapsed keystore window asks once, on save and on unseal`() = runBlocking {
        keystore.pendingAuthRefusals.set(1)
        val saved = repository.save(connection(), "pw".toCharArray())
        assertEquals(1, keystore.prompts.get())

        assertEquals("pw", String(repository.password(saved.id, "c")!!))
        assertEquals(1, keystore.prompts.get())

        keystore.pendingAuthRefusals.set(1)
        assertEquals("pw", String(repository.password(saved.id, "c")!!))
        assertEquals(2, keystore.prompts.get())
    }

    @Test
    fun `an imported password is sealed under this device's key`() = runBlocking {
        val blob = repository.sealImportedPassword("from backup".toCharArray(), "import")
        val saved = repository.save(connection(), null)
        db.credentials().upsert(hu.laurel.sqlpulse.data.db.DbCredentialEntity(saved.id, blob))
        assertEquals("from backup", String(repository.password(saved.id, "c")!!))
    }

    @Test
    fun `a tunnel entered with a key cannot be saved without one, on either hop`() = runBlocking {
        assertRefused { repository.save(connection().copy(sshKeyId = null), null) }
        assertRefused { repository.save(connection().copy(sshJumpHost = "jump", sshJumpAuthMethod = "KEY", sshJumpKeyId = null), null) }
        // Without a tunnel, or with a password, there is no key to need.
        repository.save(connection().copy(useSshTunnel = false, sshKeyId = null), null)
        repository.save(connection().copy(sshAuthMethod = "PASSWORD", sshKeyId = null), null)
        repository.save(connection().copy(sshJumpHost = "jump", sshJumpAuthMethod = "PASSWORD"), null)
        assertEquals(3, db.connections().observeAll().first().size)
    }

    @Test
    fun `production refuses clear text and long statements, but not a local file`() = runBlocking {
        val prod = connection().copy(environment = "PRODUCTION")
        assertRefused { repository.save(prod.copy(useSshTunnel = false, sslMode = "DISABLED"), null) }
        assertRefused { repository.save(prod.copy(queryTimeoutSeconds = 3600), null) }
        repository.save(prod.copy(useSshTunnel = false, sslMode = "REQUIRED"), null)
        repository.save(prod, null)
        repository.save(prod.copy(engine = "SQLITE", useSshTunnel = false, sshKeyId = null), null)
        assertEquals(3, db.connections().observeAll().first().size)
    }

    @Test
    fun `delete removes credentials, the pinned host key, history and the file copy`() = runBlocking {
        val saved = repository.save(connection(), "pw".toCharArray(), sshPassword = "s".toCharArray(), jumpSshPassword = "j".toCharArray())
        db.knownHosts().upsert(KnownHostEntity("bastion.example", 22, "ssh-ed25519", "SHA256:h", 1))
        db.knownHosts().upsert(KnownHostEntity("other.example", 22, "ssh-ed25519", "SHA256:o", 1))
        db.queryHistory().insert(QueryHistoryEntity(connectionId = saved.id, sql = "SELECT 1", executedAt = 1, durationMs = 1, rowCount = 1))
        files.pathFor(saved.id).apply { parentFile!!.mkdirs(); writeText("copy") }

        repository.delete(saved)

        assertNull(repository.byId(saved.id))
        assertFalse(repository.hasPassword(saved.id))
        assertFalse(repository.hasSshPassword(saved.id))
        assertFalse(repository.hasJumpSshPassword(saved.id))
        assertNull(db.knownHosts().find("bastion.example", 22))
        assertEquals("SHA256:o", db.knownHosts().find("other.example", 22)!!.fingerprint)
        assertTrue(db.queryHistory().observeRecent(saved.id, 10).first().isEmpty())
        assertFalse(files.pathFor(saved.id).exists())
    }

    @Test
    fun `a duplicate is named as one, has no password and has never been used`() = runBlocking {
        val saved = repository.save(connection().copy(lastUsedAt = 50), "pw".toCharArray())
        val copy = repository.duplicate(saved)

        assertNotEquals(saved.id, copy.id)
        assertEquals("Duplicate — reporting", copy.name)
        assertNull(copy.lastUsedAt)
        assertFalse(repository.hasPassword(copy.id))
        assertEquals(saved.copy(id = copy.id, name = copy.name, lastUsedAt = null), repository.byId(copy.id))
    }

    @Test
    fun `a duplicated SQLite connection gets a file of its own`() = runBlocking {
        DocumentsOnDisk.install(File(context.cacheDir, "documents"))
        SqliteFiles.create(File(DocumentsOnDisk.directory, "local.db"))
        val saved = repository.save(
            connection().copy(engine = "SQLITE", useSshTunnel = false, sshKeyId = null, fileUri = DocumentsOnDisk.uriOf("local.db").toString()),
            null,
        )
        val staged = files.stage(DocumentsOnDisk.uriOf("local.db"))
        files.commit(staged.file, saved.id, staged.source)

        val copy = repository.duplicate(saved)
        assertTrue(files.pathFor(copy.id).isFile)
        assertArrayEquals(files.pathFor(saved.id).readBytes(), files.pathFor(copy.id).readBytes())
        SqliteFiles.insert(files.pathFor(copy.id), "only in the duplicate")
        assertEquals(3, SqliteFiles.count(files.pathFor(saved.id)))
    }

    private suspend fun assertRefused(block: suspend () -> Unit) {
        try {
            block()
            fail("expected the save to be refused")
        } catch (expected: IllegalArgumentException) {
        }
    }
}
