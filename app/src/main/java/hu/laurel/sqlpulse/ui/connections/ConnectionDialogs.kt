package hu.laurel.sqlpulse.ui.connections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.ssh.HostKeyPrompt
import hu.laurel.sqlpulse.ui.components.DialogButtons
import hu.laurel.sqlpulse.ui.components.DialogCard
import hu.laurel.sqlpulse.ui.components.DialogHeading
import hu.laurel.sqlpulse.ui.components.MonoBlock
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors

/**
 * Asked once before a production connection that is allowed to write is opened.
 *
 * Not a lock — the user can say yes — but the moment where "which database am I on" gets answered
 * before the first statement rather than after it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProductionConfirmDialog(
    connection: ConnectionEntity,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val server = DatabaseEngine.fromName(connection.engine).hasServer
    BasicAlertDialog(onDismissRequest = onCancel) {
        ProductionConfirmCard(
            name = connection.name,
            target = if (server) "${connection.dbHost}:${connection.dbPort}/${connection.database}" else connection.fileName.orEmpty(),
            isFile = !server,
            onConfirm = onConfirm,
            onCancel = onCancel,
        )
    }
}

/**
 * The card of the production confirmation. A file connection says "database file", not "server":
 * a SQLite file does not point at anything, it is the thing itself.
 */
@Composable
fun ProductionConfirmCard(
    name: String,
    target: String,
    isFile: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    DialogCard(danger = true) {
        DialogHeading(
            title = stringResource(R.string.production_confirm_title),
            subtitle = stringResource(R.string.environment_production_short).uppercase(),
            danger = true,
        )
        Text(
            stringResource(
                if (isFile) R.string.production_confirm_body_file else R.string.production_confirm_body,
                name,
                target,
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        DialogButtons(
            cancelLabel = stringResource(R.string.cancel),
            onCancel = onCancel,
            actionLabel = stringResource(R.string.production_confirm_open),
            onAction = onConfirm,
            enabled = true,
            danger = true,
        )
    }
}
/** The host-key decision as a window; the card itself is [HostKeyCard]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostKeyDialog(prompt: HostKeyPrompt, onAccept: () -> Unit, onReject: () -> Unit) {
    BasicAlertDialog(onDismissRequest = onReject) {
        HostKeyCard(prompt = prompt, onAccept = onAccept, onReject = onReject)
    }
}

/**
 * First-seen and changed keys are deliberately different cards: the first asks for a check of the
 * fingerprint, the second is a red, blocking warning with no way to accept — a changed key is the
 * one case where a quick tap must never be the path of least resistance (§5).
 */
@Composable
fun HostKeyCard(prompt: HostKeyPrompt, onAccept: () -> Unit, onReject: () -> Unit) {
    val semantic = LocalSemanticColors.current
    val changed = prompt.storedFingerprint != null
    DialogCard(danger = changed) {
        DialogHeading(
            title = stringResource(if (changed) R.string.host_key_changed_title else R.string.host_key_new_title),
            subtitle = "${prompt.host}:${prompt.port}",
            danger = changed,
        )
        if (changed) {
            Text(
                stringResource(R.string.host_key_changed_headline),
                style = MaterialTheme.typography.titleSmall,
                color = semantic.danger,
            )
            FingerprintBlock(stringResource(R.string.host_key_stored_label), prompt.storedFingerprint.orEmpty(), semantic.textSecondary)
            FingerprintBlock(
                stringResource(R.string.host_key_offered_label),
                "${prompt.keyType} ${prompt.offeredFingerprint}",
                semantic.danger,
            )
            Text(stringResource(R.string.host_key_changed_explanation), style = MaterialTheme.typography.bodyMedium)
        } else {
            Text(stringResource(R.string.host_key_new_body, "${prompt.host}:${prompt.port}"), style = MaterialTheme.typography.bodyMedium)
            FingerprintBlock(stringResource(R.string.host_key_offered_label), "${prompt.keyType} ${prompt.offeredFingerprint}", semantic.success)
        }
        // A changed key is blocked outright: the only way past it is the connection editor (§5).
        DialogButtons(
            cancelLabel = stringResource(R.string.host_key_reject),
            onCancel = onReject,
            actionLabel = stringResource(R.string.host_key_accept),
            onAction = onAccept,
            enabled = true,
            showAction = !changed,
        )
    }
}

/** A labelled fingerprint in mono, outlined in a colour so the two can be compared by eye. */
@Composable
private fun FingerprintBlock(label: String, value: String, edge: androidx.compose.ui.graphics.Color) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = LocalSemanticColors.current.textSecondary)
        MonoBlock(value, edge = edge.copy(alpha = 0.6f))
    }
}

/**
 * Asked before a connection is deleted: it takes the saved passwords, the pinned host key, the
 * history and (for a file) the app's copy with it, and none of that can be brought back.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConnectionDeleteDialog(connection: ConnectionEntity, onConfirm: () -> Unit, onCancel: () -> Unit) {
    BasicAlertDialog(onDismissRequest = onCancel) {
        ConnectionDeleteCard(
            name = connection.name,
            isFile = !DatabaseEngine.fromName(connection.engine).hasServer,
            onConfirm = onConfirm,
            onCancel = onCancel,
        )
    }
}

@Composable
fun ConnectionDeleteCard(name: String, isFile: Boolean, onConfirm: () -> Unit, onCancel: () -> Unit) {
    DialogCard(danger = true) {
        DialogHeading(title = stringResource(R.string.connection_delete_title), subtitle = name, danger = true)
        Text(
            stringResource(if (isFile) R.string.connection_delete_body_file else R.string.connection_delete_body, name),
            style = MaterialTheme.typography.bodyMedium,
        )
        DialogButtons(
            cancelLabel = stringResource(R.string.cancel),
            onCancel = onCancel,
            actionLabel = stringResource(R.string.connection_delete),
            onAction = onConfirm,
            enabled = true,
            danger = true,
        )
    }
}
