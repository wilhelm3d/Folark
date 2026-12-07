package org.arkikeskus.launcher.system

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** System UI's flag Long read into [SystemUiState], and the [SystemResult] short forms. */
class SystemUiStateTest {

    @Test
    fun `no flags - nothing of System UI on top`() {
        val s = SystemUiState.fromFlags(0L)
        assertThat(s.systemUiOnTop).isFalse()
        assertThat(s.lockScreenVisible).isFalse()
        assertThat(s.source).isEqualTo(SystemUiSource.QUICKSTEP)
    }

    @Test
    fun `lock screen shows unless an app is over it`() {
        val locked = SystemUiState.fromFlags(SystemUiFlags.KEYGUARD_SHOWING)
        assertThat(locked.lockScreenVisible).isTrue()
        assertThat(locked.systemUiOnTop).isTrue()

        val occluded = SystemUiState.fromFlags(SystemUiFlags.KEYGUARD_SHOWING or SystemUiFlags.KEYGUARD_OCCLUDED)
        assertThat(occluded.lockScreenVisible).isFalse()
        assertThat(occluded.systemUiOnTop).isFalse()
    }

    @Test
    fun `shade, quick settings and bouncer are System UI on top`() {
        listOf(
            SystemUiFlags.NOTIFICATION_PANEL_EXPANDED,
            SystemUiFlags.QUICK_SETTINGS_EXPANDED,
            SystemUiFlags.BOUNCER_SHOWING,
        ).forEach { assertThat(SystemUiState.fromFlags(it).systemUiOnTop).isTrue() }
    }

    @Test
    fun `immersive, dozing and pinning are read but are not System UI on top`() {
        val s = SystemUiState.fromFlags(SystemUiFlags.NAV_BAR_HIDDEN or SystemUiFlags.DEVICE_DOZING or SystemUiFlags.SCREEN_PINNING)
        assertThat(s.immersive).isTrue()
        assertThat(s.dozing).isTrue()
        assertThat(s.screenPinning).isTrue()
        assertThat(s.systemUiOnTop).isFalse()
    }

    @Test
    fun `results - ok, value and via`() {
        val done: SystemResult<Int> = SystemResult.Done(3, Backend.ROOT)
        assertThat(done.ok).isTrue()
        assertThat(done.value).isEqualTo(3)
        assertThat(done.via).isEqualTo(Backend.ROOT)

        val refused: SystemResult<Int> = SystemResult.Refused(Backend.DUMP, "no")
        assertThat(refused.ok).isFalse()
        assertThat(refused.value).isNull()
        assertThat(refused.via).isEqualTo(Backend.DUMP)

        val missing: SystemResult<Int> = SystemResult.Unavailable("nothing")
        assertThat(missing.via).isNull()
        assertThat(SystemResult.TimedOut(Backend.HOOK).via).isEqualTo(Backend.HOOK)
    }

    @Test
    fun `back-end answers become results`() {
        assertThat(true.asResult(Backend.DUMP)).isEqualTo(SystemResult.Done(Unit, Backend.DUMP))
        assertThat(false.asResult(Backend.DUMP, "why")).isEqualTo(SystemResult.Refused(Backend.DUMP, "why"))
        assertThat((null as String?).asResult(Backend.ROOT)).isInstanceOf(SystemResult.Refused::class.java)
        assertThat(rootIf(true)).isEqualTo(Backend.ROOT)
        assertThat(rootIf(false)).isNull()
    }
}
