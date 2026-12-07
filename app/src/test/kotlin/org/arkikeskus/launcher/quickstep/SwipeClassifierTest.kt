package org.arkikeskus.launcher.quickstep

import com.google.common.truth.Truth.assertThat
import org.arkikeskus.launcher.quickstep.SwipeClassifier.Result
import org.junit.Test

class SwipeClassifierTest {

    private val screen = 2000f
    private fun classifier() = SwipeClassifier(
        SwipeClassifier.Config(
            bottomZonePx = 50f, pilferPx = 20f, homePx = 100f, flingPxPerSec = 1000f,
            holdPx = 200f, holdMs = 180, holdStillPx = 8f,
        ),
    )

    @Test
    fun `a touch above the bottom strip is left alone`() {
        val c = classifier()
        c.down(500f, 1800f, 0, screen, allowed = true)
        assertThat(c.move(500f, 1500f, 50)).isEqualTo(Result.NONE)
        assertThat(c.up(500f, 1400f, 100)).isEqualTo(Result.NONE)
    }

    @Test
    fun `nothing happens while the system has gestures off`() {
        val c = classifier()
        c.down(500f, 1990f, 0, screen, allowed = false)
        assertThat(c.move(500f, 1700f, 50)).isEqualTo(Result.NONE)
        assertThat(c.up(500f, 1600f, 100)).isEqualTo(Result.NONE)
    }

    @Test
    fun `a swipe up takes the touch and goes home`() {
        val c = classifier()
        c.down(500f, 1990f, 0, screen, allowed = true)
        assertThat(c.move(500f, 1960f, 16)).isEqualTo(Result.PILFER)
        c.move(500f, 1880f, 32)
        assertThat(c.up(500f, 1850f, 48)).isEqualTo(Result.HOME)
    }

    @Test
    fun `a short fast flick also goes home`() {
        val c = classifier()
        c.down(500f, 1990f, 0, screen, allowed = true)
        assertThat(c.move(500f, 1960f, 10)).isEqualTo(Result.PILFER)
        // 50 px in 20 ms = 2500 px/s, under homePx but over the fling speed.
        assertThat(c.up(500f, 1940f, 20)).isEqualTo(Result.HOME)
    }

    @Test
    fun `a small slow nudge brings the app back`() {
        val c = classifier()
        c.down(500f, 1990f, 0, screen, allowed = true)
        c.move(500f, 1965f, 100)
        assertThat(c.up(500f, 1960f, 400)).isEqualTo(Result.CANCEL)
    }

    @Test
    fun `a nudge under the pilfer distance is left to the app`() {
        val c = classifier()
        c.down(500f, 1990f, 0, screen, allowed = true)
        c.move(500f, 1980f, 100)
        assertThat(c.up(500f, 1978f, 400)).isEqualTo(Result.NONE)
    }

    @Test
    fun `swipe up and hold opens Recents once, and the lift does nothing more`() {
        val c = classifier()
        c.down(500f, 1990f, 0, screen, allowed = true)
        c.move(500f, 1960f, 16)
        c.move(500f, 1700f, 100)
        assertThat(c.move(500f, 1702f, 200)).isEqualTo(Result.NONE)
        // Held still from t=100: done at 280 even with no further moves.
        assertThat(c.checkHold(279)).isEqualTo(Result.NONE)
        assertThat(c.checkHold(281)).isEqualTo(Result.RECENTS)
        assertThat(c.checkHold(400)).isEqualTo(Result.NONE)
        assertThat(c.up(500f, 1700f, 500)).isEqualTo(Result.NONE)
    }

    @Test
    fun `holding low (under holdPx) is not Recents but still home on lift`() {
        val c = classifier()
        c.down(500f, 1990f, 0, screen, allowed = true)
        c.move(500f, 1960f, 16)
        c.move(500f, 1880f, 50)
        assertThat(c.checkHold(400)).isEqualTo(Result.NONE)
        assertThat(c.up(500f, 1880f, 420)).isEqualTo(Result.HOME)
    }

    @Test
    fun `sideways along the bottom is left to the app`() {
        val c = classifier()
        c.down(500f, 1990f, 0, screen, allowed = true)
        assertThat(c.move(560f, 1985f, 20)).isEqualTo(Result.NONE)
        assertThat(c.isTracking).isFalse()
        assertThat(c.up(800f, 1985f, 80)).isEqualTo(Result.NONE)
    }

    @Test
    fun `going up then back down to the edge brings the app back`() {
        val c = classifier()
        c.down(500f, 1990f, 0, screen, allowed = true)
        c.move(500f, 1900f, 30)
        c.move(500f, 1985f, 120)
        assertThat(c.up(500f, 1990f, 140)).isEqualTo(Result.CANCEL)
    }

    @Test
    fun `a cancelled touch brings the app back only once it was taken`() {
        val c = classifier()
        c.down(500f, 1990f, 0, screen, allowed = true)
        assertThat(c.cancel()).isEqualTo(Result.NONE)
        c.down(500f, 1990f, 0, screen, allowed = true)
        c.move(500f, 1950f, 16)
        assertThat(c.isPilfered).isTrue()
        assertThat(c.distanceUp).isEqualTo(40f)
        assertThat(c.cancel()).isEqualTo(Result.CANCEL)
    }

    @Test
    fun `gestures are allowed in normal state`() {
        assertThat(SwipeGestures.isAllowed(0L)).isTrue()
    }

    @Test
    fun `gestures are allowed in fullscreen app when NAV_BAR_HIDDEN is set`() {
        // Fullscreen apps (YouTube, games) set NAV_BAR_HIDDEN (2L) without ALLOW_IGNORING_BAR_VISIBILITY
        assertThat(SwipeGestures.isAllowed(SwipeGestures.NAV_BAR_HIDDEN)).isTrue()
    }

    @Test
    fun `gestures are blocked when blocking flags are set`() {
        assertThat(SwipeGestures.isAllowed(SwipeGestures.SCREEN_PINNING)).isFalse()
        assertThat(SwipeGestures.isAllowed(SwipeGestures.NOTIFICATION_PANEL_EXPANDED)).isFalse()
        assertThat(SwipeGestures.isAllowed(SwipeGestures.BOUNCER_SHOWING)).isFalse()
        assertThat(SwipeGestures.isAllowed(SwipeGestures.HOME_DISABLED)).isFalse()
        assertThat(SwipeGestures.isAllowed(SwipeGestures.QUICK_SETTINGS_EXPANDED)).isFalse()
        assertThat(SwipeGestures.isAllowed(SwipeGestures.DEVICE_DOZING)).isFalse()
        assertThat(SwipeGestures.isAllowed(SwipeGestures.NAVIGATION_BAR_DISABLED)).isFalse()
    }

    @Test
    fun `gestures on lock screen respect keyguard occlusion`() {
        // Normal lock screen: blocked
        assertThat(SwipeGestures.isAllowed(SwipeGestures.KEYGUARD_SHOWING)).isFalse()
        // App showing over lock screen (occluded): allowed
        assertThat(SwipeGestures.isAllowed(SwipeGestures.KEYGUARD_SHOWING or SwipeGestures.KEYGUARD_OCCLUDED)).isTrue()
    }
}
