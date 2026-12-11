package hu.laurel.sqlpulse.ui.query

import android.content.Context
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.connection.ConnectionEnvironment
import hu.laurel.sqlpulse.data.grid.ResultFilter
import hu.laurel.sqlpulse.data.settings.SettingsRepository
import hu.laurel.sqlpulse.data.sql.ExplainJson
import hu.laurel.sqlpulse.data.sql.ParameterValue
import hu.laurel.sqlpulse.data.sql.QueryExecutor
import hu.laurel.sqlpulse.data.sql.ReadOnlyConnectionException
import hu.laurel.sqlpulse.data.sql.SqlFailures
import hu.laurel.sqlpulse.data.sql.SqlScript
import hu.laurel.sqlpulse.data.sql.SqlSessionManager
import hu.laurel.sqlpulse.data.sql.StatementKind
import hu.laurel.sqlpulse.data.sql.UnguardedWriteException
import hu.laurel.sqlpulse.data.sql.UnsupportedStatementException
import hu.laurel.sqlpulse.data.sql.WritesLockedException
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import hu.laurel.sqlpulse.data.sql.dialect.EngineFeature
import hu.laurel.sqlpulse.data.sql.dialect.SqlDialect
import hu.laurel.sqlpulse.ui.explain
import java.sql.SQLException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Running what the editor holds: parameters, the write confirmation, EXPLAIN, and putting the
 * results back on the tab the run started from.
 */
internal class QueryRunner(
    private val context: Context,
    private val scope: CoroutineScope,
    private val store: QueryEditorStore,
    private val executor: QueryExecutor,
    private val sessions: SqlSessionManager,
    private val settings: SettingsRepository,
    private val connectionId: () -> Long,
    private val describe: (Exception) -> String,
) {
    private var runJob: Job? = null

    /** The run held back by the confirmation dialog, kept whole so confirming replays it exactly. */
    private var pendingRun: PendingRun? = null

    /** The live session's engine: what decides quotes, comments, parameters and EXPLAIN. */
    private val dialect: SqlDialect get() = sessions.dialect()

    /**
     * Runs what the editor holds: the selection if there is one, otherwise every statement in it.
     * A query with `:parameters` asks for their values first, rather than sending an empty string
     * to the server.
     */
    fun run(parameters: Map<String, ParameterValue>) {
        val tab = store.value.active
        // A selection means "run this much of it", which is how a long script is worked through.
        val selected = tab.sql.substring(
            tab.selectionStart.coerceIn(0, tab.sql.length),
            tab.selectionEnd.coerceIn(0, tab.sql.length),
        )
        val text = selected.takeIf { it.isNotBlank() } ?: tab.sql
        execute(SqlScript.split(text, dialect.grammar).map { it.sql }, parameters)
    }

    /**
     * Runs the statements one after another, stopping at the first failure.
     *
     * Stopping is the safe default: the statements of a script usually depend on each other, and
     * carrying on after an error would apply the rest to a state nobody planned for. What ran
     * before the failure stays on screen, with its results.
     *
     * The results land on the tab the run started from, by id — a run takes seconds, and the user
     * is free to move to another tab while it happens.
     */
    fun execute(
        statements: List<String>,
        parameters: Map<String, ParameterValue>,
        confirmed: Boolean = false,
        /**
         * A second wording to try when the first one is refused, or null to let the failure stand.
         *
         * It exists for `EXPLAIN FORMAT=JSON`, which a server older than 5.6 answers with a
         * syntax error. Deciding that from here would mean teaching this function about EXPLAIN.
         */
        fallback: ((String, SQLException) -> String?)? = null,
    ) {
        val state = store.value
        val tabId = state.activeTabId
        val id = connectionId()
        if (statements.isEmpty() || id == 0L || state.running) return

        val needed = statements.flatMap { dialect.parameters(it) }.distinct()
        if (needed.isNotEmpty() && !parameters.keys.containsAll(needed)) {
            store.updateTab(tabId) { it.copy(pendingParameters = needed) }
            return
        }

        // A SELECT is never held up; a write typed by hand is, every time. Row editing goes through
        // its own path and is not affected. A read-only connection refuses the write on its own,
        // and being asked to confirm something that cannot run is worse than the refusal.
        val writes = statements.filter { dialect.classify(it) == StatementKind.WRITE }
        if (writes.isNotEmpty() && !confirmed && !state.readOnly) {
            askToConfirm(statements, parameters, writes)
            return
        }

        runJob = scope.launch {
            store.value = store.value.copy(running = true)
            store.updateTab(tabId) {
                it.copy(
                    error = null,
                    errorDetail = null,
                    switchedTo = null,
                    pendingParameters = emptyList(),
                    parameters = if (parameters.isEmpty()) it.parameters else parameters,
                    panel = QueryPanel.RESULT,
                    // Fold the editor away so the result gets the screen.
                    editorCollapsed = true,
                    statements = emptyList(),
                    selectedStatement = 0,
                    result = null,
                    updateCount = null,
                    resultSort = null,
                    // A filter belongs to the rows it was typed for. Carrying it onto the next
                    // result would hide rows the user never chose to hide.
                    resultFilter = ResultFilter(),
                    chartSpec = null,
                )
            }

            val runs = mutableListOf<StatementRun>()

            suspend fun runOne(statement: String): StatementRun {
                val outcome = executor.run(
                    connectionId = id,
                    sql = statement,
                    parameters = parameters,
                    rowLimit = store.value.rowLimit,
                    readOnly = store.value.readOnly,
                )
                return StatementRun(
                    sql = statement,
                    // A USE changes nothing on screen except where the next query will run.
                    table = outcome.table.takeIf { outcome.switchedDatabase == null },
                    updateCount = outcome.updateCount,
                    switchedTo = outcome.switchedDatabase,
                )
            }

            for (sql in statements) {
                val run = try {
                    runOne(sql)
                } catch (e: Exception) {
                    // At most one retry, and only where the caller says this particular failure
                    // is about the statement's wording rather than about the data. Nothing else
                    // is retried: a missing table or a refused privilege fails the same way twice.
                    val instead = (e as? SQLException)?.let { fallback?.invoke(sql, it) }
                    when (instead) {
                        null -> {
                            store.updateTab(tabId) { it.copy(errorDetail = e.toString()) }
                            StatementRun(sql = sql, error = describe(e))
                        }

                        else -> try {
                            runOne(instead)
                        } catch (again: Exception) {
                            store.updateTab(tabId) { it.copy(errorDetail = again.toString()) }
                            StatementRun(sql = instead, error = describe(again))
                        }
                    }
                }
                runs += run
                if (run.error != null) break
            }

            // Show the last statement that produced something, or the failure if there was one.
            val shown = runs.indexOfLast { it.error != null }
                .takeIf { it >= 0 }
                ?: runs.indexOfLast { it.table != null }.takeIf { it >= 0 }
                ?: runs.lastIndex
            store.value = store.value.copy(running = false)
            store.updateTab(tabId) { it.copy(statements = runs) }
            showStatement(tabId, shown.coerceAtLeast(0))
        }
    }

    private fun showStatement(tabId: Long, index: Int) {
        val run = store.value.tabs.firstOrNull { it.id == tabId }?.statements?.getOrNull(index)
            ?: return
        store.updateTab(tabId) {
            it.copy(
                selectedStatement = index,
                result = run.table,
                updateCount = run.updateCount,
                switchedTo = run.switchedTo,
                error = run.error,
                resultSort = null,
            )
        }
    }

    /**
     * Counts what the write would touch, then puts the dialog up.
     *
     * `running` is held while the count runs so the button cannot be pressed twice, and released
     * with the dialog: confirming goes back through [execute], which checks it again.
     */
    private fun askToConfirm(
        statements: List<String>,
        parameters: Map<String, ParameterValue>,
        writes: List<String>,
    ) {
        pendingRun = PendingRun(statements, parameters)
        store.value = store.value.copy(running = true)
        store.updateActive { it.copy(error = null, errorDetail = null) }
        scope.launch {
            val connection = sessions.currentConnection()
            val counts = writes.map { executor.estimateAffectedRows(it, parameters) }
            // A preview that fails or cannot be derived is left out: it is information, never a gate.
            val previews = writes.take(MAX_PREVIEWED_STATEMENTS).mapIndexedNotNull { index, sql ->
                executor.previewWrite(sql, parameters)?.copy(totalRows = counts[index], statementIndex = index)
            }
            store.value = store.value.copy(
                running = false,
                writeConfirmation = WriteConfirmation(
                    statements = writes,
                    estimatedRows = total(counts),
                    previews = previews,
                    connectionName = connection?.name ?: store.value.connectionName,
                    environment = ConnectionEnvironment.fromName(connection?.environment),
                    database = store.value.database ?: connection?.database,
                    maxAffectedRows = settings.settings.first().maxAffectedRows,
                ),
            )
        }
    }

    /**
     * The rows the whole run would change, or null when any part of it cannot be counted.
     *
     * One uncountable statement makes the total a half-truth, and a half-truth shown as a number
     * is worse than "unknown" — so the whole estimate goes.
     */
    private fun total(counts: List<Long?>): Long? =
        if (counts.any { it == null }) null else counts.sumOf { it ?: 0L }

    /** Runs what the dialog was asking about. */
    fun confirmWrite() {
        val pending = pendingRun ?: return
        pendingRun = null
        store.value = store.value.copy(writeConfirmation = null)
        execute(pending.statements, pending.parameters, confirmed = true)
    }

    fun dismissWriteConfirmation() {
        pendingRun = null
        store.value = store.value.copy(writeConfirmation = null)
    }

    private data class PendingRun(
        val statements: List<String>,
        val parameters: Map<String, ParameterValue>,
    )


    /**
     * Runs the shown statement again after a row was written, so the grid holds what the server
     * holds. Sorting is re-applied; the filter, the editor and the scroll position are left alone.
     */
    suspend fun refreshResult(tabId: Long) {
        val tab = store.value.tabs.firstOrNull { it.id == tabId } ?: return
        val index = tab.selectedStatement
        val run = tab.statements.getOrNull(index) ?: return
        try {
            val table = executor.run(
                connectionId = connectionId(),
                sql = run.sql,
                parameters = tab.parameters,
                rowLimit = store.value.rowLimit,
                readOnly = store.value.readOnly,
            ).table
            store.updateTab(tabId) { current ->
                val sort = current.resultSort
                current.copy(
                    statements = current.statements.mapIndexed { i, r -> if (i == index) r.copy(table = table) else r },
                    result = if (sort == null) table else table.sortedBy(table.columns.indexOfFirst { it.label == sort.column }, sort.descending),
                )
            }
        } catch (e: Exception) {
            store.updateTab(tabId) { it.copy(error = describe(e)) }
        }
    }

    /**
     * The plan, asked for as JSON so it can be read as a tree, with the flat table as the answer
     * of last resort.
     *
     * `FORMAT=JSON` needs MySQL 5.6, and the app still connects to servers older than that. A
     * syntax error on the first attempt is what an old server calls "I have never heard of this
     * word", so exactly that failure — and no other — runs the plain `EXPLAIN` instead.
     */
    fun explain() {
        val sql = store.value.active.sql.trim()
        if (sql.isBlank()) return
        // The menu entry is hidden where the engine has no plan to read; this is the guard for a
        // stale tab or a shortcut, and it must not fall back to MySQL's wording on another engine.
        val dialect = dialect
        if (!dialect.supports(EngineFeature.EXPLAIN)) return
        if (dialect.classify(sql) != StatementKind.READ) {
            store.updateActive { it.copy(error = context.getString(R.string.error_explain_read_only)) }
            return
        }
        // The editor keeps the query: rewriting it to "EXPLAIN ..." left the user to delete the
        // word again before running it for real.
        val statements = SqlScript.split(sql, dialect.grammar).mapNotNull { dialect.explain(it.sql) }
        if (statements.isEmpty()) return
        execute(
            statements = statements,
            parameters = emptyMap(),
            // The plain-EXPLAIN retry is for MySQL servers older than 5.6 only.
            fallback = if (dialect.engine != DatabaseEngine.MYSQL) {
                null
            } else {
                { statement, e ->
                    statement.takeIf { it.startsWith(EXPLAIN_JSON) }
                        ?.takeIf { ExplainJson.isUnsupported(e.errorCode, e.message) }
                        ?.let { "EXPLAIN ${it.removePrefix(EXPLAIN_JSON)}" }
                }
            },
        )
    }

    fun cancel() {
        scope.launch {
            executor.cancel()
            runJob?.cancel()
            store.value = store.value.copy(running = false)
        }
    }

    private companion object {
        /** The prefix the plan is asked for with, and the one the retry strips off again. */
        const val EXPLAIN_JSON = "EXPLAIN FORMAT=JSON "

        /** Three tables on a phone card is already a lot to read before pressing the button. */
        const val MAX_PREVIEWED_STATEMENTS = 3
    }
}

/** A failure as the editor shows it: the app's own sentence for its own refusals, else the server's. */
internal fun Context.describeQueryFailure(e: Exception): String = when (e) {
    is ReadOnlyConnectionException -> getString(R.string.error_read_only)
    is WritesLockedException -> getString(R.string.error_writes_locked)
    is UnsupportedStatementException -> getString(R.string.error_unsupported_statement)
    is UnguardedWriteException -> getString(R.string.error_no_where_clause)
    // §11: the server's own wording, with a sentence about what it usually means.
    is SQLException -> explain(SqlFailures.of(e))
    else -> e.message ?: e.toString()
}
