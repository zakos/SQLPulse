package hu.laurel.sqlpulse.ui.query

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.key
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.query.KeyAction
import hu.laurel.sqlpulse.data.query.KeyBar
import hu.laurel.sqlpulse.data.query.KeyBarItem
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import hu.laurel.sqlpulse.data.sql.dialect.EngineFeature
import hu.laurel.sqlpulse.data.sql.dialect.SqlDialects
import hu.laurel.sqlpulse.ui.components.AppMenu
import hu.laurel.sqlpulse.ui.components.AppMenuItem
import hu.laurel.sqlpulse.ui.components.ProgressStrip
import hu.laurel.sqlpulse.ui.components.barEnter
import hu.laurel.sqlpulse.ui.components.barExit
import hu.laurel.sqlpulse.ui.engine.LocalEngineFeatures
import hu.laurel.sqlpulse.ui.settings.KeyFace
import hu.laurel.sqlpulse.ui.settings.keyName
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.MonoStyles
import hu.laurel.sqlpulse.ui.theme.Shapes
import hu.laurel.sqlpulse.ui.theme.Spacing

/**
 * The half of the screen where a query is written: the tabs, the editor, the key row, the run bar
 * and an open transaction, from the top down. Everything here is about the text, not the result.
 */
@Composable
internal fun QueryEditorPane(
    state: QueryEditorUiState,
    viewModel: QueryEditorController,
    ui: QueryEditorScreenState,
    wide: Boolean,
) {
    val engineFeatures = LocalEngineFeatures.current
    // What the live engine calls things: its quote on the key bar, its keywords in the colouring.
    val syntax = remember(engineFeatures.engine) { SqlDialects.forEngine(engineFeatures.engine ?: DatabaseEngine.MYSQL) }
    val storedKeyBar by viewModel.keyBar.collectAsStateWithLifecycle()
    val keyBar = remember(storedKeyBar, syntax) { KeyBar.forEngine(storedKeyBar, syntax) }
    val snippets by viewModel.snippets.collectAsStateWithLifecycle()

    QueryTabBar(
        tabs = state.tabs,
        activeId = state.activeTabId,
        onSelect = viewModel::selectTab,
        onNew = viewModel::newTab,
        onRename = { ui.renameDialogOpen = true },
        onDuplicate = { viewModel.duplicateTab(it) },
        onClose = viewModel::requestCloseTab,
    )

    // Bars that come and go inside the column open and close on the motion scheme's springs
    // rather than popping, so the editor below is seen to move instead of jumping.
    AnimatedVisibility(visible = ui.findOpen, enter = barEnter(), exit = barExit()) {
        FindReplaceBar(
            onReplaceAll = { find, replacement -> viewModel.replaceAll(find, replacement) },
            onClose = { ui.findOpen = false },
        )
    }

    // TextFieldValue rather than a plain String: the selection is what decides whether
    // "run" means the whole script or only the part the user marked.
    var field by remember { mutableStateOf(TextFieldValue(state.sql)) }
    // The tab id is part of the key: two tabs can hold the same text, and switching
    // between them still has to move the cursor to where that tab left it.
    LaunchedEffect(state.activeTabId, state.sql, state.selectionStart) {
        // The text can also change from outside the field: a completion, the key row, a
        // favourite. The cursor then goes where the view model put it, not to the end.
        if (field.text != state.sql) {
            field = TextFieldValue(
                text = state.sql,
                // The whole selection, not only its start: an undo or a snippet puts a
                // range back, and a caret would lose it.
                selection = TextRange(
                    state.selectionStart.coerceIn(0, state.sql.length),
                    state.selectionEnd.coerceIn(0, state.sql.length),
                ),
            )
        }
    }

    if (state.editorCollapsed) {
        CollapsedEditor(
            sql = state.sql,
            running = state.running,
            onRun = { viewModel.run() },
            onCancel = viewModel::cancel,
            onExpand = viewModel::toggleEditor,
        )
    } else {
        SqlEditorField(
            value = field,
            syntax = syntax,
            onValueChange = { value ->
                field = value
                viewModel.onEditorChanged(value.text, value.selection.min, value.selection.max)
            },
            completion = if (ui.completionOpen(state)) state.suggestions else emptyList(),
            completionRow = ui.completionRow,
            onCompletionPick = viewModel::complete,
            onCompletionDismiss = { ui.dismissCompletion(state) },
            onFocusChange = { ui.editorFocused = it },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 160.dp, max = if (wide) 420.dp else 300.dp),
        )
    }

    // The key row and the run bar belong to writing a query, and fold away with the editor.
    if (!state.editorCollapsed) {
        KeyRow(keyBar = keyBar, state = state, viewModel = viewModel, onSnippets = { ui.snippetsOpen = true })
        RunBar(
            state = state,
            viewModel = viewModel,
            explainAvailable = engineFeatures.has(EngineFeature.EXPLAIN),
            onSnippets = { ui.snippetsOpen = true },
        )
    }

    AnimatedVisibility(visible = state.inTransaction, enter = barEnter(), exit = barExit()) {
        TransactionBar(
            onCommit = { viewModel.setTransaction(false) },
            onRollback = viewModel::rollback,
        )
    }

    if (state.running) ProgressStrip()

    if (ui.snippetsOpen) {
        val active = state.active
        val selected = if (active.hasSelection) {
            val start = active.selectionStart.coerceIn(0, active.sql.length)
            active.sql.substring(start, active.selectionEnd.coerceIn(start, active.sql.length))
        } else {
            active.sql
        }
        SnippetSheet(
            snippets = snippets,
            selectedText = selected,
            hasSelection = active.hasSelection,
            onInsert = viewModel::insertSnippet,
            onSave = viewModel::saveSnippet,
            onDelete = viewModel::deleteSnippet,
            onDismiss = { ui.snippetsOpen = false },
        )
    }
}

/** The key row: characters that are three taps deep on a phone keyboard. */
@Composable
private fun KeyRow(
    keyBar: List<KeyBarItem>,
    state: QueryEditorUiState,
    viewModel: QueryEditorController,
    onSnippets: () -> Unit,
) {
    val semantic = LocalSemanticColors.current
    // Flat keys on a strip of their own, so they read as an extension of the
    // keyboard below rather than as buttons belonging to the editor.
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .drawBehind { drawRect(semantic.hairline, size = size.copy(height = 1.dp.toPx())) },
        contentPadding = PaddingValues(horizontal = Spacing.m, vertical = Spacing.s),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(keyBar, key = { it.id }) { item ->
            val enabled = when (item.action) {
                KeyAction.Undo -> state.canUndo
                KeyAction.Redo -> state.canRedo
                else -> true
            }
            Box(
                modifier = Modifier
                    .height(40.dp)
                    .widthIn(min = 44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(semantic.surfaceRaised)
                    .clickable(enabled = enabled, role = Role.Button, onClickLabel = keyName(item)) {
                        when (val action = item.action) {
                            is KeyAction.Insert -> viewModel.insertKey(action.text)
                            KeyAction.Undo -> viewModel.undo()
                            KeyAction.Redo -> viewModel.redo()
                            KeyAction.Snippets -> onSnippets()
                        }
                    }
                    .padding(horizontal = Spacing.m),
                contentAlignment = Alignment.Center,
            ) {
                KeyFace(item, dimmed = !enabled)
            }
        }
    }
}

@Composable
private fun RunBar(
    state: QueryEditorUiState,
    viewModel: QueryEditorController,
    explainAvailable: Boolean,
    onSnippets: () -> Unit,
) {
    val semantic = LocalSemanticColors.current
    // As in the design: what will happen on the left, in small type; the one
    // thing to press on the right, big enough for a thumb. The rarer actions
    // share a menu instead of a row of buttons that would not fit a phone.
    var runMenuOpen by remember { mutableStateOf(false) }
    val moreActions = stringResource(R.string.query_more_actions)
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = pluralStringResource(R.plurals.query_row_limit, state.rowLimit, state.rowLimit),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = semantic.textSecondary,
            )
            Text(
                text = stringResource(
                    if (state.readOnly) R.string.db_read_only else R.string.query_run_hint,
                ),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = semantic.textSecondary,
            )
        }
        if (state.running) {
            // The same height and the same pill as the run button it stands in for, so the bar
            // does not jump; red, because stopping is the one thing to do here.
            Button(
                onClick = viewModel::cancel,
                shapes = ButtonDefaults.shapesFor(ButtonDefaults.MediumContainerHeight),
                modifier = Modifier.height(ButtonDefaults.MediumContainerHeight),
                colors = ButtonDefaults.buttonColors(
                    containerColor = semantic.danger,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                contentPadding = ButtonDefaults.contentPaddingFor(ButtonDefaults.MediumContainerHeight),
            ) {
                Icon(Icons.Default.Stop, contentDescription = null)
                Text(
                    stringResource(R.string.query_cancel),
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp),
                    modifier = Modifier.padding(start = Spacing.s),
                )
            }
        } else {
            // A split button: running is the big half; the rarer actions that belong to the same
            // statement (explain it, run only the statement under the cursor, share it, start a
            // transaction for it) open from the chevron half instead of a separate ⋮ beside it.
            val height = ButtonDefaults.MediumContainerHeight
            val canRun = state.sql.isNotBlank() && state.connectionName != null
            SplitButtonLayout(
                leadingButton = {
                    SplitButtonDefaults.LeadingButton(
                        onClick = { viewModel.run() },
                        enabled = canRun,
                        shapes = SplitButtonDefaults.leadingButtonShapesFor(height),
                        contentPadding = SplitButtonDefaults.leadingButtonContentPaddingFor(height),
                        modifier = Modifier.height(height),
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Text(
                            // The label says what pressing it will actually do.
                            stringResource(
                                when {
                                    state.hasSelection -> R.string.query_run_selection
                                    state.isScript -> R.string.query_run_all
                                    else -> R.string.query_run
                                },
                            ),
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp),
                            modifier = Modifier.padding(start = Spacing.s),
                        )
                    }
                },
                trailingButton = {
                    Box {
                        SplitButtonDefaults.TrailingButton(
                            checked = runMenuOpen,
                            onCheckedChange = { runMenuOpen = it },
                            shapes = SplitButtonDefaults.trailingButtonShapesFor(height),
                            contentPadding = SplitButtonDefaults.trailingButtonContentPaddingFor(height),
                            modifier = Modifier
                                .height(height)
                                .semantics { contentDescription = moreActions },
                        ) {
                            // The chevron turns over while the menu is open, with the motion
                            // scheme's spring, like the button's own shape change.
                            val rotation by animateFloatAsState(
                                targetValue = if (runMenuOpen) 180f else 0f,
                                animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                                label = "runMenuChevron",
                            )
                            Icon(
                                Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                modifier = Modifier
                                    .size(SplitButtonDefaults.trailingButtonIconSizeFor(height))
                                    .graphicsLayer { rotationZ = rotation },
                            )
                        }
                        RunMenu(
                            expanded = runMenuOpen,
                            onDismiss = { runMenuOpen = false },
                            state = state,
                            viewModel = viewModel,
                            explainAvailable = explainAvailable,
                            onSnippets = onSnippets,
                        )
                    }
                },
            )
        }
    }
}

/**
 * The run button's menu: the actions on the same statement that are not "run it". Only those that
 * can apply are listed — EXPLAIN where the engine has a plan, a transaction where writes can happen.
 */
@Composable
private fun RunMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    state: QueryEditorUiState,
    viewModel: QueryEditorController,
    explainAvailable: Boolean,
    onSnippets: () -> Unit,
) {
    AppMenu(expanded = expanded, onDismissRequest = onDismiss) {
        // Hidden, not greyed out, where the engine has no plan to read.
        if (explainAvailable) {
            AppMenuItem(
                text = { Text(stringResource(R.string.query_explain)) },
                enabled = state.sql.isNotBlank() && state.connectionName != null,
                onClick = {
                    onDismiss()
                    viewModel.explain()
                },
            )
        }
        AppMenuItem(
            text = { Text(stringResource(R.string.editor_snippets)) },
            onClick = {
                onDismiss()
                onSnippets()
            },
        )
        AppMenuItem(
            text = { Text(stringResource(R.string.editor_share_query)) },
            enabled = state.sql.isNotBlank(),
            onClick = {
                onDismiss()
                viewModel.shareQuery()
            },
        )
        if (state.isScript && !state.hasSelection) {
            AppMenuItem(
                text = { Text(stringResource(R.string.query_run_current)) },
                enabled = state.connectionName != null,
                onClick = {
                    onDismiss()
                    viewModel.runCurrent()
                },
            )
        }
        // Only where writes are possible at all; on a read-only connection
        // there is nothing a transaction could hold back.
        if (!state.readOnly && !state.inTransaction) {
            AppMenuItem(
                text = { Text(stringResource(R.string.transaction_begin)) },
                enabled = state.connectionName != null,
                onClick = {
                    onDismiss()
                    viewModel.setTransaction(true)
                },
            )
        }
    }
}

/**
 * Find and replace over the editor's text.
 *
 * Replace-all only: stepping through matches would need the editor to scroll and select, and on a
 * phone the text is short enough that replacing everything and looking at the result is quicker.
 * The match is case-insensitive, like SQL's own keywords and identifiers.
 */
@Composable
private fun FindReplaceBar(onReplaceAll: (String, String) -> Unit, onClose: () -> Unit) {
    var find by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        OutlinedTextField(
            value = find,
            onValueChange = { find = it },
            label = { Text(stringResource(R.string.query_find)) },
            singleLine = true,
            textStyle = MonoStyles.cell,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = replacement,
            onValueChange = { replacement = it },
            label = { Text(stringResource(R.string.query_replace)) },
            singleLine = true,
            textStyle = MonoStyles.cell,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = { onReplaceAll(find, replacement) }, enabled = find.isNotEmpty()) {
            Icon(Icons.Default.Check, contentDescription = stringResource(R.string.query_replace_all))
        }
        IconButton(onClick = onClose) {
            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cancel))
        }
    }
}

/**
 * The editor while a result is being read: one line of the query, and the two things still worth
 * doing to it — run it again, or open it to change it.
 *
 * Everything else (the database chips, the key row, the completion chips, EXPLAIN) belongs to
 * writing a query, and comes back with the editor. This strip is one row tall, because the rows
 * it saves are rows of the result.
 */
@Composable
private fun CollapsedEditor(
    sql: String,
    running: Boolean,
    onRun: () -> Unit,
    onCancel: () -> Unit,
    onExpand: () -> Unit,
) {
    val semantic = LocalSemanticColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onExpand)
            .padding(start = Spacing.l, end = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = sql.lines().firstOrNull { it.isNotBlank() }?.trim().orEmpty(),
            style = MonoStyles.cell,
            color = semantic.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = if (running) onCancel else onRun) {
            Icon(
                imageVector = if (running) Icons.Default.Stop else Icons.Default.PlayArrow,
                contentDescription = stringResource(
                    if (running) R.string.query_cancel else R.string.query_run,
                ),
            )
        }
        IconButton(onClick = onExpand) {
            Icon(
                Icons.Default.ExpandMore,
                contentDescription = stringResource(R.string.query_edit),
                tint = semantic.textSecondary,
            )
        }
    }
}

/**
 * The bar of an open transaction: what is happening, and the two ways out of it.
 *
 * It stays on screen while the editor is folded away, because a transaction nobody can see is a
 * transaction somebody will forget to commit.
 */
@Composable
private fun TransactionBar(onCommit: () -> Unit, onRollback: () -> Unit) {
    val semantic = LocalSemanticColors.current
    // The sentence on a line of its own and the two buttons under it: side by side, the buttons
    // took the width and the sentence was squeezed to a letter per line on a phone.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(semantic.warning.copy(alpha = 0.14f))
            .drawBehind { drawRect(semantic.warning.copy(alpha = 0.4f), size = size.copy(height = 1.dp.toPx())) }
            .padding(start = Spacing.l, end = Spacing.m, top = Spacing.s, bottom = Spacing.s),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            Icon(Icons.AutoMirrored.Filled.CallSplit, contentDescription = null, tint = semantic.warning, modifier = Modifier.size(18.dp))
            Text(
                text = stringResource(R.string.transaction_open),
                style = MaterialTheme.typography.bodySmall,
                color = semantic.warning,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s, Alignment.End),
        ) {
            OutlinedButton(onClick = onRollback, shape = Shapes.button) { Text(stringResource(R.string.transaction_rollback)) }
            Button(onClick = onCommit, shape = Shapes.button) {
                Text(stringResource(R.string.transaction_commit))
            }
        }
    }
}
