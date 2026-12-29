package app.aaps.ui.compose.overview

import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.ui.compose.testing.AapsScreenFixture
import app.aaps.ui.compose.testing.setAapsContent
import java.io.File
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ru-rRU-w360dp-h880dp-xhdpi")
class ForecastPanelTest {
    @get:Rule val compose = createComposeRule()

    @Test fun opensInRussianAndDistinguishesTheThreeScenarios() {
        val fixture = AapsScreenFixture()
        whenever(fixture.profileUtil.units).thenReturn(GlucoseUnit.MMOL)
        whenever(fixture.decimalFormatter.to1Decimal(any())).thenAnswer {
            String.format(Locale.forLanguageTag("ru"), "%.1f", it.arguments[0])
        }
        whenever(fixture.decimalFormatter.to2Decimal(any())).thenAnswer {
            String.format(Locale.forLanguageTag("ru"), "%.2f", it.arguments[0])
        }
        whenever(fixture.dateUtil.timeString(any())).thenReturn("11:04")
        whenever(fixture.profileUtil.fromMgdlToStringInUnits(any(),any())).thenAnswer {
            String.format(Locale.forLanguageTag("ru"), "%.1f", (it.arguments[0] as Double)/18.0)
        }
        val review = ForecastReview(900000L, 895000L, 144.0, 90.0, 108.0, 187.0,
            ForecastRow(153,164,170), ForecastRow(165,180,185), ForecastRow(141,127,99),
            0.0, 0.0, SmbDisplayReason.NO_ADDITIONAL_NEED, false, false)
        compose.setAapsContent(fixture) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(8.dp)) {
                ForecastCard(review, 1.3)
            }
        }
        val button = compose.onNodeWithTag("apex9-forecast-toggle")
        compose.onNodeWithTag("apex9-forecast-details").assertDoesNotExist()
        button.assertHasClickAction().performClick()
        compose.onNodeWithTag("apex9-forecast-details").assertIsDisplayed()
        compose.onNodeWithText("По расчёту нет потребности в дополнительном инсулине", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Расчётный минимум", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Защитный прогноз", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Конечный прогноз", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("UAM", useUnmergedTree = true).assertExists()
        val out = File("build/reports/apex9/forecast-ru.png")
        out.parentFile.mkdirs()
        out.outputStream().use {
            compose.onNodeWithTag("apex9-forecast").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        button.performClick()
        compose.onNodeWithTag("apex9-forecast-details").assertDoesNotExist()
    }
}
