package com.zakia.camera;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import com.ilnk.IlnkApiMgr;
import com.ilnk.bean.AV_ParamSetBean;
import com.ilnk.bean.IntegerBean;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ENREGISTREMENT SUR DÉTECTION DE MOUVEMENT (le « reste à faire n°2 » du projet) :
 * - surveille le flux MJPEG de chaque caméra (session P2P du gestionnaire)
 * - détection de mouvement par comparaison d'images (MotionDetector)
 * - clip MP4 H.264 d'environ 15 s → upload automatique Nextcloud
 *   Camera/<nom caméra>/<date>/clip_HHmmss.mp4
 * - service au premier plan : continue quand l'app est fermée.
 */
public class MotionRecorderService extends Service {

    private static final String TAG = "MotionRecorder";
    private static final int CLIP_MS = 15000;      // durée du clip après détection
    private static final int COOLDOWN_MS = 30000;  // pause entre deux clips
    public static final int FPS = 3;              // cadence des caméras PTZD

    /** Une surveillance par caméra. */
    static class Watch {
        final String uid, name;
        final MotionDetector detector = new MotionDetector();
        final List<byte[]> clipFrames = new ArrayList<>();
        volatile boolean recording = false;
        volatile long recordStart = 0;
        volatile long lastClipEnd = 0;
        volatile int frames = 0;
        volatile int streamSit = -1; // sit de la session qui livre les trames
        volatile int lastCheck = 0;
        volatile int muteCycles = 0; // cycles du watchdog sans nouvelle trame
        volatile boolean initialized = false;
        volatile long lastLivePush = 0;
        volatile long lastPersonPtzAt = 0;
        volatile long lastPersonSeenAt = 0;
        volatile long lastPersonLogAt = 0;
        volatile float lastPersonX = 0.5f, lastPersonY = 0.5f;
        volatile int personConfirmations = 0;
        volatile int lastPulsedDir = -1;
        volatile float lastPulsedErr = 1f;
        volatile int futileCount = 0;
        volatile long futilePauseUntil = 0;
        volatile long lastPersonFrameAt = 0;
        volatile long lastMotionAt = 0;
        volatile PersonTracker personTracker;
        volatile long lastReconnectAt = 0; // anti surchauffe : pas de reconnexion complète en boucle
        volatile long lastRecheckAt = 0;   // idem pour le watchdog interne
        volatile SiteCommands.Handler siteHandler;
        volatile com.ilnk.utils.AvcDecoder avcDec;
        volatile boolean decoderReady = false;
        Watch(String uid, String name) { this.uid = uid; this.name = name; }
    }

    private final Map<String, Watch> watches = new ConcurrentHashMap<>();
    private ZakiaApp.SdkVideoListener listener;
    private CameraStore store;
    private static volatile boolean running = false;
    private boolean fgOk = false;
    private static final java.util.Set<String> ACTIVE_RECORDINGS = ConcurrentHashMap.newKeySet();
    private static final java.util.Set<String> ACTIVE_UPLOADS = ConcurrentHashMap.newKeySet();
    private static final Map<String, Long> LAST_FRAME_AT = new ConcurrentHashMap<>();

    /** Caméra actuellement regardée en Live : le service ne doit PAS gérer son
     *  flux (sinon le Live et le service se battent et la caméra coupe tout). */
    public static volatile String suspendedUid = null;

    private static String stateKey(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    public static boolean isRunning() { return running; }
    public static boolean isRecording(String name) { return ACTIVE_RECORDINGS.contains(stateKey(name)); }
    public static boolean isUploading(String name) { return ACTIVE_UPLOADS.contains(stateKey(name)); }
    /** Âge de la dernière trame reçue, Long.MAX_VALUE si aucun flux récent. */
    public static long frameAgeMs(String name) {
        Long at = LAST_FRAME_AT.get(stateKey(name));
        return at == null ? Long.MAX_VALUE : Math.max(0, System.currentTimeMillis() - at);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        store = new CameraStore(this);
        try {
            startForeground(1, buildNotification("Surveillance des mouvements active"));
            fgOk = true;
        } catch (Throwable t) {
            // Android 14 refuse parfois le FGS (permission microphone/service).
            // Mieux vaut arrêter la surveillance que faire tomber toute l'app.
            android.util.Log.e("MotionRecorderService", "FGS refusé", t);
            stopSelf();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!fgOk) { stopSelf(); return START_NOT_STICKY; }
        running = true;
        startWatching();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        ACTIVE_RECORDINGS.clear();
        ACTIVE_UPLOADS.clear();
        LAST_FRAME_AT.clear();
        for (Watch w : watches.values()) {
            if (w.personTracker != null) {
                w.personTracker.close();
                w.personTracker = null;
            }
        }
        if (listener != null) ZakiaApp.removeVideoListener(listener);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    private void startWatching() {
        // une surveillance par caméra P2P connue
        for (CameraStore.Cam c : store.list()) {
            if (!CameraStore.isP2pUid(c.uid)) continue;
            watches.putIfAbsent(c.uid.toUpperCase(), new Watch(c.uid, c.name));
            RelayPusher.seedKnown(c.name); // pour recevoir reconnect/cmd même sans image
        }
        Log.i(TAG, "Surveillance de " + watches.size() + " caméra(s)");

        // v6.14 : importer automatiquement la photo de maman déposée sur le
        // relais (une tentative par démarrage du service, si aucune référence
        // n'existe encore et que l'accord est donné).
        if (!store.hasMotherReference() && store.motherConsent()) {
            MotherPhotoImport.maybeImport(getApplicationContext(), store,
                    (ok, msg) -> Log.i(TAG, "Import photo maman : "
                            + (ok ? "SUCCÈS ✓ " : msg)));
        }

        // Commandes du site (lampe, position, message vocal) : un gestionnaire
        // par caméra, avec la session vidéo courante.
        for (final Watch w : watches.values()) {
            w.siteHandler = new SiteCommands.Handler() {
                @Override public void onCommand(String cam, String cmd) {
                    // Le site a vu l'image se figer : on réagit tout de suite, mais
                    // SANS refaire une reconnexion complète en boucle (surchauffe).
                    if ("reconnect".equals(cmd)) {
                        long now = System.currentTimeMillis();
                        long since = now - w.lastReconnectAt;
                        w.lastReconnectAt = now;
                        RelayPusher.forceWanted(); // le site regarde : pousse les images dès que possible
                        if (since >= 45000) {
                            Log.w(TAG, "Site : image figée → reconnexion P2P de « " + w.name + " »");
                            w.initialized = false;
                            w.streamSit = -1;
                            w.muteCycles = 0;
                            StatusBridge.recheck(w.uid, (uid, online, code) -> {
                                if (online && !uid.equalsIgnoreCase(suspendedUid)) startStream(w);
                            });
                        } else {
                            // tentative légère : commande vidéo seule (pas d'init complète)
                            Log.w(TAG, "Site : image figée → relance vidéo de « " + w.name + " »");
                            startStream(w);
                        }
                        return;
                    }
                    int sit = w.streamSit >= 0 ? w.streamSit : StatusBridge.sessionFor(w.uid);
                    if (sit < 0) sit = 0;
                    CameraOps.exec(w.uid, sit, cmd);
                }
                @Override public void onTalk(String cam, byte[] wav) {
                    int sit = w.streamSit >= 0 ? w.streamSit : StatusBridge.sessionFor(w.uid);
                    if (sit < 0) sit = 0;
                    TalkPlayer.play(getApplicationContext(), w.uid, sit, wav);
                }
            };
            SiteCommands.register(w.name, w.siteHandler);
        }

        // démarrer le flux de chaque caméra (session partagée du gestionnaire)
        for (Watch w : watches.values()) {
            StatusBridge.check(w.uid, (uid, online, code) -> {
                if (online && !w.uid.equalsIgnoreCase(suspendedUid)) startStream(w);
            });
        }

        // écoute des trames H264 ET MJPEG de toutes les caméras
        listener = new ZakiaApp.SdkVideoListener() {
            @Override public void onH264(String devId, int sit, byte[] buf, int len, int frameType, int param) {
                Watch w = watches.get(devId.toUpperCase());
                if (w == null || buf == null || len <= 0) return;
                if (sit >= 0) w.streamSit = sit;
                handleH264Frame(w, buf, len);
            }

            @Override public void onMjpg(String devId, int sit, byte[] jpg, int len) {
                Watch w = watches.get(devId.toUpperCase());
                if (w == null || jpg == null || len <= 0) return;
                if (sit >= 0) w.streamSit = sit;
                handleFrame(w, jpg, len);
            }
        };
        ZakiaApp.addVideoListener(listener);

        // watchdog : si une caméra ne livre plus de trames, redemander son flux,
        // puis RECONNECTER la session P2P si elle reste muette (redémarrage de
        // l'app, perte Wi‑Fi, caméra débranchée/rebranchée…).
        // (SAUF si elle est en train d'être regardée en Live)
        new Thread(() -> {
            while (running) {
                try { Thread.sleep(12000); } catch (InterruptedException e) { return; }
                for (Watch w : watches.values()) {
                    if (w.uid.equalsIgnoreCase(suspendedUid)) { // Live ouvert dessus
                        w.lastCheck = w.frames;
                        w.muteCycles = 0;
                        continue;
                    }
                    int now = w.frames;
                    if (now == w.lastCheck) {
                        w.muteCycles++;
                        if (w.muteCycles < 2) {
                            Log.w(TAG, "Flux muet pour « " + w.name + " » → redemande le flux");
                            startStream(w);
                        } else {
                            w.muteCycles = 0;
                            long nowMs = System.currentTimeMillis();
                            if (nowMs - w.lastRecheckAt < 30000) {
                                // pas plus d'une reconnexion complète toutes les 30 s
                                // (sinon le téléphone chauffe à refaire des sessions P2P en boucle)
                                Log.w(TAG, "Toujours muet pour « " + w.name + " » → relance vidéo (reconnexion limitée)");
                                startStream(w);
                            } else {
                                w.lastRecheckAt = nowMs;
                                Log.w(TAG, "Toujours muet pour « " + w.name + " » → RECONNEXION P2P");
                                w.initialized = false; // nouvelle session = init complète
                                w.streamSit = -1;
                                StatusBridge.recheck(w.uid, (uid, online, code) -> {
                                    if (online && !uid.equalsIgnoreCase(suspendedUid)) startStream(w);
                                });
                            }
                        }
                    } else {
                        w.muteCycles = 0;
                    }
                    w.lastCheck = now;
                }
            }
        }, "motion-watchdog").start();
    }

    /** Ouvre le flux vidéo de la caméra : init COMPLÈTE la première fois,
     *  puis commande seule (l'init répétée casse le flux — leçon du Live). */
    private void startStream(Watch w) {
        new Thread(() -> {
            try {
                int sit = w.streamSit >= 0 ? w.streamSit : StatusBridge.sessionFor(w.uid);
                if (sit < 0) sit = 0;
                if (!w.initialized) {
                    w.initialized = true;
                    IlnkApiMgr.AsynCmdSend(w.uid, sit, 0, 17, null);
                    Thread.sleep(250);
                    IlnkApiMgr.AsynCmdSend(w.uid, sit, 1, 5, null);
                    Thread.sleep(250);
                    IlnkApiMgr.AsynCmdSend(w.uid, sit, 1, 7, null);
                    Thread.sleep(250);
                    IlnkApiMgr.AsynCmdSend(w.uid, sit, 0, 1, null);
                    Thread.sleep(250);
                    IlnkApiMgr.AsynCmdSend(w.uid, sit, 1, 6, new AV_ParamSetBean(6, 230));
                    Thread.sleep(400);
                }
                IntegerBean stream = new IntegerBean();
                stream.setValue(255); // flux fluide : suffisant pour la détection
                IlnkApiMgr.SynCmdSend(w.uid, sit, 1, 0, stream);
                Log.i(TAG, "Flux de surveillance ouvert pour " + w.name + " (sit=" + sit + ")");
            } catch (Throwable t) {
                Log.e(TAG, "Ouverture flux " + w.name, t);
            }
        }, "motion-stream-" + w.uid).start();
    }

    private void handleFrame(Watch w, byte[] jpg, int len) {
        LAST_FRAME_AT.put(stateKey(w.name), System.currentTimeMillis());
        // relais live pour le site : envoyer les images en continu (~3/s)
        RelayPusher.push(w.name, jpg, len);
        long nowIa = System.currentTimeMillis();
        if (shouldFeedIa(w, nowIa)) {
            w.lastPersonFrameAt = nowIa;
            updatePersonTracker(w, jpg, len);
        }
        // (ré)enregistre le gestionnaire de commandes du site : le Live peut
        // l'avoir remplacé puis libéré en se fermant.
        if (w.siteHandler != null) SiteCommands.register(w.name, w.siteHandler);

        // détection à ~3 fps max (le flux va jusqu'à 10 fps — inutile de tout analyser)
        w.frames++;
        if (w.frames % 3 != 0) return;
        long now = System.currentTimeMillis();

        // aperçu LIVE sur le site : pousser la dernière image toutes les 30 s
        if (now - w.lastLivePush > 30000) {
            w.lastLivePush = now;
            final byte[] push = jpg.clone();
            final String safeName = PlaybackActivity.safeFolderName(w.name);
            new Thread(() -> {
                try {
                    if (store.ncPass().isEmpty()) { Log.w(TAG, "live push: Nextcloud non configuré"); return; }
                    File tmp = new File(getCacheDir(), "live_" + w.uid.replaceAll("[^A-Za-z0-9]", "") + ".jpg");
                    try (java.io.FileOutputStream os = new java.io.FileOutputStream(tmp)) {
                        os.write(push, 0, push.length);
                    }
                    WebDavClient.uploadWithFallback(store, tmp, safeName + "/apercu.jpg", (ok, msg) ->
                            Log.i(TAG, "live push " + safeName + " : " + (ok ? "OK" : "ÉCHEC " + msg)));
                } catch (Throwable t) {
                    Log.w(TAG, "live push erreur : " + t);
                }
            }, "motion-livepush-" + w.uid).start();
        }

        // image réduite en gris pour la détection
        int[] gray = decodeGrayJpeg(jpg, len);
        if (gray == null) return;
        boolean motion = w.detector.feed(gray);
        if (w.frames % 30 == 0) {
            Log.d(TAG, "« " + w.name + " » score mouvement=" + w.detector.getLastScore());
        }
        if (motion) w.lastMotionAt = now;

        if (motion && !w.recording
                && now - w.lastClipEnd > COOLDOWN_MS) {
            w.recording = true;
            w.recordStart = now;
            ACTIVE_RECORDINGS.add(stateKey(w.name));
            w.clipFrames.clear();
            Log.i(TAG, "MOUVEMENT détecté sur « " + w.name + " » (score="
                    + w.detector.getLastScore() + ") → enregistrement");
        }

        if (w.recording) {
            synchronized (w.clipFrames) { w.clipFrames.add(jpg.clone()); }
            if (now - w.recordStart >= CLIP_MS) {
                w.recording = false;
                w.lastClipEnd = now;
                ACTIVE_RECORDINGS.remove(stateKey(w.name));
                w.detector.reset(); // la nouvelle position devient la référence
                saveAndUpload(w);
            }
        }
    }

    /** Faut-il nourrir l'IA maintenant ? Cadence rapide quand ça bouge
     *  (suivi réactif), lente sinon (économie batterie/chaleur) : 1 analyse
     *  toutes les 5 s suffit quand personne ne bouge. */
    private boolean shouldFeedIa(Watch w, long now) {
        if (store == null || !store.autoTrackEnabled()) return false;
        boolean motionRecent = now - w.lastMotionAt < 3000;
        long min = motionRecent ? 300 : 5000;
        return now - w.lastPersonFrameAt >= min;
    }

    /** Traite une trame H264 : décode en YUV, détection mouvement, enregistrement. */
    private void handleH264Frame(Watch w, byte[] h264, int len) {
        // initialiser le décodeur si nécessaire
        if (w.avcDec == null) {
            try {
                if (com.ilnk.utils.IlnkUtils.IsSupportAvcCodec()) {
                    w.avcDec = new com.ilnk.utils.AvcDecoder(w.uid, 0, 0, 0);
                    w.avcDec.setCallback(new com.ilnk.utils.AvcDecoder.ICallBack() {
                        @Override public void onDecFrame(String s, int sit, int stream, byte[] yuv, int w2, int h2) { }
                        @Override public void onDecFrame(String s, int sit, int stream, byte[] yuv, int w2, int h2, int srcSize, int srcPts) {
                            if (yuv == null || w2 <= 0 || h2 <= 0) return;
                            Watch watch = watches.get(s.toUpperCase());
                            if (watch == null) return;
                            processYuvFrame(watch, yuv, w2, h2);
                        }
                    });
                    w.decoderReady = true;
                    Log.i(TAG, "Décodeur H264 prêt pour " + w.name);
                }
            } catch (Throwable t) {
                Log.e(TAG, "Init décodeur H264 " + w.name, t);
            }
        }
        if (w.avcDec != null) {
            try {
                w.avcDec.putData(h264, 0, len, 0);
            } catch (Throwable t) {
                Log.w(TAG, "putData H264 " + w.name + " : " + t);
            }
        }
        // relais + compteur (comme handleFrame)
        LAST_FRAME_AT.put(stateKey(w.name), System.currentTimeMillis());
        w.frames++;
        RelayPusher.push(w.name, h264, len);
    }

    /** Traite une trame YUV décodée : détection mouvement + enregistrement. */
    private void processYuvFrame(Watch w, byte[] yuv, int w2, int h2) {
        // relais live toutes les 30 s
        long now = System.currentTimeMillis();
        if (now - w.lastLivePush > 30000) {
            w.lastLivePush = now;
            // convertir YUV → JPEG pour le push live
            try {
                android.graphics.YuvImage yuvImg = new android.graphics.YuvImage(
                        yuv, android.graphics.ImageFormat.NV21, w2, h2, null);
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                yuvImg.compressToJpeg(new android.graphics.Rect(0, 0, w2, h2), 70, bos);
                final byte[] jpeg = bos.toByteArray();
                final String safeName = PlaybackActivity.safeFolderName(w.name);
                new Thread(() -> {
                    try {
                        if (store.ncPass().isEmpty()) return;
                        File tmp = new File(getCacheDir(), "live_" + w.uid.replaceAll("[^A-Za-z0-9]", "") + ".jpg");
                        try (java.io.FileOutputStream os = new java.io.FileOutputStream(tmp)) { os.write(jpeg); }
                        WebDavClient.uploadWithFallback(store, tmp, safeName + "/apercu.jpg", (ok, msg) -> { });
                    } catch (Throwable ignored) { }
                }, "motion-livepush-" + w.uid).start();
            } catch (Throwable ignored) { }
        }

        // Soumettre au détecteur IA avant la décimation partagée des compteurs
        // H264/YUV : cadence adaptative — rapide quand ça bouge (suivi réactif),
        // ~1 analyse / 5 s sinon (économie batterie/chaleur).
        if (shouldFeedIa(w, now)) {
            w.lastPersonFrameAt = now;
            try {
                android.graphics.YuvImage img = new android.graphics.YuvImage(
                        yuv, android.graphics.ImageFormat.NV21, w2, h2, null);
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                img.compressToJpeg(new android.graphics.Rect(0, 0, w2, h2), 65, bos);
                byte[] jpeg = bos.toByteArray();
                updatePersonTracker(w, jpeg, jpeg.length);
            } catch (Throwable t) {
                Log.w(TAG, "Préparation image IA impossible « " + w.name + " »", t);
            }
        }

        // détection de mouvement à ~3 fps max
        w.frames++;
        if (w.frames % 3 != 0) return;

        // convertir YUV → gris (juste le plan Y, redimensionné pour le détecteur)
        int[] gray = new int[MotionDetector.W_FIX * MotionDetector.H_FIX];
        for (int y = 0; y < MotionDetector.H_FIX; y++) {
            for (int x = 0; x < MotionDetector.W_FIX; x++) {
                int srcX = x * w2 / MotionDetector.W_FIX;
                int srcY = y * h2 / MotionDetector.H_FIX;
                gray[y * MotionDetector.W_FIX + x] = yuv[srcY * w2 + srcX] & 0xFF;
            }
        }
        boolean motion = w.detector.feed(gray);
        if (w.frames % 30 == 0) {
            Log.d(TAG, "« " + w.name + " » score mouvement=" + w.detector.getLastScore());
        }
        if (motion) w.lastMotionAt = now;

        if (motion && !w.recording && now - w.lastClipEnd > COOLDOWN_MS) {
            w.recording = true;
            w.recordStart = now;
            ACTIVE_RECORDINGS.add(stateKey(w.name));
            w.clipFrames.clear();
            Log.i(TAG, "MOUVEMENT détecté sur « " + w.name + " » → enregistrement");
        }

        if (w.recording) {
            // convertir YUV → JPEG et stocker
            try {
                android.graphics.YuvImage yuvImg = new android.graphics.YuvImage(
                        yuv, android.graphics.ImageFormat.NV21, w2, h2, null);
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                yuvImg.compressToJpeg(new android.graphics.Rect(0, 0, w2, h2), 70, bos);
                synchronized (w.clipFrames) { w.clipFrames.add(bos.toByteArray()); }
            } catch (Throwable ignored) { }
            if (now - w.recordStart >= CLIP_MS) {
                w.recording = false;
                w.lastClipEnd = now;
                ACTIVE_RECORDINGS.remove(stateKey(w.name));
                w.detector.reset();
                saveAndUpload(w);
            }
        }
    }

    /** Décode un JPEG en grille de gris pour la détection mouvement. */
    private static int[] decodeGrayJpeg(byte[] jpg, int len) {
        try {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = 16;
            android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeByteArray(jpg, 0, len, o);
            if (b == null) return null;
            android.graphics.Bitmap small = android.graphics.Bitmap.createScaledBitmap(b, MotionDetector.W_FIX, MotionDetector.H_FIX, true);
            if (small == null) { b.recycle(); return null; }
            int[] px = new int[small.getWidth() * small.getHeight()];
            small.getPixels(px, 0, small.getWidth(), 0, 0, small.getWidth(), small.getHeight());
            int[] gray = new int[px.length];
            for (int i = 0; i < px.length; i++) {
                int p = px[i];
                gray[i] = ((p & 0xFF) * 299 + ((p >> 8) & 0xFF) * 587 + ((p >> 16) & 0xFF) * 114) / 1000;
            }
            if (b != small) small.recycle();
            b.recycle();
            return gray;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Détecte une personne (IA embarquée) dans les images et pilote son centre.
     *  Fonctionne aussi pendant le Live (choix v6.9.2) : seule la gestion du
     *  flux reste suspendue via suspendedUid, pas les corrections PTZ. */
    private void updatePersonTracker(Watch w, byte[] jpg, int len) {
        if (!running || store == null || !store.autoTrackEnabled()
                || !isPtzTestCamera(w)) {
            if (w.personTracker != null) {
                w.personTracker.close();
                w.personTracker = null;
            }
            return;
        }
        if (w.personTracker == null) {
            synchronized (w) {
                if (w.personTracker == null) {
                    try {
                        w.personTracker = new PersonTracker(getApplicationContext(), w.name,
                                (x, y, score, area, motherMatched) -> steerToPerson(w, x, y, score, area, motherMatched));
                        Log.i(TAG, "Détecteur IA de personnes prêt pour « " + w.name + " »");
                    } catch (Throwable t) {
                        Log.e(TAG, "Initialisation du détecteur IA impossible « " + w.name + " »", t);
                        return;
                    }
                }
            }
        }
        w.personTracker.submit(jpg, len);
    }

    /** Limite les builds de diagnostic à une caméra, sans modifier les builds normaux. */
    private boolean isPtzTestCamera(Watch w) {
        String testUid = BuildConfig.PTZ_TEST_UID;
        return testUid == null || testUid.isEmpty() || testUid.equalsIgnoreCase(w.uid);
    }

    /**
     * Suit la boîte de la personne détectée. Deux détections dans les 3 dernières
     * secondes confirment la présence : une personne qui marche reste confirmée
     * même si sa position saute d'une image à l'autre (l'ancienne logique qui
     * réinitialisait la confirmation sur un saut de position empêchait tout
     * suivi d'une personne en marche). Puis impulsion PTZ courte + STOP, au
     * plus toutes les 1,4 s, avec zone morte pour éviter l'oscillation.
     */
    private void steerToPerson(Watch w, float x, float y, float score, float area, boolean motherMatched) {
        if (!running || store == null || !store.autoTrackEnabled()
                || !isPtzTestCamera(w)
                || w.streamSit < 0 || !CameraStore.isP2pUid(w.uid)) return;
        long now = System.currentTimeMillis();
        if (motherMatched) {
            // Le visage correspond à la référence de maman : confirmation
            // immédiate (une reconnaissance est plus fiable qu'une double
            // détection, et la cadence adaptative peut être de 5 s quand
            // elle ne bouge pas — la double détection n'arriverait jamais).
            w.personConfirmations = 2;
        } else if (now - w.lastPersonSeenAt > 3000) {
            w.personConfirmations = 1;
        } else {
            w.personConfirmations++;
        }
        w.lastPersonSeenAt = now;
        w.lastPersonX = x;
        w.lastPersonY = y;
        if (w.personConfirmations < 2) {
            if (now - w.lastPersonLogAt > 5000) {
                w.lastPersonLogAt = now;
                Log.d(TAG, "Suivi « " + w.name + " » : 1re détection (confiance="
                        + String.format(Locale.US, "%.2f", score) + "), confirmation en cours");
            }
            return;
        }
        if (now - w.lastPersonPtzAt < 400) return;
        // Garde anti-impulsions inutiles : si 3 impulsions consécutives du même
        // sens ne rapprochent pas la visée du centre (caméra en butée ou
        // commande sans effet), on suspend ce suivi 15 s au lieu de marteler
        // la caméra et la chauffer pour rien.
        if (now < w.futilePauseUntil) {
            if (now - w.lastPersonLogAt > 8000) {
                w.lastPersonLogAt = now;
                Log.d(TAG, "Suivi « " + w.name + " » en pause (impulsions sans effet, caméra en butée ?)");
            }
            return;
        }

        float dx = x - 0.5f;
        // Bande verticale élargie (demande utilisateur du 24/12 soir) : la
        // caméra reste à sa hauteur actuelle ; on ne corrige la verticale que
        // si la visée sort nettement de 35 %–85 % de l'image (maisée sol/plafond).
        float vertErr;
        int vertDir;
        if (y < 0.35f) {
            vertErr = 0.35f - y;
            vertDir = 0;   // visée vraiment trop haute → incliner vers le HAUT
        } else if (y > 0.85f) {
            vertErr = y - 0.85f;
            vertDir = 1;   // visée vraiment trop basse → incliner vers le BAS
        } else {
            vertErr = 0f;
            vertDir = -1;  // dans la bande → la verticale ne bouge pas
        }

        boolean horizMatters = Math.abs(dx) >= 0.08f;
        boolean vertMatters = vertErr > 0.02f;
        if (!horizMatters && !vertMatters) {
            w.futileCount = 0;
            return;
        }
        int direction;
        float err;
        if (vertMatters && (!horizMatters || vertErr >= Math.abs(dx))) {
            direction = vertDir;
            err = vertErr;
        } else {
            // Horizontal : sens NORMAL confirmé (25/12) — l'« inversion » ressentie
            // venait de l'image miroir du flux, pas des commandes. La caméra
            // tourne bien VERS la personne : personne à gauche → 3 (gauche).
            direction = dx > 0 ? 2 : 3;
            err = Math.abs(dx);
        }

        if (direction == w.lastPulsedDir && err >= w.lastPulsedErr * 0.92f) {
            w.futileCount++;
            if (w.futileCount >= 3) {
                w.futilePauseUntil = now + 15000;
                w.futileCount = 0;
                Log.w(TAG, "Suivi « " + w.name + " » : impulsions sans effet (caméra en butée ?) → pause 15 s");
                return;
            }
        } else {
            w.futileCount = 0;
        }
        w.lastPulsedDir = direction;
        w.lastPulsedErr = err;

        w.lastPersonPtzAt = now;
        // Impulsion proportionnelle, tonique (demande utilisateur : suivre
        // VITE une personne qui marche) : jusqu'à 500 ms bornées + STOP.
        int ms = Math.round(Math.max(200, Math.min(500, err * 1500)));
        CameraOps.ptzPulse(w.uid, w.streamSit, direction, ms);
        Log.i(TAG, "Suivi personne « " + w.name + " » visée=("
                + String.format(Locale.US, "%.2f,%.2f", x, y)
                + ") confiance=" + String.format(Locale.US, "%.2f", score)
                + " surface=" + String.format(Locale.US, "%.2f", area)
                + " direction=" + direction + " impulsion=" + ms + "ms + STOP");
    }

    /** Écrit le clip AVI et l'envoie vers Nextcloud. */
    private void saveAndUpload(Watch w) {
        List<byte[]> frames;
        synchronized (w.clipFrames) { frames = new ArrayList<>(w.clipFrames); w.clipFrames.clear(); }
        if (frames.isEmpty()) return;
        ACTIVE_UPLOADS.add(stateKey(w.name));

        new Thread(() -> {
            try {
                String date = new SimpleDateFormat("yyyy-MM-dd", Locale.FRANCE).format(new Date());
                String time = new SimpleDateFormat("HHmmss", Locale.FRANCE).format(new Date());
                File dir = new File(getExternalFilesDir(""), "clips");
                if (!dir.exists()) dir.mkdirs();
                File clip = new File(dir, "clip_" + w.name.replaceAll("[^A-Za-z0-9]", "") + "_" + time + ".mp4");
                try {
                    Mp4Writer.write(clip, new Mp4Writer.FrameSource() {
                        int i = 0;
                        @Override public byte[] nextJpeg() { return i < frames.size() ? frames.get(i++) : null; }
                    }, 640, 480, FPS);
                } catch (Throwable mp4Error) {
                    // Repli AVI MJPEG si l'encodeur H.264 du téléphone échoue.
                    Log.w(TAG, "MP4 indisponible, repli AVI : " + mp4Error.getMessage());
                    if (clip.exists()) clip.delete();
                    clip = new File(dir, "clip_" + w.name.replaceAll("[^A-Za-z0-9]", "") + "_" + time + ".avi");
                    try (FileOutputStream os = new FileOutputStream(clip)) {
                        MjpegAviWriter.write(os, frames, 640, 480, FPS);
                    }
                }
                Log.i(TAG, "Clip enregistré : " + clip.getAbsolutePath() + " (" + frames.size() + " trames)");

                // upload Nextcloud : Camera/<caméra>/<date>/clip_HHmmss.avi
                // (adresse distante fonctionnelle en Wi-Fi comme en 4G/5G)
                if (store.ncPass().isEmpty()) {
                    Log.w(TAG, "Nextcloud non configuré — clip gardé localement : " + clip.getName());
                    ACTIVE_UPLOADS.remove(stateKey(w.name));
                    return;
                }
                String remote = PlaybackActivity.safeFolderName(w.name) + "/" + date + "/" + clip.getName();
                WebDavClient.uploadWithFallback(store, clip, remote, (ok, msg) -> {
                    Log.i(TAG, "Upload " + (ok ? "OK" : "ÉCHEC") + " : " + remote + " (" + msg + ")");
                    ACTIVE_UPLOADS.remove(stateKey(w.name));
                });
            } catch (Throwable t) {
                ACTIVE_UPLOADS.remove(stateKey(w.name));
                Log.e(TAG, "Sauvegarde clip impossible", t);
            }
        }, "motion-clip-" + w.uid).start();
    }

    private Notification buildNotification(String text) {
        String chId = "zakia_motion";
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            nm.createNotificationChannel(new NotificationChannel(chId,
                    "Surveillance mouvement", NotificationManager.IMPORTANCE_LOW));
        }
        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(this, chId)
                : new Notification.Builder(this);
        return b.setContentTitle("Camera Famille Zakia — v" + ZakiaApp.appVersion())
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setOngoing(true)
                .build();
    }
}
