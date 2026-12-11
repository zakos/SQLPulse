package hu.laurel.sqlpulse.ui.query

import hu.laurel.sqlpulse.data.query.DraftBook
import hu.laurel.sqlpulse.data.query.QueryDraft
import hu.laurel.sqlpulse.data.query.QueryDraftStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * The tabs' text kept on disk between sessions: put back before anything else happens, and
 * written again shortly after the typing stops.
 */
@OptIn(FlowPreview::class)
internal class QueryDraftKeeper(
    private val scope: CoroutineScope,
    private val store: QueryEditorStore,
    private val drafts: QueryDraftStore,
) {
    /** Poked on every keystroke; the collector below is what actually writes, and only rarely. */
    private val draftChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private var lastWritten: DraftBook? = null
    private var draftsRestored = false

    /** Completed once the saved drafts are back, so SQL handed over by another screen cannot beat them. */
    val draftsReady = CompletableDeferred<Unit>()

    init {
        // The draft is written after the typing stops, not during it: a keystroke costs nothing
        // here, and the file is rewritten whole. Half a second is short enough that the only way
        // to lose anything is to be killed mid-word.
        draftChanged
            .debounce(DRAFT_DEBOUNCE_MS)
            .onEach { writeDrafts() }
            .launchIn(scope)
    }

    /**
     * Puts last session's text back before anything else happens.
     *
     * Only the text, the name and the database come back; a restored tab has no result, which is
     * honest — nothing has been run in this process yet. [onRestored] is told about the tabs that
     * came back, after they are on screen.
     */
    fun restore(onRestored: (List<QueryTab>) -> Unit) {
        val job = scope.launch {
            val book = drafts.load()
            draftsRestored = true
            if (book.drafts.isEmpty()) return@launch
            val state = store.value
            // If the user has already started typing while the file was being read, their text
            // wins: a draft is a safety net, not an instruction.
            if (state.tabs.any { it.sql.isNotEmpty() } || state.tabs.size > 1) return@launch
            val tabs = book.drafts.map { draft ->
                QueryTab(
                    id = draft.id,
                    title = draft.title,
                    sql = draft.sql,
                    database = draft.database,
                    selectionStart = draft.sql.length,
                    selectionEnd = draft.sql.length,
                )
            }
            store.value = state.copy(
                tabs = tabs,
                activeTabId = book.activeId ?: tabs.first().id,
            )
            lastWritten = book
            onRestored(tabs)
        }
        job.invokeOnCompletion { draftsReady.complete(Unit) }
    }

    fun noteChange() {
        draftChanged.tryEmit(Unit)
    }

    /** Writes only when something that is actually kept has changed since the last write. */
    private suspend fun writeDrafts() {
        if (!draftsRestored) return
        val state = store.value
        val book = DraftBook(
            drafts = state.tabs.map {
                QueryDraft(id = it.id, title = it.title, sql = it.sql, database = it.database)
            },
            activeId = state.activeTabId,
        )
        if (book == lastWritten) return
        lastWritten = book
        runCatching { drafts.save(book) }
    }

    private companion object {
        /** Long enough that a word's worth of typing is one write, short enough to never notice. */
        const val DRAFT_DEBOUNCE_MS = 500L
    }
}
