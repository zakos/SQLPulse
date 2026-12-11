package hu.laurel.sqlpulse.ui.flows

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.schema.GraphEdge
import hu.laurel.sqlpulse.data.schema.SchemaLayout
import hu.laurel.sqlpulse.ui.map.SchemaMapController
import hu.laurel.sqlpulse.ui.map.SchemaMapScreenContent
import hu.laurel.sqlpulse.ui.map.SchemaMapUiState
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Test

class SchemaMapFlowTest : FlowTest() {

    private val state = MutableStateFlow(
        SchemaMapUiState(database = "billing", graph = SchemaLayout.build(listOf("invoices"), emptyList()), declaredCount = 1),
    )
    private val controller = mockk<SchemaMapController>(relaxed = true) {
        every { uiState } returns state
    }
    private var backs = 0
    private val opened = mutableListOf<Pair<String, String>>()

    private fun showMap() = show {
        SchemaMapScreenContent(onBack = { backs++ }, onOpenTable = { db, t -> opened += db to t }, viewModel = controller)
    }

    /**
     * The map is one canvas with no nodes of its own, so a box is tapped by where it is drawn: a lone
     * table is framed at full scale (2 px a unit here), centred, 16 dp below the bar, 80 px tall.
     */
    private fun tapMap(yBelowBar: Float) {
        val fit = described(str(R.string.map_fit)).fetchSemanticsNode().boundsInRoot
        val barBottom = fit.center.y * 2
        compose.onNode(isRoot()).performTouchInput { click(Offset(width / 2f, barBottom + yBelowBar)) }
    }

    @Test
    fun aTappedBoxIsSelectedAndEmptyGroundClearsIt() {
        showMap()

        tapMap(72f)
        verify { controller.select("invoices") }

        tapMap(600f)
        verify { controller.select(null) }
    }

    @Test
    fun theSelectedTableOpensOrCloses() {
        state.value = SchemaMapUiState(
            database = "billing",
            graph = SchemaLayout.build(
                listOf("customers", "invoices", "payments"),
                listOf(GraphEdge("invoices", "customers"), GraphEdge("payments", "invoices", guessed = true)),
            ),
            selected = "invoices",
            declaredCount = 1,
            guessedCount = 1,
        )
        showMap()

        text(str(R.string.map_references, 1, 1)).assertIsDisplayed()
        text(str(R.string.map_parents, "customers")).assertIsDisplayed()
        text(str(R.string.map_children, "payments*")).assertIsDisplayed()
        text("* " + str(R.string.map_guessed_link)).assertIsDisplayed()

        tap(str(R.string.map_open_table))
        assertEquals(listOf("billing" to "invoices"), opened)
        tap(str(R.string.cancel))
        verify { controller.select(null) }
    }

    @Test
    fun guessedLinksCanBeHidden() {
        state.update { it.copy(declaredCount = 2, guessedCount = 3) }
        showMap()

        text(str(R.string.map_some_guessed, 2, 3)).assertIsDisplayed()
        switchBeside(str(R.string.map_some_guessed, 2, 3)).performClick()
        verify { controller.setShowGuesses(false) }
    }

    @Test
    fun theBarGoesBackAndFramesTheMapAgain() {
        showMap()

        tapDescribed(str(R.string.map_fit))
        tapDescribed(str(R.string.cancel))
        assertEquals(1, backs)
        verify(exactly = 0) { controller.select(any()) }
    }

    @Test
    fun aMapWithNothingToDrawSaysWhy() {
        state.value = SchemaMapUiState()
        showMap()
        text(str(R.string.map_no_session)).assertIsDisplayed()

        state.value = SchemaMapUiState(database = "billing")
        text(str(R.string.map_empty)).assertIsDisplayed()

        state.value = SchemaMapUiState(database = "billing", error = "Az information_schema nem olvasható.")
        text("Az information_schema nem olvasható.").assertIsDisplayed()
    }
}
