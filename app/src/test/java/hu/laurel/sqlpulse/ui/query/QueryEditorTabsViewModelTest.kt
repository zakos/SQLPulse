package hu.laurel.sqlpulse.ui.query

import android.content.Intent
import hu.laurel.sqlpulse.data.query.DraftBook
import hu.laurel.sqlpulse.data.query.QueryDraft
import hu.laurel.sqlpulse.data.query.Snippet
import hu.laurel.sqlpulse.testing.awaitUntil
import io.mockk.coVerify
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The editor as a place to write SQL: tabs, undo and redo, drafts that survive the process,
 * favourites, SQL handed over from other screens, completion, snippets and sharing.
 */
@RunWith(RobolectricTestRunner::class)
class QueryEditorTabsViewModelTest : QueryEditorFixture() {

    @Test
    fun `each tab keeps its own text and result, and a run lands on the tab it started from`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        val first = ui(vm).activeTabId
        vm.type("SELECT name FROM customer ORDER BY id")
        vm.run(emptyMap())
        // The user moves on before the server answers.
        vm.newTab()
        val second = ui(vm).activeTabId
        assertNotEquals(first, second)
        awaitUntil { ui(vm).tabs.first { it.id == first }.statements.isNotEmpty() && !ui(vm).running }

        assertNull("the new tab is empty", ui(vm).result)
        assertEquals("", ui(vm).sql)
        assertEquals("main", ui(vm).database)
        vm.selectTab(first)
        assertEquals(listOf("Anna", "Béla", "Cecil"), column(vm, "name"))

        vm.renameTab(first, "Names")
        assertEquals("Names", ui(vm).tabs.first { it.id == first }.title)
        vm.duplicateTab(first)
        val copy = ui(vm).active
        assertEquals("SELECT name FROM customer ORDER BY id", copy.sql)
        assertEquals(3, ui(vm).tabs.size)
    }

    @Test
    fun `no more than the tab limit opens, and the refusal can be dismissed`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        repeat(QueryTabs.MAX_TABS - 1) { vm.newTab() }
        assertEquals(QueryTabs.MAX_TABS, ui(vm).tabs.size)
        assertFalse(ui(vm).tabLimitReached)

        vm.newTab()
        assertTrue(ui(vm).tabLimitReached)
        assertEquals(QueryTabs.MAX_TABS, ui(vm).tabs.size)
        vm.dismissTabLimit()
        assertFalse(ui(vm).tabLimitReached)
        vm.duplicateTab(ui(vm).activeTabId)
        assertTrue(ui(vm).tabLimitReached)
    }

    @Test
    fun `closing a tab with unsaved text asks first, an empty or saved one just closes`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        val first = ui(vm).activeTabId
        vm.type("SELECT 1")
        vm.newTab()
        val empty = ui(vm).activeTabId

        vm.requestCloseTab(empty)
        assertEquals(listOf(first), ui(vm).tabs.map { it.id })

        vm.newTab()
        vm.requestCloseTab(first)
        assertEquals(first, ui(vm).closingTab)
        assertEquals("SELECT 1", ui(vm).closing!!.sql)
        vm.dismissCloseTab()
        assertNull(ui(vm).closingTab)
        assertEquals(2, ui(vm).tabs.size)

        vm.selectTab(first)
        vm.saveFavourite("one")
        vm.requestCloseTab(first)
        assertNull("a favourite is saved text", ui(vm).closingTab)
        assertEquals(1, ui(vm).tabs.size)
    }

    @Test
    fun `undo and redo walk the active tab's own history`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        assertFalse(ui(vm).canUndo)
        vm.type("select id from customer")
        assertTrue(ui(vm).canUndo)
        vm.format()
        val formatted = ui(vm).sql
        assertNotEquals("select id from customer", formatted)

        vm.undo()
        assertEquals("select id from customer", ui(vm).sql)
        assertTrue(ui(vm).canRedo)
        vm.redo()
        assertEquals(formatted, ui(vm).sql)
        assertFalse(ui(vm).canRedo)

        // Another tab has a history of its own, and loading a favourite over text can be undone.
        vm.newTab()
        assertFalse(ui(vm).canUndo)
        vm.type("SELECT 1")
        vm.load("SELECT 2", saved = true)
        assertEquals("SELECT 2", ui(vm).sql)
        assertFalse(ui(vm).active.unsaved)
        vm.undo()
        assertEquals("SELECT 1", ui(vm).sql)

        vm.undo()
        vm.undo()
        assertEquals("", ui(vm).sql)
        assertFalse(ui(vm).canUndo)
    }

    @Test
    fun `last session's drafts come back before anything else, and new typing is written after a pause`() = runTest(main.dispatcher) {
        storedDrafts = DraftBook(
            drafts = listOf(QueryDraft(4, "Report", "SELECT 1", null), QueryDraft(9, null, "SELECT 2", null)),
            activeId = 9,
        )
        val vm = newViewModel()
        runCurrent()
        assertEquals(listOf(4L, 9L), ui(vm).tabs.map { it.id })
        assertEquals("Report", ui(vm).tabs.first().title)
        assertEquals("SELECT 2", ui(vm).sql)
        assertFalse("a restored draft is not something to undo past", ui(vm).canUndo)
        assertNull(ui(vm).result)

        vm.newTab()
        assertEquals("ids continue after the restored ones", 10L, ui(vm).activeTabId)

        vm.type("SELECT 3")
        vm.type("SELECT 33")
        advanceTimeBy(200)
        runCurrent()
        assertTrue("not while typing", savedDrafts.isEmpty())
        advanceTimeBy(600)
        runCurrent()
        val written = savedDrafts.single()
        assertEquals(10L, written.activeId)
        assertEquals(listOf("SELECT 1", "SELECT 2", "SELECT 33"), written.drafts.map { it.sql })

        // Nothing that is kept changed: nothing is written again.
        vm.toggleEditor()
        advanceTimeBy(600)
        runCurrent()
        assertEquals(1, savedDrafts.size)
    }

    @Test
    fun `a draft does not overwrite what the user started typing before it was read`() = runTest(main.dispatcher) {
        storedDrafts = DraftBook(listOf(QueryDraft(4, null, "SELECT old", null)), 4)
        val vm = newViewModel()
        vm.type("SELECT new")
        runCurrent()
        assertEquals("SELECT new", ui(vm).sql)
        assertEquals(1, ui(vm).tabs.size)
    }

    @Test
    fun `sql handed over from another screen opens in a fresh tab and is never run`() = runTest(main.dispatcher) {
        handoff.offer("SELECT * FROM orders")
        val (vm, _) = editorOn()
        awaitUntil { ui(vm).sql == "SELECT * FROM orders" }
        assertEquals("an untouched tab is reused", 1, ui(vm).tabs.size)
        assertNull(ui(vm).result)
        assertTrue(ui(vm).statements.isEmpty())

        handoff.offer("SELECT * FROM tag")
        runCurrent()
        assertEquals(2, ui(vm).tabs.size)
        assertEquals("SELECT * FROM tag", ui(vm).sql)
        assertNull(handoff.take())
    }

    @Test
    fun `favourites are saved per connection, loaded with one tap and deleted`() = runTest(main.dispatcher) {
        val (vm, connection) = editorOn()
        backgroundScope.launch { vm.favourites.collect {} }
        backgroundScope.launch { vm.history.collect {} }
        vm.type("SELECT COUNT(*) FROM orders")
        assertTrue(ui(vm).active.unsaved)
        vm.saveFavourite("Order count")
        assertFalse(ui(vm).active.unsaved)
        awaitUntil { vm.favourites.value.isNotEmpty() }
        val favourite = vm.favourites.value.single()
        assertEquals("Order count", favourite.name)
        assertEquals(connection.id, favourite.connectionId)

        vm.newTab()
        vm.load(favourite.sql, saved = true)
        assertEquals("SELECT COUNT(*) FROM orders", ui(vm).sql)
        assertFalse(ui(vm).editorCollapsed)

        vm.deleteFavourite(favourite)
        awaitUntil { vm.favourites.value.isEmpty() }
    }

    @Test
    fun `nothing is saved as a favourite without a connection`() = runTest(main.dispatcher) {
        val vm = newViewModel()
        vm.type("SELECT 1")
        vm.saveFavourite("orphan")
        assertTrue(ui(vm).active.unsaved)
    }

    @Test
    fun `completion offers the database's tables and columns and replaces the half-typed word`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        vm.type("SELECT * FROM cu")
        awaitUntil(message = "table suggestions") { ui(vm).suggestions.any { it.text == "customer" } }
        val table = ui(vm).suggestions.first { it.text == "customer" }
        assertEquals(CompletionKind.TABLE, table.kind)
        vm.complete(table)
        assertEquals("SELECT * FROM customer", ui(vm).sql)

        vm.type("SELECT * FROM customer WHERE ci")
        awaitUntil(message = "column suggestions") { ui(vm).suggestions.any { it.text == "city" } }
        vm.complete(ui(vm).suggestions.first { it.text == "city" })
        assertEquals("SELECT * FROM customer WHERE city", ui(vm).sql)
    }

    @Test
    fun `snippets go in at the cursor with their first placeholder selected, and are offered by name`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        val snippet = Snippet(id = "s1", name = "topn", body = "SELECT * FROM {{table}} LIMIT {{n}}")
        snippetList.value = listOf(snippet)
        backgroundScope.launch { vm.snippets.collect {} }
        runCurrent()

        vm.insertSnippet(snippet)
        val state = ui(vm)
        assertEquals("table", state.sql.substring(state.selectionStart, state.selectionEnd))

        vm.type("top")
        awaitUntil { ui(vm).suggestions.any { it.kind == CompletionKind.SNIPPET } }
        vm.complete(ui(vm).suggestions.first { it.kind == CompletionKind.SNIPPET })
        assertTrue(ui(vm).sql, ui(vm).sql.startsWith("SELECT * FROM table LIMIT n"))

        vm.saveSnippet(null, "count", "SELECT COUNT(*) FROM x")
        vm.deleteSnippet("s1")
        runCurrent()
        coVerify { prefs.saveSnippet(null, "count", "SELECT COUNT(*) FROM x") }
        coVerify { prefs.deleteSnippet("s1") }
    }

    @Test
    fun `keys, replace-all and appending insert text where the cursor is`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        vm.type("SELECT * FROM customer")
        vm.insertKey("WHERE")
        assertTrue(ui(vm).sql, ui(vm).sql.startsWith("SELECT * FROM customer WHERE"))

        vm.onEditorChanged("SELECT a FROM t", 8, 8)
        vm.append("b,")
        assertEquals("SELECT a b, FROM t", ui(vm).sql)

        vm.replaceAll("select", "SELECT DISTINCT")
        assertEquals("SELECT DISTINCT a b, FROM t", ui(vm).sql)
        vm.replaceAll("", "x")
        assertEquals("SELECT DISTINCT a b, FROM t", ui(vm).sql)
    }

    @Test
    fun `sharing sends the selection or the whole text, and nothing for an empty editor`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        vm.shareQuery()
        runCurrent()
        assertNull(ui(vm).shareIntent)

        vm.onEditorChanged("SELECT 1; SELECT 2", 10, 18)
        vm.shareQuery()
        awaitUntil { ui(vm).shareIntent != null }
        assertEquals("SELECT 2", ui(vm).shareIntent!!.getStringExtra(Intent.EXTRA_TEXT))
        vm.shareIntentHandled()
        assertNull(ui(vm).shareIntent)
    }

    @Test
    fun `picking a database moves the session, and a tab brings its database back when selected`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        vm.selectDatabase("temp")
        assertEquals("temp", live.sessions.database.value)
        assertEquals("temp", ui(vm).database)
        val first = ui(vm).activeTabId

        vm.newTab()
        vm.selectDatabase("main")
        assertEquals("main", live.sessions.database.value)
        vm.selectTab(first)
        assertEquals("temp", live.sessions.database.value)
        awaitUntil { ui(vm).databases.isNotEmpty() }
        assertTrue(ui(vm).databases.toString(), "main" in ui(vm).databases)
    }
}
