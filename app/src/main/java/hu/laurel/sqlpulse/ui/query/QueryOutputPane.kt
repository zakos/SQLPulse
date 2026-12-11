package hu.laurel.sqlpulse.ui.query

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TableRows
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.key
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.chart.ChartSpec
import hu.laurel.sqlpulse.data.db.QueryHistoryEntity
import hu.laurel.sqlpulse.data.db.SavedQueryEntity
import hu.laurel.sqlpulse.data.format.LocaleFormat
import hu.laurel.sqlpulse.data.grid.ResultFilter
import hu.laurel.sqlpulse.data.grid.ResultFilters
import hu.laurel.sqlpulse.data.snapshot.SnapshotLabels
import hu.laurel.sqlpulse.ui.appLocale
import hu.laurel.sqlpulse.ui.chart.ResultChartPanel
import hu.laurel.sqlpulse.ui.components.EmptyState
import hu.laurel.sqlpulse.ui.explain.ExplainPlanSection
import hu.laurel.sqlpulse.ui.grid.CellSelection
import hu.laurel.sqlpulse.ui.grid.ExportSheet
import hu.laurel.sqlpulse.ui.grid.ResultFilterBar
import hu.laurel.sqlpulse.ui.grid.ResultGrid
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.MonoStyles
import hu.laurel.sqlpulse.ui.theme.Spacing

/**
 * The half of the screen that shows what came back: the result, the history or the favourites,
 * with the statement chips and the error above them. The rows get whatever height is left.
 */
@Composable
internal fun ColumnScope.QueryOutputPane(
    state: QueryEditorUiState,
    viewModel: QueryEditorController,
    ui: QueryEditorScreenState,
    onBack: () -> Unit,
) {
    val semantic = LocalSemanticColors.current
    val history by viewModel.history.collectAsStateWithLifecycle()
    val favourites by viewModel.favourites.collectAsStateWithLifecycle()
    val editState by viewModel.resultEditing.state.collectAsStateWithLifecycle()

    SingleChoiceSegmentedButtonRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.l, vertical = Spacing.s),
    ) {
        QueryPanel.entries.forEachIndexed { index, panel ->
            SegmentedButton(
                selected = state.panel == panel,
                onClick = { viewModel.selectPanel(panel) },
                shape = SegmentedButtonDefaults.itemShape(index, QueryPanel.entries.size),
                label = {
                    Text(
                        stringResource(
                            when (panel) {
                                QueryPanel.RESULT -> R.string.query_panel_result
                                QueryPanel.HISTORY -> R.string.query_panel_history
                                QueryPanel.FAVOURITES -> R.string.query_panel_favourites
                            },
                        ),
                    )
                },
            )
        }
    }

    if (state.statements.size > 1) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = Spacing.l),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            itemsIndexed(state.statements) { index, run ->
                FilterChip(
                    selected = index == state.selectedStatement,
                    onClick = { viewModel.selectStatement(index) },
                    label = { Text(statementLabel(index, run)) },
                )
            }
        }
    }

    state.switchedTo?.let { database ->
        Text(
            text = stringResource(R.string.query_switched_database, database),
            style = MaterialTheme.typography.bodySmall,
            color = semantic.textSecondary,
            modifier = Modifier.padding(horizontal = Spacing.l),
        )
    }

    state.error?.let { message ->
        ErrorBlock(message = message, detail = state.errorDetail)
    }

    // weight(1f), so the result gets whatever is left rather than whatever happens to be
    // below the last control — in landscape that was nothing at all.
    Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
        when {
            state.connectionName == null -> NoSessionState(onBack)
            state.panel == QueryPanel.HISTORY -> HistoryPanel(history) { viewModel.load(it, saved = false) }
            state.panel == QueryPanel.FAVOURITES -> FavouritesPanel(
                favourites = favourites,
                onLoad = { viewModel.load(it, saved = true) },
                onDelete = viewModel::deleteFavourite,
            )

            else -> ResultPanel(
                state = state,
                onCellSelected = { ui.selectedCell = it },
                editState = editState,
                onUndoEdit = viewModel.resultEditing::undo,
                onRowLongPress = { ui.detailRow = it },
                onSort = viewModel::sortResult,
                onFilterChange = viewModel::setResultFilter,
                onChartSpec = viewModel::setChartSpec,
                onToggleFilter = viewModel::toggleFilterBar,
                onToggleChart = viewModel::toggleChart,
                // The time machine and the export act on the rows, so they sit with the
                // rows' own tools rather than in the screen's top bar.
                extraActions = {
                    SnapshotMenu(state = state, viewModel = viewModel, ui = ui)
                    ExportAction(state = state, viewModel = viewModel, ui = ui)
                },
            )
        }
    }
}

/**
 * The time machine (roadmap): freeze this result, and later hold the same query's answer up
 * against it. A menu rather than a button because taking a snapshot and comparing with one are
 * two different moments, and the second one only exists once the first has happened.
 */
@Composable
private fun SnapshotMenu(state: QueryEditorUiState, viewModel: QueryEditorController, ui: QueryEditorScreenState) {
    if (state.result != null || state.snapshot != null) {
        Box {
            IconButton(onClick = { ui.snapshotMenuOpen = true }) {
                Icon(
                    Icons.Default.PhotoCamera,
                    contentDescription = stringResource(R.string.snapshot_menu),
                )
            }
            DropdownMenu(
                expanded = ui.snapshotMenuOpen,
                onDismissRequest = { ui.snapshotMenuOpen = false },
            ) {
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                if (state.snapshot == null) {
                                    R.string.snapshot_take
                                } else {
                                    R.string.snapshot_retake
                                },
                            ),
                        )
                    },
                    enabled = state.result != null,
                    onClick = {
                        ui.snapshotMenuOpen = false
                        viewModel.takeSnapshot()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.snapshot_compare)) },
                    enabled = state.snapshot != null,
                    onClick = {
                        ui.snapshotMenuOpen = false
                        viewModel.compareWithSnapshot()
                    },
                )
                if (state.snapshot != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.snapshot_discard)) },
                        onClick = {
                            ui.snapshotMenuOpen = false
                            viewModel.discardSnapshot()
                        },
                    )
                }
            }
        }
    }
}

/** The export of the rows on screen, or of the whole result, through the share sheet (§7.7). */
@Composable
private fun ExportAction(state: QueryEditorUiState, viewModel: QueryEditorController, ui: QueryEditorScreenState) {
    if (state.result != null) {
        IconButton(onClick = { ui.exportMenuOpen = true }) {
            Icon(Icons.Default.Share, contentDescription = stringResource(R.string.export))
        }
        if (ui.exportMenuOpen) {
            ExportSheet(
                rowCount = state.visibleResult?.rowCount ?: 0,
                onExport = viewModel::export,
                onDismiss = { ui.exportMenuOpen = false },
                fullAvailable = viewModel.canExportFull(),
                onExportFull = viewModel::exportFull,
            )
        }
    }
}

@Composable
private fun ErrorBlock(message: String, detail: String?) {
    var expanded by remember(detail) { mutableStateOf(false) }
    val semantic = LocalSemanticColors.current
    Column(modifier = Modifier.padding(horizontal = Spacing.l)) {
        Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        detail?.let {
            // §11: the raw cause stays behind "Details".
            TextButton(onClick = { expanded = !expanded }) {
                Text(stringResource(R.string.error_details))
            }
            if (expanded) Text(it, style = MonoStyles.cell, color = semantic.textSecondary)
        }
    }
}

@Composable
private fun Placeholder(textId: Int) {
    Text(
        text = stringResource(textId),
        style = MaterialTheme.typography.bodyMedium,
        color = LocalSemanticColors.current.textSecondary,
        modifier = Modifier.padding(Spacing.l),
    )
}

@Composable
private fun ResultPanel(
    state: QueryEditorUiState,
    onCellSelected: (CellSelection) -> Unit,
    editState: ResultEditUiState,
    onUndoEdit: () -> Unit,
    onRowLongPress: (Int) -> Unit,
    onSort: (String) -> Unit,
    onFilterChange: (ResultFilter) -> Unit,
    onChartSpec: (ChartSpec) -> Unit,
    onToggleFilter: () -> Unit,
    onToggleChart: () -> Unit,
    extraActions: @Composable () -> Unit = {},
) {
    val result = state.result
    when {
        state.updateCount != null -> Placeholder(R.string.query_rows_changed)
        result == null -> Placeholder(R.string.query_no_result_yet)
        result.columns.isEmpty() -> Placeholder(R.string.query_no_result_yet)
        else -> Column {
            val semantic = LocalSemanticColors.current
            val visible = remember(result, state.resultFilter) {
                ResultFilters.apply(result, state.resultFilter)
            }

            // A plan is worth reading before the rows are: these are the parts of it that decide
            // whether the query is a good idea. A JSON plan is shown as the tree it is; anything
            // else falls back to the flat reading, which is what an older server gives.
            ExplainPlanSection(result)

            // The count in the ordinary text colour, the added LIMIT quietly under it, and the
            // ways of looking at the rows at the end of the same bar.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        drawRect(
                            semantic.hairline,
                            topLeft = Offset(0f, size.height - 1.dp.toPx()),
                            size = size.copy(height = 1.dp.toPx()),
                        )
                    }
                    .padding(start = Spacing.l),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.query_result_summary, result.rowCount, result.durationMs),
                        style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (result.limitAdded) {
                        Text(
                            text = stringResource(R.string.grid_limit_added),
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = semantic.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(onClick = onToggleFilter) {
                    Icon(
                        imageVector = Icons.Default.FilterList,
                        contentDescription = stringResource(
                            if (state.filterOpen) R.string.filter_hide else R.string.filter_show,
                        ),
                        // A filter that is narrowing the rows says so even while its bar is
                        // folded away, so an empty-looking result is never a mystery.
                        tint = if (state.resultFilter.isActive) {
                            LocalSemanticColors.current.warning
                        } else {
                            LocalContentColor.current
                        },
                    )
                }
                IconButton(onClick = onToggleChart) {
                    Icon(
                        imageVector = if (state.showChart) Icons.Default.TableRows else Icons.Default.BarChart,
                        contentDescription = stringResource(
                            if (state.showChart) R.string.chart_hide else R.string.chart_show,
                        ),
                    )
                }
                extraActions()
            }

            ResultEditStrip(editState, onUndo = onUndoEdit)

            // A snapshot leaves no mark on the result it was taken from, and an unmarked
            // snapshot is one that gets compared against by accident an hour later. When it
            // was taken, and how much of it there is, is the whole of what has to be said here.
            state.snapshot?.let { snapshot ->
                val locale = appLocale()
                val time = SnapshotLabels.clock(snapshot.takenAt, locale)
                // A snapshot from another connection or database says so: dev and production
                // results look alike, and the line is the only place that tells them apart.
                val from = SnapshotLabels.originNote(snapshot.origin, state.connectionId, state.database)
                Text(
                    text = if (from == null) {
                        stringResource(R.string.snapshot_state, time, snapshot.rowCount)
                    } else {
                        stringResource(R.string.snapshot_state_from, time, snapshot.rowCount, from)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalSemanticColors.current.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = Spacing.l),
                )
            }
            if (state.filterOpen) {
                ResultFilterBar(
                    table = result,
                    filter = state.resultFilter,
                    shownRows = visible.rowCount,
                    onFilterChange = onFilterChange,
                )
            }

            if (state.showChart) {
                // The chart draws the rows that are on screen, so narrowing the grid narrows the
                // picture with it — two readings of one thing, never of two different things.
                ResultChartPanel(
                    table = visible,
                    spec = state.chartSpec,
                    onSpecChange = onChartSpec,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                ResultGrid(
                    table = visible,
                    showLimitNote = false,
                    modifier = Modifier.fillMaxSize(),
                    onCellClick = { onCellSelected(it) },
                    onRowLongPress = onRowLongPress,
                    sort = state.resultSort,
                    onSort = onSort,
                )
            }
        }
    }
}

@Composable
private fun HistoryPanel(history: List<QueryHistoryEntity>, onLoad: (String) -> Unit) {
    val semantic = LocalSemanticColors.current
    val locale = appLocale()
    if (history.isEmpty()) {
        Placeholder(R.string.query_history_empty)
        return
    }
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        items(history, key = { it.id }) { entry ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onLoad(entry.sql) }
                    .padding(horizontal = Spacing.l, vertical = Spacing.s),
            ) {
                Text(entry.sql, style = MonoStyles.cell, maxLines = 2)
                Text(
                    text = "${LocaleFormat.dateTime(entry.executedAt, locale)} · " +
                        "${LocaleFormat.integer(entry.durationMs, locale)} ms · ${LocaleFormat.integer(entry.rowCount.toLong(), locale)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.textSecondary,
                )
            }
            HorizontalDivider(color = semantic.hairline)
        }
    }
}

@Composable
private fun FavouritesPanel(
    favourites: List<SavedQueryEntity>,
    onLoad: (String) -> Unit,
    onDelete: (SavedQueryEntity) -> Unit,
) {
    val semantic = LocalSemanticColors.current
    if (favourites.isEmpty()) {
        Placeholder(R.string.query_favourites_empty)
        return
    }
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        items(favourites, key = { it.id }) { favourite ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onLoad(favourite.sql) }
                    .padding(horizontal = Spacing.l, vertical = Spacing.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(favourite.name, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        favourite.sql,
                        style = MonoStyles.cell,
                        color = semantic.textSecondary,
                        maxLines = 2,
                    )
                }
                IconButton(onClick = { onDelete(favourite) }) {
                    Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.connection_delete))
                }
            }
            HorizontalDivider(color = semantic.hairline)
        }
    }
}

/** §8: an empty state always says why and offers one way out. */
@Composable
private fun NoSessionState(onBack: () -> Unit) {
    EmptyState(
        title = stringResource(R.string.query_no_session_title),
        body = stringResource(R.string.schema_no_session_body),
        actionLabel = stringResource(R.string.cancel),
        onAction = onBack,
        modifier = Modifier.fillMaxSize(),
    )
}


/**
 * What a statement's chip says: its number, and how it ended.
 *
 * The number comes first, because after a failure the first question is which statement it was.
 */
@Composable
private fun statementLabel(index: Int, run: StatementRun): String {
    val position = "${index + 1}"
    return when {
        run.error != null -> "$position · " + stringResource(R.string.query_statement_failed)
        run.switchedTo != null -> "$position · ${run.switchedTo}"
        run.updateCount != null ->
            "$position · " + pluralStringResource(R.plurals.query_statement_changed, run.updateCount, run.updateCount)

        run.table != null ->
            "$position · " + pluralStringResource(R.plurals.query_statement_rows, run.table.rowCount, run.table.rowCount)
        else -> position
    }
}
