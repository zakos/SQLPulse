package hu.laurel.sqlpulse.ui.screenshots

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import hu.laurel.sqlpulse.ui.components.AppMenuGroup
import hu.laurel.sqlpulse.ui.components.AppMenuItem
import hu.laurel.sqlpulse.ui.components.PageWaitIndicator
import hu.laurel.sqlpulse.ui.components.ProgressStrip
import hu.laurel.sqlpulse.ui.components.WaitIndicator
import hu.laurel.sqlpulse.ui.query.QueryEditorContent
import hu.laurel.sqlpulse.ui.query.QueryEditorUiState
import hu.laurel.sqlpulse.ui.query.QueryTab
import hu.laurel.sqlpulse.ui.theme.MonoStyles
import org.junit.Rule
import org.junit.Test

/**
 * The Material 3 Expressive states the other shots do not reach: a query running inside an open
 * transaction, a result with its filter bar open, the menu as it opens, and the waits.
 */
class ExpressiveShots {
    @get:Rule
    val paparazzi = designPaparazzi()

    @Test
    fun runningInTransaction() = paparazzi.screen {
        QueryEditorContent(
            onBack = {},
            viewModel = FakeQueryController(
                editorState().copy(running = true, inTransaction = true, readOnly = false),
            ),
        )
    }

    @Test
    fun resultWithFilterOpen() = paparazzi.screen {
        val state = editorState()
        QueryEditorContent(
            onBack = {},
            viewModel = FakeQueryController(
                state.copy(
                    tabs = state.tabs.map {
                        it.copy(result = QueryEditorShots.RESULT, editorCollapsed = true, filterOpen = true)
                    },
                ),
            ),
        )
    }

    /** The menu's group as it shows in its popup, which Paparazzi does not capture. */
    @Test
    fun menu() = paparazzi.screen {
        Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            AppMenuGroup(modifier = Modifier.width(220.dp)) {
                AppMenuItem(text = { Text("billing", style = MonoStyles.cell) }, onClick = {}, selected = true)
                AppMenuItem(text = { Text("shop", style = MonoStyles.cell) }, onClick = {})
                AppMenuItem(text = { Text("reports", style = MonoStyles.cell) }, onClick = {})
            }
            AppMenuGroup(modifier = Modifier.width(220.dp)) {
                AppMenuItem(text = { Text("Séma-térkép") }, onClick = {}, leadingIcon = { Icon(Icons.Default.AccountTree, null) })
                AppMenuItem(text = { Text("Pulzus") }, onClick = {}, leadingIcon = { Icon(Icons.Default.MonitorHeart, null) })
                AppMenuItem(text = { Text("Szerver") }, onClick = {}, leadingIcon = { Icon(Icons.Default.Dns, null) })
                AppMenuItem(text = { Text("Tárhely") }, onClick = {}, enabled = false, leadingIcon = { Icon(Icons.Default.Storage, null) })
            }
        }
    }

    @Test
    fun waits() = paparazzi.screen {
        Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Text("PageWaitIndicator", style = MaterialTheme.typography.labelLarge)
            PageWaitIndicator()
            Text("WaitIndicator", style = MaterialTheme.typography.labelLarge)
            WaitIndicator()
            Text("ProgressStrip 40%", style = MaterialTheme.typography.labelLarge)
            ProgressStrip(progress = { 0.4f })
            Text("ProgressStrip", style = MaterialTheme.typography.labelLarge)
            ProgressStrip()
        }
    }

    private fun editorState() = QueryEditorUiState(
        tabs = listOf(QueryTab(id = 1, title = "napi bevétel", sql = QueryEditorShots.SQL, database = "billing")),
        activeTabId = 1,
        databases = listOf("billing", "shop"),
        connectionName = "Számlázó",
    )
}
