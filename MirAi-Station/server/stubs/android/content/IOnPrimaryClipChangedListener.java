package android.content;

/**
 * Stub de compilation uniquement (classe cachée du framework).
 * N'est pas mis dans le .jar : à l'exécution, c'est la vraie classe d'Android qui sert.
 */
public interface IOnPrimaryClipChangedListener extends android.os.IInterface {
    void dispatchPrimaryClipChanged() throws android.os.RemoteException;

    abstract class Stub extends android.os.Binder implements IOnPrimaryClipChangedListener {
        public Stub() {}
        @Override public android.os.IBinder asBinder() { return this; }
    }
}
