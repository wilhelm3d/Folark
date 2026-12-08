package org.arkikeskus.launcher.xposed

import com.google.common.truth.Truth.assertThat
import org.arkikeskus.launcher.system.PrivacyKind
import org.arkikeskus.launcher.system.PrivacyUse
import org.junit.Test

/**
 * The privacy tap reads System UI's `PrivacyItem`s by field name (the module can't link against
 * System UI). These look-alikes carry the same field names and types as on the razr's System UI
 * (Android 17), so a slip in a name or a cast shows here, not as an empty island on the phone.
 */
class PrivacyTapTest {
    @Suppress("unused")
    private enum class FakeType { TYPE_CAMERA, TYPE_MICROPHONE, TYPE_LOCATION, TYPE_MEDIA_PROJECTION, TYPE_NEW }

    private class FakeApp(@JvmField val packageName: String?, @JvmField val uid: Int)

    private class FakeItem(
        @JvmField val privacyType: FakeType,
        @JvmField val application: FakeApp?,
        @JvmField val paused: Boolean,
        @JvmField val timeStampElapsed: Long = 0L,
    )

    @Test
    fun `reads kind, app, uid and paused`() {
        val use = PrivacyTap.read(FakeItem(FakeType.TYPE_CAMERA, FakeApp("org.example.camera", 10234), paused = true))
        assertThat(use).isEqualTo(PrivacyUse(PrivacyKind.CAMERA, "org.example.camera", 10234, paused = true))
        assertThat(PrivacyTap.read(FakeItem(FakeType.TYPE_MEDIA_PROJECTION, FakeApp("rec", 1), paused = false))?.kind)
            .isEqualTo(PrivacyKind.SCREEN_SHARE)
    }

    @Test
    fun `an unknown type or an item without an app is left out`() {
        assertThat(PrivacyTap.read(FakeItem(FakeType.TYPE_NEW, FakeApp("x", 1), paused = false))).isNull()
        assertThat(PrivacyTap.read(FakeItem(FakeType.TYPE_MICROPHONE, null, paused = false))).isNull()
        assertThat(PrivacyTap.read(FakeItem(FakeType.TYPE_MICROPHONE, FakeApp(null, 1), paused = false))).isNull()
        assertThat(PrivacyTap.read(Any())).isNull()
    }
}
