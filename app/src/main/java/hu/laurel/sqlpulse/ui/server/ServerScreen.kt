package hu.laurel.sqlpulse.ui.server

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.ui.components.BackButton
import hu.laurel.sqlpulse.data.schema.ServerFactView
import hu.laurel.sqlpulse.ui.components.EmptyState
import hu.laurel.sqlpulse.ui.components.HairlineCard
import hu.laurel.sqlpulse.ui.diagnostics.DiagnosticsDialog
import hu.laurel.sqlpulse.ui.grid.ResultGrid
import hu.laurel.sqlpulse.ui.grid.asText
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.MonoStyles
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import hu.laurel.sqlpulse.data.sql.dialect.EngineFeature
import hu.laurel.sqlpulse.data.sql.dialect.KillAction
import hu.laurel.sqlpulse.ui.engine.LocalEngineFeatures
import hu.laurel.sqlpulse.ui.theme.Spacing
import hu.laurel.sqlpulse.ui.theme.sqlPulseTopBarColors

/**
 * Server screen: what is running right now, and a short overview (§3, DBA role).
 *
 * Tapping a process id offers to end that statement. It sends `KILL QUERY`, which stops the
 * statement and leaves the connection in place.
 */
@Composable
fun ServerScreen(
    onBack: () -> Unit,
    onOpenQuery: () -> Unit,
    viewModel: ServerViewModel = hiltViewModel(),
) {
    ServerScreenContent(
        onBack = onBack,
        viewModel = viewModel,
        // The statement goes to the editor as text in a new tab; nothing is run on the way.
        onOpenInEditor = { sql ->
            viewModel.openInEditor(sql)
            onOpenQuery()
        },
    )
}

/** The screen itself, drawn from whatever [ServerController] it is handed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerScreenContent(
    onBack: () -> Unit,
    viewModel: ServerController,
    onOpenInEditor: (String) -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val semantic = LocalSemanticColors.current
    val engine = LocalEngineFeatures.current
    // Only the panels this engine has: replication and the slow list are features, not baseline.
    val panels = ServerPanel.entries.filter { panel ->
        when (panel) {
            ServerPanel.REPLICATION -> engine.has(EngineFeature.REPLICATION)
            ServerPanel.SLOW -> engine.has(EngineFeature.SLOW_QUERIES)
            else -> true
        }
    }
    var killTarget by remember { mutableStateOf<Pair<Long, String>?>(null) }
    // The diagnostics report lives here because this is where somebody stands when something is
    // wrong with the server, and because it is read once and copied rather than navigated to.
    var showDiagnostics by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = sqlPulseTopBarColors(),
                title = { Text(stringResource(R.string.server_title)) },
                navigationIcon = {
                    BackButton(onClick = onBack)
                },
                actions = {
                    // Not tied to a live session: a report about a connection that will not open
                    // is the one somebody most wants to send.
                    IconButton(onClick = { showDiagnostics = true }) {
                        Icon(
                            Icons.Default.BugReport,
                            contentDescription = stringResource(R.string.diag_open),
                        )
                    }
                    IconButton(onClick = viewModel::refresh, enabled = state.connected) {
                        Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.refresh))
                    }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (!state.connected) {
                EmptyState(
                    title = stringResource(R.string.schema_no_session_title),
                    body = stringResource(R.string.schema_no_session_body),
                    actionLabel = stringResource(R.string.cancel),
                    onAction = onBack,
                    modifier = Modifier.fillMaxSize(),
                )
                return@Column
            }

            // What this server is, as a short card of label and value: read once when the screen
            // opens, and the first thing asked when something is wrong.
            if (state.facts.isNotEmpty()) {
                HairlineCard(modifier = Modifier.padding(start = Spacing.l, end = Spacing.l, top = Spacing.xs, bottom = Spacing.m)) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = Spacing.s),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        ServerFactView.present(state.facts).forEach { fact ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    factLabel(fact),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = semantic.textSecondary,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                // Two lines: a TLS version with its cipher is longer than the card is wide.
                                Text(
                                    factValue(fact),
                                    style = MonoStyles.cell,
                                    textAlign = TextAlign.End,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1.4f, fill = false).padding(start = Spacing.m),
                                )
                            }
                        }
                    }
                }
            }

            // One row of tabs, because these are four separate questions and each one costs a
            // query against a server that may be busy.
            // The chosen chip is scrolled into view: the later panels sit off the right edge.
            val chipState = rememberLazyListState()
            LaunchedEffect(state.panel) { chipState.animateScrollToItem(panels.indexOf(state.panel).coerceAtLeast(0)) }
            LazyRow(
                state = chipState,
                contentPadding = PaddingValues(horizontal = Spacing.l),
                horizontalArrangement = Arrangement.spacedBy(Spacing.s),
            ) {
                items(panels) { panel ->
                    FilterChip(
                        selected = panel == state.panel,
                        onClick = { viewModel.selectPanel(panel) },
                        label = { Text(stringResource(panel.labelRes())) },
                    )
                }
            }

            // Sessions that are doing nothing are hidden by default where the engine can tell (a
            // busy server has hundreds of pooled idle connections); this brings them back.
            if (state.panel == ServerPanel.QUERIES && state.capabilities.idleFilter) {
                Row(modifier = Modifier.padding(start = Spacing.l, end = Spacing.l, top = Spacing.s)) {
                    FilterChip(
                        selected = state.showIdle,
                        onClick = { viewModel.setShowIdle(!state.showIdle) },
                        label = { Text(stringResource(R.string.server_show_idle)) },
                    )
                }
            }

            state.missingPrivilege?.let { privilege ->
                // Its own state, not an error: the panel cannot be read by this account, and the
                // text names what to ask for.
                EmptyState(
                    title = stringResource(R.string.repl_no_privilege_title),
                    body = stringResource(R.string.server_needs_privilege, privilege),
                    actionLabel = stringResource(R.string.refresh),
                    onAction = viewModel::refresh,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            state.error?.let { message ->
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.s),
                )
                // The PROCESS grant is MySQL's; the other engines name their permission themselves.
                if (engine.engine == null || engine.engine == DatabaseEngine.MYSQL) {
                    Text(
                        text = stringResource(R.string.server_process_privilege),
                        color = semantic.textSecondary,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = Spacing.l),
                    )
                }
            }

            if (state.loading) {
                Box(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }
            }

            val table = state.table
            // Where only the whole session can be ended, the button says so instead of "End statement".
            val killLabel = if (KillAction.CANCEL in state.capabilities.killActions) {
                R.string.server_kill
            } else {
                R.string.server_terminate
            }
            val replication = state.replication
            val slow = state.slow
            when {
                state.panel == ServerPanel.REPLICATION && replication != null -> ReplicationPanel(
                    report = replication,
                    raw = state.replicationRaw,
                    onRawChange = viewModel::setReplicationRaw,
                    onRefresh = viewModel::refresh,
                    rawContent = { if (table != null) ResultGrid(table = table, modifier = Modifier.fillMaxSize()) },
                    modifier = Modifier.fillMaxSize(),
                )

                state.panel == ServerPanel.SLOW && slow != null -> SlowPanel(
                    report = slow,
                    sort = state.slowSort,
                    onSort = viewModel::setSlowSort,
                    onRefresh = viewModel::refresh,
                    modifier = Modifier.fillMaxSize(),
                    onOpenInEditor = onOpenInEditor,
                )

                state.panel == ServerPanel.REPLICATION || state.panel == ServerPanel.SLOW -> Unit
                state.missingPrivilege != null -> Unit
                table == null -> Unit
                table.rows.isEmpty() && !state.loading -> EmptyState(
                    title = stringResource(state.panel.emptyRes()),
                    body = stringResource(R.string.server_nothing_body),
                    actionLabel = stringResource(R.string.refresh),
                    onAction = viewModel::refresh,
                    modifier = Modifier.fillMaxWidth(),
                )

                // Running statements as cards: who, how long, what, and the way to stop it. A grid
                // would need a scroll to the right to reach the statement, which is the part to read.
                state.panel == ServerPanel.QUERIES -> ProcessCards(
                    table = table,
                    onKill = { id, info -> killTarget = id to info },
                    onOpenInEditor = onOpenInEditor,
                    killLabel = killLabel,
                )

                // Open transactions as cards, the state in colour: "idle in transaction" is the one
                // to look for, and a grid would bury it.
                state.panel == ServerPanel.TRANSACTIONS && state.capabilities.transactionCards -> TransactionCards(
                    table = table,
                    onKill = { id, info -> killTarget = id to info },
                    onOpenInEditor = onOpenInEditor,
                    killLabel = killLabel,
                )

                else -> ResultGrid(
                    table = table,
                    modifier = Modifier.fillMaxSize(),
                    onCellClick = { selection ->
                        when (state.panel) {
                            // Replication and the digest list are read-only and have no thread or account.
                            ServerPanel.REPLICATION, ServerPanel.SLOW -> Unit
                            // The account is the row's first column, whichever cell was tapped.
                            ServerPanel.USERS -> table.rows.getOrNull(selection.rowIndex)?.firstOrNull()
                                ?.asText()?.let(viewModel::showGrants)
                            else -> killTarget = selection.toKillTarget(table)
                        }
                    },
                )
            }
        }
    }

    state.grants?.let { grants ->
        BasicAlertDialog(onDismissRequest = viewModel::dismissGrants) {
            GrantsCard(
                account = grants.account,
                // Exactly as the server words them: a GRANT line is what gets pasted
                // somewhere else, and rewording it would make that useless.
                text = grants.lines.joinToString("\n\n").ifBlank { stringResource(R.string.server_no_grants) },
                onClose = viewModel::dismissGrants,
            )
        }
    }

    if (showDiagnostics) {
        DiagnosticsDialog(onDismiss = { showDiagnostics = false })
    }

    killTarget?.let { (id, info) ->
        val actions = state.capabilities.killActions
        BasicAlertDialog(onDismissRequest = { killTarget = null }) {
            KillCard(
                id = id,
                info = info,
                canCancel = KillAction.CANCEL in actions,
                canTerminate = KillAction.TERMINATE in actions,
                onKill = {
                    viewModel.kill(id)
                    killTarget = null
                },
                onTerminate = {
                    viewModel.terminate(id)
                    killTarget = null
                },
                onDismiss = { killTarget = null },
            )
        }
    }
}
