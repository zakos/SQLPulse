package hu.laurel.sqlpulse.ui.connections

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.format.LocaleFormat
import hu.laurel.sqlpulse.ui.appLocale
import hu.laurel.sqlpulse.ui.components.DialogButtons
import hu.laurel.sqlpulse.ui.components.DialogCard
import hu.laurel.sqlpulse.ui.components.DialogHeading
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.MonoStyles
import hu.laurel.sqlpulse.ui.theme.Shapes
import hu.laurel.sqlpulse.ui.theme.Spacing

/**
 * The database file of a SQLite connection: what was picked, the app's copy of it, and whether the
 * copy may be written to. The picker copies the file into app storage (LocalDatabaseFiles), so
 * everything shown here is about that copy; the original is never touched.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileSection(
    form: ConnectionForm,
    onChoose: (Uri) -> Unit,
    onRefresh: () -> Unit,
    onWriteBack: () -> Unit,
    onReadOnly: (Boolean) -> Unit,
) {
    val semantic = LocalSemanticColors.current
    var confirmRefresh by rememberSaveable { mutableStateOf(false) }
    // The picker filters by MIME type, and databases have no reliable one, so `*/*` is the real
    // filter and the specific types only put the likely files first on providers that know them.
    val picker = rememberLauncherForActivityResult(OpenWritableDocument()) { uri ->
        uri?.let(onChoose)
    }
    val fileName = form.fileName
    val hasCopy = form.fileSize != null || form.fileStaged != null

    Section(stringResource(R.string.engine_section_file)) {
        Text(
            fileName ?: stringResource(R.string.engine_file_none),
            style = MaterialTheme.typography.bodyLarge,
            color = if (fileName == null) semantic.textSecondary else MaterialTheme.colorScheme.onSurface,
        )
        when {
            form.fileBusy -> Text(
                stringResource(R.string.sqlite_file_copying),
                style = MaterialTheme.typography.bodySmall,
                color = semantic.textSecondary,
            )

            form.fileSize != null && form.fileCopiedAt != null -> Text(
                stringResource(
                    R.string.sqlite_file_details,
                    LocaleFormat.byteSize(form.fileSize, appLocale()),
                    LocaleFormat.dateTime(form.fileCopiedAt, appLocale()),
                ),
                style = MonoStyles.cell.copy(fontSize = 12.sp),
                color = semantic.textSecondary,
            )

            fileName != null && !hasCopy -> Text(
                stringResource(R.string.sqlite_file_missing),
                style = MaterialTheme.typography.bodySmall,
                color = semantic.warning,
            )
        }
        if (form.fileStaged != null) {
            Text(
                stringResource(R.string.sqlite_file_unsaved),
                style = MaterialTheme.typography.bodySmall,
                color = semantic.textSecondary,
            )
        }
        if (form.fileWal) {
            Text(
                stringResource(R.string.sqlite_file_wal),
                style = MaterialTheme.typography.bodySmall,
                color = semantic.warning,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            OutlinedButton(
                onClick = { picker.launch(SQLITE_MIME_TYPES) },
                enabled = !form.fileBusy,
                shape = Shapes.button,
            ) { Text(stringResource(R.string.engine_file_choose)) }
            OutlinedButton(
                // A writable copy may hold changes of the user's own, which a refresh would throw
                // away: that one asks first.
                onClick = { if (!form.fileDirty) onRefresh() else confirmRefresh = true },
                enabled = form.fileCanRefresh && !form.fileBusy,
                shape = Shapes.button,
            ) { Text(stringResource(R.string.sqlite_file_refresh)) }
        }
        if (form.fileDirty) {
            Text(
                stringResource(R.string.writeback_dirty_note),
                style = MaterialTheme.typography.bodySmall,
                color = semantic.warning,
            )
            OutlinedButton(
                onClick = onWriteBack,
                // A copy chosen in this editor and not saved yet is not the one that holds the changes.
                enabled = form.fileCanWrite && form.fileStaged == null && !form.fileBusy,
                shape = Shapes.button,
            ) { Text(stringResource(R.string.writeback_button)) }
            if (!form.fileCanWrite) {
                Text(
                    stringResource(R.string.writeback_no_permission_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.textSecondary,
                )
            }
        }
        if (fileName != null && !form.fileCanRefresh) {
            Text(
                stringResource(R.string.sqlite_file_refresh_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = semantic.textSecondary,
            )
        }
        SwitchRow(stringResource(R.string.db_read_only), checked = form.readOnly, onCheckedChange = onReadOnly)
        Text(
            stringResource(if (form.readOnly) R.string.sqlite_read_only_on else R.string.sqlite_read_only_off),
            style = MaterialTheme.typography.bodySmall,
            color = if (form.readOnly) semantic.textSecondary else semantic.warning,
        )
        Text(
            stringResource(R.string.engine_file_note),
            style = MaterialTheme.typography.bodySmall,
            color = semantic.textSecondary,
        )
    }

    if (confirmRefresh) {
        BasicAlertDialog(onDismissRequest = { confirmRefresh = false }) {
            RefreshCopyCard(
                onCancel = { confirmRefresh = false },
                onConfirm = {
                    confirmRefresh = false
                    onRefresh()
                },
            )
        }
    }
}

/** The question before a refresh replaces a copy that may have been written to. */
@Composable
fun RefreshCopyCard(onCancel: () -> Unit, onConfirm: () -> Unit) {
    DialogCard(danger = true) {
        DialogHeading(title = stringResource(R.string.sqlite_refresh_title))
        Text(stringResource(R.string.sqlite_refresh_body), style = MaterialTheme.typography.bodyMedium)
        DialogButtons(
            cancelLabel = stringResource(R.string.cancel),
            onCancel = onCancel,
            actionLabel = stringResource(R.string.sqlite_refresh_confirm),
            onAction = onConfirm,
            enabled = true,
            danger = true,
        )
    }
}

/**
 * The system picker, asking for write access as well as read: without it the app could copy the
 * file in but never write the changes back. Providers that cannot grant it still hand the file over
 * and the connection simply stays copy-only (LocalDatabaseFiles.rememberAccess).
 */
class OpenWritableDocument : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: android.content.Context, input: Array<String>): android.content.Intent =
        super.createIntent(context, input).addFlags(
            android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
        )
}

private val SQLITE_MIME_TYPES = arrayOf(
    "application/vnd.sqlite3",
    "application/x-sqlite3",
    "application/x-sqlite",
    "application/octet-stream",
    "*/*",
)
