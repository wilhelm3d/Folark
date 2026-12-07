package org.arkikeskus.launcher.model

/**
 * How the app's window moves for the system gestures while Folark is Android's Recents (swipe up
 * to go home, swipe up and hold for Recents, and a swipe that comes back down into the app).
 *
 * Each gesture has seven window styles and three full-screen ones (FULL_*): the window stays
 * full size and is pushed off the top, faded out over the whole screen, or wiped away from an edge.
 * When home uses a full-screen style, the window also stays full size while the finger moves.
 */
enum class GestureHomeAnim(override val stored: String) : StoredChoice {
    /** The window shrinks into the middle and fades (Android's look). */
    SHRINK("shrink"),

    /** Flies off the top, getting smaller. */
    FLY_UP("fly_up"),

    /** Grows a little while it dissolves, like walking through it. */
    DISSOLVE("dissolve"),

    /** Tossed away up and to the side, turning. */
    TOSS("toss"),

    /** Closes like a curtain, top and bottom meeting in the middle. */
    CURTAIN("curtain"),

    /** Slides off to the side the finger went. */
    SLIDE("slide"),

    /** Spins away into a point. */
    SPIRAL("spiral"),

    FULL_SLIDE("full_slide"),
    FULL_FADE("full_fade"),
    FULL_WIPE("full_wipe"),
    ;

    val fullScreen: Boolean get() = this == FULL_SLIDE || this == FULL_FADE || this == FULL_WIPE
}

/** Swipe up and hold: how the window turns into Recents. */
enum class GestureRecentsAnim(override val stored: String) : StoredChoice {
    /** Settles as a card in the middle, then makes way. */
    CARD("card"),

    /** Leans back a little as it settles. */
    TILT("tilt"),

    /** Swings round like a card being fanned out. */
    SWING("swing"),

    /** Glides to the side, as if into its place in the row. */
    GLIDE("glide"),

    /** A small heartbeat as it settles. */
    PULSE("pulse"),

    /** Squeezed flat and wide. */
    SQUEEZE("squeeze"),

    /** Sinks to the bottom. */
    SINK("sink"),

    FULL_SLIDE("full_slide"),
    FULL_FADE("full_fade"),
    FULL_WIPE("full_wipe"),
}

/** A swipe that comes back down: how the app returns. */
enum class GestureBackAnim(override val stored: String) : StoredChoice {
    /** Springs back with a little wobble. */
    SPRING("spring"),

    /** Glides back smoothly. */
    SMOOTH("smooth"),

    /** Shoots a bit past full size, then settles. */
    OVERSHOOT("overshoot"),

    /** Bounces in like a dropped ball. */
    BOUNCE("bounce"),

    /** Fades back in at full size. */
    FADE("fade"),

    /** Grows past full size and pops back. */
    POP("pop"),

    /** Straight back, no animation. */
    INSTANT("instant"),

    FULL_SLIDE("full_slide"),
    FULL_FADE("full_fade"),
    FULL_WIPE("full_wipe"),
}
