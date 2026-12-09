package com.zakia.camera;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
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

        findViewById(R.id.btn_add).setOnClickListener(v -> showAddDialog());
        findViewById(R.id.btn_scan).setOnClickListener(v ->
                startActivity(new android.content.Intent(this, AddScanActivity.class)));
        findViewById(R.id.btn_settings).setOnClickListener(v ->
                startActivity(new android.content.Intent(this, SettingsActivity.class)));
    }

    private final android.os.Handler retryHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable retryCheck;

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
            retryCheck = this::scheduleStatusCheck;
            retryHandler.postDelayed(retryCheck, 35000);
            return;
        }
        if (retryCheck != null) retryHandler.removeCallbacks(retryCheck);
        retryCheck = this::scheduleStatusCheck;
        retryHandler.postDelayed(retryCheck, 4000);
    }

    /** Ajoute automatiquement toute caméra trouvée sur le réseau (routeur .1). */
    private void autoDiscover() {
        if (!ZakiaApp.isSdkReady()) return;
        // 1) caméras du protocole P2P (même famille que YSxLite)
        SdkBridge.searchLan(found -> runOnUiThread(() -> {
            boolean added = false;
            for (SdkBridge.Found f : found) {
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
        OnvifDiscovery.discover(found -> runOnUiThread(() -> {
            boolean added = false;
            for (OnvifDiscovery.Found f : found) {
                String uid = "ONVIF-" + f.ip;
                boolean exists = false;
                for (CameraStore.Cam c : store.list())
                    if (c.uid.equalsIgnoreCase(uid)) { exists = true; break; }
                if (!exists) {
                    store.add(uid, "Caméra ONVIF " + f.ip);
                    added = true;
                }
                store.setOnline(uid, true);
            }
            if (added) {
                adapter.reload();
                android.widget.Toast.makeText(this, "Caméra ONVIF détectée sur le routeur", android.widget.Toast.LENGTH_SHORT).show();
            }
        }));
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
            if (c.uid.startsWith("LAN-") || c.uid.startsWith("ONVIF-")) continue; // pas des UID P2P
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

    /** Caméras déjà connues (récupérées de l'historique YSxLite du téléphone). */
    private void seedDefaultCameras() {
        // Nettoyage : faux positifs ajoutés par les premiers tests
        // (PC serveur .199, Pi-hole .237, téléphone .29 — aucun n'est une caméra)
        for (String junk : new String[]{"LAN-192.168.100.29", "LAN-192.168.100.199", "LAN-192.168.100.237"})
            store.remove(junk);
        if (!store.list().isEmpty()) return;
        store.add("PTZD157159LZYDD", "Caméra 1");
        store.add("PTZD156189HOKOU", "Caméra 2");
        store.add("XXX421749RLRKP", "Caméra 3 (historique)");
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
            h.uid.setText(c.uid);
            h.led.setBackgroundResource(store.isOnline(c.uid) ? R.drawable.led_green : R.drawable.led_red);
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
        CamHolder(View v) {
            super(v);
            name = v.findViewById(R.id.tv_name);
            uid = v.findViewById(R.id.tv_uid);
            led = v.findViewById(R.id.led);
            rename = v.findViewById(R.id.btn_rename);
            delete = v.findViewById(R.id.btn_delete);
            playback = v.findViewById(R.id.btn_playback);
        }
    }
}
