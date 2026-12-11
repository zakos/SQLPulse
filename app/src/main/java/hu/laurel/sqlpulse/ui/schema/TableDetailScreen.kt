package hu.laurel.sqlpulse.ui.schema

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.ui.components.BackButton
import hu.laurel.sqlpulse.ui.grid.ExportSheet
import hu.laurel.sqlpulse.ui.grid.ResultGrid
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.Spacing
import hu.laurel.sqlpulse.ui.theme.sqlPulseTopBarColors

/** Table page (§7.3): Data, Structure and DDL, with row editing and export on the Data tab. */
@Composable
fun TableDetailScreen(
    onBack: () -> Unit,
    onOpenTable: (database: String, table: String) -> Unit,
    viewModel: TableDetailViewModel = hiltViewModel(),
) {
    TableDetailScreenContent(onBack = onBack, onOpenTable = onOpenTable, viewModel = viewModel)
}

/** The screen itself, drawn from whatever [TableDetailController] it is handed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TableDetailScreenContent(
    onBack: () -> Unit,
    onOpenTable: (database: String, table: String) -> Unit,
    viewModel: TableDetailController,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val semantic = LocalSemanticColors.current
    val snackbarHost = remember { SnackbarHostState() }

    val selection = rememberTableDetailSelection()
    var exportMenuOpen by remember { mutableStateOf(false) }
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::prepareImport)
    }

    // The share sheet is started once per export; the file lives in the cache until the next lock.
    LaunchedEffect(state.shareIntent) {
        state.shareIntent?.let { intent ->
            context.startActivity(android.content.Intent.createChooser(intent, null))
            viewModel.shareIntentHandled()
        }
    }

    val undoLabel = stringResource(R.string.undo)
    val undoMessage = stringResource(R.string.edit_applied)
    LaunchedEffect(state.undoable) {
        if (state.undoable == null) return@LaunchedEffect
        val result = snackbarHost.showSnackbar(
            message = undoMessage,
            actionLabel = undoLabel,
            duration = androidx.compose.material3.SnackbarDuration.Short,
        )
        if (result == SnackbarResult.ActionPerformed) viewModel.undo()
    }

    // Every way out of the table goes through the write-back check; it only intercepts a SQLite
    // file connection, and the check itself decides whether there is anything to ask.
    val leave = { viewModel.requestLeave(onBack) }
    androidx.activity.compose.BackHandler(enabled = state.isFileConnection) { leave() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHost) },
        topBar = {
            TopAppBar(
                colors = sqlPulseTopBarColors(),
                title = {
                    Column {
                        Text(state.table, style = MaterialTheme.typography.titleMedium)
                        Text(
                            state.database,
                            style = MaterialTheme.typography.bodySmall,
                            color = semantic.textSecondary,
                        )
                    }
                },
                navigationIcon = {
                    BackButton(onClick = { leave() })
                },
                actions = {
                    // Importing is a write, so it follows the same rule as editing a row.
                    if (state.tab == TableTab.DATA && state.canEdit) {
                        IconButton(
                            onClick = { importPicker.launch(arrayOf("text/*", "text/csv", "*/*")) },
                            enabled = !state.importing,
                        ) {
                            Icon(
                                Icons.Default.Upload,
                                contentDescription = stringResource(R.string.import_csv),
                            )
                        }
                    }
                    if (state.tab == TableTab.DATA && state.rows != null) {
                        IconButton(onClick = { exportMenuOpen = true }) {
                            Icon(Icons.Default.Share, contentDescription = stringResource(R.string.export))
                        }
                        if (exportMenuOpen) {
                            ExportSheet(
                                rowCount = state.rows?.rowCount ?: 0,
                                onExport = viewModel::export,
                                onDismiss = { exportMenuOpen = false },
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            // The secondary row draws the full-width underline the plain TabRow drew; its content
            // colour is set to the primary one that TabRow used, so the tabs look as they did.
            SecondaryTabRow(
                selectedTabIndex = state.tab.ordinal,
                // On the screen's own ground, like the top bar above it; the indicator carries the choice.
                containerColor = MaterialTheme.colorScheme.background,
                contentColor = TabRowDefaults.primaryContentColor,
                divider = { HorizontalDivider(color = semantic.hairline) },
            ) {
                TableTab.entries.forEach { tab ->
                    Tab(
                        selected = tab == state.tab,
                        onClick = { viewModel.select(tab) },
                        text = {
                            Text(
                                stringResource(
                                    when (tab) {
                                        TableTab.DATA -> R.string.tab_data
                                        TableTab.STRUCTURE -> R.string.tab_structure
                                        TableTab.DDL -> R.string.tab_ddl
                                    },
                                ),
                            )
                        },
                    )
                }
            }

            state.error?.let {
                Text(
                    text = it,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.clickable { viewModel.dismissError() }.padding(Spacing.l),
                )
            }

            if (state.loading) {
                Box(modifier = Modifier.fillMaxWidth().padding(Spacing.l)) {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }
            }


            when (state.tab) {
                TableTab.DATA -> state.rows?.let { rows ->
                    Column(modifier = Modifier.fillMaxSize()) {
                        FilterBar(
                            columns = rows.columns.map { it.label },
                            filter = state.filter,
                            onFilter = viewModel::setFilter,
                        )
                        ResultGrid(
                            table = rows,
                            modifier = Modifier.fillMaxSize(),
                            onLoadMore = viewModel::loadMore,
                            loadingMore = state.loadingMore,
                            totalRows = state.totalRows,
                            onCellClick = { selection.selectedCell = it },
                            onRowLongPress = { selection.detailRow = it },
                            sort = state.sort,
                            onSort = viewModel::sortBy,
                        )
                    }
                }

                TableTab.STRUCTURE -> state.structure?.let { StructureTab(it, onOpenTable) }

                TableTab.DDL -> state.ddl?.let { DdlTab(it) }
            }
        }
    }

    TableDetailOverlays(state, viewModel, selection)
}
