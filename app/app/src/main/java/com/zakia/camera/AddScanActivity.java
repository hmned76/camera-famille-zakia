package com.zakia.camera;

import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Ajout d'une caméra, en deux parcours comme YSxLite :
 * - la caméra est déjà sur le Wi-Fi de la maison : recherche automatique (SDK P2P) ;
 * - la caméra est neuve : assistant Wi-Fi (hotspot caméra → détection → Wi-Fi maison → nom).
 */
public class AddScanActivity extends AppCompatActivity {

    private CameraStore store;
    private LinearLayout llFound;
    private TextView tvStatus;
    private ProgressBar pbScan;
    private final List<SdkBridge.Found> found = new ArrayList<>();
    private final List<String> lanIps = new ArrayList<>();
    private boolean searching = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_add_scan);
        store = new CameraStore(this);
        llFound = findViewById(R.id.ll_found);
        tvStatus = findViewById(R.id.tv_status);
        pbScan = findViewById(R.id.pb_scan);

        findViewById(R.id.btn_search).setOnClickListener(v -> search());
        findViewById(R.id.btn_wizard).setOnClickListener(v -> startWizard(null, null));
        findViewById(R.id.btn_manual).setOnClickListener(v -> showManualDialog());

        search();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // au retour de l'assistant, les noms/dossiers ont pu changer
        if (!found.isEmpty()) renderFound();
    }

    private void startWizard(String uid, String name) {
        Intent i = new Intent(this, WifiCfgActivity.class);
        if (uid != null && !uid.trim().isEmpty()) i.putExtra("uid", uid);
        if (name != null && !name.trim().isEmpty()) i.putExtra("name", name);
        startActivity(i);
    }

    private void search() {
        if (searching) return;
        searching = true;
        found.clear();
        lanIps.clear();
        renderFound();
        pbScan.setVisibility(View.VISIBLE);
        tvStatus.setText("Recherche des caméras P2P sur le Wi-Fi…");
        findViewById(R.id.btn_search).setEnabled(false);

        SdkBridge.searchLan(result -> runOnUiThread(() -> {
            found.clear();
            found.addAll(result);
            renderFound();
            updateSearchStatus();
            // le scan réseau complète la recherche (caméras qui ne répondent pas en P2P)
            LanScanner.scan(ips -> runOnUiThread(() -> {
                lanIps.clear();
                lanIps.addAll(ips);
                if (found.isEmpty() || !lanIps.isEmpty()) updateSearchStatus();
            }));
        }));
        // sécurité : si le SDK ne répond pas, ne pas bloquer l'écran
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            if (searching && found.isEmpty()) {
                searching = false;
                pbScan.setVisibility(View.GONE);
                findViewById(R.id.btn_search).setEnabled(true);
                renderFound();
                updateSearchStatus();
            }
        }, 12000);
    }

    private void updateSearchStatus() {
        searching = false;
        pbScan.setVisibility(View.GONE);
        findViewById(R.id.btn_search).setEnabled(true);
        if (!found.isEmpty()) {
            tvStatus.setText(found.size() + " caméra(s) P2P trouvée(s). Touche une caméra pour l'ajouter ou la renommer.");
        } else if (!lanIps.isEmpty()) {
            StringBuilder ips = new StringBuilder();
            for (int i = 0; i < Math.min(3, lanIps.size()); i++) {
                if (i > 0) ips.append(", ");
                ips.append(lanIps.get(i));
            }
            tvStatus.setText("Aucune caméra P2P. Le réseau répond sur " + ips +
                    " : une caméra est peut-être allumée mais pas encore appairée. Utilise l'assistant d'installation.");
        } else {
            tvStatus.setText("Aucune caméra trouvée. Vérifie que la caméra est allumée et sur le même Wi-Fi, puis réessaie.");
        }
    }

    private void renderFound() {
        llFound.removeAllViews();
        if (found.isEmpty()) {
            TextView t = new TextView(this);
            t.setText("Aucune caméra pour l'instant. Touche « Rechercher les caméras ».");
            t.setTextColor(getColor(R.color.zakia_text_light));
            t.setTextSize(13);
            t.setPadding(dp(4), dp(8), dp(4), dp(8));
            llFound.addView(t);
            return;
        }
        for (SdkBridge.Found f : found) {
            boolean known = isKnown(f.uid);
            TextView row = new TextView(this);
            StringBuilder sb = new StringBuilder();
            sb.append("📷 ").append(displayName(f));
            if (known) sb.append("   (déjà ajoutée)");
            sb.append("\nUID : ").append(f.uid);
            if (f.ip != null && !f.ip.isEmpty()) sb.append("   •   IP : ").append(f.ip);
            row.setText(sb);
            row.setTextSize(14);
            row.setTextColor(getColor(R.color.zakia_text));
            row.setGravity(Gravity.START);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            row.setBackgroundResource(R.drawable.bg_row);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(6);
            row.setLayoutParams(lp);
            row.setOnClickListener(v -> showFoundDialog(f));
            llFound.addView(row);
        }
    }

    private String displayName(SdkBridge.Found f) {
        if (f.name != null && !f.name.trim().isEmpty() && !f.name.equalsIgnoreCase(f.uid)) {
            return f.name.trim();
        }
        String u = f.uid == null ? "" : f.uid;
        String suffix = u.length() >= 4 ? u.substring(u.length() - 4) : u;
        return "Caméra " + suffix;
    }

    private boolean isKnown(String uid) {
        for (CameraStore.Cam c : store.list()) if (c.uid.equalsIgnoreCase(uid)) return true;
        return false;
    }

    private void showFoundDialog(SdkBridge.Found f) {
        View v = LayoutInflater.from(this).inflate(R.layout.dialog_add_camera, null);
        EditText etUid = v.findViewById(R.id.et_uid);
        EditText etName = v.findViewById(R.id.et_name);
        etUid.setText(f.uid);
        etUid.setEnabled(false);
        String def = displayName(f);
        if (def.startsWith("Caméra ") && isKnown(f.uid)) {
            for (CameraStore.Cam c : store.list()) {
                if (c.uid.equalsIgnoreCase(f.uid)) { def = c.name; break; }
            }
        }
        etName.setText(def);
        etName.setSelection(etName.getText().length());

        new AlertDialog.Builder(this)
                .setTitle("Caméra trouvée")
                .setView(v)
                .setPositiveButton("Ajouter / renommer", (d, w) -> {
                    String name = etName.getText().toString().trim();
                    if (name.isEmpty()) {
                        Toast.makeText(this, "Donne un nom à la caméra.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (isKnown(f.uid)) store.rename(f.uid, name); else store.add(f.uid, name);
                    Toast.makeText(this, "✅ Caméra « " + name + " » enregistrée", Toast.LENGTH_LONG).show();
                    renderFound();
                })
                .setNeutralButton("Configurer son Wi-Fi", (d, w) -> startWizard(f.uid, etName.getText().toString().trim()))
                .setNegativeButton("Annuler", null)
                .show();
    }

    /** Saisie manuelle de l'UID (caméra dont le nom est sous l'appareil). */
    private void showManualDialog() {
        View v = LayoutInflater.from(this).inflate(R.layout.dialog_add_camera, null);
        EditText etUid = v.findViewById(R.id.et_uid);
        EditText etName = v.findViewById(R.id.et_name);
        new AlertDialog.Builder(this)
                .setTitle("Ajouter avec l'UID")
                .setMessage("L'UID est écrit sur l'étiquette de la caméra (ex. PTZD…).")
                .setView(v)
                .setPositiveButton("Ajouter", (d, w) -> {
                    String uid = etUid.getText().toString().trim().toUpperCase(Locale.ROOT);
                    String name = etName.getText().toString().trim();
                    if (uid.isEmpty()) {
                        Toast.makeText(this, "UID requis.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (!CameraStore.isP2pUid(uid)) {
                        Toast.makeText(this, "Cet UID n'est pas un UID de caméra P2P.", Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (isKnown(uid)) {
                        if (!name.isEmpty()) store.rename(uid, name);
                    } else {
                        store.add(uid, name.isEmpty() ? uid : name);
                    }
                    Toast.makeText(this, "✅ Caméra enregistrée", Toast.LENGTH_LONG).show();
                    search();
                })
                .setNegativeButton("Annuler", null)
                .setNeutralButton("Assistant Wi-Fi", (d, w) -> {
                    String uid = etUid.getText().toString().trim();
                    startWizard(uid.isEmpty() ? null : uid, etName.getText().toString().trim());
                })
                .show();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
