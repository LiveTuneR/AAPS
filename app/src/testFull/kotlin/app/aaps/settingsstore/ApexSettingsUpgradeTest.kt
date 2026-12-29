package app.aaps.settingsstore

import android.content.Context
import android.content.SharedPreferences
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

import app.aaps.core.data.plugin.PluginType
import app.aaps.core.keys.BooleanComposedKey
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.IntKey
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
    fun legacyRecordsAreSeparateReadOnlyAndBounded() {
        val context = mock<Context>()
        val events = mock<SharedPreferences>()
        val diagnostic = mock<SharedPreferences>()
        whenever(context.getSharedPreferences("activity_context_shadow", Context.MODE_PRIVATE)).thenReturn(events)
        whenever(context.getSharedPreferences("apex-therapy-diagnostics", Context.MODE_PRIVATE)).thenReturn(diagnostic)
        whenever(events.getString("events_v1", null)).thenReturn("event", "x".repeat(512001))
        whenever(diagnostic.getString("last-attempt", null)).thenReturn("attempt").thenThrow(ClassCastException())
        assertThat(AndroidStorage.legacyApexAttempt(context)).isEqualTo("attempt")
        assertThat(AndroidStorage.legacyActivityReceipts(context)).isEqualTo("event")
        assertThat(AndroidStorage.legacyApexAttempt(context)).isNull()
        assertThat(AndroidStorage.legacyActivityReceipts(context)).isNull()
        verify(events, never()).edit()
        verify(diagnostic, never()).edit()
    }

    @Test
    fun `Apex7 SMB options keep both explicit states and the interval across two opens`() {
        val keys = listOf(BooleanKey.ApsUseSmb, BooleanKey.ApsUseSmbAlways, BooleanKey.ApsUseSmbWithCob,
            BooleanKey.ApsUseSmbWithLowTt, BooleanKey.ApsUseSmbWithHighTt, BooleanKey.ApsUseSmbAfterCarbs, BooleanKey.ApsUseUam)
        assertThat(keys.map { it.key }).containsExactly("use_smb", "enableSMB_always", "enableSMB_with_COB",
            "enableSMB_with_temptarget", "enableSMB_with_high_temptarget", "enableSMB_after_carbs", "use_uam").inOrder()
        assertThat(IntKey.ApsMaxSmbFrequency.key).isEqualTo("smbinterval")
        listOf(false, true).forEach { enabled ->
            val before = keys.mapIndexed { i, k -> k.key to if (i % 2 == 0) enabled else !enabled }.toMap() +
                mapOf("smbinterval" to 5)
            val file = File(dir, "source-$enabled.xml").apply { writeText("<map/>") }
            val target = File(dir, "new-$enabled")
            val memory = MemoryKeys()
            repeat(2) { pass ->
                val result = AndroidStorage.openWith(AndroidStorage.Setup(target, memory, file) {
                    if (pass == 0) before else mapOf("use_smb" to !enabled, "smbinterval" to 3)
                })
                try {
                    assertThat(result.failure).isNull()
                    assertThat(result.store.getAll()).containsExactlyEntriesIn(before)
                    assertThat(result.store.getBoolean(BooleanKey.ApsUseSmb.key, !enabled)).isEqualTo(enabled)
                    assertThat(result.store.getInt(IntKey.ApsMaxSmbFrequency.key, 0)).isEqualTo(5)
                } finally {
                    result.close()
                }
            }
        }
    }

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
        // The pre-journal store stays byte-for-byte representative of the previous release.
        // An upgrade must not opt its owner into a new type of pump query.
        assertThat(keys.map { it.key }).containsExactlyElementsIn(settings.keys + "apex_read_refill_journal" + "apex_shadow_v4")
        assertThat(keys.filterNot { it.exportable }.map { it.key }).containsExactly(
            "apex_last_connected_serial_number", "apex_bt_address", "apex_read_refill_journal", "apex_shadow_v4"
        )
        assertThat(ApexBooleanKey.RefillJournal.defaultValue).isFalse()
        assertThat(ApexBooleanKey.ShadowV4.defaultValue).isFalse()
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
                assertThat(opened.store.getAll()).doesNotContainKey(ApexBooleanKey.RefillJournal.key)
                assertThat(opened.store.getAll()).doesNotContainKey(ApexBooleanKey.ShadowV4.key)
                assertThat(opened.store.getBoolean(ApexBooleanKey.ShadowV4.key, ApexBooleanKey.ShadowV4.defaultValue)).isFalse()
                assertThat(opened.store.getBoolean(ApexBooleanKey.RefillJournal.key, ApexBooleanKey.RefillJournal.defaultValue)).isFalse()
                assertThat(opened.store.getBoolean(ApexBooleanKey.EnableExperimentalControl.key, true)).isFalse()
                assertThat(oldFile.readText()).isEqualTo("<map/>")
            } finally {
                opened.close()
            }
        }
    }
}
