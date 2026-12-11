package hu.laurel.sqlpulse.ui.query

import hu.laurel.sqlpulse.data.query.Snippet
import hu.laurel.sqlpulse.data.schema.SchemaRepository
import hu.laurel.sqlpulse.data.sql.dialect.SqlDialect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The completion list of the query editor: what is offered for the word under the cursor, and the
 * table names it is drawn from.
 */
internal class QuerySuggestions(
    private val scope: CoroutineScope,
    private val store: QueryEditorStore,
    private val schema: SchemaRepository,
    private val dialect: () -> SqlDialect,
    private val snippets: StateFlow<List<Snippet>>,
) {
    private var completionJob: Job? = null

    /**
     * Table names of the current database, and nothing else.
     *
     * This is the whole of the up-front completion cost: one `information_schema.TABLES` query,
     * which the schema repository already caches for the session. Columns are never fetched here.
     */
    private var tableNames: List<String> = emptyList()
    private var tableDatabase: String? = null

    /**
     * Rebuilds the completion list for wherever the cursor now is.
     *
     * The strategy, in full: table names are loaded once per database and nothing else is loaded
     * in advance, so the size of the schema no longer decides what completion costs. Columns are
     * asked for one table at a time, only for the tables the statement under the cursor actually
     * names, and only when the cursor is somewhere a column could go — and the schema repository
     * caches each answer for the session, so the second keystroke in a WHERE clause is free. A
     * schema with two thousand tables therefore costs exactly the same as one with twenty, and the
     * old 25-table ceiling is gone rather than raised.
     */
    fun refreshSuggestions() {
        val tab = store.value.active
        val id = tab.id
        val context = SqlCompletion.contextAt(tab.sql, tab.selectionStart, dialect())
        completionJob?.cancel()

        // Nothing at all inside a string or a comment: whatever is being written there is prose,
        // a pattern or a note, and a list of table names over it is only in the way.
        if (context.suppressed) {
            store.updateTab(id) { it.copy(suggestions = emptyList()) }
            return
        }

        val database = tab.database
        completionJob = scope.launch {
            val candidates = mutableListOf<CompletionItem>()
            if (database != null && context.columnTables.isNotEmpty()) {
                candidates += columnsOf(database, context.columnTables)
            }
            if (context.wantTables) candidates += tableNames.map { CompletionItem(it, CompletionKind.TABLE) }
            candidates += context.keywords.map { CompletionItem(it, CompletionRanking.kindOfKeyword(it)) }
            // Snippets only on a typed prefix: offered on an empty word they would crowd out the
            // clause's own keywords, and a snippet is something one asks for by name.
            if (context.prefix.isNotEmpty() && context.qualifier == null) {
                candidates += snippets.value.map {
                    CompletionItem(it.name, CompletionKind.SNIPPET, detail = it.body.lineSequence().first().trim(), snippetBody = it.body)
                }
            }

            store.updateTab(id) { it.copy(suggestions = CompletionRanking.rank(candidates, context.prefix)) }
        }
    }

    /** Columns of the named tables, one cached lookup each; a table that cannot be read adds none. */
    private suspend fun columnsOf(database: String, tables: List<String>): List<CompletionItem> =
        tables.take(COLUMN_TABLES_PER_STATEMENT).flatMap { table ->
            runCatching {
                schema.structure(database, table).columns.map {
                    CompletionItem(it.name, CompletionKind.COLUMN, detail = "${it.typeName} · $table")
                }
            }.getOrDefault(emptyList())
        }

    fun loadTableNames(database: String?) {
        if (database == null) {
            tableNames = emptyList()
            tableDatabase = null
            return
        }
        if (database == tableDatabase) return
        tableDatabase = database
        scope.launch {
            tableNames = runCatching { schema.tables(database).map { it.name } }
                .getOrDefault(emptyList())
            refreshSuggestions()
        }
    }

    /** The connection went away: its table names describe nothing any more. */
    fun forget() {
        tableNames = emptyList()
        tableDatabase = null
    }

    private companion object {
        /**
         * How many of a statement's tables are worth a column lookup.
         *
         * A join of four tables is already unusual on a phone; beyond that the list would be too
         * long to read anyway, and the cap keeps a pathological query from firing a lookup per
         * table on every keystroke.
         */
        const val COLUMN_TABLES_PER_STATEMENT = 4
    }
}
