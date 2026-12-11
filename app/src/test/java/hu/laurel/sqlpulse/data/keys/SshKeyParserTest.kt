package hu.laurel.sqlpulse.data.keys

import hu.laurel.sqlpulse.data.db.KeyMaterialFormat
import hu.laurel.sqlpulse.data.db.SshKeyAlgorithm
import hu.laurel.sqlpulse.testing.TestKeys
import java.security.KeyPair
import java.security.Signature
import net.i2p.crypto.eddsa.EdDSAEngine
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Every key format the import screen accepts or refuses (§5), with freshly generated keys.
 *
 * Robolectric only for `android.util.Base64`, which the parser uses for fingerprints and the
 * authorized_keys line. The fingerprints are checked against Apache SSHD's own computation, which
 * prints the same `SHA256:` form as `ssh-keygen -l`.
 */
@RunWith(RobolectricTestRunner::class)
class SshKeyParserTest {

    // --- OpenSSH v1 -----------------------------------------------------------------------------

    @Test
    fun `an unencrypted OpenSSH ed25519 key is read with its fingerprint and public line`() {
        val pair = TestKeys.ed25519()
        val text = TestKeys.openSsh(pair)

        assertFalse(SshKeyParser.isEncrypted(text))
        val parsed = SshKeyParser.parse(text, null)

        assertEquals(SshKeyAlgorithm.ED25519, parsed.algorithm)
        assertEquals(256, parsed.bits)
        assertEquals(TestKeys.fingerprint(pair), parsed.fingerprint)
        assertTrue(parsed.publicKey, parsed.publicKey.startsWith("ssh-ed25519 AAAA"))
        assertSignsLike(parsed.keyPair, pair)
    }

    @Test
    fun `an unencrypted OpenSSH RSA key is read`() {
        val pair = TestKeys.rsa(3072)
        val parsed = SshKeyParser.parse(TestKeys.openSsh(pair), null)

        assertEquals(SshKeyAlgorithm.RSA, parsed.algorithm)
        assertEquals(3072, parsed.bits)
        assertEquals(TestKeys.fingerprint(pair), parsed.fingerprint)
        assertTrue(parsed.publicKey.startsWith("ssh-rsa "))
    }

    @Test
    fun `OpenSSH ECDSA keys are read on all three curves`() {
        mapOf("secp256r1" to 256, "secp384r1" to 384, "secp521r1" to 521).forEach { (curve, bits) ->
            val pair = TestKeys.ecdsa(curve)
            val parsed = SshKeyParser.parse(TestKeys.openSsh(pair), null)
            assertEquals(curve, SshKeyAlgorithm.ECDSA, parsed.algorithm)
            assertEquals(curve, bits, parsed.bits)
            assertEquals(curve, TestKeys.fingerprint(pair), parsed.fingerprint)
            assertTrue(parsed.publicKey, parsed.publicKey.startsWith("ecdsa-sha2-nistp$bits "))
        }
    }

    @Test
    fun `an encrypted OpenSSH key is recognised as such and opens with its passphrase`() {
        val pair = TestKeys.ed25519()
        val text = TestKeys.openSsh(pair, passphrase = "correct horse")

        assertTrue(SshKeyParser.isEncrypted(text))
        val parsed = SshKeyParser.parse(text, "correct horse".toCharArray())

        assertEquals(TestKeys.fingerprint(pair), parsed.fingerprint)
        assertSignsLike(parsed.keyPair, pair)
    }

    @Test
    fun `an encrypted OpenSSH key with a wrong or missing passphrase asks again`() {
        val text = TestKeys.openSsh(TestKeys.rsa(), passphrase = "correct horse")

        assertRejected(KeyRejection.WrongPassphrase) { SshKeyParser.parse(text, "battery staple".toCharArray()) }
        assertRejected(KeyRejection.WrongPassphrase) { SshKeyParser.parse(text, null) }
    }

    // --- PEM and PKCS#8 -------------------------------------------------------------------------

    @Test
    fun `a legacy PEM RSA key is read`() {
        // Legacy EC PEM ("BEGIN EC PRIVATE KEY") is covered with ssh-keygen's and openssl's own
        // output in SshKeygenKeysTest: Bouncy Castle's writer leaves the curve out of the public
        // half, which no real tool does.
        val rsa = TestKeys.rsa()
        val rsaText = TestKeys.legacyPem(rsa)
        assertTrue(rsaText.contains("BEGIN RSA PRIVATE KEY"))
        assertFalse(SshKeyParser.isEncrypted(rsaText))
        assertEquals(TestKeys.fingerprint(rsa), SshKeyParser.parse(rsaText, null).fingerprint)
    }

    @Test
    fun `an encrypted legacy PEM key needs its passphrase`() {
        val pair = TestKeys.rsa()
        val text = TestKeys.legacyPem(pair, passphrase = "pem pass")

        assertTrue(SshKeyParser.isEncrypted(text))
        assertEquals(TestKeys.fingerprint(pair), SshKeyParser.parse(text, "pem pass".toCharArray()).fingerprint)
        assertRejected(KeyRejection.WrongPassphrase) { SshKeyParser.parse(text, "nope".toCharArray()) }
    }

    @Test
    fun `PKCS#8 keys are read, plain and encrypted`() {
        val rsa = TestKeys.rsa()
        val plain = TestKeys.pkcs8(rsa)
        assertTrue(plain.contains("BEGIN PRIVATE KEY"))
        assertFalse(SshKeyParser.isEncrypted(plain))
        assertEquals(TestKeys.fingerprint(rsa), SshKeyParser.parse(plain, null).fingerprint)

        val ec = TestKeys.ecdsa("secp384r1")
        val encrypted = TestKeys.pkcs8(ec, passphrase = "p8 pass")
        assertTrue(encrypted.contains("BEGIN ENCRYPTED PRIVATE KEY"))
        assertTrue(SshKeyParser.isEncrypted(encrypted))
        val parsed = SshKeyParser.parse(encrypted, "p8 pass".toCharArray())
        assertEquals(384, parsed.bits)
        assertEquals(TestKeys.fingerprint(ec), parsed.fingerprint)
    }

    @Test
    fun `an encrypted PKCS#8 key with the wrong passphrase asks again`() {
        val encrypted = TestKeys.pkcs8(TestKeys.rsa(), passphrase = "p8 pass")

        assertRejected(KeyRejection.WrongPassphrase) { SshKeyParser.parse(encrypted, "wrong".toCharArray()) }
    }

    // --- refusals --------------------------------------------------------------------------------

    @Test
    fun `a PuTTY key is refused with its own reason`() {
        val ppk = """
            PuTTY-User-Key-File-3: ssh-ed25519
            Encryption: none
            Comment: test
            Public-Lines: 2
            AAAAC3NzaC1lZDI1NTE5AAAAIJ
            Private-Lines: 1
            AAAAIEo
            Private-MAC: 00
        """.trimIndent()

        assertRejected(KeyRejection.PuttyFormat) { SshKeyParser.parse(ppk, null) }
    }

    @Test
    fun `DSA is refused, in PEM and in OpenSSH form`() {
        val dsa = TestKeys.dsa()
        val pem = TestKeys.legacyPem(dsa)
        assertTrue(pem.contains("BEGIN DSA PRIVATE KEY"))
        assertRejected(KeyRejection.DsaAlgorithm) { SshKeyParser.parse(pem, null) }

        // In OpenSSH or PKCS#8 form the PEM header does not say DSA. sshj cannot even decode an
        // OpenSSH-format DSA key, so without a look at its key type this came out as "unreadable".
        assertRejected(KeyRejection.DsaAlgorithm) { SshKeyParser.parse(TestKeys.pkcs8(dsa), null) }
        assertRejected(KeyRejection.DsaAlgorithm) { SshKeyParser.parse(TestKeys.openSsh(dsa), null) }
        assertRejected(KeyRejection.DsaAlgorithm) {
            SshKeyParser.parse(TestKeys.openSsh(dsa, passphrase = "x"), "x".toCharArray())
        }
    }

    @Test
    fun `RSA below 2048 bits is refused with its size`() {
        val error = rejection { SshKeyParser.parse(TestKeys.openSsh(TestKeys.rsa(1024)), null) }
        assertEquals(KeyRejection.RsaTooShort(1024), error)
    }

    @Test
    fun `text that is not a key is unreadable, not a crash`() {
        listOf(
            "",
            "hello world",
            "-----BEGIN OPENSSH PRIVATE KEY-----\nnot base64 at all\n-----END OPENSSH PRIVATE KEY-----",
            "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl user@host",
        ).forEach { text ->
            val error = rejection { SshKeyParser.parse(text, null) }
            assertTrue("$text -> $error", error is KeyRejection.Unreadable || error is KeyRejection.WrongPassphrase)
        }
    }

    // --- stored forms ---------------------------------------------------------------------------

    @Test
    fun `a generated ed25519 key round-trips through its seed`() {
        val (seed, parsed) = SshKeyParser.generateEd25519()

        assertEquals(32, seed.size)
        val again = SshKeyParser.fromEd25519Seed(seed)
        assertEquals(parsed.fingerprint, again.fingerprint)
        assertEquals(parsed.publicKey, again.publicKey)

        val (material, format) = SshKeyParser.canonicalMaterial(parsed)
        assertEquals(KeyMaterialFormat.ED25519_SEED, format)
        assertArrayEquals(seed, material)
    }

    @Test
    fun `RSA and EC keys round-trip through PKCS#8 and their public line`() {
        listOf(TestKeys.rsa() to SshKeyAlgorithm.RSA, TestKeys.ecdsa() to SshKeyAlgorithm.ECDSA).forEach { (pair, algorithm) ->
            val parsed = SshKeyParser.parse(TestKeys.openSsh(pair), null)
            val (material, format) = SshKeyParser.canonicalMaterial(parsed)
            assertEquals(KeyMaterialFormat.PKCS8_DER, format)

            val rebuilt = SshKeyParser.fromPkcs8(material, algorithm, "${parsed.publicKey} comment")
            assertEquals(parsed.fingerprint, SshKeyParser.fingerprintOf(rebuilt.public))
            assertSignsLike(rebuilt, pair)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `an ed25519 key is never rebuilt from PKCS#8`() {
        SshKeyParser.fromPkcs8(ByteArray(10), SshKeyAlgorithm.ED25519, "ssh-ed25519 AAAA")
    }

    @Test
    fun `an authorized_keys line reads back to the same public key`() {
        val parsed = SshKeyParser.parse(TestKeys.openSsh(TestKeys.ecdsa()), null)
        val key = SshKeyParser.publicKeyFrom("${parsed.publicKey} someone@somewhere")
        assertEquals(parsed.fingerprint, SshKeyParser.fingerprintOf(key))

        assertRejected(KeyRejection.Unreadable(null)) { SshKeyParser.publicKeyFrom("just-one-word") }
    }

    @Test
    fun `fingerprints have the ssh-keygen shape`() {
        val parsed = SshKeyParser.generateEd25519().second
        assertTrue(parsed.fingerprint, Regex("SHA256:[A-Za-z0-9+/]{43}").matches(parsed.fingerprint))
    }

    // --- helpers ---------------------------------------------------------------------------------

    /** The parsed private key signs what the original public key verifies, i.e. it is the same key. */
    private fun assertSignsLike(parsed: KeyPair, original: KeyPair) {
        val data = "sqlpulse".toByteArray()
        val algorithm = when (original.public.algorithm) {
            "RSA" -> "SHA256withRSA"
            "EC" -> "SHA256withECDSA"
            else -> null
        }
        val signature = if (algorithm == null) {
            EdDSAEngine().apply { initSign(parsed.private); update(data) }.sign()
        } else {
            Signature.getInstance(algorithm).apply { initSign(parsed.private); update(data) }.sign()
        }
        val verified = if (algorithm == null) {
            EdDSAEngine().apply { initVerify(original.public); update(data) }.verify(signature)
        } else {
            Signature.getInstance(algorithm).apply { initVerify(original.public); update(data) }.verify(signature)
        }
        assertTrue("the parsed key does not match the generated one", verified)
    }

    private fun rejection(block: () -> Unit): KeyRejection {
        try {
            block()
        } catch (e: KeyRejectedException) {
            return e.rejection
        }
        fail("expected the key to be rejected")
        error("unreachable")
    }

    private fun assertRejected(expected: KeyRejection, block: () -> Unit) {
        val actual = rejection(block)
        if (expected is KeyRejection.Unreadable) {
            assertNotNull(actual as? KeyRejection.Unreadable)
        } else {
            assertEquals(expected, actual)
        }
    }
}
