package hu.laurel.sqlpulse.ui.query

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.sql.ParameterType
import hu.laurel.sqlpulse.data.sql.ParameterValue
import hu.laurel.sqlpulse.ui.components.DialogButtons
import hu.laurel.sqlpulse.ui.components.DialogCard
import hu.laurel.sqlpulse.ui.components.DialogHeading
import hu.laurel.sqlpulse.ui.components.LabeledField
import hu.laurel.sqlpulse.ui.components.SqlBlock
import hu.laurel.sqlpulse.ui.components.pluralQuantity
import hu.laurel.sqlpulse.ui.connections.shortLabel
import hu.laurel.sqlpulse.ui.copyToClipboard
import hu.laurel.sqlpulse.ui.labelRes
import hu.laurel.sqlpulse.ui.snapshot.SnapshotSheet
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.Spacing

/**
 * Everything the query screen puts in front of itself: the row editing sheets, the parameter
 * form, the write confirmation, closing a tab, the export's progress and caps, the tab limit, the
 * tab's name, the time machine's comparison and notice, and the favourite's name.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QueryEditorDialogs(
    state: QueryEditorUiState,
    viewModel: QueryEditorController,
    ui: QueryEditorScreenState,
) {
    val context = LocalContext.current
    val editState by viewModel.resultEditing.state.collectAsStateWithLifecycle()

    // Editing needs a table and a key, which only some queries have (§7.6); the sheets, the
    // confirmation and the rest of it live with the edit code.
    ResultEditDialogs(
        controller = viewModel.resultEditing,
        state = editState,
        rows = state.visibleResult,
        selectedCell = ui.selectedCell,
        onSelectedCellChange = { ui.selectedCell = it },
        detailRow = ui.detailRow,
        onDetailRowChange = { ui.detailRow = it },
        onCopy = { context.copyToClipboard(it) },
    )

    if (state.pendingParameters.isNotEmpty()) {
        ParameterDialog(
            names = state.pendingParameters,
            onRun = viewModel::run,
            onDismiss = viewModel::dismissParameters,
        )
    }

    state.writeConfirmation?.let { confirmation ->
        WriteConfirmDialog(
            confirmation = confirmation,
            onConfirm = viewModel::confirmWrite,
            onDismiss = viewModel::dismissWriteConfirmation,
        )
    }

    state.closing?.let { tab ->
        BasicAlertDialog(onDismissRequest = viewModel::dismissCloseTab) {
            TabCloseCard(
                firstLine = tab.sql.lines().firstOrNull { it.isNotBlank() }?.trim().orEmpty(),
                onConfirm = { viewModel.closeTab(tab.id) },
                onDismiss = viewModel::dismissCloseTab,
            )
        }
    }

    state.fullExport?.let { progress ->
        // Dismissing the dialog is cancelling: a stream that nobody can see or stop is worse than none.
        BasicAlertDialog(onDismissRequest = viewModel::cancelFullExport) {
            FullExportProgressCard(progress = progress, onCancel = viewModel::cancelFullExport)
        }
    }

    state.exportNotice?.let { notice ->
        BasicAlertDialog(onDismissRequest = viewModel::dismissExportNotice) {
            NoticeCard(
                title = stringResource(R.string.export_cap_title),
                body = exportNoticeText(notice),
                closeLabel = stringResource(R.string.snapshot_close),
                onClose = viewModel::dismissExportNotice,
            )
        }
    }

    if (state.tabLimitReached) {
        BasicAlertDialog(onDismissRequest = viewModel::dismissTabLimit) {
            NoticeCard(
                title = stringResource(R.string.query_tab_limit_title),
                body = stringResource(R.string.query_tab_limit_body, QueryTabs.MAX_TABS),
                closeLabel = stringResource(R.string.cancel),
                onClose = viewModel::dismissTabLimit,
            )
        }
    }

    if (ui.renameDialogOpen) {
        TabNameDialog(
            initial = state.active.title.orEmpty(),
            onSave = { name ->
                viewModel.renameTab(state.activeTabId, name)
                ui.renameDialogOpen = false
            },
            onDismiss = { ui.renameDialogOpen = false },
        )
    }

    state.comparison?.let { outcome ->
        SnapshotSheet(
            outcome = outcome,
            onDismiss = viewModel::dismissComparison,
            onPickKey = viewModel::compareWithSnapshotByKey,
        )
    }

    state.snapshotNotice?.let { notice ->
        BasicAlertDialog(onDismissRequest = viewModel::dismissSnapshotNotice) {
            NoticeCard(
                title = stringResource(R.string.snapshot_notice_title),
                body = snapshotNoticeText(notice),
                closeLabel = stringResource(R.string.snapshot_close),
                onClose = viewModel::dismissSnapshotNotice,
            )
        }
    }

    if (ui.favouriteDialogOpen) {
        FavouriteNameDialog(
            onSave = { name ->
                viewModel.saveFavourite(name)
                ui.favouriteDialogOpen = false
            },
            onDismiss = { ui.favouriteDialogOpen = false },
        )
    }
}

/**
 * What the dialog after a snapshot says.
 *
 * Three sentences at most, and the second one is the important one: a snapshot that kept only
 * part of the result has to say so at the moment it is taken, not later when the comparison it
 * produced turns out to be about a slice nobody knew about.
 */
@Composable
private fun snapshotNoticeText(notice: SnapshotNotice): String = when (notice) {
    is SnapshotNotice.Taken -> listOfNotNull(
        pluralStringResource(R.plurals.snapshot_notice_taken, notice.rows, notice.rows),
        notice.trimmedFrom?.let {
            stringResource(R.string.snapshot_notice_trimmed, it, notice.rows)
        },
        stringResource(R.string.snapshot_notice_partial_source).takeIf { notice.sourceTruncated },
    ).joinToString("\n\n")

    is SnapshotNotice.TooWide ->
        stringResource(R.string.snapshot_notice_too_wide, notice.columnCount, notice.maxColumns)

    SnapshotNotice.NoResult -> stringResource(R.string.snapshot_notice_no_result)
}

/**
 * §7.4: a favourite with `:parameters` asks for the values on a small form before it runs.
 *
 * Each value carries a type, because text is not always what was meant: an empty box for a number
 * is "no value", and NULL is a value no amount of typing can express.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ParameterDialog(
    names: List<String>,
    onRun: (Map<String, ParameterValue>) -> Unit,
    onDismiss: () -> Unit,
) {
    val values = remember(names) { mutableStateMapOf<String, ParameterValue>() }
    BasicAlertDialog(onDismissRequest = onDismiss) {
        ParameterCard(
            names = names,
            values = values,
            onValue = { name, value -> values[name] = value },
            onRun = { onRun(names.associateWith { values[it] ?: ParameterValue() }) },
            onDismiss = onDismiss,
        )
    }
}

/** The parameter form's card, apart from its window, so a screenshot can draw it. */
@Composable
fun ParameterCard(
    names: List<String>,
    values: Map<String, ParameterValue>,
    onValue: (String, ParameterValue) -> Unit,
    onRun: () -> Unit,
    onDismiss: () -> Unit,
) {
    DialogCard {
        DialogHeading(title = stringResource(R.string.query_parameters_title))
        Column(
            modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            names.forEach { name ->
                val value = values[name] ?: ParameterValue()
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    OutlinedTextField(
                        value = value.text,
                        onValueChange = { onValue(name, value.copy(text = it)) },
                        label = { Text(name) },
                        // NULL has nothing to type, so the field says so by being closed.
                        enabled = value.type != ParameterType.NULL,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                    ) {
                        ParameterType.entries.forEach { type ->
                            FilterChip(
                                selected = value.type == type,
                                onClick = { onValue(name, value.copy(type = type)) },
                                label = { Text(stringResource(type.labelRes())) },
                            )
                        }
                    }
                }
            }
        }
        DialogButtons(
            cancelLabel = stringResource(R.string.cancel),
            onCancel = onDismiss,
            actionLabel = stringResource(R.string.query_run),
            onAction = onRun,
            enabled = true,
        )
    }
}

@StringRes
private fun ParameterType.labelRes(): Int = when (this) {
    ParameterType.TEXT -> R.string.parameter_type_text
    ParameterType.NUMBER -> R.string.parameter_type_number
    ParameterType.DATE -> R.string.parameter_type_date
    ParameterType.BOOLEAN -> R.string.parameter_type_boolean
    ParameterType.NULL -> R.string.parameter_type_null
}

/**
 * The last thing between a hand-typed write and the database (§7.4).
 *
 * It says what will run, how many rows that is estimated to be, and where — the connection, its
 * environment and the database — because on a phone the three of them are a tab away from each
 * other and nothing on screen otherwise repeats them. A production connection asks for the
 * database name to be typed: it is the one gesture a thumb cannot make by accident.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WriteConfirmDialog(
    confirmation: WriteConfirmation,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    var typed by remember(confirmation) { mutableStateOf("") }
    BasicAlertDialog(onDismissRequest = onDismiss) {
        WriteConfirmCard(
            confirmation = confirmation,
            typed = typed,
            onTyped = { typed = it },
            onConfirm = onConfirm,
            onDismiss = onDismiss,
        )
    }
}

/** The dialog's card, apart from its window, so a screenshot can draw it. */
@Composable
fun WriteConfirmCard(
    confirmation: WriteConfirmation,
    typed: String,
    onTyped: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val semantic = LocalSemanticColors.current
    val blocked = confirmation.exceedsLimit
    val production = confirmation.environment.isProduction
    DialogCard(danger = production) {
        DialogHeading(
            title = stringResource(R.string.write_confirm_title),
            // Where it runs: the connection, its environment and the database, because on a phone
            // the three of them are a tab away and nothing else on screen repeats them.
            subtitle = listOfNotNull(
                confirmation.connectionName,
                stringResource(confirmation.environment.shortLabel()).uppercase(),
                confirmation.database,
            ).joinToString(" · "),
            danger = production,
        )
        SqlBlock(confirmation.sql)
        Text(
            text = confirmation.estimatedRows
                ?.let { pluralStringResource(R.plurals.write_confirm_rows, it.pluralQuantity(), it) }
                ?: stringResource(R.string.write_confirm_rows_unknown),
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
            color = if (blocked) MaterialTheme.colorScheme.error else semantic.textSecondary,
        )
        confirmation.previews.forEach { preview ->
            WriteRowPreviewTable(
                preview = preview,
                statementNumber = (preview.statementIndex + 1).takeIf { confirmation.statements.size > 1 },
            )
        }
        if (blocked) {
            val limit = confirmation.maxAffectedRows
            Text(
                text = pluralStringResource(R.plurals.write_confirm_over_limit, limit, limit),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                color = MaterialTheme.colorScheme.error,
            )
        } else if (confirmation.requiresTypedDatabase) {
            LabeledField(
                value = typed,
                onValueChange = onTyped,
                label = { Text(stringResource(R.string.write_confirm_type_database, confirmation.database.orEmpty())) },
                mono = true,
            )
        }
        DialogButtons(
            cancelLabel = stringResource(R.string.cancel),
            onCancel = onDismiss,
            actionLabel = stringResource(R.string.write_confirm_run),
            onAction = onConfirm,
            enabled = !blocked && confirmation.confirms(typed),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FavouriteNameDialog(onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    BasicAlertDialog(onDismissRequest = onDismiss) {
        NameCard(
            title = stringResource(R.string.query_favourite_add),
            label = stringResource(R.string.query_favourite_name),
            name = name,
            onName = { name = it },
            onSave = { onSave(name) },
            onDismiss = onDismiss,
        )
    }
}

/** A dialog that asks for one name (a favourite, a tab), apart from its window for screenshots. */
@Composable
fun NameCard(
    title: String,
    label: String,
    name: String,
    onName: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    DialogCard {
        DialogHeading(title = title)
        OutlinedTextField(
            value = name,
            onValueChange = onName,
            label = { Text(label) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        DialogButtons(
            cancelLabel = stringResource(R.string.cancel),
            onCancel = onDismiss,
            actionLabel = stringResource(R.string.connection_save),
            onAction = onSave,
            enabled = true,
        )
    }
}

/** Closing a tab throws its text away, so the card shows which tab it is, by its first line. */
@Composable
fun TabCloseCard(firstLine: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    DialogCard(danger = true) {
        DialogHeading(title = stringResource(R.string.query_tab_close_title), danger = true)
        Text(stringResource(R.string.query_tab_close_body), style = MaterialTheme.typography.bodyMedium)
        if (firstLine.isNotEmpty()) SqlBlock(firstLine)
        DialogButtons(
            cancelLabel = stringResource(R.string.cancel),
            onCancel = onDismiss,
            actionLabel = stringResource(R.string.query_tab_close_confirm),
            onAction = onConfirm,
            enabled = true,
            danger = true,
        )
    }
}

/** A message that is only acknowledged: a title, a few sentences and one button. */
@Composable
fun NoticeCard(title: String, body: String, closeLabel: String, onClose: () -> Unit) {
    DialogCard {
        DialogHeading(title = title)
        Text(body, style = MaterialTheme.typography.bodyMedium)
        DialogButtons(
            cancelLabel = "",
            onCancel = {},
            actionLabel = closeLabel,
            onAction = onClose,
            enabled = true,
            showCancel = false,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TabNameDialog(initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial) }
    BasicAlertDialog(onDismissRequest = onDismiss) {
        NameCard(
            title = stringResource(R.string.query_tab_rename),
            label = stringResource(R.string.query_tab_rename_label),
            name = name,
            onName = { name = it },
            onSave = { onSave(name) },
            onDismiss = onDismiss,
        )
    }
}
