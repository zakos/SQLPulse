package hu.laurel.sqlpulse.ui.schema

import hu.laurel.sqlpulse.ui.appLocale
import hu.laurel.sqlpulse.data.format.LocaleFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.schema.CacheAgeUnit
import hu.laurel.sqlpulse.data.schema.SchemaCache
import hu.laurel.sqlpulse.data.schema.SchemaCacheRepository
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.Shapes
import hu.laurel.sqlpulse.ui.theme.Spacing
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

/**
 * The line that says this schema came from the cache, and when it was taken (§11).
 *
 * It is shown whenever there is no live session and something was captured for this database.
 * Nothing about the lists below it changes to say so — a list looks the same whatever produced
 * it, which is precisely why this bar has to be here and has to be at the top, above the search
 * box and outside the scrolling area. The one mistake this feature could make is a stored schema
 * read as what the server says right now.
 *
 * The capture time is given twice on purpose: "3 hours ago" is what tells the reader whether to
 * trust it, and the date and time is what lets them check. The refresh action asks the browser
 * for the schema again, which is what a reconnect does with it.
 */
@Composable
internal fun SchemaCacheMarker(
    live: Boolean,
    capturedAt: Long?,
    onRefresh: () -> Unit,
) {
    if (live || capturedAt == null) return
    val semantic = LocalSemanticColors.current
    val age = SchemaCache.age(capturedAt, System.currentTimeMillis())
    val stale = SchemaCache.isStale(capturedAt, System.currentTimeMillis())
    val ago = when (age.unit) {
        CacheAgeUnit.JUST_NOW -> stringResource(R.string.cache_taken_just_now)
        CacheAgeUnit.MINUTES -> pluralStringResource(R.plurals.cache_taken_minutes, age.count, age.count)
        CacheAgeUnit.HOURS -> pluralStringResource(R.plurals.cache_taken_hours, age.count, age.count)
        CacheAgeUnit.DAYS -> pluralStringResource(R.plurals.cache_taken_days, age.count, age.count)
    }
    val taken = LocaleFormat.dateTime(capturedAt, appLocale())

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.l, vertical = Spacing.s)
            // Announced when it appears: a reader who is not looking at the top of the screen has
            // no other way of learning that what they are reading is not live.
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = Shapes.card,
        color = semantic.surfaceRaised,
    ) {
        Row(
            modifier = Modifier.padding(Spacing.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Default.History,
                contentDescription = null,
                tint = if (stale) semantic.warning else semantic.textSecondary,
            )
            Column(modifier = Modifier.weight(1f).padding(horizontal = Spacing.m)) {
                Text(
                    text = stringResource(R.string.cache_badge),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (stale) semantic.warning else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.cache_not_live),
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.textSecondary,
                )
                Text(
                    text = stringResource(R.string.cache_taken, ago, taken),
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.textSecondary,
                )
                if (stale) {
                    Text(
                        text = stringResource(R.string.cache_stale),
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.warning,
                    )
                }
            }
            TextButton(onClick = onRefresh) {
                Text(stringResource(R.string.cache_refresh))
            }
        }
    }
}

/**
 * When this database's schema was last captured, and nothing else.
 *
 * Its own view model rather than a field on [SchemaBrowserUiState]: the marker is about the
 * cache, not about the browser's state machine, and it has to keep working in the states where
 * that state machine has given up — a lost session clears the lists but the marker is exactly
 * what should appear then. Keeping it separate also means the browser's state class does not
 * grow a field that every screen showing a schema would then have to remember to set.
 */
@HiltViewModel
class SchemaCacheMarkerViewModel @Inject constructor(
    private val cache: SchemaCacheRepository,
) : ViewModel() {

    private val target = MutableStateFlow<Pair<Long, String>?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val capturedAt: StateFlow<Long?> = target
        .flatMapLatest { watched ->
            if (watched == null) {
                flowOf(null)
            } else {
                cache.observeTablesCapturedAt(watched.first, watched.second)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    /** Follows the connection and database on screen; null while there is neither. */
    fun watch(connectionId: Long?, database: String?) {
        target.value = if (connectionId != null && database != null) connectionId to database else null
    }

    private companion object {
        /** Long enough to survive a rotation without dropping the query and asking again. */
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
