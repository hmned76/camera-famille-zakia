package com.zakia.camera;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.util.Log;

/**
 * Son des caméras SANS passer par les commandes audio natives qui font
 * planter le SDK. Le moteur P2P livre les trames audio dans iLnk_DataBlock
 * avec le type 6 (voir ZakiaApp). On les convertit en PCM et on les joue
 * directement avec AudioTrack.
 *
 * Format observé sur les PTZD : G.711 A-law, 8 kHz, mono, 160 octets
 * pour 20 ms. Le code gère aussi le cas où la caméra envoie déjà du PCM 16
 * bits (320 octets / 20 ms).
 */
public final class CameraAudio {

    private static final String TAG = "CameraAudio";
    private static final int RATE = 8000;

    /** Seule la page Live peut activer la lecture (jamais en arrière-plan). */
    public static volatile boolean enabled = false;

    private static volatile AudioTrack track;
    private static volatile boolean alaw = true;   // true = A-law, false = µ-law
    private static volatile boolean loggedFirst = false;

    private CameraAudio() { }

    public static synchronized void feed(byte[] data, int len) {
        if (!enabled || data == null || len <= 0) return;
        if (!loggedFirst) {
            loggedFirst = true;
            Log.i(TAG, "1ere trame audio type6: len=" + len + " codec=" + (alaw ? "A-law" : "u-law"));
            try { CrashReporter.mark("Audio: 1ere trame type6 len=" + len); } catch (Throwable ignored) { }
        }
        try {
            if (track == null) {
                int buf = AudioTrack.getMinBufferSize(RATE,
                        AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
                if (buf < RATE) buf = RATE;
                track = new AudioTrack(AudioManager.STREAM_MUSIC, RATE,
                        AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                        buf, AudioTrack.MODE_STREAM);
                try { track.setVolume(1.0f); } catch (Throwable ignored) { }
                track.play();
                Log.i(TAG, "Lecture audio démarrée (" + (alaw ? "A-law" : "µ-law") + ", 8 kHz)");
            }
            if (len == 160) {
                // G.711 : 1 octet = 1 échantillon 16 bits.
                byte[] pcm = new byte[320];
                for (int i = 0; i < 160; i++) {
                    int v = alaw ? decodeAlaw(data[i] & 0xFF) : decodeUlaw(data[i] & 0xFF);
                    pcm[i * 2] = (byte) v;
                    pcm[i * 2 + 1] = (byte) (v >> 8);
                }
                track.write(pcm, 0, pcm.length);
            } else {
                // Déjà du PCM 16 bits (ou taux différent) : on écrit tel quel.
                track.write(data, 0, len - (len % 2));
            }
        } catch (Throwable t) {
            Log.e(TAG, "Lecture audio impossible", t);
            stop();
        }
    }

    /** Prépare une nouvelle session audio (réinitialise le diagnostic). */
    public static synchronized void arm() {
        loggedFirst = false;
    }

    public static synchronized void stop() {
        enabled = false;
        loggedFirst = false;
        if (track != null) {
            try { track.stop(); } catch (Throwable ignored) { }
            try { track.release(); } catch (Throwable ignored) { }
            track = null;
        }
    }

    /** Bascule A-law / µ-law si le son est blanc (à essayer si besoin). */
    public static synchronized void toggleCodec() {
        alaw = !alaw;
        stop();
    }

    private static int decodeAlaw(int a) {
        a ^= 0x55;
        int t = (a & 0x7F) << 4;
        int seg = (a & 0x70);
        if (seg == 0) t += 8;
        else t += 0x108;
        t <<= (seg >> 4);
        return ((a & 0x80) != 0) ? t : -t;
    }

    private static int decodeUlaw(int u) {
        u = ~u;
        int t = ((u & 0x0F) << 3) + 0x84;
        t <<= ((u & 0x70) >> 4);
        return ((u & 0x80) != 0) ? t : -t;
    }
}
