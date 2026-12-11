package hu.laurel.sqlpulse.ui.schema

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.ui.components.AppMenu
import hu.laurel.sqlpulse.ui.components.AppMenuItem
import hu.laurel.sqlpulse.ui.components.BackButton
import hu.laurel.sqlpulse.data.connection.ConnectionEnvironment
import hu.laurel.sqlpulse.data.schema.ObjectKind
import hu.laurel.sqlpulse.data.sql.dialect.EngineFeature
import hu.laurel.sqlpulse.ui.components.PageWaitIndicator
import hu.laurel.sqlpulse.ui.components.PrimaryExtendedFab
import hu.laurel.sqlpulse.ui.components.rememberFabExpanded
import hu.laurel.sqlpulse.ui.engine.LocalEngineFeatures
import hu.laurel.sqlpulse.data.schema.SchemaRoutine
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.ui.components.ConnectionTitle
import hu.laurel.sqlpulse.ui.components.EmptyState
import hu.laurel.sqlpulse.ui.components.isWideWindow
import hu.laurel.sqlpulse.ui.copyToClipboard
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.Spacing
import hu.laurel.sqlpulse.ui.theme.sqlPulseTopBarColors

/**
 * Schema browser (§7.3): databases as chips, tables in a searchable list, one tap into the table
 * page. On a phone the tree is flat rather than nested — two levels are all MySQL has.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SchemaBrowserScreen(
    onBack: () -> Unit,
    onOpenTable: (database: String, table: String) -> Unit,
    onOpenQuery: () -> Unit,
    onOpenServer: () -> Unit,
    onOpenPulse: () -> Unit,
    onOpenMap: () -> Unit,
    onOpenSearch: () -> Unit = {},
    onOpenStorage: () -> Unit = {},
    viewModel: SchemaBrowserViewModel = hiltViewModel(),
    cacheViewModel: SchemaCacheMarkerViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val semantic = LocalSemanticColors.current

    // Which connection's cache the marker is reading. A lost session still knows its connection,
    // which is exactly the case the marker exists for.
    val connectionId = when (val session = state.session) {
        is SqlSessionState.Ready -> session.connection.id
        is SqlSessionState.Lost -> session.connection.id
        else -> null
    }
    val capturedAt by cacheViewModel.capturedAt.collectAsStateWithLifecycle()
    LaunchedEffect(connectionId, state.selectedDatabase) {
        cacheViewModel.watch(connectionId, state.selectedDatabase)
    }

    SchemaBrowserContent(
        state = state,
        capturedAt = capturedAt,
        actions = SchemaBrowserActions(
            onBack = onBack,
            onOpenTable = onOpenTable,
            onOpenQuery = onOpenQuery,
            onOpenServer = onOpenServer,
            onOpenPulse = onOpenPulse,
            onOpenMap = onOpenMap,
            onOpenSearch = onOpenSearch,
            onOpenStorage = onOpenStorage,
            onRefresh = viewModel::refresh,
            onSelectDatabase = viewModel::selectDatabase,
            onSelectObjectKind = viewModel::selectObjectKind,
            onFilter = viewModel::setFilter,
            onShowRoutine = viewModel::showRoutine,
            onDismissRoutine = viewModel::dismissRoutine,
        ),
    )
}

/** Everything the schema browser can ask for, so it can be drawn without its ViewModels. */
data class SchemaBrowserActions(
    val onBack: () -> Unit = {},
    val onOpenTable: (database: String, table: String) -> Unit = { _, _ -> },
    val onOpenQuery: () -> Unit = {},
    val onOpenServer: () -> Unit = {},
    val onOpenPulse: () -> Unit = {},
    val onOpenMap: () -> Unit = {},
    val onOpenSearch: () -> Unit = {},
    val onOpenStorage: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onSelectDatabase: (String) -> Unit = {},
    val onSelectObjectKind: (ObjectKind) -> Unit = {},
    val onFilter: (String) -> Unit = {},
    val onShowRoutine: (SchemaRoutine) -> Unit = {},
    val onDismissRoutine: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SchemaBrowserContent(
    state: SchemaBrowserUiState,
    capturedAt: Long?,
    actions: SchemaBrowserActions,
) {
    val semantic = LocalSemanticColors.current
    // Screens the live engine cannot back are not offered at all (MySQL has them all).
    val engine = LocalEngineFeatures.current
    val listState = rememberLazyListState()
    Scaffold(
        topBar = {
            TopAppBar(
                colors = sqlPulseTopBarColors(),
                title = {
                    val connection = when (val session = state.session) {
                        is SqlSessionState.Ready -> session.connection
                        is SqlSessionState.Lost -> session.connection
                        else -> null
                    }
                    ConnectionTitle(
                        name = connection?.name ?: stringResource(R.string.schema_title),
                        environment = ConnectionEnvironment.fromName(connection?.environment),
                        database = state.selectedDatabase,
                        databases = state.databases,
                        onSelectDatabase = actions.onSelectDatabase,
                        placeholder = stringResource(R.string.query_no_database),
                    )
                },
                navigationIcon = {
                    BackButton(onClick = actions.onBack)
                },
                actions = {
                    // Two icons at most: with more, the connection's name collapses to "m…" on a
                    // phone. Everything else is one tap further, with a label.
                    if (engine.has(EngineFeature.DATABASE_SEARCH)) {
                        IconButton(onClick = actions.onOpenSearch) {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = stringResource(R.string.dbsearch_open),
                            )
                        }
                    }
                    IconButton(onClick = actions.onRefresh) {
                        Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.refresh))
                    }
                    var overflowOpen by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { overflowOpen = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.storage_more))
                        }
                        AppMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                            @Composable
                            fun item(label: Int, icon: androidx.compose.ui.graphics.vector.ImageVector, go: () -> Unit) {
                                AppMenuItem(
                                    text = { Text(stringResource(label)) },
                                    leadingIcon = { Icon(icon, contentDescription = null) },
                                    onClick = {
                                        overflowOpen = false
                                        go()
                                    },
                                )
                            }
                            if (engine.has(EngineFeature.SCHEMA_MAP)) item(R.string.map_title, Icons.Default.AccountTree, actions.onOpenMap)
                            if (engine.has(EngineFeature.PULSE)) item(R.string.pulse_title, Icons.Default.MonitorHeart, actions.onOpenPulse)
                            if (engine.has(EngineFeature.SERVER_ACTIVITY)) item(R.string.server_title, Icons.Default.Dns, actions.onOpenServer)
                            if (engine.has(EngineFeature.STORAGE)) item(R.string.storage_title, Icons.Default.Storage, actions.onOpenStorage)
                        }
                    }
                },
            )
        },
        // Writing a query is what one comes to a schema for, so it is the one big button.
        floatingActionButton = {
            if (state.session is SqlSessionState.Ready) {
                PrimaryExtendedFab(
                    onClick = actions.onOpenQuery,
                    icon = { Icon(Icons.Default.Terminal, contentDescription = null) },
                    text = { Text(stringResource(R.string.query_title)) },
                    expanded = rememberFabExpanded(listState),
                )
            }
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            // Above everything, never inside the list: a marker that scrolls away is a marker
            // that was not read.
            SchemaCacheMarker(
                live = state.session is SqlSessionState.Ready,
                capturedAt = capturedAt,
                onRefresh = actions.onRefresh,
            )

            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                when {
                    // Without a session the placeholder is the whole screen — unless the cache
                    // has something, in which case the tables are browsable and the marker above
                    // is what says they are not live.
                    state.session !is SqlSessionState.Ready && state.databases.isEmpty() ->
                        SessionPlaceholder(state.session, actions.onBack)

                    else -> SchemaBody(
                        wide = isWideWindow(),
                        databases = state.databases,
                        selectedDatabase = state.selectedDatabase,
                        onSelectDatabase = actions.onSelectDatabase,
                    ) {
                        OutlinedTextField(
                            value = state.filter,
                            onValueChange = actions.onFilter,
                            placeholder = { Text(stringResource(R.string.schema_search)) },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            trailingIcon = if (state.filter.isNotEmpty()) {
                                {
                                    IconButton(onClick = { actions.onFilter("") }) {
                                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.schema_clear_filter))
                                    }
                                }
                            } else {
                                null
                            },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Spacing.l),
                        )

                        LazyRow(
                            contentPadding = PaddingValues(start = Spacing.l, end = Spacing.l, top = Spacing.m, bottom = Spacing.m),
                            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                        ) {
                            items(ObjectKind.entries.filter { engine.offers(it) }) { kind ->
                                FilterChip(
                                    selected = kind == state.objectKind,
                                    onClick = { actions.onSelectObjectKind(kind) },
                                    label = { Text(stringResource(kind.labelRes())) },
                                )
                            }
                        }
                        HorizontalDivider(color = semantic.hairline)

                        state.error?.takeIf { it.isNotBlank() }?.let {
                            Text(
                                text = it,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(Spacing.l),
                            )
                        }

                        if (state.loading) {
                            PageWaitIndicator()
                        }

                        if (state.isEmpty) {
                            EmptyState(
                                title = stringResource(state.objectKind.emptyTitleRes()),
                                body = stringResource(R.string.schema_no_tables_body),
                                actionLabel = stringResource(R.string.schema_clear_filter),
                                onAction = { actions.onFilter("") },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                state = listState,
                                // Room under the last row for the query button, folded or not.
                                contentPadding = PaddingValues(bottom = 112.dp),
                            ) {
                                when (state.objectKind) {
                                    ObjectKind.TABLES, ObjectKind.VIEWS ->
                                        items(state.visibleTables, key = { "${it.database}.${it.name}" }) { table ->
                                            TableRow(table) { actions.onOpenTable(table.database, table.name) }
                                            HorizontalDivider(color = semantic.hairline)
                                        }

                                    ObjectKind.ROUTINES ->
                                        items(state.visibleRoutines, key = { "${it.kind}.${it.name}" }) { routine ->
                                            ObjectRow(
                                                name = routine.name,
                                                detail = routine.comment,
                                                trailing = routine.returns
                                                    ?.let { stringResource(R.string.schema_returns, it) }
                                                    ?: stringResource(R.string.schema_procedure),
                                                onClick = { actions.onShowRoutine(routine) },
                                            )
                                            HorizontalDivider(color = semantic.hairline)
                                        }

                                    ObjectKind.TRIGGERS ->
                                        items(state.visibleTriggers, key = { it.name }) { trigger ->
                                            ObjectRow(
                                                name = trigger.name,
                                                detail = "${trigger.timing} ${trigger.event}",
                                                trailing = trigger.table,
                                                onClick = { actions.onOpenTable(state.selectedDatabase.orEmpty(), trigger.table) },
                                            )
                                            HorizontalDivider(color = semantic.hairline)
                                        }

                                    ObjectKind.EVENTS ->
                                        items(state.visibleEvents, key = { it.name }) { event ->
                                            ObjectRow(
                                                name = event.name,
                                                detail = event.schedule,
                                                trailing = event.status,
                                                onClick = null,
                                            )
                                            HorizontalDivider(color = semantic.hairline)
                                        }
                                }
                            }
                        }
                    }
                }

                state.routineDefinition?.let { definition ->
                    val context = LocalContext.current
                    RoutineSheet(
                        definition = definition,
                        onCopy = context::copyToClipboard,
                        onDismiss = actions.onDismissRoutine,
                    )
                }
            }
        }
    }
}
