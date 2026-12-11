package hu.laurel.sqlpulse.ui.server

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.ui.components.DialogButtons
import hu.laurel.sqlpulse.ui.components.DialogCard
import hu.laurel.sqlpulse.ui.components.DialogHeading
import hu.laurel.sqlpulse.ui.components.DialogNote
import hu.laurel.sqlpulse.ui.components.MonoBlock
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.MonoStyles
import hu.laurel.sqlpulse.ui.theme.Shapes

/** An account's grants as the server prints them, in a block that scrolls when it is long. */
@Composable
fun GrantsCard(account: String, text: String, onClose: () -> Unit) {
    DialogCard {
        DialogHeading(title = account)
        MonoBlock(
            text,
            style = MonoStyles.cell,
            modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
        )
        DialogButtons(
            cancelLabel = stringResource(R.string.dialog_close),
            onCancel = onClose,
            actionLabel = "",
            onAction = onClose,
            enabled = true,
            showAction = false,
        )
    }
}

/**
 * Ending someone's statement or session. Red because it cannot be undone from here; where only
 * the whole session can be ended (SQL Server) the title and the button say so, and where both
 * exist the harder option stays a deliberate second choice below the gentle one.
 */
@Composable
fun KillCard(
    id: Long,
    info: String,
    canCancel: Boolean,
    canTerminate: Boolean,
    onKill: () -> Unit,
    onTerminate: () -> Unit,
    onDismiss: () -> Unit,
) {
    val semantic = LocalSemanticColors.current
    DialogCard(danger = true) {
        DialogHeading(
            title = stringResource(if (canCancel) R.string.server_kill_title else R.string.server_terminate_title, id),
            danger = true,
        )
        MonoBlock(info, style = MonoStyles.cell)
        if (canTerminate) {
            DialogNote(stringResource(R.string.server_terminate_note), Icons.Default.Warning, semantic.warning)
        }
        if (canCancel && canTerminate) {
            OutlinedButton(
                onClick = onTerminate,
                shape = Shapes.button,
                border = BorderStroke(1.dp, semantic.danger.copy(alpha = 0.4f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = semantic.danger),
            ) { Text(stringResource(R.string.server_terminate)) }
        }
        DialogButtons(
            cancelLabel = stringResource(R.string.cancel),
            onCancel = onDismiss,
            actionLabel = stringResource(if (canCancel) R.string.server_kill else R.string.server_terminate),
            onAction = onKill,
            enabled = true,
            danger = true,
        )
    }
}
