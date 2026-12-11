package hu.laurel.sqlpulse.ui.schema

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.connection.ConnectionEnvironment
import hu.laurel.sqlpulse.data.connection.OriginalState
import hu.laurel.sqlpulse.data.connection.SqliteWriteBack
import hu.laurel.sqlpulse.data.connection.WriteBackResult
import hu.laurel.sqlpulse.data.csv.CsvImporter
import hu.laurel.sqlpulse.data.csv.CsvMapping
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.export.ExportFormat
import hu.laurel.sqlpulse.data.export.ExportManager
import hu.laurel.sqlpulse.data.schema.RowLink
import hu.laurel.sqlpulse.data.schema.SchemaRepository
import hu.laurel.sqlpulse.data.schema.TableStructure
import hu.laurel.sqlpulse.data.sql.BlobPreview
import hu.laurel.sqlpulse.data.sql.CellValue
import hu.laurel.sqlpulse.data.sql.ColumnFilter
import hu.laurel.sqlpulse.data.sql.NoPrimaryKeyException
import hu.laurel.sqlpulse.data.sql.ReadOnlyConnectionException
import hu.laurel.sqlpulse.data.sql.ResultTable
import hu.laurel.sqlpulse.data.sql.RowChangedException
import hu.laurel.sqlpulse.data.sql.RowEditor
import hu.laurel.sqlpulse.data.sql.SqlFailures
import hu.laurel.sqlpulse.data.sql.SqlSessionManager
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.data.sql.TableQuery
import hu.laurel.sqlpulse.data.sql.WritesLockedException
import hu.laurel.sqlpulse.data.writelog.WriteSource
import hu.laurel.sqlpulse.ui.connections.WriteBackPrompt
import hu.laurel.sqlpulse.ui.explain
import hu.laurel.sqlpulse.ui.grid.asText
import hu.laurel.sqlpulse.ui.handoff.TableFilterHandoff
import hu.laurel.sqlpulse.ui.theme.ConnectionColor
import java.sql.SQLException
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class TableDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    @ApplicationContext private val context: Context,
    private val schema: SchemaRepository,
    private val rowEditor: RowEditor,
    private val importer: CsvImporter,
    private val exports: ExportManager,
    private val sessions: SqlSessionManager,
    tableFilters: TableFilterHandoff,
    private val writeBack: SqliteWriteBack,
) : ViewModel(), TableDetailController {

    private val database: String = Uri.decode(savedStateHandle["database"] ?: "")
    private val table: String = Uri.decode(savedStateHandle["table"] ?: "")

    private val _uiState = MutableStateFlow(TableDetailUiState(database = database, table = table))
    override val uiState: StateFlow<TableDetailUiState> = _uiState.asStateFlow()

    /** Following the row's foreign keys, both ways, in a sheet over the table. */
    private val walk = TableRowWalk(viewModelScope, _uiState, schema, database, table, ::describe)

    private var undoJob: Job? = null

    /** What to do once the write-back question is settled: leave the table. */
    private var pendingLeave: (() -> Unit)? = null

    override fun requestLeave(onLeave: () -> Unit) {
        val connection = sessions.currentConnection()
        // A question already on screen owns the back press until it is answered.
        if (_uiState.value.writeBackPrompt != null) return
        if (!writeBack.isSqliteFile(connection)) {
            onLeave()
            return
        }
        viewModelScope.launch {
            if (!writeBack.status(connection).offer) {
                onLeave()
                return@launch
            }
            pendingLeave = onLeave
            _uiState.value = _uiState.value.copy(
                writeBackPrompt = WriteBackPrompt.Ask(fileLabel(connection), environmentIsProduction(connection)),
            )
        }
    }

    override fun writeBackConfirm() = runWriteBack(confirmedOverwrite = false)

    override fun writeBackOverwrite() = runWriteBack(confirmedOverwrite = true)

    override fun writeBackKeepLocal() {
        _uiState.value = _uiState.value.copy(writeBackPrompt = null)
        pendingLeave?.invoke()
        pendingLeave = null
    }

    override fun writeBackDismiss() {
        pendingLeave = null
        _uiState.value = _uiState.value.copy(writeBackPrompt = null)
    }

    private fun runWriteBack(confirmedOverwrite: Boolean) {
        val connection = sessions.currentConnection() ?: return
        val file = fileLabel(connection)
        _uiState.value = _uiState.value.copy(writeBackPrompt = WriteBackPrompt.Working(file))
        viewModelScope.launch {
            val prompt = when (val result = writeBack.write(connection, confirmedOverwrite)) {
                is WriteBackResult.Done -> null
                is WriteBackResult.NeedsConfirmation ->
                    WriteBackPrompt.Changed(file, environmentIsProduction(connection), result.state == OriginalState.UNKNOWN)
                is WriteBackResult.Refused -> WriteBackPrompt.Refused(result.reason)
                is WriteBackResult.Failed -> WriteBackPrompt.Failed(file, result.message)
            }
            _uiState.value = _uiState.value.copy(writeBackPrompt = prompt)
            if (prompt == null) {
                pendingLeave?.invoke()
                pendingLeave = null
            }
        }
    }

    private fun fileLabel(connection: ConnectionEntity?) = connection?.fileName ?: connection?.name.orEmpty()

    private fun environmentIsProduction(connection: ConnectionEntity?) =
        ConnectionEnvironment.fromName(connection?.environment).isProduction

    init {
        val connection = sessions.currentConnection()
        _uiState.value = _uiState.value.copy(
            // A search hit that was tapped: the table opens on that row, with the filter visible
            // in the bar so it can be cleared.
            filter = tableFilters.take(database, table),
            isProduction = ConnectionColor.fromName(connection?.color) == ConnectionColor.Production,
            isFileConnection = writeBack.isSqliteFile(connection),
        )
        select(TableTab.DATA)
        // The structure is needed for the primary key even before the Structure tab is opened.
        viewModelScope.launch { loadStructure() }
    }

    override fun select(tab: TableTab) {
        _uiState.value = _uiState.value.copy(tab = tab)
        val state = _uiState.value
        val loaded = when (tab) {
            TableTab.DATA -> state.rows != null
            TableTab.STRUCTURE -> state.structure != null
            TableTab.DDL -> state.ddl != null
        }
        if (!loaded) load(tab)
    }

    fun reload() {
        _uiState.value = _uiState.value.copy(rows = null, totalRows = null)
        load(_uiState.value.tab)
    }

    /** Cycles the column through ascending, descending and the table's own order. */
    override fun sortBy(column: String) {
        _uiState.value = _uiState.value.copy(
            sort = TableQuery.nextSort(_uiState.value.sort, column),
            rows = null,
            totalRows = null,
        )
        load(TableTab.DATA)
    }

    override fun setFilter(column: String?, contains: String) {
        val filter = column?.takeIf { contains.isNotBlank() }?.let { ColumnFilter(it, contains) }
        _uiState.value = _uiState.value.copy(filter = filter, rows = null, totalRows = null)
        load(TableTab.DATA)
    }

    /** Called by the grid as it nears the end of what is loaded (§7.5). */
    override fun loadMore() {
        val state = _uiState.value
        val current = state.rows ?: return
        if (state.loadingMore) return
        if (state.totalRows != null && current.rowCount >= state.totalRows) return

        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(loadingMore = true)
            try {
                val next = schema.preview(
                    database = database,
                    table = table,
                    limit = PAGE_SIZE,
                    offset = current.rowCount,
                    sort = state.sort,
                    filter = state.filter,
                )
                _uiState.value = _uiState.value.copy(
                    rows = current.copy(
                        rows = current.rows + next.rows,
                        truncated = next.rows.size == PAGE_SIZE,
                    ),
                    loadingMore = false,
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(loadingMore = false, error = describe(e))
            }
        }
    }

    /** Builds the UPDATE and holds it for confirmation; nothing runs until the user says so. */
    override fun prepareCellEdit(rowIndex: Int, columnLabel: String, newValue: String?) {
        val state = _uiState.value
        val rows = state.rows ?: return
        val structure = state.structure ?: return
        try {
            val key = primaryKeyOf(rows, structure, rowIndex)
            val oldValue = valueAt(rows, rowIndex, columnLabel)
            _uiState.value = state.copy(
                pendingEdit = rowEditor.prepareUpdate(
                    database = database,
                    table = table,
                    key = key,
                    column = columnLabel,
                    oldValue = oldValue,
                    newValue = newValue,
                ),
            )
        } catch (e: Exception) {
            _uiState.value = state.copy(error = describe(e))
        }
    }

    override fun prepareRowDelete(rowIndex: Int) {
        val state = _uiState.value
        val rows = state.rows ?: return
        val structure = state.structure ?: return
        try {
            _uiState.value = state.copy(
                pendingEdit = rowEditor.prepareDelete(
                    database,
                    table,
                    primaryKeyOf(rows, structure, rowIndex),
                ),
            )
        } catch (e: Exception) {
            _uiState.value = state.copy(error = describe(e))
        }
    }

    override fun confirmEdit() {
        val edit = _uiState.value.pendingEdit ?: return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(pendingEdit = null, loading = true)
            try {
                rowEditor.execute(edit)
                _uiState.value = _uiState.value.copy(loading = false, undoable = edit.takeIf { it.undo != null })
                startUndoWindow()
                reload()
            } catch (e: RowChangedException) {
                // Not an error: the edit simply did not happen, and the user decides what now.
                _uiState.value = _uiState.value.copy(
                    loading = false,
                    conflict = EditConflict(edit, e.currentValue, e.rowExists),
                )
                reload()
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(loading = false, error = describe(e))
            }
        }
    }

    /** Writes the value anyway, now that the user has seen what they are overwriting. */
    override fun overwriteConflict() {
        val conflict = _uiState.value.conflict ?: return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(conflict = null, loading = true)
            try {
                rowEditor.overwrite(conflict.edit)
                _uiState.value = _uiState.value.copy(loading = false)
                reload()
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(loading = false, error = describe(e))
            }
        }
    }

    /**
     * Reads the beginning of a BLOB cell so it can be looked at.
     *
     * On demand rather than with the page: the grid shows a size for a reason, and loading every
     * BLOB of every row to display "size" would be the opposite of that.
     */
    fun previewBlob(rowIndex: Int, columnLabel: String) {
        val state = _uiState.value
        val rows = state.rows ?: return
        val structure = state.structure ?: return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(loadingBlob = true, blobPreview = null)
            try {
                val (bytes, truncated) = schema.blobBytes(
                    database = database,
                    table = table,
                    key = primaryKeyOf(rows, structure, rowIndex),
                    column = columnLabel,
                )
                _uiState.value = _uiState.value.copy(
                    loadingBlob = false,
                    blobPreview = BlobPreview.of(bytes, truncated),
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(loadingBlob = false, error = describe(e))
            }
        }
    }

    /** Reads the chosen file and works out what importing it would do. Nothing is written yet. */
    override fun prepareImport(uri: Uri) {
        val structure = _uiState.value.structure ?: return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(importing = true, error = null)
            try {
                _uiState.value = _uiState.value.copy(
                    importing = false,
                    importPlan = importer.plan(uri, structure.columns),
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(importing = false, error = describe(e))
            }
        }
    }

    override fun confirmImport() {
        val plan = _uiState.value.importPlan ?: return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(importPlan = null, importing = true)
            try {
                importer.execute(database, table, plan)
                _uiState.value = _uiState.value.copy(importing = false)
                reload()
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(importing = false, error = describe(e))
            }
        }
    }

    override fun setImportMapping(fileIndex: Int, tableColumn: String?) {
        val plan = _uiState.value.importPlan ?: return
        _uiState.value = _uiState.value.copy(importPlan = CsvMapping.remap(plan, fileIndex, tableColumn))
    }

    override fun dismissImport() {
        _uiState.value = _uiState.value.copy(importPlan = null)
    }

    fun dismissBlobPreview() {
        _uiState.value = _uiState.value.copy(blobPreview = null)
    }

    override fun dismissConflict() {
        _uiState.value = _uiState.value.copy(conflict = null)
    }

    override fun dismissEdit() {
        _uiState.value = _uiState.value.copy(pendingEdit = null)
    }

    /** §7.6: the inverse statement, run without a second confirmation. */
    override fun undo() {
        val undo = _uiState.value.undoable?.undo ?: return
        undoJob?.cancel()
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(undoable = null)
            try {
                rowEditor.execute(undo, WriteSource.UNDO)
                reload()
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(error = describe(e))
            }
        }
    }

    override fun parentLinkFor(rowIndex: Int, columnLabel: String): RowLink? = walk.parentLinkFor(rowIndex, columnLabel)

    override fun walkParentLinkFor(rowIndex: Int, columnLabel: String): RowLink? =
        walk.walkParentLinkFor(rowIndex, columnLabel)

    override fun openParent(rowIndex: Int, columnLabel: String) = walk.openParent(rowIndex, columnLabel)

    override fun openParentFromWalk(rowIndex: Int, columnLabel: String) = walk.openParentFromWalk(rowIndex, columnLabel)

    override fun showChildrenOf(rowIndex: Int) = walk.showChildrenOf(rowIndex)

    override fun selectWalkRow(rowIndex: Int) = walk.selectWalkRow(rowIndex)

    override fun openChildren(link: RowLink) = walk.openChildren(link)

    override fun walkBack() = walk.walkBack()

    override fun closeWalk() = walk.closeWalk()


    override fun export(format: ExportFormat) {
        val rows = _uiState.value.rows ?: return
        viewModelScope.launch {
            try {
                _uiState.value = _uiState.value.copy(
                    shareIntent = exports.shareIntent(rows, format, "$database-$table", table, sessions.dialect()),
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(error = describe(e))
            }
        }
    }

    override fun shareIntentHandled() {
        _uiState.value = _uiState.value.copy(shareIntent = null)
    }

    override fun dismissError() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    private fun startUndoWindow() {
        undoJob?.cancel()
        undoJob = viewModelScope.launch {
            delay(RowEditor.UNDO_WINDOW_MS)
            _uiState.value = _uiState.value.copy(undoable = null)
        }
    }

    private fun load(tab: TableTab) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(loading = true, error = null)
            try {
                when (tab) {
                    TableTab.DATA -> {
                        val current = _uiState.value
                        val page = schema.preview(
                            database = database,
                            table = table,
                            limit = PAGE_SIZE,
                            offset = 0,
                            sort = current.sort,
                            filter = current.filter,
                        )
                        val total = runCatching {
                            schema.rowCount(database, table, current.filter).toInt()
                        }.getOrNull()
                        _uiState.value = _uiState.value.copy(rows = page, totalRows = total)
                    }

                    TableTab.STRUCTURE -> loadStructure()
                    TableTab.DDL -> _uiState.value = _uiState.value.copy(ddl = schema.ddl(database, table))
                }
                _uiState.value = _uiState.value.copy(loading = false)
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(loading = false, error = describe(e))
            }
        }
    }

    private suspend fun loadStructure() {
        val structure = runCatching { schema.structure(database, table) }.getOrNull() ?: return
        val readOnly = (sessions.state.value as? SqlSessionState.Ready)?.connection?.readOnly ?: true
        val links = runCatching { schema.parentLinks(database, table) }.getOrDefault(emptyList())
        _uiState.value = _uiState.value.copy(
            structure = structure,
            parentLinks = links,
            canEdit = !readOnly && structure.primaryKey.isNotEmpty(),
            editBlockedReason = when {
                readOnly -> EditBlock.READ_ONLY
                structure.primaryKey.isEmpty() -> EditBlock.NO_PRIMARY_KEY
                else -> null
            },
        )
    }

    /**
     * The primary key of one loaded row. The values come from the grid, so a row whose key columns
     * were not selected cannot be edited — which is the honest answer, not a guess.
     */
    private fun primaryKeyOf(
        rows: ResultTable,
        structure: TableStructure,
        rowIndex: Int,
    ): Map<String, String?> {
        val key = structure.primaryKey
        if (key.isEmpty()) throw NoPrimaryKeyException()
        return key.associateWith { column ->
            valueAt(rows, rowIndex, column) ?: throw NoPrimaryKeyException()
        }
    }

    private fun valueAt(rows: ResultTable, rowIndex: Int, columnLabel: String): String? {
        val columnIndex = rows.columns.indexOfFirst { it.label == columnLabel }
        if (columnIndex < 0) throw NoPrimaryKeyException()
        val cell = rows.rows.getOrNull(rowIndex)?.getOrNull(columnIndex) ?: return null
        return if (cell is CellValue.Null) null else cell.asText()
    }

    private fun describe(e: Exception): String = when (e) {
        is SQLException -> context.explain(SqlFailures.of(e))
        is ReadOnlyConnectionException -> context.getString(R.string.error_read_only)
        is WritesLockedException -> context.getString(R.string.error_writes_locked)
        else -> e.message ?: e.toString()
    }

    private companion object {
        const val PAGE_SIZE = 100
    }
}
