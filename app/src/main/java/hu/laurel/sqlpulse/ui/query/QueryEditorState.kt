package hu.laurel.sqlpulse.ui.query

import android.content.Intent
import hu.laurel.sqlpulse.data.chart.ChartSpec
import hu.laurel.sqlpulse.data.connection.ConnectionEnvironment
import hu.laurel.sqlpulse.data.grid.ResultFilter
import hu.laurel.sqlpulse.data.grid.ResultFilters
import hu.laurel.sqlpulse.data.snapshot.ComparisonOutcome
import hu.laurel.sqlpulse.data.snapshot.ResultSnapshot
import hu.laurel.sqlpulse.data.snapshot.SnapshotVault
import hu.laurel.sqlpulse.data.sql.AffectedRowLimit
import hu.laurel.sqlpulse.data.sql.ColumnSort
import hu.laurel.sqlpulse.data.sql.ResultTable
import hu.laurel.sqlpulse.data.sql.SqlGuards
import hu.laurel.sqlpulse.data.sql.WriteRowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * What the dialog in front of a hand-typed write shows, and what it demands before it lets go.
 *
 * It is built before anything is sent: the statements themselves, how many rows they are estimated
 * to change, and which database is about to be changed. The three facts together are what makes
 * "I meant the other connection" visible while it is still a thought.
 */
data class WriteConfirmation(
    /** The write statements of the run, in order, as they were typed. */
    val statements: List<String>,
    /** Null when no count could be derived or the count itself failed: the dialog then says so. */
    val estimatedRows: Long?,
    val connectionName: String?,
    val environment: ConnectionEnvironment,
    val database: String?,
    /** The ceiling from settings; 0 when it is turned off. */
    val maxAffectedRows: Int,
    /** The rows each write would change, for the statements that could be previewed. */
    val previews: List<WriteRowPreview> = emptyList(),
) {
    val sql: String get() = statements.joinToString(";\n")

    /**
     * Production asks for the database name to be typed out. A tap is something a thumb does by
     * itself; typing the name is not.
     */
    val requiresTypedDatabase: Boolean get() = environment.isProduction && !database.isNullOrBlank()

    val exceedsLimit: Boolean get() = AffectedRowLimit.exceeds(estimatedRows, maxAffectedRows)

    /** True when the typed confirmation matches, or when none was asked for. */
    fun confirms(typed: String): Boolean =
        !requiresTypedDatabase || typed.trim() == database
}

/**
 * What taking a snapshot has to say for itself.
 *
 * Taking one is a single tap that produces no visible change on screen, so it always answers:
 * how many rows it kept, and — this is the part that matters — whether that is all of them. A
 * comparison of the first two thousand rows of a result is a useful thing; a comparison of the
 * first two thousand rows that the user believes covers forty thousand is not.
 */
sealed interface SnapshotNotice {
    data class Taken(
        val rows: Int,
        /** The row count of the result when it did not fit, else null. */
        val trimmedFrom: Int?,
        /** True when the query itself had already stopped at the row limit. */
        val sourceTruncated: Boolean,
    ) : SnapshotNotice

    data class TooWide(val columnCount: Int, val maxColumns: Int) : SnapshotNotice

    data object NoResult : SnapshotNotice
}

/**
 * The screen's state: the open tabs, and the few things that belong to the session rather than to
 * any one tab — the connection, the transaction, and the one query that may be running.
 *
 * Everything the editor itself shows is read off the active tab, so the screen can go on asking
 * for `state.sql` without knowing that there is more than one of them.
 */
data class QueryEditorUiState(
    val tabs: List<QueryTab> = listOf(QueryTab(id = FIRST_TAB_ID)),
    val activeTabId: Long = FIRST_TAB_ID,
    val running: Boolean = false,
    val rowLimit: Int = SqlGuards.DEFAULT_ROW_LIMIT,
    val databases: List<String> = emptyList(),
    val readOnly: Boolean = true,
    val connectionName: String? = null,
    /** The live connection's id, 0 when none; tells a carried snapshot whether it is from elsewhere. */
    val connectionId: Long = 0,
    /** True while a manual transaction is open: nothing is written until it is committed. */
    val inTransaction: Boolean = false,
    val shareIntent: Intent? = null,
    /** Set while a full-result export streams to its file. */
    val fullExport: FullExportProgress? = null,
    /** Set when the last full export hit a hard cap, until the person has read it. */
    val exportNotice: ExportNotice? = null,
    /** Whether the active tab has an edit to take back, or one that was taken back. Set by the view model. */
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    /** Set while a hand-typed write waits to be confirmed (§7.4). */
    val writeConfirmation: WriteConfirmation? = null,
    /** Set when opening a tab was refused because [QueryTabs.MAX_TABS] is already open. */
    val tabLimitReached: Boolean = false,
    /** The tab a close is waiting to be confirmed for, because its text is not saved anywhere. */
    val closingTab: Long? = null,
    /**
     * The time machine's memory, one snapshot per tab.
     *
     * It lives in the state rather than in the tab because the tab is [QueryTabs]' data and stays
     * that way; and it lives in the view model rather than on the screen because leaving the
     * screen and coming back must not throw away a snapshot that was taken to be compared with
     * something that has not happened yet. A snapshot dies with its tab and with the process —
     * nothing about a result is ever written to disk (§9).
     */
    val snapshots: Map<Long, ResultSnapshot> = emptyMap(),
    /**
     * The snapshot carried over from another screen instance (typically another connection), from
     * the process-wide [SnapshotVault]. A tab's own snapshot wins over it.
     */
    val carriedSnapshot: ResultSnapshot? = null,
    /** Set while the comparison sheet is up. */
    val comparison: ComparisonOutcome? = null,
    /** Set right after a snapshot was taken, or refused. */
    val snapshotNotice: SnapshotNotice? = null,
) {
    val active: QueryTab get() = tabs.firstOrNull { it.id == activeTabId } ?: tabs.first()

    val sql: String get() = active.sql
    val panel: QueryPanel get() = active.panel
    val result: ResultTable? get() = active.result
    val updateCount: Int? get() = active.updateCount
    val error: String? get() = active.error
    val errorDetail: String? get() = active.errorDetail
    val pendingParameters: List<String> get() = active.pendingParameters
    val suggestions: List<CompletionItem> get() = active.suggestions
    val database: String? get() = active.database
    val switchedTo: String? get() = active.switchedTo
    val resultSort: ColumnSort? get() = active.resultSort
    val resultFilter: ResultFilter get() = active.resultFilter
    val filterOpen: Boolean get() = active.filterOpen
    val showChart: Boolean get() = active.showChart
    val chartSpec: ChartSpec? get() = active.chartSpec

    /**
     * The rows the screen actually shows: the result, narrowed by this tab's filter.
     *
     * Everything the user acts on — what is drawn, exported, or kept as a snapshot — comes from
     * here, so a filtered screen cannot quietly export or compare rows that are not on it.
     */
    val visibleResult: ResultTable? get() = active.result?.let {
        ResultFilters.apply(it, active.resultFilter)
    }
    val statements: List<StatementRun> get() = active.statements
    val selectedStatement: Int get() = active.selectedStatement
    val selectionStart: Int get() = active.selectionStart
    val selectionEnd: Int get() = active.selectionEnd
    val editorCollapsed: Boolean get() = active.editorCollapsed
    val isScript: Boolean get() = active.isScript
    val hasSelection: Boolean get() = active.hasSelection

    /** The active tab's snapshot, if it has one. */
    val snapshot: ResultSnapshot? get() = snapshots[activeTabId] ?: carriedSnapshot

    /** The tab a close confirmation is about, if one is open. */
    val closing: QueryTab? get() = closingTab?.let { id -> tabs.firstOrNull { it.id == id } }
}

/** The id of the tab the screen opens with, before any draft has been restored. */
const val FIRST_TAB_ID = 1L

/**
 * The editor's one mutable state, shared by the view model and the helpers it hands work to, so
 * every one of them changes the same tabs instead of a copy of them.
 */
internal class QueryEditorStore {
    val flow = MutableStateFlow(QueryEditorUiState())

    var value: QueryEditorUiState
        get() = flow.value
        set(value) {
            flow.value = value
        }

    fun update(block: (QueryEditorUiState) -> QueryEditorUiState) = flow.update(block)

    fun updateActive(block: (QueryTab) -> QueryTab) = updateTab(value.activeTabId, block)

    fun updateTab(id: Long, block: (QueryTab) -> QueryTab) {
        val state = value
        value = state.copy(tabs = QueryTabs.replace(state.tabs, id, block))
    }
}

/** The editor row limit, which follows Settings -> default row limit. */
object EditorRowLimit {
    const val MAX = 10_000

    fun clamp(limit: Int): Int = limit.coerceIn(1, MAX)
}
