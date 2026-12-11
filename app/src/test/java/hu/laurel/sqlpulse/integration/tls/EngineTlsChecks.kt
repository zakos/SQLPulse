package hu.laurel.sqlpulse.integration.tls

import hu.laurel.sqlpulse.data.sql.JdbcConfig
import hu.laurel.sqlpulse.data.sql.SqlFailureKind
import hu.laurel.sqlpulse.data.sql.SqlSession
import hu.laurel.sqlpulse.data.sql.SslMode
import hu.laurel.sqlpulse.data.sql.dialect.SqlDialect
import java.sql.Connection
import java.sql.SQLException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * The four TLS modes against one engine's TLS-enabled test server, through the app's own session.
 *
 * Each engine runs these twice: on the plain JVM, and under Robolectric, whose security providers
 * are Android's (Conscrypt first). The second run is the one that matters for the phone — pgjdbc's
 * own CA handling passed on the JVM and failed on Android's providers.
 *
 * The server certificate must name 127.0.0.1 and not "localhost", and be signed by the CA in
 * [caVariable]; [otherCaVariable] names a CA that did not sign it.
 */
abstract class EngineTlsChecks {

    /** The server, with TLS available; null skips. */
    protected abstract fun baseOrNull(): JdbcConfig?

    protected abstract val caVariable: String
    protected abstract val otherCaVariable: String
    protected abstract val dialect: SqlDialect

    /** Whether the session [connection] belongs to is encrypted, by the server's own account. */
    protected abstract fun isEncrypted(connection: Connection): Boolean

    private lateinit var base: JdbcConfig
    private lateinit var ca: String

    @Before
    fun configure() {
        val found = baseOrNull()
        assumeTrue("no TLS test server for ${javaClass.simpleName}", found != null)
        val path = System.getenv(caVariable)?.takeIf { it.isNotBlank() }
        assumeTrue("no $caVariable", path != null)
        base = found!!.copy(host = "127.0.0.1")
        ca = path!!
    }

    @Test
    fun `required encrypts without looking at the certificate`() {
        assertTrue(encrypted(base.copy(sslMode = SslMode.REQUIRED)))
    }

    @Test
    fun `verify-ca accepts the certificate against the CA file, whatever the host is called`() {
        assertTrue(encrypted(base.copy(sslMode = SslMode.VERIFY_CA, caCertificatePath = ca)))
        assertTrue(encrypted(base.copy(host = "localhost", sslMode = SslMode.VERIFY_CA, caCertificatePath = ca)))
    }

    @Test
    fun `verify-identity accepts the host the certificate names and refuses one it does not`() {
        assertTrue(encrypted(base.copy(sslMode = SslMode.VERIFY_IDENTITY, caCertificatePath = ca)))
        val error = failure(base.copy(host = "localhost", sslMode = SslMode.VERIFY_IDENTITY, caCertificatePath = ca))
        assertEquals(error.toString(), SqlFailureKind.TLS, dialect.failureOf(error).kind)
    }

    @Test
    fun `a CA that did not sign the certificate is refused as a TLS problem`() {
        val other = System.getenv(otherCaVariable)?.takeIf { it.isNotBlank() }
        assumeTrue("no $otherCaVariable", other != null)
        for (mode in listOf(SslMode.VERIFY_CA, SslMode.VERIFY_IDENTITY)) {
            val error = failure(base.copy(sslMode = mode, caCertificatePath = other))
            assertEquals("$mode: $error", SqlFailureKind.TLS, dialect.failureOf(error).kind)
        }
    }

    @Test
    fun `disabled stays in the clear unless the server forces encryption`() {
        // A server that forces TLS (the SQL Server test server does) overrules the wish.
        assertEquals(serverForcesTls(), encrypted(base.copy(sslMode = SslMode.DISABLED)))
    }

    /** True for a server that encrypts every connection whatever the client asks. */
    protected open fun serverForcesTls(): Boolean = false

    private fun encrypted(config: JdbcConfig): Boolean {
        val session = SqlSession(config)
        try {
            return session.use(::isEncrypted)
        } finally {
            session.close()
        }
    }

    private fun failure(config: JdbcConfig): SQLException {
        try {
            encrypted(config)
        } catch (e: SQLException) {
            return e
        }
        fail("${config.sslMode} to ${config.host} must be refused")
        error("unreachable")
    }
}
