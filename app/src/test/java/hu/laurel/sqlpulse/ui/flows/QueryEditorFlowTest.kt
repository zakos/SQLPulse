package hu.laurel.sqlpulse.ui.flows

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.query.Snippet
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import hu.laurel.sqlpulse.data.sql.dialect.EngineFeature
import hu.laurel.sqlpulse.ui.engine.EngineFeatures
import hu.laurel.sqlpulse.ui.engine.LocalEngineFeatures
import hu.laurel.sqlpulse.ui.flows.fakes.QueryEditorFake
import hu.laurel.sqlpulse.ui.query.CompletionItem
import hu.laurel.sqlpulse.ui.query.CompletionKind
import hu.laurel.sqlpulse.ui.query.QueryEditorContent
import hu.laurel.sqlpulse.ui.query.QueryTab
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Test

/** The writing half of the query screen: tabs, the editor, the key row, the run bar and its menu. */
class QueryEditorFlowTest : FlowTest() {

    private val fake = QueryEditorFake()
    private val vm get() = fake.controller
    private var backs = 0

    private fun showEditor(features: EngineFeatures = EngineFeatures.ALL) = show {
        CompositionLocalProvider(LocalEngineFeatures provides features) {
            QueryEditorContent(onBack = { backs++ }, viewModel = vm)
        }
    }

    @Test
    fun runRunsTheWholeEditor() {
        showEditor()
        tap(str(R.string.query_run))
        verify { vm.run(emptyMap()) }
    }

    @Test
    fun runSaysWhatItWillRun() {
        fake.updateActive { it.copy(sql = "SELECT 1;\nSELECT 2") }
        showEditor()
        text(str(R.string.query_run_all)).assertIsDisplayed()
        fake.updateActive { it.copy(selectionStart = 0, selectionEnd = 8) }
        text(str(R.string.query_run_selection)).assertIsDisplayed()
    }

    @Test
    fun runNeedsTextAndAConnection() {
        fake.updateActive { it.copy(sql = "  ") }
        showEditor()
        text(str(R.string.query_run)).assertIsNotEnabled()
        fake.updateActive { it.copy(sql = "SELECT 1") }
        text(str(R.string.query_run)).assertIsEnabled()
        fake.state.value = fake.state.value.copy(connectionName = null)
        text(str(R.string.query_run)).assertIsNotEnabled()
    }

    @Test
    fun aRunningQueryCanBeStopped() {
        fake.state.value = fake.state.value.copy(running = true)
        showEditor()
        text(str(R.string.query_run)).assertDoesNotExist()
        tap(str(R.string.query_cancel))
        verify { vm.cancel() }
    }

    @Test
    fun splitMenuOffersTheStatementsOtherActions() {
        fake.updateActive { it.copy(sql = "UPDATE t SET a = 1 WHERE id = 1;\nSELECT 2") }
        showEditor()
        val more = str(R.string.query_more_actions)

        tapDescribed(more)
        tap(str(R.string.query_explain))
        verify { vm.explain() }

        tapDescribed(more)
        tap(str(R.string.editor_share_query))
        verify { vm.shareQuery() }

        tapDescribed(more)
        tap(str(R.string.query_run_current))
        verify { vm.runCurrent(emptyMap()) }

        tapDescribed(more)
        tap(str(R.string.transaction_begin))
        verify { vm.setTransaction(true) }

        tapDescribed(more)
        tap(str(R.string.editor_snippets))
        text(str(R.string.snippets_title)).assertIsDisplayed()
    }

    @Test
    fun splitMenuHidesWhatCannotApply() {
        // A read-only connection has no transaction to begin; an engine without plans has no EXPLAIN;
        // a single statement has no "current statement" of its own.
        fake.state.value = QueryEditorFake.connectedState(readOnly = true)
        showEditor(EngineFeatures(DatabaseEngine.SQLITE, EngineFeature.entries.toSet() - EngineFeature.EXPLAIN))
        tapDescribed(str(R.string.query_more_actions))
        text(str(R.string.editor_snippets)).assertIsDisplayed()
        text(str(R.string.query_explain)).assertDoesNotExist()
        text(str(R.string.transaction_begin)).assertDoesNotExist()
        text(str(R.string.query_run_current)).assertDoesNotExist()
        text(str(R.string.db_read_only)).assertExists()
    }

    @Test
    fun openTransactionCommitsOrRollsBack() {
        showEditor()
        text(str(R.string.transaction_open)).assertDoesNotExist()
        fake.state.value = fake.state.value.copy(inTransaction = true)
        text(str(R.string.transaction_open)).assertIsDisplayed()
        tap(str(R.string.transaction_commit))
        verify { vm.setTransaction(false) }
        tap(str(R.string.transaction_rollback))
        verify { vm.rollback() }
    }

    @Test
    fun undoAndRedoFollowTheHistory() {
        showEditor()
        val undo = compose.onNode(hasContentDescriptionExactly(str(R.string.editor_undo)))
        undo.assertIsNotEnabled()
        fake.state.value = fake.state.value.copy(canUndo = true, canRedo = true)
        undo.assertIsEnabled().performClick()
        verify { vm.undo() }
        compose.onNode(hasContentDescriptionExactly(str(R.string.editor_redo))).performClick()
        verify { vm.redo() }
    }

    @Test
    fun keyRowTypesAndUndoes() {
        fake.state.value = fake.state.value.copy(canUndo = true)
        showEditor()
        compose.onNode(hasClickLabel("SELECT")).performClick()
        verify { vm.insertKey("SELECT") }
        compose.onNode(hasClickLabel(str(R.string.editor_undo))).performClick()
        verify { vm.undo() }
        // Redo has nothing to take back, so its key is dimmed and does nothing.
        compose.onNode(hasClickLabel(str(R.string.editor_redo))).assertIsNotEnabled()
        compose.onNode(hasClickLabel(str(R.string.editor_snippets))).performClick()
        text(str(R.string.snippets_title)).assertIsDisplayed()
    }

    @Test
    fun snippetSheetInsertsSavesAndDeletes() {
        fake.snippets.value = listOf(Snippet(id = "s1", name = "lejárt számlák", body = "SELECT * FROM invoices WHERE due < NOW()"))
        showEditor()
        compose.onNode(hasClickLabel(str(R.string.editor_snippets))).performClick()
        tap("lejárt számlák")
        verify { vm.insertSnippet(match { it.id == "s1" }) }
        // Inserting closes the sheet.
        text(str(R.string.snippets_title)).assertDoesNotExist()

        compose.onNode(hasClickLabel(str(R.string.editor_snippets))).performClick()
        tapDescribed(str(R.string.snippets_delete))
        tap(str(R.string.snippets_delete_yes))
        verify { vm.deleteSnippet("s1") }
    }

    @Test
    fun snippetSheetSavesTheEditorText() {
        showEditor()
        compose.onNode(hasClickLabel(str(R.string.editor_snippets))).performClick()
        tap(str(R.string.snippets_save_current), substring = true)
        val save = text(str(R.string.snippets_save))
        save.assertIsNotEnabled()
        field(str(R.string.snippets_name)).performTextInput("minden számla")
        save.assertIsEnabled().performClick()
        verify { vm.saveSnippet(null, "minden számla", "SELECT * FROM invoices") }
    }

    @Test
    fun typingReachesTheController() {
        showEditor()
        editor().performTextReplacement("SELECT 42")
        verify { vm.onEditorChanged("SELECT 42", any(), any()) }
    }

    @Test
    fun completionListPicksASuggestion() {
        showEditor()
        editor().performClick()
        fake.updateActive { it.copy(suggestions = listOf(CompletionItem("customer_id", CompletionKind.COLUMN)), selectionStart = 5, selectionEnd = 5) }
        described(str(R.string.completion_list)).assertExists()
        tap("customer_id")
        verify { vm.complete(CompletionItem("customer_id", CompletionKind.COLUMN)) }
    }

    @Test
    fun ctrlEnterRuns() {
        showEditor()
        editor().performClick()
        editor().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) } }
        verify { vm.run(emptyMap()) }
    }

    @Test
    fun overflowFormatsFindsAndSavesAFavourite() {
        showEditor()
        val more = str(R.string.storage_more)
        tapDescribed(more)
        tap(str(R.string.query_format))
        verify { vm.format() }

        tapDescribed(more)
        tap(str(R.string.query_find))
        field(str(R.string.query_find)).performTextInput("invoices")
        field(str(R.string.query_replace)).performTextInput("bills")
        tapDescribed(str(R.string.query_replace_all))
        verify { vm.replaceAll("invoices", "bills") }
        // The find bar's own close, not the screen's back arrow (which is labelled the same).
        val closes = compose.onAllNodes(hasContentDescriptionExactly(str(R.string.cancel)))
        val lowest = closes.fetchSemanticsNodes().withIndex().maxBy { it.value.boundsInRoot.top }.index
        closes[lowest].performClick()
        compose.onNode(hasSetTextAction() and hasText(str(R.string.query_replace))).assertDoesNotExist()
    }

    @Test
    fun overflowOffersAFavouriteOnlyForText() {
        // The name dialog itself is a text field in a dialog window: see QueryDialogCardsFlowTest.
        fake.updateActive { it.copy(sql = "") }
        showEditor()
        tapDescribed(str(R.string.storage_more))
        text(str(R.string.query_favourite_add)).assertIsNotEnabled()
        text(str(R.string.query_format)).assertIsNotEnabled()
    }

    @Test
    fun theDatabaseIsChosenFromTheTitle() {
        showEditor()
        tap("billing")
        tap("shop")
        verify { vm.selectDatabase("shop") }
    }

    @Test
    fun tabsSwitchOpenCloseRenameAndDuplicate() {
        fake.state.value = fake.state.value.copy(
            tabs = fake.state.value.tabs + QueryTab(id = 2, title = "lejárt", sql = "SELECT 2"),
        )
        showEditor()
        text("lejárt").performSemanticsAction(SemanticsActions.OnClick)
        verify { vm.selectTab(2) }

        tapDescribed(str(R.string.query_tab_new))
        verify { vm.newTab() }

        compose.onAllNodes(hasContentDescriptionExactly(str(R.string.query_tab_close)))[1].performClick()
        verify { vm.requestCloseTab(2) }

        tapDescribed(str(R.string.query_tab_switch))
        tap(str(R.string.query_tab_duplicate))
        verify { vm.duplicateTab(1) }

        tapDescribed(str(R.string.query_tab_switch))
        text(str(R.string.query_tab_rename)).assertIsEnabled()
    }

    @Test
    fun closingAnUnsavedTabAsksFirst() {
        fake.state.value = fake.state.value.copy(
            tabs = fake.state.value.tabs + QueryTab(id = 2, sql = "DELETE FROM t WHERE id = 3"),
            closingTab = 2,
        )
        showEditor()
        text(str(R.string.query_tab_close_title)).assertIsDisplayed()
        tap(str(R.string.query_tab_close_confirm))
        verify { vm.closeTab(2) }
        tap(str(R.string.cancel))
        verify { vm.dismissCloseTab() }
    }

    @Test
    fun theTabLimitIsExplained() {
        fake.state.value = fake.state.value.copy(tabLimitReached = true)
        showEditor()
        text(str(R.string.query_tab_limit_title)).assertIsDisplayed()
        tap(str(R.string.cancel))
        verify { vm.dismissTabLimit() }
    }

    @Test
    fun aFoldedEditorRunsAndOpens() {
        fake.updateActive { it.copy(editorCollapsed = true) }
        showEditor()
        tapDescribed(str(R.string.query_run))
        verify { vm.run(emptyMap()) }
        tapDescribed(str(R.string.query_edit))
        verify { vm.toggleEditor() }
        fake.state.value = fake.state.value.copy(running = true)
        tapDescribed(str(R.string.query_cancel))
        verify { vm.cancel() }
    }

    @Test
    fun aLostConnectionOffersTheWayBack() {
        showEditor()
        text(str(R.string.network_reconnect)).assertDoesNotExist()
        fake.session.value = SqlSessionState.Lost(QueryEditorFake.CONNECTION, rolledBackTransaction = false)
        tap(str(R.string.network_reconnect))
        verify { vm.reconnect() }
    }

    @Test
    fun withoutASessionTheScreenSaysSoAndLeads() {
        fake.state.value = fake.state.value.copy(connectionName = null)
        showEditor()
        text(str(R.string.query_no_session_title)).assertIsDisplayed()
        tap(str(R.string.cancel))
        assertEquals(1, backs)
    }

    private fun editor() = compose.onNode(hasSetTextAction() and hasText("SELECT", substring = true))

    private fun hasContentDescriptionExactly(value: String) =
        androidx.compose.ui.test.hasContentDescription(value, substring = false)
}
