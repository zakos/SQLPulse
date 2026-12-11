package hu.laurel.sqlpulse.ui.query

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.TextLayoutResult
import kotlin.math.roundToInt
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import hu.laurel.sqlpulse.data.sql.dialect.SqlSyntax
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.MonoStyles
import hu.laurel.sqlpulse.ui.theme.Spacing

/**
 * The SQL editor as the design draws it: no box around it, a gutter of line numbers, and lines
 * that run on to the right instead of wrapping, so a line number always means one line of SQL.
 * Gutter and text share one vertical scroll and one line height, which keeps them aligned.
 */
// The value-based field and its VisualTransformation are deprecated; see SqlEditorTransformation.kt
// for why the editor has not moved to TextFieldState yet.
@Suppress("DEPRECATION")
@Composable
internal fun SqlEditorField(
    value: TextFieldValue,
    syntax: SqlSyntax,
    onValueChange: (TextFieldValue) -> Unit,
    completion: List<CompletionItem>,
    completionRow: Int,
    onCompletionPick: (CompletionItem) -> Unit,
    onCompletionDismiss: () -> Unit,
    onFocusChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = LocalSemanticColors.current
    // Window coordinates of the editor and of the text inside it, plus the last text layout: the
    // cursor's rectangle is in the layout's own coordinates and needs both to become a position.
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var fieldOrigin by remember { mutableStateOf(Offset.Zero) }
    var editorRect by remember { mutableStateOf<Rect?>(null) }
    val windowWidth = LocalContext.current.resources.displayMetrics.widthPixels
    val verticalScroll = rememberScrollState()
    val horizontalScroll = rememberScrollState()
    // Scrolling the editor moves the line the list hangs from, so the list gives way instead of
    // trailing behind; the next keystroke brings it back.
    val dismiss by rememberUpdatedState(onCompletionDismiss)
    LaunchedEffect(verticalScroll, horizontalScroll) {
        snapshotFlow { verticalScroll.isScrollInProgress || horizontalScroll.isScrollInProgress }
            .collect { if (it) dismiss() }
    }
    val textStyle = MonoStyles.editor.copy(
        fontSize = 14.sp,
        lineHeight = 23.sp,
        color = MaterialTheme.colorScheme.onSurface,
    )
    val lines = value.text.count { it == '\n' } + 1
    BoxWithConstraints(modifier = modifier.onGloballyPositioned { editorRect = it.boundsInWindow() }) {
        val width = maxWidth
        Row(modifier = Modifier.fillMaxWidth().verticalScroll(verticalScroll)) {
            Column(
                modifier = Modifier
                    .width(40.dp)
                    .padding(top = Spacing.m, bottom = Spacing.m, end = Spacing.m)
                    .clearAndSetSemantics { },
                horizontalAlignment = Alignment.End,
            ) {
                // One text of numbers, one per line, laid out by the same rules as the field:
                // separate texts would each round their height and drift out of step.
                BasicText(
                    (1..lines).joinToString("\n"),
                    style = textStyle.copy(
                        color = semantic.textSecondary.copy(alpha = 0.7f),
                        textAlign = TextAlign.End,
                    ),
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                onTextLayout = { layout = it },
                textStyle = textStyle,
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                visualTransformation = SqlVisualTransformation(rememberSqlHighlighting(syntax)),
                modifier = Modifier
                    .horizontalScroll(horizontalScroll)
                    // At least as wide as the room left of the gutter, so a tap anywhere on an
                    // empty line still lands in the field.
                    .widthIn(min = width - 40.dp)
                    .padding(top = Spacing.m, bottom = Spacing.m, end = Spacing.m)
                    .onFocusChanged { onFocusChange(it.isFocused) }
                    .onGloballyPositioned { fieldOrigin = it.positionInWindow() },
            )
        }
        val rect = editorRect
        val textLayout = layout
        if (completion.isNotEmpty() && rect != null && textLayout != null && value.text.length == textLayout.layoutInput.text.length) {
            val caret = textLayout.getCursorRect(value.selection.start.coerceIn(0, value.text.length))
            val top = fieldOrigin.y + caret.top
            // A cursor scrolled out of the editor has no line to hang the list from.
            if (top >= rect.top && fieldOrigin.y + caret.bottom <= rect.bottom) {
                CompletionPopup(
                    items = completion,
                    selected = completionRow,
                    prefix = completionPrefix(value),
                    anchor = CompletionAnchor(
                        cursorX = (fieldOrigin.x + caret.left).roundToInt(),
                        cursorTop = top.roundToInt(),
                        cursorBottom = (fieldOrigin.y + caret.bottom).roundToInt(),
                        editorBottom = rect.bottom.roundToInt(),
                        windowWidth = windowWidth,
                    ),
                    onPick = onCompletionPick,
                )
            }
        }
    }
}

/** The word the cursor is touching, for the bold part of each row. */
private fun completionPrefix(value: TextFieldValue): String {
    val at = value.selection.start.coerceIn(0, value.text.length)
    var start = at
    while (start > 0 && (value.text[start - 1].isLetterOrDigit() || value.text[start - 1] == '_')) start--
    return value.text.substring(start, at)
}
