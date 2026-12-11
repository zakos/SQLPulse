package hu.laurel.sqlpulse.ui.query

import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.query.DraftBook
import hu.laurel.sqlpulse.data.query.EditorPrefsRepository
import hu.laurel.sqlpulse.data.query.KeyBarConfig
import hu.laurel.sqlpulse.data.query.QueryDraftStore
import hu.laurel.sqlpulse.data.query.Snippet
import hu.laurel.sqlpulse.data.snapshot.SnapshotVault
import hu.laurel.sqlpulse.data.sql.CellValue
import hu.laurel.sqlpulse.data.sql.ParameterValue
import hu.laurel.sqlpulse.testing.LiveSqlite
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.awaitUntil
import hu.laurel.sqlpulse.testing.clearForTest
import hu.laurel.sqlpulse.ui.handoff.EditorHandoff
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Before
import org.junit.Rule

/**
 * The query editor on a live SQLite file: the real view model, runner, guards, write gate, write
 * log and history, with only the on-disk preference stores (drafts, snippets, key bar) replaced by
 * fakes that remember what was written to them.
 */
abstract class QueryEditorFixture {

    @get:Rule
    val main = MainDispatcherRule()

    protected lateinit var live: LiveSqlite
    protected val handoff = EditorHandoff()
    protected val vault = SnapshotVault()

    /** What the draft store holds; [savedDrafts] is every book written, in order. */
    protected var storedDrafts = DraftBook()
    protected val savedDrafts: MutableList<DraftBook> = Collections.synchronizedList(mutableListOf())
    private val drafts = mockk<QueryDraftStore> {
        coEvery { load() } answers { storedDrafts }
        coEvery { save(any()) } answers { savedDrafts += firstArg<DraftBook>() }
    }

    protected val snippetList = MutableStateFlow<List<Snippet>>(emptyList())
    protected val prefs = mockk<EditorPrefsRepository>(relaxed = true) {
        every { snippets } returns snippetList
        every { keyBar } returns MutableStateFlow(KeyBarConfig.DEFAULT)
    }

    private val created = mutableListOf<QueryEditorViewModel>()

    @Before
    fun openLive() {
        live = LiveSqlite()
    }

    @After
    fun closeLive() {
        created.forEach { it.clearForTest() }
        live.close()
    }

    protected fun newViewModel(): QueryEditorViewModel = QueryEditorViewModel(
        context = live.context,
        executor = live.executor,
        exports = live.exports,
        queries = live.queries,
        drafts = drafts,
        schema = live.schema,
        sessions = live.sessions,
        settings = live.settings,
        rowEditor = live.rowEditor,
        writeUnlock = live.writeUnlock,
        snapshotVault = vault,
        editorHandoff = handoff,
        editorPrefs = prefs,
        fullExporter = live.fullExporter,
    ).also(created::add)

    /** A connected editor on a fresh copy of the shop database. */
    protected fun TestScope.editorOn(
        connection: ConnectionEntity = live.save(),
    ): Pair<QueryEditorViewModel, ConnectionEntity> {
        live.connect(connection)
        val vm = newViewModel()
        awaitUntil(message = "the editor to see the session") { vm.uiState.value.connectionId == connection.id }
        return vm to connection
    }

    protected fun QueryEditorViewModel.type(sql: String) = onEditorChanged(sql, sql.length, sql.length)

    /** Types [sql], runs it, and waits for the run to end (or to stop at the confirmation dialog). */
    protected fun TestScope.runSql(
        vm: QueryEditorViewModel,
        sql: String,
        parameters: Map<String, ParameterValue> = emptyMap(),
    ) {
        vm.type(sql)
        vm.run(parameters)
        awaitRun(vm)
    }

    protected fun TestScope.awaitRun(vm: QueryEditorViewModel) = awaitUntil(message = "the run to end") {
        val state = vm.uiState.value
        !state.running && (state.statements.isNotEmpty() || state.writeConfirmation != null || state.pendingParameters.isNotEmpty() || state.error != null)
    }

    /** The state as the screen sees it: the view model's derived flow needs a turn of the main thread. */
    protected fun TestScope.ui(vm: QueryEditorViewModel): QueryEditorUiState {
        runCurrent()
        return vm.uiState.value
    }

    protected fun TestScope.column(vm: QueryEditorViewModel, label: String): List<String?> {
        val result = ui(vm).result ?: error("no result")
        val index = result.columns.indexOfFirst { it.label == label }
        return result.rows.map { it[index].text() }
    }

    protected fun CellValue.text(): String? = when (this) {
        CellValue.Null -> null
        is CellValue.Text -> value
        is CellValue.Number -> value
        is CellValue.Date -> value
        is CellValue.Bool -> value.toString()
        is CellValue.Blob -> "blob($sizeBytes)"
    }

    protected fun string(id: Int): String = live.context.getString(id)
}
