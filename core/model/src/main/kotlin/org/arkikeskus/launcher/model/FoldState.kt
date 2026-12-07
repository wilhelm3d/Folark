package org.arkikeskus.launcher.model

enum class FoldState {
    CLOSED,      // Outer screen (no fold feature or not folded)
    OPENED,      // Inner screen, flat
    HALF_OPENED, // Inner screen, partially folded
    TENT,        // Outer screen, tent posture
    STAND,       // Inner or outer screen standing up
    LAPTOP;      // Inner screen, 90 degree laptop posture

    val screenType: ScreenType
        get() = when (this) {
            OPENED, HALF_OPENED, STAND, LAPTOP -> ScreenType.INNER
            CLOSED, TENT -> ScreenType.OUTER
        }
}
