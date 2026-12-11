package hu.laurel.sqlpulse.ui.schema

import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.csv.ImportPlan
import hu.laurel.sqlpulse.data.schema.LookupOutcome
import hu.laurel.sqlpulse.data.sql.CellValue
import hu.laurel.sqlpulse.data.sql.ColumnEditors
import hu.laurel.sqlpulse.data.sql.EditKind
import hu.laurel.sqlpulse.ui.components.DialogButtons
import hu.laurel.sqlpulse.ui.components.DialogCard
import hu.laurel.sqlpulse.ui.components.DialogHeading
import hu.laurel.sqlpulse.ui.copyToClipboard
import hu.laurel.sqlpulse.ui.grid.CellEditDialog
import hu.laurel.sqlpulse.ui.grid.CellSelection
import hu.laurel.sqlpulse.ui.grid.CellSheet
import hu.laurel.sqlpulse.ui.grid.ConfirmStatementDialog
import hu.laurel.sqlpulse.ui.grid.LinkChildEntry
import hu.laurel.sqlpulse.ui.grid.LinkOffer
import hu.laurel.sqlpulse.ui.grid.LinkWalkSheet
import hu.laurel.sqlpulse.ui.grid.RowDetailSheet
import hu.laurel.sqlpulse.ui.grid.asText

/**
 * What the table page holds open on top of itself: the cell, row and edit sheets the grid opens,
 * kept outside the view model because they last only as long as the screen does.
 */
@Stable
internal class TableDetailSelection {
    var selectedCell by mutableStateOf<CellSelection?>(null)
    var editingCell by mutableStateOf<CellSelection?>(null)
    var detailRow by mutableStateOf<Int?>(null)
}

@Composable
internal fun rememberTableDetailSelection(): TableDetailSelection = remember { TableDetailSelection() }

/** The sheets and dialogs of the table page, each shown while the state asks for it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TableDetailOverlays(
    state: TableDetailUiState,
    viewModel: TableDetailController,
    selection: TableDetailSelection,
) {
    val context = LocalContext.current

    selection.selectedCell?.let { cell ->
        CellSheet(
            column = cell.column,
            value = cell.value,
            canEdit = state.canEdit,
            editBlockedReason = state.editBlockedReason?.let {
                stringResource(
                    when (it) {
                        EditBlock.READ_ONLY -> R.string.error_read_only
                        EditBlock.NO_PRIMARY_KEY -> R.string.structure_no_primary_key
                    },
                )
            },
            onCopy = { context.copyToClipboard(it) },
            onEdit = {
                selection.editingCell = cell
                selection.selectedCell = null
            },
            onDismiss = { selection.selectedCell = null },
            // §7.3: a foreign key cell offers the row it points at; a NULL one offers nothing.
            linkOffer = viewModel.parentLinkFor(cell.rowIndex, cell.column.label)
                ?.let { LinkOffer(it.parentTable, it.guessed) },
            onOpenLink = {
                viewModel.openParent(cell.rowIndex, cell.column.label)
                selection.selectedCell = null
            },
        )
    }

    selection.editingCell?.let { cell ->
        CellEditDialog(
            columnLabel = cell.column.label,
            initialValue = if (cell.value is CellValue.Null) null else cell.value.asText(),
            // The type comes from the table's own structure, which knows an enum's values; the
            // result set only reports that the column is a string.
            editor = ColumnEditors.of(
                state.structure?.columns
                    ?.firstOrNull { it.name == cell.column.label }
                    ?.typeName
                    ?: cell.column.typeName,
            ),
            onConfirm = { newValue ->
                viewModel.prepareCellEdit(cell.rowIndex, cell.column.label, newValue)
                selection.editingCell = null
            },
            onDismiss = { selection.editingCell = null },
        )
    }

    selection.detailRow?.let { rowIndex ->
        val rows = state.rows
        if (rows != null) {
            RowDetailSheet(
                columns = rows.columns,
                row = rows.rows.getOrElse(rowIndex) { emptyList() },
                canDelete = state.canEdit,
                onCopy = { context.copyToClipboard(it) },
                onDelete = {
                    viewModel.prepareRowDelete(rowIndex)
                    selection.detailRow = null
                },
                onDismiss = { selection.detailRow = null },
                onShowChildren = {
                    viewModel.showChildrenOf(rowIndex)
                    selection.detailRow = null
                },
            )
        }
    }

    state.walk?.let { walk ->
        val step = walk.step
        LinkWalkSheet(
            title = step?.label.orEmpty(),
            guessed = walk.trail.hasGuessedStep,
            canGoBack = walk.trail.canGoBack,
            loading = walk.loading,
            error = walk.error,
            columns = walk.rows?.columns.orEmpty(),
            rows = walk.rows?.rows.orEmpty(),
            notice = when (walk.outcome) {
                LookupOutcome.MISSING -> stringResource(R.string.link_missing)
                LookupOutcome.SEVERAL -> (walk.rows?.rowCount ?: 0).let { count ->
                    pluralStringResource(R.plurals.link_several, count, count)
                }
                else -> null
            },
            selectedRow = walk.selectedRow,
            children = walk.children.map { child ->
                LinkChildEntry(
                    table = child.link.childTable,
                    columns = child.link.childColumns.joinToString(", "),
                    rows = child.rows,
                    guessed = child.link.guessed,
                    onOpen = { viewModel.openChildren(child.link) },
                )
            },
            childrenLoading = walk.childrenLoading,
            offerFor = { rowIndex, column ->
                viewModel.walkParentLinkFor(rowIndex, column)
                    ?.let { LinkOffer(it.parentTable, it.guessed) }
            },
            onOpenParent = viewModel::openParentFromWalk,
            onSelectRow = viewModel::selectWalkRow,
            onBack = viewModel::walkBack,
            onDismiss = viewModel::closeWalk,
        )
    }

    state.pendingEdit?.let { edit ->
        val destructive = edit.kind == EditKind.DELETE
        ConfirmStatementDialog(
            title = stringResource(
                if (destructive) R.string.confirm_delete_title else R.string.confirm_update_title,
            ),
            statement = edit.preview,
            destructive = destructive,
            // §7.6: on a production connection, deleting means typing the table name.
            requireTableName = state.table.takeIf { destructive && state.isProduction },
            onConfirm = viewModel::confirmEdit,
            onDismiss = viewModel::dismissEdit,
            subtitle = stringResource(R.string.environment_production_short).uppercase().takeIf { state.isProduction },
        )
    }

    state.importPlan?.let { plan ->
        ImportDialog(
            plan = plan,
            table = state.table,
            onConfirm = viewModel::confirmImport,
            onDismiss = viewModel::dismissImport,
            onMap = viewModel::setImportMapping,
        )
    }

    state.writeBackPrompt?.let { prompt ->
        hu.laurel.sqlpulse.ui.connections.WriteBackDialog(
            prompt = prompt,
            onWrite = viewModel::writeBackConfirm,
            onOverwrite = viewModel::writeBackOverwrite,
            onKeepLocal = viewModel::writeBackKeepLocal,
            onDismiss = viewModel::writeBackDismiss,
        )
    }

    state.conflict?.let { conflict ->
        BasicAlertDialog(onDismissRequest = viewModel::dismissConflict) {
            ConflictCard(
                rowExists = conflict.rowExists,
                currentValue = conflict.currentValue,
                onOverwrite = viewModel::overwriteConflict,
                onDismiss = viewModel::dismissConflict,
            )
        }
    }
}

/**
 * Someone else changed the cell between opening the editor and saving. Overwriting is offered only
 * while there is still a row to write to, and is red because it discards the other person's value.
 */
@Composable
fun ConflictCard(rowExists: Boolean, currentValue: String?, onOverwrite: () -> Unit, onDismiss: () -> Unit) {
    DialogCard(danger = rowExists) {
        DialogHeading(title = stringResource(R.string.conflict_title), danger = rowExists)
        Text(
            if (rowExists) {
                stringResource(R.string.conflict_body, currentValue ?: "NULL")
            } else {
                stringResource(R.string.conflict_row_gone)
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        DialogButtons(
            cancelLabel = stringResource(R.string.cancel),
            onCancel = onDismiss,
            actionLabel = stringResource(R.string.conflict_overwrite),
            onAction = onOverwrite,
            enabled = true,
            danger = true,
            showAction = rowExists,
        )
    }
}

/**
 * What importing this file would do, before it does it.
 *
 * Every number here is the answer to a question someone would otherwise have to ask afterwards:
 * how many rows, which columns are filled, which of the file's columns are ignored, and which
 * lines did not parse. An import that cannot work says why instead of offering a button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ImportDialog(
    plan: ImportPlan,
    table: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onMap: (Int, String?) -> Unit,
) {
    BasicAlertDialog(onDismissRequest = onDismiss) {
        ImportPlanCard(plan = plan, table = table, onConfirm = onConfirm, onDismiss = onDismiss, onMap = onMap)
    }
}
