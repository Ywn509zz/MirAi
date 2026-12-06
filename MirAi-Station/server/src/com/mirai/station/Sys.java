package com.mirai.station;

import android.annotation.SuppressLint;
import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Build;
import android.os.Looper;
import android.os.Process;
import android.view.InputEvent;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Accès aux API cachées d'Android depuis un process lancé par `app_process`
 * (uid shell, pas d'application) : faux Context et injection d'événements.
 */
@SuppressLint({"PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi"})
final class Sys {
    static final String SHELL = "com.android.shell";

    private static Context system;
    private static Object inputManager;
    private static Method injectMethod;
    private static Method setDisplayId;

    private Sys() {}

    /** Contexte système, nécessaire pour construire DisplayManager. */
    static synchronized Context context() throws Exception {
        if (system != null) return system;
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        Class<?> at = Class.forName("android.app.ActivityThread");
        Constructor<?> ctor = at.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object thread = ctor.newInstance();
        Field cur = at.getDeclaredField("sCurrentActivityThread");
        cur.setAccessible(true);
        cur.set(null, thread);
        // Android 13+ : getSystemContext() lit la config via un ConfigurationController.
        try {
            Field cf = at.getDeclaredField("mConfigurationController");
            cf.setAccessible(true);
            if (cf.get(thread) == null) {
                Class<?> cc = Class.forName("android.app.ConfigurationController");
                Class<?> ati = Class.forName("android.app.ActivityThreadInternal");
                Constructor<?> ccCtor = cc.getDeclaredConstructor(ati);
                ccCtor.setAccessible(true);
                cf.set(thread, ccCtor.newInstance(thread));
            }
        } catch (NoSuchFieldException ignored) {}
        Method gsc = at.getDeclaredMethod("getSystemContext");
        Context base = (Context) gsc.invoke(thread);
        system = new Shell(base);
        return system;
    }

    /** Contexte qui se présente comme le shell, pour que les vérifs uid/package passent. */
    static final class Shell extends ContextWrapper {
        Shell(Context base) { super(base); }
        @Override public String getPackageName() { return SHELL; }
        @Override public String getOpPackageName() { return SHELL; }
        @Override public Context getApplicationContext() { return this; }
        @Override public AttributionSource getAttributionSource() {
            if (Build.VERSION.SDK_INT >= 31) {
                return new AttributionSource.Builder(Process.SHELL_UID).setPackageName(SHELL).build();
            }
            return super.getAttributionSource();
        }
    }

    /** Injecte un événement (souris, clavier) de façon asynchrone. */
    static synchronized boolean inject(InputEvent ev, int displayId) {
        try {
            if (setDisplayId == null) {
                setDisplayId = InputEvent.class.getMethod("setDisplayId", int.class);
            }
            setDisplayId.invoke(ev, displayId);
            if (injectMethod == null) {
                try {
                    Class<?> g = Class.forName("android.hardware.input.InputManagerGlobal");
                    inputManager = g.getMethod("getInstance").invoke(null);
                    injectMethod = g.getMethod("injectInputEvent", InputEvent.class, int.class);
                } catch (ClassNotFoundException e) {
                    Class<?> im = Class.forName("android.hardware.input.InputManager");
                    inputManager = im.getMethod("getInstance").invoke(null);
                    injectMethod = im.getMethod("injectInputEvent", InputEvent.class, int.class);
                }
            }
            return (Boolean) injectMethod.invoke(inputManager, ev, 0 /* ASYNC */);
        } catch (Exception e) {
            Server.log("injection impossible: " + e);
            return false;
        }
    }

    /** MotionEvent.setActionButton est caché. */
    static void setActionButton(android.view.MotionEvent ev, int button) {
        try {
            Method m = android.view.MotionEvent.class.getMethod("setActionButton", int.class);
            m.invoke(ev, button);
        } catch (Exception ignored) {}
    }
}
