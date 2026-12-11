package hu.laurel.sqlpulse.data.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.data.alerts.AlertRulesRepository
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.db.QueryHistoryEntity
import hu.laurel.sqlpulse.data.query.DraftBook
import hu.laurel.sqlpulse.data.query.EditorPrefsRepository
import hu.laurel.sqlpulse.data.query.KeyBar
import hu.laurel.sqlpulse.data.query.KeyBarConfig
import hu.laurel.sqlpulse.data.query.QueryDraft
import hu.laurel.sqlpulse.data.query.QueryDraftStore
import hu.laurel.sqlpulse.data.query.QueryRepository
import hu.laurel.sqlpulse.data.schema.MetricId
import hu.laurel.sqlpulse.data.sql.SqlGuards
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import hu.laurel.sqlpulse.testing.TestDatabase
import hu.laurel.sqlpulse.ui.theme.ThemePreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The DataStore-backed stores (settings, editor drafts, snippets and key bar, alert rules) and the
 * favourites/history repository, on real files.
 *
 * One test per store, written as a sequence: a `preferencesDataStore` is a process-wide singleton
 * that outlives Robolectric's per-test application, so each test starts from whatever the store
 * holds and sets every value it then reads.
 */
@RunWith(RobolectricTestRunner::class)
class PreferenceStoresTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `settings keep what was set, clamped to the allowed range`() = runBlocking {
        val repository = SettingsRepository(context)

        repository.setDefaultRowLimit(5)
        repository.setMaxAffectedRows(-3)
        repository.setAutoLockMinutes(0)
        repository.setGridFontScale(10)
        repository.setWriteLogDays(0)
        var s = repository.settings.first()
        assertEquals(10, s.defaultRowLimit)
        assertEquals(0, s.maxAffectedRows)
        assertEquals(1, s.autoLockMinutes)
        assertEquals(80, s.gridFontScale)
        assertEquals(1, s.writeLogDays)

        repository.setDefaultRowLimit(1_000_000)
        repository.setMaxAffectedRows(5_000_000)
        repository.setAutoLockMinutes(600)
        repository.setGridFontScale(400)
        repository.setWriteLogDays(100_000)
        s = repository.settings.first()
        assertEquals(10_000, s.defaultRowLimit)
        assertEquals(1_000_000, s.maxAffectedRows)
        assertEquals(60, s.autoLockMinutes)
        assertEquals(150, s.gridFontScale)
        assertEquals(3650, s.writeLogDays)

        repository.setDefaultRowLimit(SqlGuards.DEFAULT_ROW_LIMIT)
        repository.setBlockWritesWithoutWhere(false)
        repository.setBlockScreenshots(false)
        repository.setLauncherShortcuts(true)
        repository.setTheme(ThemePreference.Dark)
        s = repository.settings.first()
        assertEquals(SqlGuards.DEFAULT_ROW_LIMIT, s.defaultRowLimit)
        assertFalse(s.blockWritesWithoutWhere)
        assertFalse(s.blockScreenshots)
        assertTrue(s.launcherShortcuts)
        assertEquals(ThemePreference.Dark, s.theme)

        repository.setBlockWritesWithoutWhere(true)
        repository.setBlockScreenshots(true)
        repository.setLauncherShortcuts(false)
        repository.setTheme(ThemePreference.System)
        assertEquals(
            Settings(
                defaultRowLimit = SqlGuards.DEFAULT_ROW_LIMIT, maxAffectedRows = 1_000_000, autoLockMinutes = 60,
                gridFontScale = 150, writeLogDays = 3650,
            ),
            repository.settings.first(),
        )
    }

    @Test
    fun `drafts come back exactly as written, untrimmed`() = runBlocking {
        val store = QueryDraftStore(context)
        val book = DraftBook(
            drafts = listOf(
                QueryDraft(1, null, "  SELECT *\n  FROM t -- unfinished\n", "app"),
                QueryDraft(2, "Ügyfelek \"export\"", "SELECT 'a,b;c' FROM ügyfél", null),
            ),
            activeId = 2,
        )
        store.save(book)
        assertEquals(book, QueryDraftStore(context).load())

        store.save(DraftBook())
        assertEquals(DraftBook(), store.load())
    }

    @Test
    fun `snippets are added, renamed and deleted, blanks refused, and the key bar resets`() = runBlocking {
        val repository = EditorPrefsRepository(context)
        repository.snippets.first().forEach { repository.deleteSnippet(it.id) }

        assertTrue(repository.saveSnippet(null, "  recent orders ", "SELECT * FROM orders ORDER BY id DESC"))
        assertFalse(repository.saveSnippet(null, "   ", "SELECT 1"))
        assertFalse(repository.saveSnippet(null, "empty", "  \n"))
        val saved = repository.snippets.first().single()
        assertEquals("recent orders", saved.name)

        assertTrue(repository.saveSnippet(saved.id, "latest orders", saved.body))
        assertEquals(listOf("latest orders"), repository.snippets.first().map { it.name })
        repository.deleteSnippet(saved.id)
        assertTrue(repository.snippets.first().isEmpty())

        val custom = KeyBarConfig(order = KeyBar.DEFAULT_ORDER.reversed(), hidden = setOf(KeyBar.DEFAULT_ORDER.first()))
        repository.setKeyBar(custom)
        assertEquals(custom, repository.keyBar.first())
        repository.resetKeyBar()
        assertEquals(KeyBarConfig.DEFAULT, repository.keyBar.first())
    }

    @Test
    fun `alert rules start off, are saved per connection and engine, and are cleaned on the way in`() = runBlocking {
        val repository = AlertRulesRepository(context)
        val connection = 9_000L + (System.nanoTime() % 1000)

        val defaults = repository.rules(connection, DatabaseEngine.MYSQL).first()
        assertTrue(defaults.isNotEmpty())
        assertTrue(defaults.none { it.enabled })

        val threads = defaults.single { it.metric == MetricId.THREADS_RUNNING }
        repository.save(
            connection, DatabaseEngine.MYSQL,
            threads.copy(enabled = true, threshold = 8.0, sustainSamples = 0, cooldownSeconds = 1),
        )
        val saved = repository.rules(connection, DatabaseEngine.MYSQL).first().single { it.metric == MetricId.THREADS_RUNNING }
        assertTrue(saved.enabled)
        assertEquals(8.0, saved.threshold, 0.0)
        assertEquals("at least one sample", 1, saved.sustainSamples)
        assertEquals("at least a minute between notifications", 60, saved.cooldownSeconds)

        repository.save(connection, DatabaseEngine.MYSQL, threads.copy(enabled = true, threshold = Double.NaN))
        val cleaned = repository.rules(connection, DatabaseEngine.MYSQL).first().single { it.metric == MetricId.THREADS_RUNNING }
        assertEquals(0.0, cleaned.threshold, 0.0)

        assertTrue("another connection is untouched", repository.rules(connection + 1, DatabaseEngine.MYSQL).first().none { it.enabled })
        assertTrue(repository.rules(connection, DatabaseEngine.SQLITE).first().isEmpty())
    }

    @Test
    fun `favourites record their parameters and fall back to the SQL for a name, history is newest first`() = runBlocking {
        val db = TestDatabase.create()
        try {
            val id = db.connections().insert(
                ConnectionEntity(
                    name = "c", color = "Amber", sshHost = "h", sshUser = "u", sshKeyId = null,
                    dbHost = "d", database = "app", dbUser = "u",
                ),
            )
            val repository = QueryRepository(db.queryHistory(), db.savedQueries(), Dispatchers.IO)

            repository.saveFavourite(id, "  by customer ", "  SELECT * FROM orders WHERE customer = :customer AND placed > :since  ")
            repository.saveFavourite(id, "", "SELECT count(*) FROM a_table_with_a_rather_long_name_indeed")
            val favourites = repository.observeFavourites(id).first()
            val named = favourites.single { it.name == "by customer" }
            assertEquals("SELECT * FROM orders WHERE customer = :customer AND placed > :since", named.sql)
            assertEquals("customer,since", named.parameters)
            assertEquals("SELECT count(*) FROM a_table_with_a_rath", favourites.single { it.name != "by customer" }.name)

            repository.deleteFavourite(named.id)
            assertEquals(1, repository.observeFavourites(id).first().size)

            (1..3).forEach {
                db.queryHistory().insert(
                    QueryHistoryEntity(connectionId = id, sql = "SELECT $it", executedAt = it.toLong(), durationMs = 1, rowCount = 1),
                )
            }
            assertEquals(listOf("SELECT 3", "SELECT 2", "SELECT 1"), repository.observeHistory(id).first().map { it.sql })
        } finally {
            db.close()
        }
    }
}
