package org.arkikeskus.launcher.system

import androidx.compose.runtime.Immutable

/**
 * The ways Folark can reach past an ordinary app's rights, best first. [SystemBridge] tries them in
 * this order for each call, skipping the ones that can't do that call or aren't there now, so a
 * feature works on whatever the phone has: the module, root, the one-time DUMP grant, or only the
 * accessibility service.
 */
enum class Backend {
    /** Folark's Vector (Xposed) module inside System UI: fastest, exact, can do what nothing else can. */
    HOOK,

    /** `su` (KernelSU / Magisk): shell commands as root. */
    ROOT,

    /** The DUMP permission (granted once over adb or by root): `dumpsys` in Folark's own process. */
    DUMP,

    /** Folark's accessibility service: global actions and gestures only. */
    ACCESSIBILITY,
}

/**
 * What a system call came to, typed so callers (and Settings ▸ System access) can tell "done" from
 * "nothing on this phone can do it" from "it was tried and said no" from "it didn't answer in time",
 * instead of one false for all four. [Done.via] says which back-end did it.
 */
@Immutable
sealed interface SystemResult<out T> {
    /** It was done; [value] is the answer (Unit for actions). */
    @Immutable
    data class Done<out T>(val value: T, val via: Backend) : SystemResult<T>

    /** No back-end that can do this is there now (no module, no root, no grant). */
    @Immutable
    data class Unavailable(val reason: String) : SystemResult<Nothing>

    /** [via] ran it and it said no (or printed an error). */
    @Immutable
    data class Refused(val via: Backend, val reason: String?) : SystemResult<Nothing>

    /** [via] didn't answer in time. */
    @Immutable
    data class TimedOut(val via: Backend) : SystemResult<Nothing>
}

/** True when it was done. The short form for callers that only need yes or no. */
val SystemResult<*>.ok: Boolean get() = this is SystemResult.Done

/** The answer when it was done, else null. */
val <T> SystemResult<T>.value: T? get() = (this as? SystemResult.Done<T>)?.value

/** Which back-end gave the answer (or was tried), null when none could. */
val SystemResult<*>.via: Backend?
    get() = when (this) {
        is SystemResult.Done -> via
        is SystemResult.Refused -> via
        is SystemResult.TimedOut -> via
        is SystemResult.Unavailable -> null
    }

/** A yes/no from a back-end as a result: false becomes [SystemResult.Refused]. */
internal fun Boolean.asResult(via: Backend, reason: String? = null): SystemResult<Unit> =
    if (this) SystemResult.Done(Unit, via) else SystemResult.Refused(via, reason)

/** A nullable answer from a back-end as a result: null becomes [SystemResult.Refused]. */
internal fun <T : Any> T?.asResult(via: Backend, reason: String? = null): SystemResult<T> =
    if (this != null) SystemResult.Done(this, via) else SystemResult.Refused(via, reason)

/**
 * The back-end a caller that still thinks in "root or not" asks for: root when [root], else
 * whatever the bridge finds best (DUMP first). For the split engine's routes and the diagnostics.
 */
fun rootIf(root: Boolean): Backend? = if (root) Backend.ROOT else null
