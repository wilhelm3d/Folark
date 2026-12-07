package org.arkikeskus.launcher.data

/**
 * Android's quick settings beside Folark's dock (Settings ▸ Quick settings buttons beside the dock):
 * while the shade is open on the inner screen, Folark's module in System UI moves the profile,
 * settings and power buttons to the dock's height, left of the dock, and draws one backdrop behind
 * both; the dock moves right to make room.
 *
 * The module asks Folark ([METHOD] on its provider) when the shade opens and closes; Folark's
 * taskbar answers through [onShade] (on the main thread): where its dock is, before it moves.
 */
object ShadeDock {
    const val METHOD = "shade_dock"
    const val EXTRA_OPEN = "open"
    const val EXTRA_FOOTER_WIDTH = "footer_w"
    const val EXTRA_GAP = "gap"
    /** The answer: left, top, right, bottom of the dock on screen (before it moves), then the screen's width. */
    const val EXTRA_DOCK = "dock"

    /**
     * Set by the taskbar while it runs. Given the shade's state, the buttons' width and the gap
     * between them and the dock: the dock's place (see [EXTRA_DOCK]), or null when the dock isn't
     * up on the inner screen or both don't fit side by side (then nothing moves).
     */
    @Volatile var onShade: ((open: Boolean, footerWidth: Int, gap: Int) -> IntArray?)? = null

    /** Where the buttons start, the same for both sides: the buttons, the gap and the dock, centred. */
    fun groupLeft(screenWidth: Int, footerWidth: Int, gap: Int, dockWidth: Int): Int =
        (screenWidth - (footerWidth + gap + dockWidth)) / 2
}
