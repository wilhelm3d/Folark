package org.arkikeskus.launcher.device

import com.google.common.truth.Truth.assertThat
import org.arkikeskus.launcher.model.ScreenType
import org.junit.Test

/**
 * The camera hole on both razr fold screens in all four rotations, from the values the phone
 * reported on 7 Dec 2026 (`dumpsys display`, Android 17):
 *
 * - cover 1080 × 2520 px: boundingRectTop (502, 0 – 578, 116); cutout path
 *   `m 506,70 a 34,34 … @left` → a circle at (540, 70), radius 34.
 * - inner 2232 × 2484 px: boundingRectTop (2080, 0 – 2232, 116), looser than the hole; cutout path
 *   `m -134,67 a 38,38 … @right` → a circle at (2136, 67), radius 38.
 */
class CutoutGeometryTest {

    private class Panel(val screen: ScreenType, val w: Int, val h: Int, val band: HoleRect, val hole: HoleRect)

    private val cover = Panel(
        ScreenType.OUTER, 1080, 2520,
        band = HoleRect(502f, 0f, 578f, 116f),
        hole = HoleRect(506f, 36f, 574f, 104f),
    )
    private val inner = Panel(
        ScreenType.INNER, 2232, 2484,
        band = HoleRect(2080f, 0f, 2232f, 116f),
        hole = HoleRect(2098f, 29f, 2174f, 105f),
    )

    private val rotations = listOf(ROTATION_0, ROTATION_90, ROTATION_180, ROTATION_270)

    /** Where the natural top edge lands in each rotation. */
    private val edgeOf = mapOf(
        ROTATION_0 to CutoutEdge.TOP,
        ROTATION_90 to CutoutEdge.LEFT,
        ROTATION_180 to CutoutEdge.BOTTOM,
        ROTATION_270 to CutoutEdge.RIGHT,
    )

    @Test
    fun `both screens in every rotation find the tight hole and match the profile`() {
        for (panel in listOf(cover, inner)) {
            for (r in rotations) {
                val band = rotate(panel.band, r, panel.w, panel.h)
                val path = rotate(panel.hole, r, panel.w, panel.h)
                val bands = when (edgeOf.getValue(r)) {
                    CutoutEdge.TOP -> CutoutBands(top = band)
                    CutoutEdge.LEFT -> CutoutBands(left = band)
                    CutoutEdge.RIGHT -> CutoutBands(right = band)
                    CutoutEdge.BOTTOM -> CutoutBands(bottom = band)
                }
                val hole = CutoutGeometry.pick(bands, path)
                val (w, h) = sizeIn(r, panel.w, panel.h)

                assertThat(hole).isNotNull()
                assertThat(hole!!.edge).isEqualTo(edgeOf.getValue(r))
                assertThat(hole.rect).isEqualTo(path)
                assertThat(hole.radius).isWithin(0.01f).of(panel.hole.width / 2f)
                assertThat(CutoutGeometry.check(hole, panel.screen, w, h, r)).isEqualTo(HoleCheck.Matches)
            }
        }
    }

    @Test
    fun `the inner hole centre comes from the path, not the looser band`() {
        val hole = CutoutGeometry.pick(CutoutBands(top = inner.band), inner.hole)!!
        assertThat(hole.centerX).isEqualTo(2136f)
        assertThat(hole.centerY).isEqualTo(67f)
    }

    @Test
    fun `without a path the band is used`() {
        val hole = CutoutGeometry.pick(CutoutBands(top = cover.band), null)!!
        assertThat(hole.rect).isEqualTo(cover.band)
        assertThat(hole.edge).isEqualTo(CutoutEdge.TOP)
    }

    @Test
    fun `a path outside the band is ignored`() {
        val elsewhere = HoleRect(100f, 1000f, 160f, 1060f)
        val hole = CutoutGeometry.pick(CutoutBands(top = cover.band), elsewhere)!!
        assertThat(hole.rect).isEqualTo(cover.band)
    }

    @Test
    fun `no bands means no hole`() {
        assertThat(CutoutGeometry.pick(CutoutBands(), cover.hole)).isNull()
        assertThat(CutoutGeometry.check(null, ScreenType.OUTER, 1080, 2520, ROTATION_0)).isEqualTo(HoleCheck.NoHole)
    }

    @Test
    fun `the inner hole on the cover is a mismatch, and the cover hole on the inner screen too`() {
        val innerHoleOnCover = CameraHole(HoleRect(1000f, 30f, 1070f, 100f), CutoutEdge.TOP)
        assertThat(CutoutGeometry.check(innerHoleOnCover, ScreenType.OUTER, 1080, 2520, ROTATION_0))
            .isInstanceOf(HoleCheck.Mismatch::class.java)
        val centredOnInner = CameraHole(HoleRect(1082f, 30f, 1150f, 100f), CutoutEdge.TOP)
        assertThat(CutoutGeometry.check(centredOnInner, ScreenType.INNER, 2232, 2484, ROTATION_0))
            .isInstanceOf(HoleCheck.Mismatch::class.java)
    }

    @Test
    fun `a hole far from the top edge is a mismatch`() {
        val low = CameraHole(HoleRect(506f, 1200f, 574f, 1268f), CutoutEdge.TOP)
        assertThat(CutoutGeometry.check(low, ScreenType.OUTER, 1080, 2520, ROTATION_0))
            .isInstanceOf(HoleCheck.Mismatch::class.java)
    }

    @Test
    fun `natural and rotated coordinates turn back into each other`() {
        for (r in rotations) {
            val (x, y) = CutoutGeometry.fromNatural(2136f, 67f, r, 2232, 2484)
            val (nx, ny) = CutoutGeometry.toNatural(x, y, r, 2232, 2484)
            assertThat(nx).isEqualTo(2136f)
            assertThat(ny).isEqualTo(67f)
        }
    }

    /** A natural-orientation rectangle as it lies in rotation [r]. */
    private fun rotate(rect: HoleRect, r: Int, w: Int, h: Int): HoleRect {
        val (x1, y1) = CutoutGeometry.fromNatural(rect.left, rect.top, r, w, h)
        val (x2, y2) = CutoutGeometry.fromNatural(rect.right, rect.bottom, r, w, h)
        return HoleRect(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2))
    }

    /** The window size in rotation [r] of a [w] × [h] natural screen. */
    private fun sizeIn(r: Int, w: Int, h: Int): Pair<Int, Int> =
        if (r == ROTATION_90 || r == ROTATION_270) h to w else w to h

    private companion object {
        // Surface.ROTATION_* values, spelled out so the test reads without Android's classes.
        const val ROTATION_0 = 0
        const val ROTATION_90 = 1
        const val ROTATION_180 = 2
        const val ROTATION_270 = 3
    }
}
