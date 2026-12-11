package hu.laurel.sqlpulse.ui.flows

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.schema.CachedColumn
import hu.laurel.sqlpulse.data.schema.CachedIndex
import hu.laurel.sqlpulse.data.schema.CachedStructure
import hu.laurel.sqlpulse.data.schema.CachedTable
import hu.laurel.sqlpulse.data.schema.SchemaCapture
import hu.laurel.sqlpulse.data.schema.SchemaDiff
import hu.laurel.sqlpulse.data.schema.SchemaDiffOptions
import hu.laurel.sqlpulse.data.schema.SchemaDiffSide
import hu.laurel.sqlpulse.ui.schemadiff.DiffSide
import hu.laurel.sqlpulse.ui.schemadiff.SchemaDiffController
import hu.laurel.sqlpulse.ui.schemadiff.SchemaDiffScreenContent
import hu.laurel.sqlpulse.ui.schemadiff.SchemaDiffSideState
import hu.laurel.sqlpulse.ui.schemadiff.SchemaDiffUiState
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Test

class SchemaDiffFlowTest : FlowTest() {

    private val dev = capture("shop_dev", withPhone = true)
    private val prod = capture("shop", withPhone = false)

    private val state = MutableStateFlow(
        SchemaDiffUiState(
            connections = listOf(DEV, PROD, SQLITE),
            liveConnectionId = 3,
            a = SchemaDiffSideState(connectionId = 3, database = "shop_dev", databases = listOf("shop_dev", "shop_test"), capture = dev),
            b = SchemaDiffSideState(connectionId = 1, database = "shop", databases = listOf("shop"), capture = prod),
            result = SchemaDiff.compare(dev.side, prod.side, SchemaDiffOptions()),
            now = NOW,
        ),
    )
    private val controller = mockk<SchemaDiffController>(relaxed = true) {
        every { uiState } returns state
    }
    private var backs = 0

    private fun showDiff() = show { SchemaDiffScreenContent(onBack = { backs++ }, viewModel = controller) }

    @Test
    fun theBarSwapsTheSidesAndGoesBack() {
        showDiff()

        tapDescribed(str(R.string.schemadiff_swap))
        tapDescribed(str(R.string.cancel))

        verify { controller.swap() }
        assertEquals(1, backs)
    }

    @Test
    fun eachSidePicksItsConnectionAndDatabase() {
        showDiff()

        tap("Webshop dev")
        compose.onAllNodesWithText("Leltár").onLast().performClick()
        verify { controller.selectConnection(DiffSide.A, 9) }

        tap("shop_dev")
        tap("shop_test")
        verify { controller.selectDatabase(DiffSide.A, "shop_test") }
    }

    @Test
    fun onlyTheLiveSideCanBeReadAgain() {
        showDiff()

        text(str(R.string.schemadiff_live)).assertIsDisplayed()
        text(str(R.string.schemadiff_offline).uppercase()).performScrollTo().assertIsDisplayed()
        // One refresh button, on side A, which has the open session.
        compose.onAllNodes(hasText(str(R.string.schemadiff_refresh))).assertCountEquals(1)
        tap(str(R.string.schemadiff_refresh))
        verify { controller.refresh(DiffSide.A) }
        verify(exactly = 0) { controller.refresh(DiffSide.B) }
    }

    @Test
    fun aRefreshInProgressAndAFailedOneAreShown() {
        state.update { it.copy(a = it.a.copy(progress = 17 to 42), b = it.b.copy(refreshFailed = true)) }
        showDiff()

        text(str(R.string.schemadiff_refreshing, 17, 42)).assertIsDisplayed()
        text(str(R.string.schemadiff_refresh_failed)).assertIsDisplayed()
        compose.onAllNodes(hasText(str(R.string.schemadiff_refresh))).assertCountEquals(0)
    }

    @Test
    fun theOptionsToggleOneAtATime() {
        showDiff()

        compose.onNode(hasText(str(R.string.schemadiff_opt_case)) and isSelectable()).performScrollTo().performClick()
        verify { controller.setOptions(SchemaDiffOptions().let { it.copy(ignoreIdentifierCase = !it.ignoreIdentifierCase) }) }
        compose.onNode(hasText(str(R.string.schemadiff_opt_order)) and isSelectable()).performScrollTo().performClick()
        verify { controller.setOptions(SchemaDiffOptions().let { it.copy(compareColumnOrder = !it.compareColumnOrder) }) }
    }

    @Test
    fun theFirstChangedTableStartsOpenAndFoldsOnATap() {
        showDiff()

        text("phone", substring = true).performScrollTo().assertIsDisplayed()
        text("customers").performScrollTo().performClick()
        compose.onAllNodes(hasText("phone", substring = true)).assertCountEquals(0)
    }

    @Test
    fun differentEnginesAreNotCompared() {
        state.update { it.copy(b = SchemaDiffSideState(connectionId = 9), result = null) }
        showDiff()

        text(str(R.string.schemadiff_engines_differ, "MySQL", "SQLite")).performScrollTo().assertIsDisplayed()
        compose.onAllNodes(hasText(str(R.string.schemadiff_waiting))).assertCountEquals(0)
    }

    @Test
    fun withNoResultYetTheScreenWaits() {
        state.update { it.copy(b = SchemaDiffSideState(), result = null) }
        showDiff()

        text(str(R.string.schemadiff_waiting)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun withoutConnectionsThereIsNothingToCompare() {
        state.value = SchemaDiffUiState()
        showDiff()

        text(str(R.string.schemadiff_no_connections)).assertIsDisplayed()
    }

    private fun capture(database: String, withPhone: Boolean): SchemaCapture {
        val columns = listOfNotNull(
            CachedColumn("id", "int unsigned", false, null, true, "auto_increment", null, 0),
            CachedColumn("email", "varchar(255)", false, null, false, null, null, 1),
            CachedColumn("phone", "varchar(32)", true, null, false, null, null, 2).takeIf { withPhone },
        )
        val table = CachedTable(database, "customers", "TABLE", null, null, "InnoDB", "utf8mb4_0900_ai_ci", null, null)
        val structure = CachedStructure(columns, listOf(CachedIndex("PRIMARY", true, listOf("id"), 0)), emptyList(), checks = emptyList())
        return SchemaCapture(
            side = SchemaDiffSide(database, listOf(table), mapOf("customers" to structure), viewDefinitions = emptyMap(), triggers = emptyList()),
            tablesCapturedAt = NOW - 60_000,
            structuresCaptured = 1,
            oldestStructureAt = NOW - 60_000,
        )
    }

    private companion object {
        const val NOW = 1_790_000_000_000L

        fun connection(id: Long, name: String, engine: String = "MYSQL") = ConnectionEntity(
            id = id, name = name, color = "Blue", sshHost = "", sshUser = "", sshKeyId = null,
            dbHost = "db", database = "shop", dbUser = "app", engine = engine,
        )

        val PROD = connection(1, "Webshop")
        val DEV = connection(3, "Webshop dev")
        val SQLITE = connection(9, "Leltár", engine = "SQLITE")
    }
}
