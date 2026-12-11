package hu.laurel.sqlpulse.ui.query

import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.connection.ConnectionEnvironment
import hu.laurel.sqlpulse.data.sql.ParameterValue
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.testing.awaitUntil
import hu.laurel.sqlpulse.testing.settle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Running SQL from the editor against a live SQLite file: results, scripts, parameters, the row
 * limit from Settings, the write confirmation and every guard behind it, transactions, cancelling,
 * EXPLAIN, and what the screen does when the session goes away.
 */
@RunWith(RobolectricTestRunner::class)
class QueryEditorRunViewModelTest : QueryEditorFixture() {

    private fun writeLog() = runBlocking { live.db.writeLog().observeAll().first() }

    @Test
    fun `a select fills the tab, folds the editor away and is remembered in the history`() = runTest(main.dispatcher) {
        val (vm, connection) = editorOn()
        backgroundScope.launch { vm.history.collect {} }
        val state = ui(vm)
        assertEquals("shop", state.connectionName)
        assertFalse(state.readOnly)
        assertEquals("main", state.database)

        runSql(vm, "SELECT id, name FROM customer ORDER BY id")

        val after = ui(vm)
        assertNull(after.error)
        assertEquals(listOf("Anna", "Béla", "Cecil"), column(vm, "name"))
        assertTrue("the result gets the screen", after.editorCollapsed)
        assertEquals(QueryPanel.RESULT, after.panel)
        awaitUntil(message = "the history") { vm.history.value.isNotEmpty() }
        val entry = vm.history.value.single()
        assertEquals("SELECT id, name FROM customer ORDER BY id", entry.sql)
        assertEquals(3, entry.rowCount)
        assertEquals(connection.id, entry.connectionId)
    }

    @Test
    fun `the row limit follows the setting, live, and says when it cut the result`() = runTest(main.dispatcher) {
        live.settingsFlow.value = live.settingsFlow.value.copy(defaultRowLimit = 2)
        val (vm, _) = editorOn()
        awaitUntil { ui(vm).rowLimit == 2 }

        runSql(vm, "SELECT * FROM customer")
        val limited = ui(vm).result!!
        assertEquals(2, limited.rowCount)
        assertTrue(limited.limitAdded)

        live.settingsFlow.value = live.settingsFlow.value.copy(defaultRowLimit = 5000)
        awaitUntil { ui(vm).rowLimit == 5000 }
        runSql(vm, "SELECT * FROM customer")
        assertEquals(3, ui(vm).result!!.rowCount)
    }

    @Test
    fun `a script stops at the first failure and every statement that ran can be looked at`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        runSql(vm, "SELECT 1 AS one; SELECT * FROM missing_table; SELECT 2 AS two")

        val state = ui(vm)
        assertEquals("the third statement never ran", 2, state.statements.size)
        assertEquals(1, state.selectedStatement)
        assertNotNull(state.error)
        assertTrue(state.error!!, state.error!!.contains("missing_table"))
        assertNotNull(state.errorDetail)

        vm.selectStatement(0)
        assertNull(ui(vm).error)
        assertEquals(listOf("1"), column(vm, "one"))

        // Typing clears the error; running only the statement under the cursor runs just that one.
        val script = "SELECT 1 AS one;\nSELECT 2 AS two"
        vm.onEditorChanged(script, script.length, script.length)
        assertNull(ui(vm).error)
        vm.runCurrent(emptyMap())
        awaitRun(vm)
        assertEquals(1, ui(vm).statements.size)
        assertEquals(listOf("2"), column(vm, "two"))
    }

    @Test
    fun `a query with parameters asks for them, and runs once they are given`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        runSql(vm, "SELECT name FROM customer WHERE city = :city ORDER BY name")
        assertEquals(listOf("city"), ui(vm).pendingParameters)
        assertNull("nothing ran yet", ui(vm).result)

        vm.dismissParameters()
        assertTrue(ui(vm).pendingParameters.isEmpty())

        vm.run(mapOf("city" to ParameterValue("Budapest")))
        awaitRun(vm)
        assertEquals(listOf("Anna", "Cecil"), column(vm, "name"))
        assertEquals(mapOf("city" to ParameterValue("Budapest")), ui(vm).active.parameters)
    }

    @Test
    fun `a hand-typed write waits for confirmation with its count and preview, and runs only when confirmed`() = runTest(main.dispatcher) {
        val (vm, connection) = editorOn()
        runSql(vm, "UPDATE customer SET city = 'Pécs' WHERE city = 'Budapest'")

        val confirmation = ui(vm).writeConfirmation!!
        assertEquals(2L, confirmation.estimatedRows)
        assertEquals("shop", confirmation.connectionName)
        assertEquals(ConnectionEnvironment.DEVELOPMENT, confirmation.environment)
        assertEquals("main", confirmation.database)
        assertFalse("development is a tap, not a typed name", confirmation.requiresTypedDatabase)
        assertEquals(live.settingsFlow.value.maxAffectedRows, confirmation.maxAffectedRows)
        assertEquals(2, confirmation.previews.single().table.rowCount)
        assertFalse(ui(vm).running)
        assertEquals("nothing written while it waits", 2L, live.count(connection, "SELECT COUNT(*) FROM customer WHERE city = 'Budapest'"))

        vm.dismissWriteConfirmation()
        assertNull(ui(vm).writeConfirmation)
        vm.confirmWrite()
        settle()
        assertEquals("a dismissed write cannot be confirmed later", 2L, live.count(connection, "SELECT COUNT(*) FROM customer WHERE city = 'Budapest'"))

        vm.run(emptyMap())
        awaitRun(vm)
        vm.confirmWrite()
        awaitUntil { ui(vm).updateCount != null }
        assertEquals(2, ui(vm).updateCount)
        assertEquals(0L, live.count(connection, "SELECT COUNT(*) FROM customer WHERE city = 'Budapest'"))
        val logged = writeLog().single()
        assertEquals("SQL_EDITOR", logged.source)
        assertEquals("OK", logged.outcome)
        assertEquals(2, logged.affectedRows)
    }

    @Test
    fun `production asks for the database name and refuses the write until writes are unlocked`() = runTest(main.dispatcher) {
        val (vm, connection) = editorOn(live.save(environment = "PRODUCTION", color = "Production"))
        runSql(vm, "DELETE FROM orders WHERE id = 10")

        val confirmation = ui(vm).writeConfirmation!!
        assertEquals(ConnectionEnvironment.PRODUCTION, confirmation.environment)
        assertTrue(confirmation.requiresTypedDatabase)
        assertFalse(confirmation.confirms("mian"))
        assertTrue(confirmation.confirms(" main "))

        vm.confirmWrite()
        awaitRun(vm)
        assertEquals(string(R.string.error_writes_locked), ui(vm).error)
        assertEquals(1L, live.count(connection, "SELECT COUNT(*) FROM orders WHERE id = 10"))

        live.writeUnlock.unlock(connection.id)
        vm.run(emptyMap())
        awaitRun(vm)
        vm.confirmWrite()
        awaitUntil { ui(vm).updateCount == 1 }
        assertEquals(0L, live.count(connection, "SELECT COUNT(*) FROM orders WHERE id = 10"))
    }

    @Test
    fun `a read-only connection refuses a write without asking first`() = runTest(main.dispatcher) {
        val (vm, connection) = editorOn(live.save(readOnly = true))
        assertTrue(ui(vm).readOnly)
        runSql(vm, "DELETE FROM orders WHERE id = 10")

        assertNull(ui(vm).writeConfirmation)
        assertEquals(string(R.string.error_read_only), ui(vm).error)
        assertEquals(3L, live.count(connection, "SELECT COUNT(*) FROM orders"))
        assertTrue("a refusal before sending is not a write", writeLog().isEmpty())
    }

    @Test
    fun `a delete without a where clause is refused even after confirming`() = runTest(main.dispatcher) {
        val (vm, connection) = editorOn()
        runSql(vm, "DELETE FROM tag")
        assertEquals(2L, ui(vm).writeConfirmation!!.estimatedRows)

        vm.confirmWrite()
        awaitRun(vm)
        assertEquals(string(R.string.error_no_where_clause), ui(vm).error)
        assertEquals(2L, live.count(connection, "SELECT COUNT(*) FROM tag"))

        // Turning the guard off in Settings lets the same statement through.
        live.settingsFlow.value = live.settingsFlow.value.copy(blockWritesWithoutWhere = false)
        vm.run(emptyMap())
        awaitRun(vm)
        vm.confirmWrite()
        awaitUntil { ui(vm).updateCount == 2 }
        assertEquals(0L, live.count(connection, "SELECT COUNT(*) FROM tag"))
    }

    @Test
    fun `a transaction holds writes until commit, and a rollback throws them away`() = runTest(main.dispatcher) {
        val (vm, connection) = editorOn()

        vm.setTransaction(true)
        awaitUntil { ui(vm).inTransaction }
        runSql(vm, "INSERT INTO tag(label) VALUES ('green')")
        vm.confirmWrite()
        awaitUntil { ui(vm).updateCount == 1 }
        assertTrue(writeLog().single().inTransaction)
        vm.rollback()
        awaitUntil { !ui(vm).inTransaction }
        assertEquals(0L, live.count(connection, "SELECT COUNT(*) FROM tag WHERE label = 'green'"))

        vm.setTransaction(true)
        awaitUntil { ui(vm).inTransaction }
        runSql(vm, "INSERT INTO tag(label) VALUES ('green')")
        vm.confirmWrite()
        // Not updateCount: it still reads 1 from the rolled-back insert until this run starts, so
        // waiting on it let the commit below overtake the write. The second log entry is written
        // only once this insert has run.
        awaitUntil { writeLog().size == 2 }
        // Turning the switch off commits.
        vm.setTransaction(false)
        awaitUntil { !ui(vm).inTransaction }
        assertEquals(1L, live.count(connection, "SELECT COUNT(*) FROM tag WHERE label = 'green'"))
    }

    @Test
    fun `a long query can be cancelled, and the session is usable afterwards`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        vm.type(
            "WITH RECURSIVE n(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM n WHERE x < 200000000) " +
                "SELECT COUNT(*) AS c FROM n",
        )
        vm.run(emptyMap())
        awaitUntil { ui(vm).running }
        settle(300)
        assertTrue(ui(vm).running)

        vm.cancel()
        awaitUntil(message = "the cancel") { !ui(vm).running }
        settle(300)
        assertNull("a cancelled run leaves no result behind", ui(vm).result)

        runSql(vm, "SELECT 42 AS answer")
        assertEquals(listOf("42"), column(vm, "answer"))
    }

    @Test
    fun `explain shows the plan for a read and refuses a write`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        vm.type("SELECT * FROM orders WHERE customer_id = 1")
        vm.explain()
        awaitRun(vm)
        val plan = ui(vm).result!!
        assertTrue(plan.rowCount > 0)
        assertTrue(ui(vm).statements.single().sql.startsWith("EXPLAIN QUERY PLAN"))
        assertEquals("the editor keeps the query", "SELECT * FROM orders WHERE customer_id = 1", ui(vm).sql)

        vm.type("DELETE FROM orders WHERE id = 1")
        vm.explain()
        assertEquals(string(R.string.error_explain_read_only), ui(vm).error)
    }

    @Test
    fun `a lost session keeps the result on screen, and nothing runs until it is back`() = runTest(main.dispatcher) {
        val (vm, connection) = editorOn()
        runSql(vm, "SELECT name FROM customer ORDER BY id")

        live.lose(connection)
        awaitUntil { ui(vm).connectionId == 0L }
        assertTrue(vm.sessionState.value is SqlSessionState.Lost)
        assertNull(ui(vm).connectionName)
        assertEquals("what was fetched stays readable", listOf("Anna", "Béla", "Cecil"), column(vm, "name"))

        vm.type("SELECT 1")
        vm.run(emptyMap())
        settle()
        assertFalse(ui(vm).running)
        assertEquals("nothing was sent", 1, ui(vm).statements.size)

        live.connect(connection)
        awaitUntil { ui(vm).connectionId == connection.id }
        runSql(vm, "SELECT 1 AS back")
        assertEquals(listOf("1"), column(vm, "back"))
    }

    @Test
    fun `a server error is explained in the editor's words and the details are kept`() = runTest(main.dispatcher) {
        val (vm, _) = editorOn()
        runSql(vm, "SELECT nope FROM customer")
        val state = ui(vm)
        assertNotNull(state.error)
        assertTrue(state.errorDetail!!, state.errorDetail!!.contains("nope"))
        assertFalse(state.running)
    }
}
