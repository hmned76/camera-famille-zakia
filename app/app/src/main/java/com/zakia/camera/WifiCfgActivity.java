package com.zakia.camera;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;

import com.ilnk.IlnkApiMgr;
import com.ilnk.bean.IlnkDevice;
import com.ilnk.bean.WifiSettingBean;
import com.ilnk.constants.IlnkConstant;
import com.ilnk.utils.IlnkUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Assistant d'installation d'une caméra, sur le modèle d'YSxLite :
 *
 *  1. on connecte le téléphone au Wi-Fi propre de la caméra (hotspot) ;
 *  2. l'app détecte la caméra et son nom sur ce Wi-Fi ;
 *  3. on choisit le Wi-Fi de la maison (liste réelle des réseaux) et le mot de passe ;
 *  4. on envoie la configuration puis on donne un nom à la caméra.
 *
 * Le nom choisi est utilisé partout : liste de l'app, dossier Nextcloud, site.
 */
public class WifiCfgActivity extends AppCompatActivity {

    private static final int STEP_WIFI = 1;
    private static final int STEP_DETECT = 2;
    private static final int STEP_ROUTER = 3;
    private static final int STEP_DONE = 4;

    private int step = STEP_WIFI;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private CameraStore store;

    private TextView tvStep, tvTitle, tvHelp, tvCurrentWifi, tvWifiState,
            tvDetectStatus, tvRouterStatus, tvDoneText, tvStatus;
    private LinearLayout groupWifi, groupDetect, groupRouter, groupDone, llCameras, llNetworks;
    private EditText etManualUid, etRouterSsid, etRouterPass, etCameraName;
    private ProgressBar pbBusy;
    private Button btnBack, btnSend;

    private String selectedUid = "";
    private String selectedIp = "";
    private String selectedCameraName = "";
    private String selectedRouterSsid = "";
    private boolean selectedRouterSecured = false;

    private boolean searching = false;
    private boolean scanning = false;
    private boolean sending = false;
    private List<SdkBridge.Found> foundCameras = new ArrayList<>();
    private List<WifiScanHelper.Net> scannedNets = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_wifi_cfg);
        store = new CameraStore(this);

        tvStep = findViewById(R.id.tv_step);
        tvTitle = findViewById(R.id.tv_title);
        tvHelp = findViewById(R.id.tv_help);
        tvCurrentWifi = findViewById(R.id.tv_current_wifi);
        tvWifiState = findViewById(R.id.tv_wifi_state);
        tvDetectStatus = findViewById(R.id.tv_detect_status);
        tvRouterStatus = findViewById(R.id.tv_router_status);
        tvDoneText = findViewById(R.id.tv_done_text);
        tvStatus = findViewById(R.id.tv_status);
        groupWifi = findViewById(R.id.group_wifi);
        groupDetect = findViewById(R.id.group_detect);
        groupRouter = findViewById(R.id.group_router);
        groupDone = findViewById(R.id.group_done);
        llCameras = findViewById(R.id.ll_cameras);
        llNetworks = findViewById(R.id.ll_networks);
        etManualUid = findViewById(R.id.et_manual_uid);
        etRouterSsid = findViewById(R.id.et_router_ssid);
        etRouterPass = findViewById(R.id.et_router_pass);
        etCameraName = findViewById(R.id.et_camera_name);
        pbBusy = findViewById(R.id.pb_busy);
        btnBack = findViewById(R.id.btn_back_step);
        btnSend = findViewById(R.id.btn_send);

        String uid = getIntent().getStringExtra("uid");
        String name = getIntent().getStringExtra("name");
        if (uid != null && !uid.trim().isEmpty()) {
            selectedUid = uid.trim().toUpperCase(Locale.ROOT);
            etManualUid.setText(selectedUid);
        }
        if (name != null && !name.trim().isEmpty()) selectedCameraName = name.trim();

        findViewById(R.id.btn_open_wifi).setOnClickListener(v -> WifiScanHelper.openWifiSettings(this));
        findViewById(R.id.btn_wifi_refresh).setOnClickListener(v -> refreshWifiState());
        findViewById(R.id.btn_wifi_next).setOnClickListener(v -> goToStep(STEP_DETECT));
        findViewById(R.id.btn_search_camera).setOnClickListener(v -> searchCamera(1));
        findViewById(R.id.btn_detect_next).setOnClickListener(v -> validateCamera());
        findViewById(R.id.btn_scan_wifi).setOnClickListener(v -> scanHomeWifi());
        findViewById(R.id.btn_router).setOnClickListener(v -> openRouterPage());
        btnSend.setOnClickListener(v -> sendConfig());
        findViewById(R.id.btn_save_name).setOnClickListener(v -> saveName());
        btnBack.setOnClickListener(v -> {
            if (step > STEP_WIFI) goToStep(step - 1);
        });

        if (WifiScanHelper.hasPermissions(this)) {
            refreshWifiState();
        } else {
            tvCurrentWifi.setText("Autorisation nécessaire");
            tvWifiState.setText("Autorise la localisation / les appareils à proximité pour lire le nom du Wi-Fi de la caméra.");
            WifiScanHelper.requestPermissions(this);
        }
        goToStep(STEP_WIFI);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (step == STEP_WIFI) refreshWifiState();
    }

    // ===================== navigation =====================

    private void goToStep(int s) {
        step = s;
        groupWifi.setVisibility(s == STEP_WIFI ? View.VISIBLE : View.GONE);
        groupDetect.setVisibility(s == STEP_DETECT ? View.VISIBLE : View.GONE);
        groupRouter.setVisibility(s == STEP_ROUTER ? View.VISIBLE : View.GONE);
        groupDone.setVisibility(s == STEP_DONE ? View.VISIBLE : View.GONE);
        btnBack.setVisibility(s > STEP_WIFI && s < STEP_DONE ? View.VISIBLE : View.GONE);
        tvStatus.setText("");

        switch (s) {
            case STEP_WIFI:
                tvStep.setText("Étape 1 sur 4 — Wi-Fi de la caméra");
                tvTitle.setText("Connecte le téléphone au Wi-Fi de la caméra");
                tvHelp.setText("Ouvre les réglages Wi-Fi du téléphone et choisis le réseau propre à la caméra (souvent YS…, IPC…, PTZ…). Mot de passe fréquent : 12345678, parfois aucun. Reviens ici quand c'est connecté.");
                refreshWifiState();
                break;
            case STEP_DETECT:
                tvStep.setText("Étape 2 sur 4 — Détection de la caméra");
                tvTitle.setText("On cherche la caméra sur ce Wi-Fi");
                tvHelp.setText("L'app interroge le réseau local de la caméra, comme YSxLite. Sélectionne la caméra trouvée, ou saisis son UID si elle ne répond pas.");
                searchCamera(1);
                break;
            case STEP_ROUTER:
                tvStep.setText("Étape 3 sur 4 — Wi-Fi de la maison");
                tvTitle.setText("Choisis le Wi-Fi que la caméra doit utiliser");
                tvHelp.setText("Prends le réseau 2,4 GHz du routeur (les caméras ne prennent pas le 5 GHz), en WPA/WPA2. La caméra va s'y connecter et redémarrer ; le téléphone peut rester sur le Wi-Fi de la caméra pendant l'envoi.");
                scanHomeWifi();
                break;
            case STEP_DONE:
                tvStep.setText("Étape 4 sur 4 — Nom de la caméra");
                tvTitle.setText("Nomme la caméra");
                tvHelp.setText("Ce nom sera affiché dans l'app et sur le site. Il sert aussi de dossier de sauvegarde Nextcloud.");
                showDone();
                break;
        }
    }

    // ===================== étape 1 : Wi-Fi caméra =====================

    private void refreshWifiState() {
        String ssid = WifiScanHelper.currentSsid(this);
        boolean cameraAp = WifiScanHelper.looksLikeCameraHotspot(ssid);
        tvCurrentWifi.setText(ssid.isEmpty() ? "Non détecté" : ssid);

        if (!WifiScanHelper.wifiEnabled(this)) {
            tvWifiState.setText("❌ Le Wi-Fi est désactivé. Touche « Ouvrir les réglages Wi-Fi ».");
        } else if (!WifiScanHelper.hasPermissions(this)) {
            tvWifiState.setText("⚠️ Autorise la localisation / les appareils à proximité pour lire le nom du Wi-Fi.");
        } else if (ssid.isEmpty()) {
            tvWifiState.setText("⚠️ Nom du Wi-Fi illisible. Active la localisation du téléphone, puis actualise.");
        } else if (cameraAp) {
            tvWifiState.setText("✅ Ce réseau ressemble au Wi-Fi d'une caméra. Passe à l'étape suivante.");
        } else {
            tvWifiState.setText("ℹ️ Tu es connecté à « " + ssid + " ». Si c'est le Wi-Fi de la maison, connecte-toi d'abord au Wi-Fi de la caméra. Si tu es déjà sur celui de la caméra, continue.");
        }
    }

    // ===================== étape 2 : détection =====================

    private String uidFromManual() {
        String s = etManualUid.getText().toString().trim().toUpperCase(Locale.ROOT);
        if (s.isEmpty()) return "";
        try {
            String f = IlnkUtils.formatP2pID(s);
            if (f != null && !f.trim().isEmpty()) return f.trim().toUpperCase(Locale.ROOT);
        } catch (Throwable ignored) { }
        return s;
    }

    private void searchCamera(final int attempt) {
        if (searching) return;
        searching = true;
        pbBusy.setVisibility(View.VISIBLE);
        tvDetectStatus.setText(attempt <= 1
                ? "Recherche de la caméra sur le Wi-Fi actuel…"
                : "Nouvelle tentative (" + attempt + "/3)…");
        SdkBridge.searchLan(found -> ui.post(() -> {
            foundCameras = new ArrayList<>(found);
            // si on a déjà un UID saisi, on le garde sélectionné même si le scan ne le voit pas
            if (selectedUid.isEmpty() && foundCameras.size() == 1) {
                selectCamera(foundCameras.get(0).uid, foundCameras.get(0).ip, foundCameras.get(0).name, false);
            }
            renderCameras();
            if (foundCameras.isEmpty() && attempt < 3) {
                ui.postDelayed(() -> {
                    searching = false;
                    searchCamera(attempt + 1);
                }, 2200);
            } else {
                searching = false;
                pbBusy.setVisibility(View.GONE);
                if (foundCameras.isEmpty()) {
                    tvDetectStatus.setText("Aucune caméra détectée automatiquement. Vérifie que tu es bien sur le Wi-Fi de la caméra (le téléphone peut afficher « pas d'internet » : c'est normal), puis réessaie. Tu peux aussi saisir l'UID.");
                } else {
                    tvDetectStatus.setText(foundCameras.size() + " caméra(s) trouvée(s) sur ce Wi-Fi. Touche la bonne caméra.");
                }
            }
        }));
    }

    private void selectCamera(String uid, String ip, String name, boolean refresh) {
        if (uid == null) return;
        selectedUid = uid.trim().toUpperCase(Locale.ROOT);
        selectedIp = ip == null ? "" : ip.trim();
        selectedCameraName = name == null ? "" : name.trim();
        etManualUid.setText(selectedUid);
        if (refresh) renderCameras();
    }

    private void renderCameras() {
        llCameras.removeAllViews();
        if (foundCameras.isEmpty()) {
            TextView t = new TextView(this);
            t.setText("Aucune caméra détectée pour l'instant.");
            t.setTextColor(getColorCompat(R.color.zakia_text_light));
            t.setTextSize(13);
            t.setPadding(dp(4), dp(6), dp(4), dp(6));
            llCameras.addView(t);
            return;
        }
        for (SdkBridge.Found f : foundCameras) {
            boolean sel = f.uid != null && f.uid.equalsIgnoreCase(selectedUid);
            TextView row = new TextView(this);
            String display = displayName(f);
            StringBuilder text = new StringBuilder();
            text.append(sel ? "✅ " : "📷 ").append(display).append("\n");
            text.append("UID : ").append(f.uid);
            if (f.ip != null && !f.ip.isEmpty()) text.append("   •   IP : ").append(f.ip);
            row.setText(text);
            row.setTextSize(14);
            row.setTextColor(getColorCompat(R.color.zakia_text));
            row.setGravity(Gravity.START);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            row.setBackgroundResource(sel ? R.drawable.bg_step : R.drawable.bg_row);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(6);
            row.setLayoutParams(lp);
            row.setOnClickListener(v -> selectCamera(f.uid, f.ip, f.name, true));
            llCameras.addView(row);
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

    private void validateCamera() {
        String manual = uidFromManual();
        if (manual.isEmpty() && selectedUid.isEmpty()) {
            toast("Sélectionne la caméra dans la liste ou saisis son UID.");
            return;
        }
        if (selectedUid.isEmpty() || (!manual.isEmpty() && !manual.equalsIgnoreCase(selectedUid))) {
            selectedUid = manual;
            selectedIp = "";
            selectedCameraName = SdkBridge.nameFor(selectedUid);
        }
        goToStep(STEP_ROUTER);
    }

    // ===================== étape 3 : Wi-Fi maison =====================

    private void scanHomeWifi() {
        if (scanning) return;
        scanning = true;
        pbBusy.setVisibility(View.VISIBLE);
        tvRouterStatus.setText("Recherche des Wi-Fi autour de la caméra…");
        if (!WifiScanHelper.hasPermissions(this)) {
            scanning = false;
            pbBusy.setVisibility(View.GONE);
            tvRouterStatus.setText("Autorise la localisation / les appareils à proximité pour voir les réseaux Wi-Fi.");
            WifiScanHelper.requestPermissions(this);
            return;
        }
        WifiScanHelper.scan(this, (nets, error) -> ui.post(() -> {
            scanning = false;
            pbBusy.setVisibility(View.GONE);
            renderNetworks(nets);
            if (error != null) {
                tvRouterStatus.setText("⚠️ " + error + " Tu peux quand même taper le nom du Wi-Fi à la main.");
            } else if (nets.isEmpty()) {
                tvRouterStatus.setText("Aucun réseau visible. Actualise ou saisis le nom à la main.");
            } else {
                tvRouterStatus.setText("Touche le Wi-Fi de la maison dans la liste, ou saisis-le à la main.");
            }
        }));
    }

    private void renderNetworks(List<WifiScanHelper.Net> nets) {
        scannedNets = new ArrayList<>(nets);
        llNetworks.removeAllViews();
        String current = WifiScanHelper.currentSsid(this);
        boolean currentIsCamera = WifiScanHelper.looksLikeCameraHotspot(current);
        int shown = 0;
        for (WifiScanHelper.Net n : nets) {
            // on masque le Wi-Fi de la caméra sur lequel le téléphone est connecté
            if (currentIsCamera && n.ssid.equalsIgnoreCase(current)) continue;
            boolean sel = n.ssid.equalsIgnoreCase(selectedRouterSsid) && !n.is5() && !n.wpa3;
            TextView row = new TextView(this);
            StringBuilder t = new StringBuilder();
            t.append(sel ? "✅ " : "📶 ").append(n.ssid);
            t.append("   ").append(n.bars());
            if (n.secured) t.append("  🔒");
            if (!n.band().isEmpty()) t.append("  ").append(n.band());
            if (n.cameraLike) t.append("  (caméra)");
            if (n.is5()) t.append("\n⚠️ 5 GHz : une caméra ne peut pas s'y connecter");
            if (n.wpa3) t.append("\n⚠️ WPA3 : une caméra ne le prend pas (mets WPA2)");
            row.setText(t);
            row.setTextSize(14);
            row.setTextColor(getColorCompat(R.color.zakia_text));
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            row.setBackgroundResource(sel ? R.drawable.bg_step : R.drawable.bg_row);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(6);
            row.setLayoutParams(lp);
            row.setOnClickListener(v -> {
                if (n.is5()) {
                    showIncompatible("Wi-Fi 5 GHz incompatible",
                            "La caméra ne peut pas se connecter au 5 GHz.\n\n"
                            + "Si ton routeur affiche le même nom en « 2,4 GHz », choisis cette ligne.\n"
                            + "Sinon, ouvre 192.168.100.1 et active le Wi-Fi 2,4 GHz.");
                    return;
                }
                if (n.wpa3) {
                    showIncompatible("WPA3 incompatible",
                            "La caméra ne prend que le WPA/WPA2.\n\n"
                            + "Ouvre 192.168.100.1 → Wi-Fi → sécurité → choisis WPA/WPA2 (pas WPA3), "
                            + "puis actualise la liste ici.");
                    return;
                }
                selectedRouterSsid = n.ssid;
                selectedRouterSecured = n.secured;
                etRouterSsid.setText(n.ssid);
                renderNetworks(nets);
            });
            llNetworks.addView(row);
            shown++;
        }
        if (shown == 0) {
            TextView t = new TextView(this);
            t.setText("Aucun réseau de la maison visible. Saisis son nom à la main ci-dessous.");
            t.setTextColor(getColorCompat(R.color.zakia_text_light));
            t.setTextSize(13);
            t.setPadding(dp(4), dp(6), dp(4), dp(6));
            llNetworks.addView(t);
        }
        // pré-remplissage : si le téléphone est déjà sur le Wi-Fi de la maison
        if (etRouterSsid.getText().toString().trim().isEmpty() && !current.isEmpty() && !currentIsCamera) {
            selectedRouterSsid = current;
            etRouterSsid.setText(current);
            selectedRouterSecured = true;
        }
    }

    private void showIncompatible(String title, String message) {
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("Compris", null)
                .show();
    }

    /** Explique pourquoi le Wi-Fi choisi ne peut pas être utilisé par la caméra. */
    private String incompatReason(String ssid) {
        boolean has24 = false, has5 = false, hasWpa2 = false, hasWpa3 = false;
        for (WifiScanHelper.Net n : scannedNets) {
            if (!n.ssid.equalsIgnoreCase(ssid)) continue;
            if (n.is24()) has24 = true;
            if (n.is5()) has5 = true;
            if (n.wpa3) hasWpa3 = true; else hasWpa2 = true;
        }
        if (has5 && !has24) {
            return "Ce réseau n'est visible qu'en 5 GHz : une caméra ne peut pas s'y connecter.\n\n"
                    + "Sur 192.168.100.1, active le Wi-Fi 2,4 GHz (ou choisis la ligne 2,4 GHz dans la liste).";
        }
        if (hasWpa3 && !hasWpa2) {
            return "Ce réseau est en WPA3 : une caméra ne le prend pas.\n\n"
                    + "Sur 192.168.100.1 → Wi-Fi → sécurité, choisis WPA/WPA2 (pas WPA3), puis réessaie.";
        }
        return null;
    }

    private void openRouterPage() {
        String cur = WifiScanHelper.currentSsid(this);
        if (cur.isEmpty() || WifiScanHelper.looksLikeCameraHotspot(cur)) {
            new androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("Connecte-toi au Wi-Fi du routeur")
                    .setMessage("La page 192.168.100.1 n'est accessible que depuis le Wi-Fi de la maison.\n\n"
                            + "Ouvre les réglages Wi-Fi, choisis le réseau du routeur (pas celui de la caméra), "
                            + "puis reviens ici.")
                    .setPositiveButton("Ouvrir les réglages Wi-Fi", (d, w) -> WifiScanHelper.openWifiSettings(this))
                    .setNegativeButton("Annuler", null)
                    .show();
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("http://192.168.100.1")));
        } catch (Throwable t) {
            toast("Ouvre Chrome et tape : 192.168.100.1");
        }
    }

    private void sendConfig() {
        if (sending) return;
        final String uid = selectedUid.isEmpty() ? uidFromManual() : selectedUid;
        final String ssid = etRouterSsid.getText().toString().trim();
        final String pass = etRouterPass.getText().toString();
        if (uid.isEmpty()) {
            toast("UID de la caméra manquant.");
            goToStep(STEP_DETECT);
            return;
        }
        if (ssid.isEmpty()) {
            toast("Choisis ou saisis le nom du Wi-Fi de la maison.");
            return;
        }
        if (selectedRouterSecured && pass.isEmpty()) {
            toast("Ce Wi-Fi est protégé : saisis son mot de passe.");
            return;
        }
        String incompat = incompatReason(ssid);
        if (incompat != null) {
            showIncompatible("Wi-Fi incompatible avec la caméra", incompat);
            return;
        }
        selectedUid = uid.toUpperCase(Locale.ROOT);
        sending = true;
        btnSend.setEnabled(false);
        pbBusy.setVisibility(View.VISIBLE);
        tvRouterStatus.setText("1/3 — Connexion à la caméra…");
        tvStatus.setText("");

        final boolean alreadyManaged = isManaged(selectedUid);

        new Thread(() -> {
            try {
                if (!ZakiaApp.isSdkReady()) {
                    ui.post(() -> failSend("Le moteur caméra n'est pas encore prêt. Attends 5 secondes puis réessaie."));
                    return;
                }
                IlnkDevice dev = IlnkUtils.buildDevice(selectedUid, selectedUid, IlnkConstant.DEFAULT_DEV_PWD);
                if (dev == null) {
                    ui.post(() -> failSend("Caméra introuvable : vérifie l'UID."));
                    return;
                }
                if (!selectedIp.isEmpty()) dev.setIpAddr(selectedIp);
                dev.setAutoConn(5);
                if (!alreadyManaged) {
                    try { IlnkApiMgr.DevConnect(dev, 0); } catch (Throwable ignored) { }
                    Thread.sleep(2500);
                }
                ui.post(() -> tvRouterStatus.setText("2/3 — Envoi du Wi-Fi « " + ssid + " » à la caméra…"));

                WifiSettingBean w = new WifiSettingBean();
                w.setSsid(ssid);
                w.setPsk(pass == null ? "" : pass);
                w.setAuthtype(pass == null || pass.isEmpty() ? 0 : 2); // 0 = ouvert, 2 = WPA/WPA2
                w.setMode(0);     // la caméra rejoint le réseau du routeur
                w.setEnable(1);
                w.setDhcp(1);
                w.setChannel(0);
                IlnkApiMgr.AsynCmdSend(selectedUid, 0, IlnkApiMgr.CmdType.NET_CMD,
                        IlnkApiMgr.NetCtrl.PEER_WIFICFG_SET, w);

                // la caméra applique puis redémarre : ne pas couper la session trop tôt
                Thread.sleep(5000);
                ui.post(() -> tvRouterStatus.setText("3/3 — La caméra applique la configuration et redémarre…"));
                Thread.sleep(7000);
                if (alreadyManaged) {
                    try { IlnkApiMgr.DevDisconnect(selectedUid); } catch (Throwable ignored) { }
                }
                ui.post(() -> {
                    sending = false;
                    btnSend.setEnabled(true);
                    pbBusy.setVisibility(View.GONE);
                    goToStep(STEP_DONE);
                });
            } catch (Throwable t) {
                ui.post(() -> failSend("Erreur : " + t.getMessage()));
            } finally {
                if (!alreadyManaged) {
                    try { IlnkApiMgr.DevDisconnect(selectedUid); } catch (Throwable ignored) { }
                }
            }
        }, "zakia-wificfg").start();
    }

    private void failSend(String msg) {
        sending = false;
        btnSend.setEnabled(true);
        pbBusy.setVisibility(View.GONE);
        tvRouterStatus.setText("⚠️ " + msg);
    }

    private boolean isManaged(String uid) {
        for (CameraStore.Cam c : store.list()) if (c.uid.equalsIgnoreCase(uid)) return true;
        return false;
    }

    // ===================== étape 4 : nom =====================

    private void showDone() {
        String def = selectedCameraName;
        if (def == null || def.trim().isEmpty() || def.equalsIgnoreCase(selectedUid)) {
            String suffix = selectedUid.length() >= 4
                    ? selectedUid.substring(selectedUid.length() - 4) : selectedUid;
            def = "Caméra " + suffix;
        }
        etCameraName.setText(def);
        etCameraName.setSelection(etCameraName.getText().length());
        String ssid = etRouterSsid.getText().toString().trim();
        tvDoneText.setText("✅ Configuration envoyée à la caméra" +
                (ssid.isEmpty() ? "" : " pour le Wi-Fi « " + ssid + " »") +
                ".\nElle redémarre et apparaîtra dans la liste après ~30 secondes.\n\n" +
                "Donne-lui un nom simple : ce sera le dossier Nextcloud et le nom sur le site.\n\n" +
                "⚠️ Si elle n'apparaît pas après 1 minute : vérifie sur 192.168.100.1 que le Wi-Fi "
                + "2,4 GHz est actif et en WPA/WPA2 (pas WPA3). Si la caméra garde son ancien Wi-Fi, "
                + "fais un reset usine (bouton Reset ~10 s) puis recommence l'assistant.");
    }

    private void saveName() {
        String name = etCameraName.getText().toString().trim();
        if (name.isEmpty()) {
            toast("Donne un nom à la caméra (ex. cuisine, salle  TV).");
            return;
        }
        String uid = selectedUid.isEmpty() ? uidFromManual() : selectedUid;
        if (uid.isEmpty()) {
            toast("UID de la caméra manquant.");
            return;
        }
        // enregistre dans la liste locale (et donc sur le site / Nextcloud)
        if (isManaged(uid)) store.rename(uid, name); else store.add(uid, name);

        // enregistre aussi la caméra dans le gestionnaire P2P (comme YSxLite)
        try {
            if (ZakiaApp.nodesMgr != null && CameraStore.isP2pUid(uid)) {
                IlnkDevice dev = IlnkUtils.buildDevice(uid, name, IlnkConstant.DEFAULT_DEV_PWD);
                if (dev != null) {
                    dev.setAutoConn(5);
                    if (!ZakiaApp.nodesMgr.gDevlistAddDev(dev)) {
                        IlnkDevice existing = ZakiaApp.nodesMgr.gDeviceGet(0, uid, 0);
                        if (existing != null) {
                            existing.setDevName(name);
                            existing.setPwd(IlnkConstant.DEFAULT_DEV_PWD);
                            existing.setAutoConn(5);
                            ZakiaApp.nodesMgr.gDevListUpdateOne(existing);
                        }
                    }
                    ZakiaApp.nodesMgr.nodeChkAtOnce();
                }
            }
        } catch (Throwable ignored) { }

        Toast.makeText(this, "✅ Caméra « " + name + " » ajoutée", Toast.LENGTH_LONG).show();
        finish();
    }

    // ===================== outils =====================

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private int getColorCompat(int id) {
        if (android.os.Build.VERSION.SDK_INT >= 23) return getColor(id);
        return getResources().getColor(id);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onRequestPermissionsResult(int req, @NonNull String[] perms, @NonNull int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req != WifiScanHelper.REQ_WIFI_PERMISSIONS) return;
        boolean ok = true;
        for (int r : results) if (r != android.content.pm.PackageManager.PERMISSION_GRANTED) ok = false;
        if (ok) {
            refreshWifiState();
            if (step == STEP_ROUTER) scanHomeWifi();
        } else {
            tvStatus.setText("Sans l'autorisation Wi-Fi / localisation, les noms de réseaux ne peuvent pas être affichés. Tu peux encore saisir le SSID à la main.");
        }
    }

    @Override
    public void onBackPressed() {
        if (sending) return;
        if (step > STEP_WIFI && step < STEP_DONE) {
            goToStep(step - 1);
        } else {
            super.onBackPressed();
        }
    }
}
