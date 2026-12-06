package com.mirai.station;

import android.graphics.Rect;
import android.os.IBinder;

import android.content.ComponentName;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Gardien des fenêtres du bureau : chaque nouvelle fenêtre (freeform) qui apparaît
 * sur l'écran virtuel est replacée pour tenir entre la barre du haut et le dock.
 * Utile sur One UI, qui calcule la taille des fenêtres pop-up pour l'écran du téléphone.
 */
final class Windows implements Runnable {
    private static final int FREEFORM = 5;

    /** Réglage lu par le bureau MirAi : paquets des fenêtres ouvertes, du plus récent au plus ancien. */
    static final String KEY = "mirai_station_tasks";

    private final int displayId;
    private String published = null;
    private final Set<Integer> placed = new HashSet<>();
    private volatile int width, height, dpi;
    private Object atm;
    private Method getTasks, resize;

    Windows(int displayId) { this.displayId = displayId; }

    void setSize(int w, int h, int d) { width = w; height = h; dpi = d; placed.clear(); }

    private int dp(int v) { return v * dpi / 160; }

    @Override public void run() {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder b = (IBinder) sm.getMethod("getService", String.class).invoke(null, "activity_task");
            Class<?> stub = Class.forName("android.app.IActivityTaskManager$Stub");
            atm = stub.getMethod("asInterface", IBinder.class).invoke(null, b);
            getTasks = atm.getClass().getMethod("getAllRootTaskInfosOnDisplay", int.class);
            resize = atm.getClass().getMethod("resizeTask", int.class, Rect.class, int.class);
        } catch (Exception e) {
            Server.log("gardien des fenêtres indisponible : " + e);
            return;
        }
        while (true) {
            try {
                Thread.sleep(400);
                check();
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                Server.log("gardien : " + e);
            }
        }
    }

    private void check() throws Exception {
        if (width == 0) return;
        Rect area = new Rect(dp(8), dp(38), width - dp(8), height - dp(84));
        List<?> tasks = (List<?>) getTasks.invoke(atm, displayId);
        Set<Integer> alive = new HashSet<>();
        StringBuilder open = new StringBuilder();
        for (Object t : tasks) {
            int id = field(t, "taskId");
            alive.add(id);
            ComponentName base = (ComponentName) t.getClass().getField("baseActivity").get(t);
            if (base != null && !base.getPackageName().equals("com.mirai.dynamicdot")
                    && open.indexOf(base.getPackageName() + ",") < 0) {
                open.append(base.getPackageName()).append(',');
            }
            if (placed.contains(id)) continue;
            Object conf = t.getClass().getField("configuration").get(t);
            Object wc = conf.getClass().getField("windowConfiguration").get(conf);
            int mode = (Integer) wc.getClass().getMethod("getWindowingMode").invoke(wc);
            if (mode != FREEFORM) continue;
            placed.add(id);
            Rect r = new Rect((Rect) t.getClass().getField("bounds").get(t));
            Rect fit = fit(r, area);
            if (!fit.equals(r)) {
                resize.invoke(atm, id, fit, 0);
                Server.log("fenêtre " + id + " replacée " + fit.toShortString());
            }
        }
        placed.retainAll(alive);
        publish(open.toString());
    }

    /** N'écrit que si la liste a changé : pas de travail inutile pour le téléphone. */
    void publish(String list) {
        if (list.equals(published)) return;
        published = list;   // même en cas d'échec : pas de nouvel essai en boucle
        try {
            String[] cmd = list.isEmpty()
                    ? new String[] { "settings", "delete", "global", KEY }
                    : new String[] { "settings", "put", "global", KEY, list };
            Runtime.getRuntime().exec(cmd).waitFor();
        } catch (Exception e) {
            Server.log("liste des fenêtres : " + e);
        }
    }

    /** Garde la taille si elle tient, sinon réduit ; puis ramène la fenêtre dans la zone. */
    static Rect fit(Rect r, Rect area) {
        int w = Math.min(r.width(), area.width());
        int h = Math.min(r.height(), area.height());
        if (w <= 0 || h <= 0) { w = area.width() * 3 / 5; h = area.height() * 4 / 5; }
        int x = Math.max(area.left, Math.min(r.left, area.right - w));
        int y = Math.max(area.top, Math.min(r.top, area.bottom - h));
        return new Rect(x, y, x + w, y + h);
    }

    private static int field(Object o, String name) throws Exception {
        Field f = o.getClass().getField(name);
        return f.getInt(o);
    }
}
