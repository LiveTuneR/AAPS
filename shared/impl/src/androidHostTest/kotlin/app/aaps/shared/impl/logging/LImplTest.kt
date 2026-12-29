package app.aaps.shared.impl.logging

import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LImplTest {

    @Mock lateinit var preferences: Preferences

    private lateinit var sut: LImpl

    @BeforeEach
    fun setUp() {
        MockitoAnnotations.openMocks(this)
        sut = LImpl { preferences }
    }

    @Test fun locationAwareLogOverloadsAndFormattedWarningsHonorDisabledTags() {
        val settings = org.mockito.kotlin.mock<app.aaps.core.interfaces.logging.L>()
        val toggle = sut.findByName("APS")
        toggle.enabled = false
        org.mockito.kotlin.whenever(settings.findByName(LTag.APS.tag)).thenReturn(toggle)
        val logger = AAPSLoggerProduction(settings)
        logger.debug("source", "method", 1, LTag.APS, "debug")
        logger.info("source", "method", 1, LTag.APS, "info")
        logger.warn("source", "method", 1, LTag.APS, "warn")
        logger.warn(LTag.APS, "warn {}", 123)
        org.mockito.kotlin.verify(settings, org.mockito.kotlin.times(4)).findByName(LTag.APS.tag)
    }

    @Test
    fun findByName() {
        assertThat(sut.findByName("APS").name).isEqualTo(LTag.APS.name)
        assertThat(sut.findByName("APS2").name).isEqualTo("NONEXISTENT")
    }

    @Test
    fun getLogElements() {
        assertThat(sut.logElements()).isNotEmpty()
    }

    @Test
    fun resetToDefaults() {
        val element = sut.findByName("APS")
        element.enabled = false
        sut.resetToDefaults()
        assertThat(element.enabled).isTrue()
    }
}
