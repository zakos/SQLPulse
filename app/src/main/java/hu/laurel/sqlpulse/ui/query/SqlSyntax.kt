package hu.laurel.sqlpulse.ui.query

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import hu.laurel.sqlpulse.data.sql.SqlHighlighter
import hu.laurel.sqlpulse.data.sql.TokenRole
import hu.laurel.sqlpulse.data.sql.dialect.MySqlDialect
import hu.laurel.sqlpulse.data.sql.dialect.SqlSyntax
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors

/**
 * Syntax highlighting for the editor and for every block of SQL the app shows (§7.4).
 *
 * The tokenising lives in [SqlHighlighter], which knows nothing about Compose; this only paints
 * the ranges it returns. Nothing is inserted or removed, so offsets in the result are the
 * source's own.
 */
class SqlHighlighting(
    private val plain: Color,
    private val keyword: Color,
    private val string: Color,
    private val number: Color,
    private val comment: Color,
    private val identifier: Color,
    private val parameter: Color,
    /** The engine's quoting, comments and keywords; MySQL's until a session says otherwise. */
    private val syntax: SqlSyntax = MySqlDialect,
) {

    fun annotate(source: String): AnnotatedString = AnnotatedString.Builder(source).apply {
        addStyle(SpanStyle(color = plain), 0, source.length)
        SqlHighlighter.tokenize(source, syntax.grammar, syntax.keywords).forEach { token ->
            val style = when (token.role) {
                TokenRole.KEYWORD -> SpanStyle(color = keyword, fontWeight = FontWeight.Medium)
                TokenRole.STRING -> SpanStyle(color = string)
                TokenRole.NUMBER -> SpanStyle(color = number)
                TokenRole.COMMENT -> SpanStyle(color = comment)
                TokenRole.QUOTED_IDENTIFIER -> SpanStyle(color = identifier)
                TokenRole.PARAMETER -> SpanStyle(color = parameter, fontWeight = FontWeight.Medium)
            }
            // Tokenising is defensive, but never trust a range against a live text field.
            val end = token.end.coerceAtMost(source.length)
            if (token.start < end) addStyle(style, token.start, end)
        }
    }.toAnnotatedString()
}

/**
 * The highlighting in the theme's colours, the same wherever SQL appears: the editor, the
 * confirmation cards, the running statements and the write log all read alike.
 */
@Composable
fun rememberSqlHighlighting(syntax: SqlSyntax = MySqlDialect): SqlHighlighting {
    val semantic = LocalSemanticColors.current
    val plain = MaterialTheme.colorScheme.onSurface
    val keyword = MaterialTheme.colorScheme.primary
    return remember(semantic, plain, keyword, syntax) {
        SqlHighlighting(
            plain = plain,
            keyword = keyword,
            string = semantic.success,
            number = semantic.cellNumber,
            comment = semantic.cellNull,
            identifier = semantic.cellDate,
            parameter = semantic.warning,
            syntax = syntax,
        )
    }
}
