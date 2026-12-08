package org.arkikeskus.launcher.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The crash guard pauses Folark's split requests when System UI started right after one. The
 * module now says "ready" again until Folark hears it, so the guard judges by when System UI
 * started, not by when the message landed: a request sent while "ready" was still on its way went
 * to the System UI running now and must not count as its crash (that paused splits for no reason).
 */
class SplitThreeCrashGuardTest {
    private val minute = 60_000L
    private val upLong = 60 * minute

    @Test
    fun `a start a few seconds after a request is a crash`() {
        assertThat(SplitThree.crashedOnStart(startedAt = 100_000L, sinceBoot = upLong, lastRequestAt = 95_000L)).isTrue()
    }

    @Test
    fun `a request sent after the start is no crash`() {
        assertThat(SplitThree.crashedOnStart(startedAt = 100_000L, sinceBoot = upLong, lastRequestAt = 103_000L)).isFalse()
    }

    @Test
    fun `a start long after the last request is no crash`() {
        assertThat(SplitThree.crashedOnStart(startedAt = 100_000L, sinceBoot = upLong, lastRequestAt = 100_000L - minute)).isFalse()
        assertThat(SplitThree.crashedOnStart(startedAt = 100_000L, sinceBoot = upLong, lastRequestAt = 0L)).isFalse()
    }

    @Test
    fun `a start right after a boot is no crash`() {
        assertThat(SplitThree.crashedOnStart(startedAt = 100_000L, sinceBoot = minute, lastRequestAt = 95_000L)).isFalse()
    }
}
