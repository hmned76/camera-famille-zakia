package com.zakia.camera;

import android.Manifest;
import android.content.pm.PackageManager;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;

import com.ilnk.IlnkApiMgr;
import com.ilnk.bean.IlnkDevice;
import com.ilnk.bean.WifiSettingBean;
import com.ilnk.utils.IlnkUtils;

/**
 * Configuration d'une NOUVELLE caméra (même mécanique que YSxLite « AP 配网 ») :
 * 1. le téléphone est connecté au point d'accès Wi-Fi de la caméra (hotspot)
 * 2. l'app détecte la caméra (SDK P2P en local)
 * 3. on lui envoie le nom + mot de passe du Wi-Fi DU ROUTEUR (192.168.100.1)
 * 4. la caméra redémarre et rejoint le réseau de la maison → visible partout
 *
 * Envoi via le SDK : AsynCmdSend(did, 0, CmdType.NET_CMD, NetCtrl.PEER_WIFICFG_SET, bean).
 */
public class WifiCfgActivity extends AppCompatActivity {

    private static final int REQ_LOCATION = 41;

    private EditText etSsid, etPass;
    private TextView tvStatus, tvStep;
    private String uid;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_wifi_cfg);
        uid = getIntent().getStringExtra("uid");
        ((TextView) findViewById(R.id.tv_uid)).setText("Caméra : " + uid);
        etSsid = findViewById(R.id.et_router_ssid);
        etPass = findViewById(R.id.et_router_pass);
        tvStatus = findViewById(R.id.tv_status);
        tvStep = findViewById(R.id.tv_step);

        // Réseau du téléphone pré-rempli (celui du routeur de la maison si on y est)
        askLocationPermission();
        String ssid = currentSsid();
        if (ssid != null && !ssid.isEmpty() && !ssid.contains("unknown")) etSsid.setText(ssid);

        findViewById(R.id.btn_send).setOnClickListener(v -> send());
    }

    private void askLocationPermission() {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_LOCATION);
        }
    }

    /** SSID du Wi-Fi actuel du téléphone (avec l'autorisation localisation). */
    private String currentSsid() {
        try {
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED) return null;
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wifi == null || wifi.getConnectionInfo() == null) return null;
            String s = wifi.getConnectionInfo().getSSID();
            if (s == null) return null;
            return s.replace("\"", "").trim();
        } catch (Throwable t) {
            return null;
        }
    }

    /** Étapes : connexion P2P à la caméra → envoi de la config Wi-Fi → attente du redémarrage. */
    private void send() {
        if (!ZakiaApp.isSdkReady()) { status("SDK pas prêt, réessayez dans 5 s."); return; }
        final String ssid = etSsid.getText().toString().trim();
        final String pass = etPass.getText().toString();
        if (ssid.isEmpty()) { status("Nom du Wi-Fi du routeur requis."); return; }

        findViewById(R.id.btn_send).setEnabled(false);
        step("1/3 — Connexion à la caméra (hotspot)...");
        status("");

        new Thread(() -> {
            try {
                IlnkDevice dev = IlnkUtils.buildDevice(uid, uid, "");
                if (dev == null) { fail("Caméra introuvable"); return; }
                IlnkApiMgr.DevConnect(dev, 0);
                Thread.sleep(2500); // laisser la session monter

                WifiSettingBean w = new WifiSettingBean();
                w.setSsid(ssid);
                w.setPsk(pass == null ? "" : pass);
                w.setAuthtype(2);   // 2 = WPA/WPA2 (0 = ouvert, 1 = WEP)
                w.setMode(0);       // 0 = mode client (la caméra rejoint le réseau)
                w.setEnable(1);
                w.setDhcp(1);       // IP automatique par le routeur
                w.setChannel(0);

                runOnUiThread(() -> step("2/3 — Envoi du Wi-Fi du routeur à la caméra..."));
                // AsynCmdSend(did, session, type, commande, bean) — NET_CMD=3, WIFICFG_SET=0
                IlnkApiMgr.AsynCmdSend(uid, 0, IlnkApiMgr.CmdType.NET_CMD,
                        IlnkApiMgr.NetCtrl.PEER_WIFICFG_SET, w);

                // La caméra applique puis redémarre son Wi-Fi (≈ 10-30 s)
                Thread.sleep(8000);
                runOnUiThread(() -> step("3/3 — La caméra redémarre sur le nouveau Wi-Fi..."));
                Thread.sleep(5000);
                runOnUiThread(() -> {
                    status("✔ Configuration envoyée. La caméra redémarre sur « " + ssid + " »." +
                            "\nReconnectez le téléphone au Wi-Fi du routeur, puis appuyez sur Rechercher pour la voir.");
                    findViewById(R.id.btn_send).setEnabled(true);
                });
            } catch (Throwable t) {
                fail("Erreur : " + t.getMessage());
            } finally {
                try { IlnkApiMgr.DevDisconnect(uid); } catch (Throwable ignored) { }
            }
        }, "zakia-wificfg").start();
    }

    private void step(String s) { tvStep.setText(s); }
    private void status(String s) { tvStatus.setText(s); }

    private void fail(String msg) {
        runOnUiThread(() -> {
            status(msg);
            findViewById(R.id.btn_send).setEnabled(true);
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        });
    }

    @Override
    public void onRequestPermissionsResult(int req, @NonNull String[] perms, @NonNull int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req == REQ_LOCATION) {
            String ssid = currentSsid();
            if (ssid != null && !ssid.isEmpty() && !ssid.contains("unknown")) etSsid.setText(ssid);
        }
    }
}
