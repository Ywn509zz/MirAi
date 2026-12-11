package com.mirai.station;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Profil « Station » : bridage thermique un peu plus tardif, pendant la session seulement.
 *
 * Les services d'énergie des téléphones boostent déjà le CPU/GPU à chaque interaction,
 * donc on ne touche à aucun plancher (ils se battraient avec nous et videraient la batterie).
 *
 * Galaxy A52 (Snapdragon) : Samsung bride en baissant la fréquence max. Tant que le CPU
 *   reste sous 85 °C et la batterie sous 42 °C, on la remet à sa valeur d'origine.
 *   Au-delà, on laisse Samsung faire. Les protections du noyau restent actives.
 * Galaxy S7 (Exynos) : les seuils de bridage sont figés dans le noyau (non modifiables
 *   à chaud) ; ses gros cœurs tournent déjà à 2,6 GHz avec le noyau LineageOS.
 *
 * Rien n'est laissé derrière : on ne fait que remettre des valeurs d'origine.
 */
final class Perf implements Runnable {
    private static final int CPU_LIMIT = 85000;       // m°C
    private static final int BATTERY_LIMIT = 420;     // dixièmes de °C
    private static final String[] POLICIES = {
            "/sys/devices/system/cpu/cpufreq/policy0", "/sys/devices/system/cpu/cpufreq/policy6" };

    private Process su;
    private OutputStream suIn;
    private volatile boolean running;
    private int lifted;

    boolean apply() {
        if (!new File("/sys/class/kgsl/kgsl-3d0").exists()) {
            Server.log("profil Station : rien à régler sur ce téléphone");
            return false;
        }
        try {
            // Sortie de su jetée : jamais lue, elle finirait par remplir le tube et bloquer su
            // (puis l'écriture des commandes et la remise en état de fin de session).
            su = new ProcessBuilder("su").redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.to(new File("/dev/null"))).start();
            suIn = su.getOutputStream();
        } catch (IOException e) {
            Server.log("profil Station : pas d'accès root");
            return false;
        }
        running = true;
        Thread t = new Thread(this, "station-perf");
        t.setDaemon(true);
        t.start();
        Server.log("profil Station actif : bridage thermique assoupli (CPU < 85 °C, batterie < 42 °C)");
        return true;
    }

    @Override public void run() {
        while (running) {
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                return;
            }
            int cpu = maxTemp("cpu-1-");
            int batt = parse(read("/sys/class/power_supply/battery/temp"));
            if (cpu <= 0 || cpu > CPU_LIMIT || batt > BATTERY_LIMIT) continue;
            for (String p : POLICIES) {
                String hw = read(p + "/cpuinfo_max_freq"), cur = read(p + "/scaling_max_freq");
                if (hw != null && cur != null && !hw.equals(cur)) {
                    write(p + "/scaling_max_freq", hw);
                    if (lifted++ < 5) Server.log("bridage levé : " + p + " " + cur + " → " + hw + " (CPU " + cpu / 1000 + " °C)");
                }
            }
        }
    }

    void restore() {
        running = false;
        try { if (suIn != null) { suIn.write("exit\n".getBytes()); suIn.flush(); } } catch (IOException ignored) {}
    }

    /** Fichiers « temp » des zones thermiques retenues (les types ne changent pas : lus une fois). */
    private String[] temps;

    private int maxTemp(String prefix) {
        if (temps == null) {
            java.util.List<String> found = new java.util.ArrayList<>();
            for (int z = 0; z < 80; z++) {
                String base = "/sys/class/thermal/thermal_zone" + z;
                String type = read(base + "/type");
                if (type == null) { if (z > 40) break; else continue; }
                if (type.startsWith(prefix)) found.add(base + "/temp");
            }
            temps = found.toArray(new String[0]);
        }
        int best = -1;
        for (String t : temps) best = Math.max(best, parse(read(t)));
        return best;
    }

    private synchronized void write(String path, String value) {
        if (suIn == null) return;
        try {
            suIn.write(("echo " + value + " > " + path + "\n").getBytes(StandardCharsets.UTF_8));
            suIn.flush();
        } catch (IOException ignored) {}
    }

    static String read(String path) {
        try (BufferedReader r = new BufferedReader(new FileReader(path))) {
            String s = r.readLine();
            return s == null ? null : s.trim();
        } catch (IOException e) {
            return null;
        }
    }

    private static int parse(String s) {
        try { return s == null ? -1 : Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return -1; }
    }
}
