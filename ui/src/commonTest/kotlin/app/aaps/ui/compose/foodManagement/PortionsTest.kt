package app.aaps.ui.compose.foodManagement

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class PortionsTest {
    private val gtin = "4006381333931"
    private val label = """{"status":1,"code":"4006381333931","product":{"product_name":"Test","product_name_ru":"Тест","nutriments":{"carbohydrates_100g":4.2,"sugars_100g":3}}}"""
    private fun part(amount: String, per100: String) = checkNotNull(portionEntry("Item",amount,per100,LabelUnit.GRAM))

    @Test fun exactDecimalAndRounding() {
        assertEquals(420, hundredths("4,20"))
        assertEquals(420, hundredths("4.2"))
        assertEquals(11, portionDraft(listOf(part("250","4,2")),"","","")?.grams)
        assertEquals(0, portionDraft(listOf(part("50","0")),"","","")?.grams)
        for (invalid in listOf("-1", "3,2,1", "25.", "NaN", "1e2", "3.123", "100000.1", ""))
            assertNull(hundredths(invalid))
        assertNull(portionEntry("", "0", "2", LabelUnit.GRAM))
        assertNull(portionEntry("", "10", "101", LabelUnit.GRAM))
        assertNull(portionEntry("", "10", "2", null))
    }

    @Test fun mixedIngredientsRequireFinalYieldAndNeverRoundEachPart() {
        val inputs = listOf(part("10","4.1"),checkNotNull(portionEntry("", "10","4.1",LabelUnit.MILLILITRE)))
        assertNull(portionDraft(inputs,"Soup","","20"))
        assertNull(portionDraft(inputs,"Soup","15","20"))
        assertEquals(1, portionDraft(inputs,"Soup","20","20")?.grams)
        val cooked = listOf(part("90","70"), part("50","14"))
        assertEquals(35, portionDraft(cooked,"Meal","300","150")?.grams)
        assertNull(portionDraft(cooked,"Meal","50","5"))
        assertNull(portionDraft(List(51) { part("20","1") },"Meal","1","1"))
        assertEquals(100000, portionDraft(listOf(part("99999.99","100"),part("1","0")), "X","99999.99","99999.99")?.grams)
    }

    @Test fun validIdentifierAndLabel() {
        for (c in listOf("96385074","036000291452",gtin,"04006381333931")) assertTrue(validBarcode(c),c)
        for (c in listOf("00000000","4006381333932","1.234567", "1/234567", "１２３４５６７８", "")) assertFalse(validBarcode(c),c)
        val product = assertIs<LabelResult.Found>(parseLabel(gtin,label)).product
        assertEquals("Тест",product.name)
        assertEquals("4.2", product.carbohydrate)
        assertEquals(LabelResult.NotFound, parseLabel(gtin,"""{"status":0}"""))
    }

    @Test fun ambiguousProductsAreNotPresentedAsConfirmed() {
        for (doc in listOf(label.replace("4.2","101"),label.replace("4.2","-1"),
            label.replace("carbohydrates_100g","carbohydrates_serving"),label.replace("carbohydrates_100g","carbohydrates_prepared_100g"),
            label.replace("4.2","null"),label.replace(gtin,"96385074"),label.replace("4.2","4.2,\"carbohydrates_unit\":\"mg\""),
            label.replace("4.2","4.2,\"carbohydrates_unit\":\"kcal\""),label.replace("product_name","missing"),"{}", "[]", "broken"))
            assertEquals(LabelResult.Incomplete,parseLabel(gtin,doc))
    }

    @Test fun mockHttpNeverSendsHealthFieldsAndNeverRetries() = runTest {
        var requests = 0
        val engine = MockEngine { r ->
            requests++
            assertEquals("world.openfoodfacts.org",r.url.host)
            assertEquals("/api/v2/product/$gtin.json",r.url.encodedPath)
            assertEquals(setOf("fields"),r.url.parameters.names())
            assertTrue(r.headers[HttpHeaders.UserAgent]!!.contains("Apex9Food"))
            when(requests) {
                1 -> respond(label)
                2 -> respond("",HttpStatusCode.NotFound)
                3 -> respond("",HttpStatusCode.TooManyRequests)
                4 -> respond("x".repeat(131073))
                else -> respond("",HttpStatusCode.BadGateway)
            }
        }
        val http=HttpClient(engine)
        try {
            assertEquals(LabelResult.Incomplete,lookupLabel(http,"invalid"))
            assertIs<LabelResult.Found>(lookupLabel(http,gtin))
            assertEquals(LabelResult.NotFound,lookupLabel(http,gtin))
            assertEquals(LabelResult.Busy,lookupLabel(http,gtin))
            assertEquals(LabelResult.Incomplete,lookupLabel(http,gtin))
            assertEquals(LabelResult.Unavailable,lookupLabel(http,gtin))
            assertEquals(5,requests)
        } finally { http.close() }
    }
}
