package hu.laurel.sqlpulse.integration

import hu.laurel.sqlpulse.data.sql.JdbcConfig
import hu.laurel.sqlpulse.data.sql.QueryExecutor
import hu.laurel.sqlpulse.data.sql.SqlSession
import hu.laurel.sqlpulse.data.sql.dialect.MySqlDialect
import hu.laurel.sqlpulse.data.sql.dialect.PostgresDialect
import hu.laurel.sqlpulse.data.sql.dialect.SqlDialect
import hu.laurel.sqlpulse.data.sql.dialect.SqlServerDialect
import hu.laurel.sqlpulse.data.sql.dialect.SqliteDialect
import hu.laurel.sqlpulse.integration.postgres.PostgresTestServer
import hu.laurel.sqlpulse.integration.sqlite.SqliteFixture
import hu.laurel.sqlpulse.integration.sqlserver.SqlServerTestServer
import java.io.File
import java.sql.Connection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * A second statement riding behind a harmless first one (`SELECT 1; DROP TABLE t`), sent through
 * the app's [QueryExecutor] the way any caller can — the editor splits a script at `;` first, but
 * the executor is the chokepoint and must hold on its own. On every engine the hidden statement
 * must not take effect: no DDL (§2), no write on a read-only connection, no trigger switched off.
 *
 * Each engine runs only when its server is configured; SQLite needs none.
 */
class BatchSmugglingIntegrationTest {

    private val table = "smuggle_${System.nanoTime() % 1_000_000}"

    @Test
    fun mysql() {
        val config = TestServer.configOrNull()
        assumeTrue("set ${TestServer.URL_VARIABLE} to run", config != null)
        check(config!!, MySqlDialect, "`$table`")
    }

    @Test
    fun postgres() {
        val config = PostgresTestServer.configOrNull()
        assumeTrue("set ${PostgresTestServer.URL_VARIABLE} to run", config != null)
        check(config!!, PostgresDialect, "\"$table\"")
    }

    @Test
    fun sqlServer() {
        val config = SqlServerTestServer.configOrNull()
        assumeTrue("set ${SqlServerTestServer.URL_VARIABLE} to run", config != null)
        SqlServerTestServer.ensureDatabase(config!!)
        check(config, SqlServerDialect, "[$table]") { session, executor ->
            exec(session, "CREATE TRIGGER [${table}_trg] ON [$table] AFTER INSERT AS BEGIN SET NOCOUNT ON END")
            attempt { executor.run(7, "SELECT 1 AS a; DISABLE TRIGGER [${table}_trg] ON [$table]", readOnly = false) }
            val disabled = scalar(session, "SELECT CAST(is_disabled AS INT) FROM sys.triggers WHERE name = '${table}_trg'")
            assertEquals("the trigger must still be on", "0", disabled)
        }
    }

    @Test
    fun sqlite() {
        val file = File.createTempFile("smuggle", ".sqlite").apply { delete(); deleteOnExit() }
        SqliteFixture.create(file, emptyList())
        check(SqliteFixture.config(file), SqliteDialect, "\"$table\"")
        file.delete()
    }

    private fun check(
        config: JdbcConfig,
        dialect: SqlDialect,
        quoted: String,
        extra: (SqlSession, QueryExecutor) -> Unit = { _, _ -> },
    ) {
        // Not `use {}`: SqlSession has a member of that name that hands out a pooled connection.
        val session = SqlSession(config.copy(readOnly = false))
        try {
            exec(session, "CREATE TABLE $quoted (id INT)")
            try {
                exec(session, "INSERT INTO $quoted (id) VALUES (1)")
                exec(session, "INSERT INTO $quoted (id) VALUES (2)")
                val writable = PlanIntegration.executor(IntegrationSessions.manager(session, config.database, dialect = dialect))

                attempt { writable.run(7, "SELECT 1 AS a; DROP TABLE $quoted", readOnly = false) }
                // A trailing SELECT takes the row limit the app appends, so the text stays valid.
                attempt { writable.run(7, "SELECT 1 AS a; DROP TABLE $quoted; SELECT 2 AS b", readOnly = false) }
                attempt { writable.run(7, "SELECT 1 AS a;\nDELETE FROM $quoted", readOnly = false) }
                assertEquals("neither the DROP nor the unguarded DELETE may run", "2", scalar(session, "SELECT COUNT(*) FROM $quoted"))

                attempt { writable.run(7, "SELECT 1 AS a; DELETE FROM $quoted WHERE id = 1", readOnly = true) }
                attempt { writable.run(7, "SELECT 1 AS a; INSERT INTO $quoted (id) VALUES (3)", readOnly = true) }
                attempt { writable.run(7, "SELECT 1 AS a; INSERT INTO $quoted (id) VALUES (4)", readOnly = false) }
                assertEquals(
                    "a write behind a read must not skip the write checks",
                    "2",
                    scalar(session, "SELECT COUNT(*) FROM $quoted"),
                )
                assertEquals("a read-only connection must not write", "2", scalar(session, "SELECT COUNT(*) FROM $quoted"))

                extra(session, writable)
            } finally {
                exec(session, "DROP TABLE $quoted")
            }
        } finally {
            session.close()
        }
    }

    /** Runs a statement the app should refuse; whether it refuses or the server does is not the point. */
    private fun attempt(block: suspend () -> Unit) {
        try {
            runBlocking { block() }
        } catch (expected: Exception) {
        }
    }

    private fun exec(session: SqlSession, sql: String) = session.use { c: Connection ->
        c.createStatement().use { it.execute(sql) }
    }

    private fun scalar(session: SqlSession, sql: String): String? = session.use { c: Connection ->
        c.createStatement().use { s -> s.executeQuery(sql).use { if (it.next()) it.getString(1) else null } }
    }
}
