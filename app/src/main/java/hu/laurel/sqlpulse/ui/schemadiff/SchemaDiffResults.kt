package hu.laurel.sqlpulse.ui.schemadiff

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.schema.DiffField
import hu.laurel.sqlpulse.data.schema.DiffStatus
import hu.laurel.sqlpulse.data.schema.FieldChange
import hu.laurel.sqlpulse.data.schema.ItemDiff
import hu.laurel.sqlpulse.data.schema.SchemaDiffResult
import hu.laurel.sqlpulse.data.schema.StructureGap
import hu.laurel.sqlpulse.data.schema.TableDiff
import hu.laurel.sqlpulse.data.schema.UncheckedTable
import hu.laurel.sqlpulse.ui.components.HairlineCard
import hu.laurel.sqlpulse.ui.components.InfoBadge
import hu.laurel.sqlpulse.ui.components.SectionCaption
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.MonoStyles
import hu.laurel.sqlpulse.ui.theme.Shapes
import hu.laurel.sqlpulse.ui.theme.Spacing

@Composable
internal fun Summary(result: SchemaDiffResult) {
    val semantic = LocalSemanticColors.current
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        // Each count carries its word as well as its colour.
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Stat("${result.onlyACount}", stringResource(R.string.schemadiff_stat_only_a), DiffStatus.ONLY_A.colour(), Modifier.weight(1f))
            Stat("${result.changedCount}", stringResource(R.string.schemadiff_stat_changed), DiffStatus.CHANGED.colour(), Modifier.weight(1f))
            Stat("${result.onlyBCount}", stringResource(R.string.schemadiff_stat_only_b), DiffStatus.ONLY_B.colour(), Modifier.weight(1f))
        }
        Text(
            stringResource(R.string.schemadiff_rest, result.identicalCount, result.unchecked.size),
            style = MaterialTheme.typography.bodySmall,
            color = semantic.textSecondary,
        )
    }
}

@Composable
private fun Stat(value: String, label: String, colour: Color, modifier: Modifier = Modifier) {
    val semantic = LocalSemanticColors.current
    Column(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surface, Shapes.button)
            .border(1.dp, semantic.hairline, Shapes.button)
            .padding(Spacing.m),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            value,
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
            color = colour,
        )
        Text(label, style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp), color = semantic.textSecondary)
    }
}

@Composable
internal fun TableCard(table: TableDiff, expanded: Boolean, onToggle: () -> Unit) {
    val semantic = LocalSemanticColors.current
    val expandable = table.status == DiffStatus.CHANGED
    HairlineCard {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (expandable) Modifier.clickable(onClick = onToggle) else Modifier)
                    .padding(horizontal = Spacing.m, vertical = Spacing.m),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.s),
            ) {
                StatusMark(table.status)
                Text(
                    table.name,
                    style = MonoStyles.cell.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (table.view) InfoBadge(stringResource(R.string.schemadiff_view), semantic.textSecondary)
                if (expandable) {
                    if (table.itemCount > 0) InfoBadge("${table.itemCount}", DiffStatus.CHANGED.colour())
                    Icon(
                        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = semantic.textSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            if (table.gap != StructureGap.NONE) {
                Text(
                    stringResource(table.gap.label()),
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.warning,
                    modifier = Modifier.padding(start = Spacing.m, end = Spacing.m, bottom = Spacing.s),
                )
            }
            if (expandable && expanded) {
                HorizontalDivider(color = semantic.hairline)
                Column(
                    modifier = Modifier.padding(horizontal = Spacing.m, vertical = Spacing.s),
                    verticalArrangement = Arrangement.spacedBy(Spacing.s),
                ) {
                    if (table.changes.isNotEmpty()) {
                        Section(R.string.schemadiff_section_table)
                        table.changes.forEach { Change(it) }
                    }
                    ItemSection(R.string.schemadiff_section_columns, table.columns)
                    ItemSection(R.string.schemadiff_section_indexes, table.indexes)
                    ItemSection(R.string.schemadiff_section_keys, table.foreignKeys)
                    ItemSection(R.string.schemadiff2_section_checks, table.checks)
                }
            }
        }
    }
}

@Composable
private fun Section(@StringRes title: Int) {
    SectionCaption(stringResource(title), modifier = Modifier.padding(top = Spacing.xs))
}

@Composable
private fun ItemSection(@StringRes title: Int, items: List<ItemDiff>) {
    if (items.isEmpty()) return
    Section(title)
    items.forEach { ItemRow(it) }
}

@Composable
private fun ItemRow(item: ItemDiff) {
    val semantic = LocalSemanticColors.current
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        StatusMark(item.status, small = true)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(item.name, style = MonoStyles.cell.copy(fontWeight = FontWeight.Medium))
            item.summary?.let {
                Text(it, style = MonoStyles.cell.copy(fontSize = 12.sp), color = semantic.textSecondary)
            }
            item.changes.forEach { Change(it) }
        }
    }
}

/** One property as each side has it: the label, then A's value over B's. */
@Composable
private fun Change(change: FieldChange) {
    val semantic = LocalSemanticColors.current
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Text(
            stringResource(change.field.label()),
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
            color = semantic.textSecondary,
            modifier = Modifier.width(76.dp),
        )
        // A view or trigger body is long: only the stretch around the first difference arrives here.
        Column(modifier = Modifier.weight(1f)) {
            SideValue(DiffSide.A, change.a)
            SideValue(DiffSide.B, change.b)
        }
    }
}

/** Triggers that differ, one row each: `table.name`, what it fires on, and what changed. */
@Composable
internal fun TriggerCard(triggers: List<ItemDiff>) {
    HairlineCard {
        Column(modifier = Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            triggers.forEach { ItemRow(it) }
        }
    }
}

@Composable
private fun SideValue(side: DiffSide, value: String?) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(side.name, style = MonoStyles.cell.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold), color = side.colour())
        Text(
            value ?: "—",
            style = MonoStyles.cell.copy(fontSize = 12.sp),
            color = if (value == null) LocalSemanticColors.current.textSecondary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** The status as a letter in its colour — A, B, or ≠ — with the words for TalkBack. */
@Composable
private fun StatusMark(status: DiffStatus, small: Boolean = false) {
    val colour = status.colour()
    val description = stringResource(
        when (status) {
            DiffStatus.ONLY_A -> R.string.schemadiff_status_only_a
            DiffStatus.ONLY_B -> R.string.schemadiff_status_only_b
            DiffStatus.CHANGED -> R.string.schemadiff_status_changed
        },
    )
    Box(
        modifier = Modifier
            .size(if (small) 18.dp else 22.dp)
            .background(colour.copy(alpha = 0.16f), RoundedCornerShape(6.dp))
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            when (status) {
                DiffStatus.ONLY_A -> "A"
                DiffStatus.ONLY_B -> "B"
                DiffStatus.CHANGED -> "≠"
            },
            style = MonoStyles.cell.copy(fontSize = if (small) 11.sp else 12.sp, fontWeight = FontWeight.Bold),
            color = colour,
        )
    }
}

@Composable
internal fun UncheckedCard(tables: List<UncheckedTable>) {
    val semantic = LocalSemanticColors.current
    HairlineCard {
        Column(modifier = Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            tables.forEach { table ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Text(
                        table.name,
                        style = MonoStyles.cell,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        stringResource(table.gap.label()),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = semantic.textSecondary,
                    )
                }
            }
        }
    }
}

@Composable
internal fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = LocalSemanticColors.current.textSecondary)
}

// --------------------------------------------------------------------------- labels and colours

/**
 * A is green and B is red, the way the snapshot diff colours added and removed rows: read A as
 * the newer side (typically dev) and B as what it is held against (typically production).
 */
@Composable
internal fun DiffStatus.colour(): Color = when (this) {
    DiffStatus.ONLY_A -> LocalSemanticColors.current.success
    DiffStatus.ONLY_B -> LocalSemanticColors.current.danger
    DiffStatus.CHANGED -> LocalSemanticColors.current.warning
}

@Composable
internal fun DiffSide.colour(): Color = when (this) {
    DiffSide.A -> DiffStatus.ONLY_A.colour()
    DiffSide.B -> DiffStatus.ONLY_B.colour()
}

@StringRes
internal fun StructureGap.triggerLabel(): Int = when (this) {
    StructureGap.MISSING_A -> R.string.schemadiff2_triggers_gap_a
    StructureGap.MISSING_B -> R.string.schemadiff2_triggers_gap_b
    StructureGap.MISSING_BOTH, StructureGap.NONE -> R.string.schemadiff2_triggers_gap_both
}

@StringRes
internal fun StructureGap.label(): Int = when (this) {
    StructureGap.MISSING_A -> R.string.schemadiff_gap_a
    StructureGap.MISSING_B -> R.string.schemadiff_gap_b
    StructureGap.MISSING_BOTH, StructureGap.NONE -> R.string.schemadiff_gap_both
}

@StringRes
internal fun DiffField.label(): Int = when (this) {
    DiffField.NAME -> R.string.schemadiff_field_name
    DiffField.KIND -> R.string.schemadiff_field_kind
    DiffField.ENGINE -> R.string.schemadiff_field_engine
    DiffField.COLLATION -> R.string.schemadiff_field_collation
    DiffField.COMMENT -> R.string.schemadiff_field_comment
    DiffField.TYPE -> R.string.schemadiff_field_type
    DiffField.NULLABLE -> R.string.schemadiff_field_nullable
    DiffField.DEFAULT -> R.string.schemadiff_field_default
    DiffField.EXTRA -> R.string.schemadiff_field_extra
    DiffField.POSITION -> R.string.schemadiff_field_position
    DiffField.UNIQUE -> R.string.schemadiff_field_unique
    DiffField.COLUMNS -> R.string.schemadiff_field_columns
    DiffField.REFERENCES -> R.string.schemadiff_field_references
    DiffField.DEFINITION -> R.string.schemadiff_field_definition
    DiffField.ON_DELETE -> R.string.schemadiff2_field_on_delete
    DiffField.ON_UPDATE -> R.string.schemadiff2_field_on_update
    DiffField.EXPRESSION -> R.string.schemadiff2_field_expression
    DiffField.ENFORCED -> R.string.schemadiff2_field_enforced
    DiffField.TIMING -> R.string.schemadiff2_field_timing
    DiffField.EVENT -> R.string.schemadiff2_field_event
    DiffField.TABLE -> R.string.schemadiff2_field_table
}
