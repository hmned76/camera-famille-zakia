package com.zakia.camera;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import java.io.File;
import android.view.LayoutInflater;
import com.ilnk.IlnkApiMgr;
import com.ilnk.bean.IntegerBean;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.List;

/** Écran principal : liste des caméras (LED statut, renommer, supprimer), ajout, réglages. */
public class MainActivity extends AppCompatActivity {

    private CameraStore store;
    private CamAdapter adapter;
    private TextView tvCount;
    private ZakiaApp.SdkEventListener sessionListener;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        store = new CameraStore(this);
        seedDefaultCameras();

        adapter = new CamAdapter();
        RecyclerView rv = findViewById(R.id.rv_cameras);
        rv.setLayoutManager(new androidx.recyclerview.widget.GridLayoutManager(this, 2));
        rv.setAdapter(adapter);

        tvCount = findViewById(R.id.tv_count);

        // « + Ajouter » ouvre directement l'assistant YSxLite (Wi-Fi caméra → routeur → nom).
        findViewById(R.id.btn_add).setOnClickListener(v ->
                startActivity(new android.content.Intent(this, WifiCfgActivity.class)));
        // « Rechercher » liste les caméras déjà appairées sur le réseau de la maison.
        findViewById(R.id.btn_scan).setOnClickListener(v ->
                startActivity(new android.content.Intent(this, AddScanActivity.class)));
        findViewById(R.id.btn_settings).setOnClickListener(v ->
                startActivity(new android.content.Intent(this, SettingsActivity.class)));
    }

    private final android.os.Handler retryHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable retryCheck;
    private ZakiaApp.SdkVideoListener thumbListener;
    private final java.util.Map<String, Long> lastThumbAt = new java.util.HashMap<>();
    private final java.util.Map<String, Long> lastLivePush = new java.util.HashMap<>();
    private final java.util.Map<String, android.graphics.Bitmap> thumbs = new java.util.HashMap<>();
    private boolean streamsRequested = false;

    @Override
    protected void onResume() {
        super.onResume();
        adapter.reload();
        sessionListener = (uid, session, type, buf, len) -> {
            if (type != 0 || buf == null || len < 4) return;
            int status = java.nio.ByteBuffer.wrap(buf)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt();
            runOnUiThread(() -> {
                boolean known = false;
                for (CameraStore.Cam cam : store.list()) {
                    if (cam.uid.equalsIgnoreCase(uid)) {
                        store.setOnline(uid, status == 10);
                        known = true;
                        break;
                    }
                }
                if (known && adapter != null) adapter.notifyStatusChanged();
            });
        };
        ZakiaApp.addListener(sessionListener);
        scheduleStatusCheck();
        autoDiscover();
        startThumbnails();
    }

    /** VIGNETTES de l'accueil : la dernière image de chaque caméra.
     *  - charge l'image sauvegardée (cache) dès l'ouverture
     *  - ouvre le flux fluide de chaque caméra et rafraîchit toutes les ~4 s */
    private void startThumbnails() {
        // 1) charger les dernières images connues depuis le cache
        for (CameraStore.Cam c : store.list()) {
            if (!CameraStore.isP2pUid(c.uid)) continue;
            try {
                File f = thumbFile(c.uid);
                if (f.exists()) {
                    android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath());
                    if (b != null) thumbs.put(c.uid.toUpperCase(), b);
                }
            } catch (Throwable ignored) { }
        }

        // 2) écouter les trames MJPEG : mise à jour max toutes les 4 s par caméra
        thumbListener = new ZakiaApp.SdkVideoListener() {
            @Override public void onH264(String devId, int sit, byte[] buf, int len, int frameType, int param) { }

            @Override public void onMjpg(String devId, int sit, byte[] jpg, int len) {
                updateThumb(devId, jpg, len);
            }
        };
        ZakiaApp.addVideoListener(thumbListener);
    }

    private File thumbFile(String uid) {
        return new File(getExternalFilesDir("thumbs"), "thumb_"
                + uid.replaceAll("[^A-Za-z0-9]", "") + ".jpg");
    }

    private void updateThumb(String devId, byte[] jpg, int len) {
        if (jpg == null || len <= 0) return;
        CameraStore.Cam target = null;
        for (CameraStore.Cam c : store.list())
            if (c.uid.equalsIgnoreCase(devId)) { target = c; break; }
        if (target == null) return; // pas une caméra de l'accueil
        final CameraStore.Cam cam = target;
        String key = target.uid.toUpperCase();
        long now = System.currentTimeMillis();
        Long last = lastThumbAt.get(key);
        if (last != null && now - last < 4000) return; // 1 image / 4 s max
        lastThumbAt.put(key, now);

        android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(jpg, 0, len);
        if (bmp == null) return;
        // réduire pour l'accueil (largeur 480 max)
        if (bmp.getWidth() > 480) {
            int h = bmp.getHeight() * 480 / bmp.getWidth();
            android.graphics.Bitmap small = android.graphics.Bitmap
                    .createScaledBitmap(bmp, 480, h, true);
            if (small != bmp) bmp.recycle();
            bmp = small;
        }
        thumbs.put(key, bmp);
        // persistance : la dernière image reste à l'ouverture suivante
        try {
            File f = thumbFile(cam.uid);
            try (java.io.FileOutputStream os = new java.io.FileOutputStream(f)) {
                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, os);
            }
        } catch (Throwable ignored) { }
        // aperçu LIVE sur le site : pousser vers Nextcloud toutes les 30 s
        Long lastPush = lastLivePush.get(key);
        if (lastPush == null || now - lastPush > 30000) {
            lastLivePush.put(key, now);
            final android.graphics.Bitmap push = bmp;
            new Thread(() -> {
                try {
                    String base = store.ncBase();
                    String user = store.ncUser(), pass = store.ncPass();
                    if (base == null || base.isEmpty()) base = WebDavClient.buildBase(store.ncUrl(), user);
                    if (base.isEmpty() || pass.isEmpty()) return;
                    File tmp = new File(getCacheDir(), "live_" + cam.uid.replaceAll("[^A-Za-z0-9]", "") + ".jpg");
                    try (java.io.FileOutputStream os = new java.io.FileOutputStream(tmp)) {
                        push.compress(android.graphics.Bitmap.CompressFormat.JPEG, 75, os);
                    }
                    String remote = PlaybackActivity.safeFolderName(cam.name) + "/apercu-accueil.jpg";
                    new WebDavUploader(base, user, pass).upload(tmp, remote, null);
                } catch (Throwable ignored) { }
            }, "zakia-livepush").start();
        }
        runOnUiThread(() -> adapter.notifyStatusChanged());
    }

    /** Ouvre le flux fluide de chaque caméra pour alimenter les vignettes
     *  (une seule fois par ouverture — la session existe déjà via le LED check). */
    private void requestThumbStreams() {
        if (streamsRequested || !ZakiaApp.isSdkReady()) return;
        streamsRequested = true;
        new Thread(() -> {
            for (CameraStore.Cam c : store.list()) {
                if (!CameraStore.isP2pUid(c.uid)) continue;
                if (store.isOnline(c.uid)) { // session établie → ouvrir le flux
                    try {
                        int sit = StatusBridge.sessionFor(c.uid);
                        if (sit < 0) sit = 0;
                        // séquence init légère + flux FLUIDE (255, faible débit)
                        IlnkApiMgr.AsynCmdSend(c.uid, sit, 1, 5, null);
                        Thread.sleep(200);
                        IntegerBean stream = new IntegerBean();
                        stream.setValue(255);
                        IlnkApiMgr.SynCmdSend(c.uid, sit, 1, 0, stream);
                        Log.d("MainActivity", "Flux vignette demandé pour " + c.name);
                        Thread.sleep(300);
                    } catch (Throwable t) {
                        Log.w("MainActivity", "Flux vignette " + c.name, t);
                    }
                }
            }
        }, "zakia-thumbs").start();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (retryCheck != null) retryHandler.removeCallbacks(retryCheck);
        if (sessionListener != null) {
            ZakiaApp.removeListener(sessionListener);
            sessionListener = null;
        }
    }

    /** Le SDK P2P met ~15 s à s'initialiser : on relance la vérification jusqu'à ce qu'il soit prêt. */
    private void scheduleStatusCheck() {
        if (ZakiaApp.isSdkReady()) {
            checkStatusLan();
            requestThumbStreams();   // vignettes de l'accueil
            // Relance de la surveillance de mouvement si activée ET si ce téléphone
            // est la passerelle (un 2e téléphone observateur ne doit rien envoyer).
            if (store.motionEnabled() && store.gatewayEnabled()) relaunchMotionService();
            else if (!store.gatewayEnabled()) {
                try { stopService(new android.content.Intent(this, MotionRecorderService.class)); }
                catch (Throwable ignored) { }
            }
            retryCheck = this::scheduleStatusCheck;
            retryHandler.postDelayed(retryCheck, 35000);
            return;
        }
        if (retryCheck != null) retryHandler.removeCallbacks(retryCheck);
        retryCheck = this::scheduleStatusCheck;
        retryHandler.postDelayed(retryCheck, 4000);
    }

    private boolean motionRelaunched = false;
    private void relaunchMotionService() {
        if (motionRelaunched) return;
        motionRelaunched = true;
        boolean serviceRunning = false;
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    getSystemService(ACTIVITY_SERVICE);
            for (android.app.ActivityManager.RunningServiceInfo s
                    : am.getRunningServices(Integer.MAX_VALUE)) {
                if (MotionRecorderService.class.getName().equals(s.service.getClass().getName())) {
                    serviceRunning = true;
                    break;
                }
            }
        } catch (Throwable ignored) { }
        if (!serviceRunning) {
            Log.i("MainActivity", "Relance du service de surveillance mouvement");
            startForegroundService(new android.content.Intent(this, MotionRecorderService.class));
        }
    }

    /** Ajoute automatiquement toute caméra trouvée sur le réseau (routeur .1). */
    private void autoDiscover() {
        if (!ZakiaApp.isSdkReady()) return;
        // 1) caméras du protocole P2P (même famille que YSxLite)
        SdkBridge.searchLan(found -> runOnUiThread(() -> {
            boolean added = false;
            for (SdkBridge.Found f : found) {
                // Ne pas ajouter les caméras YooSee/Gwell (UID numérique) :
                // notre SDK ilnk ne peut pas les connecter.
                if (f.uid.matches("\\d+")) continue;
                boolean exists = false;
                for (CameraStore.Cam c : store.list())
                    if (c.uid.equalsIgnoreCase(f.uid)) { exists = true; break; }
                if (!exists) {
                    store.add(f.uid, "Caméra " + (f.ip.isEmpty() ? f.uid : f.ip));
                    store.setOnline(f.uid, true);
                    added = true;
                }
            }
            if (added) {
                adapter.reload();
                android.widget.Toast.makeText(this, "Caméra(s) détectée(s) et ajoutée(s) automatiquement", android.widget.Toast.LENGTH_SHORT).show();
            }
        }));
        // 2) caméras ONVIF branchées sur le routeur
        // Désactivé pour éviter d'ajouter des caméras non compatibles (YooSee).
        // OnvifDiscovery.discover(found -> runOnUiThread(() -> {
        //     boolean added = false;
        //     for (OnvifDiscovery.Found f : found) {
        //         String uid = "ONVIF-" + f.ip;
        //         boolean exists = false;
        //         for (CameraStore.Cam c : store.list())
        //             if (c.uid.equalsIgnoreCase(uid)) { exists = true; break; }
        //         if (!exists) {
        //             store.add(uid, "Caméra ONVIF " + f.ip);
        //             added = true;
        //         }
        //         store.setOnline(uid, true);
        //     }
        //     if (added) {
        //         adapter.reload();
        //         android.widget.Toast.makeText(this, "Caméra ONVIF détectée sur le routeur", android.widget.Toast.LENGTH_SHORT).show();
        //     }
        // }));
        // 3) n'importe quelle caméra reliée au routeur maison (192.168.100.x),
        //    même si elle ne répond ni au P2P ni à l'ONVIF multicast
        LanScanner.scan(found -> runOnUiThread(() -> {
            boolean added = false;
            for (String ip : found) {
                String uid = "LAN-" + ip;
                boolean exists = false;
                for (CameraStore.Cam c : store.list())
                    if (c.uid.equalsIgnoreCase(uid)) { exists = true; break; }
                if (!exists) {
                    store.add(uid, "Caméra " + ip);
                    added = true;
                }
                store.setOnline(uid, true);
            }
            if (added) {
                adapter.reload();
                android.widget.Toast.makeText(this, "Caméra détectée sur le réseau (routeur .1)", android.widget.Toast.LENGTH_SHORT).show();
            }
        }));
    }

    /** LED : vert si la caméra répond via P2P (fonctionne aussi en 5G), sinon vert sur LAN, sinon rouge. */
    private void checkStatusLan() {
        if (!ZakiaApp.isSdkReady()) { return; }
        // 1) vérification P2P de TOUTES les caméras immédiatement (mécanique YSxLite :
        //    DevQuery au serveur P2P) — indépendant de la découverte LAN
        for (CameraStore.Cam c : store.list()) {
            if (!CameraStore.isP2pUid(c.uid)) continue; // pas des UID P2P
            if (store.isOnline(c.uid)) continue; // déjà verte : ne pas re-sonder
            StatusBridge.check(c.uid, (uid, online, status) -> runOnUiThread(() -> {
                Log.d("MainActivity", "status " + uid + " online=" + online + " code=" + status);
                store.setOnline(uid, online);
                adapter.notifyStatusChanged();
            }));
        }
        // 2) détection LAN rapide (marque vert si trouvé sur le Wi-Fi local)
        SdkBridge.searchLan(found -> runOnUiThread(() -> {
            boolean changed = false;
            for (CameraStore.Cam c : store.list()) {
                for (SdkBridge.Found f : found) {
                    if (f.uid.equalsIgnoreCase(c.uid) && !store.isOnline(c.uid)) {
                        store.setOnline(c.uid, true);
                        changed = true;
                    }
                }
            }
            if (changed) adapter.notifyStatusChanged();
        }));
    }

    private void updateCount() {
        int n = store.list().size();
        if (tvCount != null) tvCount.setText("Caméras : " + n);
    }

    /** Libellé lisible du dernier code d'état P2P (pour diagnostiquer une caméra rouge). */
    static String statusLabel(int code) {
        switch (code) {
            case 3: return "ID incompatible";
            case 4: return "hors ligne";
            case 7: return "délai dépassé";
            case 11: return "mot de passe refusé";
            case 16: return "non connecté";
            case 25: return "mot de passe à sécuriser";
            case -997: return "UID vide";
            case -998: return "SDK non prêt";
            case -999: return null;
            default: return code > 0 ? "état " + code : null;
        }
    }

    /** Caméras déjà connues (récupérées de l'historique YSxLite du téléphone). */
    private void seedDefaultCameras() {
        // Nettoyage : faux positifs ajoutés par les premiers tests
        // (PC serveur .199, Pi-hole .237, téléphone .29 — aucun n'est une caméra)
        // + ancienne caméra fantôme « XXX421749RLRKP » : l'app la cherchait en
        // boucle et perturbait les deux vraies caméras (impression de conflit).
        for (String junk : new String[]{"LAN-192.168.100.29", "LAN-192.168.100.199",
                "LAN-192.168.100.237", "XXX421749RLRKP"})
            store.remove(junk);
        if (!store.list().isEmpty()) return;
        // Noms alignés sur les dossiers Nextcloud (sauvegarde + site).
        store.add("PTZD156189HOKOU", "cuisine");
        store.add("PTZD157159LZYDD", "salle  TV");
    }

    private void showAddDialog() {
        View v = LayoutInflater.from(this).inflate(R.layout.dialog_add_camera, null);
        EditText etUid = v.findViewById(R.id.et_uid);
        EditText etName = v.findViewById(R.id.et_name);
        new AlertDialog.Builder(this)
                .setTitle("Ajouter une caméra")
                .setView(v)
                .setPositiveButton("Ajouter", (d, w) -> {
                    String uid = etUid.getText().toString().trim();
                    String name = etName.getText().toString().trim();
                    if (uid.isEmpty()) { Toast.makeText(this, "UID requis", Toast.LENGTH_SHORT).show(); return; }
                    store.add(uid, name.isEmpty() ? uid : name);
                    adapter.reload();
                })
                .setNegativeButton("Annuler", null)
                .show();
    }

    private void showRenameDialog(CameraStore.Cam cam) {
        View v = LayoutInflater.from(this).inflate(R.layout.dialog_add_camera, null);
        EditText etUid = v.findViewById(R.id.et_uid);
        EditText etName = v.findViewById(R.id.et_name);
        etUid.setVisibility(View.GONE);
        etName.setText(cam.name);
        new AlertDialog.Builder(this)
                .setTitle("Renommer la caméra")
                .setView(v)
                .setPositiveButton("Enregistrer", (d, w) -> {
                    String name = etName.getText().toString().trim();
                    if (!name.isEmpty()) {
                        store.rename(cam.uid, name);
                        adapter.reload();
                    }
                })
                .setNegativeButton("Annuler", null)
                .show();
    }

    private void confirmDelete(CameraStore.Cam cam) {
        new AlertDialog.Builder(this)
                .setTitle("Supprimer " + cam.name + " ?")
                .setMessage("La caméra sera retirée de la liste.")
                .setPositiveButton("Supprimer", (d, w) -> { store.remove(cam.uid); adapter.reload(); })
                .setNegativeButton("Annuler", null)
                .show();
    }

    class CamAdapter extends RecyclerView.Adapter<CamHolder> {
        List<CameraStore.Cam> cams = store.list();

        void reload() { cams = store.list(); notifyDataSetChanged(); updateCount(); }
        void notifyStatusChanged() { notifyDataSetChanged(); }

        @NonNull @Override public CamHolder onCreateViewHolder(@NonNull ViewGroup p, int vt) {
            return new CamHolder(LayoutInflater.from(p.getContext()).inflate(R.layout.item_camera, p, false));
        }
        @Override public void onBindViewHolder(@NonNull CamHolder h, int pos) {
            CameraStore.Cam c = cams.get(pos);
            h.name.setText(c.name);
            boolean online = store.isOnline(c.uid);
            if (!online && CameraStore.isP2pUid(c.uid)) {
                String lab = statusLabel(StatusBridge.lastStatus(c.uid));
                h.uid.setText(lab == null ? c.uid : c.uid + " · " + lab);
            } else {
                h.uid.setText(c.uid);
            }
            h.led.setBackgroundResource(online ? R.drawable.led_green : R.drawable.led_red);
            // dernière image de la caméra (vignette de l'accueil)
            android.graphics.Bitmap t = thumbs.get(c.uid.toUpperCase());
            if (t != null) {
                h.thumb.setImageBitmap(t);
                h.thumb.setScaleX(1f); h.thumb.setScaleY(1f);
            } else {
                h.thumb.setImageDrawable(null);
            }
            h.itemView.setOnClickListener(v ->
                    startActivity(new android.content.Intent(MainActivity.this, LiveActivity.class)
                            .putExtra("uid", c.uid).putExtra("name", c.name)));
            h.rename.setOnClickListener(v -> showRenameDialog(c));
            h.delete.setOnClickListener(v -> confirmDelete(c));
            h.playback.setOnClickListener(v ->
                    startActivity(new android.content.Intent(MainActivity.this, PlaybackActivity.class)
                            .putExtra("uid", c.uid).putExtra("name", c.name)));
        }
        @Override public int getItemCount() { return cams.size(); }
    }

    static class CamHolder extends RecyclerView.ViewHolder {
        TextView name, uid;
        View led;
        android.widget.ImageButton rename, delete;
        View playback;
        android.widget.ImageView thumb;
        CamHolder(View v) {
            super(v);
            name = v.findViewById(R.id.tv_name);
            uid = v.findViewById(R.id.tv_uid);
            led = v.findViewById(R.id.led);
            rename = v.findViewById(R.id.btn_rename);
            delete = v.findViewById(R.id.btn_delete);
            playback = v.findViewById(R.id.btn_playback);
            thumb = v.findViewById(R.id.iv_thumb);
        }
    }
}
