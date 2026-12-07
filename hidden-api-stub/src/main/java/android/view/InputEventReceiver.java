package android.view;

import android.os.Looper;

/**
 * Compile-time stand-in for Android's hidden {@code android.view.InputEventReceiver}, the part
 * Folark's gesture monitor (quickstep/SwipeGestures.kt) uses. Never packaged: the real class comes
 * from the boot class path, which Folark may use as a system app listed in the Magisk module's
 * hidden-api sysconfig.
 */
public abstract class InputEventReceiver {
    public InputEventReceiver(InputChannel inputChannel, Looper looper) {
        throw new RuntimeException("Stub!");
    }

    public void onInputEvent(InputEvent event) {
        throw new RuntimeException("Stub!");
    }

    public final void finishInputEvent(InputEvent event, boolean handled) {
        throw new RuntimeException("Stub!");
    }

    public void dispose() {
        throw new RuntimeException("Stub!");
    }
}
