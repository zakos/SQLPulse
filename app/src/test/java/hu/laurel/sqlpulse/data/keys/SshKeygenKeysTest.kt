package hu.laurel.sqlpulse.data.keys

import hu.laurel.sqlpulse.data.db.SshKeyAlgorithm
import java.io.File
import java.nio.file.Files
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
 * Keys made by the real `ssh-keygen` and `openssl`, the tools users actually make them with.
 *
 * [SshKeyParserTest] covers every format with keys from Java writers; this one makes sure those
 * writers did not flatter the parser. Skipped where the tools are not installed (both are on the
 * CI runners).
 */
@RunWith(RobolectricTestRunner::class)
class SshKeygenKeysTest {

    private lateinit var dir: File

    @Before
    fun setUp() {
        assumeTrue("ssh-keygen is not installed", onPath("ssh-keygen"))
        dir = Files.createTempDirectory("sqlpulse-keys").toFile()
    }

    @After
    fun tearDown() {
        if (::dir.isInitialized) dir.deleteRecursively()
    }

    @Test
    fun `ssh-keygen keys of every accepted type parse with ssh-keygen's own fingerprint`() {
        listOf(
            Triple("ed25519", emptyList(), SshKeyAlgorithm.ED25519),
            Triple("rsa", listOf("-b", "3072"), SshKeyAlgorithm.RSA),
            Triple("ecdsa", listOf("-b", "384"), SshKeyAlgorithm.ECDSA),
        ).forEach { (type, extra, algorithm) ->
            listOf("", "s3cret pass").forEach { passphrase ->
                val file = File(dir, "$type-${passphrase.length}")
                run(listOf("ssh-keygen", "-q", "-t", type) + extra + listOf("-N", passphrase, "-C", "t", "-f", file.path))
                val text = file.readText()

                assertEquals("$type/$passphrase", passphrase.isNotEmpty(), SshKeyParser.isEncrypted(text))
                val parsed = SshKeyParser.parse(text, passphrase.takeIf { it.isNotEmpty() }?.toCharArray())
                assertEquals(algorithm, parsed.algorithm)
                assertEquals("$type/$passphrase", keygenFingerprint(file), parsed.fingerprint)
                // The public line the app shows is the one ssh-keygen wrote, minus the comment.
                val publicLine = File(file.path + ".pub").readText().trim().substringBeforeLast(' ')
                assertEquals(publicLine, parsed.publicKey)
            }
        }
    }

    @Test
    fun `ssh-keygen PEM output and openssl genpkey output parse`() {
        val pem = File(dir, "pem-rsa")
        run(listOf("ssh-keygen", "-q", "-t", "rsa", "-b", "2048", "-m", "PEM", "-N", "", "-f", pem.path))
        assertTrue(pem.readText().contains("BEGIN RSA PRIVATE KEY"))
        assertEquals(keygenFingerprint(pem), SshKeyParser.parse(pem.readText(), null).fingerprint)

        val pemEc = File(dir, "pem-ec")
        run(listOf("ssh-keygen", "-q", "-t", "ecdsa", "-m", "PEM", "-N", "", "-f", pemEc.path))
        assertTrue(pemEc.readText().contains("BEGIN EC PRIVATE KEY"))
        assertEquals(keygenFingerprint(pemEc), SshKeyParser.parse(pemEc.readText(), null).fingerprint)

        assumeTrue("openssl is not installed", onPath("openssl"))
        val sec1 = File(dir, "openssl-sec1.pem")
        run(listOf("openssl", "ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", sec1.path))
        assertEquals(SshKeyAlgorithm.ECDSA, SshKeyParser.parse(sec1.readText(), null).algorithm)

        val p8 = File(dir, "openssl-ec.pem")
        run(listOf("openssl", "genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256", "-out", p8.path))
        assertTrue(p8.readText().contains("BEGIN PRIVATE KEY"))
        val parsed = SshKeyParser.parse(p8.readText(), null)
        assertEquals(SshKeyAlgorithm.ECDSA, parsed.algorithm)
        assertEquals(256, parsed.bits)

        val encrypted = File(dir, "openssl-rsa-enc.pem")
        run(
            listOf(
                "openssl", "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048",
                "-aes-256-cbc", "-pass", "pass:openssl pass", "-out", encrypted.path,
            ),
        )
        val text = encrypted.readText()
        assertTrue(SshKeyParser.isEncrypted(text))
        assertEquals(SshKeyAlgorithm.RSA, SshKeyParser.parse(text, "openssl pass".toCharArray()).algorithm)
    }

    @Test
    fun `ssh-keygen DSA keys are refused`() {
        val file = File(dir, "dsa")
        // Modern OpenSSH builds may no longer generate DSA at all; then there is nothing to refuse.
        val made = runCatching {
            run(listOf("ssh-keygen", "-q", "-t", "dsa", "-N", "", "-f", file.path))
        }.isSuccess && file.isFile
        assumeTrue("this ssh-keygen does not make DSA keys", made)

        val error = runCatching { SshKeyParser.parse(file.readText(), null) }.exceptionOrNull()
        assertEquals(KeyRejection.DsaAlgorithm, (error as KeyRejectedException).rejection)
    }

    private fun keygenFingerprint(file: File): String =
        run(listOf("ssh-keygen", "-l", "-E", "sha256", "-f", file.path)).split(' ')[1]

    private fun run(command: List<String>): String {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "$command failed: $output" }
        return output
    }

    private fun onPath(tool: String): Boolean =
        System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, tool).canExecute() }
}
