package app.aaps.ui.compose.foodManagement

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.json.JSONArray
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

internal class MealPhotoTest {
    private val url = "https://food.invalid/v1/chat/completions"
    private val valid = """{"food":true,"name":"Яблоко","low":20,"high":24,"uncertain":true}"""
    private val picture = byteArrayOf(-1, -40, 4, -1, -39)
    private fun answer(payload: String = valid) = buildJsonObject {
        putJsonArray("choices") { addJsonObject {
            put("finish_reason","stop")
            putJsonObject("message") { put("content",payload) }
        } }
    }.toString()

    @Test fun noPartialOrUntrustedEstimates() {
        assertEquals(MealRange("Яблоко",20,24,true), parseMealRange(answer()))
        for (text in listOf("", "not JSON", "null", """{"food":false}""",
            valid.replace("20", "-3"), valid.replace("24", "19"), valid.replace("20", "20.1"),
            valid.replace("20", "\"20\""), valid.replace("24", "501"), valid.replace("true", "false"),
            valid.replace("Яблоко", "https://example.invalid"), valid.dropLast(1) + ",\"dose\":1}"))
            assertNull(parseMealRange(answer(text)), text)
        assertNull(parseMealRange(answer().replace("stop","length")))
        assertNull(parseMealRange(answer() + " ".repeat(32768)))
    }

    @Test fun noAutomaticValueAndNoExceedingLimits() {
        fun draft(mass: String, grams: String, verified: Boolean = true, max: Int? = 40) =
            reviewedMeal("Fruit",mass, grams, verified, current = 4, limit = max)
        assertNull(draft("150",""))
        assertNull(draft("150","20",false))
        assertNull(draft("150","42"))
        assertNull(draft("150","20",max = null))
        assertNull(draft("10","20"))
        assertNull(draft("150","020"))
        assertEquals(19, draft("150,5","19")?.grams)
        assertEquals("150.5", draft("150,5","19")?.size)
    }

    @Test fun onlyExplicitSecureProviderAndImage() = runTest {
        var requests = 0
        val engine = MockEngine { r ->
            requests++
            assertEquals(HttpMethod.Post,r.method)
            assertEquals(url,r.url.toString())
            assertEquals("Bearer sample",r.headers[HttpHeaders.Authorization])
            val raw = (r.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
            assertFalse(raw.contains("Bearer sample"))
            val body = Json.parseToJsonElement(raw).jsonObject
            assertEquals(setOf("model","messages"), body.keys)
            assertTrue(raw.contains("data:image/jpeg;base64,"))
            assertTrue(raw.contains("180 г"))
            respond(answer())
        }
        HttpClient(engine).use { client ->
            for (endpoint in listOf("http://x/chat/completions","https://user@x/chat/completions",
                url+"?key=secret",url+"#hidden","https://x/other","file:///tmp/")) {
                assertNull(requestMealPhoto(client,endpoint,"vision","sample",picture,""))
            }
            assertNull(requestMealPhoto(client,url,"vision","sample",byteArrayOf(),""))
            assertEquals(0,requests)
            assertEquals(20,requestMealPhoto(client,url,"vision","sample",picture,"180 г")?.low)
            assertEquals(1,requests)
        }
    }

    @Test fun allServicePresetsUseExactlyOneExplicitPictureAndNoImplicitModelOrKey() = runTest {
        for (service in MealService.entries) {
            var requests = 0
            val engine = MockEngine { r ->
                requests++
                assertEquals(service.endpoint, r.url.toString())
                assertEquals("Bearer sample", r.headers[HttpHeaders.Authorization])
                val json = (r.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                val parsed = Json.parseToJsonElement(json).jsonObject
                assertEquals("vision", parsed.getValue("model").jsonPrimitive.content)
                assertFalse(json.contains("Bearer sample"))
                assertEquals(1, json.split("data:image/jpeg;base64,").size - 1)
                when (service) {
                    MealService.OPENAI -> {
                        assertEquals(false, parsed.getValue("store").jsonPrimitive.boolean)
                        val schema = parsed.getValue("response_format").jsonObject.getValue("json_schema").jsonObject
                        assertTrue(schema.getValue("strict").jsonPrimitive.boolean)
                        assertEquals(5, schema.getValue("schema").jsonObject.getValue("required").jsonArray.size)
                    }
                    MealService.DEEPSEEK -> assertEquals("json_object", parsed.getValue("response_format").jsonObject.getValue("type").jsonPrimitive.content)
                    else -> assertEquals(setOf("model", "messages"), parsed.keys)
                }
                respond(answer())
            }
            HttpClient(engine).use { client ->
                assertNull(requestMealPhoto(client, service.endpoint, "", "sample", picture, ""))
                assertNull(requestMealPhoto(client, service.endpoint, "vision", "", picture, ""))
                assertEquals(0, requests)
                assertEquals(20, requestMealPhoto(client, service.endpoint, "vision", "sample", picture, "180 г")?.low)
                assertEquals(1, requests)
            }
        }
    }

    @Test fun emptyToolMetadataIsHarmlessButToolCallsAndRefusalsCannotBecomeFood() {
        fun withFields(fields: String) = answer().replace("\"content\":", "$fields,\"content\":")
        for (value in listOf("null", "[]"))
            assertEquals(20, parseMealRange(withFields("\"tool_calls\":$value"))?.low)
        assertNull(parseMealRange(withFields("\"tool_calls\":[{}]")))
        assertNull(parseMealRange(withFields("\"function_call\":{}")))
        assertNull(parseMealRange(withFields("\"refusal\":\"not food\"")))
    }

    @Test fun providerErrorsExposeOnlyLocalCategoriesAndNeverRetry() = runTest {
        for ((status, expected) in mapOf(400 to MealIssue.MODEL, 403 to MealIssue.ACCESS, 429 to MealIssue.LIMIT, 500 to MealIssue.CONNECTION)) {
            val problems = mutableListOf<MealIssue>()
            var calls = 0
            HttpClient(MockEngine { calls++; respond(answer(), HttpStatusCode.fromValue(status)) }).use {
                assertNull(requestMealPhoto(it, url, "vision", "sample", picture, "", problems::add))
            }
            assertEquals(listOf(expected), problems)
            assertEquals(1, calls)
        }
    }

    @Test fun noFallbackToTextOrRedirectOrRetry() = runTest {
        for (status in listOf(HttpStatusCode.TemporaryRedirect,HttpStatusCode.TooManyRequests,
            HttpStatusCode.Unauthorized,HttpStatusCode.InternalServerError,HttpStatusCode.OK)) {
            var calls = 0
            HttpClient(MockEngine { calls++; respond("a".repeat(33_000),status) }) { followRedirects = false }.use {
                assertNull(requestMealPhoto(it,url,"vision","sample",picture,""))
                assertEquals(1, calls)
            }
        }
        HttpClient(MockEngine { throw CancellationException("dialog closed") }).use {
            try { requestMealPhoto(it,url,"vision","sample",picture,""); fail<Unit>("ignored cancellation") }
            catch (_: CancellationException) { }
        }
    }

    @Test fun historyKeepsOnlyTwentyNumericReviews() {
        var rows = JSONArray()
        repeat(30) {
            rows = MealPhotoHistory.add(rows,MealRange("private",14,24,true),
                PortionDraft("private", "100", LabelUnit.GRAM,18),it.toLong())
        }
        assertEquals(20,rows.length())
        assertEquals(29,rows.getJSONObject(0).getInt("time"))
        assertEquals(10,rows.getJSONObject(19).getInt("time"))
        assertFalse(rows.toString().contains("private"))
        assertEquals(setOf("time","low","high","chosen","mass"),rows.getJSONObject(0).keys().asSequence().toSet())
    }
}
