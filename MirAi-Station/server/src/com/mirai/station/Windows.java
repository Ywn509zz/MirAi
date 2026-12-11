package com.mirai.station;

import android.graphics.Rect;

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
    /** Fenêtres déjà replacées : touché seulement par le fil du gardien. */
    private final Set<Integer> placed = new HashSet<>();
    private volatile int width, height, dpi;
    /** Nouvelle taille d'écran : `placed` sera vidé au prochain tour (par le fil du gardien). */
    private volatile boolean resized;
    private Object atm;
    private Method getTasks, resize;
    private int errors;

    // Accès réflexifs gardés d'un tour à l'autre (cherchés au premier usage, comme avant).
    private Class<?> taskClass;
    private Field taskIdF, baseF, confF, boundsF, windowConfF;
    private Method modeM;

    Windows(int displayId) { this.displayId = displayId; }

    void setSize(int w, int h, int d) { width = w; height = h; dpi = d; resized = true; }

    private int dp(int v) { return v * dpi / 160; }

    @Override public void run() {
        try {
            atm = Sys.service("activity_task", "android.app.IActivityTaskManager$Stub");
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
                // Une erreur qui se répète n'est pas réécrite 2,5 fois par seconde.
                if (errors++ < 5) Server.log("gardien : " + e);
            }
        }
    }

    private void check() throws Exception {
        if (resized) { resized = false; placed.clear(); }
        if (width == 0) return;
        Rect area = new Rect(dp(8), dp(38), width - dp(8), height - dp(84));
        List<?> tasks = (List<?>) getTasks.invoke(atm, displayId);
        Set<Integer> alive = new HashSet<>();
        StringBuilder open = new StringBuilder();
        for (Object t : tasks) {
            if (t.getClass() != taskClass) {
                taskClass = t.getClass();
                taskIdF = baseF = confF = boundsF = null;
            }
            if (taskIdF == null) taskIdF = taskClass.getField("taskId");
            int id = taskIdF.getInt(t);
            alive.add(id);
            if (baseF == null) baseF = taskClass.getField("baseActivity");
            ComponentName base = (ComponentName) baseF.get(t);
            if (base != null && !base.getPackageName().equals("com.mirai.dynamicdot")
                    && open.indexOf(base.getPackageName() + ",") < 0) {
                open.append(base.getPackageName()).append(',');
            }
            if (placed.contains(id)) continue;
            if (confF == null) confF = taskClass.getField("configuration");
            Object conf = confF.get(t);
            if (windowConfF == null) windowConfF = conf.getClass().getField("windowConfiguration");
            Object wc = windowConfF.get(conf);
            if (modeM == null) modeM = wc.getClass().getMethod("getWindowingMode");
            int mode = (Integer) modeM.invoke(wc);
            if (mode != FREEFORM) continue;
            placed.add(id);
            if (boundsF == null) boundsF = taskClass.getField("bounds");
            Rect r = new Rect((Rect) boundsF.get(t));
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
            Sys.exec(cmd);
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
}
