package android.view;

import android.os.Looper;

/** Stub de compilation : la vraie classe est celle du système (cachée du SDK public). */
public abstract class InputEventReceiver {
    public InputEventReceiver(InputChannel inputChannel, Looper looper) { throw new RuntimeException("stub"); }
    public void onInputEvent(InputEvent event) { throw new RuntimeException("stub"); }
    public final void finishInputEvent(InputEvent event, boolean handled) { throw new RuntimeException("stub"); }
    public void dispose() { throw new RuntimeException("stub"); }
}
