package hu.laurel.sqlpulse.ui.flows.fakes

import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.db.QueryHistoryEntity
import hu.laurel.sqlpulse.data.db.SavedQueryEntity
import hu.laurel.sqlpulse.data.query.KeyBar
import hu.laurel.sqlpulse.data.query.KeyBarConfig
import hu.laurel.sqlpulse.data.query.KeyBarItem
import hu.laurel.sqlpulse.data.query.Snippet
import hu.laurel.sqlpulse.data.sql.CellType
import hu.laurel.sqlpulse.data.sql.CellValue
import hu.laurel.sqlpulse.data.sql.ColumnMeta
import hu.laurel.sqlpulse.data.sql.ResultTable
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.ui.query.QueryEditorController
import hu.laurel.sqlpulse.ui.query.QueryEditorUiState
import hu.laurel.sqlpulse.ui.query.QueryTab
import hu.laurel.sqlpulse.ui.query.ResultEditController
import hu.laurel.sqlpulse.ui.query.ResultEditUiState
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The query screen's controller as a relaxed mock over state the test owns: every action is
 * recorded for `verify`, and every flow is a [MutableStateFlow] the test can push a new state into.
 */
class QueryEditorFake(
    initial: QueryEditorUiState = connectedState(),
    edit: ResultEditUiState = ResultEditUiState(),
) {
    val state = MutableStateFlow(initial)
    val editState = MutableStateFlow(edit)
    val history = MutableStateFlow<List<QueryHistoryEntity>>(emptyList())
    val favourites = MutableStateFlow<List<SavedQueryEntity>>(emptyList())
    val snippets = MutableStateFlow<List<Snippet>>(emptyList())
    val keyBar = MutableStateFlow<List<KeyBarItem>>(KeyBar.visible(KeyBarConfig.DEFAULT))
    val session = MutableStateFlow<SqlSessionState>(SqlSessionState.Ready(CONNECTION, "8.0.39"))

    val editing: ResultEditController = mockk(relaxed = true) {
        every { state } returns editState
    }

    val controller: QueryEditorController = mockk(relaxed = true) {
        every { uiState } returns this@QueryEditorFake.state
        every { history } returns this@QueryEditorFake.history
        every { favourites } returns this@QueryEditorFake.favourites
        every { snippets } returns this@QueryEditorFake.snippets
        every { keyBar } returns this@QueryEditorFake.keyBar
        every { sessionState } returns session
        every { resultEditing } returns editing
        every { canExportFull() } returns false
    }

    /** Changes the active tab, the way the view model's store does. */
    fun updateActive(block: (QueryTab) -> QueryTab) {
        val current = state.value
        state.value = current.copy(tabs = current.tabs.map { if (it.id == current.activeTabId) block(it) else it })
    }

    companion object {
        val CONNECTION = ConnectionEntity(
            id = 7,
            name = "Számlázó",
            color = "Amber",
            sshHost = "jump.test.local",
            sshUser = "deploy",
            sshKeyId = null,
            dbHost = "10.0.4.12",
            database = "billing",
            dbUser = "app_rw",
            environment = "TEST",
        )

        fun connectedState(sql: String = "SELECT * FROM invoices", readOnly: Boolean = false) = QueryEditorUiState(
            tabs = listOf(QueryTab(id = 1, title = "napi bevétel", sql = sql, database = "billing")),
            activeTabId = 1,
            databases = listOf("billing", "shop"),
            connectionName = "Számlázó",
            connectionId = 7,
            readOnly = readOnly,
        )

        val RESULT = ResultTable(
            columns = listOf(
                ColumnMeta("id", CellType.NUMBER, "BIGINT", "invoices"),
                ColumnMeta("ugyfel", CellType.TEXT, "VARCHAR", "invoices"),
                ColumnMeta("osszeg", CellType.NUMBER, "DECIMAL", "invoices"),
            ),
            rows = listOf(
                listOf(CellValue.Number("20418"), CellValue.Text("Kovács Anna"), CellValue.Number("184500")),
                listOf(CellValue.Number("20417"), CellValue.Text("Bartos Kft."), CellValue.Number("1240000")),
                listOf(CellValue.Number("20416"), CellValue.Text("Nagy Péter"), CellValue.Null),
            ),
            limitAdded = true,
            durationMs = 38,
        )
    }
}
