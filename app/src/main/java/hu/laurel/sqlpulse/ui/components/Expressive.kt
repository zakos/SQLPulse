package hu.laurel.sqlpulse.ui.components

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LoadingIndicatorDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumExtendedFloatingActionButton
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import hu.laurel.sqlpulse.ui.theme.Spacing

/*
 * The app's Material 3 Expressive pieces, in one place so every screen waits, toggles and moves the
 * same way. Each wraps a 1.5.0 component with the app's own colours and sizes; the screens call
 * these rather than the components, so a change of mind is made here once.
 */

/**
 * A wait with no measurable end: connecting, reading a schema, a server's process list.
 *
 * The expressive loading indicator rather than a spinner: it is meant for exactly the waits of a
 * few seconds this app has, and its morphing shape reads as "working" from across a room.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun WaitIndicator(
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    color: Color = LoadingIndicatorDefaults.indicatorColor,
) {
    LoadingIndicator(modifier = modifier.size(size), color = color)
}

/**
 * A wait that stands in for a whole page or panel, centred in the width it is given. Contained, so
 * it still reads against a grid or a map drawn behind it.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PageWaitIndicator(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth().padding(Spacing.l), contentAlignment = Alignment.Center) {
        ContainedLoadingIndicator()
    }
}

/**
 * The strip under a bar while something runs: the wavy linear indicator, determinate when the
 * caller knows how far along it is ([progress] not null), indeterminate otherwise.
 *
 * A strip rather than a [WaitIndicator] where the wait belongs to a row above it (a running query,
 * a backup, a search) and the layout under it must not jump when the wait ends.
 */
@Composable
fun ProgressStrip(modifier: Modifier = Modifier, progress: (() -> Float)? = null) {
    if (progress == null) {
        LinearWavyProgressIndicator(modifier = modifier.fillMaxWidth())
    } else {
        LinearWavyProgressIndicator(progress = progress, modifier = modifier.fillMaxWidth())
    }
}

/**
 * An icon button that is on or off — a panel shown, a mode chosen. Round when off, a rounded
 * square on the tonal accent when on, so the state shows without reading the icon.
 */
@Composable
fun ToggleIconButton(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    IconToggleButton(
        checked = checked,
        onCheckedChange = onCheckedChange,
        shapes = IconButtonDefaults.toggleableShapes(
            shape = CircleShape,
            pressedShape = RoundedCornerShape(8.dp),
            checkedShape = RoundedCornerShape(12.dp),
        ),
        colors = IconButtonDefaults.iconToggleButtonColors(
            checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
        modifier = modifier,
        content = content,
    )
}

/**
 * The one big button of a list screen: the medium extended FAB, on the accent, folded to its icon
 * while the list is being read further down so it covers less of it.
 */
@Composable
fun PrimaryExtendedFab(
    text: @Composable () -> Unit,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
    expanded: Boolean,
    modifier: Modifier = Modifier,
) {
    MediumExtendedFloatingActionButton(
        text = text,
        icon = icon,
        onClick = onClick,
        expanded = expanded,
        modifier = modifier,
        shape = MaterialTheme.shapes.largeIncreased,
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
    )
}

/** True while [state] is at its top: the moment a folded FAB opens up again. */
@Composable
fun rememberFabExpanded(state: LazyListState): Boolean {
    val expanded by remember(state) {
        derivedStateOf { state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0 }
    }
    return expanded
}

/**
 * How a bar that opens inside a column (find and replace, the filter, an open transaction)
 * arrives: the motion scheme's spatial spring for the height, its effects spec for the fade, so it
 * moves like the components around it instead of on a clock of its own.
 */
@Composable
fun barEnter(): EnterTransition {
    val motion = MaterialTheme.motionScheme
    return expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec())
}

/** The way back out for [barEnter]: quicker, as leaving needs less attention than arriving. */
@Composable
fun barExit(): ExitTransition {
    val motion = MaterialTheme.motionScheme
    return shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec())
}

/**
 * A dropdown menu in the 1.5.0 expressive style: a popup holding one rounded group, items whose
 * shape morphs when chosen. Same anchor rules as [androidx.compose.material3.DropdownMenu]: put
 * it in a Box with the button that opens it.
 */
@Composable
fun AppMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenuPopup(expanded = expanded, onDismissRequest = onDismissRequest) {
        AppMenuGroup(modifier = modifier, content = content)
    }
}

/**
 * The visible part of an [AppMenu], apart from its popup so the screenshot tests can draw it.
 *
 * The group's shape is given outright: Material's default for an unhovered group is the theme's
 * small, which in this theme is the chips' full round and would turn a tall menu into a capsule.
 */
@Composable
fun AppMenuGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenuGroup(
        shapes = MenuDefaults.groupShapes(
            shape = MaterialTheme.shapes.large,
            inactiveShape = MaterialTheme.shapes.large,
        ),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier,
        content = content,
    )
}

/**
 * One entry of an [AppMenu]. [selected] marks the current choice in a menu that picks one (a
 * database): the entry sits on the tonal accent with rounder corners.
 */
@Composable
fun AppMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
    leadingIcon: @Composable (() -> Unit)? = null,
) {
    SelectableDropdownMenuItem(
        selected = selected,
        onClick = onClick,
        text = text,
        shapes = MenuDefaults.itemShapes(
            shape = RoundedCornerShape(4.dp),
            selectedShape = MaterialTheme.shapes.medium,
        ),
        modifier = modifier,
        leadingIcon = leadingIcon,
        enabled = enabled,
        colors = MenuDefaults.selectableItemColors(
            // Unchosen entries on the group's own colour, not on a darker plate each.
            containerColor = Color.Transparent,
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    )
}
