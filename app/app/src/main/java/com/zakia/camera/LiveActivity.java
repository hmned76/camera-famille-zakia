package com.zakia.camera;

import android.Manifest;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import okhttp3.Request;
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
    /** MODE SÛR : une seule commande de flux, comme la version qui fonctionnait.
     *  L'init complète, l'audio et le décodeur H264 natif faisaient planter le SDK. */
    private static final boolean SAFE_VIDEO = true;
    /** v5.5 : retour à la séquence audio native des versions v4.3/v4.4
     *  ((1,9,1) + (1,2,1)), désactivable dans les réglages. Le micro (1,3,1)
     *  reste à l'initiative de l'utilisateur. */
    private static final boolean ENABLE_AUDIO_CAP = false;
    private static final boolean ENABLE_AUDIO_SPEAKER = false;
    private boolean soundEnabled = true;
    private volatile boolean audioStarted = false;
    private volatile long lastAudioResume = 0;
    private int savedMediaVolume = -1; // volume système avant adoucissement du son
    private int qualityIndex = 1; // HD par défaut

    private String uid, name;
    private TextView tvStatus;
    private MyRender myRender;
    private AvcDecoder avcDec;
    private CameraStore store;
    private volatile boolean connected = false;
    private volatile boolean videoStarted = false;
    private volatile int framesReceived = 0;
    private volatile int mjpgFrames = 0;
    private volatile boolean speakerOn = false;
    private volatile boolean micOn = false;
    private volatile boolean lampOn = false;
    private volatile boolean irOn = false;
    /** Vrai numéro de session de CETTE caméra, capturé sur l'événement status=10. */
    private volatile int liveSit = -1;
    /** LE sit de la session qui livre réellement les trames vidéo — la source
     *  la plus fiable pour les commandes (PTZ, lampe, audio, qualité). */
    private volatile int streamSit = -1;
    private float zoomLevel = 1f;
    /** Rotation de l'image (0/90/180/270) — comme YSxLite rotateValue, mémorisée par caméra. */
    private volatile int rotateValue = 180; // ces caméras livrent l'image inversée par défaut
    private android.graphics.Bitmap lastBitmap = null;
    private final Object decHandle = new Object();
    private File snapshotDir;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private ZakiaApp.SdkVideoListener videoListener;
    private ZakiaApp.SdkEventListener sessionListener;
    private Thread videoKeeper;

    /** Commandes envoyées depuis le site (lampe, pavé, message vocal). */
    private final SiteCommands.Handler siteCmdHandler = new SiteCommands.Handler() {
        @Override public void onCommand(String cam, String cmd) {
            CameraOps.exec(uid, sessionOf(), cmd);
        }
        @Override public void onTalk(String cam, byte[] wav) {
            TalkPlayer.play(getApplicationContext(), uid, sessionOf(), wav);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_live);
        uid = getIntent().getStringExtra("uid");
        name = getIntent().getStringExtra("name");
        store = new CameraStore(this);
        soundEnabled = store.soundEnabled();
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

        // capter le VRAI numéro de session de cette caméra : l'événement
        // status=10 le transporte — c'est la seule source fiable (sit≠0 souvent !)
        sessionListener = (devId, session, type, buf, len) -> {
            if (type == 0 && uid != null && uid.equalsIgnoreCase(devId)
                    && buf != null && len >= 4) {
                int s = java.nio.ByteBuffer.wrap(buf)
                        .order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt();
                if (s == 10 && session >= 0) liveSit = session;
            }
        };
        ZakiaApp.addListener(sessionListener);

        qualityIndex = defaultQuality(); // HD en Wi‑Fi, Fluide en 4G/5G
        CrashReporter.mark("Live: ecran ouvert " + uid);
        wireControls();
        connectAndStartVideo();
    }

    /** Qualité par défaut selon le réseau : le HD passe mal par le relais P2P
     *  en 4G/5G, donc on démarre en « Fluide » sur données mobiles (bouton
     *  Qualité toujours disponible pour repasser en HD). */
    private int defaultQuality() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
            android.net.NetworkCapabilities c =
                    cm.getNetworkCapabilities(cm.getActiveNetwork());
            if (c != null && c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) {
                return 1; // HD sur Wi‑Fi (réseau local rapide)
            }
        } catch (Throwable ignored) { }
        return 0; // Fluide en 4G/5G
    }

    /** Correspondance RÉELLE du SDK (extraite de YSxLite touchDirDow) :
     *  0 = bas, 1 = haut, 2 = droite, 3 = gauche, 12 = stop.
     *  (Les constantes « PtzDirction » de la doc sont trompeuses — le code
     *  réel de YSxLite inverse haut/bas et gauche/droite.) */
    /** Bouton PTZ : appui = mouvement (valeur 10 = vitesse, comme les commandes
     *  centre/original d'YSxLite), relâche = stop. */
    private void wireControls() {
        // ---- PTZ : appui = mouvement, relâche = arrêt (comme YSxLite) ----
        ptzHold(R.id.btn_up, 1);
        ptzHold(R.id.btn_down, 0);
        ptzHold(R.id.btn_left, 3);
        ptzHold(R.id.btn_right, 2);

        // ---- Zoom d'affichage (agrandit l'image comme YSxLite) ----
        findViewById(R.id.btn_zoom_in).setOnClickListener(v -> setZoom(zoomLevel * 1.25f));
        findViewById(R.id.btn_zoom_out).setOnClickListener(v -> setZoom(zoomLevel / 1.25f));

        // ---- Rotation de l'image (0/90/180/270) comme YSxLite ----
        final String rotKey = "rot_" + (uid == null ? "" : uid);
        try {
            rotateValue = getSharedPreferences("zakia_live", MODE_PRIVATE).getInt(rotKey, 180);
        } catch (Throwable ignored) { }
        Button rotateBtn = (Button) findViewById(R.id.btn_rotate);
        rotateBtn.setText("🔄" + (rotateValue == 0 ? "" : rotateValue + "°"));
        rotateBtn.setOnClickListener(v -> {
            rotateValue = (rotateValue + 90) % 360;
            rotateBtn.setText("🔄" + (rotateValue == 0 ? "" : rotateValue + "°"));
            getSharedPreferences("zakia_live", MODE_PRIVATE).edit().putInt(rotKey, rotateValue).apply();
            // ré-appliquer immédiatement sur la dernière image affichée
            android.graphics.Bitmap last = lastBitmap;
            if (last != null) showRotated(last);
            toast("Rotation : " + rotateValue + "°");
        });

        // ---- Lampe : éclairage blanc (projecteur) via la commande OFFICIELLE
        //      du SDK « PEER_LIGHTFILL_ONOFF ». Appui long = vision nuit (IR). ----
        Button lampBtn = (Button) findViewById(R.id.btn_lamp);
        lampBtn.setOnClickListener(v -> {
            lampOn = !lampOn;
            if (relayMode) relayCmd("lamp:" + (lampOn ? 1 : 0));
            else cmdLamp(lampOn);
            lampBtn.setPressed(lampOn);
            toast(lampOn ? "💡 Lampe allumée" : "💡 Lampe éteinte");
        });
        lampBtn.setOnLongClickListener(v -> {
            irOn = !irOn;
            if (relayMode) relayCmd("ir:" + (irOn ? 1 : 0));
            else cmdIrCut(irOn);
            toast(irOn ? "🌙 Vision nuit (IR) activée" : "☀️ Vision nuit (IR) désactivée");
            return true;
        });

        // ---- Centre/réinitialisation PTZ : débloque le contrôleur de la caméra
        //      (commande (0,10,10) = CENTER d'YSxLite) ----
        findViewById(R.id.btn_center).setOnClickListener(v -> {
            CrashReporter.mark("Live: recentrage PTZ");
            if (relayMode) {
                relayCmd("center");
                toast("🎯 Recentrage envoyé via la passerelle");
                return;
            }
            cmdPtzSet(0, 10, 10);   // variante valeur 10 (vitesse ?)
            cmdPtzSet(0, 10, 0);    // variante valeur 0
            cmdPtzSet(0, 0, 0);     // variante « home » utilisée par certains modèles
            toast("🎯 Recentrage envoyé — reteste les flèches");
        });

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
            requestVideo();
            toast("Qualité : " + QUALITY_NAMES[qualityIndex]);
        });

        // ---- Capture d'écran ----
        findViewById(R.id.btn_snapshot).setOnClickListener(v -> takeSnapshot());
    }

    /** Bouton PTZ : direction à l'appui (value=0 — la valeur qui fait VRAIMENT
     *  bouger la caméra, testée), STOP au relâchement. */
    private void ptzHold(int viewId, int direction) {
        View btn = findViewById(viewId);
        final android.os.Handler h = new android.os.Handler(Looper.getMainLooper());
        final Runnable[] repeater = {null};
        btn.setOnTouchListener((v, event) -> {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    sendPtzDir(direction);
                    if (repeater[0] != null) h.removeCallbacks(repeater[0]);
                    repeater[0] = new Runnable() {
                        @Override public void run() {
                            if (!v.isPressed()) return;
                            sendPtzDir(direction);
                            h.postDelayed(this, 500);
                        }
                    };
                    h.postDelayed(repeater[0], 500);
                    v.setPressed(true);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (repeater[0] != null) { h.removeCallbacks(repeater[0]); repeater[0] = null; }
                    sendPtzDir(12); // STOP
                    v.setPressed(false);
                    return true;
            }
            return false;
        });
    }

    /** File SÉRIalisée pour les commandes PTZ : si le stop partait avant la
     *  dernière direction (threads parallèles), la caméra repartait sans fin ! */
    private static final java.util.concurrent.ExecutorService PTZ_QUEUE =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    /**
     * COMMANDE PTZ CUSTOM 20553 — fidèle à YSxLite PackCustCmd :
     * en-tête de 12 OCTETS {01 0A, cmd, len+4, FF FF, 00 00 00 00}
     * + charge {type, param, value} en gros-boutiste = 24 octets au total.
     */
    private void cmdPtzSet(int type, int param, int value) {
        if (!connected) return;
        PTZ_QUEUE.execute(() -> {
            try {
                byte[] pkt = new byte[24];
                pkt[0] = 0x01; pkt[1] = 0x0A;                 // CustCmdStart
                pkt[2] = (byte) (20553 >> 8);                 // commande 20553
                pkt[3] = (byte) 20553;
                pkt[4] = 0x00; pkt[5] = 0x10;                 // longueur charge 12+4
                pkt[6] = (byte) 0xFF; pkt[7] = (byte) 0xFF;  // destinataire
                pkt[8] = 0; pkt[9] = 0; pkt[10] = 0; pkt[11] = 0; // fin d'en-tête (12 octets !)
                putIntBE(pkt, 12, type);
                putIntBE(pkt, 16, param);
                putIntBE(pkt, 20, value);
                IlnkApiMgr.CustCmdSend(uid, sessionOf(), pkt);
                Log.d(TAG, "PTZ type=" + type + " param=" + param + " value=" + value + " (24 octets)");
            } catch (Throwable t) {
                Log.e(TAG, "PTZ impossible", t);
            }
        });
    }

    private static void putIntBE(byte[] a, int off, int v) {
        a[off] = (byte) (v >> 24); a[off + 1] = (byte) (v >> 16);
        a[off + 2] = (byte) (v >> 8); a[off + 3] = (byte) v;
    }

    /** Lampe de la caméra — commande OFFICIELLE du SDK :
     *  AV_CMD / PEER_LIGHTFILL_ONOFF (18) avec un IntegerBean 1 = ON, 0 = OFF.
     *  L'ancienne commande « custom 20591 » n'existe pas dans le protocole :
     *  c'est pour ça que la lampe ne réagissait pas. */
    private void cmdLamp(boolean on) {
        if (!connected) return;
        new Thread(() -> {
            try {
                IntegerBean b = new IntegerBean();
                b.setValue(on ? 1 : 0);
                IlnkApiMgr.AsynCmdSend(uid, sessionOf(),
                        IlnkApiMgr.CmdType.AV_CMD,
                        IlnkApiMgr.AvCtrl.PEER_LIGHTFILL_ONOFF, b);
                Log.d(TAG, "Lampe (lightfill) " + (on ? "ON" : "OFF"));
            } catch (Throwable t) {
                Log.e(TAG, "Lampe impossible", t);
            }
        }, "zakia-lamp").start();
    }

    /** Vision nuit : filtre IR (AV_CMD / PEER_IRCUT_ONOFF). */
    private void cmdIrCut(boolean on) {
        if (!connected) return;
        new Thread(() -> {
            try {
                IntegerBean b = new IntegerBean();
                b.setValue(on ? 1 : 0);
                IlnkApiMgr.AsynCmdSend(uid, sessionOf(),
                        IlnkApiMgr.CmdType.AV_CMD,
                        IlnkApiMgr.AvCtrl.PEER_IRCUT_ONOFF, b);
                Log.d(TAG, "IRCUT " + (on ? "ON" : "OFF"));
            } catch (Throwable t) {
                Log.e(TAG, "IRCUT impossible", t);
            }
        }, "zakia-ircut").start();
    }

    /** Active UNIQUEMENT la capacité audio (1,9,1) : nécessaire au micro et à
     *  « Parler ». Le haut-parleur (1,2,1) est laissé à l'utilisateur (bouton)
     *  car il faisait planter le SDK natif sur Android 14. */
    private void enableAudioCap() {
        new Thread(() -> {
            try {
                int sit = sessionOf();
                if (sit < 0) sit = 0;
                CrashReporter.mark("Live: activation capacite micro");
                IntegerBean cap = new IntegerBean();
                cap.setValue(1);
                IlnkApiMgr.AsynCmdSend(uid, sit, 1, 9, cap);
                CrashReporter.mark("Live: capacite micro envoyee");
            } catch (Throwable t) {
                Log.e(TAG, "Activation micro impossible", t);
            }
        }, "zakia-audio-cap").start();
    }

    /** v5.5 : restauration EXACTE de la séquence qui faisait fonctionner le son
     *  en v4.3 / v4.4. Le SDK natif (libvdp.so + OpenSL ES) gère lui-même la
     *  lecture du flux audio une fois la capacité locale (1,9,1) et le
     *  haut-parleur (1,2,1) activés — c'est pour cela que les trames type 6
     *  n'arrivaient jamais à iLnk_DataBlock dans les versions v4.9 → v5.4.
     *  Le micro automatique (1,3,1) n'est PAS envoyé. */
    private void enableAudio() {
        new Thread(() -> {
            try {
                int sit = sessionOf();
                if (sit < 0) sit = 0;
                // v5.7 : SÉQUENCE EXACTE v4.3/v4.4 — UNIQUEMENT (1,9,1) puis
                // (1,2,1). Les commandes (1,7)/(1,6) ajoutées en v5.6 perturbaient
                // le moteur audio natif et coupaient les 2 autres caméras.
                CrashReporter.mark("Live: activation audio capacite");
                IntegerBean cap = new IntegerBean();
                cap.setValue(1);
                IlnkApiMgr.AsynCmdSend(uid, sit, 1, 9, cap);
                Thread.sleep(300);
                IntegerBean spk = new IntegerBean();
                spk.setValue(1);
                IlnkApiMgr.AsynCmdSend(uid, sit, 1, 2, spk);
                speakerOn = true;
                audioStarted = true;
                CameraAudio.enabled = false; // lecture native OpenSL ES, pas d'AudioTrack doublé
                // Adoucir les pics aigus côté Android UNIQUEMENT si le volume
                // média est trop haut (jamais l'augmenter, restauré à la fermeture).
                try {
                    AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                    if (am != null) {
                        int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                        int soft = Math.min(cur, (int) Math.round(max * 0.60));
                        if (soft < cur) {
                            savedMediaVolume = cur;
                            am.setStreamVolume(AudioManager.STREAM_MUSIC, soft, 0);
                        }
                    }
                } catch (Throwable ignored) { }
                CrashReporter.mark("Live: audio active");
            } catch (Throwable t) {
                Log.e(TAG, "Activation audio impossible", t);
            }
        }, "zakia-audio-on").start();
    }

    /** Le gardien vidéo renvoie parfois (1,0,1) après un trou : cela coupe
     *  aussi le flux audio. On renvoie UNIQUEMENT le haut-parleur (1,2,1),
     *  sans (1,9,1) ni (1,6) qui désynchronisent les autres caméras. */
    private void resumeAudioIfNeeded() {
        if (!soundEnabled || !audioStarted || !speakerOn) return;
        long now = System.currentTimeMillis();
        if (now - lastAudioResume < 25000) return;
        lastAudioResume = now;
        new Thread(() -> {
            try {
                int sit = sessionOf();
                if (sit < 0) sit = 0;
                IntegerBean spk = new IntegerBean();
                spk.setValue(1);
                IlnkApiMgr.AsynCmdSend(uid, sit, 1, 2, spk);
                CrashReporter.mark("Live: son relance apres reprise flux");
            } catch (Throwable ignored) { }
        }, "zakia-audio-resume").start();
    }

    /** Haut-parleur / micro : le SDK natif gère l'audio une fois la commande envoyée. */
    private void cmdAudio(boolean on) {
        CrashReporter.mark("Live: bouton haut-parleur " + (on ? "ON" : "OFF"));
        new Thread(() -> {
            try {
                IntegerBean b = new IntegerBean();
                b.setValue(on ? 1 : 0);
                IlnkApiMgr.AsynCmdSend(uid, sessionOf(), 1, 2, b); // haut-parleur
                if (on) audioStarted = true;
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
        applyTransform();
        toast("Zoom : " + String.format(java.util.Locale.ROOT, "%.1f", zoomLevel) + "x");
    }

    /** Rotation et zoom sont ré-appliqués à CHAQUE image : sinon le zoom sautait
     *  dès qu'une nouvelle trameMJPEG remplaçait le bitmap. */
    private void applyTransform() {
        try {
            ImageView iv = findViewById(R.id.iv_mjpg);
            iv.setPivotX(iv.getWidth() / 2f);
            iv.setPivotY(iv.getHeight() / 2f);
            iv.setScaleX(zoomLevel);
            iv.setScaleY(zoomLevel);
        } catch (Throwable ignored) { }
    }

    /** Applique la rotation courante puis affiche (comme YSxLite updateRotate). */
    private void showRotated(android.graphics.Bitmap bmp) {
        if (bmp == null) return;
        ImageView iv = findViewById(R.id.iv_mjpg);
        // L'image du flux est en miroir (demande du 25/12) : on retourne
        // horizontalement l'image affichée pour retrouver la vraie gauche/droite.
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.preScale(-1f, 1f); // miroir horizontal
        if (rotateValue != 0) m.postRotate(rotateValue);
        try {
            android.graphics.Bitmap transformed = android.graphics.Bitmap
                    .createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            iv.setImageBitmap(transformed);
        } catch (Throwable t) {
            iv.setImageBitmap(bmp); // secours : image sans transformation
        }
        applyTransform();
    }

    /** Capture l'image MJPEG courante, la sauvegarde et l'envoie vers Nextcloud. */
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
            String date = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.FRANCE)
                    .format(new java.util.Date());
            String time = new java.text.SimpleDateFormat("HHmmss", java.util.Locale.FRANCE)
                    .format(new java.util.Date());
            File f = new File(snapshotDir, "photo_" + time + ".jpg");
            try (FileOutputStream os = new FileOutputStream(f)) {
                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, os);
            }
            toast("📸 Photo enregistrée — envoi au serveur...");

            // envoi vers Nextcloud : Camera/<caméra>/<date>/photo_HHmmss.jpg
            if (store.ncPass().isEmpty()) {
                toast("📸 Photo gardée dans le téléphone (Nextcloud non configuré)");
                return;
            }
            String remote = PlaybackActivity.safeFolderName(name != null ? name : uid)
                    + "/" + date + "/" + f.getName();
            WebDavClient.uploadWithFallback(store, f, remote, (ok, msg) -> {
                if (ok) toast("✅ Photo envoyée au serveur : " + remote);
                else toast("⚠️ Photo gardée localement (serveur : " + msg + ")");
            });
        } catch (Throwable t) {
            toast("Échec photo : " + t.getMessage());
        }
    }

    /* ================== MODE OBSERVATEUR (direct relayé) ================== */

    private boolean relayMode = false;
    private boolean relayBusy = false;
    private final android.os.Handler relayHandler = new android.os.Handler(Looper.getMainLooper());
    private Runnable relayPoll;

    private void startRelayMode() {
        relayMode = true;
        connected = true;
        videoStarted = false; // pas de flux SDK
        status("Mode observateur — direct via la passerelle…");
        // Les commandes spécifiques au SDK n'ont pas de sens ici.
        findViewById(R.id.btn_speaker).setVisibility(View.GONE);
        findViewById(R.id.btn_mic).setVisibility(View.GONE);
        findViewById(R.id.btn_quality).setVisibility(View.GONE);
        findViewById(R.id.btn_lamp).setVisibility(View.GONE);
        // Le direct relayé : ~2 images/s depuis la passerelle.
        relayPoll = new Runnable() {
            @Override public void run() {
                if (isFinishing() || isDestroyed()) return;
                if (!relayBusy) fetchRelayFrame();
                relayHandler.postDelayed(this, 400);
            }
        };
        relayHandler.post(relayPoll);
    }

    private void fetchRelayFrame() {
        relayBusy = true;
        String url = RelayPusher.publicBaseUrl() + "?action=still_key&key=" + RelayPusher.relayKey()
                + "&cam=" + android.net.Uri.encode(name == null ? uid : name);
        Request r = new Request.Builder().url(url).build();
        RelayPusher.sharedClient().newCall(r).enqueue(new okhttp3.Callback() {
            @Override public void onFailure(okhttp3.Call call, java.io.IOException e) {
                runOnUiThread(() -> status("En attente du direct de la passerelle…"));
                relayBusy = false;
            }
            @Override public void onResponse(okhttp3.Call call, okhttp3.Response resp) {
                try {
                    okio.BufferedSource src = resp.body() != null ? resp.body().source() : null;
                    if (!resp.isSuccessful() || src == null) { relayBusy = false; return; }
                    byte[] jpg = src.readByteArray();
                    if (jpg.length > 200) {
                        android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(jpg, 0, jpg.length);
                        if (bmp != null) runOnUiThread(() -> showRotated(bmp));
                    }
                } catch (Throwable ignored) { } finally {
                    resp.close();
                    relayBusy = false;
                }
            }
        });
    }

    /** Commande PTZ/position via le relais (exécutée par la passerelle). */
    private void relayCmd(String cmd) {
        try {
            String url = RelayPusher.publicBaseUrl() + "?action=cmd_key&key=" + RelayPusher.relayKey()
                    + "&cam=" + android.net.Uri.encode(name == null ? uid : name)
                    + "&cmd=" + android.net.Uri.encode(cmd);
            Request r = new Request.Builder().url(url).build();
            RelayPusher.sharedClient().newCall(r).enqueue(new okhttp3.Callback() {
                @Override public void onFailure(okhttp3.Call call, java.io.IOException e) { }
                @Override public void onResponse(okhttp3.Call call, okhttp3.Response resp) { resp.close(); }
            });
        } catch (Throwable ignored) { }
    }

    /** Flèche PTZ : direct (passerelle) ou via le relais (observateur). */
    private void sendPtzDir(int direction) {
        if (relayMode) relayCmd("ptz:0:" + direction + ":0");
        else cmdPtzSet(0, direction, 0);
    }

    /* ==================================================================== */

    private void connectAndStartVideo() {
        // v6.16 : MODE OBSERVATEUR — si la passerelle est désactivée sur CET
        // appareil, on n'ouvre PAS de flux direct (conflit avec la passerelle) :
        // le direct vient des images relayées par la passerelle, et les
        // commandes PTZ passent par le relais.
        if (store != null && !store.gatewayEnabled()) {
            startRelayMode();
            return;
        }
        if (!ZakiaApp.isSdkReady()) {
            ui.postDelayed(this::connectAndStartVideo, 3000);
            return;
        }
        status("Vérification de la connexion…");
        CrashReporter.mark("Live: verification statut " + uid);
        // Partage la session P2P de l'accueil : jamais de second DevConnect
        StatusBridge.check(uid, (checkedUid, online, code) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            CrashReporter.mark("Live: statut final " + uid + " = " + code);
            if (!online) {
                // v5.2 : la 3e caméra (salon) est parfois annoncée « hors ligne »
                // par le serveur P2P alors que son flux est disponible. On tente
                // donc le flux en direct au lieu de bloquer sur le statut.
                if ("PTZD140081SPMEP".equals(uid)) {
                    connected = true;
                    status("Connexion directe au salon…");
                    MotionRecorderService.suspendedUid = uid;
                    if (store != null && store.autoTrackEnabled()) {
                        toast("ℹ️ Suivi IA actif pendant ce Live (les flèches manuelles restent possibles)");
                    }
                    CrashReporter.mark("Live: salon - flux force malgre statut " + code);
                    startVideo();
                    return;
                }
                connected = false;
                status("Caméra injoignable (état " + code + "). Vérifie le Wi‑Fi/4G et réessaie.");
                return;
            }
            connected = true;
            showPtzHintOnce();
            // dire au service de surveillance : NE PAS gérer ce flux
            // (sinon le Live et le service se battent et la caméra coupe tout)
            MotionRecorderService.suspendedUid = uid;
            if (store != null && store.autoTrackEnabled()) {
                toast("ℹ️ Suivi IA actif pendant ce Live (les flèches manuelles restent possibles)");
            }
            startVideo();
        }));
    }

    private int sessionOf() {
        // le sit de la session qui livre RÉELLEMENT la vidéo = le plus fiable
        if (streamSit >= 0) return streamSit;
        // sinon le sit capté sur l'événement status=10 de cette caméra
        if (liveSit >= 0) return liveSit;
        return StatusBridge.sessionFor(uid);
    }

    /** Le GARDIEN du flux : un seul thread qui (re)demande le flux tant qu'aucune
     *  trame n'arrive, et le redemande si l'image se bloque. Auto-réparateur. */
    private void startVideo() {
        if (videoStarted) return;
        videoStarted = true;
        status("Caméra connectée — démarrage du flux vidéo…");

        videoListener = new ZakiaApp.SdkVideoListener() {
            @Override public void onH264(String devId, int sit, byte[] buf, int len, int frameType, int param) {
                if (SAFE_VIDEO) return; // décodeur natif désactivé : on utilise le MJPEG
                if (!uid.equalsIgnoreCase(devId) || buf == null || len <= 0) return;
                if (sit >= 0) streamSit = sit; // LE sit de la session vidéo réelle
                framesReceived++;
                synchronized (decHandle) {
                    if (avcDec == null) {
                        Log.i(TAG, "Première trame H264 len=" + len);
                        avcDec = new AvcDecoder(uid, sessionOf(), 0, 0);
                        avcDec.setCallback(new AvcDecoder.ICallBack() {
                            @Override public void onDecFrame(String d, int w, int h, byte[] yuv, int a, int b) { }
                            @Override public void onDecFrame(String d, int a, int b, byte[] yuv, int c, int d2, int w, int h) {
                                try {
                                    if (myRender != null && w > 0 && h > 0) {
                                        myRender.writeSample(yuv, w, h);
                                        runOnUiThread(() -> status(""));
                                    }
                                } catch (Throwable ignored) { }
                            }
                        });
                        avcDec.StartDecThread();
                        avcDec.startYuvPrcTh();
                        runOnUiThread(() -> findViewById(R.id.gl_video).setVisibility(View.VISIBLE));
                    }
                    avcDec.putData(buf, frameType, len, param);
                }
            }

            @Override public void onMjpg(String devId, int sit, byte[] jpg, int len) {
                if (!uid.equalsIgnoreCase(devId) || jpg == null || len <= 0) return;
                if (sit >= 0) streamSit = sit; // LE sit de la session vidéo réelle
                framesReceived++;
                RelayPusher.push(name, jpg, len); // relais live pour le site
                SiteCommands.register(name, siteCmdHandler); // commandes du site
                android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(jpg, 0, len);
                if (bmp == null) return; // trame incomplète : ignorer
                if (mjpgFrames == 0) {
                    Log.i(TAG, "Première image MJPEG " + bmp.getWidth() + "x" + bmp.getHeight()
                            + " sit=" + sessionOf());
                    CrashReporter.mark("Live: 1ere image MJPEG recue");
                    runOnUiThread(() -> status(""));
                }
                mjpgFrames++;
                lastBitmap = bmp;
                final android.graphics.Bitmap f = bmp;
                runOnUiThread(() -> showRotated(f));
            }
        };
        ZakiaApp.addVideoListener(videoListener);

        videoKeeper = new Thread(() -> {
            int lastCount = -1;
            int quietRounds = 0;
            while (connected && !isFinishing() && !isDestroyed()) {
                int now = framesReceived;
                if (now != lastCount) {
                    // le flux coule
                    lastCount = now;
                    quietRounds = 0;
                } else {
                    quietRounds++;
                    if (quietRounds >= 3) { // ~9 s sans nouvelle trame
                        quietRounds = 0;
                        // v4.8 : UNIQUEMENT la commande vidéo (jamais l'init
                        // complète ni de reconnexion P2P : c'est ce qui faisait
                        // couper « salle TV »). C'est la méthode YSxLite
                        // onVideoLost : commanders le flux, rien d'autre.
                        Log.w(TAG, "Flux muet (trames=" + now + ", sit=" + sessionOf()
                                + ") → commande vidéo seule");
                        CrashReporter.mark("Live: flux muet - commande video seule");
                        requestVideo();
                        resumeAudioIfNeeded();
                    }
                }
                try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
            }
        }, "zakia-video-keeper");
        videoKeeper.start();
        if (!SAFE_VIDEO) initSequence();
        CrashReporter.mark("Live: demande du flux");
        requestVideo();
        // v5.5 : son natif comme en v4.3/v4.4 (désactivable dans Réglages)
        if (soundEnabled) enableAudio();
    }

    /** Séquence d'initialisation YSxLite — UNE FOIS par connexion (jamais répétée :
     *  re-envoyer ces requêtes perturbe le flux de la caméra). */
    private void initSequence() {
        new Thread(() -> {
            try {
                int sit = sessionOf();
                if (sit < 0) sit = 0;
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
            } catch (Throwable t) {
                Log.e(TAG, "Initialisation impossible", t);
            }
        }, "zakia-video-init").start();
    }

    /** UNE commande de flux (répétable sans risque) — comme YSxLite onVideoLost. */
    private void requestVideo() {
        new Thread(() -> {
            try {
                int sit = sessionOf();
                if (sit < 0) sit = 0;
                // v5.2 : pour le salon, le statut P2P n'arrive pas toujours. Un
                // minimale demande d'état (0,17) force le SDK à ouvrir la session
                // avant la commande de flux — sans audio, donc sans risque.
                if ("PTZD140081SPMEP".equals(uid) && sit == 0) {
                    IlnkApiMgr.AsynCmdSend(uid, 0, 0, 17, null);
                    Thread.sleep(350);
                }
                IntegerBean stream = new IntegerBean();
                // En mode sûr : commande minimale identique à la version stable v3.7.
                stream.setValue(SAFE_VIDEO ? 1 : QUALITY_CODES[qualityIndex]);
                int ret = IlnkApiMgr.SynCmdSend(uid, sit, 1, 0, stream);
                Log.i(TAG, "Flux " + (SAFE_VIDEO ? "stable" : QUALITY_NAMES[qualityIndex])
                        + " ret=" + ret + " sit=" + sit);
                CrashReporter.mark("Live: commande flux envoyee ret=" + ret);
                if (SAFE_VIDEO) return; // ni audio ni init : source du plantage natif
                // CAPACITÉ AUDIO de la session — sans (1,9,1) : pas de son ni de micro
                Thread.sleep(300);
                IntegerBean cap = new IntegerBean();
                cap.setValue(1);
                IlnkApiMgr.AsynCmdSend(uid, sit, 1, 9, cap);
                // haut-parleur ON par défaut (écouter la pièce, comme YSxLite onResume)
                Thread.sleep(200);
                IntegerBean spk = new IntegerBean();
                spk.setValue(1);
                IlnkApiMgr.AsynCmdSend(uid, sit, 1, 2, spk);
                speakerOn = true;
            } catch (Throwable t) {
                Log.e(TAG, "Commande flux impossible", t);
            }
        }, "zakia-video-req").start();
    }

    private void status(String s) { runOnUiThread(() -> tvStatus.setText(s)); }
    private void toast(String s) { runOnUiThread(() -> Toast.makeText(this, s, Toast.LENGTH_SHORT).show()); }

    /** Astuce une seule fois par ouverture : maintiens le bouton pour tourner. */
    private boolean ptzHintShown = false;
    private void showPtzHintOnce() {
        if (!ptzHintShown) {
            ptzHintShown = true;
            runOnUiThread(() -> Toast.makeText(this,
                    "💡 Maintiens ◀▲▼▶ appuyé pour tourner la caméra", Toast.LENGTH_LONG).show());
        }
    }

    @Override
    protected void onDestroy() {
        SiteCommands.unregister(name, siteCmdHandler);
        TalkPlayer.stop();
        CameraAudio.stop(); // ne jamais laisser le son de la caméra en arrière-plan
        if (relayPoll != null) relayHandler.removeCallbacks(relayPoll);
        if (savedMediaVolume >= 0) {
            try {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null) am.setStreamVolume(AudioManager.STREAM_MUSIC, savedMediaVolume, 0);
            } catch (Throwable ignored) { }
            savedMediaVolume = -1;
        }
        super.onDestroy();
        MotionRecorderService.suspendedUid = null; // le service reprend sa surveillance
        if (videoListener != null) ZakiaApp.removeVideoListener(videoListener);
        if (sessionListener != null) ZakiaApp.removeListener(sessionListener);
        if (videoKeeper != null) videoKeeper.interrupt();
        new Thread(() -> {
            try {
                if (videoStarted) {
                    IntegerBean b = new IntegerBean();
                    b.setValue(0);
                    IlnkApiMgr.SynCmdSend(uid, sessionOf(), 1, 0, b); // arrêter le flux
                    if (speakerOn) { IntegerBean s = new IntegerBean(); s.setValue(0); IlnkApiMgr.AsynCmdSend(uid, sessionOf(), 1, 2, s); }
                    if (micOn) { IntegerBean m = new IntegerBean(); m.setValue(0); IlnkApiMgr.AsynCmdSend(uid, sessionOf(), 1, 3, m); }
                    // désactiver la capacité audio de la session (comme YSxLite onPause)
                    IntegerBean c = new IntegerBean(); c.setValue(0);
                    IlnkApiMgr.AsynCmdSend(uid, sessionOf(), 1, 9, c);
                }
                synchronized (decHandle) {
                    if (avcDec != null) { avcDec.StopDecoder(); avcDec = null; }
                }
            } catch (Throwable ignored) { }
        }, "zakia-live-stop").start();
    }
}
