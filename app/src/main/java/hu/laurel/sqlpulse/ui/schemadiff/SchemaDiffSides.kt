package hu.laurel.sqlpulse.ui.schemadiff

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.schema.CacheAgeUnit
import hu.laurel.sqlpulse.data.schema.SchemaCache
import hu.laurel.sqlpulse.ui.components.ColorRail
import hu.laurel.sqlpulse.ui.components.HairlineCard
import hu.laurel.sqlpulse.ui.components.InfoBadge
import hu.laurel.sqlpulse.ui.components.StatusDot
import hu.laurel.sqlpulse.ui.theme.ConnectionColor
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.MonoStyles
import hu.laurel.sqlpulse.ui.theme.Spacing

@Composable
internal fun SideCard(side: DiffSide, state: SchemaDiffUiState, controller: SchemaDiffController) {
    val semantic = LocalSemanticColors.current
    val current = state.side(side)
    val connection = state.connection(current.connectionId)
    val live = state.isLive(side)

    HairlineCard {
        Row(modifier = Modifier.height(IntrinsicSize.Min)) {
            ColorRail(ConnectionColor.fromName(connection?.color).value)
            Column(
                modifier = Modifier.weight(1f).padding(horizontal = Spacing.m, vertical = Spacing.m),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    SideLetter(side)
                    Picker(
                        text = connection?.name ?: stringResource(R.string.schemadiff_pick),
                        options = state.connections.map { it.id to it.name },
                        onPick = { controller.selectConnection(side, it) },
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    if (connection != null) {
                        if (live) {
                            StatusDot(color = semantic.success, label = stringResource(R.string.schemadiff_live))
                        } else {
                            InfoBadge(stringResource(R.string.schemadiff_offline), semantic.textSecondary)
                        }
                    }
                }
                if (connection != null) {
                    if (current.databases.isEmpty() && !current.loading && current.database == null) {
                        Text(
                            stringResource(R.string.schemadiff_no_databases),
                            style = MaterialTheme.typography.bodySmall,
                            color = semantic.textSecondary,
                        )
                    } else {
                        Picker(
                            text = current.database ?: stringResource(R.string.schemadiff_pick),
                            options = current.databases.map { it to it },
                            onPick = { controller.selectDatabase(side, it) },
                            style = MonoStyles.cell.copy(fontSize = 14.sp),
                        )
                    }
                }
                CaptureLines(current, state.now)
                current.progress?.let { (done, total) ->
                    LinearProgressIndicator(
                        progress = { if (total == 0) 0f else done.toFloat() / total },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(R.string.schemadiff_refreshing, done, total),
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.textSecondary,
                    )
                }
                if (current.refreshFailed) {
                    Text(
                        stringResource(R.string.schemadiff_refresh_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.danger,
                    )
                }
                // Only the side with the open session can be read again; the other one is what it is.
                if (live && current.database != null && current.progress == null) {
                    TextButton(
                        onClick = { controller.refresh(side) },
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(Spacing.xs))
                        Text(stringResource(R.string.schemadiff_refresh))
                    }
                }
            }
        }
    }
}

/** When the side was captured and how much of it — the comparison is only as good as these. */
@Composable
private fun CaptureLines(current: SchemaDiffSideState, now: Long) {
    val semantic = LocalSemanticColors.current
    val capture = current.capture ?: return
    val takenAt = capture.tablesCapturedAt
    if (takenAt == null) {
        Text(
            stringResource(R.string.schemadiff_never_listed),
            style = MaterialTheme.typography.bodySmall,
            color = semantic.warning,
        )
        return
    }
    val stale = SchemaCache.isStale(takenAt, now)
    Text(
        stringResource(R.string.schemadiff_taken, ageText(takenAt, now)) + " · " +
            stringResource(R.string.schemadiff_coverage, capture.tableCount, capture.structuresCaptured),
        style = MaterialTheme.typography.bodySmall,
        color = if (stale) semantic.warning else semantic.textSecondary,
    )
    capture.oldestStructureAt?.let { oldest ->
        Text(
            stringResource(R.string.schemadiff_oldest, ageText(oldest, now)),
            style = MaterialTheme.typography.bodySmall,
            color = if (SchemaCache.isStale(oldest, now)) semantic.warning else semantic.textSecondary,
        )
    }
}

@Composable
private fun ageText(at: Long, now: Long): String {
    val age = SchemaCache.age(at, now)
    return when (age.unit) {
        CacheAgeUnit.JUST_NOW -> stringResource(R.string.cache_taken_just_now)
        CacheAgeUnit.MINUTES -> pluralStringResource(R.plurals.cache_taken_minutes, age.count, age.count)
        CacheAgeUnit.HOURS -> pluralStringResource(R.plurals.cache_taken_hours, age.count, age.count)
        CacheAgeUnit.DAYS -> pluralStringResource(R.plurals.cache_taken_days, age.count, age.count)
    }
}

/** The letter in a tinted square that the summary and every row refer back to. */
@Composable
private fun SideLetter(side: DiffSide) {
    val colour = side.colour()
    Box(
        modifier = Modifier
            .size(26.dp)
            .background(colour.copy(alpha = 0.16f), RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(side.name, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold), color = colour)
    }
}

/** A value with a drop-down arrow that opens the list it was chosen from. */
@Composable
private fun <T> Picker(
    text: String,
    options: List<Pair<T, String>>,
    onPick: (T) -> Unit,
    style: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = options.isNotEmpty()) { open = true }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Icon(
                Icons.Default.ArrowDropDown,
                contentDescription = null,
                tint = LocalSemanticColors.current.textSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, label) ->
                DropdownMenuItem(
                    text = { Text(label, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    onClick = {
                        open = false
                        onPick(value)
                    },
                )
            }
        }
    }
}

@Composable
internal fun Options(state: SchemaDiffUiState, controller: SchemaDiffController) {
    val options = state.options
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        FilterChip(
            selected = options.ignoreIdentifierCase,
            onClick = { controller.setOptions(options.copy(ignoreIdentifierCase = !options.ignoreIdentifierCase)) },
            label = { Text(stringResource(R.string.schemadiff_opt_case)) },
        )
        FilterChip(
            selected = options.ignoreCharset,
            onClick = { controller.setOptions(options.copy(ignoreCharset = !options.ignoreCharset)) },
            label = { Text(stringResource(R.string.schemadiff_opt_charset)) },
        )
        FilterChip(
            selected = options.ignoreComments,
            onClick = { controller.setOptions(options.copy(ignoreComments = !options.ignoreComments)) },
            label = { Text(stringResource(R.string.schemadiff_opt_comments)) },
        )
        FilterChip(
            selected = options.compareColumnOrder,
            onClick = { controller.setOptions(options.copy(compareColumnOrder = !options.compareColumnOrder)) },
            label = { Text(stringResource(R.string.schemadiff_opt_order)) },
        )
    }
}
