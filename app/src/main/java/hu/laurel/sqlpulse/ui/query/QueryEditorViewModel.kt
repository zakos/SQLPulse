package hu.laurel.sqlpulse.ui.query

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import hu.laurel.sqlpulse.data.chart.ChartSpec
import hu.laurel.sqlpulse.data.connection.WriteUnlockStore
import hu.laurel.sqlpulse.data.db.QueryHistoryEntity
import hu.laurel.sqlpulse.data.db.SavedQueryEntity
import hu.laurel.sqlpulse.data.export.ExportFormat
import hu.laurel.sqlpulse.data.export.ExportManager
import hu.laurel.sqlpulse.data.export.FullExporter
import hu.laurel.sqlpulse.data.grid.ResultFilter
import hu.laurel.sqlpulse.data.query.EditorPrefsRepository
import hu.laurel.sqlpulse.data.query.KeyBar
import hu.laurel.sqlpulse.data.query.KeyBarConfig
import hu.laurel.sqlpulse.data.query.KeyBarItem
import hu.laurel.sqlpulse.data.query.KeyInsertion
import hu.laurel.sqlpulse.data.query.QueryDraftStore
import hu.laurel.sqlpulse.data.query.QueryRepository
import hu.laurel.sqlpulse.data.query.Snippet
import hu.laurel.sqlpulse.data.query.SnippetEngine
import hu.laurel.sqlpulse.data.schema.SchemaRepository
import hu.laurel.sqlpulse.data.settings.SettingsRepository
import hu.laurel.sqlpulse.data.snapshot.SnapshotVault
import hu.laurel.sqlpulse.data.sql.ParameterValue
import hu.laurel.sqlpulse.data.sql.QueryExecutor
import hu.laurel.sqlpulse.data.sql.RowEditor
import hu.laurel.sqlpulse.data.sql.SqlFormatter
import hu.laurel.sqlpulse.data.sql.SqlScript
import hu.laurel.sqlpulse.data.sql.SqlSessionManager
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.data.sql.TableQuery
import hu.laurel.sqlpulse.data.sql.dialect.SqlDialect
import hu.laurel.sqlpulse.ui.explain
import hu.laurel.sqlpulse.ui.handoff.EditorHandoff
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class QueryEditorViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val executor: QueryExecutor,
    private val exports: ExportManager,
    private val queries: QueryRepository,
    private val drafts: QueryDraftStore,
    private val schema: SchemaRepository,
    private val sessions: SqlSessionManager,
    private val settings: SettingsRepository,
    rowEditor: RowEditor,
    writeUnlock: WriteUnlockStore,
    private val snapshotVault: SnapshotVault,
    private val editorHandoff: EditorHandoff,
    private val editorPrefs: EditorPrefsRepository,
    private val fullExporter: FullExporter,
) : ViewModel(), QueryEditorController {

    private val store = QueryEditorStore()
    private val _uiState = store.flow

    /**
     * One undo history per tab, in memory only. Created when a tab is first edited and dropped with
     * the tab; drafts restored from disk start without one.
     */
    private val histories = EditHistories()

    /** Bumped when a history changes whether the active tab can undo or redo, to republish the state. */
    private val historyTick = MutableStateFlow(0)
    private var publishedUndoRedo = false to false

    override val uiState: StateFlow<QueryEditorUiState> = combine(_uiState, historyTick) { state, _ ->
        val history = histories.peek(state.activeTabId)
        val flags = (history?.canUndo == true) to (history?.canRedo == true)
        publishedUndoRedo = flags
        state.copy(canUndo = flags.first, canRedo = flags.second)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, _uiState.value)

    override val snippets: StateFlow<List<Snippet>> = editorPrefs.snippets
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    override val keyBar: StateFlow<List<KeyBarItem>> = editorPrefs.keyBar
        .map { KeyBar.visible(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), KeyBar.visible(KeyBarConfig.DEFAULT))

    /** The live session's engine: what the editor asks about quotes, comments, parameters and EXPLAIN. */
    private val dialect: SqlDialect get() = sessions.dialect()

    private val connectionId = MutableStateFlow(0L)

    // The screen's work is handed to helpers that share [store]; this class wires them together.
    private val suggestions = QuerySuggestions(viewModelScope, store, schema, { dialect }, snippets)
    private val runner = QueryRunner(
        context, viewModelScope, store, executor, sessions, settings, { connectionId.value }, ::describe,
    )
    private val exporter = QueryExports(viewModelScope, store, exports, fullExporter, { dialect }, ::describe)
    private val timeMachine = QuerySnapshots(viewModelScope, store, sessions, schema, snapshotVault)
    private val draftKeeper = QueryDraftKeeper(viewModelScope, store, drafts)

    /** Editing the rows of the result in place, when the statement maps onto one table. */
    private val editing = QueryResultEditing(
        scope = viewModelScope,
        schema = schema,
        rowEditor = rowEditor,
        sessions = sessions,
        writeUnlock = writeUnlock,
        describe = ::describe,
        source = { _uiState.value.visibleResult?.let { ResultEditSource(_uiState.value.activeTabId, it) } },
        refresh = runner::refreshResult,
    )
    override val resultEditing: ResultEditController get() = editing

    /** Ids are minted here and nowhere else, so [QueryTabs] stays a pure function of its input. */
    private var nextTabId = FIRST_TAB_ID + 1

    override val history: StateFlow<List<QueryHistoryEntity>> = connectionId
        .flatMapLatest { id -> if (id == 0L) flowOf(emptyList()) else queries.observeHistory(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    override val favourites: StateFlow<List<SavedQueryEntity>> = connectionId
        .flatMapLatest { id -> if (id == 0L) flowOf(emptyList()) else queries.observeFavourites(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        // A snapshot taken on another connection, before the user switched to this one.
        _uiState.value = _uiState.value.copy(carriedSnapshot = snapshotVault.snapshot)
        draftKeeper.restore { tabs ->
            nextTabId = (tabs.maxOf { it.id } + 1).coerceAtLeast(nextTabId)
            // A restored draft is where this session's history starts, not something to undo past.
            histories.clear()
            touchHistory()
            suggestions.refreshSuggestions()
        }
        acceptHandedOverSql()
        editing.track(_uiState.map { it.resultEditKey() }.distinctUntilChanged())

        // The hint and the auto-LIMIT both read uiState.rowLimit, so following the setting here
        // keeps them in step — and live, because the flow re-emits when the slider moves.
        settings.settings
            .map { it.defaultRowLimit }
            .distinctUntilChanged()
            .onEach { setRowLimit(it) }
            .launchIn(viewModelScope)

        sessions.state
            .onEach { state ->
                when (state) {
                    is SqlSessionState.Ready -> {
                        connectionId.value = state.connection.id
                        _uiState.value = _uiState.value.copy(
                            readOnly = state.connection.readOnly,
                            connectionName = state.connection.name,
                            connectionId = state.connection.id,
                        )
                        loadDatabases()
                    }

                    else -> {
                        connectionId.value = 0L
                        suggestions.forget()
                        _uiState.value = _uiState.value.copy(connectionName = null, connectionId = 0)
                    }
                }
            }
            .launchIn(viewModelScope)

        // The current database is owned by the session, so the picker follows a USE or a change
        // made in the schema browser. It lands on the active tab: another tab's database is what
        // it was, and is set again when that tab comes forward.
        sessions.database
            .onEach { database ->
                updateActive { it.copy(database = database) }
                suggestions.loadTableNames(database)
            }
            .launchIn(viewModelScope)

        // The transaction belongs to the session, not to this screen: it survives navigating away
        // and dies with the connection, and the bar has to say so either way.
        sessions.inTransaction
            .onEach { open -> _uiState.value = _uiState.value.copy(inTransaction = open) }
            .launchIn(viewModelScope)
    }

    /** The session itself, for the bar that appears when the network moves under it. */
    override val sessionState: StateFlow<SqlSessionState> = sessions.state

    /** Asked for by the bar's button; the automatic path is the session manager's own. */
    override fun reconnect() = sessions.reconnect()

    // --- Tabs -------------------------------------------------------------------------------

    override fun newTab() {
        val state = _uiState.value
        val id = nextTabId
        val opened = QueryTabs.open(state.tabs, id, database = state.database)
        if (opened == null) {
            _uiState.value = state.copy(tabLimitReached = true)
            return
        }
        nextTabId++
        _uiState.value = state.copy(tabs = opened, activeTabId = id, tabLimitReached = false)
        draftKeeper.noteChange()
    }

    override fun duplicateTab(id: Long) {
        val state = _uiState.value
        val newId = nextTabId
        val tabs = QueryTabs.duplicate(state.tabs, id, newId)
        if (tabs == null) {
            _uiState.value = state.copy(tabLimitReached = true)
            return
        }
        nextTabId++
        _uiState.value = state.copy(tabs = tabs, activeTabId = newId, tabLimitReached = false)
        draftKeeper.noteChange()
    }

    override fun renameTab(id: Long, title: String) {
        _uiState.value = _uiState.value.copy(tabs = QueryTabs.rename(_uiState.value.tabs, id, title))
        draftKeeper.noteChange()
    }

    /**
     * Asks first when the tab holds text that is not saved as a favourite.
     *
     * A tab is closed with a small control next to a label, which is exactly the kind of target a
     * thumb hits by accident; the query in it may be twenty minutes of work.
     */
    override fun requestCloseTab(id: Long) {
        val tab = _uiState.value.tabs.firstOrNull { it.id == id } ?: return
        if (tab.unsaved) {
            _uiState.value = _uiState.value.copy(closingTab = id)
        } else {
            closeTab(id)
        }
    }

    override fun closeTab(id: Long) {
        val state = _uiState.value
        val active = QueryTabs.activeAfterClose(state.tabs, id, state.activeTabId)
        _uiState.value = state.copy(
            tabs = QueryTabs.close(state.tabs, id),
            activeTabId = active,
            closingTab = null,
            tabLimitReached = false,
            // The snapshot belonged to that tab's query; keeping it for whatever tab reuses the
            // id later would offer a comparison between two unrelated questions.
            snapshots = state.snapshots - id,
        )
        histories.drop(id)
        touchHistory()
        draftKeeper.noteChange()
    }

    override fun dismissCloseTab() {
        _uiState.value = _uiState.value.copy(closingTab = null)
    }

    override fun dismissTabLimit() {
        _uiState.value = _uiState.value.copy(tabLimitReached = false)
    }

    /**
     * Brings a tab forward, and points the session at the database that tab was working in.
     *
     * The connection has one current database, so a tab's database is a wish that is granted when
     * the tab is looked at. Without this, switching tabs would run the next query somewhere else.
     */
    override fun selectTab(id: Long) {
        val state = _uiState.value
        if (state.tabs.none { it.id == id }) return
        _uiState.value = state.copy(activeTabId = id, tabLimitReached = false)
        val database = state.tabs.first { it.id == id }.database
        if (database != null && database != sessions.database.value) sessions.selectDatabase(database)
        suggestions.refreshSuggestions()
        draftKeeper.noteChange()
    }

    // --- Editing ----------------------------------------------------------------------------

    override fun selectDatabase(database: String) {
        updateActive { it.copy(database = database) }
        sessions.selectDatabase(database)
        draftKeeper.noteChange()
    }

    fun setSelection(start: Int, end: Int) {
        updateActive { it.copy(selectionStart = start, selectionEnd = end) }
    }

    override fun selectStatement(index: Int) {
        val run = _uiState.value.active.statements.getOrNull(index) ?: return
        updateActive {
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

    /** Runs only the statement the cursor is in, leaving the rest of the script alone. */
    override fun runCurrent(parameters: Map<String, ParameterValue>) {
        val tab = _uiState.value.active
        val statement = SqlScript.statementAt(tab.sql, tab.selectionStart, dialect.grammar) ?: return
        runner.execute(listOf(statement.sql), parameters)
    }

    fun setSql(sql: String, kind: EditKind = EditKind.OTHER) {
        val before = _uiState.value.active
        val history = historyFor(before)
        updateActive { it.copy(sql = sql, error = null) }
        history.record(EditorText(sql, before.selectionStart, before.selectionEnd), kind, nowMs())
        touchHistory()
        suggestions.refreshSuggestions()
        draftKeeper.noteChange()
    }

    /** One call for what a keystroke changes: the text, where the cursor landed, and the hints. */
    override fun onEditorChanged(sql: String, selectionStart: Int, selectionEnd: Int) {
        val before = _uiState.value.active
        val history = historyFor(before)
        val kind = EditHistory.classify(before.sql, sql)
        updateActive {
            it.copy(
                sql = sql,
                selectionStart = selectionStart,
                selectionEnd = selectionEnd,
                error = null,
            )
        }
        history.record(EditorText(sql, selectionStart, selectionEnd), kind, nowMs())
        touchHistory()
        suggestions.refreshSuggestions()
        draftKeeper.noteChange()
    }

    /**
     * Opens a manual transaction, or closes the open one.
     *
     * Turning it off commits: switching away from "I will decide when this is written" means the
     * work was meant to happen. Discarding is the explicit [rollback].
     */
    override fun setTransaction(open: Boolean) {
        viewModelScope.launch {
            try {
                if (open) sessions.beginTransaction() else sessions.commit()
            } catch (e: Exception) {
                updateActive { it.copy(error = describe(e)) }
            }
        }
    }

    override fun rollback() {
        viewModelScope.launch {
            try {
                sessions.rollback()
            } catch (e: Exception) {
                updateActive { it.copy(error = describe(e)) }
            }
        }
    }

    override fun toggleEditor() {
        updateActive { it.copy(editorCollapsed = !it.editorCollapsed) }
    }

    /** Inserts text at the cursor, which is where the user is looking. */
    override fun append(text: String) {
        val tab = _uiState.value.active
        val at = tab.selectionStart.coerceIn(0, tab.sql.length)
        val before = tab.sql.take(at)
        val separator = if (before.isEmpty() || before.last().isWhitespace()) "" else " "
        replaceRange(at, at, separator + text, EditKind.KEY_INSERT)
    }

    /** A key from the key bar: the text goes in with the spacing a keyword or operator needs. */
    override fun insertKey(key: String) {
        val tab = _uiState.value.active
        val start = tab.selectionStart.coerceIn(0, tab.sql.length)
        val end = tab.selectionEnd.coerceIn(start, tab.sql.length)
        val text = KeyInsertion.textFor(key, tab.sql.substring(0, start), tab.sql.substring(end))
        replaceRange(start, end, text, EditKind.KEY_INSERT)
    }

    /** Drops a snippet in at the cursor and selects its first word to fill in. */
    override fun insertSnippet(snippet: Snippet) {
        val tab = _uiState.value.active
        val result = SnippetEngine.insert(tab.sql, tab.selectionStart, tab.selectionEnd, snippet.body)
        applyEdit(result.text, result.selectionStart, result.selectionEnd, EditKind.SNIPPET)
    }

    override fun saveSnippet(id: String?, name: String, body: String) {
        viewModelScope.launch { editorPrefs.saveSnippet(id, name, body) }
    }

    override fun deleteSnippet(id: String) {
        viewModelScope.launch { editorPrefs.deleteSnippet(id) }
    }

    override fun undo() {
        val history = historyFor(_uiState.value.active)
        history.undo()?.let(::restore)
    }

    override fun redo() {
        val history = historyFor(_uiState.value.active)
        history.redo()?.let(::restore)
    }

    /** Puts a state the history handed back into the active tab, selection included. */
    private fun restore(state: EditorText) {
        updateActive {
            it.copy(
                sql = state.text,
                selectionStart = state.selectionStart,
                selectionEnd = state.selectionEnd,
                suggestions = emptyList(),
                error = null,
            )
        }
        touchHistory()
        suggestions.refreshSuggestions()
        draftKeeper.noteChange()
    }

    /**
     * Hands the editor's text to the share sheet: the selection if there is one, else all of it.
     * Only the SQL — never a result, a connection name or a database.
     */
    override fun shareQuery() {
        val tab = _uiState.value.active
        val text = if (tab.hasSelection) {
            val start = tab.selectionStart.coerceIn(0, tab.sql.length)
            tab.sql.substring(start, tab.selectionEnd.coerceIn(start, tab.sql.length))
        } else {
            tab.sql
        }
        if (text.isBlank()) return
        viewModelScope.launch {
            try {
                _uiState.value = _uiState.value.copy(shareIntent = exports.sqlIntent(text))
            } catch (e: Exception) {
                updateActive { it.copy(error = describe(e)) }
            }
        }
    }

    /** The tab's history, started from its text if it has none or the text moved without it. */
    private fun historyFor(tab: QueryTab): EditHistory =
        histories.of(tab.id, EditorText(tab.sql, tab.selectionStart, tab.selectionEnd))

    private fun touchHistory() {
        val history = histories.peek(_uiState.value.activeTabId)
        val flags = (history?.canUndo == true) to (history?.canRedo == true)
        if (flags != publishedUndoRedo) historyTick.value++
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000

    /**
     * Completes the word the cursor sits in.
     *
     * The half-typed word is replaced, not added to: tapping "HIVASOK" after typing "hiv" has to
     * give `FROM HIVASOK`, never `FROM hiv HIVASOK`. Where the word starts is the completion's own
     * answer, so a qualified `a.col` replaces only the part after the dot.
     */
    override fun complete(item: CompletionItem) {
        val tab = _uiState.value.active
        val at = tab.selectionStart.coerceIn(0, tab.sql.length)
        val start = SqlCompletion.contextAt(tab.sql, at, dialect).prefixStart.coerceIn(0, at)
        val body = item.snippetBody
        if (item.kind == CompletionKind.SNIPPET && body != null) {
            // The typed word is the snippet's trigger: drop it, then insert like the snippet menu
            // does, so the first placeholder ends up selected.
            val result = SnippetEngine.insert(tab.sql.removeRange(start, at), start, start, body)
            applyEdit(result.text, result.selectionStart, result.selectionEnd, EditKind.SNIPPET)
            return
        }
        replaceRange(start, at, item.text, EditKind.COMPLETION)
    }

    /** Replaces a range of the editor's text and leaves the cursor after what was inserted. */
    private fun replaceRange(start: Int, end: Int, text: String, kind: EditKind) {
        val sql = _uiState.value.active.sql
        applyEdit(sql.substring(0, start) + text + sql.substring(end), start + text.length, start + text.length, kind)
    }

    /** Sets the active tab's text from something other than typing, as one undo step of its own. */
    private fun applyEdit(text: String, selectionStart: Int, selectionEnd: Int, kind: EditKind) {
        val history = historyFor(_uiState.value.active)
        updateActive {
            it.copy(
                sql = text,
                selectionStart = selectionStart,
                selectionEnd = selectionEnd,
                suggestions = emptyList(),
                error = null,
            )
        }
        history.record(EditorText(text, selectionStart, selectionEnd), kind, nowMs())
        touchHistory()
        draftKeeper.noteChange()
    }

    /**
     * Lays the editor's text out over several lines.
     *
     * The selection is formatted alone when there is one, so one statement of a long script can be
     * tidied without disturbing the rest.
     */
    override fun format() {
        val tab = _uiState.value.active
        if (tab.sql.isBlank()) return
        if (tab.hasSelection) {
            val start = tab.selectionStart.coerceIn(0, tab.sql.length)
            val end = tab.selectionEnd.coerceIn(start, tab.sql.length)
            val formatted = SqlFormatter.format(tab.sql.substring(start, end), dialect.grammar)
            setSql(tab.sql.substring(0, start) + formatted + tab.sql.substring(end), EditKind.FORMAT)
        } else {
            setSql(SqlScript.split(tab.sql, dialect.grammar).joinToString(";\n\n") { SqlFormatter.format(it.sql, dialect.grammar) } + ";", EditKind.FORMAT)
        }
    }

    /** Replaces every occurrence of [find] in the editor. Case-insensitive, like SQL itself. */
    override fun replaceAll(find: String, replacement: String) {
        if (find.isEmpty()) return
        setSql(_uiState.value.active.sql.replace(find, replacement, ignoreCase = true))
    }

    override fun selectPanel(panel: QueryPanel) {
        updateActive { it.copy(panel = panel) }
    }

    fun setRowLimit(limit: Int) {
        _uiState.value = _uiState.value.copy(rowLimit = EditorRowLimit.clamp(limit))
    }

    // --- Running ----------------------------------------------------------------------------

    override fun run(parameters: Map<String, ParameterValue>) = runner.run(parameters)

    override fun confirmWrite() = runner.confirmWrite()

    override fun dismissWriteConfirmation() = runner.dismissWriteConfirmation()

    override fun explain() = runner.explain()

    override fun cancel() = runner.cancel()

    /**
     * Sorts the loaded result in place (§7.5).
     *
     * A query result is not a table page, so there is nothing to re-query: what is sorted is the
     * rows already in memory, and the label says as much when only part of the result is loaded.
     */
    override fun sortResult(column: String) {
        val tab = _uiState.value.active
        val result = tab.result ?: return
        val sort = TableQuery.nextSort(tab.resultSort, column)
        val index = result.columns.indexOfFirst { it.label == column }
        updateActive {
            it.copy(
                resultSort = sort,
                result = if (sort == null) result else result.sortedBy(index, sort.descending),
            )
        }
    }

    /** Narrows the rows on screen. Nothing is re-queried; what is not loaded stays unseen. */
    override fun setResultFilter(filter: ResultFilter) {
        updateActive { it.copy(resultFilter = filter) }
    }

    /** Folds the filter bar away, keeping whatever it is filtering by. */
    override fun toggleFilterBar() {
        updateActive { it.copy(filterOpen = !it.filterOpen) }
    }

    /** Switches between the rows and the picture of them. */
    override fun toggleChart() {
        updateActive { it.copy(showChart = !it.showChart) }
    }

    override fun setChartSpec(spec: ChartSpec) {
        updateActive { it.copy(chartSpec = spec) }
    }

    override fun export(format: ExportFormat) = exporter.export(format)

    override fun canExportFull(): Boolean = exporter.canExportFull()

    override fun exportFull(format: ExportFormat) = exporter.exportFull(format)

    override fun cancelFullExport() = exporter.cancelFullExport()

    override fun dismissExportNotice() = exporter.dismissExportNotice()

    override fun shareIntentHandled() {
        _uiState.value = _uiState.value.copy(shareIntent = null)
    }

    override fun dismissParameters() {
        updateActive { it.copy(pendingParameters = emptyList()) }
    }

    override fun saveFavourite(name: String) {
        val id = connectionId.value
        if (id == 0L) return
        val sql = _uiState.value.active.sql
        // The mark on the tab goes away here, not when the write comes back: what it says is
        // "this text is a favourite now", and it is.
        updateActive { it.copy(savedSql = sql) }
        viewModelScope.launch { queries.saveFavourite(id, name, sql) }
    }

    override fun deleteFavourite(favourite: SavedQueryEntity) {
        viewModelScope.launch { queries.deleteFavourite(favourite.id) }
    }

    /**
     * One tap from history or favourites puts the SQL back in the editor (§7.4).
     *
     * [saved] says whether it came from the favourites, which is what decides whether the tab is
     * then marked as holding unsaved text.
     */
    override fun load(sql: String, saved: Boolean) {
        val history = historyFor(_uiState.value.active)
        // A query taken from the history or the favourites is meant to be read and edited, so the
        // editor unfolds even if a result was filling the screen.
        updateActive {
            it.copy(
                sql = sql,
                panel = QueryPanel.RESULT,
                error = null,
                editorCollapsed = false,
                selectionStart = sql.length,
                selectionEnd = sql.length,
                savedSql = if (saved) sql else it.savedSql,
            )
        }
        // Loading a favourite over text is undoable: the text it replaced is not lost.
        history.record(EditorText(sql, sql.length, sql.length), EditKind.OTHER, nowMs())
        touchHistory()
        draftKeeper.noteChange()
    }

    // --- Time machine ------------------------------------------------------------------------

    override fun takeSnapshot() = timeMachine.takeSnapshot()

    override fun compareWithSnapshot() = timeMachine.compareWithSnapshot()

    override fun compareWithSnapshotByKey(keyColumns: List<String>) = timeMachine.compareWithSnapshotByKey(keyColumns)

    override fun dismissComparison() = timeMachine.dismissComparison()

    override fun dismissSnapshotNotice() = timeMachine.dismissSnapshotNotice()

    override fun discardSnapshot() = timeMachine.discardSnapshot()

    // --- Handed-over SQL ----------------------------------------------------------------------


    /**
     * SQL another screen asked to have opened (a slow statement, a running query). It lands in a
     * tab of its own, and is never run: a statement from a list is something to read first.
     */
    private fun acceptHandedOverSql() {
        viewModelScope.launch {
            draftKeeper.draftsReady.await()
            editorHandoff.pending.filterNotNull().collect {
                editorHandoff.take()?.let(::openHandedOverSql)
            }
        }
    }

    private fun openHandedOverSql(sql: String) {
        val state = _uiState.value
        val active = state.active
        // A fresh, untouched tab is used as it is; stacking a new tab next to an empty one is clutter.
        if (active.sql.isBlank() && active.result == null) {
            load(sql)
            return
        }
        val id = nextTabId
        val opened = QueryTabs.open(state.tabs, id, sql = sql, database = state.database)
        if (opened == null) {
            _uiState.value = state.copy(tabLimitReached = true)
            return
        }
        nextTabId++
        _uiState.value = state.copy(tabs = opened, activeTabId = id, tabLimitReached = false)
        draftKeeper.noteChange()
    }

    // --- Plumbing ---------------------------------------------------------------------------

    private fun updateActive(block: (QueryTab) -> QueryTab) = store.updateActive(block)

    private fun describe(e: Exception): String = context.describeQueryFailure(e)

    private fun loadDatabases() {
        viewModelScope.launch {
            val databases = runCatching { schema.databases() }.getOrDefault(emptyList())
            _uiState.value = _uiState.value.copy(databases = databases)
        }
    }
}
