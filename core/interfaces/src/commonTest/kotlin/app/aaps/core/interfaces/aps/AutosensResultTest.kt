package app.aaps.core.interfaces.aps

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutosensResultTest {

    @Test
    fun localRejectionFollowsCopiesWithoutChangingTheHistoryFormat() {
        val saved = Json.decodeFromString(AutosensResult.serializer(), """{"ratio":1.12,"carbsAbsorbed":9.0}""")
        assertFalse(saved.invalidInput)
        assertEquals(1.12, saved.ratio)
        val local = AutosensResult(invalidInput = true)
        assertTrue(local.copy().invalidInput)
        val format = Json { encodeDefaults = true }
        val fields = format.encodeToJsonElement(AutosensResult.serializer(), saved).jsonObject.keys
        assertEquals(setOf("ratio", "carbsAbsorbed", "sensResult", "pastSensitivity", "ratioLimit", "ratioFromTdd", "ratioFromCarbs"), fields)
        assertEquals(saved, format.decodeFromString(AutosensResult.serializer(), format.encodeToString(AutosensResult.serializer(), saved)))
    }
}
