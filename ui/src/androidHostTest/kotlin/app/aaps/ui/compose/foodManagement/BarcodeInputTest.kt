package app.aaps.ui.compose.foodManagement

import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class BarcodeInputTest {
    private fun pixels(value: String, format: BarcodeFormat): IntArray {
        val matrix = MultiFormatWriter().encode(value, format, 432, 144)
        return IntArray(432 * 144) { if (matrix[it % 432, it / 432]) 0xff000000.toInt() else -1 }
    }

    @Test fun readsProductLabelsInBothOrientations() {
        for ((value, format) in listOf("4006381333931" to BarcodeFormat.EAN_13, "96385074" to BarcodeFormat.EAN_8,
            "036000291452" to BarcodeFormat.UPC_A)) {
            val p = pixels(value, format)
            val rotated = IntArray(p.size) { i -> p[(143 - i % 144) * 432 + i / 144] }
            assertEquals(value, readRetailCode(p, 432, 144))
            assertEquals(value, readRetailCode(rotated, 144, 432))
        }
    }

    @Test fun rejectsNonRetailCodesAndInvalidSizes() {
        assertNull(readRetailCode(pixels("4006381333931", BarcodeFormat.CODE_128), 432, 144))
        assertNull(readRetailCode(IntArray(512), 16, 32))
        assertNull(readRetailCode(IntArray(1601), 1601, 1))
        assertNull(readRetailCode(IntArray(1), 2, 1))
    }
}
