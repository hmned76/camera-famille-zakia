package com.zakia.camera;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;

/** Réglages : serveur Nextcloud (sauvegarde legacy : /Camera/<nom caméra>/). */
public class SettingsActivity extends AppCompatActivity {

    private CameraStore store;
    private EditText etUrl, etUser, etPass;
    private TextView tvResolved;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        store = new CameraStore(this);

        etUrl = findViewById(R.id.et_nc_url);
        etUser = findViewById(R.id.et_nc_user);
        etPass = findViewById(R.id.et_nc_pass);
        tvResolved = findViewById(R.id.tv_nc_resolved);
        etUrl.setText(store.ncUrl());
        etUser.setText(store.ncUser());
        etPass.setText(store.ncPass());
        updatePreview();

        android.widget.TextView tvVersion = findViewById(R.id.tv_settings_version);
        if (tvVersion != null) tvVersion.setText("Camera Famille Zakia — version " + ZakiaApp.appVersion());

        findViewById(R.id.btn_save).setOnClickListener(v -> {
            save();
            new AlertDialog.Builder(this).setMessage("Réglages enregistrés").setPositiveButton("OK", null).show();
        });

        findViewById(R.id.btn_test).setOnClickListener(v -> test());

        // Android ne doit jamais fermer l'app (elle est la passerelle du site web)
        findViewById(R.id.btn_battery).setOnClickListener(v -> {
            try {
                android.net.Uri uri = android.net.Uri.parse("package:" + getPackageName());
                startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, uri));
            } catch (Throwable t) {
                toast("Ouvre Réglages → Batterie → sans restriction pour cette app");
            }
        });

        // Enregistrement sur mouvement : démarre/arrête le service de surveillance
        androidx.appcompat.widget.SwitchCompat sw =
                findViewById(R.id.sw_motion);
        sw.setChecked(store.motionEnabled());
        sw.setOnCheckedChangeListener((btn, on) -> {
            store.setMotionEnabled(on);
            if (on) {
                if (android.os.Build.VERSION.SDK_INT >= 33
                        && ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                                != PackageManager.PERMISSION_GRANTED) {
                    ActivityCompat.requestPermissions(this,
                            new String[]{Manifest.permission.POST_NOTIFICATIONS}, 78);
                }
                startForegroundService(new Intent(this, MotionRecorderService.class));
                toast("Surveillance de mouvement activée");
            } else {
                stopService(new Intent(this, MotionRecorderService.class));
                toast("Surveillance de mouvement désactivée");
            }
        });
    }

    private void save() {
        store.setNextcloud(etUrl.getText().toString().trim(),
                etUser.getText().toString().trim(),
                etPass.getText().toString().trim());
        updatePreview();
    }

    private void updatePreview() {
        String base = WebDavClient.buildBase(etUrl.getText().toString().trim(), etUser.getText().toString().trim());
        tvResolved.setText("URL WebDAV : " + (base.isEmpty() ? "—" : base));
    }

    /** Teste la connexion ; essaie l'URL saisie puis les variantes courantes (/nextcloud). */
    private void test() {
        save();
        String input = etUrl.getText().toString().trim();
        String user = etUser.getText().toString().trim();
        String pass = etPass.getText().toString().trim();

        java.util.List<String> candidates = new java.util.ArrayList<>();
        String b1 = WebDavClient.buildBase(input, user);
        if (!b1.isEmpty()) candidates.add(b1);
        // variante Nextcloud dans un sous-dossier /nextcloud
        if (!input.contains("/remote.php") && !input.toLowerCase().contains("/nextcloud")) {
            String withDir = WebDavClient.buildBase(input + "/nextcloud", user);
            if (!withDir.equals(b1)) candidates.add(withDir);
        }
        // variante racine utilisateur (sans /Camera/)
        String rootVar = b1.endsWith("/Camera/") ? b1.substring(0, b1.length() - "Camera/".length()) : null;
        if (rootVar != null && !candidates.contains(rootVar)) candidates.add(rootVar);
        if (candidates.isEmpty()) { toast("Renseigne l'adresse du serveur."); return; }

        toast("Test en cours...");
        tryNext(candidates, 0, user, pass, null);
    }

    private void tryNext(java.util.List<String> candidates, int i, String user, String pass, String lastError) {
        if (i >= candidates.size()) {
            String detail = lastError == null ? "" : ("\nDétail : " + lastError);
            toast("Connexion impossible." + detail + "\n\nVérifie : Wi-Fi/VPN vers .199, utilisateur et mot de passe d'application.");
            return;
        }
        String base = candidates.get(i);
        WebDavClient.list(base, user, pass, (ok, entries, message) -> runOnUiThread(() -> {
            if (ok) {
                store.setNcBase(base);
                tvResolved.setText("✔ Connecté — URL WebDAV : " + base);
                toast("Connexion Nextcloud OK — " + entries.size() + " fichier(s) dans le dossier.");
            } else {
                tryNext(candidates, i + 1, user, pass, message);
            }
        }));
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
