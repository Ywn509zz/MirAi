package com.mirai.station;

import android.os.Build;
import android.os.IBinder;
import android.view.SurfaceControl;

import java.lang.reflect.Method;

/**
 * Allume ou éteint la dalle de l'écran du téléphone sans le mettre en veille :
 * le bureau continue de tourner, mais l'écran physique ne consomme plus rien.
 * Le verrouillage du téléphone n'est pas touché.
 */
final class Panel {
    private static final int OFF = 0, NORMAL = 2;
    private static Class<?> displayControl;

    private Panel() {}

    static boolean set(boolean on) {
        try {
            IBinder token = token();
            if (token == null) return false;
            Method m = SurfaceControl.class.getMethod("setDisplayPowerMode", IBinder.class, int.class);
            m.invoke(null, token, on ? NORMAL : OFF);
            return true;
        } catch (Exception e) {
            Server.log("écran du téléphone : " + e);
            return false;
        }
    }

    private static IBinder token() throws Exception {
        if (Build.VERSION.SDK_INT < 34) {
            Method m = SurfaceControl.class.getMethod("getInternalDisplayToken");
            return (IBinder) m.invoke(null);
        }
        // Android 14+ : DisplayControl vit dans services.jar, avec sa bibliothèque native.
        if (displayControl == null) {
            Class<?> f = Class.forName("com.android.internal.os.ClassLoaderFactory");
            Method create = f.getDeclaredMethod("createClassLoader", String.class, String.class, String.class,
                    ClassLoader.class, int.class, boolean.class, String.class);
            ClassLoader cl = (ClassLoader) create.invoke(null, "/system/framework/services.jar", null, null,
                    ClassLoader.getSystemClassLoader(), 0, true, null);
            displayControl = cl.loadClass("com.android.server.display.DisplayControl");
            Method load = Runtime.class.getDeclaredMethod("loadLibrary0", Class.class, String.class);
            load.setAccessible(true);
            load.invoke(Runtime.getRuntime(), displayControl, "android_servers");
        }
        long[] ids = (long[]) displayControl.getMethod("getPhysicalDisplayIds").invoke(null);
        if (ids == null || ids.length == 0) return null;
        return (IBinder) displayControl.getMethod("getPhysicalDisplayToken", long.class).invoke(null, ids[0]);
    }
}
