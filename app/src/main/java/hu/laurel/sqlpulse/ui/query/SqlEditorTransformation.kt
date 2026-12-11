// The editor is still a value-based text field, and that field only colours text through a
// VisualTransformation. Both are deprecated in favour of TextFieldState and OutputTransformation;
// moving the editor over means rebuilding its selection, undo and completion wiring, which is a
// change of behaviour of its own and is left for a separate step. Until then the deprecation is
// confined to this file and to SqlEditorField.
@file:Suppress("DEPRECATION")

package hu.laurel.sqlpulse.ui.query

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

/** [SqlHighlighting] as the editor field takes it. Offsets map one to one. */
class SqlVisualTransformation(private val highlighting: SqlHighlighting) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText =
        TransformedText(highlighting.annotate(text.text), OffsetMapping.Identity)
}
