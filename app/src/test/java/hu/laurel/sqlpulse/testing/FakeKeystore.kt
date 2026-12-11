package hu.laurel.sqlpulse.testing

import hu.laurel.sqlpulse.data.crypto.KeystoreCrypto
import hu.laurel.sqlpulse.data.crypto.Sealed
import hu.laurel.sqlpulse.security.BiometricUnlock
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * [KeystoreCrypto] without the AndroidKeyStore: the same AES-256-GCM, under ordinary JCE keys.
 *
 * The real class opens the AndroidKeyStore provider in its constructor, which exists on neither
 * the JVM nor Robolectric. What the repositories depend on is the shape of the calls — a cipher per
 * alias, sealed blobs with their IV, a refusal while the user is not authenticated — and that is
 * what this reproduces. One key per alias, so a blob sealed under one alias does not open under
 * another, as on a phone.
 */
class FakeKeystore {

    private val keys = mutableMapOf<String, SecretKey>()

    /**
     * How many of the next password-key operations fail as "user not authenticated", the way the
     * keystore answers once its authorisation window has passed.
     */
    val pendingAuthRefusals = AtomicInteger(0)

    val crypto: KeystoreCrypto = mockk {
        every { encryptCipher(any()) } answers {
            refuseIfPending(firstArg())
            Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key(firstArg())) }
        }
        every { decryptCipher(any(), any()) } answers {
            refuseIfPending(firstArg())
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, key(firstArg()), GCMParameterSpec(128, secondArg<ByteArray>()))
            }
        }
        every { seal(any(), any()) } answers {
            val cipher = firstArg<Cipher>()
            Sealed(iv = cipher.iv.copyOf(), ciphertext = cipher.doFinal(secondArg<ByteArray>()))
        }
        every { open(any(), any()) } answers { firstArg<Cipher>().doFinal(secondArg<Sealed>().ciphertext) }
        every { sealWithDeviceKey(any()) } answers {
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, key(KeystoreCrypto.DEVICE_KEY_ALIAS))
            }
            Sealed(cipher.iv.copyOf(), cipher.doFinal(firstArg<ByteArray>()))
        }
        every { openWithDeviceKey(any()) } answers {
            val sealed = firstArg<Sealed>()
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, key(KeystoreCrypto.DEVICE_KEY_ALIAS), GCMParameterSpec(128, sealed.iv))
            }.doFinal(sealed.ciphertext)
        }
    }

    /** Biometric prompts that always succeed, counted. */
    val prompts = AtomicInteger(0)

    val unlock: BiometricUnlock = mockk {
        coEvery { authenticate(any(), any(), any()) } answers {
            prompts.incrementAndGet()
            firstArg()
        }
        coEvery { authenticateUser(any(), any()) } answers { prompts.incrementAndGet() }
        every { canAuthenticate() } returns true
    }

    private fun refuseIfPending(alias: String) {
        if (alias != KeystoreCrypto.PASSWORD_KEY_ALIAS) return
        if (pendingAuthRefusals.get() > 0 && pendingAuthRefusals.getAndDecrement() > 0) {
            // The real exception type, because the repositories recognise it by class.
            throw android.security.keystore.UserNotAuthenticatedException()
        }
    }

    private fun key(alias: String): SecretKey = keys.getOrPut(alias) {
        KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
