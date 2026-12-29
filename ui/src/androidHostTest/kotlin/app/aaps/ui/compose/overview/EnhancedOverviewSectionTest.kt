package app.aaps.ui.compose.overview

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.aaps.core.interfaces.overview.graph.BgDataPoint
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.core.interfaces.overview.graph.BgType
import app.aaps.core.keys.BooleanNonKey
import app.aaps.ui.R
import app.aaps.ui.compose.main.TempTargetChipState
import app.aaps.ui.compose.testing.AapsScreenFixture
import app.aaps.ui.compose.testing.OverviewViewModelFixture
import app.aaps.ui.compose.testing.setAapsContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class EnhancedOverviewSectionTest {

    @get:Rule val compose = createComposeRule()

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private fun render(history: Boolean, initiallyOpen: Boolean = false, forecast: ForecastReview? = null): AapsScreenFixture {
        val screen = AapsScreenFixture()
        whenever<Boolean>(screen.preferences.get(BooleanNonKey.OverviewEnhanced)).thenReturn(initiallyOpen)
        val vm = OverviewViewModelFixture(screen)
        whenever(screen.dateUtil.dateAndTimeString(any())).thenReturn("11:00")
        whenever(screen.dateUtil.timeStringWithSeconds(any())).thenAnswer { invocation ->
            when (invocation.arguments[0]) {
                OverviewViewModelFixture.BG_TIMESTAMP -> "11:00:00"
                OverviewViewModelFixture.BG_TIMESTAMP - 60_000L -> "10:59:00"
                else -> "11:00:30"
            }
        }
        whenever(screen.dateUtil.dateAndTimeRangeString(any(), any())).thenReturn("10:00 – 11:00")
        if (history) {
            vm.withBg()
            val timestamp = OverviewViewModelFixture.BG_TIMESTAMP
            vm.cache.updateBgReadings(listOf(
                BgDataPoint(timestamp - 3_600_000L, 116.0, BgRange.IN_RANGE, BgType.REGULAR),
                BgDataPoint(timestamp, 120.0, BgRange.IN_RANGE, BgType.REGULAR)
            ))
            vm.cache.updateBucketedData(listOf(BgDataPoint(timestamp, 119.0, BgRange.IN_RANGE, BgType.BUCKETED, filledGap = true)))
        }
        val graph = vm.graphViewModel
        val chips = vm.chipsViewModel
        val status = vm.awaitStatusItems()
        compose.setAapsContent(screen) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                EnhancedOverviewSection(
                    graph, chips, status, OverviewSources(glucose = "Test sensor", info = ApexOverviewInfo(forecast = forecast)),
                    profile = "Test profile", target = "", targetState = TempTargetChipState.None,
                    mode = "", basalText = "", smbSetting = false, pumpActivity = null
                )
            }
        }
        if (!initiallyOpen) {
            compose.onNodeWithTag("apex8-glucose-history").assertDoesNotExist()
            compose.onNodeWithTag("apex8-overview-toggle").performClick()
            verify(screen.preferences).put(BooleanNonKey.OverviewEnhanced, true)
        }
        compose.onNodeWithTag("apex8-reading-toggle").performScrollTo().performClick()
        return screen
    }

    @Test
    fun previouslyEnabledOverviewKeepsTheChoiceAndAnnouncesExpandedState() {
        val screen = render(history = true, initiallyOpen = true)
        val context: android.content.Context = RuntimeEnvironment.getApplication()
        val toggle = compose.onNodeWithTag("apex8-overview-toggle")
        compose.onNodeWithTag("apex8-glucose-history").assertExists()
        toggle.assertHasClickAction().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.apex8_expanded)))
        verify(screen.preferences, never()).put(BooleanNonKey.OverviewEnhanced, true)
        verify(screen.preferences, never()).put(BooleanNonKey.OverviewEnhanced, false)
        toggle.performScrollTo().performClick()
        verify(screen.preferences).put(BooleanNonKey.OverviewEnhanced, false)
        toggle.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.apex8_collapsed)))
        compose.onNodeWithTag("apex8-glucose-history").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "ru-rRU-w320dp-h640dp")
    fun narrowOverviewOpensAllDetailsAndMarksInterpolatedData() {
        render(history = true)
        val context: android.content.Context = RuntimeEnvironment.getApplication()
        compose.onNodeWithText(context.getString(R.string.apex8_filled_point)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.apex8_window_title, 2)).performScrollTo().assertIsDisplayed()
        for (key in listOf("iob", "cob", "sensitivity", "target", "basal", "mode", "pump", "sensor")) {
            compose.onNodeWithTag("apex8-$key").performScrollTo().performClick()
            compose.onNodeWithTag("apex8-detail-$key").performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithTag("apex8-overview-toggle").performScrollTo().performClick()
        compose.onNodeWithTag("apex8-glucose-history").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "ru-rRU-w320dp-h640dp")
    fun lastSmbInputAndMeasurementAreLabelledSeparatelyWithoutGuessingNetworkDelay() {
        val at = OverviewViewModelFixture.BG_TIMESTAMP
        val report = ForecastReview(at + 30_000L, at - 60_000L, 112.0, 94.0, 88.0, null,
            null, null, null, 0.0, null, SmbDisplayReason.NO_ADDITIONAL_NEED, false, false)
        render(history = true, forecast = report)
        val context: android.content.Context = RuntimeEnvironment.getApplication()
        compose.onNodeWithText(context.getString(R.string.apex9_sensor_clocks, "11:00:00", "10:59:00", "11:00:30"))
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.apex9_sensor_grid_before)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun emptyOverviewDoesNotInventAnInterval() {
        render(history = false)
        val context: android.content.Context = RuntimeEnvironment.getApplication()
        compose.onNodeWithText(context.getString(R.string.apex8_window_title, 0)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.apex8_longest)).assertDoesNotExist()
    }
}
