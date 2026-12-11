package hu.laurel.sqlpulse.ui.schema

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.schema.CheckConstraint
import hu.laurel.sqlpulse.data.schema.ForeignKey
import hu.laurel.sqlpulse.data.schema.GeneratedKind
import hu.laurel.sqlpulse.data.schema.SchemaColumn
import hu.laurel.sqlpulse.data.schema.SchemaExtras
import hu.laurel.sqlpulse.data.schema.SchemaIndex
import hu.laurel.sqlpulse.data.schema.TablePartition
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.MonoStyles
import hu.laurel.sqlpulse.ui.theme.Spacing
import hu.laurel.sqlpulse.ui.components.pluralQuantity

/**
 * One column, and everything about it that fits on two lines.
 *
 * A generated column is marked beside its name rather than inside the type line, because it is
 * the one property here that changes what writing to the column means: it cannot be written to at
 * all. Its expression follows on a line of its own, shortened — the whole of it is in the DDL tab.
 */
@Composable
internal fun ColumnRow(column: SchemaColumn, tableCollation: String?, foreignKey: ForeignKey?) {
    val semantic = LocalSemanticColors.current
    val generated = column.generatedKind
    val collation = SchemaExtras.columnCollation(tableCollation, column.collation)
    // As in the design: a mark for what the column is to the table — key, link, computed — then
    // its name with its type beside it, and the rules under it.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.l, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        val mark = when {
            column.isPrimaryKey -> Triple(Icons.Default.Key, semantic.warning, R.string.structure_primary_key)
            foreignKey != null -> Triple(Icons.Default.Link, MaterialTheme.colorScheme.primary, R.string.structure_foreign_key)
            generated != null -> Triple(Icons.Default.Bolt, semantic.cellDate, R.string.structure_generated)
            else -> null
        }
        Box(modifier = Modifier.padding(top = 2.dp).size(16.dp)) {
            mark?.let { (icon, tint, label) ->
                Icon(icon, contentDescription = stringResource(label), tint = tint, modifier = Modifier.size(16.dp))
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.Bottom) {
                Text(column.name, style = MonoStyles.cell.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium))
                Text(
                    column.typeName,
                    style = MonoStyles.cell.copy(fontSize = 12.sp),
                    color = semantic.cellDate,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // The empty string must not read as "no default": it is shown as '' in mono, an explicit
            // NULL default as NULL, and a column without any default says nothing about one.
            val defaultLabel = stringResource(R.string.structure_default_label)
            val monoDefault = MonoStyles.cell.toSpanStyle().copy(fontSize = 12.sp)
            Text(
                text = buildAnnotatedString {
                    append(if (column.nullable) "NULL" else "NOT NULL")
                    column.defaultValue?.let { value ->
                        append(" · $defaultLabel ")
                        withStyle(monoDefault) {
                            append(
                                when {
                                    value.isEmpty() -> "''"
                                    value.equals("NULL", ignoreCase = true) -> "NULL"
                                    else -> value
                                },
                            )
                        }
                    }
                },
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = semantic.textSecondary,
            )
            // AUTO_INCREMENT and the like, but not a generated column's marker: that has its own line.
            column.extra?.takeIf { it.isNotBlank() && generated == null }?.let {
                Text(it.uppercase(), style = MonoStyles.cell.copy(fontSize = 12.sp), color = MaterialTheme.colorScheme.primary)
            }
            foreignKey?.let { fk ->
                Text(
                    text = buildString {
                        append("→ ${fk.referencedTable}.${fk.referencedColumn}")
                        fk.onDelete?.let { append(" · ON DELETE $it") }
                    },
                    style = MonoStyles.cell.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (generated != null) {
                Text(
                    text = buildString {
                        append("GENERATED")
                        column.generationExpression?.let { append(": ${SchemaExtras.shorten(it)}") }
                        append(" · ")
                        append(if (generated == GeneratedKind.STORED) "STORED" else "VIRTUAL")
                    },
                    style = MonoStyles.cell.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            // Only where it differs from the table's: a column collating differently is what
            // silently breaks a join, and it is invisible unless it is said out loud.
            collation?.let {
                Text(
                    text = stringResource(R.string.structure_collation_column, it),
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.warning,
                )
            }
        }
    }
}

/** The table's default collation, shown once above the columns. */
@Composable
internal fun TableCollationRow(collation: String) {
    val semantic = LocalSemanticColors.current
    Text(
        text = stringResource(R.string.structure_collation_table, collation),
        style = MaterialTheme.typography.bodySmall,
        color = semantic.textSecondary,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.s),
    )
}

/**
 * One CHECK constraint: its name, its condition, and whether the server actually applies it.
 *
 * A `NOT ENFORCED` constraint is called out in the warning colour, because it reads as protection
 * in the DDL and is none: the rows it forbids go in anyway.
 */
@Composable
internal fun CheckRow(check: CheckConstraint) {
    val semantic = LocalSemanticColors.current
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.s)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Text(check.name, style = MonoStyles.cell)
            if (!check.enforced) {
                Text(
                    text = stringResource(R.string.structure_check_not_enforced),
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.warning,
                )
            }
        }
        check.expression?.let {
            Text(
                text = SchemaExtras.shorten(it),
                style = MaterialTheme.typography.bodySmall,
                color = semantic.textSecondary,
            )
        }
    }
}

/** How the table is cut up, and how many rows the server thinks are in the pieces together. */
@Composable
internal fun PartitionSummaryRow(partitions: List<TablePartition>) {
    val semantic = LocalSemanticColors.current
    val total = SchemaExtras.partitionRowTotal(partitions)
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.s)) {
        SchemaExtras.partitionSummary(partitions)?.let {
            Text(text = it, style = MonoStyles.cell)
        }
        Text(
            text = buildList {
                add(stringResource(R.string.structure_partition_count, partitions.size))
                total?.let { add(pluralStringResource(R.plurals.structure_partition_total_rows, it.pluralQuantity(), it)) }
            }.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = semantic.textSecondary,
        )
    }
}

/**
 * One partition, with the rows the server estimates are in it.
 *
 * The per-partition estimate is the point of the list: it is how an unbalanced partitioning —
 * every row in one piece, the rest empty — becomes visible.
 */
@Composable
internal fun PartitionRow(partition: TablePartition) {
    val semantic = LocalSemanticColors.current
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.s)) {
        Text(
            text = partition.subName?.let { "${partition.name} / $it" } ?: partition.name,
            style = MonoStyles.cell,
        )
        partition.approximateRows?.let {
            Text(
                text = pluralStringResource(R.plurals.schema_rows_approx, it.pluralQuantity(), it),
                style = MaterialTheme.typography.bodySmall,
                color = semantic.textSecondary,
            )
        }
    }
}

@Composable
internal fun IndexRow(index: SchemaIndex) {
    val semantic = LocalSemanticColors.current
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.s)) {
        Text(index.name, style = MonoStyles.cell)
        Text(
            text = index.columns.joinToString(", ") + if (index.unique) " · UNIQUE" else "",
            style = MaterialTheme.typography.bodySmall,
            color = semantic.textSecondary,
        )
    }
}

@Composable
internal fun ForeignKeyRow(foreignKey: ForeignKey, onClick: () -> Unit) {
    val semantic = LocalSemanticColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = Spacing.l, vertical = Spacing.s),
    ) {
        Text(foreignKey.column, style = MonoStyles.cell)
        Text(
            text = "→ ${foreignKey.referencedTable}.${foreignKey.referencedColumn}",
            style = MaterialTheme.typography.bodySmall,
            color = semantic.textSecondary,
        )
        // Only the rules that do something: RESTRICT and NO ACTION are what every key without a
        // declared rule does, and printing them under each one would hide the CASCADE.
        foreignKey.ruleSummary?.let { rules ->
            Text(
                text = rules,
                style = MaterialTheme.typography.bodySmall,
                color = semantic.warning,
            )
        }
    }
}
