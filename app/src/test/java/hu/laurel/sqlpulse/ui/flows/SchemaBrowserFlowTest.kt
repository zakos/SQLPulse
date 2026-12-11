package hu.laurel.sqlpulse.ui.flows

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.schema.ObjectKind
import hu.laurel.sqlpulse.data.schema.RoutineKind
import hu.laurel.sqlpulse.data.schema.SchemaRoutine
import hu.laurel.sqlpulse.data.schema.SchemaTable
import hu.laurel.sqlpulse.data.schema.SchemaTrigger
import hu.laurel.sqlpulse.data.schema.TableKind
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import hu.laurel.sqlpulse.data.sql.dialect.EngineFeature
import hu.laurel.sqlpulse.ui.engine.EngineFeatures
import hu.laurel.sqlpulse.ui.engine.LocalEngineFeatures
import hu.laurel.sqlpulse.ui.flows.fakes.QueryEditorFake
import hu.laurel.sqlpulse.ui.schema.RoutineDefinition
import hu.laurel.sqlpulse.ui.schema.SchemaBrowserActions
import hu.laurel.sqlpulse.ui.schema.SchemaBrowserContent
import hu.laurel.sqlpulse.ui.schema.SchemaBrowserUiState
import org.junit.Assert.assertEquals
import org.junit.Test

class SchemaBrowserFlowTest : FlowTest() {

    private val calls = mutableListOf<String>()
    private var state by mutableStateOf(
        SchemaBrowserUiState(
            session = SqlSessionState.Ready(QueryEditorFake.CONNECTION, "8.0.39"),
            databases = listOf("billing", "shop"),
            selectedDatabase = "billing",
            tables = listOf(table("customers"), table("invoices")),
        ),
    )

    private val actions = SchemaBrowserActions(
        onBack = { calls += "back" },
        onOpenTable = { db, table -> calls += "table $db.$table" },
        onOpenQuery = { calls += "query" },
        onOpenServer = { calls += "server" },
        onOpenPulse = { calls += "pulse" },
        onOpenMap = { calls += "map" },
        onOpenSearch = { calls += "search" },
        onOpenStorage = { calls += "storage" },
        onRefresh = { calls += "refresh" },
        onSelectDatabase = { calls += "database $it" },
        onSelectObjectKind = { calls += "kind $it" },
        onFilter = { calls += "filter '$it'" },
        onShowRoutine = { calls += "routine ${it.name}" },
        onDismissRoutine = { calls += "dismiss routine" },
    )

    private fun showBrowser(engine: EngineFeatures? = null) = show {
        if (engine == null) {
            SchemaBrowserContent(state = state, capturedAt = null, actions = actions)
        } else {
            CompositionLocalProvider(LocalEngineFeatures provides engine) {
                SchemaBrowserContent(state = state, capturedAt = null, actions = actions)
            }
        }
    }

    @Test
    fun aTableOpensAndTheQueryButtonWrites() {
        showBrowser()

        tap("invoices")
        compose.onNodeWithText(str(R.string.query_title), useUnmergedTree = true).performClick()

        assertEquals(listOf("table billing.invoices", "query"), calls)
    }

    @Test
    fun theTopBarSearchesRefreshesAndGoesBack() {
        showBrowser()

        tapDescribed(str(R.string.dbsearch_open))
        tapDescribed(str(R.string.refresh))
        tapDescribed(str(R.string.cancel))

        assertEquals(listOf("search", "refresh", "back"), calls)
    }

    @Test
    fun theMenuOpensTheOtherScreens() {
        showBrowser()

        for (label in listOf(R.string.map_title, R.string.pulse_title, R.string.server_title, R.string.storage_title)) {
            tapDescribed(str(R.string.storage_more))
            tap(str(label))
        }

        assertEquals(listOf("map", "pulse", "server", "storage"), calls)
    }

    @Test
    fun aFileDatabaseOffersOnlyWhatItCanDo() {
        showBrowser(
            EngineFeatures(
                DatabaseEngine.SQLITE,
                EngineFeature.entries.toSet() - EngineFeature.PULSE - EngineFeature.SERVER_ACTIVITY - EngineFeature.DATABASE_SEARCH,
            ),
        )

        compose.onAllNodes(hasContentDescription(str(R.string.dbsearch_open))).assertCountEquals(0)
        tapDescribed(str(R.string.storage_more))
        text(str(R.string.map_title)).assertIsDisplayed()
        compose.onAllNodes(hasText(str(R.string.pulse_title))).assertCountEquals(0)
        compose.onAllNodes(hasText(str(R.string.server_title))).assertCountEquals(0)
    }

    @Test
    fun theDatabaseIsChosenFromTheTitle() {
        showBrowser()

        tap("billing")
        tap("shop")
        assertEquals(listOf("database shop"), calls)
    }

    @Test
    fun theSearchBoxAndTheKindChipsFilter() {
        showBrowser()

        field(str(R.string.schema_search)).performTextInput("inv")
        compose.onNode(hasText(str(R.string.schema_routines)) and isSelectable()).performClick()

        assertEquals(listOf("filter 'inv'", "kind ROUTINES"), calls)
    }

    @Test
    fun aFilterThatFindsNothingCanBeCleared() {
        state = state.copy(filter = "zzz")
        showBrowser()

        text(str(R.string.schema_no_tables_body)).assertIsDisplayed()
        tap(str(R.string.schema_clear_filter))
        tapDescribed(str(R.string.schema_clear_filter))

        assertEquals(listOf("filter ''", "filter ''"), calls)
    }

    @Test
    fun aRoutineOpensItsDefinitionAndATriggerItsTable() {
        val routine = SchemaRoutine("close_month", RoutineKind.PROCEDURE, returns = null, comment = null)
        state = state.copy(objectKind = ObjectKind.ROUTINES, routines = listOf(routine))
        showBrowser()

        tap("close_month")
        state = state.copy(routineDefinition = RoutineDefinition(routine, "CREATE PROCEDURE close_month() BEGIN END"))
        tapDescribed(str(R.string.ddl_copy))

        state = state.copy(
            routineDefinition = null,
            objectKind = ObjectKind.TRIGGERS,
            triggers = listOf(SchemaTrigger("trg_invoice_total", "invoices", "UPDATE", "AFTER")),
        )
        tap("trg_invoice_total")

        assertEquals(listOf("routine close_month", "table billing.invoices"), calls)
    }

    @Test
    fun withoutASessionTheScreenOffersTheWayBack() {
        state = SchemaBrowserUiState()
        showBrowser()

        text(str(R.string.schema_no_session_title)).assertIsDisplayed()
        tap(str(R.string.cancel))
        assertEquals(listOf("back"), calls)
    }

    @Test
    fun anErrorIsShownAboveTheList() {
        state = state.copy(error = "Nincs jogosultság az information_schema olvasásához.")
        showBrowser()

        text("Nincs jogosultság az information_schema olvasásához.").assertIsDisplayed()
    }

    private fun table(name: String) = SchemaTable(
        database = "billing",
        name = name,
        kind = TableKind.TABLE,
        approximateRows = 1_000,
        comment = null,
        engine = "InnoDB",
        collation = "utf8mb4_hungarian_ci",
        dataBytes = 16_384,
        indexBytes = 0,
    )
}
