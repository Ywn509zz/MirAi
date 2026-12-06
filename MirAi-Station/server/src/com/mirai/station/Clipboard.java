package com.mirai.station;

import android.content.ClipData;
import android.content.IOnPrimaryClipChangedListener;
import android.os.IBinder;

import java.lang.reflect.Method;

/**
 * Presse-papiers partagé avec le Mac. Lu seulement quand il change (écouteur),
 * jamais en boucle : Android affiche une notice à chaque lecture.
 */
final class Clipboard {
    interface Sink { void onText(String text); }

    private final Object service;
    private String lastSet;

    Clipboard() throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder b = (IBinder) sm.getMethod("getService", String.class).invoke(null, "clipboard");
        service = Class.forName("android.content.IClipboard$Stub")
                .getMethod("asInterface", IBinder.class).invoke(null, b);
    }

    /** Les signatures changent selon la version : on remplit par type (paquet, tag, user, appareil). */
    private Object call(String name, Object first) throws Exception {
        for (Method m : service.getClass().getMethods()) {
            if (!m.getName().equals(name)) continue;
            Class<?>[] t = m.getParameterTypes();
            Object[] a = new Object[t.length];
            boolean pkgDone = false;
            for (int i = 0; i < t.length; i++) {
                if (i == 0 && first != null) a[i] = first;
                else if (t[i] == String.class) { a[i] = pkgDone ? null : Sys.SHELL; pkgDone = true; }
                else if (t[i] == int.class) a[i] = 0;
                else if (t[i] == boolean.class) a[i] = false;
                else a[i] = null;
            }
            if (Server.DEBUG) Server.log("presse-papiers " + m);
            return m.invoke(service, a);
        }
        throw new NoSuchMethodException(name);
    }

    synchronized void set(String text) {
        try {
            lastSet = text;
            call("setPrimaryClip", ClipData.newPlainText("MirAi Station", text));
        } catch (Exception e) {
            Server.log("presse-papiers (écriture) : " + e);
        }
    }

    String get() {
        try {
            ClipData c = (ClipData) call("getPrimaryClip", null);
            if (c == null || c.getItemCount() == 0) return null;
            CharSequence s = c.getItemAt(0).getText();
            return s == null ? null : s.toString();
        } catch (Exception e) {
            Server.log("presse-papiers (lecture) : " + e);
            return null;
        }
    }

    void listen(Sink sink) {
        try {
            IOnPrimaryClipChangedListener l = new IOnPrimaryClipChangedListener.Stub() {
                @Override public void dispatchPrimaryClipChanged() {
                    String t = get();
                    if (Server.DEBUG) Server.log("presse-papiers changé : " + t);
                    synchronized (Clipboard.this) {
                        if (t == null || t.equals(lastSet)) return;   // vient du Mac
                        lastSet = t;
                    }
                    sink.onText(t);
                }
            };
            call("addPrimaryClipChangedListener", l);
        } catch (Exception e) {
            Server.log("presse-papiers (écoute) : " + e);
        }
    }
}
