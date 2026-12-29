package app.aaps.ui.compose.overview

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.aaps.core.interfaces.telemetry.TherapyTelemetry
import app.aaps.core.interfaces.telemetry.TherapyTelemetryOwner
import app.aaps.ui.compose.testing.AapsScreenFixture
import app.aaps.ui.compose.testing.setAapsContent
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

class ActivityPanelApplication : Application(), TherapyTelemetryOwner {
    override val therapyTelemetry: TherapyTelemetry get() = error("Viewing the card must not write telemetry")
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = ActivityPanelApplication::class, sdk = [35], qualifiers = "ru-rRU-w360dp-h800dp")
class ActivityPanelControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun trainingBackgroundAndWatchFitOnOneRowWithoutReadingOrEnablingAnything() {
        compose.setAapsContent(AapsScreenFixture()) { ActivityPanel() }
        val controls = listOf("refresh", "settings", "review").map {
            compose.onNodeWithTag("apex-activity-$it").assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp).assertHasClickAction().fetchSemanticsNode().boundsInRoot
        }
        assertThat(controls.zipWithNext().all { (a, b) -> a.right <= b.left && a.bottom > b.top && b.bottom > a.top }).isTrue()
        compose.onNodeWithTag("apex-activity-review").performClick()
        compose.onNodeWithText("Недостаточно признаков нагрузки").assertIsDisplayed()
        assertThat(BackgroundActivity.updates.value.enabled).isFalse()
    }

    @Test fun largerFontsKeepSettingsAndWatchReviewAccessible() {
        compose.setAapsContent(AapsScreenFixture()) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                ActivityPanel()
            }
        }
        compose.onNodeWithTag("apex-activity-settings").assertIsDisplayed().performClick()
        compose.onNodeWithText("Включить").assertIsDisplayed()
        assertThat(BackgroundActivity.updates.value.enabled).isFalse()
    }
}
