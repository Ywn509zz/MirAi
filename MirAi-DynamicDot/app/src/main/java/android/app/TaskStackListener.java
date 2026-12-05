package android.app;

/** Stub de compilation : la vraie classe est celle du système (cachée du SDK public). */
public abstract class TaskStackListener {
    public TaskStackListener() { throw new RuntimeException("stub"); }
    public void onTaskMovedToFront(ActivityManager.RunningTaskInfo taskInfo) throws android.os.RemoteException { }
    public void onTaskStackChanged() throws android.os.RemoteException { }
}
