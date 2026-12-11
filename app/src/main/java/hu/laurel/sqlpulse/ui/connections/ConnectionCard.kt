package hu.laurel.sqlpulse.ui.connections

import android.text.format.DateUtils
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.format.LocaleFormat
import hu.laurel.sqlpulse.ui.appLocale
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import hu.laurel.sqlpulse.data.connection.ConnectionEnvironment
import hu.laurel.sqlpulse.data.connection.ProductionPolicy
import hu.laurel.sqlpulse.data.connection.WriteAccess
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.sql.SslMode
import hu.laurel.sqlpulse.ssh.ConnectStep
import hu.laurel.sqlpulse.ssh.TunnelState
import hu.laurel.sqlpulse.ui.components.ColorRail
import hu.laurel.sqlpulse.ui.components.HairlineCard
import hu.laurel.sqlpulse.ui.components.InfoBadge
import hu.laurel.sqlpulse.ui.components.StatusDot
import hu.laurel.sqlpulse.ui.components.StepIndicator
import hu.laurel.sqlpulse.ui.theme.ConnectionColor
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.MonoStyles
import hu.laurel.sqlpulse.ui.theme.Shapes
import hu.laurel.sqlpulse.ui.theme.Spacing

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun ConnectionCard(
    connection: ConnectionEntity,
    tunnel: TunnelState?,
    writeAccess: WriteAccess,
    fileSize: Long?,
    now: Long,
    onUnlockWrites: () -> Unit,
    onLockWrites: () -> Unit,
    onClick: () -> Unit,
    connected: Boolean,
    onDisconnect: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val semantic = LocalSemanticColors.current
    val color = ConnectionColor.fromName(connection.color)
    val environment = ConnectionEnvironment.fromName(connection.environment)

    HairlineCard(
        // A production card keeps a red edge all round, not only the rail: it is the one card
        // that has to be recognised before it is opened (§8).
        modifier = if (environment.isProduction) {
            Modifier.border(1.dp, semantic.production.copy(alpha = 0.35f), Shapes.card)
        } else {
            Modifier
        },
    ) {
        Row(
            modifier = Modifier
                .height(IntrinsicSize.Min)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { menuOpen = true },
                ),
        ) {
            ColorRail(color.value)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                ) {
                    Text(
                        connection.name,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    // Each environment keeps one colour everywhere it is named: development the
                    // accent, test amber, production red.
                    val environmentColor = when (environment) {
                        ConnectionEnvironment.DEVELOPMENT -> MaterialTheme.colorScheme.primary
                        ConnectionEnvironment.TEST -> semantic.warning
                        ConnectionEnvironment.PRODUCTION -> semantic.production
                        ConnectionEnvironment.UNSET -> null
                    }
                    if (environmentColor != null) {
                        InfoBadge(stringResource(environment.label()), environmentColor)
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // A file on the phone has no host, port or tunnel to show: its name and size
                    // take their place.
                    val isFile = !DatabaseEngine.fromName(connection.engine).hasServer
                    Icon(
                        when {
                            isFile -> Icons.Default.Description
                            connection.useSshTunnel -> Icons.Default.Terminal
                            else -> Icons.Default.Lan
                        },
                        contentDescription = null,
                        tint = semantic.textSecondary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        when {
                            isFile -> fileLine(connection.fileName.orEmpty(), fileSize)
                            // Without a tunnel there is no SSH host to name.
                            connection.useSshTunnel ->
                                "${connection.sshUser}@${connection.sshHost} → " +
                                    "${connection.dbHost}:${connection.dbPort}/${connection.database}"
                            else -> "${connection.dbHost}:${connection.dbPort}/${connection.database}"
                        },
                        style = MonoStyles.cell.copy(fontSize = 12.sp),
                        color = semantic.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                val tls = SslMode.fromName(connection.sslMode) != SslMode.DISABLED
                if (tls || connection.readOnly) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (tls) InfoBadge(stringResource(R.string.connection_badge_tls), semantic.success)
                        if (connection.readOnly) {
                            InfoBadge(
                                stringResource(R.string.connection_badge_read_only),
                                color = semantic.textSecondary,
                                container = semantic.surfaceRaised,
                            )
                        }
                    }
                }

                // Only production says anything here: everywhere else "writes allowed" is the
                // normal state of affairs and would be noise on every card.
                if (environment.isProduction) {
                    WriteAccessLine(writeAccess)
                }

                if (tunnel is TunnelState.Connecting || tunnel is TunnelState.Unlocking ||
                    tunnel is TunnelState.Failed
                ) {
                    StepProgress(tunnel, tunnelled = connection.useSshTunnel)
                }

                if (tunnel is TunnelState.Failed) {
                    Text(
                        tunnel.failure.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.danger,
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(
                        color = when (tunnel) {
                            is TunnelState.Active -> semantic.success
                            is TunnelState.Connecting, is TunnelState.Unlocking -> semantic.warning
                            is TunnelState.Failed -> semantic.danger
                            else -> semantic.textSecondary
                        },
                        label = stringResource(tunnel.label()),
                        pulsing = tunnel is TunnelState.Connecting || tunnel is TunnelState.Unlocking,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        // Relative, as a glance wants it: "3 days ago" rather than a timestamp.
                        text = connection.lastUsedAt?.let {
                            DateUtils.getRelativeTimeSpanString(it, now, DateUtils.MINUTE_IN_MILLIS).toString()
                        } ?: stringResource(R.string.never_used),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = semantic.textSecondary,
                        maxLines = 1,
                    )
                }
            }

            Box {
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (connected) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.connection_disconnect)) },
                            onClick = { menuOpen = false; onDisconnect() },
                        )
                    }
                    // The write unlock lives with the connection, not with the query screen: the
                    // decision belongs to "this database", not to the statement being typed.
                    if (environment.isProduction && !connection.readOnly) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(
                                        if (writeAccess is WriteAccess.Unlocked) {
                                            R.string.write_unlock_extend
                                        } else {
                                            R.string.write_unlock_action
                                        },
                                    ),
                                )
                            },
                            onClick = { menuOpen = false; onUnlockWrites() },
                        )
                        if (writeAccess is WriteAccess.Unlocked) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.write_unlock_lock_now)) },
                                onClick = { menuOpen = false; onLockWrites() },
                            )
                        }
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.connection_edit)) },
                        onClick = { menuOpen = false; onEdit() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.connection_duplicate)) },
                        onClick = { menuOpen = false; onDuplicate() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.connection_delete)) },
                        onClick = { menuOpen = false; onDelete() },
                    )
                }
            }
        }
    }
}
/**
 * What production is allowed to do at this moment, counted down to the minute.
 *
 * Rounded up rather than down, so a window with seconds left still reads "1 min": a countdown that
 * shows zero while writes still go through is worse than no countdown.
 */
@Composable
private fun WriteAccessLine(access: WriteAccess) {
    // Nothing to say about a connection that is not production; the caller only asks about those,
    // and this keeps the when below honest about the four states that do have something to say.
    if (access is WriteAccess.Open) return
    val semantic = LocalSemanticColors.current
    val (text, color) = when (access) {
        is WriteAccess.Unlocked -> stringResource(
            R.string.write_unlock_remaining,
            ProductionPolicy.minutesLeft(access.remainingMillis),
        ) to semantic.warning

        WriteAccess.ReadOnly -> stringResource(R.string.write_unlock_read_only) to
            semantic.textSecondary

        WriteAccess.Locked -> stringResource(R.string.write_unlock_locked) to
            semantic.textSecondary

        WriteAccess.Expired -> stringResource(R.string.write_unlock_expired) to
            semantic.textSecondary

        WriteAccess.Open -> return
    }

    Text(text, style = MaterialTheme.typography.bodySmall, color = color)
}

@Composable
private fun StepProgress(tunnel: TunnelState, tunnelled: Boolean) {
    // A direct connection has no key to unlock and no SSH handshake, so those dots would be a lie.
    val order = if (tunnelled) {
        listOf(ConnectStep.KEY, ConnectStep.SSH, ConnectStep.MYSQL, ConnectStep.SCHEMA)
    } else {
        listOf(ConnectStep.MYSQL, ConnectStep.SCHEMA)
    }
    val current = when (tunnel) {
        is TunnelState.Unlocking -> ConnectStep.KEY
        is TunnelState.Connecting -> tunnel.step
        else -> null
    }
    val failedStep = (tunnel as? TunnelState.Failed)?.failure?.layer?.toStep()
    val completed = when {
        current != null -> order.takeWhile { it != current }.toSet()
        failedStep != null -> order.takeWhile { it != failedStep }.toSet()
        else -> emptySet()
    }
    StepIndicator(
        steps = order,
        completed = completed,
        current = current,
        failed = failedStep,
        labels = { step ->
            when (step) {
                ConnectStep.KEY -> stringResource(R.string.step_key)
                ConnectStep.SSH -> stringResource(R.string.step_ssh)
                ConnectStep.MYSQL -> stringResource(R.string.step_mysql)
                ConnectStep.SCHEMA -> stringResource(R.string.step_schema)
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}
/** `name · 1.2 MB`, or `name · copy missing` when the app has no copy of the file. */
@Composable
private fun fileLine(name: String, size: Long?): String =
    if (size == null) {
        stringResource(R.string.sqlite_card_missing, name)
    } else {
        stringResource(R.string.sqlite_card_size, name, LocaleFormat.byteSize(size, appLocale()))
    }
internal fun TunnelState?.label(): Int = when (this) {
    is TunnelState.Active -> R.string.state_active
    is TunnelState.Connecting -> R.string.state_connecting
    is TunnelState.Unlocking -> R.string.state_unlocking
    is TunnelState.Paused -> R.string.state_paused
    is TunnelState.Failed -> R.string.state_error
    else -> R.string.state_disconnected
}

private fun hu.laurel.sqlpulse.ssh.FailureLayer.toStep(): ConnectStep = when (this) {
    hu.laurel.sqlpulse.ssh.FailureLayer.KEY -> ConnectStep.KEY
    hu.laurel.sqlpulse.ssh.FailureLayer.SSH_AUTH,
    hu.laurel.sqlpulse.ssh.FailureLayer.SSH_NETWORK,
    hu.laurel.sqlpulse.ssh.FailureLayer.HOST_KEY,
    -> ConnectStep.SSH

    hu.laurel.sqlpulse.ssh.FailureLayer.MYSQL -> ConnectStep.MYSQL
    hu.laurel.sqlpulse.ssh.FailureLayer.LOCAL -> ConnectStep.KEY
}
