package hu.laurel.sqlpulse.ui.settings

import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.data.settings.Settings
import hu.laurel.sqlpulse.data.settings.SettingsRepository
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.awaitUntil
import hu.laurel.sqlpulse.testing.clearForTest
import hu.laurel.sqlpulse.ui.theme.ThemePreference
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The settings page over the real DataStore: every control lands in the store and comes back
 * through the page's state, clamped where the store clamps.
 *
 * The store is a process-wide singleton (see PreferenceStoresTest), so the test puts every value
 * back to its default at the end.
 */
@RunWith(RobolectricTestRunner::class)
class SettingsViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    @Test
    fun `every setting is stored and read back, then the defaults are restored`() = runTest(main.dispatcher) {
        val vm = SettingsViewModel(SettingsRepository(ApplicationProvider.getApplicationContext()))
        backgroundScope.launch { vm.settings.collect {} }
        try {
            vm.setRowLimit(2_000)
            vm.setAutoLock(15)
            vm.setGridFontScale(120)
            vm.setTheme(ThemePreference.Dark)
            vm.setBlockWritesWithoutWhere(false)
            vm.setMaxAffectedRows(50)
            vm.setBlockScreenshots(false)
            vm.setLauncherShortcuts(true)
            val expected = Settings().copy(
                defaultRowLimit = 2_000, autoLockMinutes = 15, gridFontScale = 120, theme = ThemePreference.Dark,
                blockWritesWithoutWhere = false, maxAffectedRows = 50, blockScreenshots = false,
                launcherShortcuts = true, writeLogDays = 0,
            )
            // The write log's retention has no control on this page; another test may have left it anywhere.
            awaitUntil(message = "the stored settings") { vm.settings.value.copy(writeLogDays = 0) == expected }

            vm.setRowLimit(1)
            vm.setAutoLock(500)
            awaitUntil(message = "clamped values") {
                vm.settings.value.defaultRowLimit == 10 && vm.settings.value.autoLockMinutes == 60
            }
        } finally {
            val defaults = Settings()
            vm.setRowLimit(defaults.defaultRowLimit)
            vm.setAutoLock(defaults.autoLockMinutes)
            vm.setGridFontScale(defaults.gridFontScale)
            vm.setTheme(defaults.theme)
            vm.setBlockWritesWithoutWhere(defaults.blockWritesWithoutWhere)
            vm.setMaxAffectedRows(defaults.maxAffectedRows)
            vm.setBlockScreenshots(defaults.blockScreenshots)
            vm.setLauncherShortcuts(defaults.launcherShortcuts)
            awaitUntil(message = "the defaults") { vm.settings.value.copy(writeLogDays = defaults.writeLogDays) == defaults }
            vm.clearForTest()
        }
    }
}
