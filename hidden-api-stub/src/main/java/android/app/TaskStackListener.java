package android.app;

/**
 * Compile-time stand-in for Android's hidden {@code android.app.TaskStackListener} (an
 * {@code ITaskStackListener.Stub} with empty callbacks). Never packaged (compileOnly): the real
 * class comes from the boot class path. Only the callbacks Folark overrides are declared.
 */
public abstract class TaskStackListener {
    public TaskStackListener() {
        throw new RuntimeException("Stub!");
    }

    public void onTaskStackChanged() throws android.os.RemoteException {
        throw new RuntimeException("Stub!");
    }

    public void onTaskRemoved(int taskId) throws android.os.RemoteException {
        throw new RuntimeException("Stub!");
    }
}
