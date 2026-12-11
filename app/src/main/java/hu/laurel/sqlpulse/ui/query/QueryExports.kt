package hu.laurel.sqlpulse.ui.query

import hu.laurel.sqlpulse.data.export.ExportFormat
import hu.laurel.sqlpulse.data.export.ExportManager
import hu.laurel.sqlpulse.data.export.FullExport
import hu.laurel.sqlpulse.data.export.FullExporter
import hu.laurel.sqlpulse.data.sql.dialect.SqlDialect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Exports of the query result: what is on screen, or the whole result streamed into a file. */
internal class QueryExports(
    private val scope: CoroutineScope,
    private val store: QueryEditorStore,
    private val exports: ExportManager,
    private val fullExporter: FullExporter,
    private val dialect: () -> SqlDialect,
    private val describe: (Exception) -> String,
) {
    /** §7.7: CSV or JSON of what is loaded, straight into the share sheet. */
    fun export(format: ExportFormat) {
        // What is exported is what is on screen. Exporting rows a filter is hiding would be a
        // file that does not match the thing the user was looking at when they asked for it.
        val result = store.value.visibleResult ?: return
        scope.launch {
            try {
                store.value = store.value.copy(
                    shareIntent = exports.shareIntent(result, format, "query", syntax = dialect()),
                )
            } catch (e: Exception) {
                store.updateActive { it.copy(error = describe(e)) }
            }
        }
    }

    /** The statement behind the result on screen, as the user typed it (no app-added limit). */
    private fun shownStatement(): String? {
        val tab = store.value.active
        return tab.statements.getOrNull(tab.selectedStatement)?.sql
    }

    fun canExportFull(): Boolean {
        val state = store.value
        val sql = shownStatement() ?: return false
        return FullExport.canOffer(sql, dialect(), state.active.result, state.rowLimit)
    }

    private var fullExportJob: Job? = null

    /**
     * Exports the whole result, not the rows on screen: the same statement again, without the
     * limit the app added, streamed row by row into the file. Cancellable, and never for a write.
     */
    fun exportFull(format: ExportFormat) {
        val sql = shownStatement() ?: return
        if (!canExportFull() || fullExportJob?.isActive == true) return
        val parameters = store.value.active.parameters
        fullExportJob = scope.launch {
            store.update { it.copy(fullExport = FullExportProgress(), exportNotice = null) }
            try {
                val result = fullExporter.export(sql, parameters, format, "query") { rows, bytes ->
                    store.update { it.copy(fullExport = FullExportProgress(rows, bytes)) }
                }
                store.update {
                    it.copy(
                        shareIntent = result.intent,
                        fullExport = null,
                        exportNotice = result.outcome.cap?.let { cap ->
                            ExportNotice(cap, result.outcome.rows, result.outcome.bytes)
                        },
                    )
                }
            } catch (e: CancellationException) {
                store.update { it.copy(fullExport = null) }
                throw e
            } catch (e: Exception) {
                store.update { it.copy(fullExport = null) }
                store.updateActive { it.copy(error = describe(e)) }
            }
        }
    }

    fun cancelFullExport() {
        fullExportJob?.cancel()
    }

    fun dismissExportNotice() {
        store.update { it.copy(exportNotice = null) }
    }
}
