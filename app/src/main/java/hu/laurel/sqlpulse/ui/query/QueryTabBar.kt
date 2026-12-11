package hu.laurel.sqlpulse.ui.query

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.key
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.Spacing

/**
 * The tab strip, in the two shapes it needs.
 *
 * On a wide window the tabs are a scrolling row of chips: there is room for several names, and
 * seeing them all at once is the point of having them.
 *
 * On a phone there is no such room, and a strip of chips there is actively harmful. At 360dp a row
 * of four names either elides every one of them down to "SEL…" — which tells you nothing about
 * which tab is which — or scrolls sideways, directly above an editor that also scrolls sideways,
 * so a horizontal swipe becomes a guess about which of the two will take it. Worse, the strip
 * grows as tabs are added, eating the four or five lines of SQL the editor has to begin with.
 *
 * So the phone gets one row that never grows: the name of the tab you are in, "3/5" so you know
 * there are others and where you are among them, and a tap to open the full list as a menu, where
 * every name has the whole width and closing one is a deliberate second target. Vertical space is
 * fixed, the names are legible, and nothing competes with the editor for a sideways swipe.
 */
@Composable
internal fun QueryTabBar(
    tabs: List<QueryTab>,
    activeId: Long,
    onSelect: (Long) -> Unit,
    onNew: () -> Unit,
    onRename: (Long) -> Unit,
    onDuplicate: (Long) -> Unit,
    onClose: (Long) -> Unit,
) {
    val semantic = LocalSemanticColors.current
    var menuOpen by remember { mutableStateOf(false) }

    // One strip of tabs on every width, as in the design: each open query is visible and one tap
    // away, the way tabs are in any editor. The active one is lifted onto a surface of its own.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                drawRect(
                    semantic.hairline,
                    topLeft = Offset(0f, size.height - 1.dp.toPx()),
                    size = size.copy(height = 1.dp.toPx()),
                )
            }
            .padding(start = Spacing.m, end = Spacing.xs, bottom = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        LazyRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            itemsIndexed(tabs, key = { _, tab -> tab.id }) { index, tab ->
                val active = tab.id == activeId
                Row(
                    modifier = Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) MaterialTheme.colorScheme.surface else Color.Transparent)
                        .border(
                            1.dp,
                            if (active) MaterialTheme.colorScheme.outline else Color.Transparent,
                            RoundedCornerShape(10.dp),
                        )
                        .selectable(selected = active, role = Role.Tab) { onSelect(tab.id) }
                        .padding(start = Spacing.m, end = if (tabs.size > 1) Spacing.xs else Spacing.m),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // The dot is the whole mark: a tab whose text is not a favourite yet.
                    if (tab.unsaved) {
                        Box(Modifier.size(6.dp).background(semantic.warning, CircleShape))
                    }
                    Text(
                        text = tabLabel(tab, index),
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = if (active) MaterialTheme.colorScheme.onSurface else semantic.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 160.dp),
                    )
                    if (tabs.size > 1) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) { onClose(tab.id) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = stringResource(R.string.query_tab_close),
                                tint = semantic.textSecondary,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }
        }

        IconButton(onClick = onNew) {
            Icon(Icons.Default.Add, contentDescription = stringResource(R.string.query_tab_new))
        }

        // Rename, duplicate and close act on the tab you are in, so they are one menu in both
        // layouts rather than a second control per chip.
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.query_tab_switch))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.query_tab_rename)) },
                    onClick = {
                        menuOpen = false
                        onRename(activeId)
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.query_tab_duplicate)) },
                    onClick = {
                        menuOpen = false
                        onDuplicate(activeId)
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.query_tab_close)) },
                    onClick = {
                        menuOpen = false
                        onClose(activeId)
                    },
                )
            }
        }
    }
}

/** A tab's name, its first line of SQL, or a number — in that order of preference. */
@Composable
private fun tabLabel(tab: QueryTab, index: Int): String =
    QueryTabs.label(tab) ?: stringResource(R.string.query_tab_untitled, index + 1)
