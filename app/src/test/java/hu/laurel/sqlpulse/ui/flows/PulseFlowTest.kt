package hu.laurel.sqlpulse.ui.flows

import android.Manifest
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.alerts.AlertRule
import hu.laurel.sqlpulse.data.alerts.AlertState
import hu.laurel.sqlpulse.data.schema.MetricId
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import hu.laurel.sqlpulse.ui.alerts.AlertsController
import hu.laurel.sqlpulse.ui.alerts.AlertsUiState
import hu.laurel.sqlpulse.ui.pulse.Metric
import hu.laurel.sqlpulse.ui.pulse.PulseController
import hu.laurel.sqlpulse.ui.pulse.PulseInterval
import hu.laurel.sqlpulse.ui.pulse.PulseScreenContent
import hu.laurel.sqlpulse.ui.pulse.PulseUiState
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Test
import org.robolectric.Shadows.shadowOf

class PulseFlowTest : FlowTest() {

    private val state = MutableStateFlow(
        PulseUiState(
            connected = true,
            live = true,
            metrics = listOf(Metric(MetricId.THREADS_RUNNING, "4"), Metric(MetricId.QUERIES, "1 240")),
        ),
    )
    private val controller = mockk<PulseController>(relaxed = true) {
        every { uiState } returns state
    }

    private val alertState = MutableStateFlow(
        AlertsUiState(
            connectionName = "Számlázó",
            engine = DatabaseEngine.MYSQL,
            rules = listOf(RUNNING, AlertRule(MetricId.THREADS_CONNECTED, 200.0)),
        ),
    )
    private val alerts = mockk<AlertsController>(relaxed = true) {
        every { uiState } returns alertState
    }
    private var backs = 0
    private var onScreen by mutableStateOf(true)

    private fun showPulse(withAlerts: Boolean = true) = show {
        if (onScreen) PulseScreenContent(onBack = { backs++ }, viewModel = controller, alerts = alerts.takeIf { withAlerts })
    }

    @Test
    fun samplingRunsOnlyWhileTheScreenIsShown() {
        showPulse()
        verify { controller.start() }
        verify(exactly = 0) { controller.stop() }

        onScreen = false
        compose.waitForIdle()
        verifyOrder {
            controller.start()
            controller.stop()
        }
    }

    @Test
    fun theIntervalIsChosenAndBackLeaves() {
        showPulse()

        option(str(R.string.pulse_interval_fast)).performClick()
        tapDescribed(str(R.string.cancel))

        verify { controller.setInterval(PulseInterval.FAST) }
        assertEquals(1, backs)
    }

    @Test
    fun liveTilesShowTheirNumbers() {
        showPulse()

        text(str(R.string.pulse_live)).assertIsDisplayed()
        text(str(R.string.pulse_threads_running)).assertIsDisplayed()
        text("1 240").assertIsDisplayed()
    }

    @Test
    fun beforeTheSecondSampleAndWithoutASessionThereIsNothingToShow() {
        state.value = PulseUiState(connected = false)
        showPulse()
        text(str(R.string.pulse_no_session)).assertIsDisplayed()

        state.value = PulseUiState(connected = true, live = false)
        text(str(R.string.pulse_waiting)).assertIsDisplayed()
        compose.onAllNodes(hasText(str(R.string.pulse_live))).assertCountEquals(0)

        state.value = PulseUiState(connected = true, missingPrivilege = "VIEW SERVER STATE", error = "Nincs jog.")
        text(str(R.string.pulse_no_privilege, "VIEW SERVER STATE")).assertIsDisplayed()
        text("Nincs jog.").assertIsDisplayed()
    }

    @Test
    fun withoutAlertsThereIsNoBell() {
        showPulse(withAlerts = false)
        compose.onAllNodes(hasContentDescription(str(R.string.alerts_open))).assertCountEquals(0)
    }

    @Test
    fun theBellOpensTheRulesAndASwitchTurnsOneOn() {
        showPulse()

        tapDescribed(str(R.string.alerts_open))
        text(str(R.string.alerts_title)).assertIsDisplayed()
        text("Számlázó").assertIsDisplayed()

        switchBeside(str(R.string.pulse_threads_connected)).performScrollTo().performClick()
        verify { alerts.save(AlertRule(MetricId.THREADS_CONNECTED, 200.0, enabled = true)) }
        // Notifications are allowed: nothing to ask for.
        assertEquals(emptyList<Any>(), results.launches)
    }

    @Test
    fun turningARuleOnAsksForNotificationsWhenTheyAreOff() {
        alertState.update { it.copy(notificationsAllowed = false) }
        showPulse()
        tapDescribed(str(R.string.alerts_open))

        switchBeside(str(R.string.pulse_threads_connected)).performScrollTo().performClick()

        assertEquals(Manifest.permission.POST_NOTIFICATIONS, results.launches.single().input)
        verify { alerts.save(AlertRule(MetricId.THREADS_CONNECTED, 200.0, enabled = true)) }
        results.answer(true)
        verify { alerts.refreshPermission() }
    }

    @Test
    fun withNotificationsOffAnEnabledRuleLeadsToTheSettings() {
        alertState.update { it.copy(notificationsAllowed = false, rules = listOf(RUNNING.copy(enabled = true))) }
        showPulse()
        tapDescribed(str(R.string.alerts_open))

        text(str(R.string.alerts_notifications_off)).assertIsDisplayed()
        tap(str(R.string.alerts_notification_settings))
        val started = shadowOf(context as android.app.Application).nextStartedActivity
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, started.action)
    }

    @Test
    fun anOpenedRuleChangesItsThresholdSustainAndCooldown() {
        showPulse()
        tapDescribed(str(R.string.alerts_open))

        // The tile behind the sheet carries the same name; the sheet's row is the later one.
        compose.onAllNodes(hasText(str(R.string.pulse_threads_running))).onLast().performClick()
        field(str(R.string.alerts_threshold)).performScrollTo().performTextReplacement("12,5")
        verify { alerts.save(RUNNING.copy(threshold = 12.5)) }

        option("5").performScrollTo().performClick()
        verify { alerts.save(RUNNING.copy(sustainSamples = 5)) }

        option(str(R.string.alerts_minutes, 30)).performScrollTo().performClick()
        verify { alerts.save(RUNNING.copy(cooldownSeconds = 1_800)) }
    }

    @Test
    fun aFiringRuleSaysSince() {
        alertState.update {
            it.copy(rules = listOf(RUNNING.copy(enabled = true)), states = mapOf(MetricId.THREADS_RUNNING to AlertState(streak = 4, firingSinceMs = 0)))
        }
        showPulse()
        tapDescribed(str(R.string.alerts_open))

        text(str(R.string.alerts_state_firing, "\u0000").substringBefore("\u0000"), substring = true).assertIsDisplayed()
    }

    @Test
    fun withoutASessionTheSheetHasNoRules() {
        alertState.value = AlertsUiState()
        showPulse()
        tapDescribed(str(R.string.alerts_open))

        text(str(R.string.alerts_no_session)).assertIsDisplayed()
        compose.onAllNodes(hasText(str(R.string.alerts_rules_caption).uppercase())).assertCountEquals(0)
    }

    private companion object {
        val RUNNING = AlertRule(MetricId.THREADS_RUNNING, 32.0)
    }
}
