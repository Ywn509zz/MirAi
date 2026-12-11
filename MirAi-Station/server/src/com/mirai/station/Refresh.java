package com.mirai.station;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Cale la fréquence d'affichage du téléphone sur celle de l'écran du Mac pendant la session.
 *
 * Un téléphone à 90 Hz compose ses images toutes les 11 ms ; un Mac à 60 Hz n'en garde que
 * 2 sur 3, à intervalles irréguliers (11, 22, 33 ms) : ça saccade. Calé sur 60 Hz, le rythme
 * devient régulier (et l'écran du téléphone est éteint de toute façon). Réglages remis à la
 * fin, ou au démarrage suivant si la session s'est mal terminée.
 */
final class Refresh {
    private static final String STATE = "/data/local/tmp/mirai-station-refresh.state";
    // Samsung (refresh_rate_mode) et AOSP (min/peak_refresh_rate)
    private static final String[][] KEYS = {
            { "secure", "refresh_rate_mode" },
            { "system", "min_refresh_rate" },
            { "system", "peak_refresh_rate" },
    };

    private final Map<String, String> saved = new LinkedHashMap<>();

    /** Remet les réglages d'une session précédente interrompue. */
    static void recover() {
        File f = new File(STATE);
        if (!f.exists()) return;
        Refresh r = new Refresh();
        try (BufferedReader in = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = in.readLine()) != null) {
                int i = line.indexOf('=');
                if (i > 0) r.saved.put(line.substring(0, i), line.substring(i + 1));
            }
        } catch (IOException ignored) {}
        r.restore();
        Server.log("fréquence d'affichage d'une session précédente restaurée");
    }

    void apply(float panelHz, int macHz) {
        if (macHz <= 0 || panelHz <= macHz + 1) return;
        for (String[] k : KEYS) saved.put(k[0] + " " + k[1], get(k[0], k[1]));
        persist();
        String hz = macHz + ".0";
        if (!"null".equals(saved.get("secure refresh_rate_mode"))) put("secure", "refresh_rate_mode", "0");
        put("system", "min_refresh_rate", hz);
        put("system", "peak_refresh_rate", hz);
        Server.log("téléphone calé sur " + macHz + " Hz (écran du Mac), au lieu de " + Math.round(panelHz) + " Hz");
    }

    void restore() {
        for (Map.Entry<String, String> e : saved.entrySet()) {
            String[] k = e.getKey().split(" ");
            if (e.getValue() == null || e.getValue().equals("null")) delete(k[0], k[1]);
            else put(k[0], k[1], e.getValue());
        }
        saved.clear();
        new File(STATE).delete();
    }

    private void persist() {
        try (FileWriter w = new FileWriter(STATE)) {
            for (Map.Entry<String, String> e : saved.entrySet()) w.write(e.getKey() + "=" + e.getValue() + "\n");
        } catch (IOException ignored) {}
    }

    private static String get(String ns, String key) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[] { "settings", "get", ns, key });
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String s = r.readLine();
            p.waitFor();
            return s == null ? "null" : s.trim();
        } catch (Exception e) {
            return "null";
        } finally {
            if (p != null) Sys.closeStreams(p);
        }
    }

    private static void put(String ns, String key, String v) { exec("settings", "put", ns, key, v); }

    private static void delete(String ns, String key) { exec("settings", "delete", ns, key); }

    private static void exec(String... cmd) {
        try { Sys.exec(cmd); } catch (Exception ignored) {}
    }
}
