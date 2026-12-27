package app.aaps.settingsstore

import app.aaps.core.data.plugin.PluginType
import app.aaps.core.keys.BooleanComposedKey
import app.aaps.pump.apex.ApexPumpPlugin
import app.aaps.pump.apex.utils.keys.ApexBooleanKey
import app.aaps.pump.apex.utils.keys.ApexDoubleKey
import app.aaps.pump.apex.utils.keys.ApexStringKey
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Synthetic legacy getAll() data, actual store codec and migration. No pump or plugin is started. */
class ApexSettingsUpgradeTest {

    @TempDir lateinit var dir: File

    @Test
    fun `Apex selection and private driver settings survive migration and reopen`() {
        val selected = BooleanComposedKey.ConfigBuilderEnabled.composeKey(
            PluginType.PUMP.name + "_" + ApexPumpPlugin::class.simpleName
        )
        assertThat(selected).isEqualTo("ConfigBuilder_Enabled_PUMP_ApexPumpPlugin")
        val settings = mapOf(
            "apex_log_insulin_change" to false,
            "apex_log_battery_change" to true,
            "apex_calc_battery_percentage" to false,
            "apex_hide_serial" to true,
            "apex_enable_experimental_control" to false,
            "apex_max_basal" to 0f,
            "apex_max_bolus" to 0f,
            "apex_low_batt_vtg" to 1.1f,
            "apex_high_batt_vtg" to 1.6f,
            "apex_serial_number" to "fixture",
            "apex_last_connected_serial_number" to "fixture-last",
            "apex_bt_address" to "fixture-address",
            "apex_alarm_length" to "Short",
            "apex_battery_type" to "Custom",
            "apex_fw_ver" to "AUTO"
        )
        val keys = ApexBooleanKey.entries + ApexDoubleKey.entries + ApexStringKey.entries
        assertThat(keys.map { it.key }).containsExactlyElementsIn(settings.keys)
        assertThat(keys.filterNot { it.exportable }.map { it.key }).containsExactly(
            "apex_last_connected_serial_number", "apex_bt_address"
        )
        assertThat(ApexBooleanKey.EnableExperimentalControl.defaultValue).isFalse()
        val legacy = settings + mapOf(
            selected to true, "ConfigBuilder_Enabled_PUMP_VirtualPumpPlugin" to false
        )
        val expected = legacy.mapValues { (_, v) -> if (v is Float) v.toString().toDouble() else v }
        val oldFile = File(dir, "legacy.xml").apply { writeText("<map/>") }
        val keysInMemory = MemoryKeys()
        val storeDir = File(dir, "store")
        repeat(2) { pass ->
            val setup = AndroidStorage.Setup(storeDir, keysInMemory, oldFile) {
                if (pass == 0) legacy else mapOf(selected to false, "apex_enable_experimental_control" to true)
            }
            val opened = AndroidStorage.openWith(setup)
            try {
                assertThat(opened.failure).isNull()
                assertThat(opened.store.getAll()).containsExactlyEntriesIn(expected)
                assertThat(opened.store.getBoolean(selected, false)).isTrue()
                assertThat(opened.store.getBoolean(ApexBooleanKey.EnableExperimentalControl.key, true)).isFalse()
                assertThat(oldFile.readText()).isEqualTo("<map/>")
            } finally {
                opened.close()
            }
        }
    }
}
