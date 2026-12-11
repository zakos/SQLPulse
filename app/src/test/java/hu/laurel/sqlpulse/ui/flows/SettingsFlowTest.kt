package hu.laurel.sqlpulse.ui.flows

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.query.KeyBar
import hu.laurel.sqlpulse.data.query.KeyBarConfig
import hu.laurel.sqlpulse.data.settings.Settings
import hu.laurel.sqlpulse.ui.settings.KeyBarController
import hu.laurel.sqlpulse.ui.settings.KeyBarSettingsContent
import hu.laurel.sqlpulse.ui.settings.SettingsController
import hu.laurel.sqlpulse.ui.settings.SettingsScreenContent
import hu.laurel.sqlpulse.ui.theme.ThemePreference
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsFlowTest : FlowTest() {

    private val settings = MutableStateFlow(Settings())
    private val controller = mockk<SettingsController>(relaxed = true) {
        every { settings } returns this@SettingsFlowTest.settings
    }
    private val opened = mutableListOf<String>()

    private fun showSettings() = show {
        SettingsScreenContent(
            onBack = { opened += "back" },
            onOpenKeyStore = { opened += "keys" },
            onOpenBackup = { opened += "backup" },
            onOpenWriteLog = { opened += "writelog" },
            onOpenKeyBar = { opened += "keybar" },
            viewModel = controller,
        )
    }

    @Test
    fun theRowsThatLeadSomewhereOpenTheirScreens() {
        showSettings()

        scrollTap(str(R.string.settings_manage_keys))
        scrollTap(str(R.string.settings_open_backup))
        scrollTap(str(R.string.writelog_open))
        scrollTap(str(R.string.keybar_title))
        tapDescribed(str(R.string.cancel))

        assertEquals(listOf("keys", "backup", "writelog", "keybar", "back"), opened)
    }

    @Test
    fun aSwitchRowTogglesFromTheRowAndFromTheSwitch() {
        showSettings()

        switchBeside(str(R.string.settings_block_unguarded_writes)).assertIsOn()
        tap(str(R.string.settings_block_unguarded_writes))
        verify { controller.setBlockWritesWithoutWhere(false) }
        switchBeside(str(R.string.settings_block_unguarded_writes)).performClick()
        verify(exactly = 2) { controller.setBlockWritesWithoutWhere(false) }

        switchBeside(str(R.string.settings_block_screenshots)).performScrollTo().performClick()
        verify { controller.setBlockScreenshots(!Settings().blockScreenshots) }
        switchBeside(str(R.string.settings_launcher_shortcuts)).performScrollTo().assertIsOff().performClick()
        verify { controller.setLauncherShortcuts(true) }
    }

    @Test
    fun theSwitchesFollowTheSettings() {
        settings.value = Settings(blockWritesWithoutWhere = false, launcherShortcuts = true)
        showSettings()

        switchBeside(str(R.string.settings_block_unguarded_writes)).assertIsOff()
        switchBeside(str(R.string.settings_launcher_shortcuts)).performScrollTo().assertIsOn()
        tap(str(R.string.settings_block_unguarded_writes))
        verify { controller.setBlockWritesWithoutWhere(true) }
    }

    @Test
    fun theThemeIsChosenFromTheSegments() {
        showSettings()

        option(str(R.string.settings_theme_light)).performScrollTo().performClick()
        option(str(R.string.settings_theme_dark)).performClick()
        verify { controller.setTheme(ThemePreference.Light) }
        verify { controller.setTheme(ThemePreference.Dark) }
    }

    @Test
    fun theRowLimitMovesInFiftiesAndCanGoBackToTheDefault() {
        showSettings()
        text("500").assertIsDisplayed()

        val slider = sliderBelow(str(R.string.settings_default_limit))
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(1_010f) }
        verify { controller.setRowLimit(1_000) }

        // The default must stay reachable once the slider has been moved (it used to snap to 545).
        settings.value = Settings(defaultRowLimit = 1_000)
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(520f) }
        verify { controller.setRowLimit(500) }
    }

    @Test
    fun theWriteCeilingCanBeTurnedOff() {
        showSettings()

        sliderBelow(str(R.string.settings_max_affected)).performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        verify { controller.setMaxAffectedRows(0) }

        settings.value = Settings(maxAffectedRows = 0)
        text(str(R.string.settings_max_affected_off)).assertIsDisplayed()
    }

    @Test
    fun theGridFontAndAutoLockSlidersSetTheirValues() {
        showSettings()

        sliderBelow(str(R.string.settings_grid_font)).performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(120f) }
        verify { controller.setGridFontScale(120) }
        sliderBelow(str(R.string.settings_auto_lock)).performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(10f) }
        verify { controller.setAutoLock(10) }

        settings.value = Settings(gridFontScale = 120, autoLockMinutes = 10)
        text("120%").performScrollTo().assertIsDisplayed()
        text(plural(R.plurals.settings_minutes, 10, 10)).performScrollTo().assertIsDisplayed()
    }
}

class KeyBarSettingsFlowTest : FlowTest() {

    private val config = MutableStateFlow(KeyBarConfig.DEFAULT)
    private val controller = mockk<KeyBarController>(relaxed = true) {
        every { config } returns this@KeyBarSettingsFlowTest.config
    }
    private var backs = 0

    private fun showKeyBar() = show { KeyBarSettingsContent(onBack = { backs++ }, viewModel = controller) }

    @Test
    fun keysMoveUpAndDown() {
        showKeyBar()
        val undo = str(R.string.editor_undo)

        // The first key cannot go further up.
        described(str(R.string.keybar_move_up, undo)).assertIsNotEnabled()
        tapDescribed(str(R.string.keybar_move_down, undo))
        verify { controller.move(KeyBar.UNDO, 1) }

        tapDescribed(str(R.string.keybar_move_up, "SELECT"))
        verify { controller.move("SELECT", -1) }
    }

    @Test
    fun aKeyIsHiddenAndShownWithItsSwitch() {
        config.value = KeyBarConfig(hidden = setOf("FROM"))
        showKeyBar()

        described(str(R.string.keybar_show, "SELECT")).assertIsOn().performClick()
        verify { controller.setShown("SELECT", false) }
        described(str(R.string.keybar_show, "FROM")).assertIsOff().performClick()
        verify { controller.setShown("FROM", true) }
    }

    @Test
    fun resetIsOfferedOnlyWhenTheBarDiffersFromTheDefault() {
        showKeyBar()
        text(str(R.string.keybar_reset)).assertIsNotEnabled()

        config.value = KeyBarConfig(hidden = setOf("FROM"))
        text(str(R.string.keybar_reset)).assertIsEnabled().performClick()
        verify { controller.reset() }

        tapDescribed(str(R.string.cancel))
        assertEquals(1, backs)
    }
}
