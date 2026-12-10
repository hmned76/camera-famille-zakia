package com.zakia.camera;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.core.content.ContextCompat;

import java.io.File;
import java.io.FileOutputStream;

/**
 * « Parler » depuis le site : le message vocal (WAV) est joué sur le
 * téléphone pendant que le micro de la liaison P2P est actif. Le son du
 * haut-parleur est capté par le micro puis transmis au haut-parleur de la
 * caméra (seul chemin possible : le SDK ne permet pas d'injecter de l'audio).
 */
public final class TalkPlayer {

    private static final String TAG = "TalkPlayer";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static MediaPlayer player;
    private static String activeUid;
    private static int activeSit;
    private static final Runnable MIC_OFF = () -> mic(false);

    private TalkPlayer() { }

    public static synchronized void play(Context ctx, String uid, int sit, byte[] wav) {
        if (ctx == null || uid == null || wav == null || wav.length < 200) return;
        stop();
        try {
            File f = new File(ctx.getCacheDir(), "talk_" + Math.abs(uid.hashCode()) + ".wav");
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(wav);
                out.flush();
            }

            // Volume multimédia au maximum (le son doit être capté par le micro).
            try {
                AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, max, 0);
                }
            } catch (Throwable ignored) { }

            activeUid = uid;
            activeSit = sit;
            boolean canMic = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED;

            if (canMic) CameraOps.exec(uid, sit, "mic:1"); // active la liaison micro → caméra

            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            player.setDataSource(f.getAbsolutePath());
            player.setOnCompletionListener(mp -> {
                Log.d(TAG, "Message vocal terminé");
                MAIN.postDelayed(TalkPlayer::stop, 900); // laisse le micro transmettre la fin
            });
            player.setOnErrorListener((mp, what, extra) -> {
                Log.e(TAG, "Lecture impossible what=" + what + " extra=" + extra);
                stop();
                return true;
            });
            player.prepare();
            // petit délai : que la liaison micro soit réellement ouverte
            MAIN.postDelayed(() -> {
                try {
                    if (player != null) player.start();
                } catch (Throwable t) {
                    Log.e(TAG, "start", t);
                    stop();
                }
            }, canMic ? 350 : 0);

            // sécurité : coupe le micro après 30 s quoi qu'il arrive
            MAIN.removeCallbacks(MIC_OFF);
            MAIN.postDelayed(MIC_OFF, 30000);
            Log.i(TAG, "Message vocal reçu (" + wav.length + " octets) → lecture");
        } catch (Throwable t) {
            Log.e(TAG, "Lecture message vocal impossible", t);
            stop();
        }
    }

    public static synchronized void stop() {
        MAIN.removeCallbacks(MIC_OFF);
        if (player != null) {
            try { player.stop(); } catch (Throwable ignored) { }
            try { player.release(); } catch (Throwable ignored) { }
            player = null;
        }
        mic(false);
    }

    private static void mic(boolean on) {
        String uid = activeUid;
        int sit = activeSit;
        if (uid != null) CameraOps.exec(uid, sit, on ? "mic:1" : "mic:0");
        if (!on) activeUid = null;
    }
}
