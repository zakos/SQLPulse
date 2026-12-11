package hu.laurel.sqlpulse.ui.query

import hu.laurel.sqlpulse.data.connection.ConnectionEnvironment
import hu.laurel.sqlpulse.data.schema.SchemaRepository
import hu.laurel.sqlpulse.data.snapshot.ComparisonOutcome
import hu.laurel.sqlpulse.data.snapshot.ResultDiffs
import hu.laurel.sqlpulse.data.snapshot.ResultSnapshots
import hu.laurel.sqlpulse.data.snapshot.SnapshotOrigin
import hu.laurel.sqlpulse.data.snapshot.SnapshotOutcome
import hu.laurel.sqlpulse.data.snapshot.SnapshotVault
import hu.laurel.sqlpulse.data.sql.ResultTable
import hu.laurel.sqlpulse.data.sql.SqlSessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The time machine of the query editor: a frozen copy of a result, and the comparison of what is
 * on screen now against it.
 */
internal class QuerySnapshots(
    private val scope: CoroutineScope,
    private val store: QueryEditorStore,
    private val sessions: SqlSessionManager,
    private val schema: SchemaRepository,
    private val snapshotVault: SnapshotVault,
) {
    /**
     * Freezes the result the active tab is showing (roadmap: Időgép).
     *
     * The only thing decided here is which columns identify a row: the primary key of the one
     * table the result came from, when the result actually carries every part of it. Everything
     * else — whether that key can be believed, how much of the result fits, what "the same row"
     * means without a key — is [ResultSnapshots]' answer, so it can be stated as an equality in a
     * test rather than demonstrated on a phone.
     */
    fun takeSnapshot() {
        val state = store.value
        val tabId = state.activeTabId
        val tab = state.active
        // The snapshot is of what is on screen, filter and all: comparing against rows that were
        // hidden at the moment it was taken would report changes nobody could have seen.
        val result = state.visibleResult
        if (result == null || result.columns.isEmpty()) {
            store.value = state.copy(snapshotNotice = SnapshotNotice.NoResult)
            return
        }
        scope.launch {
            val keyColumns = keyColumnsOf(tab.database, result)
            val origin = currentOrigin(tab.database, tab.sql)
            when (
                val outcome = ResultSnapshots.take(
                    result, System.currentTimeMillis(), keyColumns, origin = origin,
                )
            ) {
                is SnapshotOutcome.Taken -> {
                    val snapshot = outcome.snapshot
                    snapshotVault.keep(snapshot)
                    store.value = store.value.copy(
                        snapshots = store.value.snapshots + (tabId to snapshot),
                        carriedSnapshot = snapshot,
                        snapshotNotice = SnapshotNotice.Taken(
                            rows = snapshot.rowCount,
                            trimmedFrom = snapshot.sourceRowCount.takeIf { snapshot.truncated },
                            sourceTruncated = snapshot.sourceTruncated,
                        ),
                    )
                }

                is SnapshotOutcome.TooWide -> store.value = store.value.copy(
                    snapshotNotice = SnapshotNotice.TooWide(outcome.columnCount, outcome.maxColumns),
                )

                SnapshotOutcome.NoResult -> store.value = store.value.copy(
                    snapshotNotice = SnapshotNotice.NoResult,
                )
            }
        }
    }

    /**
     * Compares the snapshot with what the tab is showing now.
     *
     * Nothing is re-run: the comparison is between the snapshot and the result that is on screen,
     * which is the same thing the user is looking at. Running the query again is the run button,
     * deliberately — a comparison that silently went to the server would be a write-shaped action
     * hiding behind a read-shaped one.
     */
    fun compareWithSnapshot() {
        val state = store.value
        val snapshot = state.snapshot ?: return
        // Both sides are what the screen shows, for the same reason taking one is.
        val result = state.visibleResult
        val origin = currentOrigin(state.database, state.sql)
        val outcome = if (result == null) {
            ComparisonOutcome.NoResult
        } else {
            ResultDiffs.compare(snapshot, result, System.currentTimeMillis(), afterOrigin = origin)
        }
        store.value = state.copy(comparison = outcome)
    }

    /** The same comparison on key columns the user picked, for results with no detectable key. */
    fun compareWithSnapshotByKey(keyColumns: List<String>) {
        val state = store.value
        val snapshot = state.snapshot ?: return
        val result = state.visibleResult ?: return
        val origin = currentOrigin(state.database, state.sql)
        store.value = state.copy(
            comparison = ResultDiffs.compareByKey(
                snapshot, result, keyColumns, System.currentTimeMillis(), afterOrigin = origin,
            ),
        )
    }

    /** Which connection, database and query a result belongs to, for the cross-connection sheet. */
    private fun currentOrigin(database: String?, sql: String): SnapshotOrigin? {
        val connection = sessions.currentConnection() ?: return null
        return SnapshotOrigin(
            connectionId = connection.id,
            connectionName = connection.name,
            environment = ConnectionEnvironment.fromName(connection.environment),
            colorName = connection.color,
            database = database ?: connection.database,
            sql = sql,
        )
    }

    fun dismissComparison() {
        store.value = store.value.copy(comparison = null)
    }

    fun dismissSnapshotNotice() {
        store.value = store.value.copy(snapshotNotice = null)
    }

    /** Throws the snapshot away, for when the next one should be taken from a different run. */
    fun discardSnapshot() {
        val state = store.value
        snapshotVault.clear()
        store.value = state.copy(
            snapshots = state.snapshots - state.activeTabId,
            carriedSnapshot = null,
            comparison = null,
        )
    }

    /**
     * The result's own primary key columns, or nothing.
     *
     * A join, a computed column, a result from a database the session is no longer pointed at,
     * or a schema lookup that fails all land in the same place: no key, and the comparison then
     * matches whole rows and says so. Guessing a key from column names would be worse than not
     * having one, because a wrong key pairs rows that have nothing to do with each other.
     */
    private suspend fun keyColumnsOf(database: String?, result: ResultTable): List<String> {
        if (database == null) return emptyList()
        val table = ResultSnapshots.sourceTable(result.columns) ?: return emptyList()
        val primaryKey = runCatching { schema.structure(database, table).primaryKey }
            .getOrDefault(emptyList())
        return ResultSnapshots.primaryKeyColumns(result.columns.map { it.label }, primaryKey)
    }
}
