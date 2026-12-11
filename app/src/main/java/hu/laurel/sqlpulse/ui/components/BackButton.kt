package hu.laurel.sqlpulse.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import hu.laurel.sqlpulse.R

/**
 * The way back out of a screen, for a top bar's navigation slot.
 *
 * One definition rather than one per screen: the arrow has to mirror in a right-to-left locale,
 * and the label is what TalkBack reads, so both are decided here once.
 */
@Composable
fun BackButton(onClick: () -> Unit, contentDescription: String = stringResource(R.string.cancel)) {
    IconButton(onClick = onClick) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = contentDescription)
    }
}
