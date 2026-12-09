package com.zakia.camera;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;

import com.ilnk.IlnkApiMgr;
import com.ilnk.bean.AV_ParamSetBean;
import com.ilnk.bean.IntegerBean;
import com.ilnk.utils.AvcDecoder;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Écran Live — mécanique YSxLite complète :
 * 1. session P2P partagée (le gestionnaire SDK entretient la connexion)
 * 2. séquence d'initialisation → commande flux → MJPEG affiché plein écran
 * 3. PTZ par COMMANDE CUSTOM 20553 (type/param/value — comme YSxLite cmdPtzSet)
 * 4. haut-parleur (1,2) / micro (1,3) — le SDK natif gère l'audio
 * 5. qualité Fluite/HD/SD/FHD = codes 255/254/253/252 d'YSxLite
 * 6. zoom d'affichage (comme YSxLite : agrandissement de l'image)
 */
public class LiveActivity extends AppCompatActivity {

    private static final String TAG = "LiveActivity";

    /** Qualités d'YSxLite (mStreamList de LiveSingleAty). */
    private static final int[] QUALITY_CODES = {255, 254, 253, 252};
    private static final String[] QUALITY_NAMES = {"Fluide", "HD", "SD", "FHD"};
    private int qualityIndex = 1; // HD par défaut

    private String uid, name;
    private TextView tvStatus;
    private MyRender myRender;
    private AvcDecoder avcDec;
    private volatile boolean connected = false;
    private volatile boolean videoStarted = false;
    private volatile int framesReceived = 0;
    private volatile int mjpgFrames = 0;
    private volatile boolean speakerOn = false;
    private volatile boolean micOn = false;
    private float zoomLevel = 1f;
    private final Object decHandle = new Object();
    private File snapshotDir;
    private int snapshotIndex = 0;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private ZakiaApp.SdkVideoListener videoListener;
    private Thread videoWatchdog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_live);
        uid = getIntent().getStringExtra("uid");
        name = getIntent().getStringExtra("name");
        TextView title = findViewById(R.id.tv_title);
        title.setText(name != null ? name : (uid != null ? uid : "Live"));
        tvStatus = findViewById(R.id.tv_status);

        // rendu OpenGL (pour un futur flux H264/H265)
        android.opengl.GLSurfaceView glView = findViewById(R.id.gl_video);
        myRender = new MyRender(glView);
        glView.setRenderer(myRender);
        glView.setRenderMode(android.opengl.GLSurfaceView.RENDERMODE_WHEN_DIRTY);
        glView.setVisibility(View.GONE); // le flux actuel est MJPEG

        snapshotDir = getExternalFilesDir("snapshots");
        if (snapshotDir != null && !snapshotDir.exists()) snapshotDir.mkdirs();

        wireControls();
        connectAndStartVideo();
    }

    private void wireControls() {
        // ---- PTZ : appui = mouvement, relâche = arrêt (comme YSxLite) ----
        ptzHold(R.id.btn_up, 0);
        ptzHold(R.id.btn_down, 1);
        ptzHold(R.id.btn_left, 2);
        ptzHold(R.id.btn_right, 3);

        // ---- Zoom d'affichage (agrandit l'image comme YSxLite) ----
        findViewById(R.id.btn_zoom_in).setOnClickListener(v -> setZoom(zoomLevel * 1.25f));
        findViewById(R.id.btn_zoom_out).setOnClickListener(v -> setZoom(zoomLevel / 1.25f));

        // ---- Haut-parleur : écouter le son de la caméra ----
        findViewById(R.id.btn_speaker).setOnClickListener(v -> {
            speakerOn = !speakerOn;
            cmdAudio(speakerOn);
            toast(speakerOn ? "Haut-parleur activé" : "Haut-parleur coupé");
        });

        // ---- Micro : parler à la caméra (nécessite l'autorisation) ----
        findViewById(R.id.btn_mic).setOnClickListener(v -> toggleMic());

        // ---- Qualité Fluite/HD/SD/FHD ----
        Button qualityBtn = (Button) findViewById(R.id.btn_quality);
        qualityBtn.setText(QUALITY_NAMES[qualityIndex]);
        qualityBtn.setOnClickListener(v -> {
            qualityIndex = (qualityIndex + 1) % QUALITY_CODES.length;
            qualityBtn.setText(QUALITY_NAMES[qualityIndex]);
            sendVideoStart();
            toast("Qualité : " + QUALITY_NAMES[qualityIndex]);
        });

        // ---- Capture d'écran ----
        findViewById(R.id.btn_snapshot).setOnClickListener(v -> takeSnapshot());
    }

    /** Bouton PTZ : envoi la direction à l'appui, STOP (12) au relâchement. */
    private void ptzHold(int viewId, int direction) {
        View btn = findViewById(viewId);
        btn.setOnTouchListener((v, event) -> {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    cmdPtzSet(0, direction, 0);
                    v.setPressed(true);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    cmdPtzSet(0, 12, 0); // STOP
                    v.setPressed(false);
                    return true;
            }
            return false;
        });
    }

    /**
     * COMMANDE PTZ CUSTOM 20553 — exactement YSxLite cmdPtzSet :
     * CmdPack.PackCustCmd(20553, PtzCtrlBean) → en-tête {01 0A, cmd, len+4, FF FF}
     * + charge {type, param, value} en gros-boutiste.
     */
    private void cmdPtzSet(int type, int param, int value) {
        if (!connected) return;
        new Thread(() -> {
            try {
                byte[] pkt = new byte[20];
                pkt[0] = 0x01; pkt[1] = 0x0A;                 // CustCmdStart
                pkt[2] = (byte) (20553 >> 8);                 // commande 20553
                pkt[3] = (byte) 20553;
                pkt[4] = 0x00; pkt[5] = 0x10;                 // longueur 12+4
                pkt[6] = (byte) 0xFF; pkt[7] = (byte) 0xFF;  // destinataire
                putIntBE(pkt, 8, type);
                putIntBE(pkt, 12, param);
                putIntBE(pkt, 16, value);
                IlnkApiMgr.CustCmdSend(uid, sessionOf(), pkt);
                Log.d(TAG, "PTZ type=" + type + " param=" + param + " value=" + value);
            } catch (Throwable t) {
                Log.e(TAG, "PTZ impossible", t);
            }
        }, "zakia-ptz").start();
    }

    private static void putIntBE(byte[] a, int off, int v) {
        a[off] = (byte) (v >> 24); a[off + 1] = (byte) (v >> 16);
        a[off + 2] = (byte) (v >> 8); a[off + 3] = (byte) v;
    }

    /** Haut-parleur / micro : le SDK natif gère l'audio une fois la commande envoyée. */
    private void cmdAudio(boolean on) {
        new Thread(() -> {
            try {
                IntegerBean b = new IntegerBean();
                b.setValue(on ? 1 : 0);
                IlnkApiMgr.AsynCmdSend(uid, sessionOf(), 1, 2, b); // haut-parleur
            } catch (Throwable t) {
                Log.e(TAG, "Haut-parleur impossible", t);
            }
        }, "zakia-audio").start();
    }

    private void toggleMic() {
        if (micOn) {
            micOn = false;
            cmdMic(false);
            toast("Micro coupé");
            return;
        }
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.RECORD_AUDIO}, 77);
            return;
        }
        micOn = true;
        cmdMic(true);
        toast("Micro activé — parle !");
    }

    private void cmdMic(boolean on) {
        new Thread(() -> {
            try {
                IntegerBean b = new IntegerBean();
                b.setValue(on ? 1 : 0);
                IlnkApiMgr.AsynCmdSend(uid, sessionOf(), 1, 3, b); // micro
            } catch (Throwable t) {
                Log.e(TAG, "Micro impossible", t);
            }
        }, "zakia-mic").start();
    }

    @Override
    public void onRequestPermissionsResult(int req, @NonNull String[] perms, @NonNull int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req == 77 && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            micOn = true;
            cmdMic(true);
            toast("Micro activé — parle !");
        }
    }

    /** Zoom d'affichage : agrandit l'image autour du centre. */
    private void setZoom(float z) {
        zoomLevel = Math.max(1f, Math.min(5f, z));
        ImageView iv = findViewById(R.id.iv_mjpg);
        iv.setScaleX(zoomLevel);
        iv.setScaleY(zoomLevel);
    }

    /** Capture l'image MJPEG courante dans les fichiers de l'app. */
    private void takeSnapshot() {
        ImageView iv = findViewById(R.id.iv_mjpg);
        android.graphics.Bitmap bmp = null;
        try {
            iv.setDrawingCacheEnabled(true);
            bmp = android.graphics.Bitmap.createBitmap(iv.getDrawingCache());
            iv.setDrawingCacheEnabled(false);
        } catch (Throwable ignored) { }
        if (bmp == null) { toast("Aucune image à capturer"); return; }
        try {
            File f = new File(snapshotDir,
                    "photo_" + System.currentTimeMillis() + ".jpg");
            try (FileOutputStream os = new FileOutputStream(f)) {
                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, os);
            }
            toast("📸 Photo enregistrée : " + f.getName());
        } catch (Throwable t) {
            toast("Échec photo : " + t.getMessage());
        }
    }

    private void connectAndStartVideo() {
        if (!ZakiaApp.isSdkReady()) {
            ui.postDelayed(this::connectAndStartVideo, 3000);
            return;
        }
        status("Vérification de la connexion…");
        // Partage la session P2P de l'accueil : jamais de second DevConnect
        StatusBridge.check(uid, (checkedUid, online, code) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (!online) {
                connected = false;
                status("Caméra injoignable (état " + code + "). Vérifie le Wi‑Fi/4G et réessaie.");
                return;
            }
            connected = true;
            startVideo();
        }));
    }

    private int sessionOf() { return StatusBridge.sessionFor(uid); }

    private void startVideo() {
        if (videoStarted) return;
        videoStarted = true;
        status("Caméra connectée — démarrage du flux vidéo…");

        videoListener = new ZakiaApp.SdkVideoListener() {
            @Override public void onH264(String devId, int sit, byte[] buf, int len, int frameType, int param) {
                if (!uid.equalsIgnoreCase(devId) || buf == null || len <= 0) return;
                framesReceived++;
                synchronized (decHandle) {
                    if (avcDec == null) {
                        Log.i(TAG, "Première trame H264 len=" + len);
                        avcDec = new AvcDecoder(uid, sessionOf(), 0, 0);
                        avcDec.setCallback(new AvcDecoder.ICallBack() {
                            @Override public void onDecFrame(String d, int w, int h, byte[] yuv, int a, int b) { }
                            @Override public void onDecFrame(String d, int a, int b, byte[] yuv, int c, int d2, int w, int h) {
                                if (myRender != null && w > 0 && h > 0) {
                                    myRender.writeSample(yuv, w, h);
                                    runOnUiThread(() -> status(""));
                                }
                            }
                        });
                        avcDec.StartDecThread();
                        avcDec.startYuvPrcTh();
                        runOnUiThread(() -> findViewById(R.id.gl_video).setVisibility(View.VISIBLE));
                    }
                    avcDec.putData(buf, frameType, len, param);
                }
            }

            @Override public void onMjpg(String devId, byte[] jpg, int len) {
                if (!uid.equalsIgnoreCase(devId) || jpg == null || len <= 0) return;
                framesReceived++;
                android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(jpg, 0, len);
                if (bmp == null) return;
                if (mjpgFrames == 0) {
                    Log.i(TAG, "Première image MJPEG " + bmp.getWidth() + "x" + bmp.getHeight());
                    runOnUiThread(() -> status(""));
                }
                mjpgFrames++;
                runOnUiThread(() -> ((ImageView) findViewById(R.id.iv_mjpg)).setImageBitmap(bmp));
            }
        };
        ZakiaApp.addVideoListener(videoListener);
        sendVideoStart();
        startVideoWatchdog();
    }

    /** Séquence d'initialisation YSxLite puis commande de flux avec la qualité choisie. */
    private void sendVideoStart() {
        new Thread(() -> {
            try {
                int sit = sessionOf();
                IlnkApiMgr.AsynCmdSend(uid, sit, 0, 17, null);   // statut appareil
                Thread.sleep(250);
                IlnkApiMgr.AsynCmdSend(uid, sit, 1, 5, null);    // paramètres vidéo
                Thread.sleep(250);
                IlnkApiMgr.AsynCmdSend(uid, sit, 1, 7, null);    // paramètres audio
                Thread.sleep(250);
                IlnkApiMgr.AsynCmdSend(uid, sit, 0, 1, null);    // paramètres exploitant
                Thread.sleep(250);
                IlnkApiMgr.AsynCmdSend(uid, sit, 1, 6, new AV_ParamSetBean(6, 230)); // sortie audio
                Thread.sleep(400);

                IntegerBean stream = new IntegerBean();
                stream.setValue(QUALITY_CODES[qualityIndex]);
                int ret = IlnkApiMgr.SynCmdSend(uid, sit, 1, 0, stream);
                Log.i(TAG, "Flux qualité=" + QUALITY_NAMES[qualityIndex]
                        + " (" + QUALITY_CODES[qualityIndex] + ") ret=" + ret + " sit=" + sit);
                runOnUiThread(() -> status("Flux " + QUALITY_NAMES[qualityIndex]
                        + " demandé — attente de la première image…"));
            } catch (Throwable t) {
                Log.e(TAG, "Démarrage du flux impossible", t);
            }
        }, "zakia-video-start").start();
    }

    /** Surveille le flux : si l'image se bloque > 8 s, redemande le flux. */
    private void startVideoWatchdog() {
        videoWatchdog = new Thread(() -> {
            int last = 0;
            while (!isFinishing() && !isDestroyed() && connected) {
                try { Thread.sleep(8000); } catch (InterruptedException e) { return; }
                int now = framesReceived;
                if (now == last && videoStarted) {
                    Log.w(TAG, "Flux bloqué (" + now + " trames) → redemande le flux");
                    sendVideoStart();
                }
                last = now;
            }
        }, "zakia-video-watchdog");
        videoWatchdog.start();
    }

    private void status(String s) { runOnUiThread(() -> tvStatus.setText(s)); }
    private void toast(String s) { runOnUiThread(() -> Toast.makeText(this, s, Toast.LENGTH_SHORT).show()); }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (videoListener != null) ZakiaApp.removeVideoListener(videoListener);
        if (videoWatchdog != null) videoWatchdog.interrupt();
        new Thread(() -> {
            try {
                if (connected) {
                    IntegerBean b = new IntegerBean();
                    b.setValue(0);
                    IlnkApiMgr.SynCmdSend(uid, sessionOf(), 1, 0, b); // arrêter le flux
                    if (speakerOn) { IntegerBean s = new IntegerBean(); s.setValue(0); IlnkApiMgr.AsynCmdSend(uid, sessionOf(), 1, 2, s); }
                    if (micOn) { IntegerBean m = new IntegerBean(); m.setValue(0); IlnkApiMgr.AsynCmdSend(uid, sessionOf(), 1, 3, m); }
                }
                synchronized (decHandle) {
                    if (avcDec != null) { avcDec.StopDecoder(); avcDec = null; }
                }
            } catch (Throwable ignored) { }
        }, "zakia-live-stop").start();
    }
}
