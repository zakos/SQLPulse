package hu.laurel.sqlpulse.data.csv

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import hu.laurel.sqlpulse.data.schema.SchemaColumn
import hu.laurel.sqlpulse.data.sql.SqlSessionManager
import hu.laurel.sqlpulse.data.sql.NoSqlSessionException
import hu.laurel.sqlpulse.data.sql.PreparedSql
import hu.laurel.sqlpulse.data.sql.ReadOnlyConnectionException
import hu.laurel.sqlpulse.data.sql.WriteGate
import hu.laurel.sqlpulse.data.sql.WritesLockedException
import hu.laurel.sqlpulse.data.writelog.WriteLogEntries
import hu.laurel.sqlpulse.data.writelog.WriteLogger
import hu.laurel.sqlpulse.data.writelog.WriteSource
import hu.laurel.sqlpulse.di.IoDispatcher
import java.io.BufferedReader
import java.io.InputStreamReader
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** The file is bigger than an import from a phone should be. */
class ImportTooLargeException(val rows: Int, val limit: Int) :
    Exception("$rows rows is more than the $limit this screen imports")

/** What was read from the file, before anything is written. */
data class ImportPlan(
    val table: CsvTable,
    val match: ColumnMatch,
    val separator: Char,
    /**
     * Entry `i` is the table column file column `i` is written into, or null when it is left out.
     * Starts as the by-name match and is what the person edits on the mapping card.
     */
    val mapping: List<String?> = table.header.map { match.matched[it] },
    /** The table's columns: what the mapping may point at, and what its values are checked against. */
    val columns: List<SchemaColumn> = emptyList(),
) {
    val rowCount: Int get() = table.rows.size

    /** Problems with the mapping; computed once per plan, because it reads every row. */
    val issues: List<MappingIssue> by lazy { CsvMapping.check(this) }

    val canImport: Boolean get() = match.canImport && issues.none { it.kind.blocking }
}

/**
 * Reads a CSV file and writes it into a table (research summary, §1.2).
 *
 * Two steps, deliberately: first the file is streamed in and matched against the table, and the
 * screen shows what would happen; only then is anything written. An import that turns out to fill
 * the wrong columns is worth finding out about before it runs, not after.
 */
@Singleton
class CsvImporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessions: SqlSessionManager,
    private val writeGate: WriteGate,
    private val writeLog: WriteLogger,
    @IoDispatcher private val io: CoroutineDispatcher,
) {

    /**
     * Reads the file and works out what importing it would do, without ever holding the file.
     *
     * The stream is parsed record by record, so what stays in memory is the rows that will be
     * written and nothing else — a 300 MB export chosen by mistake is refused on its row count
     * rather than by running the phone out of memory first.
     */
    suspend fun plan(uri: Uri, columns: List<SchemaColumn>): ImportPlan = withContext(io) {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("the file could not be opened")
        input.use { stream ->
            // The buffer is sized for the separator guess, which reads the head of the file and
            // then puts it back: a BufferedReader can only honour a mark that fits in its buffer.
            val reader = BufferedReader(InputStreamReader(stream, Charsets.UTF_8), LOOKAHEAD)
            // Excel's "CSV UTF-8" starts the file with a byte order mark. Java's decoder keeps it as
            // a character, which would make it part of the first column's name, and that column
            // would then match nothing in the table.
            reader.mark(1)
            if (reader.read() != BYTE_ORDER_MARK) reader.reset()
            val separator = CsvParser.guessSeparator(reader, LOOKAHEAD)

            var header: List<String> = emptyList()
            val rows = mutableListOf<List<String?>>()
            var total = 0
            val malformed = CsvParser.stream(reader, separator, onHeader = { header = it }) { row ->
                total++
                // Past the limit rows are counted but not kept, so the message can name the size
                // of the file the person actually chose without that file being held.
                if (total <= MAX_ROWS) rows += row
            }
            if (total > MAX_ROWS) throw ImportTooLargeException(total, MAX_ROWS)

            val table = CsvTable(header, rows, malformed)
            ImportPlan(table, CsvImport.match(header, columns), separator, columns = columns)
        }
    }

    /**
     * Writes the rows in one transaction: either the file is imported or nothing is.
     *
     * A file is one thing to the person importing it, so a failure half way through — a duplicate
     * key on row 400 — must not leave the table with 399 rows nobody asked for.
     */
    suspend fun execute(database: String, table: String, plan: ImportPlan): Int {
        // Two file columns into one table column would silently keep only one of them.
        require(plan.issues.none { it.kind == MappingIssueKind.DUPLICATE_TARGET }) {
            "two file columns are mapped to the same table column"
        }
        val statements = CsvImport.statements(
            database = database,
            table = table,
            mapping = plan.mapping,
            rows = plan.table.rows,
            syntax = sessions.dialect(),
        )
        if (statements.isEmpty()) return 0
        writeGate.check()

        val started = System.currentTimeMillis()
        // One entry per import, not per row: what matters is that these N rows went into this
        // table in one transaction, and a 5 000-row file would otherwise bury the rest of the log.
        val summary = WriteLogEntries.csvImport(database, table, plan.rowCount, statements.first().sql)
        try {
            val written = run(statements)
            writeLog.record(
                WriteSource.CSV_IMPORT, summary, written, null, started,
                System.currentTimeMillis() - started, inTransaction = false,
            )
            return written
        } catch (e: Exception) {
            if (e !is ReadOnlyConnectionException && e !is WritesLockedException && e !is NoSqlSessionException) {
                // Rolled back as a whole, so nothing was written; 0 says that.
                writeLog.record(
                    WriteSource.CSV_IMPORT, summary, 0, e, started,
                    System.currentTimeMillis() - started, inTransaction = false,
                )
            }
            throw e
        }
    }

    private suspend fun run(statements: List<PreparedSql>): Int =
        sessions.withConnection { connection ->
            val previousAutoCommit = connection.autoCommit
            connection.autoCommit = false
            try {
                var written = 0
                statements.forEach { statement ->
                    connection.prepareStatement(statement.sql).use { prepared ->
                        statement.parameters.forEachIndexed { index, value ->
                            prepared.setString(index + 1, value)
                        }
                        written += prepared.executeUpdate()
                    }
                }
                connection.commit()
                written
            } catch (e: Exception) {
                runCatching { connection.rollback() }
                throw e
            } finally {
                runCatching { connection.autoCommit = previousAutoCommit }
            }
        }

    private companion object {
        /**
         * A phone is not the place for a bulk load: the parsed rows are held in memory until the
         * import is confirmed, and one transaction of this size is already long for a connection
         * over a tunnel.
         */
        const val MAX_ROWS = 5_000

        /** How much of the file the separator guess may look at before it has to give it back. */
        const val LOOKAHEAD = 64 * 1024

        const val BYTE_ORDER_MARK = 0xFEFF
    }
}
