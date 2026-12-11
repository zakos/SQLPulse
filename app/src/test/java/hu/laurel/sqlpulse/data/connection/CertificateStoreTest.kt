package hu.laurel.sqlpulse.data.connection

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.testing.DocumentsOnDisk
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** CA certificates: imported through the picker, checked for a PEM block, kept under a safe name. */
@RunWith(RobolectricTestRunner::class)
class CertificateStoreTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = CertificateStore(context, Dispatchers.IO)
    private val caDir = File(context.filesDir, "ca")

    @Before
    fun setUp() {
        DocumentsOnDisk.install(File(context.cacheDir, "documents"))
    }

    @After
    fun tearDown() {
        caDir.deleteRecursively()
    }

    @Test
    fun `a picked PEM certificate is copied in under a cleaned name`() = runBlocking {
        File(DocumentsOnDisk.directory, "corp ca.crt").writeText(PEM)
        val name = store.import(DocumentsOnDisk.uriOf("corp ca.crt"), "corp ca.crt")

        assertEquals("corp_ca.crt", name)
        assertEquals(PEM, store.read(name))
        assertEquals(File(caDir, name).absolutePath, store.pathFor(name))
        assertEquals(listOf("corp_ca.crt"), store.list())
    }

    @Test
    fun `a file without a certificate block is refused and nothing is stored`() = runBlocking {
        File(DocumentsOnDisk.directory, "key.pem").writeText("-----BEGIN PRIVATE KEY-----\nabc\n-----END PRIVATE KEY-----\n")
        try {
            store.import(DocumentsOnDisk.uriOf("key.pem"), "key.pem")
            fail("a private key is not a CA certificate")
        } catch (expected: InvalidCertificateException) {
        }
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun `a name cannot leave the certificate directory`() {
        val stored = store.write("../../shared_prefs/settings.xml", PEM)
        assertEquals("settings.xml.pem", stored)
        assertTrue(File(caDir, stored).isFile)
        assertEquals(PEM, store.read("../../shared_prefs/settings.xml"))
        assertEquals("ca.pem", store.write("/", PEM))

        store.delete("../../shared_prefs/settings.xml")
        assertNull(store.read("settings.xml.pem"))
        assertEquals(listOf("ca.pem"), store.list())
    }

    @Test
    fun `a missing certificate reads as absent`() {
        assertNull(store.read("gone.pem"))
    }

    private companion object {
        const val PEM = "-----BEGIN CERTIFICATE-----\nMIIBcorp\n-----END CERTIFICATE-----\n"
    }
}
