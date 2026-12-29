package app.aaps.ui.compose.overview

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class CgmAppButtonTest {
    @Test fun chooserIsLimitedToInstalledAllowlistedApps() {
        val installed = setOf("tk.glucodata", "com.microtech.aidexx.lumi.mmoll", "tk.glucodata.ng", "other.app")
        assertThat(cgmChoices(installed::contains).map { it.title }).containsExactly("Lumiflex", "JugglucoNG", "Juggluco").inOrder()
        assertThat(cgmChoices { false }).isEmpty()
        assertThat(cgmChoices { it == "tk.glucodata" }.single().title).isEqualTo("Juggluco")
        assertThat(cgmChoices { true }.map { it.id }).containsNoDuplicates()
    }
}
