package org.arkikeskus.launcher.system

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The island shows what System UI's privacy chip shows. These pin how System UI's type names map
 * to Folark's kinds (a wrong map would show a camera as a microphone) and how the list is tidied
 * (a use reported twice shows once, an ongoing one wins over one that just ended, and the order
 * doesn't jump when only System UI's time stamps change).
 */
class SystemUiPrivacyTest {
    @Test
    fun `system ui type names map to their kinds and unknown ones to nothing`() {
        assertThat(PrivacyKind.fromSystemUi("TYPE_CAMERA")).isEqualTo(PrivacyKind.CAMERA)
        assertThat(PrivacyKind.fromSystemUi("TYPE_MICROPHONE")).isEqualTo(PrivacyKind.MICROPHONE)
        assertThat(PrivacyKind.fromSystemUi("TYPE_LOCATION")).isEqualTo(PrivacyKind.LOCATION)
        assertThat(PrivacyKind.fromSystemUi("TYPE_MEDIA_PROJECTION")).isEqualTo(PrivacyKind.SCREEN_SHARE)
        assertThat(PrivacyKind.fromSystemUi("TYPE_SOMETHING_NEW")).isNull()
        assertThat(PrivacyKind.fromSystemUi(null)).isNull()
    }

    @Test
    fun `wire names are folark's own constants`() {
        PrivacyKind.entries.forEach { assertThat(PrivacyKind.of(it.name)).isEqualTo(it) }
        assertThat(PrivacyKind.of("TYPE_CAMERA")).isNull()
    }

    @Test
    fun `tidy drops repeats, keeps an ongoing use over an ended one and sorts by kind then app`() {
        val list = listOf(
            PrivacyUse(PrivacyKind.LOCATION, "maps", 10100, paused = false),
            PrivacyUse(PrivacyKind.CAMERA, "camera", 10200, paused = true),
            PrivacyUse(PrivacyKind.MICROPHONE, "camera", 10200, paused = false),
            PrivacyUse(PrivacyKind.CAMERA, "camera", 10200, paused = false),
            PrivacyUse(PrivacyKind.CAMERA, "camera", 10200, paused = true),
            PrivacyUse(PrivacyKind.CAMERA, "another", 10300, paused = false),
        )
        assertThat(list.tidy()).containsExactly(
            PrivacyUse(PrivacyKind.CAMERA, "another", 10300, paused = false),
            PrivacyUse(PrivacyKind.CAMERA, "camera", 10200, paused = false),
            PrivacyUse(PrivacyKind.MICROPHONE, "camera", 10200, paused = false),
            PrivacyUse(PrivacyKind.LOCATION, "maps", 10100, paused = false),
        ).inOrder()
    }

    @Test
    fun `the same app in another profile is its own use`() {
        val list = listOf(
            PrivacyUse(PrivacyKind.CAMERA, "camera", 1010200, paused = false),
            PrivacyUse(PrivacyKind.CAMERA, "camera", 10200, paused = false),
        )
        assertThat(list.tidy().map { it.uid }).containsExactly(10200, 1010200).inOrder()
        assertThat(emptyList<PrivacyUse>().tidy()).isEmpty()
    }
}
