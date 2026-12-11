package hu.laurel.sqlpulse.ui.schema

import hu.laurel.sqlpulse.data.schema.LinkTrail
import hu.laurel.sqlpulse.data.schema.RowFilter
import hu.laurel.sqlpulse.data.schema.RowLink
import hu.laurel.sqlpulse.data.schema.RowLinks
import hu.laurel.sqlpulse.data.schema.SchemaRepository
import hu.laurel.sqlpulse.data.schema.TrailStep
import hu.laurel.sqlpulse.data.sql.CellValue
import hu.laurel.sqlpulse.data.sql.ResultTable
import hu.laurel.sqlpulse.ui.grid.asText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * The walk from a row of the table to the rows it points at and the rows that point at it (§7.3).
 *
 * It lives in the table page's state ([TableDetailUiState.walk]) and is driven from the sheet; this
 * class only answers its questions and loads its steps.
 */
internal class TableRowWalk(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<TableDetailUiState>,
    private val schema: SchemaRepository,
    private val database: String,
    private val table: String,
    private val describe: (Exception) -> String,
) {
    /**
     * The link a cell belongs to, or null where following it is not on offer.
     *
     * Null for a column that references nothing, and null for a NULL value: a NULL foreign key
     * points at nothing at all, and offering to open it would promise a row that cannot exist.
     */
    fun parentLinkFor(rowIndex: Int, columnLabel: String): RowLink? =
        linkFor(uiState.value.parentLinks, uiState.value.rows, rowIndex, columnLabel)

    /** The same question about a row of the walk, which is a different table's row. */
    fun walkParentLinkFor(rowIndex: Int, columnLabel: String): RowLink? {
        val walk = uiState.value.walk ?: return null
        return linkFor(walk.links, walk.rows, rowIndex, columnLabel)
    }

    /** Opens the row a cell of the table points at. */
    fun openParent(rowIndex: Int, columnLabel: String) {
        val rows = uiState.value.rows ?: return
        val link = parentLinkFor(rowIndex, columnLabel) ?: return
        walkToParent(baseTrail(), rows, rowIndex, link)
    }

    /** The same, from a row already reached by walking. */
    fun openParentFromWalk(rowIndex: Int, columnLabel: String) {
        val walk = uiState.value.walk ?: return
        val rows = walk.rows ?: return
        val link = walkParentLinkFor(rowIndex, columnLabel) ?: return
        walkToParent(walk.trail, rows, rowIndex, link)
    }

    /** Opens the walk on a row of the table and counts what points at it. */
    fun showChildrenOf(rowIndex: Int) {
        val rows = uiState.value.rows ?: return
        val state = uiState.value
        val trail = baseTrail()
        uiState.value = state.copy(
            walk = WalkState(
                trail = trail,
                rows = rows,
                links = state.parentLinks,
                selectedRow = rowIndex,
                childrenLoading = true,
            ),
        )
        countChildren(database, table, rowMap(rows, rowIndex))
    }

    /** The same for a row of the walk: what points at the row now on screen. */
    fun selectWalkRow(rowIndex: Int) {
        val walk = uiState.value.walk ?: return
        val rows = walk.rows ?: return
        val step = walk.step ?: return
        uiState.value = uiState.value.copy(
            walk = walk.copy(selectedRow = rowIndex, children = emptyList(), childrenLoading = true),
        )
        countChildren(step.database, step.table, rowMap(rows, rowIndex))
    }

    /** Shows the rows of one child table that point at the selected row. */
    fun openChildren(link: RowLink) {
        val walk = uiState.value.walk ?: return
        val rows = walk.rows ?: return
        val rowIndex = walk.selectedRow ?: return
        val filter = RowLinks.childFilter(link, rowMap(rows, rowIndex)) ?: return
        walkTo(
            trail = walk.trail,
            step = TrailStep(
                database = link.childDatabase,
                table = link.childTable,
                filter = filter,
                label = link.childTable,
                guessed = link.guessed,
            ),
            limit = RowLinks.CHILD_LIMIT,
            expectOne = false,
        )
    }

    /** One step back along the trail; stepping off the first linked step closes the walk. */
    fun walkBack() {
        val walk = uiState.value.walk ?: return
        val back = walk.trail.pop()
        val step = back.current
        if (!walk.trail.canGoBack || step == null || step.filter == null) {
            closeWalk()
            return
        }
        loadStep(back, step, RowLinks.CHILD_LIMIT, expectOne = false)
    }

    fun closeWalk() {
        uiState.value = uiState.value.copy(walk = null)
    }

    private fun baseTrail() = LinkTrail(listOf(TrailStep(database, table, filter = null, label = table)))

    private fun walkToParent(trail: LinkTrail, rows: ResultTable, rowIndex: Int, link: RowLink) {
        val filter = RowLinks.parentFilter(link, rowMap(rows, rowIndex)) ?: return
        walkTo(
            trail = trail,
            step = TrailStep(
                database = link.parentDatabase,
                table = link.parentTable,
                filter = filter,
                label = link.parentTable,
                guessed = link.guessed,
            ),
            limit = RowLinks.PARENT_LIMIT,
            expectOne = true,
        )
    }

    private fun walkTo(trail: LinkTrail, step: TrailStep, limit: Int, expectOne: Boolean) {
        loadStep(trail.push(step), step, limit, expectOne)
    }

    private fun loadStep(trail: LinkTrail, step: TrailStep, limit: Int, expectOne: Boolean) {
        val filter: RowFilter = step.filter ?: return
        uiState.value = uiState.value.copy(
            walk = WalkState(trail = trail, loading = true),
        )
        scope.launch {
            try {
                val rows = schema.rowsMatching(step.database, step.table, filter, limit)
                val links = runCatching { schema.parentLinks(step.database, step.table) }
                    .getOrDefault(emptyList())
                uiState.value = uiState.value.copy(
                    walk = WalkState(
                        trail = trail,
                        rows = rows,
                        links = links,
                        outcome = RowLinks.outcome(rows.rowCount).takeIf { expectOne },
                    ),
                )
            } catch (e: Exception) {
                uiState.value = uiState.value.copy(
                    walk = WalkState(trail = trail, error = describe(e)),
                )
            }
        }
    }

    private fun countChildren(database: String, table: String, row: Map<String, String?>) {
        scope.launch {
            val counts = try {
                schema.childLinks(database, table).mapNotNull { link ->
                    val filter = RowLinks.childFilter(link, row) ?: return@mapNotNull null
                    ChildCount(
                        link = link,
                        rows = runCatching {
                            schema.countMatching(link.childDatabase, link.childTable, filter)
                        }.getOrNull(),
                    )
                }
            } catch (e: Exception) {
                uiState.value = uiState.value.copy(
                    walk = uiState.value.walk?.copy(childrenLoading = false, error = describe(e)),
                )
                return@launch
            }
            uiState.value = uiState.value.copy(
                walk = uiState.value.walk?.copy(children = counts, childrenLoading = false),
            )
        }
    }

    private fun linkFor(
        links: List<RowLink>,
        rows: ResultTable?,
        rowIndex: Int,
        columnLabel: String,
    ): RowLink? {
        if (rows == null) return null
        val link = RowLinks.linkForColumn(links, columnLabel) ?: return null
        return link.takeIf { RowLinks.parentFilter(it, rowMap(rows, rowIndex)) != null }
    }

    /** One loaded row as column name to value, which is all a link lookup needs. */
    private fun rowMap(rows: ResultTable, rowIndex: Int): Map<String, String?> {
        val row = rows.rows.getOrNull(rowIndex) ?: return emptyMap()
        return rows.columns.mapIndexed { index, column ->
            val cell = row.getOrNull(index)
            column.label to if (cell == null || cell is CellValue.Null) null else cell.asText()
        }.toMap()
    }
}
