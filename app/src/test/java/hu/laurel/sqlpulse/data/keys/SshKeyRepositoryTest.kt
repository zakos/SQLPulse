package hu.laurel.sqlpulse.data.keys

import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.db.KeyMaterialFormat
import hu.laurel.sqlpulse.data.db.SqlPulseDatabase
import hu.laurel.sqlpulse.data.db.SshKeyAlgorithm
import hu.laurel.sqlpulse.data.crypto.Sealed
import hu.laurel.sqlpulse.testing.FakeKeystore
import hu.laurel.sqlpulse.testing.TestDatabase
import hu.laurel.sqlpulse.testing.TestKeys
import java.security.KeyFactory
import java.security.interfaces.ECPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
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

/** The key store (§5): import, generate, seal, unlock, delete — against a real Room database. */
@RunWith(RobolectricTestRunner::class)
class SshKeyRepositoryTest {

    private lateinit var db: SqlPulseDatabase
    private lateinit var keystore: FakeKeystore
    private lateinit var repository: SshKeyRepository

    @Before
    fun setUp() {
        db = TestDatabase.create()
        keystore = FakeKeystore()
        repository = SshKeyRepository(
            context = ApplicationProvider.getApplicationContext(),
            dao = db.sshKeys(),
            crypto = keystore.crypto,
            unlock = keystore.unlock,
            io = Dispatchers.IO,
        )
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `an imported key is stored sealed and unlocks to the same key pair`() = runBlocking {
        val pair = TestKeys.rsa()
        val entity = repository.import("prod", TestKeys.openSsh(pair, "pw"), "pw".toCharArray())

        assertEquals(SshKeyAlgorithm.RSA, entity.algorithm)
        assertEquals(KeyMaterialFormat.PKCS8_DER, entity.materialFormat)
        assertEquals(TestKeys.fingerprint(pair), entity.fingerprint)
        assertTrue(entity.publicKey, entity.publicKey.endsWith(" sqlpulse-prod"))
        // What is stored is ciphertext, not the PKCS#8 bytes.
        val sealed = Sealed.decode(entity.sealedPrivateKey)
        assertFalse(sealed.ciphertext.toList().windowed(pair.private.encoded.size).any { it == pair.private.encoded.toList() })
        assertEquals(1, keystore.prompts.get())

        val unlocked = repository.unlockKeyPair(repository.byId(entity.id)!!)
        assertArrayEquals(pair.private.encoded, unlocked.private.encoded)
        assertEquals(TestKeys.fingerprint(pair), SshKeyParser.fingerprintOf(unlocked.public))
        // Unlocking asks again: the user key authorises per use.
        assertEquals(2, keystore.prompts.get())
    }

    @Test
    fun `a generated ed25519 key unlocks to the key whose public half it shows`() = runBlocking {
        val entity = repository.generate("phone")

        assertEquals(SshKeyAlgorithm.ED25519, entity.algorithm)
        assertEquals(KeyMaterialFormat.ED25519_SEED, entity.materialFormat)
        val pair = repository.unlockKeyPair(entity)
        val shown = SshKeyParser.publicKeyFrom(entity.publicKey)
        assertEquals(SshKeyParser.fingerprintOf(shown), SshKeyParser.fingerprintOf(pair.public))
        assertEquals(entity.fingerprint, SshKeyParser.fingerprintOf(pair.public))
    }

    @Test
    fun `importing the same key twice names the first one`() = runBlocking {
        val text = TestKeys.openSsh(TestKeys.ed25519())
        repository.import("first", text, null)

        try {
            repository.import("second", text, null)
            fail("expected a duplicate")
        } catch (e: DuplicateKeyException) {
            assertEquals("first", e.existingName)
        }
        assertEquals(1, repository.observeKeys().first().size)
    }

    @Test
    fun `a refused key never reaches the biometric prompt`() = runBlocking {
        try {
            repository.import("short", TestKeys.openSsh(TestKeys.rsa(1024)), null)
            fail("expected a rejection")
        } catch (e: KeyRejectedException) {
            assertEquals(KeyRejection.RsaTooShort(1024), e.rejection)
        }
        assertEquals(0, keystore.prompts.get())
        assertTrue(repository.observeKeys().first().isEmpty())
    }

    @Test
    fun `a key in use by a connection, directly or as a jump key, cannot be deleted`() = runBlocking {
        val direct = repository.generate("direct")
        val jump = repository.generate("jump")
        val free = repository.generate("free")
        db.connections().insert(connection("a", keyId = direct.id))
        db.connections().insert(connection("b", keyId = null, jumpKeyId = jump.id))

        for (key in listOf(direct, jump)) {
            try {
                repository.delete(key.id)
                fail("expected ${key.name} to be in use")
            } catch (e: KeyInUseException) {
                assertEquals(1, e.connections)
            }
        }
        repository.delete(free.id)
        assertNull(repository.byId(free.id))
        assertEquals(listOf("jump", "direct"), repository.observeKeys().first().map { it.name }.filter { it != "free" }.sortedDescending())
    }

    @Test
    fun `backup export and re-import go through the keystore both ways`() = runBlocking {
        val pair = TestKeys.ecdsa()
        val entity = repository.import("ec", TestKeys.pkcs8(pair), null)

        val material = repository.exportMaterial(entity)
        // The same key, not necessarily the same bytes: the PKCS#8 encoding may or may not carry
        // the public point alongside the scalar.
        assertEquals((pair.private as ECPrivateKey).s, ecScalar(material))

        val resealed = repository.sealImportedMaterial(material, "ec")
        val copy = entity.copy(id = 0, name = "ec copy", fingerprint = "other", sealedPrivateKey = resealed)
        val id = db.sshKeys().insert(copy)
        val unlocked = repository.unlockKeyPair(db.sshKeys().byId(id)!!)
        assertEquals((pair.private as ECPrivateKey).s, (unlocked.private as ECPrivateKey).s)
    }

    private fun ecScalar(pkcs8: ByteArray) =
        (KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8)) as ECPrivateKey).s

    private fun connection(name: String, keyId: Long?, jumpKeyId: Long? = null) = ConnectionEntity(
        name = name, color = "Amber", sshHost = "ssh.example", sshUser = "u", sshKeyId = keyId,
        sshJumpHost = jumpKeyId?.let { "jump.example" }, sshJumpUser = jumpKeyId?.let { "j" },
        sshJumpAuthMethod = jumpKeyId?.let { "KEY" }, sshJumpKeyId = jumpKeyId,
        dbHost = "127.0.0.1", database = "app", dbUser = "app",
    )
}
