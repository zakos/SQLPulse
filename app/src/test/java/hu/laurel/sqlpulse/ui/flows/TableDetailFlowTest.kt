package hu.laurel.sqlpulse.ui.flows

import android.net.Uri
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.csv.CsvImport
import hu.laurel.sqlpulse.data.csv.CsvTable
import hu.laurel.sqlpulse.data.csv.ImportPlan
import hu.laurel.sqlpulse.data.export.ExportFormat
import hu.laurel.sqlpulse.data.schema.ForeignKey
import hu.laurel.sqlpulse.data.schema.LinkColumn
import hu.laurel.sqlpulse.data.schema.LinkTrail
import hu.laurel.sqlpulse.data.schema.LookupOutcome
import hu.laurel.sqlpulse.data.schema.RowLink
import hu.laurel.sqlpulse.data.schema.SchemaColumn
import hu.laurel.sqlpulse.data.schema.SchemaIndex
import hu.laurel.sqlpulse.data.schema.TableStructure
import hu.laurel.sqlpulse.data.schema.TrailStep
import hu.laurel.sqlpulse.data.sql.ColumnFilter
import hu.laurel.sqlpulse.data.sql.EditKind
import hu.laurel.sqlpulse.data.sql.PreparedSql
import hu.laurel.sqlpulse.data.sql.RowEdit
import hu.laurel.sqlpulse.ui.connections.WriteBackPrompt
import hu.laurel.sqlpulse.ui.flows.fakes.QueryEditorFake
import hu.laurel.sqlpulse.ui.schema.ChildCount
import hu.laurel.sqlpulse.ui.schema.EditBlock
import hu.laurel.sqlpulse.ui.schema.EditConflict
import hu.laurel.sqlpulse.ui.schema.TableDetailController
import hu.laurel.sqlpulse.ui.schema.TableDetailScreenContent
import hu.laurel.sqlpulse.ui.schema.TableDetailUiState
import hu.laurel.sqlpulse.ui.schema.TableTab
import hu.laurel.sqlpulse.ui.schema.WalkState
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class TableDetailFlowTest : FlowTest() {

    private val state = MutableStateFlow(
        TableDetailUiState(database = "billing", table = "invoices", rows = QueryEditorFake.RESULT, canEdit = true),
    )
    private val controller = mockk<TableDetailController>(relaxed = true) {
        every { uiState } returns state
        every { requestLeave(any()) } answers { firstArg<() -> Unit>()() }
        every { parentLinkFor(any(), any()) } returns null
        every { walkParentLinkFor(any(), any()) } returns null
    }
    private var backs = 0
    private val opened = mutableListOf<Pair<String, String>>()

    private fun showTable() = show {
        TableDetailScreenContent(onBack = { backs++ }, onOpenTable = { db, table -> opened += db to table }, viewModel = controller)
    }

    @Test
    fun theTabsAndTheBackButtonAskTheController() {
        showTable()
        text("invoices").assertIsDisplayed()
        text("billing").assertIsDisplayed()

        tap(str(R.string.tab_structure))
        tap(str(R.string.tab_ddl))
        tap(str(R.string.tab_data))
        tapDescribed(str(R.string.cancel))

        verify { controller.select(TableTab.STRUCTURE) }
        verify { controller.select(TableTab.DDL) }
        verify { controller.select(TableTab.DATA) }
        verify { controller.requestLeave(any()) }
        assertEquals(1, backs)
    }

    @Test
    fun anErrorIsDismissedByATap() {
        state.update { it.copy(error = "A tábla nem olvasható.") }
        showTable()

        tap("A tábla nem olvasható.")
        verify { controller.dismissError() }
    }

    @Test
    fun importingAskedForAFileAndHandsItOver() {
        showTable()

        tapDescribed(str(R.string.import_csv))
        assertArrayEquals(arrayOf("text/*", "text/csv", "*/*"), results.launches.single().input as Array<*>)
        val picked = Uri.parse("content://downloads/szamlak.csv")
        results.answer(picked)
        verify { controller.prepareImport(picked) }
    }

    @Test
    fun aTableThatCannotBeEditedHasNoImportAndSaysWhy() {
        state.update { it.copy(canEdit = false, editBlockedReason = EditBlock.NO_PRIMARY_KEY) }
        showTable()

        compose.onAllNodes(hasContentDescription(str(R.string.import_csv))).assertCountEquals(0)
        tap("Bartos Kft.")
        text(str(R.string.structure_no_primary_key)).assertIsDisplayed()
        compose.onAllNodesWithText(str(R.string.cell_edit)).assertCountEquals(0)
    }

    @Test
    fun exportSharesTheChosenFormat() {
        showTable()

        tapDescribed(str(R.string.export))
        tap("CSV")
        tap(str(R.string.export_share))
        verify { controller.export(ExportFormat.CSV) }
    }

    @Test
    fun theFilterBoxSearchesTheChosenColumn() {
        showTable()

        field(str(R.string.filter_contains)).performTextInput("204")
        verify { controller.setFilter("id", "204") }

        // Another column keeps what was typed.
        // The column button above the box (the grid's header below it is a button too).
        compose.onAllNodes(hasText("id") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))[0].performClick()
        // The menu's entry, not the grid's header of the same name.
        compose.onAllNodes(hasText("ugyfel")).onLast().performClick()
        verify { controller.setFilter("ugyfel", "204") }
    }

    @Test
    fun aFilterIsClearedWithItsCross() {
        state.update { it.copy(filter = ColumnFilter("ugyfel", "Kovács")) }
        showTable()

        tapDescribed(str(R.string.schema_clear_filter))
        verify { controller.setFilter(null, "") }
    }

    @Test
    fun aHeaderSortsTheTable() {
        showTable()

        compose.onNode(hasClickLabel(str(R.string.grid_sort_none, "osszeg"))).performClick()
        verify { controller.sortBy("osszeg") }
    }

    @Test
    fun aKeyCellOffersTheRowItPointsAt() {
        every { controller.parentLinkFor(1, "ugyfel") } returns CUSTOMER_LINK
        showTable()

        tap("Bartos Kft.")
        tap(str(R.string.link_open_parent, "customers"))
        verify { controller.openParent(1, "ugyfel") }
    }

    @Test
    fun theRowSheetDeletesOrListsWhatPointsAtTheRow() {
        showTable()

        text("Nagy Péter").performTouchInput { longClick() }
        tap(str(R.string.row_delete))
        verify { controller.prepareRowDelete(2) }

        text("Nagy Péter").performTouchInput { longClick() }
        tap(str(R.string.link_children))
        verify { controller.showChildrenOf(2) }
    }

    @Test
    fun aPreparedDeleteIsConfirmedAfterASecond() {
        state.update { it.copy(pendingEdit = DELETE) }
        compose.mainClock.autoAdvance = false
        showTable()

        text(str(R.string.confirm_delete_title)).assertIsDisplayed()
        inDialog(str(R.string.row_delete)).assertIsNotEnabled()
        compose.mainClock.advanceTimeBy(1_100)
        inDialog(str(R.string.row_delete)).assertIsEnabled().performClick()
        inDialog(str(R.string.cancel)).performClick()

        verify { controller.confirmEdit() }
        verify { controller.dismissEdit() }
    }

    @Test
    fun aConflictCanBeOverwrittenOrLeft() {
        state.update { it.copy(conflict = EditConflict(DELETE, currentValue = "Bartos és Társa Kft.", rowExists = true)) }
        showTable()

        inDialog(str(R.string.conflict_body, "Bartos és Társa Kft.")).assertIsDisplayed()
        inDialog(str(R.string.conflict_overwrite)).performClick()
        inDialog(str(R.string.cancel)).performClick()

        verify { controller.overwriteConflict() }
        verify { controller.dismissConflict() }
    }

    @Test
    fun anAppliedEditCanBeUndoneFromTheSnackbar() {
        showTable()
        state.update { it.copy(undoable = DELETE) }

        tap(str(R.string.undo))
        verify { controller.undo() }
    }

    @Test
    fun theImportPlanIsConfirmedOrDismissed() {
        state.update { it.copy(importPlan = PLAN) }
        showTable()

        inDialog(str(R.string.import_title, "invoices")).assertIsDisplayed()
        inDialog(str(R.string.import_run_rows, "2")).performClick()
        inDialog(str(R.string.cancel)).performClick()

        verify { controller.confirmImport() }
        verify { controller.dismissImport() }
    }

    @Test
    fun aFileConnectionAsksAboutWritingBack() {
        state.update { it.copy(isFileConnection = true, writeBackPrompt = WriteBackPrompt.Ask("leltar.sqlite3", production = false)) }
        showTable()

        inDialog(str(R.string.writeback_confirm)).performClick()
        inDialog(str(R.string.writeback_keep_local)).performClick()
        inDialog(str(R.string.cancel)).performClick()

        verify { controller.writeBackConfirm() }
        verify { controller.writeBackKeepLocal() }
        verify { controller.writeBackDismiss() }
    }

    @Test
    fun theWalkStepsBackListsChildrenAndOpensParents() {
        every { controller.walkParentLinkFor(0, "ugyfel") } returns CUSTOMER_LINK
        state.update {
            it.copy(
                walk = WalkState(
                    trail = LinkTrail(listOf(TrailStep("billing", "invoices"), TrailStep("billing", "customers", guessed = true))),
                    rows = QueryEditorFake.RESULT.copy(rows = QueryEditorFake.RESULT.rows.take(1)),
                    outcome = LookupOutcome.MISSING,
                    selectedRow = 0,
                    children = listOf(ChildCount(CUSTOMER_LINK.copy(childTable = "payments"), rows = 3)),
                ),
            )
        }
        showTable()

        text("* " + str(R.string.link_guessed_note)).assertIsDisplayed()
        text(str(R.string.link_missing)).assertIsDisplayed()
        tap(str(R.string.link_back))
        verify { controller.walkBack() }

        text(str(R.string.link_open_parent, "customers")).performScrollTo().performClick()
        verify { controller.openParentFromWalk(0, "ugyfel") }

        compose.onAllNodesWithText(str(R.string.link_children))[0].performScrollTo().performClick()
        verify { controller.selectWalkRow(0) }

        text("payments").performScrollTo().performClick()
        verify { controller.openChildren(CUSTOMER_LINK.copy(childTable = "payments")) }
    }

    @Test
    fun theStructureOpensTheTableAKeyPointsAt() {
        state.update {
            it.copy(
                tab = TableTab.STRUCTURE,
                structure = TableStructure(
                    columns = listOf(
                        SchemaColumn("id", "bigint", false, null, true, "auto_increment", null),
                        SchemaColumn("customer_id", "bigint", false, null, false, null, null),
                    ),
                    indexes = listOf(SchemaIndex("PRIMARY", true, listOf("id"))),
                    foreignKeys = listOf(ForeignKey("fk_customer", "customer_id", "crm", "customers", "id")),
                ),
            )
        }
        showTable()

        // The column list names the target too; the key's own row is the one that opens it.
        compose.onNode(hasText("→ customers.id") and hasClickAction()).performScrollTo().performClick()
        assertEquals(listOf("crm" to "customers"), opened)
    }

    @Test
    fun theDdlCanBeCopied() {
        state.update { it.copy(tab = TableTab.DDL, ddl = "CREATE TABLE invoices (id bigint)") }
        showTable()

        text("CREATE TABLE invoices (id bigint)", substring = true).assertIsDisplayed()
        tapDescribed(str(R.string.ddl_copy))
        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
        assertEquals("CREATE TABLE invoices (id bigint)", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    private companion object {
        val DELETE = RowEdit(
            statement = PreparedSql("DELETE FROM invoices WHERE id = 20416", emptyList()),
            undo = null,
            preview = "DELETE FROM invoices WHERE id = 20416",
            kind = EditKind.DELETE,
        )

        val CUSTOMER_LINK = RowLink(
            constraintName = "fk_customer",
            childDatabase = "billing",
            childTable = "invoices",
            parentDatabase = "billing",
            parentTable = "customers",
            columns = listOf(LinkColumn("ugyfel", "name")),
        )

        private val COLUMNS = listOf(
            SchemaColumn("id", "int(11)", false, null, isPrimaryKey = false, extra = "auto_increment", comment = null),
            SchemaColumn("ugyfel", "varchar(80)", false, null, isPrimaryKey = false, extra = null, comment = null),
        )

        val PLAN = ImportPlan(
            CsvTable(listOf("id", "ugyfel"), listOf(listOf("1", "Anna"), listOf("2", "Péter")), malformedRows = 0),
            CsvImport.match(listOf("id", "ugyfel"), COLUMNS),
            ',',
            columns = COLUMNS,
        )
    }
}
