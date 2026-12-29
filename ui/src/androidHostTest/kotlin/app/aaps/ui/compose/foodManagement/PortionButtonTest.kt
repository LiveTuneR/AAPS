package app.aaps.ui.compose.foodManagement

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.aaps.ui.compose.testing.AapsScreenFixture
import app.aaps.ui.compose.testing.setAapsContent
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ru-rRU-w360dp-h800dp-xhdpi")
class PortionButtonTest {
    @get:Rule val compose = createComposeRule()
    private fun node(tag: String) = compose.onNodeWithTag("portion-$tag")
    private fun fill(tag: String, value: String) = node(tag).performScrollTo().performTextReplacement(value)
    private fun click(tag: String) = node(tag).performScrollTo().performClick()

    @Test fun photoHasNoAutomaticTransferOrRequestAndBackPreservesTheExistingDraft() {
        compose.setAapsContent(AapsScreenFixture()) {
            PortionPanel(18,30,{}, { fail("Unexpected transfer") }) { fail("Unexpected lookup"); LabelResult.Unavailable }
        }
        fill("name", "Порция")
        click("photo")
        node("lookup").assertDoesNotExist()
        compose.onNodeWithTag("photo-confirm").assertDoesNotExist()
        compose.onNodeWithTag("meal-photo-back").performScrollTo().performClick()
        node("name").assertTextContains("Порция")
        node("apply").assertDoesNotExist()
    }

    @Test fun pixelsProduceABoundedJpegAndTinyPreviewsAreDeclined() {
        val source = android.graphics.Bitmap.createBitmap(1500, 1000, android.graphics.Bitmap.Config.ARGB_8888)
        val bytes = checkNotNull(encodeMealPhoto(source))
        val output = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertEquals(960, output.width)
        assertEquals(640, output.height)
        assertTrue(bytes.size <= 900000)
        assertFalse(source.isRecycled)
        assertNull(encodeMealPhoto(android.graphics.Bitmap.createBitmap(40,40,android.graphics.Bitmap.Config.ARGB_8888)))
    }

    @Test fun lookupRequiresAnExplicitActionAndANewCodeInvalidatesThePreviousResult() {
        var requests = 0
        compose.setAapsContent(AapsScreenFixture()) {
            PortionPanel(18, 30, {}, { fail("Unexpected transfer") }) {
                requests++
                LabelResult.Found(PackedProduct(it, "Пример", "Марка", "4.2"))
            }
        }
        fill("barcode", "4006381333932")
        node("lookup").assertIsNotEnabled()
        fill("barcode","4006381333931")
        compose.runOnIdle { assertEquals(0, requests) }
        click("lookup")
        compose.runOnIdle { assertEquals(1, requests) }
        node("name").assertTextContains("Пример")
        node("apply").assertDoesNotExist()
        click("g")
        node("density").assertTextContains("4.2")
        fill("size", "250")
        click("check")
        node("apply").assertIsEnabled()
        fill("barcode","96385074")
        node("apply").assertDoesNotExist()
        click("ml")
        node("density").assertTextContains("")
        compose.runOnIdle { assertEquals(1, requests) }
    }

    @Test fun wizardReplaceNeedsConfirmationAfterEveryChangeAndHonoursLimit() {
        val transfers = mutableListOf<PortionDraft>()
        compose.setAapsContent(AapsScreenFixture()) { PortionButton(18, 30) { transfers.add(it) } }
        node("open").performClick()
        click("g")
        fill("name", "Пример")
        fill("density", "4,2")
        fill("size","1000")
        node("apply").assertIsNotEnabled()
        node("check").assertIsNotEnabled()
        fill("size","200")
        node("apply").assertIsNotEnabled()
        click("check")
        node("apply").assertIsEnabled()
        fill("size","250")
        node("check").assertIsOff()
        node("apply").assertIsNotEnabled()
        compose.runOnIdle { assertTrue(transfers.isEmpty()) }
        click("check")
        click("apply")
        node("apply").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(PortionDraft("Пример","250",LabelUnit.GRAM,11)), transfers) }
    }

    @Test fun incompleteRecipeCannotReuseThePreviousPortion() {
        var draft: PortionDraft? = null
        compose.setAapsContent(AapsScreenFixture()) {
            PortionPanel(null, null, {}, { draft = it })
        }
        click("ml")
        fill("density", "8")
        fill("size","150")
        click("next")
        node("apply").assertDoesNotExist()
        click("g")
        fill("density", "60")
        fill("size","80")
        node("apply").assertDoesNotExist()
        fill("yield","300")
        fill("share","301")
        node("apply").assertDoesNotExist()
        fill("share","150")
        click("check")
        click("apply")
        compose.runOnIdle { assertEquals(PortionDraft("","150",LabelUnit.GRAM,30), draft) }
    }
}
