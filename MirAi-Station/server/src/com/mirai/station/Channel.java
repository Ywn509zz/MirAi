package com.mirai.station;

import android.net.LocalServerSocket;
import android.net.LocalSocket;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Une connexion avec le Mac : par le tunnel adb (socket locale), ou en direct sur le
 * Wi‑Fi local (TCP). En direct, le Mac doit d'abord donner le code à usage unique qu'il a
 * passé au serveur par adb : personne d'autre sur le réseau ne peut prendre la main.
 */
final class Channel implements Closeable {
    final InputStream in;
    final OutputStream out;
    private final Closeable sock;

    private Channel(InputStream in, OutputStream out, Closeable sock) {
        this.in = in;
        this.out = out;
        this.sock = sock;
    }

    @Override public void close() {
        try { sock.close(); } catch (IOException ignored) {}
    }

    /** Attend les deux connexions du Mac (vidéo puis commandes). */
    static Channel[] accept(int tcpPort, String token) throws IOException {
        Channel[] c = new Channel[2];
        if (tcpPort <= 0) {
            LocalServerSocket server = new LocalServerSocket(Server.SOCKET);
            Server.log("en attente du Mac sur " + Server.SOCKET);
            for (int i = 0; i < 2; i++) {
                LocalSocket s = server.accept();
                c[i] = new Channel(s.getInputStream(), s.getOutputStream(), s);
            }
            server.close();
            return c;
        }
        ServerSocket server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(tcpPort));
        server.setSoTimeout(30_000);
        Server.log("en attente du Mac sur le Wi-Fi, port " + tcpPort);
        int got = 0, refused = 0;
        try {
            while (got < 2) {
                Socket s = server.accept();
                if (!authorized(s, token)) {
                    s.close();
                    if (++refused > 5) throw new IOException("trop de connexions refusées");
                    continue;
                }
                s.setTcpNoDelay(true);
                // Tampon d'envoi modeste : en cas de Wi‑Fi lent, mieux vaut s'en rendre compte
                // vite que d'accumuler du retard.
                s.setSendBufferSize(256 * 1024);
                s.setSoTimeout(0);
                c[got++] = new Channel(s.getInputStream(), s.getOutputStream(), s);
            }
        } finally {
            server.close();
        }
        return c;
    }

    private static boolean authorized(Socket s, String token) {
        try {
            s.setSoTimeout(3000);
            byte[] want = token.getBytes(StandardCharsets.US_ASCII);
            byte[] got = new byte[want.length];
            new DataInputStream(s.getInputStream()).readFully(got);
            return MessageDigest.isEqual(want, got);
        } catch (IOException e) {
            return false;
        }
    }
}
