package app.aaps.ui.compose.maintenance

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.aaps.core.interfaces.telemetry.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

class ArchiveTestApplication : Application(), TherapyTelemetryOwner {
    override val therapyTelemetry = object : TherapyTelemetry {
        override val health = MutableStateFlow(TherapyTelemetryHealth(retentionDays = 14))
        override fun start() = Unit
        override fun record(type: TherapyEventType, data: JSONObject, generation: Long?, correlationId: String?) = Unit
        override fun setRetentionDays(days: Int) { health.value = health.value.copy(retentionDays = days) }
        override suspend fun export(startUtc: Long, endUtc: Long, expectedCgmIntervalMs: Long?, review: ReviewFiles): File =
            error("Opening report options must not write a file")
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = ArchiveTestApplication::class, sdk = [35], qualifiers = "ru-rRU-w360dp-h800dp")
class ArchiveCardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun maintenanceRestoresTherapyTelemetryWithASevenDayDefaultAndSeparateGapOptions() {
        compose.setContent { MaterialTheme { MaintenanceBottomSheetContent() } }
        compose.onNodeWithText("Архив работы AAPS").assertIsDisplayed()
        compose.onNodeWithText("7 дн.").assertIsSelected()
        compose.onNodeWithText("Телеметрия терапии").performScrollTo().performClick()
        compose.onNodeWithText("Авто").assertIsSelected()
        compose.onNodeWithText("1 мин").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("14 дн.").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("Сохранить ZIP").performScrollTo().assertHasClickAction()
    }
}
