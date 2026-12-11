package hu.laurel.sqlpulse.data.shortcuts

import android.content.Context
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.data.connection.ConnectionRepository
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.settings.Settings
import hu.laurel.sqlpulse.data.settings.SettingsRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The launcher shortcuts following the connection list and the setting, on Robolectric's
 * ShortcutManager, and the check that keeps the exported connect intent to what they offer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class LauncherShortcutsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val all = MutableStateFlow(
        listOf(
            connection(1, "dev box", "DEVELOPMENT", lastUsed = 50),
            connection(2, "prod billing", "PRODUCTION", lastUsed = 90),
            connection(3, "test", "TEST", lastUsed = 70),
            connection(4, "never used", "UNSET", lastUsed = null),
            connection(5, "old", "DEVELOPMENT", lastUsed = 10),
        ),
    )
    private val enabled = MutableStateFlow(true)
    private val connections = mockk<ConnectionRepository> { every { observeAll() } returns all }
    private val settings = mockk<SettingsRepository> { every { settings } returns enabled.map { Settings(launcherShortcuts = it) } }

    private fun connection(id: Long, name: String, environment: String, lastUsed: Long?) = ConnectionEntity(
        id = id, name = name, color = "Amber", sshHost = "h", sshUser = "u", sshKeyId = null,
        dbHost = "d", database = "app", dbUser = "u", environment = environment, lastUsedAt = lastUsed,
    )

    private fun dynamicLabels() = ShortcutManagerCompat.getDynamicShortcuts(context).map { it.shortLabel.toString() }

    @Test
    fun `the three most recent non-production connections are offered, and follow every change`() = runTest(UnconfinedTestDispatcher()) {
        val shortcuts = LauncherShortcuts(context, connections, settings, backgroundScope)
        shortcuts.start()
        runCurrent()
        assertEquals(setOf("test", "dev box", "old"), dynamicLabels().toSet())
        assertTrue(shortcuts.allows(3))
        assertFalse("production is never offered", shortcuts.allows(2))
        assertFalse(shortcuts.allows(42))

        all.value = all.value.map { if (it.id == 3L) it.copy(name = "renamed") else it }.filter { it.id != 5L }
        runCurrent()
        assertTrue(dynamicLabels().contains("renamed"))
        assertFalse(dynamicLabels().contains("old"))

        enabled.value = false
        runCurrent()
        assertTrue(dynamicLabels().isEmpty())
        assertFalse("with the setting off nothing is allowed", shortcuts.allows(3))
    }

    @Test
    fun `each shortcut opens the app with the connection to connect to`() = runTest(UnconfinedTestDispatcher()) {
        LauncherShortcuts(context, connections, settings, backgroundScope).start()
        runCurrent()
        val shortcut = ShortcutManagerCompat.getDynamicShortcuts(context).single { it.id == ShortcutPlan.shortcutId(1) }
        val intent = shortcut.intent
        assertEquals(ShortcutPlan.ACTION_CONNECT, intent.action)
        assertEquals(1L, intent.getLongExtra(ShortcutPlan.EXTRA_CONNECTION_ID, -1))
        assertEquals("hu.laurel.sqlpulse.MainActivity", intent.component!!.className)
    }
}
