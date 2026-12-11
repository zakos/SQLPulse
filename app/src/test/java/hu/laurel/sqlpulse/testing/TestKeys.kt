package hu.laurel.sqlpulse.testing

import java.io.ByteArrayOutputStream
import java.io.StringWriter
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyEncryptionContext
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter
import org.bouncycastle.openssl.PKCS8Generator
import org.bouncycastle.openssl.jcajce.JcaPEMWriter
import org.bouncycastle.openssl.jcajce.JcaPKCS8Generator
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8EncryptorBuilder
import org.bouncycastle.openssl.jcajce.JcePEMEncryptorBuilder

/**
 * Private keys in every text format a user can paste, made fresh for each run.
 *
 * Generated rather than committed: a private key in the repository trips secret scanners and
 * teaches nothing a generated one does not. The OpenSSH v1 files come from Apache SSHD's writer
 * (bcrypt-pbkdf + aes256-ctr when encrypted, as ssh-keygen does), the PEM and PKCS#8 ones from
 * Bouncy Castle, which is what OpenSSL writes them as.
 */
object TestKeys {

    fun ed25519(): KeyPair = KeyUtils.generateKeyPair("ssh-ed25519", 256)

    fun rsa(bits: Int = 2048): KeyPair =
        KeyPairGenerator.getInstance("RSA").apply { initialize(bits) }.generateKeyPair()

    fun ecdsa(curve: String = "secp256r1"): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(curve)) }.generateKeyPair()

    fun dsa(): KeyPair = KeyPairGenerator.getInstance("DSA").apply { initialize(1024) }.generateKeyPair()

    /** `-----BEGIN OPENSSH PRIVATE KEY-----`, optionally under a passphrase. */
    fun openSsh(pair: KeyPair, passphrase: String? = null): String {
        val options = passphrase?.let {
            OpenSSHKeyEncryptionContext().apply {
                password = it
                cipherName = "AES"
                cipherMode = "CTR"
                cipherType = "256"
                // The default (16) makes every encrypted test take a second; the format is the same.
                kdfRounds = 2
            }
        }
        val out = ByteArrayOutputStream()
        OpenSSHKeyPairResourceWriter.INSTANCE.writePrivateKey(pair, "test@sqlpulse", options, out)
        return out.toString(Charsets.US_ASCII.name())
    }

    /** Legacy OpenSSL PEM: `BEGIN RSA/EC/DSA PRIVATE KEY`, optionally `Proc-Type: 4,ENCRYPTED`. */
    fun legacyPem(pair: KeyPair, passphrase: String? = null): String = pem { writer ->
        if (passphrase == null) {
            writer.writeObject(pair)
        } else {
            writer.writeObject(pair, JcePEMEncryptorBuilder("AES-128-CBC").build(passphrase.toCharArray()))
        }
    }

    /** `BEGIN PRIVATE KEY`, or `BEGIN ENCRYPTED PRIVATE KEY` under a passphrase. */
    fun pkcs8(pair: KeyPair, passphrase: String? = null): String = pem { writer ->
        val encryptor = passphrase?.let {
            JceOpenSSLPKCS8EncryptorBuilder(PKCS8Generator.AES_256_CBC)
                .setPassword(it.toCharArray())
                .setIterationCount(1_000)
                .build()
        }
        writer.writeObject(JcaPKCS8Generator(pair.private, encryptor))
    }

    /** What ssh-keygen -l prints for [pair], computed by Apache SSHD rather than by the app. */
    fun fingerprint(pair: KeyPair): String = KeyUtils.getFingerPrint(pair.public)

    private fun pem(write: (JcaPEMWriter) -> Unit): String {
        val text = StringWriter()
        JcaPEMWriter(text).use(write)
        return text.toString()
    }
}
