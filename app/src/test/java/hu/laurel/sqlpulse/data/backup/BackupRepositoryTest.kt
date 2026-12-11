package hu.laurel.sqlpulse.data.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.data.connection.CertificateStore
import hu.laurel.sqlpulse.data.connection.ConnectionRepository
import hu.laurel.sqlpulse.data.connection.LocalDatabaseFiles
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.db.SavedQueryEntity
import hu.laurel.sqlpulse.data.db.SqlPulseDatabase
import hu.laurel.sqlpulse.data.keys.SshKeyRepository
import hu.laurel.sqlpulse.testing.DocumentsOnDisk
import hu.laurel.sqlpulse.testing.FakeKeystore
import hu.laurel.sqlpulse.testing.TestDatabase
import io.mockk.coEvery
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A backup taken on one "device" and restored on another: two Room databases and two fake
 * keystores, so every secret really is unsealed on one side and re-sealed under a different key
 * on the other. The file in between is the real encrypted format.
 */
@RunWith(RobolectricTestRunner::class)
class BackupRepositoryTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var phoneA: Device
    private lateinit var phoneB: Device
    private val passphrase = "correct horse battery staple"

    private inner class Device {
        val keystore = FakeKeystore()
        val db: SqlPulseDatabase = TestDatabase.create()
        val keys = SshKeyRepository(context, db.sshKeys(), keystore.crypto, keystore.unlock, Dispatchers.IO)
        val connections = ConnectionRepository(
            context, db.connections(), db.credentials(), db.sshCredentials(), db.sshJumpCredentials(),
            db.knownHosts(), keystore.crypto, keystore.unlock, LocalDatabaseFiles(context), Dispatchers.IO,
        )
        val certificates = CertificateStore(context, Dispatchers.IO)
        val backup = BackupRepository(
            context, db, db.connections(), db.credentials(), db.sshCredentials(), db.sshJumpCredentials(),
            db.savedQueries(), db.sshKeys(), keys, connections, certificates, Dispatchers.IO,
        )

        suspend fun all() = db.connections().observeAll().first()
        suspend fun named(name: String) = all().single { it.name == name }
    }

    @Before
    fun setUp() {
        phoneA = Device()
        phoneB = Device()
    }

    @After
    fun tearDown() {
        phoneA.db.close()
        phoneB.db.close()
        File(context.filesDir, "ca").deleteRecursively()
    }

    private fun profile(name: String, keyId: Long?) = ConnectionEntity(
        name = name, color = "Teal", sshHost = "bastion.example", sshPort = 2222, sshUser = "deploy",
        sshKeyId = keyId, dbHost = "10.0.0.7", dbPort = 5432, database = "app", dbUser = "reader",
        environment = "TEST", engine = "POSTGRES", sslMode = "VERIFY_CA", caCertificate = "corp-ca.pem",
        queryTimeoutSeconds = 45, lastUsedAt = 99,
    )

    /** Phone A: one key, one fully configured connection, one SQLite file connection, a CA. */
    private suspend fun seedPhoneA(): Long {
        val key = phoneA.keys.generate("laptop key")
        val jumpKey = phoneA.keys.generate("jump key")
        val saved = phoneA.connections.save(
            profile("reporting", key.id).copy(
                sshJumpHost = "jump.example", sshJumpUser = "hop", sshJumpAuthMethod = "KEY", sshJumpKeyId = jumpKey.id,
            ),
            password = "db pässword".toCharArray(),
            sshPassword = "ssh secret".toCharArray(),
            jumpSshPassword = "jump secret".toCharArray(),
        )
        phoneA.db.savedQueries().upsert(SavedQueryEntity(connectionId = saved.id, name = "slow", sql = "SELECT pg_sleep(:s)", parameters = "{\"s\":\"1\"}"))
        phoneA.db.savedQueries().upsert(SavedQueryEntity(connectionId = saved.id, name = "count", sql = "SELECT count(*) FROM t", parameters = ""))
        phoneA.connections.save(
            ConnectionEntity(
                name = "local file", color = "Amber", useSshTunnel = false, sshHost = "", sshUser = "", sshKeyId = null,
                dbHost = "", database = "main", dbUser = "", engine = "SQLITE", fileUri = "content://picker/doc/7", fileName = "shop.db",
            ),
            null,
        )
        phoneA.certificates.write("corp-ca.pem", CA_PEM)
        phoneA.certificates.write("orphan.pem", "-----BEGIN CERTIFICATE-----\norphan\n-----END CERTIFICATE-----\n")
        return saved.id
    }

    /** What travels between the phones: the encrypted file, read back with the passphrase. */
    private suspend fun transfer(includeSecrets: Boolean): BackupPayload {
        val bytes = BackupFile.write(phoneA.backup.collect(includeSecrets), passphrase.toCharArray(), phoneA.backup.appVersion)
        File(context.filesDir, "ca").deleteRecursively() // the other phone has none of A's files
        return BackupFile.read(bytes, passphrase.toCharArray())
    }

    private suspend fun restore(payload: BackupPayload, resolution: MergeResolution = MergeResolution.KEEP_BOTH): ImportOutcome =
        phoneB.backup.apply(payload, BackupMerge.plan(payload, phoneB.backup.connectionNames(), resolution))

    @Test
    fun `a full backup restores every connection, password, key, query and certificate on another phone`() = runBlocking {
        seedPhoneA()
        val outcome = restore(transfer(includeSecrets = true))

        assertEquals(ImportOutcome(connectionsImported = 2, savedQueriesImported = 2, keysImported = 2, certificatesImported = 1), outcome)
        val reporting = phoneB.named("reporting")
        val original = phoneA.named("reporting")
        assertEquals(
            original.copy(id = reporting.id, sshKeyId = reporting.sshKeyId, sshJumpKeyId = reporting.sshJumpKeyId, lastUsedAt = null),
            reporting,
        )
        assertEquals("db pässword", String(phoneB.connections.password(reporting.id, "r")!!))
        assertEquals("ssh secret", String(phoneB.connections.sshPassword(reporting.id, "r")!!))
        assertEquals("jump secret", String(phoneB.connections.jumpSshPassword(reporting.id, "r")!!))

        // The keys open on B, under B's keystore, as the same key pairs.
        for ((id, name) in listOf(reporting.sshKeyId!! to "laptop key", reporting.sshJumpKeyId!! to "jump key")) {
            val onB = phoneB.keys.byId(id)!!
            val onA = phoneA.db.sshKeys().observeAll().first().single { it.name == name }
            assertEquals(onA.fingerprint, onB.fingerprint)
            assertFalse("re-sealed under B's own key", onA.sealedPrivateKey.contentEquals(onB.sealedPrivateKey))
            assertArrayEquals(phoneA.keys.unlockKeyPair(onA).public.encoded, phoneB.keys.unlockKeyPair(onB).public.encoded)
        }

        assertEquals(listOf("count", "slow"), phoneB.db.savedQueries().observeAll(reporting.id).first().map { it.name })
        assertEquals(CA_PEM, phoneB.certificates.read("corp-ca.pem"))
        assertEquals("an unnamed certificate is not carried", listOf("corp-ca.pem"), phoneB.certificates.list())

        val file = phoneB.named("local file")
        assertNull("the picker grant belongs to the other phone", file.fileUri)
        assertEquals("shop.db", file.fileName)
    }

    @Test
    fun `a settings-only backup carries no secret and says which keys must be imported again`() = runBlocking {
        seedPhoneA()
        val payload = transfer(includeSecrets = false)
        assertTrue(payload.connections.all { it.dbPassword == null && it.sshPassword == null && it.jumpSshPassword == null })
        assertTrue(payload.sshKeys.all { it.privateKeyBase64 == null })

        val outcome = restore(payload)
        assertEquals(2, outcome.keysWithoutMaterial)
        assertEquals(1, outcome.connectionsMissingKey)
        assertEquals(0, outcome.keysImported)
        val reporting = phoneB.named("reporting")
        assertNull(reporting.sshKeyId)
        assertNull(reporting.sshJumpKeyId)
        assertFalse(phoneB.connections.hasPassword(reporting.id))
    }

    @Test
    fun `settings-only asks for nothing, a full backup unlocks each key`() = runBlocking {
        seedPhoneA()
        val before = phoneA.keystore.prompts.get()
        phoneA.backup.collect(includeSecrets = false)
        assertEquals(before, phoneA.keystore.prompts.get())
        phoneA.backup.collect(includeSecrets = true)
        assertEquals("one prompt per private key", before + 2, phoneA.keystore.prompts.get())
    }

    @Test
    fun `a key the other phone already has is linked, not imported twice`() = runBlocking {
        seedPhoneA()
        val payload = transfer(includeSecrets = true)
        restore(payload)
        val keysBefore = phoneB.db.sshKeys().observeAll().first()

        val again = restore(payload)
        assertEquals(0, again.keysImported)
        assertEquals(keysBefore, phoneB.db.sshKeys().observeAll().first())
        val copy = phoneB.named("reporting (imported)")
        assertEquals(phoneB.named("reporting").sshKeyId, copy.sshKeyId)
    }

    @Test
    fun `replace swaps the existing connection with its queries and passwords, skip leaves it alone`() = runBlocking {
        seedPhoneA()
        val payload = transfer(includeSecrets = true)
        val existing = phoneB.connections.save(
            ConnectionEntity(name = "reporting", color = "Red", useSshTunnel = false, sshHost = "", sshUser = "", sshKeyId = null, dbHost = "old", database = "old", dbUser = "old"),
            "old password".toCharArray(),
        )
        phoneB.db.savedQueries().upsert(SavedQueryEntity(connectionId = existing.id, name = "old query", sql = "SELECT 1", parameters = ""))

        val skipped = restore(payload, MergeResolution.SKIP)
        assertEquals(1, skipped.connectionsSkipped)
        assertEquals("old", phoneB.named("reporting").dbHost)

        val replaced = restore(payload, MergeResolution.REPLACE)
        // "local file" came in with the skipped run, so this time it is replaced as well.
        assertEquals(2, replaced.connectionsReplaced)
        assertEquals(1, phoneB.all().count { it.name == "local file" })
        val reporting = phoneB.named("reporting")
        assertEquals("10.0.0.7", reporting.dbHost)
        assertNull(phoneB.db.credentials().byConnection(existing.id))
        assertTrue(phoneB.db.savedQueries().observeAll(existing.id).first().isEmpty())
        assertEquals("db pässword", String(phoneB.connections.password(reporting.id, "r")!!))
        assertEquals(1, phoneB.all().count { it.name == "reporting" })
    }

    @Test
    fun `a prompt dismissed half-way leaves nothing behind`() = runBlocking {
        seedPhoneA()
        val payload = transfer(includeSecrets = true)
        // The keys seal fine; then the password key's window has passed and the user says no.
        phoneB.keystore.pendingAuthRefusals.set(1)
        coEvery { phoneB.keystore.unlock.authenticateUser(any(), any()) } throws IllegalStateException("dismissed")

        try {
            restore(payload)
            fail("the dismissal must stop the import")
        } catch (expected: IllegalStateException) {
        }
        assertTrue(phoneB.all().isEmpty())
        assertTrue(phoneB.db.sshKeys().observeAll().first().isEmpty())
        assertTrue(phoneB.certificates.list().isEmpty())
    }

    @Test
    fun `the file is written to and read from the place the picker chose`() = runBlocking {
        seedPhoneA()
        DocumentsOnDisk.install(File(context.cacheDir, "documents"))
        val uri = DocumentsOnDisk.uriOf("sqlpulse.backup")
        File(DocumentsOnDisk.directory, "sqlpulse.backup").writeText("an older, longer file that must be truncated ".repeat(400))

        phoneA.backup.writeTo(uri, phoneA.backup.collect(false), passphrase.toCharArray())
        val payload = BackupFile.read(phoneA.backup.readFile(uri), passphrase.toCharArray())
        assertEquals(listOf("reporting", "local file").sorted(), payload.connections.map { it.name }.sorted())
    }

    private companion object {
        const val CA_PEM = "-----BEGIN CERTIFICATE-----\nMIIBcorp\n-----END CERTIFICATE-----\n"
    }
}
