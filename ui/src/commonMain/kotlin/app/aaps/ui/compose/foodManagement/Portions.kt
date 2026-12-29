package app.aaps.ui.compose.foodManagement

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CancellationException
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal data class PackedProduct(val barcode: String, val name: String, val brand: String, val carbohydrate: String)
internal enum class LabelUnit(val symbol: String) { GRAM("g"), MILLILITRE("ml") }
internal data class PortionEntry(val name: String, val size: Int, val density: Int, val unit: LabelUnit) {
    // Size and carbohydrate per 100 units both have two decimal places. Sum before rounding.
    val millionths: Long get() = size.toLong() * density
}
internal data class PortionDraft(val name: String, val size: String, val unit: LabelUnit, val grams: Int)

private val labelNumber = Regex("[0-9]{1,5}([.,][0-9]{1,2})?")
internal fun hundredths(raw: String): Int? {
    val s = raw.trim().replace(',', '.')
    if (!labelNumber.matches(s)) return null
    return s.substringBefore('.').toInt() * 100 + s.substringAfter('.', "").padEnd(2, '0').toInt()
}

internal fun printHundredths(value: Long): String =
    (value / 100).toString() + (value % 100).toString().padStart(2, '0').trimEnd('0').let { if (it.isEmpty()) "" else ".$it" }

internal fun portionEntry(name: String, size: String, carbs: String, unit: LabelUnit?): PortionEntry? {
    val amount = hundredths(size)?.takeIf { it > 0 } ?: return null
    val density = hundredths(carbs)?.takeIf { it in 0..10000 } ?: return null
    return PortionEntry(name.trim().take(100), amount, density, unit ?: return null)
}

/** A recipe is saved with the measured final yield (after cooking), never the sum of input volumes and weights. */
internal fun portionDraft(parts: List<PortionEntry>, recipeName: String, yieldGrams: String, serving: String): PortionDraft? {
    if (parts.isEmpty() || parts.size > 50) return null
    if (parts.any { it.size !in 1..9999999 || it.density !in 0..10000 }) return null
    val total = parts.sumOf { it.millionths }
    if (parts.size == 1) {
        val x = parts.single()
        return PortionDraft(x.name, printHundredths(x.size.toLong()), x.unit, ((total + 500000) / 1000000).toInt())
    }
    val cooked = hundredths(yieldGrams)?.takeIf { it > 0 } ?: return null
    val portion = hundredths(serving)?.takeIf { it in 1..cooked } ?: return null
    if (total > cooked * 10000L) return null
    // total <= 99,999,990,000, so this product fits in a Long even at the largest accepted serving.
    val divisor = cooked.toLong() * 1000000
    val carbs = ((total * portion + divisor / 2) / divisor).toInt()
    return PortionDraft(recipeName.trim().take(100), printHundredths(portion.toLong()), LabelUnit.GRAM, carbs)
}

internal fun validBarcode(s: String): Boolean {
    if (s.length !in listOf(8, 12, 13, 14) || s.any { it !in '0'..'9' } || s.all { it == '0' }) return false
    return s.reversed().mapIndexed { i, c -> (c - '0') * if (i % 2 == 0) 1 else 3 }.sum() % 10 == 0
}

internal sealed interface LabelResult {
    data class Found(val product: PackedProduct) : LabelResult
    data object NotFound : LabelResult
    data object Incomplete : LabelResult
    data object Busy : LabelResult
    data object Unavailable : LabelResult
}

private fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
private fun String.cleanLabel() = replace(Regex("[\\p{Cc}\\p{Cf}]"), " ").trim().take(100)

internal fun parseLabel(code: String, text: String): LabelResult {
    if (!validBarcode(code)) return LabelResult.Incomplete
    val root = try { Json.parseToJsonElement(text) as? JsonObject } catch (_: IllegalArgumentException) { null }
        ?: return LabelResult.Incomplete
    if (root.field("status") == "0") return LabelResult.NotFound
    val p = root["product"] as? JsonObject ?: return LabelResult.Incomplete
    if (root.field("status") != "1" || (root.field("code") ?: p.field("code")) != code ||
        p.field("code")?.let { it != code } == true || p.field("no_nutrition_data") in listOf("on","1","true")
    ) return LabelResult.Incomplete
    val n = p["nutriments"] as? JsonObject ?: return LabelResult.Incomplete
    // Never use sugar, kcal, prepared-only data or a per-serving value as carbohydrate per 100.
    val carbs = n.field("carbohydrates_100g")?.let(::hundredths)?.takeIf { it <= 10000 }
        ?: return LabelResult.Incomplete
    if (n.field("carbohydrates_unit")?.lowercase()?.let { it != "g" } == true) return LabelResult.Incomplete
    val name = listOf("product_name_ru","product_name","product_name_en")
        .firstNotNullOfOrNull { key -> p.field(key)?.cleanLabel()?.takeIf { it.isNotEmpty() } } ?: return LabelResult.Incomplete
    return LabelResult.Found(PackedProduct(code, name, p.field("brands")?.cleanLabel().orEmpty(), printHundredths(carbs.toLong())))
}

/** The only outgoing field chosen by the user is a validated GTIN. No CGM, history, photo or health data. */
internal suspend fun lookupLabel(http: HttpClient, code: String): LabelResult {
    if (!validBarcode(code)) return LabelResult.Incomplete
    return try {
        http.prepareGet("https://world.openfoodfacts.org/api/v2/product/$code.json") {
            header(HttpHeaders.UserAgent, "Apex9Food/1.0 (https://github.com/LiveTuneR/AAPS)")
            parameter("fields", "code,product_name,product_name_ru,product_name_en,brands,nutriments,no_nutrition_data")
        }.execute { response ->
            when (response.status) {
                HttpStatusCode.NotFound -> LabelResult.NotFound
                HttpStatusCode.TooManyRequests -> LabelResult.Busy
                HttpStatusCode.OK -> {
                    val bytes = response.bodyAsChannel().readRemaining(131073L).readByteArray()
                    if (bytes.size > 131072) LabelResult.Incomplete else parseLabel(code, bytes.decodeToString())
                }
                else -> LabelResult.Unavailable
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        LabelResult.Unavailable
    }
}
