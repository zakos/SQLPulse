package hu.laurel.sqlpulse.integration.tls

import hu.laurel.sqlpulse.data.sql.JdbcConfig
import hu.laurel.sqlpulse.data.sql.dialect.MySqlDialect
import hu.laurel.sqlpulse.data.sql.dialect.PostgresDialect
import hu.laurel.sqlpulse.data.sql.dialect.SqlDialect
import hu.laurel.sqlpulse.data.sql.dialect.SqlServerDialect
import hu.laurel.sqlpulse.integration.TestServer
import hu.laurel.sqlpulse.integration.postgres.PostgresTestServer
import hu.laurel.sqlpulse.integration.sqlserver.SqlServerTestServer
import java.sql.Connection
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** MySQL / MariaDB: `SQLPULSE_TEST_MYSQL_URL` plus `SQLPULSE_TEST_MYSQL_SSL_CA` (and `_OTHER_CA`). */
open class MySqlTlsIntegrationTest : EngineTlsChecks() {
    override fun baseOrNull(): JdbcConfig? = TestServer.configOrNull()
    override val caVariable = "SQLPULSE_TEST_MYSQL_SSL_CA"
    override val otherCaVariable = "SQLPULSE_TEST_MYSQL_SSL_OTHER_CA"
    override val dialect: SqlDialect = MySqlDialect

    override fun isEncrypted(connection: Connection): Boolean =
        connection.createStatement().use { statement ->
            statement.executeQuery("SHOW SESSION STATUS LIKE 'Ssl_cipher'").use { rows ->
                rows.next() && !rows.getString(2).isNullOrBlank()
            }
        }
}

/** The same, with Android's security providers. */
@RunWith(RobolectricTestRunner::class)
class MySqlTlsOnAndroidIntegrationTest : MySqlTlsIntegrationTest()

/** PostgreSQL: its JVM counterpart is PostgresTlsIntegrationTest. */
@RunWith(RobolectricTestRunner::class)
class PostgresTlsOnAndroidIntegrationTest : EngineTlsChecks() {
    override fun baseOrNull(): JdbcConfig? = PostgresTestServer.configOrNull()
    override val caVariable = "SQLPULSE_TEST_POSTGRES_SSL_CA"
    override val otherCaVariable = "SQLPULSE_TEST_POSTGRES_SSL_OTHER_CA"
    override val dialect: SqlDialect = PostgresDialect

    override fun isEncrypted(connection: Connection): Boolean =
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()").use { rows ->
                rows.next() && rows.getBoolean(1)
            }
        }
}

/**
 * SQL Server: the forced-TLS server (`SQLPULSE_TEST_MSSQL_TLS_URL`, `SQLPULSE_TEST_MSSQL_CA`); its
 * JVM counterpart is SqlServerTlsIntegrationTest. There is no second CA for it, so that check
 * reuses PostgreSQL's unrelated one.
 */
@RunWith(RobolectricTestRunner::class)
class SqlServerTlsOnAndroidIntegrationTest : EngineTlsChecks() {
    override fun baseOrNull(): JdbcConfig? {
        val url = System.getenv("SQLPULSE_TEST_MSSQL_TLS_URL")?.takeIf { it.isNotBlank() } ?: return null
        val address = url.substringAfter("://").substringBefore('/')
        return SqlServerTestServer.configOrNull()?.copy(
            port = address.substringAfter(':').toInt(),
            database = "master",
        )
    }

    override val caVariable = "SQLPULSE_TEST_MSSQL_CA"
    override val otherCaVariable = "SQLPULSE_TEST_POSTGRES_SSL_OTHER_CA"
    override val dialect: SqlDialect = SqlServerDialect

    override fun serverForcesTls(): Boolean = true

    override fun isEncrypted(connection: Connection): Boolean =
        connection.createStatement().use { statement ->
            statement.executeQuery(
                "SELECT encrypt_option FROM sys.dm_exec_connections WHERE session_id = @@SPID",
            ).use { rows -> rows.next() && rows.getString(1).equals("TRUE", ignoreCase = true) }
        }
}
