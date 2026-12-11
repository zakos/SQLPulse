package hu.laurel.sqlpulse.ui.query

import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatAlignLeft
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.connection.ConnectionEnvironment
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.ui.components.BackButton
import hu.laurel.sqlpulse.ui.components.ConnectionLostBanner
import hu.laurel.sqlpulse.ui.components.ConnectionTitle
import hu.laurel.sqlpulse.ui.components.isWideWindow
import hu.laurel.sqlpulse.ui.theme.sqlPulseTopBarColors

/**
 * Query editor (§7.4): monospace field with highlighting, the key row the phone keyboard lacks,
 * and the result, history and favourites underneath.
 *
 * The parts live in files of their own: the editor half in QueryEditorPane.kt, the result half in
 * QueryOutputPane.kt, the dialogs in QueryEditorDialogs.kt and the screen's own flags and
 * shortcuts in QueryEditorScreenState.kt.
 */
@Composable
fun QueryEditorScreen(
    onBack: () -> Unit,
    viewModel: QueryEditorViewModel = hiltViewModel(),
) {
    QueryEditorContent(onBack = onBack, viewModel = viewModel)
}

/** The screen itself, drawn from whatever [QueryEditorController] it is handed. */
@Composable
fun QueryEditorContent(
    onBack: () -> Unit,
    viewModel: QueryEditorController,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val sessionState by viewModel.sessionState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val ui = rememberQueryEditorScreenState()

    // §7.7: the export leaves through the system share sheet; the app keeps no file.
    LaunchedEffect(state.shareIntent) {
        state.shareIntent?.let { intent ->
            context.startActivity(Intent.createChooser(intent, null))
            viewModel.shareIntentHandled()
        }
    }
    LaunchedEffect(state.suggestions) { ui.completionRow = 0 }

    Scaffold(
        modifier = Modifier.onPreviewKeyEvent { ui.onKey(it, state, viewModel) },
        topBar = {
            QueryEditorTopBar(
                state = state,
                environment = ConnectionEnvironment.fromName(
                    (sessionState as? SqlSessionState.Ready)?.connection?.environment,
                ),
                viewModel = viewModel,
                ui = ui,
                onBack = onBack,
            )
        },
    ) { padding ->
        val wide = isWideWindow()

        // Above both layouts: whatever is being read or typed stays on screen underneath it.
        val lostBanner: @Composable () -> Unit = {
            ConnectionLostBanner(state = sessionState, onReconnect = viewModel::reconnect)
        }

        // Two columns where there is room for two: on a tablet the result no longer has to share
        // the height with the editor, and neither has to be scrolled to reach the other.
        if (wide) {
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                lostBanner()
                Row(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .weight(EDITOR_PANE_WEIGHT)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        QueryEditorPane(state = state, viewModel = viewModel, ui = ui, wide = true)
                    }
                    VerticalDivider()
                    Column(modifier = Modifier.weight(1f - EDITOR_PANE_WEIGHT).fillMaxHeight()) {
                        QueryOutputPane(state = state, viewModel = viewModel, ui = ui, onBack = onBack)
                    }
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                lostBanner()
                QueryEditorPane(state = state, viewModel = viewModel, ui = ui, wide = false)
                QueryOutputPane(state = state, viewModel = viewModel, ui = ui, onBack = onBack)
            }
        }
    }

    QueryEditorDialogs(state = state, viewModel = viewModel, ui = ui)
}

/**
 * The connection, marked with its environment's colour, and under it the database the statements
 * run against — a tap away from being another one (§7.3). Undo and redo stay one tap away; the
 * rest is behind the overflow so the connection name stays readable.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueryEditorTopBar(
    state: QueryEditorUiState,
    environment: ConnectionEnvironment,
    viewModel: QueryEditorController,
    ui: QueryEditorScreenState,
    onBack: () -> Unit,
) {
    TopAppBar(
        colors = sqlPulseTopBarColors(),
        title = {
            ConnectionTitle(
                name = state.connectionName ?: stringResource(R.string.query_title),
                environment = environment,
                database = state.database,
                databases = state.databases,
                onSelectDatabase = viewModel::selectDatabase,
                placeholder = stringResource(R.string.query_no_database),
            )
        },
        navigationIcon = {
            BackButton(onClick = onBack)
        },
        actions = {
            IconButton(
                onClick = viewModel::undo,
                enabled = state.canUndo,
                modifier = Modifier.size(42.dp),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Undo,
                    contentDescription = stringResource(R.string.editor_undo),
                )
            }
            IconButton(
                onClick = viewModel::redo,
                enabled = state.canRedo,
                modifier = Modifier.size(42.dp),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Redo,
                    contentDescription = stringResource(R.string.editor_redo),
                )
            }
            // Format, find and favourite live behind the overflow: five icons left the
            // connection's name no room on a 390dp phone.
            var overflowOpen by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { overflowOpen = true }, modifier = Modifier.size(42.dp)) {
                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.storage_more))
                }
                DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.query_format)) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.FormatAlignLeft, contentDescription = null) },
                        enabled = state.sql.isNotBlank(),
                        onClick = {
                            overflowOpen = false
                            viewModel.format()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.query_find)) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        onClick = {
                            overflowOpen = false
                            ui.findOpen = !ui.findOpen
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.query_favourite_add)) },
                        leadingIcon = { Icon(Icons.Default.Star, contentDescription = null) },
                        enabled = state.sql.isNotBlank(),
                        onClick = {
                            overflowOpen = false
                            ui.favouriteDialogOpen = true
                        },
                    )
                }
            }
        },
    )
}

/** The editor gets a little less than half: the result is the wider of the two things to read. */
private const val EDITOR_PANE_WEIGHT = 0.42f
