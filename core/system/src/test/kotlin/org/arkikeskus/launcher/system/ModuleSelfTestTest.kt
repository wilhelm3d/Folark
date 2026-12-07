package org.arkikeskus.launcher.system

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The self-test report travels from System UI to Folark as plain text and is stored that way, so
 * what goes in must come out unchanged, and a report from another Folark version must still read.
 */
class ModuleSelfTestTest {
    @Test
    fun `a report survives encode and decode`() {
        val checks = listOf(
            HookCheck(HookFeature.UNLOCK_SYNC, hooked = 1, missing = emptyList()),
            HookCheck(HookFeature.DIVIDER_STOPS, hooked = 0, missing = listOf("DividerSnapAlgorithm.updateTargets")),
            HookCheck(HookFeature.SHADE_DOCK, hooked = 3, missing = listOf("FooterActionsKt.IconButton", "NotificationsQuickSettingsContainer")),
        )
        assertThat(ModuleSelfTest.decode(ModuleSelfTest.encode(checks))).isEqualTo(checks)
    }

    @Test
    fun `only features with something missing or nothing hooked are broken`() {
        val report = ModuleSelfTest(
            sdk = 37,
            atMs = 0L,
            checks = listOf(
                HookCheck(HookFeature.UNLOCK_SYNC, hooked = 1, missing = emptyList()),
                HookCheck(HookFeature.SPLIT_THREE, hooked = 2, missing = listOf("DividerSnapAlgorithm")),
                HookCheck(HookFeature.HEADS_UP_SIDE, hooked = 0, missing = emptyList()),
            ),
        )
        assertThat(report.broken.map { it.feature }).containsExactly(HookFeature.SPLIT_THREE, HookFeature.HEADS_UP_SIDE)
    }

    @Test
    fun `rows of unknown features and broken rows are skipped`() {
        val text = "unlock_sync|1|\nisland_host|2|\ngarbage\nshade_dock|x|A;B"
        assertThat(ModuleSelfTest.decode(text)).containsExactly(
            HookCheck(HookFeature.UNLOCK_SYNC, 1, emptyList()),
            HookCheck(HookFeature.SHADE_DOCK, 0, listOf("A", "B")),
        ).inOrder()
    }

    @Test
    fun `split still counts while another module feature is off`() {
        val access = SystemAccess(
            rows = listOf(
                BackendStatus(Backend.HOOK, BackendState.PARTLY),
                BackendStatus(Backend.ROOT, BackendState.MISSING),
                BackendStatus(Backend.DUMP, BackendState.MISSING),
                BackendStatus(Backend.ACCESSIBILITY, BackendState.READY),
            ),
            selfTest = ModuleSelfTest(37, 0L, listOf(HookCheck(HookFeature.DIVIDER_STOPS, 0, listOf("X")))),
        )
        assertThat(access.canSplit).isTrue()
        assertThat(access.copy(selfTest = ModuleSelfTest(37, 0L, listOf(HookCheck(HookFeature.SPLIT_THREE, 0, listOf("X"))))).canSplit).isFalse()
    }
}
