package app.aaps.implementations

import app.aaps.BuildConfig
import app.aaps.core.data.model.RM
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.maintenance.FileListProvider
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.pump.PumpWithConcentration
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.di.ExternalOptionsOverride
import app.aaps.plugins.constraints.safety.SafetyPlugin
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** Exercise the real shipping classifier and safety plugin with no external options.
 * This only characterizes the build gate. Objectives, pump capability, CGM quality,
 * preferences and individual treatment limits remain independent conditions.
 */
class ApexReleaseContractTest {
    @Test fun fullBuildReportsItsActualLoopAndSmbEligibility() = runTest {
        val files = mock<FileListProvider>()
        val config = ConfigImpl({ files }, ExternalOptionsOverride.NONE)
        assertThat(config.APS).isTrue()
        assertThat(config.APPLICATION_ID).isEqualTo("info.nightscout.androidaps")
        assertThat(config.VERSION).isEqualTo(config.VERSION_NAME)
        assertThat(BuildConfig.VERSION_CODE).isGreaterThan(2012)
        assertThat(config.isEngineeringMode()).isFalse()
        assertThat(config.VERSION).isEqualTo("4.0.2-beta-apex9")
        assertThat(config.isDev()).isFalse()

        val log = mock<AAPSLogger>()
        val checker = mock<ConstraintsChecker>()
        val plugins = mock<ActivePlugin>()
        val pump = mock<PumpWithConcentration>()
        whenever(plugins.activePump).thenReturn(pump)
        val text = mock<TextResolver>()
        whenever(text.gs(any())).thenReturn("safety constraint")
        val db = mock<PersistenceLayer>()
        whenever(db.getRunningModeActiveAt(any())).thenReturn(RM(timestamp = 0, mode = RM.Mode.CLOSED_LOOP, duration = 0))
        val safety = SafetyPlugin(log, text, mock(), checker, plugins, mock(), config, db, mock(), mock(), mock())
        val allowed = safety.isClosedLoopAllowed(ConstraintObject(true, log))
        whenever(checker.isClosedLoopAllowed()).thenReturn(allowed)
        val smb = safety.isSMBModeEnabled(ConstraintObject(true, log))
        assertThat(allowed.value()).isEqualTo(!config.isDev())
        assertThat(smb.value()).isEqualTo(allowed.value())
        assertThat(allowed.value()).isTrue()
        assertThat(smb.value()).isTrue()
        val line = "A9_VERSION version=${config.VERSION} code=${BuildConfig.VERSION_CODE} " +
            "build=${config.BUILD_TYPE} dev=${config.isDev()} loop=${allowed.value()} smb=${smb.value()} sha=${BuildConfig.SOURCE_SHA}"
        println(line)
        assertThat(safety.isClosedLoopAllowed(ConstraintObject(false, log)).value()).isFalse()
        assertThat(safety.isSMBModeEnabled(ConstraintObject(false, log)).value()).isFalse()
        whenever(db.getRunningModeActiveAt(any())).thenReturn(RM(timestamp = 0, mode = RM.Mode.OPEN_LOOP, duration = 0))
        assertThat(safety.isSMBModeEnabled(ConstraintObject(true, log)).value()).isFalse()
    }
}
