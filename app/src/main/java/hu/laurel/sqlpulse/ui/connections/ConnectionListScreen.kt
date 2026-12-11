package hu.laurel.sqlpulse.ui.connections

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.connection.ConnectionEnvironment
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.ssh.TunnelState
import hu.laurel.sqlpulse.ui.components.EmptyState
import hu.laurel.sqlpulse.ui.components.PrimaryExtendedFab
import hu.laurel.sqlpulse.ui.components.rememberFabExpanded
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.Spacing
import hu.laurel.sqlpulse.ui.theme.sqlPulseTopBarColors
import kotlinx.coroutines.delay

/** Everything the connection list can ask for, so the list itself can be drawn without a ViewModel. */
data class ConnectionListActions(
    val onCreate: () -> Unit = {},
    val onEdit: (Long) -> Unit = {},
    val onOpenKeyStore: () -> Unit = {},
    val onOpenSchema: () -> Unit = {},
    val onOpenQuery: () -> Unit = {},
    val onOpenSettings: () -> Unit = {},
    val onOpenSchemaDiff: () -> Unit = {},
    val onConnect: (ConnectionEntity) -> Unit = {},
    val onConfirmConnect: () -> Unit = {},
    val onCancelConnect: () -> Unit = {},
    val onAcceptHostKey: () -> Unit = {},
    val onRejectHostKey: () -> Unit = {},
    val onUnlockWrites: (ConnectionEntity) -> Unit = {},
    val onLockWrites: (ConnectionEntity) -> Unit = {},
    val onDisconnect: () -> Unit = {},
    val onDuplicate: (ConnectionEntity) -> Unit = {},
    val onDelete: (ConnectionEntity) -> Unit = {},
)

/**
 * The launcher screen (§7.1). A card per connection; one tap starts the unlock and the tunnel, and
 * the card shows which of the four steps is running, because four different things can break.
 */
@Composable
fun ConnectionListScreen(
    onCreate: () -> Unit,
    onEdit: (Long) -> Unit,
    onOpenKeyStore: () -> Unit,
    onOpenSchema: () -> Unit,
    onOpenQuery: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSchemaDiff: () -> Unit = {},
    viewModel: ConnectionListViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val confirming by viewModel.confirming.collectAsStateWithLifecycle()
    val shortcut by viewModel.shortcutPending.collectAsStateWithLifecycle()

    // Composed only while unlocked, which is what makes a launcher shortcut wait for the unlock.
    LaunchedEffect(shortcut) { if (shortcut != null) viewModel.openShortcut() }

    // A write window is the one thing on this screen that changes without anybody touching it, so
    // the clock only ticks while one is open — and stops again the moment the last one closes.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.unlockedUntil.isNotEmpty()) {
        while (state.unlockedUntil.isNotEmpty()) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }

    ConnectionListContent(
        state = state,
        confirming = confirming,
        now = now,
        actions = ConnectionListActions(
            onCreate = onCreate,
            onEdit = onEdit,
            onOpenKeyStore = onOpenKeyStore,
            onOpenSchema = onOpenSchema,
            onOpenQuery = onOpenQuery,
            onOpenSettings = onOpenSettings,
            onOpenSchemaDiff = onOpenSchemaDiff,
            onConnect = viewModel::connect,
            onConfirmConnect = viewModel::confirmConnect,
            onCancelConnect = viewModel::cancelConnect,
            onAcceptHostKey = viewModel::acceptHostKey,
            onRejectHostKey = viewModel::rejectHostKey,
            onUnlockWrites = viewModel::unlockWrites,
            onLockWrites = viewModel::lockWrites,
            onDisconnect = viewModel::disconnect,
            onDuplicate = viewModel::duplicate,
            onDelete = viewModel::delete,
        ),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionListContent(
    state: ConnectionListUiState,
    confirming: ConnectionEntity?,
    now: Long,
    actions: ConnectionListActions,
) {
    var environmentFilter by rememberSaveable { mutableStateOf<String?>(null) }
    // Deleting takes the passwords, the pinned host key and the history with it: asked first.
    var deleting by remember { mutableStateOf<ConnectionEntity?>(null) }
    val listState = rememberLazyListState()

    Scaffold(
        topBar = {
            TopAppBar(
                colors = sqlPulseTopBarColors(),
                title = { Text(stringResource(R.string.connections_title)) },
                actions = {
                    if (state.tunnel is TunnelState.Active) {
                        IconButton(onClick = actions.onOpenQuery) {
                            Icon(Icons.Default.Code, contentDescription = stringResource(R.string.query_title))
                        }
                    }
                    // Comparing works from the stored schemas, so it needs no open connection —
                    // only something to compare, which one saved connection already is.
                    if (state.connections.isNotEmpty()) {
                        IconButton(onClick = actions.onOpenSchemaDiff) {
                            Icon(
                                Icons.AutoMirrored.Filled.CompareArrows,
                                contentDescription = stringResource(R.string.schemadiff_title),
                            )
                        }
                    }
                    IconButton(onClick = actions.onOpenKeyStore) {
                        Icon(Icons.Default.Key, contentDescription = stringResource(R.string.keys_title))
                    }
                    IconButton(onClick = actions.onOpenSettings) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = stringResource(R.string.settings_title),
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            if (state.connections.isNotEmpty()) {
                PrimaryExtendedFab(
                    onClick = actions.onCreate,
                    icon = { Icon(Icons.Default.Add, contentDescription = null) },
                    text = { Text(stringResource(R.string.connection_new)) },
                    expanded = rememberFabExpanded(listState),
                )
            }
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (state.connections.isEmpty()) {
                EmptyState(
                    title = stringResource(R.string.connections_empty_title),
                    body = stringResource(R.string.connections_empty_body),
                    actionLabel = stringResource(R.string.connections_empty_action),
                    onAction = actions.onCreate,
                    modifier = Modifier.align(Alignment.Center),
                )
            } else {
                // Filtering only means something once there is more than one environment to
                // choose between; with a single group the chips would be one button doing nothing.
                val shown = state.groups.filter { (environment, _) ->
                    environmentFilter == null || environment.name == environmentFilter
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    // Room at the bottom for the extended button, so it never covers the last card.
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = Spacing.l,
                        end = Spacing.l,
                        top = Spacing.xs,
                        bottom = 112.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(Spacing.m),
                ) {
                    if (state.showsGroupHeadings) {
                        item(key = "filters") {
                            EnvironmentFilters(
                                environments = state.groups.map { it.first },
                                total = state.connections.size,
                                selected = environmentFilter,
                                onSelect = { environmentFilter = it },
                            )
                        }
                    }
                    shown.forEach { (environment, connections) ->
                        // No headings: the chips above and the badge on every card already say which
                        // environment a card belongs to; the order still groups them.
                        items(connections, key = { it.id }) { connection ->
                            ConnectionCard(
                                connection = connection,
                                tunnel = state.tunnel.takeIf { it.connectionId == connection.id },
                                writeAccess = state.writeAccess(connection, now),
                                fileSize = state.fileSizes[connection.id],
                                now = now,
                                onUnlockWrites = { actions.onUnlockWrites(connection) },
                                onLockWrites = { actions.onLockWrites(connection) },
                                onClick = {
                                    // An already open connection goes straight to the schema;
                                    // disconnecting lives in the long-press menu and the notification.
                                    if (state.tunnel.connectionId == connection.id &&
                                        state.tunnel is TunnelState.Active
                                    ) {
                                        actions.onOpenSchema()
                                    } else {
                                        actions.onConnect(connection)
                                    }
                                },
                                connected = state.tunnel.connectionId == connection.id &&
                                    state.tunnel is TunnelState.Active,
                                onDisconnect = actions.onDisconnect,
                                onEdit = { actions.onEdit(connection.id) },
                                onDuplicate = { actions.onDuplicate(connection) },
                                onDelete = { deleting = connection },
                            )
                        }
                    }
                }
            }
        }

        confirming?.let { connection ->
            ProductionConfirmDialog(
                connection = connection,
                onConfirm = actions.onConfirmConnect,
                onCancel = actions.onCancelConnect,
            )
        }

        deleting?.let { connection ->
            ConnectionDeleteDialog(
                connection = connection,
                onConfirm = { deleting = null; actions.onDelete(connection) },
                onCancel = { deleting = null },
            )
        }

        state.hostKeyPrompt?.let { prompt ->
            HostKeyDialog(
                prompt = prompt,
                onAccept = actions.onAcceptHostKey,
                onReject = actions.onRejectHostKey,
            )
        }
    }
}


/**
 * One chip per environment present, plus "all". Selecting one narrows the list to that group;
 * the production chip carries the production colour, like everything else that means production.
 */
@Composable
private fun EnvironmentFilters(
    environments: List<ConnectionEnvironment>,
    total: Int,
    selected: String?,
    onSelect: (String?) -> Unit,
) {
    val semantic = LocalSemanticColors.current
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        FilterChip(
            selected = selected == null,
            onClick = { onSelect(null) },
            label = { Text(stringResource(R.string.connections_filter_all, total)) },
        )
        environments.forEach { environment ->
            val production = environment.isProduction
            FilterChip(
                selected = selected == environment.name,
                onClick = {
                    onSelect(if (selected == environment.name) null else environment.name)
                },
                label = { Text(stringResource(environment.label())) },
                leadingIcon = if (production) {
                    { Icon(Icons.Default.Shield, contentDescription = null, modifier = Modifier.size(16.dp)) }
                } else {
                    null
                },
                colors = if (production) {
                    FilterChipDefaults.filterChipColors(
                        labelColor = semantic.production,
                        iconColor = semantic.production,
                        selectedContainerColor = semantic.production.copy(alpha = 0.16f),
                        selectedLabelColor = semantic.production,
                        selectedLeadingIconColor = semantic.production,
                    )
                } else {
                    FilterChipDefaults.filterChipColors()
                },
            )
        }
    }
}
