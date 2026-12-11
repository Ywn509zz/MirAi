package com.mirai.station;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.display.VirtualDisplayConfig;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.os.SystemClock;
import android.util.Range;
import android.view.Display;
import android.view.Surface;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Serveur du Mode Station, lancé par le Mac via :
 *   adb shell CLASSPATH=/data/local/tmp/mirai-station.jar app_process / com.mirai.station.Server \
 *       w=1600 h=900 dpi=180 fps=60 panel=off
 *
 * Crée un écran virtuel « bureau » sur le téléphone, l'encode en H.264 et
 * l'envoie au Mac sur la socket locale « mirai_station » (via adb forward).
 * Une 2e connexion sur la même socket porte les commandes du Mac.
 *
 * Téléphone → Mac : [kind u8][pts i64][size i32][payload]
 *   0 image, 1 config (SPS/PPS), 2 image clé, 3 taille (w, h), 4 infos (texte clé=valeur;…),
 *   5 presse-papiers (texte)
 * Mac → téléphone : 1 souris, 2 molette, 3 touche, 4 texte, 5 taille, 6 presse-papiers,
 *   7 écran du téléphone (u8 allumé), 8 images par seconde (i32)
 */
public final class Server {
    static final String SOCKET = "mirai_station";
    static final String DESKTOP = "com.mirai.dynamicdot/.station.DesktopActivity";

    static final boolean DEBUG = "1".equals(System.getenv("STATION_DEBUG"));

    static void log(String s) { System.out.println("[station] " + s); System.out.flush(); }

    private final Object lock = new Object();
    private int width = 1600, height = 900, dpi = 180, fps = 60;
    private volatile boolean restart;
    private volatile boolean running = true;
    private VirtualDisplay display;
    private Windows windows;
    private DataOutputStream out;
    private volatile boolean panelOff;   // écrit par le fil des commandes, relu en fin de session
    private boolean boost = true;
    private int tcpPort;
    private int macHz;
    private final Refresh refresh = new Refresh();
    private String token = "";
    private Perf perf;
    private float panelHz = 60;

    public static void main(String[] args) throws Exception {
        Server s = new Server();
        for (String a : args) {
            int eq = a.indexOf('=');
            if (eq < 0) continue;
            String k = a.substring(0, eq), v = a.substring(eq + 1);
            switch (k) {
                case "w": s.width = Integer.parseInt(v); break;
                case "h": s.height = Integer.parseInt(v); break;
                case "dpi": s.dpi = Integer.parseInt(v); break;
                case "fps": s.fps = Integer.parseInt(v); break;
                case "panel": s.panelOff = v.equals("off"); break;
                case "perf": s.boost = !v.equals("off"); break;
                case "tcp": s.tcpPort = Integer.parseInt(v); break;
                case "hz": s.macHz = Integer.parseInt(v); break;
                case "token": s.token = v; break;
                default: break;
            }
        }
        if (s.tcpPort > 0 && s.token.length() < 16) {
            log("liaison directe refusée : code d'accès manquant");
            return;
        }
        s.run();
    }

    private void run() throws Exception {
        width = even(width); height = even(height);
        Channel[] links = Channel.accept(tcpPort, token);
        Channel video = links[0], control = links[1];
        log("Mac connecté" + (tcpPort > 0 ? " en direct" : " par adb"));

        Context ctx = Sys.context();
        DisplayManager dm = DisplayManager.class.getDeclaredConstructor(Context.class).newInstance(ctx);
        Display main = dm.getDisplay(Display.DEFAULT_DISPLAY);
        if (main != null) {
            for (Display.Mode m : main.getSupportedModes()) panelHz = Math.max(panelHz, m.getRefreshRate());
        }
        Refresh.recover();
        // Tout ce qui modifie le téléphone est dans le try : un échec en cours de route
        // (écran virtuel refusé…) remet quand même la fréquence d'affichage.
        boolean panelTouched = false;
        try {
            refresh.apply(panelHz, macHz);
            display = createDisplay(dm);
            int displayId = display.getDisplay().getDisplayId();
            log("écran virtuel " + displayId + " " + width + "x" + height + " @" + dpi + "dpi, " + fps + " i/s demandées");

            freeform(displayId);
            startDesktop(displayId);
            windows = new Windows(displayId);
            daemon(windows, "station-windows");

            out = new DataOutputStream(new java.io.BufferedOutputStream(video.out, 64 * 1024));
            Input input = new Input(displayId);

            Clipboard clip = null;
            try {
                clip = new Clipboard();
                clip.listen(text -> send(5, text.getBytes(StandardCharsets.UTF_8)));
            } catch (Exception e) {
                log("presse-papiers indisponible : " + e);
            }
            final Clipboard clipboard = clip;
            daemon(() -> readControl(control, input, clipboard), "station-control");
            panelTouched = true;
            if (panelOff) Panel.set(false);
            if (boost) { perf = new Perf(); if (!perf.apply()) perf = null; }

            encodeLoop();
        } catch (IOException e) {
            log("Mac déconnecté");
        } catch (Exception e) {
            // La cause reste visible dans le journal du Mac (System.exit ci-dessous l'avalerait).
            log("session interrompue : " + e);
        } finally {
            running = false;
            if (panelTouched && panelOff) Panel.set(true);
            if (perf != null) perf.restore();
            refresh.restore();
            if (windows != null) windows.publish("");
            if (display != null) display.release();
            video.close();
            control.close();
            log("écran virtuel fermé");
            System.exit(0);
        }
    }

    private static void daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }

    private VirtualDisplay createDisplay(DisplayManager dm) {
        if (Build.VERSION.SDK_INT >= 34) {
            VirtualDisplayConfig cfg = new VirtualDisplayConfig.Builder("MirAi Station", width, height, dpi)
                    .setFlags(flags())
                    .setRequestedRefreshRate(fps)
                    .build();
            return dm.createVirtualDisplay(cfg);
        }
        return dm.createVirtualDisplay("MirAi Station", width, height, dpi, null, flags());
    }

    private static int flags() {
        int f = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                | 1 << 6   // SUPPORTS_TOUCH
                | 1 << 7   // ROTATES_WITH_CONTENT
                | 1 << 8;  // DESTROY_CONTENT_ON_REMOVAL
        // Pas de SHOULD_SHOW_SYSTEM_DECORATIONS : pas de barre système ni de launcher
        // du constructeur, c'est le bureau MirAi qui occupe l'écran.
        if (Build.VERSION.SDK_INT >= 33) {
            f |= 1 << 10   // TRUSTED
               | 1 << 11   // OWN_DISPLAY_GROUP
               | 1 << 12   // ALWAYS_UNLOCKED : marche même téléphone verrouillé
               | 1 << 13;  // TOUCH_FEEDBACK_DISABLED
        }
        if (Build.VERSION.SDK_INT >= 34) {
            f |= 1 << 14;  // OWN_FOCUS : le clavier va à l'écran du bureau
        }
        return f;
    }

    /** L'écran virtuel passe en mode fenêtres : chaque app lancée dessus s'ouvre en fenêtre. */
    private static void freeform(int displayId) {
        try {
            Object wm = Sys.service("window", "android.view.IWindowManager$Stub");
            wm.getClass().getMethod("setWindowingMode", int.class, int.class).invoke(wm, displayId, 5);
        } catch (Exception e) {
            log("mode fenêtres indisponible : " + e);
        }
    }

    /** Lance le bureau MirAi (plein écran, toujours derrière les fenêtres). */
    private static void startDesktop(int displayId) {
        try {
            Sys.exec("am", "start", "--display", String.valueOf(displayId),
                    "--windowingMode", "1", "--activityType", "2", "-n", DESKTOP);
        } catch (Exception e) {
            log("bureau MirAi introuvable : " + e);
        }
    }

    private static int even(int v) { return v & ~7; }

    private void send(int kind, byte[] payload) {
        DataOutputStream o = out;
        if (o == null) return;
        try {
            synchronized (o) {
                o.writeByte(kind);
                o.writeLong(0);
                o.writeInt(payload.length);
                o.write(payload);
                o.flush();
            }
        } catch (IOException e) {
            running = false;
        }
    }

    /** Fréquence réellement tenue par l'encodeur à cette taille (plafonne la demande). */
    private static int encoderFps(MediaCodec codec, int w, int h, int want) {
        try {
            MediaCodecInfo.VideoCapabilities vc = codec.getCodecInfo()
                    .getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).getVideoCapabilities();
            Range<Double> r = vc.getSupportedFrameRatesFor(w, h);
            return (int) Math.max(30, Math.min(want, Math.floor(r.getUpper())));
        } catch (Exception e) {
            return Math.min(want, 60);
        }
    }

    private MediaCodec configure(int w, int h, int rate) throws IOException {
        MediaCodec codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        int r = encoderFps(codec, w, h, rate);
        // Débit proportionnel aux pixels et aux images : net sans gaspiller le Wi‑Fi.
        int bitrate = (int) Math.max(4e6, Math.min(24e6, (double) w * h * r * 0.09));
        for (int attempt = 0; attempt < 2; attempt++) {
            MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            f.setInteger(MediaFormat.KEY_FRAME_RATE, r);
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10);
            f.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000); // µs, écran immobile
            f.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, r);
            if (attempt == 0) {
                f.setInteger(MediaFormat.KEY_PRIORITY, 0);          // temps réel
                f.setInteger(MediaFormat.KEY_OPERATING_RATE, r);
                if (Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
            }
            try {
                codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                String info = "fps=" + r + ";panel=" + Math.round(panelHz) + ";codec=" + codec.getName()
                        + ";bitrate=" + bitrate + ";lowlatency=" + (attempt == 0);
                send(4, info.getBytes(StandardCharsets.UTF_8));
                log("encodeur " + info);
                return codec;
            } catch (Exception e) {
                if (attempt == 1) throw e;
                codec.reset();
            }
        }
        return codec;
    }

    /** Encode l'écran virtuel. Recrée l'encodeur quand le Mac change la taille ou la fréquence. */
    private void encodeLoop() throws Exception {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (running) {
            int w, h, d, r;
            synchronized (lock) { w = width; h = height; d = dpi; r = fps; restart = false; }

            MediaCodec codec = configure(w, h, r);
            Surface surface = codec.createInputSurface();
            display.resize(w, h, d);
            display.setSurface(surface);
            if (windows != null) windows.setSize(w, h, d);
            codec.start();

            synchronized (out) {
                out.writeByte(3); out.writeLong(0); out.writeInt(8);
                out.writeInt(w); out.writeInt(h);
                out.flush();
            }

            byte[] buf = new byte[0];
            try {
                while (running && !restart) {
                    int i = codec.dequeueOutputBuffer(info, 50_000);
                    if (i < 0) continue;
                    ByteBuffer bb = codec.getOutputBuffer(i);
                    if (bb != null && info.size > 0) {
                        if (buf.length < info.size) buf = new byte[info.size];
                        bb.position(info.offset);
                        bb.get(buf, 0, info.size);
                        int kind = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0 ? 1
                                : (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0 ? 2 : 0;
                        synchronized (out) {
                            out.writeByte(kind);
                            out.writeLong(info.presentationTimeUs);
                            out.writeInt(info.size);
                            out.write(buf, 0, info.size);
                            out.flush();
                        }
                    }
                    codec.releaseOutputBuffer(i, false);
                }
            } finally {
                display.setSurface(null);
                codec.stop();
                codec.release();
                surface.release();
            }
        }
    }

    /** Commandes du Mac. */
    private void readControl(Channel sock, Input input, Clipboard clip) {
        try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(sock.in))) {
            while (running) {
                int type = in.readUnsignedByte();
                switch (type) {
                    case 1: { // souris : action, x, y, boutons
                        int action = in.readUnsignedByte();
                        int x = in.readInt(), y = in.readInt(), buttons = in.readInt();
                        input.mouse(action, x, y, buttons);
                        break;
                    }
                    case 2: { // molette
                        int x = in.readInt(), y = in.readInt();
                        float hs = in.readFloat(), vs = in.readFloat();
                        input.scroll(x, y, hs, vs);
                        break;
                    }
                    case 3: { // touche Android : action, keycode, meta
                        int action = in.readUnsignedByte();
                        int code = in.readInt(), meta = in.readInt();
                        input.key(action, code, meta);
                        break;
                    }
                    case 4: // texte saisi au clavier du Mac
                        input.text(readText(in));
                        break;
                    case 5: { // nouvelle taille de fenêtre
                        int w = in.readInt(), h = in.readInt(), d = in.readInt();
                        synchronized (lock) {
                            width = even(Math.max(640, w));
                            height = even(Math.max(400, h));
                            if (d > 0) dpi = d;
                            restart = true;
                        }
                        break;
                    }
                    case 6: { // presse-papiers du Mac
                        String t = readText(in);
                        if (clip != null) clip.set(t);
                        break;
                    }
                    case 7: { // écran du téléphone
                        boolean on = in.readUnsignedByte() != 0;
                        panelOff = !on;
                        Panel.set(on);
                        break;
                    }
                    case 8: { // images par seconde
                        int r = in.readInt();
                        synchronized (lock) { fps = Math.max(30, Math.min(144, r)); restart = true; }
                        if (Build.VERSION.SDK_INT >= 34) {
                            try {
                                VirtualDisplay.class.getMethod("setRequestedRefreshRate", float.class)
                                        .invoke(display, (float) fps);
                            } catch (Exception ignored) {}
                        }
                        break;
                    }
                    default:
                        // Flux désynchronisé : la suite serait illisible, on termine proprement
                        // (écran et réglages remis) plutôt que de garder une session sans commandes.
                        log("message inconnu " + type);
                        running = false;
                        return;
                }
            }
        } catch (IOException e) {
            running = false;
        } catch (RuntimeException e) {
            // Sinon le gestionnaire par défaut d'app_process tuerait le process sans rien remettre.
            log("commandes : " + e);
            running = false;
        }
    }

    private static String readText(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0) throw new IOException("longueur de texte invalide : " + n);
        byte[] b = new byte[n];
        in.readFully(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    static long now() { return SystemClock.uptimeMillis(); }
}
