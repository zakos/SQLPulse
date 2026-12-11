package hu.laurel.sqlpulse.ui.server

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.sql.CellValue
import hu.laurel.sqlpulse.data.sql.ResultTable
import hu.laurel.sqlpulse.ui.grid.CellSelection
import hu.laurel.sqlpulse.ui.grid.asText
import hu.laurel.sqlpulse.ui.query.rememberSqlHighlighting
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.MonoStyles
import hu.laurel.sqlpulse.ui.theme.Shapes
import hu.laurel.sqlpulse.ui.theme.Spacing

/** Seconds a statement may run before its card is drawn as the one to look at. */
private const val LONG_RUNNING_SECONDS = 30L

@Composable
internal fun ProcessCards(
    table: ResultTable,
    onKill: (Long, String) -> Unit,
    onOpenInEditor: (String) -> Unit,
    killLabel: Int = R.string.server_kill,
) {
    val semantic = LocalSemanticColors.current
    fun column(name: String) = table.columns.indexOfFirst { it.label.equals(name, ignoreCase = true) }
    val idColumn = column("Id")
    val userColumn = column("User")
    val hostColumn = column("Host")
    val dbColumn = column("db")
    val timeColumn = column("Time")
    val stateColumn = column("State")
    val infoColumn = column("Info")
    val highlight = rememberSqlHighlighting()

    LazyColumn(
        contentPadding = PaddingValues(start = Spacing.l, end = Spacing.l, top = Spacing.m, bottom = Spacing.xl),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(table.rows) { row ->
            fun cell(index: Int) = row.getOrNull(index)?.takeIf { it !is CellValue.Null }?.asText()
            val id = cell(idColumn)?.toLongOrNull()
            val seconds = cell(timeColumn)?.toLongOrNull() ?: 0
            val long = seconds >= LONG_RUNNING_SECONDS
            val timeColour = when {
                long -> semantic.danger
                seconds >= 1 -> semantic.warning
                else -> semantic.textSecondary
            }
            val info = cell(infoColumn)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface, Shapes.card)
                    .border(1.dp, if (long) semantic.danger else semantic.hairline, Shapes.card)
                    .padding(horizontal = 14.dp, vertical = Spacing.m),
                verticalArrangement = Arrangement.spacedBy(Spacing.s),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Text("#${id ?: "?"}", style = MonoStyles.cell.copy(fontWeight = FontWeight.SemiBold))
                    Text(
                        listOfNotNull(cell(userColumn), cell(hostColumn)?.substringBefore(':')).joinToString("@"),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = semantic.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        stringResource(R.string.server_seconds, seconds),
                        style = MonoStyles.cell.copy(fontWeight = FontWeight.SemiBold),
                        color = timeColour,
                    )
                }
                if (info != null) {
                    Text(
                        highlight.annotate(info),
                        style = MonoStyles.cell.copy(fontSize = 12.sp),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.background, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = Spacing.s),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        listOfNotNull(cell(stateColumn), cell(dbColumn)).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = semantic.textSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    if (info != null) {
                        IconButton(onClick = { onOpenInEditor(info) }) {
                            Icon(
                                Icons.Default.Edit,
                                contentDescription = stringResource(R.string.server_open_in_editor),
                                tint = semantic.textSecondary,
                            )
                        }
                    }
                    if (id != null && info != null) {
                        OutlinedButton(
                            onClick = {
                                onKill(
                                    id,
                                    table.columns.indices.filter { it != idColumn }.joinToString("\n") { index ->
                                        "${table.columns[index].label}: ${row.getOrNull(index)?.asText().orEmpty()}"
                                    },
                                )
                            },
                            shape = Shapes.button,
                            border = BorderStroke(1.dp, semantic.danger.copy(alpha = 0.4f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = semantic.danger),
                            contentPadding = PaddingValues(horizontal = Spacing.m),
                            modifier = Modifier.height(40.dp),
                        ) {
                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(stringResource(killLabel), modifier = Modifier.padding(start = 6.dp))
                        }
                    }
                }
            }
        }
    }
}

/**
 * The process id of the tapped row, with the Info column as context.
 *
 * Any cell in the row works: what matters is the row, and picking the id out of it is less fiddly
 * than asking the user to hit one specific cell.
 */
internal fun CellSelection.toKillTarget(
    processes: hu.laurel.sqlpulse.data.sql.ResultTable,
): Pair<Long, String>? {
    val row = processes.rows.getOrNull(rowIndex) ?: return null
    // The tapped column when it is itself a thread id — on the lock-wait panel that is how the
    // blocking session, rather than the waiting one, gets ended. Otherwise the row's own Id.
    val tapped = processes.columns.indexOfFirst { it.label == column.label }
    val idIndex = tapped.takeIf {
        it >= 0 &&
            processes.columns[it].label.endsWith("id", ignoreCase = true) &&
            row.getOrNull(it)?.asText()?.toLongOrNull() != null
    } ?: processes.columns.indexOfFirst { it.label.equals("Id", ignoreCase = true) }
    if (idIndex < 0) return null
    val id = row.getOrNull(idIndex)?.asText()?.toLongOrNull() ?: return null
    val info = processes.columns.indices
        .filter { it != idIndex }
        .joinToString("\n") { index ->
            "${processes.columns[index].label}: ${row.getOrNull(index)?.asText().orEmpty()}"
        }
    return id to info
}
