package app.aaps.plugins.source.aidexble

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ru-rRU-w320dp-h640dp")
class AiDexScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun connectionRequiresExplicitSelectionAndForgetIsLocal() {
        val plugin = mock<AiDexDirectPlugin>()
        val state = MutableStateFlow(AiDexViewState())
        whenever(plugin.screen).thenReturn(state)
        whenever(plugin.savedSerial()).thenReturn("")
        compose.setContent { MaterialTheme { AiDexScreen(plugin).Render({}, {}, null) } }
        compose.onNodeWithText("Подключить").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performScrollTo().performTextInput("ab12345")
        compose.onNodeWithText("Подключить").assertIsNotEnabled()
        compose.onNode(isToggleable()).performScrollTo().performClick()
        compose.onNodeWithText("Подключить").performScrollTo().assertIsEnabled().performClick()
        verify(plugin).connect("AB12345")
        compose.runOnIdle { state.value = AiDexViewState(AiDexState.NO_SIGNAL) }
        compose.onNodeWithText("Отключить и забыть на этом телефоне").performScrollTo().performClick()
        verify(plugin).forget()
    }
}
