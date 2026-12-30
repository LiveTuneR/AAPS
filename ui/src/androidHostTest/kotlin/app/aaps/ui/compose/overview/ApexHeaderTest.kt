package app.aaps.ui.compose.overview

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.time.T
import app.aaps.ui.R
import app.aaps.ui.compose.main.TempTargetChipState
import app.aaps.ui.compose.overview.chips.CobUiState
import app.aaps.ui.compose.testing.AapsScreenFixture
import app.aaps.ui.compose.testing.OverviewViewModelFixture
import app.aaps.ui.compose.testing.setAapsContent
import com.google.common.truth.Truth.assertThat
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
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ru-rRU-w360dp-h800dp")
class ApexHeaderTest {

    @get:Rule val compose = createComposeRule()

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private fun render(
        info: ApexOverviewInfo = ApexOverviewInfo(),
        scale: Float = 1f,
        target: (() -> Unit)? = null,
        iob: () -> Unit = {}
    ): OverviewViewModelFixture {
        val screen = AapsScreenFixture()
        val vm = OverviewViewModelFixture(screen)
        whenever(screen.dateUtil.timeString(any())).thenAnswer {
            if (it.getArgument<Long>(0) == OverviewViewModelFixture.NOW) "11:03" else "11:00"
        }
        whenever(screen.dateUtil.dateAndTimeString(any())).thenReturn("11:00")
        vm.withBg()
        val graph = vm.graphViewModel
        val chips = vm.chipsViewModel
        compose.setAapsContent(screen) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 6.dp)) {
                    ApexHeader(graph, chips, "95 – 105", TempTargetChipState.None, info, target, iob, null, 50)
                }
            }
        }
        return vm
    }

    @Test
    fun dashboardReportsRequiredLaterAndSlowCarbsSeparatelyAndClearsAllThree() {
        val state = androidx.compose.runtime.mutableStateOf(
            CobUiState(text = "10 g", futureCarbs = 12, carbsReq = 7, slowAbsorption = true)
        )
        compose.setAapsContent(AapsScreenFixture()) {
            Column { ApexCarbNotices(state.value) }
        }
        val tags = listOf("apex-carbs-required", "apex-carbs-later", "apex-carbs-slow")
        tags.forEach { compose.onNodeWithTag(it).assertIsDisplayed() }
        compose.onNodeWithTag(tags[0]).assertTextContains("7", substring = true)
        compose.onNodeWithTag(tags[1]).assertTextContains("12", substring = true)
        compose.runOnIdle { state.value = CobUiState() }
        tags.forEach { compose.onNodeWithTag(it).assertDoesNotExist() }
    }

    private fun node(key: String) = compose.onNodeWithTag("apex-header-" + key)

    @Test fun liveSensorIsShownSeparatelyFromTheEarlierCalculation() {
        val vm = render()
        val now = OverviewViewModelFixture.NOW
        vm.cache.bgInfoFlow.value = vm.cache.bgInfoFlow.value!!.copy(
            bgText = "124", timestamp = now, deltaText = null, trendArrow = app.aaps.core.data.model.TrendArrow.SINGLE_DOWN,
            sensor = app.aaps.core.interfaces.overview.graph.SensorReadout(now, now - 180_000, "135")
        )
        compose.onNodeWithTag("apex-cgm-grid").assertIsDisplayed()
            .assert(hasText("11:03", substring = true)).assert(hasText("135", substring = true)).assert(hasText("11:00", substring = true))
        node("glucose").assert(hasText("124")).assert(hasText("CGM"))
        vm.withBg()
        compose.onNodeWithTag("apex-cgm-grid").assertDoesNotExist()
    }

    @Test
    fun portraitHasThreeRowsNextToGlucoseAndDirectActions() {
        var targets = 0
        var iobs = 0
        render(ApexOverviewInfo(cr = "6,70", isfCurrent = "40", isfBase = "42"), target = { targets++ }, iob = { iobs++ })
        val circle = node("glucose").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        var bottom = 0f
        for ((left, right) in listOf("target" to "iob", "cob" to "isf", "cr" to "smb")) {
            val a = node(left).assertIsDisplayed().assertHasClickAction().fetchSemanticsNode().boundsInRoot
            val b = node(right).assertIsDisplayed().assertHasClickAction().fetchSemanticsNode().boundsInRoot
            assertThat(a.left).isGreaterThan(circle.right)
            assertThat(a.top).isAtLeast(bottom)
            assertThat(a.top).isEqualTo(b.top)
            assertThat(a.right).isLessThan(b.left)
            bottom = a.bottom
        }
        node("glucose").assert(hasContentDescription("120 mg/dL", substring = true))
        node("cr").assert(hasText("6,70"))
        node("isf").assert(hasText("40 (база 42)"))
        node("target").performClick()
        node("iob").performClick()
        assertThat(targets).isEqualTo(1)
        assertThat(iobs).isEqualTo(1)
    }

    @Test
    fun readOnlyTargetAndUnknownRequestStayDistinctFromZero() {
        render()
        node("target").assertHasNoClickAction()
        node("smb").assert(!hasText("0,00", substring = true)).performClick()
        node("detail").assertIsDisplayed()
        val context: android.content.Context = RuntimeEnvironment.getApplication()
        compose.onNodeWithText(context.getString(R.string.apex8_header_smb_note)).assertIsDisplayed()
    }

    @Test
    fun carbDetailsUseTheRowOfTheDecisionEvenWhenAnotherSensorPointArrives() {
        val now = OverviewViewModelFixture.NOW
        render(ApexOverviewInfo(decisionAt = now, mealTiming = app.aaps.core.interfaces.aps.MealInputTiming(now - 10_000, now - 255_000)))
        node("cob").performClick()
        val context: android.content.Context = RuntimeEnvironment.getApplication()
        compose.onNodeWithText(context.getString(R.string.apex9_input_age_difference, 245L)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun actualZeroRequestShowsItsUnitAndDecisionTimeInDetails() {
        render(ApexOverviewInfo(smbRequested = "0,00 Е", smbRequestedValue = "0,00", smbRequestedUnit = "Е", decisionAt = OverviewViewModelFixture.NOW))
        node("smb").assert(hasText("0,00")).assert(hasText("Запрошено, Е")).performClick()
        compose.onNodeWithText("0,00 Е").assertIsDisplayed()
        compose.onNodeWithText("11:00").assertIsDisplayed()
    }

    @Test
    fun readingExpiresWithoutAReplacementAndRejectsFutureClock() {
        val vm = render()
        val reading = requireNotNull(vm.cache.bgInfoFlow.value)
        val expiry = reading.timestamp + T.mins(Constants.OLD_BG_MINUTES).msecs()
        assertThat(reading.headerStale(expiry)).isFalse()
        assertThat(reading.headerStale(expiry + 1)).isTrue()
        assertThat(reading.headerStale(reading.timestamp - 1)).isTrue()
        assertThat(reading.copy(isOutdated = true).headerStale(reading.timestamp)).isTrue()
        compose.runOnIdle { vm.withBg(timestamp = OverviewViewModelFixture.NOW + 60_000L) }
        val context: android.content.Context = RuntimeEnvironment.getApplication()
        node("glucose").assert(hasContentDescription(context.getString(R.string.apex8_header_check_time), substring = true))
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun largeFontMovesCardsBelowGlucoseWithoutLosingDetails() {
        render(scale = 1.65f)
        val circle = node("glucose").fetchSemanticsNode().boundsInRoot
        val target = node("target").fetchSemanticsNode().boundsInRoot
        assertThat(target.top).isGreaterThan(circle.bottom)
        node("cob").performScrollTo().performClick()
        node("detail").assertIsDisplayed()
    }
}
