package org.arkikeskus.launcher.quickstep

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Parcel
import android.os.Parcelable
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceControl
import org.arkikeskus.launcher.model.catching

/**
 * One swipe up from an app, done the way the system launcher does it: Android's window manager
 * (WM Shell) is asked to start a "recents transition" towards Folark's home screen, hands over the
 * app's window as a surface ([SurfaceControl]), and Folark moves and shrinks it with the finger.
 * At the end Folark says where it went: home (or Recents over home), or back into the app.
 *
 * Talks to WM Shell's hidden interfaces by hand, with this phone's transaction numbers (read from
 * Motorola's Launcher3QuickStep on Android 17). Everything runs on [handler]'s thread; binder
 * calls from the shell are handed over to it.
 *
 * If the shell never answers (or there is no app window to move), [end] still carries out the
 * plain action through [fallback], as Phase 1 did.
 */
internal class RecentsTransition(
    private val context: Context,
    private val recentTasks: IBinder,
    private val handler: Handler,
    private val fallback: Fallback,
) {
    interface Fallback {
        fun home()
        fun recents()
    }

    enum class End { HOME, RECENTS, BACK_TO_APP }

    private class Target(val leash: SurfaceControl, val bounds: Rect)

    private var controller: IBinder? = null
    private var app: Target? = null
    private val others = mutableListOf<SurfaceControl>()

    /**
     * One transaction for the whole gesture. The frame loop runs at ~125 Hz, and a fresh
     * [SurfaceControl.Transaction] per frame is a native object (and a finaliser) per frame in the
     * middle of the one animation that must not stutter.
     */
    private var transaction: SurfaceControl.Transaction? = null

    private fun txn(): SurfaceControl.Transaction =
        transaction ?: SurfaceControl.Transaction().also { transaction = it }

    /** The end that was asked for, so a late shell answer reports the same one. */
    private var lastEnd: End? = null

    /** Set once [end] was asked for; carried out as soon as the shell has answered. */
    private var pendingEnd: End? = null
    private var finished = false
    private var startedAt = 0L

    /** The chosen gesture animations, fixed for this one gesture. */
    private val look = GestureLook.current

    /** The last finger state applied ([drag]), where the end animation starts from. */
    private var pose = Pose.FULL
    private var side = 0f
    /** The furthest the finger has come up in this gesture (progress, pixels). */
    private var peakProgress = 0f
    private var peakUp = 0f
    private val matrix = android.graphics.Matrix()
    private val matrixValues = FloatArray(9)
    private val crop = Rect()

    // The PendingIntent flags are this phone's launcher's own bit combination (see PENDING_FLAGS):
    // lint cannot check them against the public constants, which is the point.
    @android.annotation.SuppressLint("WrongConstant")
    fun start() {
        startedAt = SystemClock.uptimeMillis()
        val home = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .setPackage(context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val options = ActivityOptions.makeBasic()
        catching { ActivityOptions::class.java.getMethod("setTransientLaunch").invoke(options) }
            .onFailure { Log.w(TAG, "no transient launch", it) }
        // API 34+ lets the creator choose how the launch it starts may bring an activity up;
        // below it the option does not exist and the launch is as it was.
        val creatorOptions = ActivityOptions.makeBasic()
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            creatorOptions.setPendingIntentCreatorBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
            )
        }
        val pending = PendingIntent.getActivity(
            context, 0, Intent().setPackage(context.packageName),
            PENDING_FLAGS,
            creatorOptions.toBundle(),
        )
        val appThread = catching {
            val thread = Class.forName("android.app.ActivityThread").getMethod("currentActivityThread").invoke(null)
            val app = thread.javaClass.getMethod("getApplicationThread").invoke(thread)
            app.javaClass.getMethod("asBinder").invoke(app) as IBinder
        }.getOrNull()
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken(RECENT_TASKS)
            data.writeTypedObject(pending, 0)
            data.writeTypedObject(home, 0)
            data.writeTypedObject(options.toBundle(), 0)
            data.writeInt(0) // no WindowContainerTransaction
            data.writeStrongBinder(appThread)
            data.writeStrongBinder(runner)
            recentTasks.transact(START_RECENTS_TRANSITION, data, null, IBinder.FLAG_ONEWAY)
        } catch (e: Exception) {
            disableLiveMode("start", e)
            Log.w(TAG, "can't start the recents transition", e)
            finished = true
        } finally {
            data.recycle()
        }
        // The shell normally answers within a frame or two; if not, don't leave the gesture hanging.
        handler.postDelayed(noAnswer, NO_ANSWER_MS)
    }

    /**
     * The finger moved: [progress] 0 (at the edge) .. 1 (half the screen up), [dx] sideways and
     * [dy] up from where it started, in pixels.
     */
    fun drag(progress: Float, dx: Float, dy: Float) {
        val target = app ?: return
        if (finished || pendingEnd != null) return
        // Window styles shrink it under the finger; full-screen home styles keep it full size.
        // On the way back down the window gives back only half of what the finger does, so it is
        // still clearly small when let go and the chosen back animation (spring, bounce...) shows.
        peakProgress = maxOf(peakProgress, progress)
        peakUp = maxOf(peakUp, dy)
        val p = peakProgress - (peakProgress - progress) * RETURN_FOLLOW
        val up = peakUp - (peakUp - dy) * RETURN_FOLLOW
        pose = GestureMotion.drag(look.home, p, dx, up, target.bounds.height().toFloat())
        side = dx
        apply(target, pose)
    }

    /** The gesture is over: animate there, then tell the shell. */
    fun end(how: End) {
        if (finished) {
            runFallback(how)
            return
        }
        lastEnd = how
        pendingEnd = how
        if (controller != null) finishTo(how)
    }

    // --- The shell's answers (via [runner]) ---

    private fun onAnimationStart(controller: IBinder?, apps: Array<Any?>?, homeLeashes: List<SurfaceControl> = emptyList()) {
        handler.removeCallbacks(noAnswer)
        if (finished) {
            homeLeashes.forEach { catching { it.release() } }
            // Too late (the fallback already ran): give the shell the same answer the fallback gave.
            controller?.let { finishCall(it, toHome = lastEnd != End.BACK_TO_APP) }
            return
        }
        others += homeLeashes
        this.controller = controller
        val t = txn()
        for (target in apps.orEmpty()) {
            target ?: continue
            val leash = field<SurfaceControl>(target, "leash") ?: continue
            val mode = field<Int>(target, "mode")
            val bounds = field<Rect>(target, "screenSpaceBounds") ?: Rect()
            if (mode == MODE_CLOSING && app == null) {
                app = Target(leash, Rect(bounds))
            } else {
                // Home and anything else opening behind: visible from the start.
                others += leash
                t.setVisibility(leash, true)
                t.setAlpha(leash, 1f)
            }
        }
        // Folark's home screen opens behind the app at alpha 0 (the shell leaves showing it to the
        // Recents owner): shown at once, so home is drawn while the window moves, not only at the end.
        for (leash in homeLeashes) {
            t.setVisibility(leash, true)
            t.setAlpha(leash, 1f)
        }
        t.apply()
        Log.i(TAG, "transition started (${apps?.size ?: 0} targets, app ${app != null}, home ${homeLeashes.size})")
        pendingEnd?.let { finishTo(it) }
    }

    private fun onAnimationCanceled() {
        handler.removeCallbacks(noAnswer)
        Log.i(TAG, "transition canceled by the shell")
        val how = pendingEnd
        finished = true
        release()
        how?.let { runFallback(it) }
    }

    private val noAnswer = Runnable {
        if (controller == null && !finished) {
            Log.w(TAG, "the shell didn't answer; plain action instead")
            finished = true
            pendingEnd?.let { runFallback(it) }
        }
    }

    // --- Ending ---

    private fun finishTo(how: End) {
        val target = app
        val controller = controller ?: return
        if (target == null) {
            // Nothing to move (e.g. started on Folark's home screen): end it and do the action.
            finishCall(controller, toHome = how != End.BACK_TO_APP)
            finished = true
            release()
            if (how == End.RECENTS) fallback.recents()
            return
        }
        val toHome = how != End.BACK_TO_APP
        val from = pose
        val dir = side
        val w = target.bounds.width().toFloat()
        val h = target.bounds.height().toFloat()
        // The chosen animation (Settings ▸ Recents ▸ Animations), at the Recents animation speed.
        val duration = when (how) {
            End.HOME -> GestureMotion.durationMs(look.home, look.speed)
            End.RECENTS -> GestureMotion.durationMs(look.recents, look.speed)
            End.BACK_TO_APP -> GestureMotion.durationMs(look.back, look.speed)
        }
        val begin = SystemClock.uptimeMillis()
        val frame = object : Runnable {
            override fun run() {
                val f = if (duration <= 0L) 1f else ((SystemClock.uptimeMillis() - begin).toFloat() / duration).coerceIn(0f, 1f)
                val next = when (how) {
                    End.HOME -> GestureMotion.home(look.home, from, f, w, h, dir)
                    End.RECENTS -> GestureMotion.recents(look.recents, from, f, w, h)
                    End.BACK_TO_APP -> GestureMotion.back(look.back, from, f, h)
                }
                apply(target, next)
                // Recents starts while the window is still on its way, so it is already coming
                // in when the gesture ends (started only at the end, the home screen showed in
                // between for a moment).
                if (how == End.RECENTS && f >= RECENTS_LAUNCH_AT) launchRecents()
                if (f < 1f) {
                    handler.postDelayed(this, FRAME_MS)
                } else {
                    // Gone for good before the shell takes the window back: a style that ends
                    // with it only cut away or moved off would otherwise flash up full size.
                    if (toHome) apply(target, next.copy(alpha = 0f))
                    finishCall(controller, toHome)
                    finished = true
                    release()
                    if (how == End.RECENTS) launchRecents()
                }
            }
        }
        handler.post(frame)
    }

    private fun finishCall(controller: IBinder, toHome: Boolean) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(CONTROLLER)
            data.writeBoolean(toHome)
            data.writeBoolean(toHome) // send the app its "user left" hint when it goes away
            data.writeStrongBinder(null)
            controller.transact(FINISH, data, reply, 0)
            reply.readException()
        } catch (e: Exception) {
            disableLiveMode("finish", e)
            Log.w(TAG, "finish failed", e)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /** Opens Folark Recents once for this gesture. */
    private var recentsLaunched = false

    private fun launchRecents() {
        if (recentsLaunched) return
        recentsLaunched = true
        fallback.recents()
    }

    private fun runFallback(how: End) {
        lastEnd = how
        when (how) {
            End.HOME -> fallback.home()
            End.RECENTS -> launchRecents()
            End.BACK_TO_APP -> Unit
        }
    }

    private fun release() {
        catching { app?.leash?.release() }
        others.forEach { catching { it.release() } }
        others.clear()
        app = null
        controller = null
        catching { transaction?.close() }
        transaction = null
    }

    /** Puts [p] on the app's window: scaled and turned around its middle, moved, faded, cut. */
    private fun apply(target: Target, p: Pose) {
        catching {
            val t = txn()
            // The shell's own start transaction (opening home at alpha 0) may land after ours:
            // home is shown again with every frame, so it never stays hidden behind the window.
            for (leash in others) {
                t.setVisibility(leash, true)
                t.setAlpha(leash, 1f)
            }
            val w = target.bounds.width().toFloat()
            val h = target.bounds.height().toFloat()
            val cx = target.bounds.left + w / 2f + p.tx
            val cy = target.bounds.top + h / 2f + p.ty
            val setMatrix = setMatrix
            if (setMatrix != null) {
                matrix.setTranslate(-w / 2f, -h / 2f)
                matrix.postScale(p.scaleX, p.scaleY)
                matrix.postRotate(p.rotation)
                matrix.postTranslate(cx, cy)
                setMatrix(t, target.leash, matrix, matrixValues)
            } else if (android.os.Build.VERSION.SDK_INT >= 33) {
                // No turning without the matrix call; scale and move still follow.
                t.setScale(target.leash, p.scaleX, p.scaleY)
                t.setPosition(target.leash, cx - w * p.scaleX / 2f, cy - h * p.scaleY / 2f)
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                crop.set(0, (p.cropTop * h).toInt(), w.toInt(), (h - p.cropBottom * h).toInt())
                t.setCrop(target.leash, crop)
            }
            t.setAlpha(target.leash, p.alpha)
            val shrink = 1f - minOf(p.scaleX, p.scaleY)
            setCornerRadius?.invoke(t, target.leash, CORNER_RADIUS_DP * context.resources.displayMetrics.density * (shrink * 2f).coerceIn(0f, 1f))
            t.apply()
        }
    }

    /** WM Shell calls this back (IRecentsAnimationRunner). */
    private val runner = object : Binder() {
        init {
            attachInterface(null, RUNNER)
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in FIRST_CALL_TRANSACTION..LAST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(RUNNER)
            when (code) {
                RUNNER_ON_ANIMATION_START -> {
                    val controller = data.readStrongBinder()
                    val apps = catching { data.createTypedArray(targetCreator) }.getOrNull()
                    // Then: wallpapers, home content insets, extras, and the transition itself, which
                    // holds the home task (not among the targets) that is opening behind the app.
                    val homeLeashes = catching {
                        data.createTypedArray(targetCreator)
                        data.readTypedObject(Rect.CREATOR)
                        data.readTypedObject(android.os.Bundle.CREATOR)
                        data.readTypedObject(transitionInfoCreator)?.let(::homeLeashes)
                    }.getOrNull().orEmpty()
                    handler.post { onAnimationStart(controller, apps, homeLeashes) }
                }
                RUNNER_ON_ANIMATION_CANCELED -> handler.post { onAnimationCanceled() }
                // RUNNER_ON_TASKS_APPEARED: a task opened during the gesture; not used yet.
                else -> Unit
            }
            if (flags and FLAG_ONEWAY == 0) reply?.writeNoException()
            return true
        }
    }

    companion object {
        const val TAG = "FolarkQS"
        const val RECENT_TASKS = "com.android.wm.shell.recents.IRecentTasks"
        const val CONTROLLER = "com.android.wm.shell.recents.IRecentsAnimationController"
        const val RUNNER = "com.android.wm.shell.recents.IRecentsAnimationRunner"

        // Transaction numbers on this phone (Motorola Launcher3QuickStep, Android 17).
        const val START_RECENTS_TRANSITION = 6
        const val FINISH = 2
        const val RUNNER_ON_ANIMATION_CANCELED = 2
        const val RUNNER_ON_ANIMATION_START = 3

        /** RemoteAnimationTarget.MODE_CLOSING: the app being swiped away. */
        const val MODE_CLOSING = 1

        /** As the system launcher makes its recents PendingIntent (mutable, allow implicit, fill-in). */
        const val PENDING_FLAGS = 0x03000008

        /**
         * False once the shell refused a call with `SecurityException` or `TransactionTooLargeException`:
         * either means this phone's interface (or its transaction numbers) no longer matches this code,
         * and every further gesture would pay for the same failure. The plain action still runs.
         */
        @Volatile var liveMode = true
            private set

        private fun disableLiveMode(where: String, e: Exception) {
            if (e is SecurityException || e is android.os.TransactionTooLargeException) {
                liveMode = false
                Log.w(TAG, "live move off for this process ($where)", e)
            }
        }

        const val NO_ANSWER_MS = 600L
        /** Share of the Recents end animation after which Folark Recents is started. */
        const val RECENTS_LAUNCH_AT = 0.5f
        const val FRAME_MS = 8L
        /** Share of the finger's way back down that the window follows (see [drag]). */
        const val RETURN_FOLLOW = 0.5f
        const val CORNER_RADIUS_DP = 24f

        @Suppress("UNCHECKED_CAST")
        val targetCreator: Parcelable.Creator<Any?> by lazy {
            Class.forName("android.view.RemoteAnimationTarget").getField("CREATOR").get(null) as Parcelable.Creator<Any?>
        }

        @Suppress("UNCHECKED_CAST")
        val transitionInfoCreator: Parcelable.Creator<Any?> by lazy {
            Class.forName("android.window.TransitionInfo").getField("CREATOR").get(null) as Parcelable.Creator<Any?>
        }

        /** WindowConfiguration.ACTIVITY_TYPE_HOME. */
        private const val ACTIVITY_TYPE_HOME = 2

        /** TransitionInfo modes of a window going away (TRANSIT_CLOSE, TRANSIT_TO_BACK). */
        private val CLOSING_MODES = setOf(2, 4)

        /** The leashes of the home task(s) opening in [info] (an android.window.TransitionInfo). */
        fun homeLeashes(info: Any): List<SurfaceControl> {
            val changes = catching { info.javaClass.getMethod("getChanges").invoke(info) as List<*> }.getOrNull().orEmpty()
            return changes.mapNotNull { change ->
                change ?: return@mapNotNull null
                catching {
                    val mode = change.javaClass.getMethod("getMode").invoke(change) as Int
                    val task = change.javaClass.getMethod("getTaskInfo").invoke(change) ?: return@catching null
                    val type = task.javaClass.getMethod("getActivityType").invoke(task) as Int
                    if (type != ACTIVITY_TYPE_HOME || mode in CLOSING_MODES) return@catching null
                    change.javaClass.getMethod("getLeash").invoke(change) as? SurfaceControl
                }.getOrNull()
            }
        }

        /** SurfaceControl.Transaction.setMatrix(SurfaceControl, Matrix, float[]) (hidden), if there. */
        val setMatrix: ((SurfaceControl.Transaction, SurfaceControl, android.graphics.Matrix, FloatArray) -> Unit)? by lazy {
            catching {
                val m = SurfaceControl.Transaction::class.java.getMethod(
                    "setMatrix", SurfaceControl::class.java, android.graphics.Matrix::class.java, FloatArray::class.java,
                )
                val f: (SurfaceControl.Transaction, SurfaceControl, android.graphics.Matrix, FloatArray) -> Unit =
                    { t, sc, matrix, values -> m.invoke(t, sc, matrix, values) }
                f
            }.onFailure { Log.w(TAG, "no setMatrix: windows won't turn", it) }.getOrNull()
        }

        /** SurfaceControl.Transaction.setCornerRadius (hidden), if there. */
        val setCornerRadius: ((SurfaceControl.Transaction, SurfaceControl, Float) -> Unit)? by lazy {
            catching {
                val m = SurfaceControl.Transaction::class.java.getMethod(
                    "setCornerRadius", SurfaceControl::class.java, Float::class.javaPrimitiveType,
                )
                val f: (SurfaceControl.Transaction, SurfaceControl, Float) -> Unit = { t, sc, r -> m.invoke(t, sc, r) }
                f
            }.getOrNull()
        }

        @Suppress("UNCHECKED_CAST")
        fun <T> field(target: Any, name: String): T? = catching { target.javaClass.getField(name).get(target) as T }.getOrNull()
    }
}
