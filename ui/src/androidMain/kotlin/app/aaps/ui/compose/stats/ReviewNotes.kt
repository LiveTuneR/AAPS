package app.aaps.ui.compose.stats

import android.content.Context
import android.util.AtomicFile
import app.aaps.core.data.model.CA
import java.io.File
import java.security.MessageDigest
import java.util.Properties

/** A reused row number must not inherit the label of a previous event. No free text or therapy data in the file. */
internal fun reviewKey(entry: CA): String? {
    if (entry.id <= 0L) return null
    val identity = listOf(entry.id, entry.timestamp, entry.dateCreated, entry.duration, entry.amount.toBits()).joinToString("|")
    return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
}

/** App-private, excluded from Android backup and independent of settings export and therapy storage. */
internal object ReviewNotes {
    private fun notes(context: Context) = AtomicFile(File(context.noBackupFilesDir, "carb-review-v1.properties"))

    @Synchronized
    fun read(context: Context): Map<String, MealTag> {
        val file = notes(context)
        if (!file.baseFile.exists()) return emptyMap()
        val props = Properties()
        file.openRead().use { props.load(it) }
        return props.stringPropertyNames().associateWith { MealTag.valueOf(props.getProperty(it)) }
    }

    @Synchronized
    fun update(context: Context, key: String, tag: MealTag): Map<String, MealTag> {
        val next = read(context).toMutableMap()
        if (tag == MealTag.UNKNOWN) next.remove(key) else next[key] = tag
        val file = notes(context)
        val output = file.startWrite()
        try {
            val props = Properties()
            next.forEach { (k, v) -> props.setProperty(k, v.name) }
            props.store(output, null)
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
        return read(context).also { check(it == next) }
    }
}
