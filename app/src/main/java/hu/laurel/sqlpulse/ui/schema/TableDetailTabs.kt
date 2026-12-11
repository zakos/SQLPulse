package hu.laurel.sqlpulse.ui.schema

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.schema.TableStructure
import hu.laurel.sqlpulse.data.sql.ColumnFilter
import hu.laurel.sqlpulse.ui.components.SectionCaption
import hu.laurel.sqlpulse.ui.copyToClipboard
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.MonoStyles
import hu.laurel.sqlpulse.ui.theme.Shapes
import hu.laurel.sqlpulse.ui.theme.Spacing

/** The Structure tab: columns, indexes, foreign keys, checks and partitions, in that order. */
@Composable
internal fun StructureTab(structure: TableStructure, onOpenTable: (database: String, table: String) -> Unit) {
    val semantic = LocalSemanticColors.current
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        // The table's own collation sits above the columns, because it is what a
        // column's collation is read against: only the columns that differ from
        // it carry a collation of their own.
        structure.collation?.let { collation ->
            item { TableCollationRow(collation) }
        }
        items(structure.columns, key = { "column:" + it.name }) { column ->
            ColumnRow(
                column,
                structure.collation,
                structure.foreignKeys.firstOrNull { it.column == column.name },
            )
            HorizontalDivider(color = semantic.hairline)
        }
        if (structure.indexes.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.structure_indexes)) }
            items(structure.indexes, key = { "index:" + it.name }) { IndexRow(it) }
        }
        if (structure.foreignKeys.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.structure_foreign_keys)) }
            items(structure.foreignKeys, key = { "fk:" + it.constraintName + it.column }) { fk ->
                // §7.3: touching a foreign key jumps to the referenced table.
                ForeignKeyRow(fk) { onOpenTable(fk.referencedDatabase, fk.referencedTable) }
            }
        }
        // A server without CHECK constraints reports none, which looks exactly
        // like a table that declares none — so the section simply does not
        // appear, rather than claiming anything either way.
        if (structure.checks.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.structure_checks)) }
            items(structure.checks, key = { "check:" + it.name }) { CheckRow(it) }
        }
        if (structure.partitioned) {
            item { SectionHeader(stringResource(R.string.structure_partitions)) }
            item { PartitionSummaryRow(structure.partitions) }
            items(
                structure.partitions,
                key = { "partition:" + it.name + "/" + it.subName.orEmpty() },
            ) { PartitionRow(it) }
        }
        if (structure.primaryKey.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.structure_no_primary_key),
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.warning,
                    modifier = Modifier.padding(Spacing.l),
                )
            }
        }
    }
}

/** The DDL tab: the table's CREATE statement, unwrapped, with a copy button. */
@Composable
internal fun DdlTab(ddl: String) {
    val context = LocalContext.current
    val semantic = LocalSemanticColors.current
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l),
            horizontalArrangement = Arrangement.End,
        ) {
            IconButton(onClick = { context.copyToClipboard(ddl) }) {
                Icon(
                    Icons.Default.ContentCopy,
                    contentDescription = stringResource(R.string.ddl_copy),
                )
            }
        }
        // Code is not wrapped: a wrapped CREATE TABLE stops being readable as one.
        // The scroll is horizontal, with a thumb so it is visible that there is more.
        val hScroll = rememberScrollState()
        val thumb = semantic.textSecondary.copy(alpha = 0.5f)
        Text(
            text = ddl,
            style = MonoStyles.cell,
            softWrap = false,
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    drawContent()
                    val total = hScroll.maxValue + size.width
                    if (hScroll.maxValue > 0) {
                        val w = size.width * size.width / total
                        val x = (size.width - w) * hScroll.value / hScroll.maxValue
                        drawRoundRect(
                            thumb,
                            topLeft = androidx.compose.ui.geometry.Offset(x, size.height - 6.dp.toPx()),
                            size = androidx.compose.ui.geometry.Size(w, 3.dp.toPx()),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()),
                        )
                    }
                }
                .verticalScroll(rememberScrollState())
                .horizontalScroll(hScroll)
                .padding(Spacing.l),
        )
    }
}

/**
 * Quick search on one column (§7.1: "filter on a column" is the first thing the fast-lookup flow
 * asks for). The filter runs on the server, so it searches the whole table, not the loaded page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilterBar(
    columns: List<String>,
    filter: ColumnFilter?,
    onFilter: (String?, String) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var text by remember(filter?.column) { mutableStateOf(filter?.contains.orEmpty()) }
    val column = filter?.column ?: columns.firstOrNull() ?: return

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.s)) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        Box {
            OutlinedButton(onClick = { menuOpen = true }, shape = Shapes.button) {
                Text(column, style = MonoStyles.cell, maxLines = 1)
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                columns.forEach { candidate ->
                    DropdownMenuItem(
                        text = { Text(candidate, style = MonoStyles.cell) },
                        onClick = {
                            menuOpen = false
                            onFilter(candidate, text)
                        },
                    )
                }
            }
        }
        OutlinedTextField(
            value = text,
            onValueChange = {
                text = it
                onFilter(column, it)
            },
            label = {
                Text(stringResource(if (filter?.exact == true) R.string.filter_equals else R.string.filter_contains))
            },
            singleLine = true,
            trailingIcon = {
                if (text.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            text = ""
                            onFilter(null, "")
                        },
                    ) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.schema_clear_filter))
                    }
                }
            },
            modifier = Modifier.weight(1f),
        )
    }
    // A hit on a composite key narrows on more than the box shows; say so rather than hide it.
    if (filter != null && filter.also.isNotEmpty()) {
        Text(
            text = stringResource(
                R.string.filter_also,
                filter.also.joinToString(", ") { (name, value) -> "$name = $value" },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = LocalSemanticColors.current.textSecondary,
            modifier = Modifier.padding(top = Spacing.xs),
        )
    }
    }
}

@Composable
private fun SectionHeader(title: String) {
    SectionCaption(
        text = title,
        modifier = Modifier.padding(start = Spacing.l, top = Spacing.xl, bottom = Spacing.s),
    )
}
