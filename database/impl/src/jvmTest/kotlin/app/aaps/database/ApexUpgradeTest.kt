package app.aaps.database

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import app.aaps.database.di.createCustomIndexes
import app.aaps.database.di.databaseMigrations
import app.aaps.database.entities.embedments.InterfaceIDs
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test

/** Exercise the real Room upgrade with the Android migration list and SQLite driver, without a phone. */
class ApexUpgradeTest {
    private val dir = createTempDirectory("aaps-apex-upgrade")
    private val path = "$dir/test.db"
    private val start = 1_700_000_000_000L

    @AfterTest fun close() {
        dir.toFile().deleteRecursively()
    }

    private fun seed(rows: Int, interrupt: Boolean = false) {
        val file = File("src/androidDeviceTest/assets/app.aaps.database.AppDatabase/35.json")
        val schema = Json.parseToJsonElement(file.readText()).jsonObject.getValue("database").jsonObject
        check(schema.getValue("version").jsonPrimitive.int == 35)
        BundledSQLiteDriver().open(path).use { sql ->
            sql.execSQL("PRAGMA foreign_keys = ON")
            sql.execSQL("BEGIN")
            for (table in schema.getValue("entities").jsonArray.map { it.jsonObject }) {
                val name = table.getValue("tableName").jsonPrimitive.content
                fun create(item: JsonObject) {
                    sql.execSQL(item.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", name))
                }
                create(table)
                table["indices"]?.jsonArray?.forEach { create(it.jsonObject) }
            }
            schema.getValue("setupQueries").jsonArray.forEach { sql.execSQL(it.jsonPrimitive.content) }
            createCustomIndexes(sql)
            sql.execSQL(
                """WITH RECURSIVE ticks(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM ticks WHERE i < $rows)
                INSERT INTO glucoseValues(id,version,dateCreated,isValid,timestamp,utcOffset,value,trendArrow,sourceSensor)
                SELECT i,0,$start,1,$start + i*60000,0,100 + i%21,'NONE',
                  CASE WHEN i = 1 THEN 'DEXCOM_G6_NATIVE' WHEN i = 2 THEN 'SIBIONIC' ELSE 'AIDEX' END FROM ticks"""
            )
            for ((i, pump) in listOf("MEDTRUM", "APEX_TRUCARE_III").withIndex()) {
                sql.execSQL(
                    """INSERT INTO boluses(id,version,dateCreated,isValid,timestamp,utcOffset,amount,type,
                    isBasalInsulin,insulinLabel,insulinEndTime,insulinPeakTime,concentration,pumpType,pumpSerial,pumpId)
                    VALUES ($i+1,0,$start,1,$start+$i,0,1.25,'NORMAL',0,'fixture',18000000,4500000,1.0,'$pump','sim-$i',42+$i)"""
                )
            }
            sql.execSQL("INSERT INTO carbs(version,dateCreated,isValid,timestamp,utcOffset,duration,amount) VALUES (0,$start,1,$start,0,10800000,35)")
            if (interrupt) sql.execSQL(
                """CREATE TRIGGER stop_upgrade BEFORE UPDATE OF sourceSensor ON glucoseValues
                   WHEN OLD.id = 2 BEGIN SELECT RAISE(ABORT,'intentional migration interruption'); END"""
            )
            sql.execSQL("PRAGMA user_version=35")
            sql.execSQL("COMMIT")
        }
    }

    private fun open() = Room.databaseBuilder<AppDatabase>(name = path)
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .addMigrations(*databaseMigrations)
        .addCallback(object : RoomDatabase.Callback() {
            override fun onOpen(connection: SQLiteConnection) = createCustomIndexes(connection)
        }).build()

    private fun SQLiteConnection.scalar(sql: String): String = prepare(sql).use {
        check(it.step()) { sql }
        it.getText(0)
    }

    private fun verifyFile(version: Int, size: Int) = BundledSQLiteDriver().open(path).use {
        assertThat(it.scalar("PRAGMA user_version")).isEqualTo(version.toString())
        assertThat(it.scalar("PRAGMA integrity_check")).isEqualTo("ok")
        it.prepare("PRAGMA foreign_key_check").use { check -> assertThat(check.step()).isFalse() }
        assertThat(it.scalar("SELECT count(*) FROM glucoseValues")).isEqualTo(size.toString())
        assertThat(it.scalar("SELECT count(*) FROM glucoseValues WHERE sourceSensor='AIDEX'")).isEqualTo((size - 2).toString())
        assertThat(it.scalar("SELECT count(*) FROM glucoseValues WHERE timestamp<>$start + id*60000 OR value<>100+id%21")).isEqualTo("0")
        assertThat(it.scalar("SELECT sourceSensor FROM glucoseValues WHERE id=1")).isEqualTo(if (version == 35) "DEXCOM_G6_NATIVE" else "DEXCOM_G6")
        assertThat(it.scalar("SELECT sourceSensor FROM glucoseValues WHERE id=2")).isEqualTo(if (version == 35) "SIBIONIC" else "SIBIONIC_UNKNOWN")
        assertThat(it.scalar("SELECT count(*) FROM sqlite_master WHERE type='index' AND name GLOB 'index_*_end'")).isEqualTo("5")
        assertThat(it.scalar("SELECT count(*) FROM boluses")).isEqualTo("2")
        assertThat(it.scalar("SELECT count(*) FROM carbs WHERE duration=10800000 AND amount=35")).isEqualTo("1")
    }

    @Test fun upgradeAndColdReopenRetainMinuteDataAndBothPumpIdentities() = runBlocking<Unit> {
        val size = 180 * 24 * 60
        seed(size)
        repeat(2) {
            val db = open()
            try {
                val newest = db.glucoseValueDao.getLast()
                assertThat(newest?.timestamp).isEqualTo(start + size * 60_000L)
                val week = db.glucoseValueDao.getRecordedMinutesForReview(start + (size - 10079) * 60_000L, start + size * 60_000L)
                assertThat(week).hasSize(10080)
                assertThat(week.zipWithNext().all { (a,b) -> b.timestamp - a.timestamp == 60_000L }).isTrue()
                val first = checkNotNull(db.bolusDao.findById(1))
                val second = checkNotNull(db.bolusDao.findById(2))
                assertThat(first.interfaceIDs.pumpType).isEqualTo(InterfaceIDs.PumpType.MEDTRUM)
                assertThat(second.interfaceIDs.pumpType).isEqualTo(InterfaceIDs.PumpType.APEX_TRUCARE_III)
                assertThat(first.interfaceIDs.pumpId).isEqualTo(42L)
                assertThat(second.interfaceIDs.pumpId).isEqualTo(43L)
                assertThat(first.amount).isEqualTo(1.25)
                assertThat(second.amount).isEqualTo(1.25)
            } finally { db.close() }
        }
        verifyFile(36, size)
    }

    @Test fun interruptedMigrationDoesNotDropRowsOrIndexesAndCanBeRetried() = runBlocking<Unit> {
        seed(100, interrupt = true)
        val db = open()
        val failure = try { runCatching { db.glucoseValueDao.getLast() }.exceptionOrNull() } finally { db.close() }
        assertThat(generateSequence(failure) { it.cause }.any { it.message?.contains("intentional migration interruption") == true }).isTrue()
        verifyFile(35, 100)
        BundledSQLiteDriver().open(path).use { it.execSQL("DROP TRIGGER stop_upgrade") }
        val retry = open()
        try {
            assertThat(retry.glucoseValueDao.getLast()?.timestamp).isEqualTo(start + 100 * 60_000L)
        } finally { retry.close() }
        verifyFile(36, 100)
    }
}
