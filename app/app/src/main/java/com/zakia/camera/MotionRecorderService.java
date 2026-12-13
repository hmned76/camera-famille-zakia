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
 * - clip AVI d'environ 15 s → upload automatique Nextcloud
 *   Camera/<nom caméra>/<date>/clip_HHmmss.avi
 * - service au premier plan : continue quand l'app est fermée.
 */
public class MotionRecorderService extends Service {

    private static final String TAG = "MotionRecorder";
    private static final int CLIP_MS = 15000;      // durée du clip après détection
    private static final int COOLDOWN_MS = 30000;  // pause entre deux clips
    private static final int FPS = 3;             // cadence des caméras PTZD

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
        volatile long lastReconnectAt = 0; // anti surchauffe : pas de reconnexion complète en boucle
        volatile long lastRecheckAt = 0;   // idem pour le watchdog interne
        volatile SiteCommands.Handler siteHandler;
        Watch(String uid, String name) { this.uid = uid; this.name = name; }
    }

    private final Map<String, Watch> watches = new ConcurrentHashMap<>();
    private ZakiaApp.SdkVideoListener listener;
    private CameraStore store;
    private volatile boolean running = false;

    /** Caméra actuellement regardée en Live : le service ne doit PAS gérer son
     *  flux (sinon le Live et le service se battent et la caméra coupe tout). */
    public static volatile String suspendedUid = null;

    @Override
    public void onCreate() {
        super.onCreate();
        store = new CameraStore(this);
        startForeground(1, buildNotification("Surveillance des mouvements active"));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        running = true;
        startWatching();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        if (listener != null) ZakiaApp.removeVideoListener(listener);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    private void startWatching() {
        // une surveillance par caméra P2P connue
        for (CameraStore.Cam c : store.list()) {
            if (c.uid.startsWith("LAN-") || c.uid.startsWith("ONVIF-")) continue;
            watches.putIfAbsent(c.uid.toUpperCase(), new Watch(c.uid, c.name));
        }
        Log.i(TAG, "Surveillance de " + watches.size() + " caméra(s)");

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

        // écoute des trames MJPEG de toutes les caméras
        listener = new ZakiaApp.SdkVideoListener() {
            @Override public void onH264(String devId, int sit, byte[] buf, int len, int frameType, int param) { }

            @Override public void onMjpg(String devId, int sit, byte[] jpg, int len) {
                Watch w = watches.get(devId.toUpperCase());
                if (w == null || jpg == null || len <= 0) return;
                if (sit >= 0) w.streamSit = sit; // LE sit de la session vidéo réelle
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
                        if (w.muteCycles < 3) {
                            Log.w(TAG, "Flux muet pour « " + w.name + " » → redemande le flux");
                            startStream(w);
                        } else {
                            w.muteCycles = 0;
                            long nowMs = System.currentTimeMillis();
                            if (nowMs - w.lastRecheckAt < 60000) {
                                // pas plus d'une reconnexion complète par minute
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
        // relais live pour le site : envoyer les images en continu (~3/s)
        RelayPusher.push(w.name, jpg, len);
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
                    String base = store.ncBase();
                    String user = store.ncUser(), pass = store.ncPass();
                    if (base == null || base.isEmpty()) base = WebDavClient.buildBase(store.ncUrl(), user);
                    if (base.isEmpty() || pass.isEmpty()) { Log.w(TAG, "live push: Nextcloud non configuré"); return; }
                    File tmp = new File(getCacheDir(), "live_" + w.uid.replaceAll("[^A-Za-z0-9]", "") + ".jpg");
                    try (java.io.FileOutputStream os = new java.io.FileOutputStream(tmp)) {
                        os.write(push, 0, push.length);
                    }
                    new WebDavUploader(base, user, pass).upload(tmp, safeName + "/apercu.jpg", (ok, msg) ->
                            Log.i(TAG, "live push " + safeName + " : " + (ok ? "OK" : "ÉCHEC " + msg)));
                } catch (Throwable t) {
                    Log.w(TAG, "live push erreur : " + t);
                }
            }, "motion-livepush-" + w.uid).start();
        }

        // image réduite en gris pour la détection
        int[] gray = decodeGray(jpg, len);
        if (gray == null) return;
        boolean motion = w.detector.feed(gray);
        if (w.frames % 30 == 0) {
            Log.d(TAG, "« " + w.name + " » score mouvement=" + w.detector.getLastScore());
        }

        if (motion && !w.recording
                && now - w.lastClipEnd > COOLDOWN_MS) {
            w.recording = true;
            w.recordStart = now;
            w.clipFrames.clear();
            Log.i(TAG, "MOUVEMENT détecté sur « " + w.name + " » (score="
                    + w.detector.getLastScore() + ") → enregistrement");
        }

        if (w.recording) {
            synchronized (w.clipFrames) { w.clipFrames.add(jpg.clone()); }
            if (now - w.recordStart >= CLIP_MS) {
                w.recording = false;
                w.lastClipEnd = now;
                w.detector.reset(); // la nouvelle position devient la référence
                saveAndUpload(w);
            }
        }
    }

    /** Décode le JPEG en grille de gris 32x24 pour la détection.
     *  NE JAMAIS supposer la taille du décodage : on met toujours à l'échelle. */
    private static int[] decodeGray(byte[] jpg, int len) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 16; // décodage rapide ~40x30 (taille non garantie)
            Bitmap b = BitmapFactory.decodeByteArray(jpg, 0, len, o);
            if (b == null) return null;
            Bitmap small = Bitmap.createScaledBitmap(b, MotionDetector.W_FIX, MotionDetector.H_FIX, true);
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

    /** Écrit le clip AVI et l'envoie vers Nextcloud. */
    private void saveAndUpload(Watch w) {
        List<byte[]> frames;
        synchronized (w.clipFrames) { frames = new ArrayList<>(w.clipFrames); w.clipFrames.clear(); }
        if (frames.isEmpty()) return;

        new Thread(() -> {
            try {
                String date = new SimpleDateFormat("yyyy-MM-dd", Locale.FRANCE).format(new Date());
                String time = new SimpleDateFormat("HHmmss", Locale.FRANCE).format(new Date());
                File dir = new File(getExternalFilesDir(""), "clips");
                if (!dir.exists()) dir.mkdirs();
                File avi = new File(dir, "clip_" + w.name.replaceAll("[^A-Za-z0-9]", "") + "_" + time + ".avi");
                try (FileOutputStream os = new FileOutputStream(avi)) {
                    MjpegAviWriter.write(os, frames, 640, 480, FPS);
                }
                Log.i(TAG, "Clip enregistré : " + avi.getAbsolutePath() + " (" + frames.size() + " trames)");

                // upload Nextcloud : Camera/<caméra>/<date>/clip_HHmmss.avi
                String base = store.ncBase();
                String user = store.ncUser(), pass = store.ncPass();
                if (base == null || base.isEmpty()) base = WebDavClient.buildBase(store.ncUrl(), user);
                if (base.isEmpty() || pass.isEmpty()) {
                    Log.w(TAG, "Nextcloud non configuré — clip gardé localement : " + avi.getName());
                    return;
                }
                String remote = PlaybackActivity.safeFolderName(w.name) + "/" + date + "/" + avi.getName();
                new WebDavUploader(base, user, pass).upload(avi, remote, (ok, msg) ->
                        Log.i(TAG, "Upload " + (ok ? "OK" : "ÉCHEC") + " : " + remote + " (" + msg + ")"));
            } catch (Throwable t) {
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
