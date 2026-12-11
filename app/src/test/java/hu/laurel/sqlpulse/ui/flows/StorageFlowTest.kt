package hu.laurel.sqlpulse.ui.flows

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.schema.IndexRef
import hu.laurel.sqlpulse.data.schema.RedundantIndex
import hu.laurel.sqlpulse.data.schema.StorageSnapshot
import hu.laurel.sqlpulse.data.schema.StorageSort
import hu.laurel.sqlpulse.data.schema.StorageSource
import hu.laurel.sqlpulse.data.schema.StorageTable
import hu.laurel.sqlpulse.data.schema.UnavailableKind
import hu.laurel.sqlpulse.data.schema.UnusedIndexes
import hu.laurel.sqlpulse.ui.storage.StorageController
import hu.laurel.sqlpulse.ui.storage.StorageScreenContent
import hu.laurel.sqlpulse.ui.storage.StorageUiState
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Test

class StorageFlowTest : FlowTest() {

    private val state = MutableStateFlow(StorageUiState(connected = true, database = "webshop", snapshot = SNAPSHOT))
    private val controller = mockk<StorageController>(relaxed = true) {
        every { uiState } returns state
    }
    private var backs = 0
    private val opened = mutableListOf<String>()

    private fun showStorage() = show {
        StorageScreenContent(onBack = { backs++ }, onOpenTable = { db, t -> opened += "$db.$t" }, viewModel = controller)
    }

    @Test
    fun aTableRowOpensTheTable() {
        showStorage()

        tap("orders")
        assertEquals(listOf("webshop.orders"), opened)
    }

    @Test
    fun theSortChipsAndRefreshAskTheController() {
        showStorage()

        compose.onNode(hasText(str(R.string.storage_sort_rows)) and isSelectable()).performClick()
        compose.onNode(hasText(str(R.string.storage_sort_name)) and isSelectable()).performClick()
        tapDescribed(str(R.string.refresh))

        verify { controller.setSort(StorageSort.ROWS) }
        verify { controller.setSort(StorageSort.NAME) }
        verify { controller.refresh() }
    }

    @Test
    fun unusedAndRedundantIndexesAreListed() {
        showStorage()

        text(str(R.string.storage_unused_title).uppercase()).performScrollTo().assertIsDisplayed()
        text("idx_legacy_ref", substring = true).performScrollTo().assertIsDisplayed()
        text(str(R.string.storage_redundant_covered, "idx_order_product (order_id, product_id)"), substring = true)
            .performScrollTo().assertIsDisplayed()
    }

    @Test
    fun anUnavailableSourceSaysWhy() {
        state.update {
            it.copy(snapshot = SNAPSHOT.copy(unused = StorageSource.Unavailable(UnavailableKind.USERSTAT_OFF)))
        }
        showStorage()

        text(str(R.string.storage_unavailable_userstat)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun anEmptyDatabaseOffersARefresh() {
        state.update { it.copy(snapshot = SNAPSHOT.copy(tables = emptyList())) }
        showStorage()

        text(str(R.string.storage_empty_body)).assertIsDisplayed()
        compose.onNode(hasText(str(R.string.refresh)) and !hasContentDescription(str(R.string.refresh))).performClick()
        verify { controller.refresh() }
    }

    @Test
    fun beforeTheFirstReadingAnErrorIsShown() {
        state.update { it.copy(snapshot = null, error = "Nincs jog az information_schema.TABLES olvasásához.") }
        showStorage()

        text("Nincs jog az information_schema.TABLES olvasásához.").assertIsDisplayed()
    }

    @Test
    fun withoutASessionOrADatabaseTheScreenOffersTheWayBack() {
        state.value = StorageUiState()
        showStorage()
        text(str(R.string.storage_no_session_title)).assertIsDisplayed()
        compose.onAllNodes(hasContentDescription(str(R.string.refresh))).assertCountEquals(0)
        tap(str(R.string.cancel))

        state.value = StorageUiState(connected = true)
        text(str(R.string.storage_no_database_title)).assertIsDisplayed()
        tap(str(R.string.cancel))

        assertEquals(2, backs)
    }

    private companion object {
        fun table(name: String, dataMb: Long, rows: Long) = StorageTable(
            name = name, engine = "InnoDB", rowFormat = "Dynamic", rowsEstimate = rows,
            dataBytes = dataMb shl 20, indexBytes = 0, freeBytes = 0,
            autoIncrement = null, autoIncrementType = null,
            createTime = null, updateTime = null, collation = "utf8mb4_0900_ai_ci", indexes = emptyList(),
        )

        val SNAPSHOT = StorageSnapshot(
            database = "webshop",
            tables = listOf(table("orders", 420, 2_100_300), table("customers", 96, 310_200)),
            indexSizesAvailable = true,
            unused = StorageSource.Loaded(UnusedIndexes(listOf(IndexRef("orders", "idx_legacy_ref")), fromUserstat = false)),
            redundant = StorageSource.Loaded(
                listOf(RedundantIndex("orders", "idx_order", "order_id", "idx_order_product", "order_id, product_id")),
            ),
            uptimeSeconds = 41 * 86_400L,
        )
    }
}
