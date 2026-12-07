package org.arkikeskus.launcher.xposed

import com.google.common.truth.Truth.assertThat
import org.arkikeskus.launcher.system.HookCheck
import org.arkikeskus.launcher.system.HookFeature
import org.junit.Test

/**
 * On the razr, System UI loads the module a second time a moment later in another class loader
 * where nothing is found. The self-test must keep the pass that really hooked System UI.
 */
class HookSelfTestTest {
    @Test
    fun `an empty second pass does not hide the real one`() {
        val real = HookCheck(HookFeature.HEADS_UP_SIDE, hooked = 3, missing = emptyList())
        HookSelfTest.record(real)
        HookSelfTest.record(HookCheck(HookFeature.HEADS_UP_SIDE, hooked = 0, missing = listOf("HeadsUpManagerImpl")))
        assertThat(HookSelfTest.recorded(HookFeature.HEADS_UP_SIDE)).isEqualTo(real)
    }

    @Test
    fun `a later pass that hooked something replaces an empty one`() {
        HookSelfTest.record(HookCheck(HookFeature.SHADE_DOCK, hooked = 0, missing = listOf("FooterActionsKt")))
        val later = HookCheck(HookFeature.SHADE_DOCK, hooked = 5, missing = emptyList())
        HookSelfTest.record(later)
        assertThat(HookSelfTest.recorded(HookFeature.SHADE_DOCK)).isEqualTo(later)
    }
}
