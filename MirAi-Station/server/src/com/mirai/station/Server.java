package com.mirai.station;

import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Build;
import android.os.SystemClock;
import android.view.Surface;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Serveur du Mode Station, lancé par le Mac via :
 *   adb shell CLASSPATH=/data/local/tmp/mirai-station.jar app_process / com.mirai.station.Server w h dpi
 *
 * Crée un écran virtuel « bureau » sur le téléphone, l'encode en H.264 et
 * l'envoie au Mac sur la socket locale « mirai_station » (via adb forward).
 * Une 2e connexion sur la même socket reçoit la souris et le clavier.
 *
 * Paquets vidéo : [kind u8][pts i64][size i32][payload]
 *   kind 0 = image, 1 = config (SPS/PPS), 2 = image clé, 3 = taille (w i32, h i32)
 */
public final class Server {
    static final String SOCKET = "mirai_station";

    static void log(String s) { System.out.println("[station] " + s); System.out.flush(); }

    private final Object lock = new Object();
    private int width, height, dpi;
    private volatile boolean restart;
    private volatile boolean running = true;
    private VirtualDisplay display;
    private Windows windows;

    public static void main(String[] args) throws Exception {
        int w = args.length > 0 ? Integer.parseInt(args[0]) : 1920;
        int h = args.length > 1 ? Integer.parseInt(args[1]) : 1080;
        int d = args.length > 2 ? Integer.parseInt(args[2]) : 200;
        new Server().run(w, h, d);
    }

    private void run(int w, int h, int d) throws Exception {
        width = even(w); height = even(h); dpi = d;
        LocalServerSocket server = new LocalServerSocket(SOCKET);
        log("en attente du Mac sur " + SOCKET);
        LocalSocket video = server.accept();
        LocalSocket control = server.accept();
        server.close();
        log("Mac connecté");

        DisplayManager dm = DisplayManager.class
                .getDeclaredConstructor(android.content.Context.class)
                .newInstance(Sys.context());
        display = dm.createVirtualDisplay("MirAi Station", width, height, dpi, null, flags());
        int displayId = display.getDisplay().getDisplayId();
        log("écran virtuel " + displayId + " " + width + "x" + height + " @" + dpi + "dpi");

        freeform(displayId);
        startDesktop(displayId);
        windows = new Windows(displayId);
        Thread keeper = new Thread(windows, "station-windows");
        keeper.setDaemon(true);
        keeper.start();

        DataOutputStream out = new DataOutputStream(video.getOutputStream());
        Input input = new Input(displayId);

        Thread ctl = new Thread(() -> readControl(control, input), "station-control");
        ctl.setDaemon(true);
        ctl.start();

        try {
            encodeLoop(out);
        } catch (IOException e) {
            log("Mac déconnecté");
        } finally {
            running = false;
            display.release();
            try { video.close(); control.close(); } catch (IOException ignored) {}
            log("écran virtuel fermé");
            System.exit(0);
        }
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
               | 1 << 11   // OWN_DISPLAY_GROUP : ne s'éteint pas avec le téléphone
               | 1 << 12   // ALWAYS_UNLOCKED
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
            Class<?> sm = Class.forName("android.os.ServiceManager");
            android.os.IBinder b = (android.os.IBinder) sm.getMethod("getService", String.class).invoke(null, "window");
            Object wm = Class.forName("android.view.IWindowManager$Stub")
                    .getMethod("asInterface", android.os.IBinder.class).invoke(null, b);
            wm.getClass().getMethod("setWindowingMode", int.class, int.class).invoke(wm, displayId, 5);
            log("écran en mode fenêtres");
        } catch (Exception e) {
            log("mode fenêtres indisponible : " + e);
        }
    }

    static final String DESKTOP = "com.mirai.dynamicdot/.station.DesktopActivity";

    /** Lance le bureau MirAi sur l'écran virtuel (app MirAi installée sur le téléphone). */
    private static void startDesktop(int displayId) {
        try {
            Process p = Runtime.getRuntime().exec(new String[] {
                    "am", "start", "--display", String.valueOf(displayId), "--windowingMode", "1", "--activityType", "2", "-n", DESKTOP });
            p.waitFor();
            log("bureau MirAi lancé");
        } catch (Exception e) {
            log("bureau MirAi introuvable : " + e);
        }
    }

    private static int even(int v) { return v & ~7; }

    /** Encode l'écran virtuel. Recrée l'encodeur quand le Mac change la taille. */
    private void encodeLoop(DataOutputStream out) throws Exception {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (running) {
            int w, h, d;
            synchronized (lock) { w = width; h = height; d = dpi; restart = false; }

            MediaFormat fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h);
            fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(4_000_000, w * h * 6));
            fmt.setInteger(MediaFormat.KEY_FRAME_RATE, 60);
            fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10);
            fmt.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000); // µs
            MediaCodec codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            Surface surface = codec.createInputSurface();
            display.resize(w, h, d);
            if (windows != null) windows.setSize(w, h, d);
            display.setSurface(surface);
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

    /** Messages du Mac : souris, molette, touches, texte, taille. */
    private void readControl(LocalSocket sock, Input input) {
        try (DataInputStream in = new DataInputStream(sock.getInputStream())) {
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
                    case 4: { // texte saisi au clavier du Mac
                        byte[] b = new byte[in.readInt()];
                        in.readFully(b);
                        input.text(new String(b, "UTF-8"));
                        break;
                    }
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
                    default:
                        log("message inconnu " + type);
                        return;
                }
            }
        } catch (IOException e) {
            running = false;
        }
    }

    static long now() { return SystemClock.uptimeMillis(); }
}
