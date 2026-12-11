package hu.laurel.sqlpulse.data.sql

import hu.laurel.sqlpulse.data.settings.Settings
import hu.laurel.sqlpulse.data.settings.SettingsRepository
import hu.laurel.sqlpulse.data.sql.dialect.MySqlDialect
import hu.laurel.sqlpulse.data.sql.dialect.PostgresDialect
import hu.laurel.sqlpulse.data.sql.dialect.SqlDialect
import hu.laurel.sqlpulse.data.sql.dialect.SqlServerDialect
import hu.laurel.sqlpulse.data.sql.dialect.SqliteDialect
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.sql.Connection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * The executor runs one statement per call, on every engine: a second statement behind a read
 * would otherwise be judged by the first one's kind. The session here records whether a
 * connection was ever borrowed; a refused text must not get that far.
 */
class QueryExecutorBatchTest {

    private class Probe(dialect: SqlDialect) {
        var borrowed = 0
        val sessions = mockk<SqlSessionManager> {
            every { dialect() } returns dialect
            every { inTransaction } returns MutableStateFlow(false)
            every { queryTimeoutSeconds() } returns 30
            every { currentConnection() } returns null
            coEvery { withConnection(any<(Connection) -> Any?>()) } answers {
                borrowed++
                throw IllegalStateException("borrowed")
            }
        }
        private val settings = mockk<SettingsRepository> { every { settings } returns flowOf(Settings()) }
        val executor = QueryExecutor(sessions, mockk(relaxed = true), settings, mockk(relaxed = true), mockk(relaxed = true), Dispatchers.Unconfined)

        fun run(sql: String) = runBlocking { executor.run(connectionId = 1, sql = sql, readOnly = false) }
    }

    private val dialects = listOf(MySqlDialect, PostgresDialect, SqlServerDialect, SqliteDialect)

    @Test
    fun `a second statement behind a read is refused before a connection is borrowed`() {
        for (dialect in dialects) {
            val probe = Probe(dialect)
            for (sql in listOf(
                "SELECT 1; DROP TABLE t",
                "SELECT 1; DROP TABLE t; SELECT 2",
                "SELECT 1;\nINSERT INTO t (id) VALUES (3)",
                "SELECT 1; SELECT 2",
            )) {
                try {
                    probe.run(sql)
                    fail("${dialect.engine} ran: $sql")
                } catch (expected: UnsupportedStatementException) {
                }
            }
            assertEquals(dialect.engine.name, 0, probe.borrowed)
        }
    }

    @Test
    fun `one statement with a trailing semicolon, a comment or a semicolon in a string still runs`() {
        for (dialect in dialects) {
            val probe = Probe(dialect)
            for (sql in listOf("SELECT 1;", "SELECT 1; -- done", "SELECT ';' AS c", "SELECT 1 /* ; */")) {
                try {
                    probe.run(sql)
                } catch (expected: IllegalStateException) {
                    // Reached the session: the text was accepted.
                }
            }
            assertEquals(dialect.engine.name, 4, probe.borrowed)
        }
    }
}
