package hu.laurel.sqlpulse.ui.schema

import hu.laurel.sqlpulse.ui.appLocale
import hu.laurel.sqlpulse.data.format.LocaleFormat
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.schema.ObjectKind
import hu.laurel.sqlpulse.data.schema.SchemaTable
import hu.laurel.sqlpulse.data.schema.TableKind
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.ui.components.EmptyState
import hu.laurel.sqlpulse.ui.explain
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.MonoStyles
import hu.laurel.sqlpulse.ui.theme.Spacing

/**
 * One column on a phone, two where there is room (research summary, §2.0).
 *
 * Wide, the databases move out of the chip row into a column of their own and stay visible while
 * the tables are read, which is the whole point of the extra width: switching database no longer
 * means scrolling a row of chips back into view.
 */
@Composable
internal fun SchemaBody(
    wide: Boolean,
    databases: List<String>,
    selectedDatabase: String?,
    onSelectDatabase: (String) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (wide) {
        Row(modifier = Modifier.fillMaxSize()) {
            LazyColumn(modifier = Modifier.width(DATABASE_COLUMN_WIDTH).fillMaxHeight()) {
                items(databases) { database ->
                    DatabaseRow(
                        name = database,
                        selected = database == selectedDatabase,
                        onClick = { onSelectDatabase(database) },
                    )
                }
            }
            VerticalDivider()
            Column(modifier = Modifier.weight(1f).fillMaxHeight(), content = content)
        }
    } else {
        // On a phone the database is picked in the title, so the list starts right away.
        Column(modifier = Modifier.fillMaxSize().padding(top = Spacing.xs)) {
            content()
        }
    }
}

@Composable
private fun DatabaseRow(name: String, selected: Boolean, onClick: () -> Unit) {
    val semantic = LocalSemanticColors.current
    Text(
        text = name,
        style = MonoStyles.cell,
        color = if (selected) MaterialTheme.colorScheme.primary else semantic.textSecondary,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = Spacing.l, vertical = Spacing.m),
    )
}

/** The routine's `SHOW CREATE`, or a line saying the body is not visible to this user. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RoutineSheet(
    definition: RoutineDefinition,
    onCopy: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberBottomSheetState(SheetValue.Hidden)) {
        Column(modifier = Modifier.fillMaxWidth().padding(Spacing.l)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = definition.routine.name,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                if (definition.sql.isNotBlank()) {
                    IconButton(onClick = { onCopy(definition.sql) }) {
                        Icon(
                            Icons.Default.ContentCopy,
                            contentDescription = stringResource(R.string.ddl_copy),
                        )
                    }
                }
            }
            if (definition.sql.isBlank()) {
                Text(
                    text = stringResource(R.string.schema_routine_hidden),
                    style = MaterialTheme.typography.bodyMedium,
                    color = LocalSemanticColors.current.textSecondary,
                )
            } else {
                Text(
                    text = definition.sql,
                    style = MonoStyles.cell,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                        .horizontalScroll(rememberScrollState()),
                )
            }
        }
    }
}

@StringRes
internal fun ObjectKind.labelRes(): Int = when (this) {
    ObjectKind.TABLES -> R.string.schema_tables
    ObjectKind.VIEWS -> R.string.schema_views
    ObjectKind.ROUTINES -> R.string.schema_routines
    ObjectKind.TRIGGERS -> R.string.schema_triggers
    ObjectKind.EVENTS -> R.string.schema_events
}

@StringRes
internal fun ObjectKind.emptyTitleRes(): Int = when (this) {
    ObjectKind.TABLES -> R.string.schema_no_tables_title
    ObjectKind.VIEWS -> R.string.schema_no_views_title
    ObjectKind.ROUTINES -> R.string.schema_no_routines_title
    ObjectKind.TRIGGERS -> R.string.schema_no_triggers_title
    ObjectKind.EVENTS -> R.string.schema_no_events_title
}

/** One line for a routine, trigger or event: name, what it does, and where it lives. */
@Composable
internal fun ObjectRow(name: String, detail: String?, trailing: String?, onClick: (() -> Unit)?) {
    val semantic = LocalSemanticColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = Spacing.l, vertical = Spacing.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(name, style = MonoStyles.cell)
            detail?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = semantic.textSecondary)
            }
        }
        trailing?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = semantic.textSecondary)
        }
    }
}

@Composable
internal fun TableRow(table: SchemaTable, onClick: () -> Unit) {
    val semantic = LocalSemanticColors.current
    val view = table.kind == TableKind.VIEW
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = Spacing.l, end = Spacing.m, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        Icon(
            if (view) Icons.Default.Visibility else Icons.Default.TableChart,
            contentDescription = null,
            tint = semantic.textSecondary,
            modifier = Modifier.size(18.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(table.name, style = MonoStyles.cell.copy(fontSize = 14.sp))
            // Engine under the name, the way the design reads a table: what it is, then how big.
            val detail = listOfNotNull(
                table.engine?.takeIf { !view },
                table.comment?.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            if (detail.isNotBlank()) {
                Text(detail, style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp), color = semantic.textSecondary)
            }
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = if (view) {
                    stringResource(R.string.schema_view)
                } else {
                    table.approximateRows?.let { "~" + LocaleFormat.compactCount(it, appLocale()) }.orEmpty()
                },
                style = MonoStyles.cellNumber.copy(fontSize = 12.sp),
                color = if (view) semantic.textSecondary else semantic.cellNumber,
            )
            // Size only for real tables: a view has none.
            table.totalBytes?.takeIf { !view }?.let {
                Text(
                    LocaleFormat.byteSize(it, appLocale()),
                    style = MonoStyles.cellNumber.copy(fontSize = 11.sp),
                    color = semantic.textSecondary,
                )
            }
        }
        Icon(
            Icons.Default.ChevronRight,
            contentDescription = null,
            tint = semantic.textSecondary.copy(alpha = 0.6f),
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
internal fun SessionPlaceholder(session: SqlSessionState, onBack: () -> Unit) {
    when (session) {
        is SqlSessionState.Opening -> Box(modifier = Modifier.fillMaxSize()) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        }

        is SqlSessionState.Failed -> EmptyState(
            title = stringResource(R.string.schema_no_session_title),
            body = session.failure?.let { LocalContext.current.explain(it) } ?: session.message,
            actionLabel = stringResource(R.string.cancel),
            onAction = onBack,
            modifier = Modifier.fillMaxSize(),
        )

        else -> EmptyState(
            title = stringResource(R.string.schema_no_session_title),
            body = stringResource(R.string.schema_no_session_body),
            actionLabel = stringResource(R.string.cancel),
            onAction = onBack,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** Wide enough for a database name, narrow enough to leave the tables the room. */
private val DATABASE_COLUMN_WIDTH = 200.dp
