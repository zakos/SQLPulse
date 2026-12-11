package hu.laurel.sqlpulse.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.MonoStyles
import hu.laurel.sqlpulse.ui.theme.Spacing

/**
 * A choice between a few options: a connected button group (Material 3 Expressive). The options
 * sit edge to edge with small inner corners; the chosen one morphs to a pill on the tonal accent,
 * so which one is on reads from the shape as well as the colour. Radio semantics, so TalkBack
 * reads it as one choice.
 *
 * The labels stay one line: the group is used in narrow forms, where an ellipsis is better than a
 * second row.
 */
@Composable
fun <T> SegmentedChoice(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = LocalSemanticColors.current
    val colors = ToggleButtonDefaults.colors(
        // The highest container rather than the raised surface: the group also sits on bottom
        // sheets, which are the raised surface, and there its segments vanished.
        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = semantic.textSecondary,
        checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
        checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { index, option ->
            val on = option == selected
            ToggleButton(
                checked = on,
                // Tapping the chosen option again keeps it chosen: a radio group, not a switch.
                onCheckedChange = { onSelect(option) },
                modifier = Modifier
                    .weight(1f)
                    .semantics { role = Role.RadioButton },
                shapes = when {
                    options.size == 1 -> ToggleButtonDefaults.shapesFor(ToggleButtonDefaults.size)
                    index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    index == options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                colors = colors,
                // Far tighter than the default 16dp a side: four engine names have to fit a phone.
                contentPadding = PaddingValues(horizontal = Spacing.xs),
            ) {
                // The design's small label size: at labelLarge "PostgreSQL" and "SQL Server" no
                // longer fit a quarter of a phone's width.
                Text(
                    label(option),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Rows that belong together, as Material 3 Expressive draws a segmented list: one rounded block
 * whose segments stand [ListItemDefaults.SegmentedGap] apart, the outer corners the card's 16 and
 * the inner ones small. The gaps do what the hairlines under each row used to, and the block shows
 * where a group ends without a caption having to.
 *
 * Each segment is a column of its own, so a row and the slider under it stay one segment.
 */
@Composable
fun SegmentedGroup(
    vararg segments: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = Spacing.l),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
    ) {
        segments.forEachIndexed { index, segment ->
            Surface(
                shape = segmentShape(index, segments.size),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(content = segment)
            }
        }
    }
}

private val OuterCorner = 16.dp
private val InnerCorner = 4.dp

/** The corners of segment [index] of [count]: round where the block ends, small where it joins. */
private fun segmentShape(index: Int, count: Int) = RoundedCornerShape(
    topStart = if (index == 0) OuterCorner else InnerCorner,
    topEnd = if (index == 0) OuterCorner else InnerCorner,
    bottomStart = if (index == count - 1) OuterCorner else InnerCorner,
    bottomEnd = if (index == count - 1) OuterCorner else InnerCorner,
)

/**
 * One line of a settings-style list: a title, an optional line under it, and whatever belongs at
 * the end — a value, a switch, a chevron. Tappable when [onClick] is given. Meant to sit in a
 * [SegmentedGroup], which separates the rows; it draws no line of its own.
 */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
) {
    val semantic = LocalSemanticColors.current
    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = Spacing.l, vertical = Spacing.m),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
                subtitle?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp), color = semantic.textSecondary)
                }
            }
            trailing()
        }
    }
}

/** The value at the end of a [ListRow], in the monospace every figure is set in. */
@Composable
fun RowValue(text: String, chevron: Boolean = false) {
    val semantic = LocalSemanticColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text,
            style = MonoStyles.cell.copy(fontSize = 14.sp),
            color = semantic.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (chevron) {
            Icon(
                Icons.Default.ChevronRight,
                contentDescription = null,
                tint = semantic.textSecondary.copy(alpha = 0.6f),
                modifier = Modifier.padding(start = Spacing.xs).size(18.dp),
            )
        }
    }
}

/** A chevron alone, for a row that only leads somewhere. */
@Composable
fun RowChevron() {
    Icon(
        Icons.Default.ChevronRight,
        contentDescription = null,
        tint = LocalSemanticColors.current.textSecondary.copy(alpha = 0.6f),
        modifier = Modifier.size(18.dp),
    )
}
