package hu.laurel.sqlpulse.ui.flows

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.connection.ConnectionEnvironment
import hu.laurel.sqlpulse.data.sql.CellEditor
import hu.laurel.sqlpulse.data.sql.EditKind
import hu.laurel.sqlpulse.data.sql.NotEditableReason
import hu.laurel.sqlpulse.data.sql.ParameterType
import hu.laurel.sqlpulse.data.sql.ParameterValue
import hu.laurel.sqlpulse.data.sql.PreparedSql
import hu.laurel.sqlpulse.data.sql.ResultEditTarget
import hu.laurel.sqlpulse.data.sql.RowEdit
import hu.laurel.sqlpulse.ui.flows.fakes.QueryEditorFake
import hu.laurel.sqlpulse.ui.grid.CellEditCard
import hu.laurel.sqlpulse.ui.grid.ConfirmStatementCard
import hu.laurel.sqlpulse.ui.query.NameCard
import hu.laurel.sqlpulse.ui.query.ParameterCard
import hu.laurel.sqlpulse.ui.query.QueryEditorContent
import hu.laurel.sqlpulse.ui.query.ResultEditStatus
import hu.laurel.sqlpulse.ui.query.ResultEditUiState
import hu.laurel.sqlpulse.ui.query.StatementRun
import hu.laurel.sqlpulse.ui.query.WriteConfirmCard
import hu.laurel.sqlpulse.ui.query.WriteConfirmation
import hu.laurel.sqlpulse.ui.schema.EditConflict
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the query screen puts in front of itself: the write confirmation, the parameter form, the
 * result's edit sheets and confirmations. Dialogs with a text field are driven through their cards
 * (see [FlowTest]); the rest through the whole screen.
 */
class QueryDialogsFlowTest : FlowTest() {

    private val fake = QueryEditorFake()
    private val vm get() = fake.controller
    private val editing get() = fake.editing

    private fun showEditor() = show { QueryEditorContent(onBack = {}, viewModel = vm) }

    private val target = ResultEditTarget(
        database = "billing",
        table = "invoices",
        columns = listOf("id", "ugyfel", "osszeg"),
        key = mapOf("id" to 0),
    )

    private fun withEditableResult(edit: ResultEditUiState = ResultEditUiState(status = ResultEditStatus.Editable(target))) {
        fake.updateActive {
            it.copy(
                result = QueryEditorFake.RESULT,
                editorCollapsed = true,
                statements = listOf(StatementRun(sql = it.sql, table = QueryEditorFake.RESULT)),
            )
        }
        fake.editState.value = edit
    }

    private fun edit(kind: EditKind, preview: String) =
        RowEdit(statement = PreparedSql(preview, emptyList()), undo = null, preview = preview, kind = kind)

    private fun confirmation(environment: ConnectionEnvironment, estimated: Long? = 3, limit: Int = 0) = WriteConfirmation(
        statements = listOf("UPDATE invoices SET status = 'void' WHERE id < 4"),
        estimatedRows = estimated,
        connectionName = "Számlázó",
        environment = environment,
        database = "billing",
        maxAffectedRows = limit,
    )

    // The write confirmation (§7.4) --------------------------------------------------------------

    @Test
    fun aWriteOutsideProductionRunsAfterOneTap() {
        fake.state.value = fake.state.value.copy(writeConfirmation = confirmation(ConnectionEnvironment.TEST))
        showEditor()
        text(str(R.string.write_confirm_title)).assertIsDisplayed()
        text("WHERE id < 4", substring = true).assertExists()
        inDialog(str(R.string.write_confirm_run)).performClick()
        verify { vm.confirmWrite() }
        tap(str(R.string.cancel))
        verify { vm.dismissWriteConfirmation() }
    }

    @Test
    fun aWriteOverTheRowCeilingIsRefused() {
        fake.state.value = fake.state.value.copy(writeConfirmation = confirmation(ConnectionEnvironment.TEST, estimated = 5000, limit = 1000))
        showEditor()
        text(plural(R.plurals.write_confirm_over_limit, 1000, 1000)).assertIsDisplayed()
        inDialog(str(R.string.write_confirm_run)).assertIsNotEnabled()
    }

    @Test
    fun aProductionWriteWaitsForTheDatabaseName() {
        var confirmed = 0
        show {
            var typed by remember { mutableStateOf("") }
            WriteConfirmCard(
                confirmation = confirmation(ConnectionEnvironment.PRODUCTION),
                typed = typed,
                onTyped = { typed = it },
                onConfirm = { confirmed++ },
                onDismiss = {},
            )
        }
        val run = text(str(R.string.write_confirm_run))
        run.assertIsNotEnabled()
        field(str(R.string.write_confirm_type_database, "billing")).performTextInput("bill")
        run.assertIsNotEnabled()
        field(str(R.string.write_confirm_type_database, "billing")).performTextInput("ing")
        run.assertIsEnabled().performClick()
        assertEquals(1, confirmed)
    }

    // Parameters (§7.4) ---------------------------------------------------------------------------

    @Test
    fun theParameterFormSendsTypedValues() {
        var sent: Map<String, ParameterValue>? = null
        show {
            val values = remember { mutableStateMapOf<String, ParameterValue>() }
            ParameterCard(
                names = listOf("tol", "statusz"),
                values = values,
                onValue = { name, value -> values[name] = value },
                onRun = { sent = listOf("tol", "statusz").associateWith { values[it] ?: ParameterValue() } },
                onDismiss = {},
            )
        }
        field("tol").performTextInput("2026-01-01")
        compose.onAllNodes(androidx.compose.ui.test.hasText(str(R.string.parameter_type_date)))[0].performClick()
        // NULL closes the box: there is nothing to type for it.
        compose.onAllNodes(androidx.compose.ui.test.hasText(str(R.string.parameter_type_null)))[1].performClick()
        text("statusz").assertIsNotEnabled()
        tap(str(R.string.query_run))
        assertEquals(
            mapOf(
                "tol" to ParameterValue("2026-01-01", ParameterType.DATE),
                "statusz" to ParameterValue("", ParameterType.NULL),
            ),
            sent,
        )
    }

    @Test
    fun aNameCardSavesWhatWasTyped() {
        var saved: String? = null
        var dismissed = 0
        show {
            var name by remember { mutableStateOf("") }
            NameCard(
                title = str(R.string.query_favourite_add),
                label = str(R.string.query_favourite_name),
                name = name,
                onName = { name = it },
                onSave = { saved = name },
                onDismiss = { dismissed++ },
            )
        }
        field(str(R.string.query_favourite_name)).performTextInput("nyitott rendelések")
        tap(str(R.string.connection_save))
        assertEquals("nyitott rendelések", saved)
        tap(str(R.string.cancel))
        assertEquals(1, dismissed)
    }

    // Editing the result (§7.6) -------------------------------------------------------------------

    @Test
    fun theResultSaysWhetherItCanBeEdited() {
        withEditableResult()
        showEditor()
        text(str(R.string.resultedit_editable, "invoices")).assertIsDisplayed()
        fake.editState.value = ResultEditUiState(status = ResultEditStatus.ReadOnly(NotEditableReason.JOIN))
        text(str(R.string.resultedit_readonly, str(R.string.resultedit_reason_join))).assertIsDisplayed()
    }

    @Test
    fun aTappedCellOffersItsEditor() {
        withEditableResult()
        showEditor()
        tap("Kovács Anna")
        text(str(R.string.cell_edit)).assertIsDisplayed().assertIsEnabled()
        text(str(R.string.cell_copy)).assertIsDisplayed()
    }

    @Test
    fun aReadOnlyCellSaysWhy() {
        withEditableResult(ResultEditUiState(status = ResultEditStatus.ReadOnly(NotEditableReason.NO_KEY)))
        showEditor()
        tap("Kovács Anna")
        text(str(R.string.cell_edit)).assertDoesNotExist()
        // Said twice: on the result's strip, and in the sheet where the edit button would be.
        compose.onAllNodes(androidx.compose.ui.test.hasText(str(R.string.resultedit_readonly, str(R.string.resultedit_reason_no_key))))
            .assertCountEquals(2)
    }

    @Test
    fun theCellEditorSendsTheValueOrNull() {
        var confirmed = 0
        lateinit var current: () -> Pair<String, Boolean>
        show {
            var text by remember { mutableStateOf("paid") }
            var isNull by remember { mutableStateOf(false) }
            current = { text to isNull }
            CellEditCard(
                columnLabel = "statusz",
                editor = CellEditor.Choice(listOf("new", "paid", "void")),
                text = text,
                isNull = isNull,
                onText = { text = it },
                onNull = { isNull = it },
                onConfirm = { confirmed++ },
                onDismiss = {},
            )
        }
        tap("void")
        assertEquals("void" to false, current())
        tap(str(R.string.cell_set_null))
        assertEquals(true, current().second)
        tap(str(R.string.connection_save))
        assertEquals(1, confirmed)
    }

    @Test
    fun aLongPressedRowCanBeDeleted() {
        withEditableResult()
        showEditor()
        text("Bartos Kft.").performTouchInput { longClick() }
        tap(str(R.string.row_delete))
        verify { editing.prepareRowDelete(1) }
    }

    @Test
    fun aRowOfAReadOnlyResultCannotBeDeleted() {
        withEditableResult(ResultEditUiState(status = ResultEditStatus.ReadOnly(NotEditableReason.GROUP_BY)))
        showEditor()
        text("Bartos Kft.").performTouchInput { longClick() }
        text(str(R.string.cell_copy)).assertIsDisplayed()
        text(str(R.string.row_delete)).assertDoesNotExist()
    }

    @Test
    fun aPreparedEditIsArmedAfterASecondAndConfirmed() {
        withEditableResult(
            ResultEditUiState(
                status = ResultEditStatus.Editable(target),
                pendingEdit = edit(EditKind.UPDATE, "UPDATE invoices SET ugyfel = 'Kovács A.' WHERE id = 20418"),
            ),
        )
        compose.mainClock.autoAdvance = false
        showEditor()
        text(str(R.string.confirm_update_title)).assertIsDisplayed()
        // §7.6: the first second the button does nothing, so a double tap cannot confirm.
        text(str(R.string.confirm_run)).assertIsNotEnabled()
        compose.mainClock.advanceTimeBy(1_100)
        text(str(R.string.confirm_run)).assertIsEnabled().performClick()
        verify { editing.confirmEdit() }
        tap(str(R.string.cancel))
        verify { editing.dismissEdit() }
    }

    @Test
    fun aProductionDeleteWaitsForTheTableName() {
        var deleted = 0
        show {
            var typed by remember { mutableStateOf("") }
            ConfirmStatementCard(
                title = str(R.string.confirm_delete_title),
                subtitle = null,
                statement = "DELETE FROM invoices WHERE id = 20418",
                destructive = true,
                requireTableName = "invoices",
                armed = true,
                typedName = typed,
                onTypedName = { typed = it },
                onConfirm = { deleted++ },
                onDismiss = {},
            )
        }
        val delete = text(str(R.string.row_delete))
        delete.assertIsNotEnabled()
        field(str(R.string.confirm_type_table_name, "invoices")).performTextInput("invoice")
        text(str(R.string.confirm_name_mismatch)).assertIsDisplayed()
        delete.assertIsNotEnabled()
        field(str(R.string.confirm_type_table_name, "invoices")).performTextInput("s")
        delete.assertIsEnabled().performClick()
        assertEquals(1, deleted)
    }

    @Test
    fun aConflictOffersToOverwriteOnlyAnExistingRow() {
        val update = edit(EditKind.UPDATE, "UPDATE invoices SET ugyfel = 'X' WHERE id = 1")
        withEditableResult(ResultEditUiState(status = ResultEditStatus.Editable(target), conflict = EditConflict(update, "Y", rowExists = true)))
        showEditor()
        text(str(R.string.conflict_body, "Y")).assertIsDisplayed()
        tap(str(R.string.conflict_overwrite))
        verify { editing.overwriteConflict() }
        tap(str(R.string.cancel))
        verify { editing.dismissConflict() }
        fake.editState.value = fake.editState.value.copy(conflict = EditConflict(update, null, rowExists = false))
        text(str(R.string.conflict_row_gone)).assertIsDisplayed()
        text(str(R.string.conflict_overwrite)).assertIsNotEnabled()
    }

    @Test
    fun aDoneEditCanBeTakenBack() {
        withEditableResult(ResultEditUiState(status = ResultEditStatus.Editable(target), undoable = edit(EditKind.UPDATE, "UPDATE …")))
        showEditor()
        text(str(R.string.resultedit_applied)).assertIsDisplayed()
        tap(str(R.string.resultedit_undo))
        verify { editing.undo() }
    }

    @Test
    fun aFailedEditIsExplained() {
        withEditableResult(ResultEditUiState(status = ResultEditStatus.Editable(target), error = "Duplicate entry '20418'"))
        showEditor()
        text("Duplicate entry '20418'").assertIsDisplayed()
        compose.onAllNodes(androidx.compose.ui.test.hasText(str(R.string.resultedit_close)))[0].performClick()
        verify { editing.dismissError() }
    }
}
