package hu.laurel.sqlpulse.ui.query

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import hu.laurel.sqlpulse.ui.grid.CellSelection

/**
 * What the query screen remembers about itself rather than about the query: which sheets and
 * dialogs are open, which cell or row was picked, and where the completion list stands.
 *
 * One holder for all of it, because the panes, the dialogs and the keyboard shortcuts read and
 * change the same flags. None of it outlives the screen, and none of it is the view model's.
 */
@Stable
internal class QueryEditorScreenState {
    var favouriteDialogOpen by mutableStateOf(false)
    var renameDialogOpen by mutableStateOf(false)
    var exportMenuOpen by mutableStateOf(false)
    var snapshotMenuOpen by mutableStateOf(false)
    var findOpen by mutableStateOf(false)
    var snippetsOpen by mutableStateOf(false)
    var selectedCell by mutableStateOf<CellSelection?>(null)
    var detailRow by mutableStateOf<Int?>(null)

    // The completion list's own state lives here too, because its keys (arrows, Enter, Tab, Esc)
    // are handled by the same shortcut handler: they are the list's only while it is on screen.
    var completionRow by mutableIntStateOf(0)
    var editorFocused by mutableStateOf(false)
    private var completionDismissed by mutableStateOf<Pair<String, Int>?>(null)

    /** Whether the completion list is on screen: suggestions, an open editor with the focus, and not waved away here. */
    fun completionOpen(state: QueryEditorUiState): Boolean =
        state.suggestions.isNotEmpty() && !state.editorCollapsed && editorFocused &&
            completionDismissed != (state.sql to state.selectionStart)

    /** Hides the list until the text or the cursor moves. */
    fun dismissCompletion(state: QueryEditorUiState) {
        completionDismissed = state.sql to state.selectionStart
    }

    /**
     * An external keyboard is the reason this screen exists on a tablet at all, so the things done
     * most often have the shortcuts they have everywhere else. The handler sits above the text
     * field and sees the key first, which is why Ctrl+Enter runs instead of typing a newline.
     *
     * Returns true when the key was used here.
     */
    fun onKey(event: KeyEvent, state: QueryEditorUiState, viewModel: QueryEditorController): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        val shortcut = QueryShortcuts.of(
            KeyPress(
                key = event.key.shortcutName(),
                ctrl = event.isCtrlPressed,
                shift = event.isShiftPressed,
                alt = event.isAltPressed,
            ),
            completionOpen = completionOpen(state),
        )
        return when (shortcut) {
            QueryShortcut.COMPLETION_NEXT -> {
                completionRow = CompletionRanking.move(completionRow, 1, state.suggestions.size)
                true
            }

            QueryShortcut.COMPLETION_PREVIOUS -> {
                completionRow = CompletionRanking.move(completionRow, -1, state.suggestions.size)
                true
            }

            QueryShortcut.COMPLETION_ACCEPT -> {
                state.suggestions.getOrNull(completionRow)?.let(viewModel::complete)
                true
            }

            QueryShortcut.COMPLETION_CLOSE -> {
                dismissCompletion(state)
                true
            }

            QueryShortcut.RUN -> {
                if (state.sql.isNotBlank() && !state.running) viewModel.run()
                true
            }

            QueryShortcut.RUN_CURRENT -> {
                if (state.sql.isNotBlank() && !state.running) viewModel.runCurrent()
                true
            }

            QueryShortcut.FORMAT -> {
                if (state.sql.isNotBlank()) viewModel.format()
                true
            }

            QueryShortcut.FIND -> {
                findOpen = !findOpen
                true
            }

            QueryShortcut.SAVE_FAVOURITE -> {
                if (state.sql.isNotBlank()) favouriteDialogOpen = true
                true
            }

            // Consumed even when there is nothing to take back, so the text field's own undo
            // never runs behind the editor's back and desynchronises the two.
            QueryShortcut.UNDO -> {
                if (state.canUndo) viewModel.undo()
                true
            }

            QueryShortcut.REDO -> {
                if (state.canRedo) viewModel.redo()
                true
            }

            // Escape only takes back what it opened; with nothing open it belongs to the system.
            QueryShortcut.DISMISS -> if (findOpen) {
                findOpen = false
                true
            } else {
                false
            }

            null -> false
        }
    }
}

@Composable
internal fun rememberQueryEditorScreenState(): QueryEditorScreenState = remember { QueryEditorScreenState() }

/**
 * The key names [QueryShortcuts] speaks. Everything else is text, or somebody else's shortcut.
 */
private fun Key.shortcutName(): String = when (this) {
    Key.Enter, Key.NumPadEnter -> "ENTER"
    Key.F -> "F"
    Key.S -> "S"
    Key.Z -> "Z"
    Key.Y -> "Y"
    Key.Escape -> "ESCAPE"
    Key.DirectionDown -> "ARROWDOWN"
    Key.DirectionUp -> "ARROWUP"
    Key.Tab -> "TAB"
    else -> ""
}
