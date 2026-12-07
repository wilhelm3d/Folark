package org.arkikeskus.launcher.quickstep

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.arkikeskus.launcher.model.GestureBackAnim
import org.arkikeskus.launcher.model.GestureHomeAnim
import org.arkikeskus.launcher.model.GestureRecentsAnim
import org.junit.Test

class GestureMotionTest {

    private val w = 1000f
    private val h = 2000f
    private val dragged = GestureMotion.drag(GestureHomeAnim.SHRINK, 0.6f, 40f, 500f, h)

    /** Gone: see-through, cut away entirely, or off the screen. */
    private fun Pose.gone(): Boolean =
        alpha <= 0.01f || cropTop + cropBottom >= 0.99f || ty <= -h * 0.99f || kotlin.math.abs(tx) >= w

    @Test
    fun `every home style ends with the window gone`() {
        for (style in GestureHomeAnim.entries) {
            val from = GestureMotion.drag(style, 0.6f, 40f, 500f, h)
            val end = GestureMotion.home(style, from, 1f, w, h, side = 40f)
            assertWithMessage(style.name).that(end.gone()).isTrue()
        }
    }

    @Test
    fun `every home style starts where the finger left the window`() {
        for (style in GestureHomeAnim.entries) {
            val from = GestureMotion.drag(style, 0.6f, 40f, 500f, h)
            assertWithMessage(style.name).that(GestureMotion.home(style, from, 0f, w, h, 1f)).isEqualTo(from.clamped())
        }
    }

    @Test
    fun `every Recents style ends with the window out of the way`() {
        for (style in GestureRecentsAnim.entries) {
            assertWithMessage(style.name).that(GestureMotion.recents(style, dragged, 1f, w, h).gone()).isTrue()
        }
    }

    @Test
    fun `every back style ends with the app whole again`() {
        for (style in GestureBackAnim.entries) {
            assertWithMessage(style.name).that(GestureMotion.back(style, dragged, 1f, h)).isEqualTo(Pose.FULL)
        }
    }

    @Test
    fun `window styles shrink under the finger, full-screen ones keep the size`() {
        val card = GestureMotion.drag(GestureHomeAnim.SHRINK, 1f, 0f, 1000f, h)
        assertThat(card.scaleX).isWithin(0.001f).of(GestureMotion.MIN_DRAG_SCALE)
        // The bottom edge stays under the finger: centre + half the height = screen bottom - dy.
        assertThat(h / 2f + card.ty + h * card.scaleY / 2f).isWithin(0.5f).of(h - 1000f)

        val slide = GestureMotion.drag(GestureHomeAnim.FULL_SLIDE, 1f, 0f, 1000f, h)
        assertThat(slide.scaleX).isEqualTo(1f)
        assertThat(slide.ty).isEqualTo(-1000f)

        val wipe = GestureMotion.drag(GestureHomeAnim.FULL_WIPE, 0.5f, 0f, 500f, h)
        assertThat(wipe.cropBottom).isWithin(0.001f).of(0.25f)
    }

    @Test
    fun `at the edge the window is untouched`() {
        for (style in GestureHomeAnim.entries) {
            assertWithMessage(style.name).that(GestureMotion.drag(style, 0f, 0f, 0f, h)).isEqualTo(Pose.FULL)
        }
    }

    @Test
    fun `faster speed means shorter, instant is no time at all`() {
        assertThat(GestureMotion.durationMs(GestureHomeAnim.SHRINK, 2f)).isLessThan(GestureMotion.durationMs(GestureHomeAnim.SHRINK, 1f))
        assertThat(GestureMotion.durationMs(GestureBackAnim.INSTANT, 1f)).isEqualTo(0L)
    }

    @Test
    fun `the easings start at 0 and end at 1`() {
        for (f in listOf(GestureMotion::easeOut, GestureMotion::easeIn, GestureMotion::easeInOut, GestureMotion::backOut, GestureMotion::bounceOut)) {
            assertThat(f(0f)).isWithin(0.001f).of(0f)
            assertThat(f(1f)).isWithin(0.001f).of(1f)
        }
        assertThat(GestureMotion.spring(0f)).isWithin(0.001f).of(0f)
        assertThat(GestureMotion.spring(1f)).isEqualTo(1f)
    }
}
