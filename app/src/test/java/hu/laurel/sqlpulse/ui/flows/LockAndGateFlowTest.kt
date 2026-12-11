package hu.laurel.sqlpulse.ui.flows

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import hu.laurel.sqlpulse.LockScreen
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import hu.laurel.sqlpulse.data.sql.dialect.EngineFeature
import hu.laurel.sqlpulse.ui.engine.EngineFeatures
import hu.laurel.sqlpulse.ui.engine.EngineGate
import hu.laurel.sqlpulse.ui.engine.LocalEngineFeatures
import org.junit.Assert.assertEquals
import org.junit.Test

class LockScreenFlowTest : FlowTest() {

    @Test
    fun theLockScreenShowsNoDataAndUnlocksOnTheFingerprint() {
        var unlocks = 0
        show { LockScreen(onUnlock = { unlocks++ }) }

        text(str(R.string.lock_title)).assertIsDisplayed()
        text(str(R.string.lock_body)).assertIsDisplayed()
        compose.onNode(hasClickLabel(str(R.string.lock_unlock))).performClick()
        assertEquals(1, unlocks)
    }
}

class EngineGateFlowTest : FlowTest() {

    private var backs = 0

    private fun gate(features: EngineFeatures, feature: EngineFeature) = show {
        CompositionLocalProvider(LocalEngineFeatures provides features) {
            EngineGate(feature, onBack = { backs++ }) { Text("Pulzus tartalom") }
        }
    }

    @Test
    fun withoutASessionTheScreenIsShown() {
        gate(EngineFeatures.ALL, EngineFeature.PULSE)
        text("Pulzus tartalom").assertIsDisplayed()
    }

    @Test
    fun anEngineWithTheFeatureShowsTheScreen() {
        gate(EngineFeatures.of(DatabaseEngine.POSTGRESQL), EngineFeature.PULSE)
        text("Pulzus tartalom").assertIsDisplayed()
    }

    @Test
    fun anEngineWithoutTheFeatureSaysSoAndLeadsBack() {
        gate(EngineFeatures.of(DatabaseEngine.SQLITE), EngineFeature.PULSE)

        compose.onNode(hasText("Pulzus tartalom")).assertDoesNotExist()
        text(str(R.string.engine_unavailable_title, str(R.string.engine_sqlite))).assertIsDisplayed()
        compose.onNode(hasText(str(R.string.engine_unavailable_back)) and hasClickAction()).performClick()
        tapDescribed(str(R.string.engine_unavailable_back))
        assertEquals(2, backs)
    }
}
