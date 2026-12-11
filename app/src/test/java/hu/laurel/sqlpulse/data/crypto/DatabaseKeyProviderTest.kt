package hu.laurel.sqlpulse.data.crypto

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.testing.FakeKeystore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The SQLCipher passphrase: made once, kept only sealed, the same on every later start. */
@RunWith(RobolectricTestRunner::class)
class DatabaseKeyProviderTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val keystore = FakeKeystore()

    @Test
    fun `the passphrase is generated once and read back sealed`() {
        val first = DatabaseKeyProvider(context, keystore.crypto).passphrase()
        assertEquals(32, first.size)

        val again = DatabaseKeyProvider(context, keystore.crypto).passphrase()
        assertArrayEquals("the database must open on the next start", first, again)

        val stored = context.getSharedPreferences("sqlpulse_db", Context.MODE_PRIVATE).getString("db_passphrase", null)!!
        val decoded = android.util.Base64.decode(stored, android.util.Base64.NO_WRAP)
        assertFalse("only ciphertext is in the preferences", decoded.toList().windowed(first.size).any { it == first.toList() })
    }
}
