package hu.laurel.sqlpulse.ui.schema

import android.content.Intent
import hu.laurel.sqlpulse.data.csv.ImportPlan
import hu.laurel.sqlpulse.data.schema.LinkTrail
import hu.laurel.sqlpulse.data.schema.LookupOutcome
import hu.laurel.sqlpulse.data.schema.RowLink
import hu.laurel.sqlpulse.data.schema.TableStructure
import hu.laurel.sqlpulse.data.schema.TrailStep
import hu.laurel.sqlpulse.data.sql.BlobPreview
import hu.laurel.sqlpulse.data.sql.ColumnFilter
import hu.laurel.sqlpulse.data.sql.ColumnSort
import hu.laurel.sqlpulse.data.sql.ResultTable
import hu.laurel.sqlpulse.data.sql.RowEdit
import hu.laurel.sqlpulse.ui.connections.WriteBackPrompt

enum class TableTab { DATA, STRUCTURE, DDL }

/**
 * An edit that did not happen because the row had moved on.
 *
 * [currentValue] is what the column holds now; a missing row means somebody deleted it, and then
 * there is nothing to overwrite.
 */
data class EditConflict(
    val edit: RowEdit,
    val currentValue: String?,
    val rowExists: Boolean,
)

data class TableDetailUiState(
    val database: String = "",
    val table: String = "",
    val tab: TableTab = TableTab.DATA,
    val rows: ResultTable? = null,
    val totalRows: Int? = null,
    val loadingMore: Boolean = false,
    val structure: TableStructure? = null,
    val ddl: String? = null,
    val loading: Boolean = false,
    val error: String? = null,
    /** Server-side sort of the data page; null means the table's own order (§7.5). */
    val sort: ColumnSort? = null,
    /** Quick "contains" search on one column (§7.1). */
    val filter: ColumnFilter? = null,
    /** False on a read-only connection, or when the table has no primary key (§7.6). */
    val canEdit: Boolean = false,
    val editBlockedReason: EditBlock? = null,
    /** Set while a statement waits for confirmation. */
    val pendingEdit: RowEdit? = null,
    /** Set when the row changed between being read and being written (§7.6). */
    val conflict: EditConflict? = null,
    /** The BLOB the user asked to look inside, once its first bytes have arrived. */
    val blobPreview: BlobPreview.Preview? = null,
    val loadingBlob: Boolean = false,
    /** A CSV file that has been read and matched, waiting for the user to say go ahead. */
    val importPlan: ImportPlan? = null,
    val importing: Boolean = false,
    /** Set for ten seconds after a successful edit, while it can still be taken back (§7.6). */
    val undoable: RowEdit? = null,
    val isProduction: Boolean = false,
    val shareIntent: Intent? = null,
    /** Links a row of this table can be walked along to its parents; may be guessed (§7.3). */
    val parentLinks: List<RowLink> = emptyList(),
    /** Set while the walk along the relationships is open; null when it is not. */
    val walk: WalkState? = null,
    /** A SQLite file connection: leaving the table may first ask to write changes back. */
    val isFileConnection: Boolean = false,
    /** The write-back question or its outcome, while one is on screen. */
    val writeBackPrompt: WriteBackPrompt? = null,
)

/** One table pointing at the row being looked at, and how many of its rows match. */
data class ChildCount(val link: RowLink, val rows: Long?)

/**
 * The walk from row to row (§7.3), held in memory for as long as the screen lives.
 *
 * [trail] always begins with the table the walk started from, so stepping back off the first
 * linked step lands where the user was rather than nowhere.
 */
data class WalkState(
    val trail: LinkTrail,
    val rows: ResultTable? = null,
    val loading: Boolean = false,
    /** How many rows the lookup found, where one row was expected. Null for a child listing. */
    val outcome: LookupOutcome? = null,
    /** The parent links of the table now on screen, so the walk can carry on from here. */
    val links: List<RowLink> = emptyList(),
    val selectedRow: Int? = null,
    val children: List<ChildCount> = emptyList(),
    val childrenLoading: Boolean = false,
    val error: String? = null,
) {
    val step: TrailStep? get() = trail.current
}

enum class EditBlock { READ_ONLY, NO_PRIMARY_KEY }
