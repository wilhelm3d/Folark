package android.view;

/**
 * Compile-time stand-in for Android's hidden {@code android.view.InputChannel}. Never packaged
 * (app/libs/hidden-api-stub.jar is compileOnly): the real class comes from the boot class path.
 */
public final class InputChannel {
    private InputChannel() {
        throw new RuntimeException("Stub!");
    }
}
