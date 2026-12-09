package com.zakia.camera;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.ilnk.IlnkApiMgr;
import com.ilnk.bean.AV_ParamSetBean;
import com.ilnk.bean.IlnkDevice;
import com.ilnk.bean.IntegerBean;
import com.ilnk.constants.IlnkConstant;
import com.ilnk.utils.AvcDecoder;
import com.ilnk.utils.IlnkUtils;


/**
 * Écran Live — VRAIE VIDÉO, mécanique YSxLite (LiveSingleAty) :
 * 1. connexion de la session P2P (serveur PYF + mot de passe « admin »)
 * 2. statut 10 → commande « démarrer le flux » (AV_CMD 0, flux 255)
 * 3. trames H264 (iLnk_DataBlock type 0) → AvcDecoder → YUV → MyRender (OpenGL)
 * 4. boutons PTZ/zoom câblés (PTZ_CMD 8)
 */
public class LiveActivity extends AppCompatActivity {

    private static final String TAG = "LiveActivity";

    private String uid, name;
    private TextView tvStatus;
    private MyRender myRender;
    private AvcDecoder avcDec;
    private volatile boolean connected = false;
    private volatile boolean videoStarted = false;
    private volatile int framesReceived = 0;
    private volatile int mjpgFrames = 0;
    private final Object decHandle = new Object();

    private final Handler ui = new Handler(Looper.getMainLooper());

    private ZakiaApp.SdkEventListener statusListener;
    private ZakiaApp.SdkVideoListener videoListener;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_live);
        uid = getIntent().getStringExtra("uid");
        name = getIntent().getStringExtra("name");
        TextView title = findViewById(R.id.tv_title);
        title.setText(name != null ? name : (uid != null ? uid : "Live"));
        tvStatus = findViewById(R.id.tv_status);

        // rendu OpenGL
        android.opengl.GLSurfaceView glView = findViewById(R.id.gl_video);
        myRender = new MyRender(glView);
        glView.setRenderer(myRender);
        glView.setRenderMode(android.opengl.GLSurfaceView.RENDERMODE_WHEN_DIRTY);

        // boutons PTZ (commande 8 = PTZ du SDK, comme YSxLite)
        findViewById(R.id.btn_up).setOnClickListener(v -> ptz(0));
        findViewById(R.id.btn_down).setOnClickListener(v -> ptz(1));
        findViewById(R.id.btn_left).setOnClickListener(v -> ptz(2));
        findViewById(R.id.btn_right).setOnClickListener(v -> ptz(3));
        findViewById(R.id.btn_zoom_in).setOnClickListener(v -> ptz(11));
        findViewById(R.id.btn_zoom_out).setOnClickListener(v -> ptz(12));

        connectAndStartVideo();
    }

    private void connectAndStartVideo() {
        if (!ZakiaApp.isSdkReady()) {
            ui.postDelayed(this::connectAndStartVideo, 3000);
            return;
        }
        status("Vérification de la connexion…");
        // Partage la session P2P de l'accueil : ne jamais lancer un second DevConnect
        // pour le même UID, car le SDK ferme alors parfois la session active.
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

    /** Récupère le numéro de session courant de la caméra dans le gestionnaire. */
    private int sessionOf() {
        return StatusBridge.sessionFor(uid);
    }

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
                        int session = sessionOf();
                        Log.i(TAG, "Première trame H264: sit=" + sit + " session=" + session
                                + " frameType=" + frameType + " len=" + len);
                        avcDec = new AvcDecoder(uid, session, 0, 0);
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
                    }
                    avcDec.putData(buf, frameType, len, param);
                }
            }

            @Override public void onMjpg(String devId, byte[] jpg, int len) {
                if (!uid.equalsIgnoreCase(devId) || jpg == null || len <= 0) return;
                framesReceived++;
                // diagnostic : sauvegarder la 5e trame pour vérifier son contenu
                if (mjpgFrames == 4) {
                    try {
                        java.io.File f = new java.io.File(
                                getExternalFilesDir(""), "frame_debug.jpg");
                        java.io.FileOutputStream os = new java.io.FileOutputStream(f);
                        os.write(jpg, 0, len);
                        os.close();
                        Log.i(TAG, "Trame de diagnostic sauvegardée : " + f.getAbsolutePath());
                    } catch (Throwable t) {
                        Log.e(TAG, "Sauvegarde trame impossible", t);
                    }
                }
                android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(jpg, 0, len);
                if (bmp == null) return;
                if (mjpgFrames == 0) {
                    Log.i(TAG, "Première image MJPEG " + bmp.getWidth() + "x" + bmp.getHeight());
                    runOnUiThread(() -> {
                        status("");
                        findViewById(R.id.gl_video).setVisibility(android.view.View.GONE);
                        findViewById(R.id.iv_mjpg).setVisibility(android.view.View.VISIBLE);
                    });
                }
                mjpgFrames++;
                runOnUiThread(() -> ((android.widget.ImageView) findViewById(R.id.iv_mjpg)).setImageBitmap(bmp));
            }
        };
        ZakiaApp.addVideoListener(videoListener);

        // Chaîne de démarrage comme YSxLite : 255 (auto) puis, si la caméra
        // n'envoie rien, 238 (code « démarrer vidéo » des familles PYF/PTZD),
        // puis 1 (flux principal).
        new Thread(() -> {
            // SÉQUENCE D'INITIALISATION D'YSxLite (LiveSingleAty.onResume → paramGet) :
            // la caméra exige ces requêtes avant d'accepter de démarrer le flux.
            try {
                int sit = sessionOf();
                IlnkApiMgr.AsynCmdSend(uid, sit, 0, 17, null);   // statut appareil
                Thread.sleep(300);
                IlnkApiMgr.AsynCmdSend(uid, sit, 1, 5, null);    // paramètres vidéo
                Thread.sleep(300);
                IlnkApiMgr.AsynCmdSend(uid, sit, 1, 7, null);    // paramètres audio
                Thread.sleep(300);
                IlnkApiMgr.AsynCmdSend(uid, sit, 0, 1, null);    // paramètres exploitant
                Thread.sleep(300);
                IlnkApiMgr.AsynCmdSend(uid, sit, 1, 6, new AV_ParamSetBean(6, 230)); // sortie audio
                Thread.sleep(500);
            } catch (Throwable t) {
                Log.e(TAG, "Initialisation session impossible", t);
            }
            int[] attempts = {255, 238, 1};
            for (int value : attempts) {
                if (framesReceived > 0 || isFinishing() || isDestroyed()) break;
                try {
                    IntegerBean stream = new IntegerBean();
                    stream.setValue(value);
                    int ret = IlnkApiMgr.SynCmdSend(uid, sessionOf(), 1, 0, stream);
                    Log.i(TAG, "Commande vidéo=" + value + " ret=" + ret + " sit=" + sessionOf());
                    final int v = value;
                    runOnUiThread(() -> status("Flux " + v + " demandé — attente de la première image…"));
                } catch (Throwable t) {
                    Log.e(TAG, "Commande vidéo impossible", t);
                }
                // attendre 6 s la réponse de la caméra avant la variante suivante
                for (int i = 0; i < 12 && framesReceived == 0; i++) {
                    try { Thread.sleep(500); } catch (InterruptedException e) { return; }
                }
            }
            if (framesReceived == 0) {
                runOnUiThread(() -> status("Connectée, mais la caméra n'envoie pas de flux vidéo."));
                Log.w(TAG, "Aucune trame vidéo reçue après toutes les variantes");
            }
        }, "zakia-video-start").start();
    }

    /** Commande PTZ (AV_CMD 8 : direction 0=haut 1=bas 2=gauche 3=droite, 11/12=zoom). */
    private void ptz(int dir) {
        if (!connected) return;
        try {
            IntegerBean b = new IntegerBean();
            b.setValue(dir);
            IlnkApiMgr.SynCmdSend(uid, sessionOf(), 8, dir, b);
        } catch (Throwable t) {
            Toast.makeText(this, "PTZ : " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void status(String s) { runOnUiThread(() -> tvStatus.setText(s)); }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (videoListener != null) ZakiaApp.removeVideoListener(videoListener);
        if (statusListener != null) ZakiaApp.removeListener(statusListener);
        new Thread(() -> {
            try {
                if (connected) {
                    // arrêter le flux (AV_CMD=1, ctrl 0, valeur 0) — mais NE PAS
                    // déconnecter la session : le gestionnaire la maintient pour
                    // la LED de l'accueil (comme YSxLite).
                    IntegerBean b = new IntegerBean();
                    b.setValue(0);
                    IlnkApiMgr.SynCmdSend(uid, sessionOf(), 1, 0, b);
                }
                synchronized (decHandle) {
                    if (avcDec != null) { avcDec.StopDecoder(); avcDec = null; }
                }
            } catch (Throwable ignored) { }
        }, "zakia-live-stop").start();
    }
}
