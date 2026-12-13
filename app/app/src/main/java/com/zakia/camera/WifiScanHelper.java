package com.zakia.camera;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.provider.Settings;

import androidx.core.app.ActivityCompat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Lecture du Wi-Fi du téléphone pour l'assistant d'installation :
 * - nom du Wi-Fi actuel (pour savoir si on est sur le hotspot de la caméra) ;
 * - liste des réseaux visibles (pour choisir le Wi-Fi de la maison) ;
 * - reconnaissance des noms de hotspot typiques d'une caméra (YS…, IPC…, PTZ…).
 *
 * Comme YSxLite : on ne force pas la connexion (Android 10+ l'interdit),
 * on guide l'utilisateur vers les réglages Wi-Fi puis on relit le SSID.
 */
public final class WifiScanHelper {

    /** Code de demande des autorisations Wi-Fi/localisation. */
    public static final int REQ_WIFI_PERMISSIONS = 77;

    /** Un réseau Wi-Fi visible autour du téléphone. */
    public static final class Net {
        public final String ssid;
        public final int rssi;
        public final int level;      // 0..4
        public final boolean secured;
        public final boolean cameraLike;
        public final int frequency;  // MHz : 24xx = 2,4 GHz, 5xxx = 5 GHz
        public final boolean wpa3;   // SAE / WPA3 : refusé par les caméras

        Net(String ssid, int rssi, int level, boolean secured, boolean cameraLike,
            int frequency, boolean wpa3) {
            this.ssid = ssid;
            this.rssi = rssi;
            this.level = level;
            this.secured = secured;
            this.cameraLike = cameraLike;
            this.frequency = frequency;
            this.wpa3 = wpa3;
        }

        public boolean is24() { return frequency > 2000 && frequency < 2500; }
        public boolean is5() { return frequency >= 5000; }

        public String band() {
            if (is24()) return "2,4 GHz";
            if (is5()) return "5 GHz";
            return "";
        }

        public String bars() {
            switch (level) {
                case 4: return "▂▄▆█";
                case 3: return "▂▄▆_";
                case 2: return "▂▄__";
                case 1: return "▂___";
                default: return "____";
            }
        }
    }

    public interface ScanCallback {
        /** @param error message lisible si le scan n'a pas pu être fait, sinon null. */
        void onResult(List<Net> nets, String error);
    }

    private WifiScanHelper() { }

    private static WifiManager wifi(Context c) {
        try {
            return (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Autorisations nécessaires pour lire le SSID et les réseaux voisins. */
    public static boolean hasPermissions(Context c) {
        boolean fine = ActivityCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        if (Build.VERSION.SDK_INT >= 33) {
            boolean near = ActivityCompat.checkSelfPermission(c,
                    "android.permission.NEARBY_WIFI_DEVICES") == PackageManager.PERMISSION_GRANTED;
            return fine && near;
        }
        return fine;
    }

    public static void requestPermissions(Activity a) {
        List<String> perms = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33) perms.add("android.permission.NEARBY_WIFI_DEVICES");
        perms.add(Manifest.permission.ACCESS_FINE_LOCATION);
        ActivityCompat.requestPermissions(a, perms.toArray(new String[0]), REQ_WIFI_PERMISSIONS);
    }

    /** La localisation doit être activée pour voir les SSID sur Android 12 et moins. */
    public static boolean locationEnabled(Context c) {
        try {
            LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return true;
            if (Build.VERSION.SDK_INT >= 28) {
                return lm.isLocationEnabled();
            }
            return lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                    || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        } catch (Throwable t) {
            return true;
        }
    }

    /** Ouvre le panneau Wi-Fi Android (le plus rapide) ou les réglages Wi-Fi. */
    public static void openWifiSettings(Activity a) {
        try {
            Intent i;
            if (Build.VERSION.SDK_INT >= 29) {
                i = new Intent(Settings.Panel.ACTION_WIFI);
            } else {
                i = new Intent(Settings.ACTION_WIFI_SETTINGS);
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(i);
        } catch (Throwable t) {
            try {
                a.startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Throwable ignored) { }
        }
    }

    /** SSID actuel, sans guillemets ; chaîne vide si inconnu. */
    public static String currentSsid(Context c) {
        try {
            WifiManager w = wifi(c);
            if (w == null) return "";
            String s = w.getConnectionInfo() == null ? null : w.getConnectionInfo().getSSID();
            if (s == null) return "";
            s = s.replace("\"", "").trim();
            if (s.isEmpty() || s.startsWith("<") || s.toLowerCase(Locale.ROOT).contains("unknown")) return "";
            return s;
        } catch (Throwable t) {
            return "";
        }
    }

    public static boolean wifiEnabled(Context c) {
        try {
            WifiManager w = wifi(c);
            return w != null && w.isWifiEnabled();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Un SSID qui ressemble au point d'accès d'une caméra.
     * On reste prudent : « CAMILLE » ne doit pas être pris pour une caméra.
     */
    public static boolean looksLikeCameraHotspot(String ssid) {
        if (ssid == null) return false;
        String s = ssid.trim().toUpperCase(Locale.ROOT);
        if (s.isEmpty()) return false;
        boolean digit = s.matches(".*[0-9].*");
        // Préfixes très spécifiques aux caméras iLnk / YooSee.
        if (s.startsWith("YOO") || s.startsWith("YS-") || s.startsWith("YS_")
                || s.startsWith("YSX") || s.startsWith("ILNK") || s.startsWith("IPCAM")
                || s.startsWith("IP-CAM") || s.startsWith("IP_CAM") || s.startsWith("VSTARCAM")
                || s.startsWith("GOSCAM") || s.startsWith("TENVIS") || s.startsWith("PTZ")
                || s.startsWith("PTZD") || s.startsWith("LNK-") || s.startsWith("CAM-")) {
            return true;
        }
        // Motifs moins stricts : on exige un chiffre (sinon « CAMILLE » passerait).
        if (digit && (s.contains("CAM") || s.contains("IPC") || s.contains("DVR")
                || s.contains("NVR") || s.startsWith("AP-") || s.startsWith("DIRECT-"))) {
            return true;
        }
        return false;
    }

    /**
     * Scanne les Wi-Fi visibles. Android limite les scans (4 par 2 minutes) :
     * on lit donc aussi les résultats en cache, ce qui suffit pour choisir
     * le Wi-Fi de la maison.
     */
    public static void scan(Context c, ScanCallback cb) {
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            List<Net> out = new ArrayList<>();
            String error = null;
            try {
                WifiManager w = wifi(app);
                if (w == null) {
                    error = "Wi-Fi indisponible sur ce téléphone.";
                } else if (!w.isWifiEnabled()) {
                    error = "Le Wi-Fi est désactivé. Active-le puis réessaie.";
                } else if (!hasPermissions(app)) {
                    error = "Autorise la localisation / les appareils à proximité pour voir les réseaux.";
                } else {
                    try { w.startScan(); } catch (Throwable ignored) { }
                    // laisser le scan se terminer (Android renvoie souvent le cache plus vite)
                    try { Thread.sleep(1600); } catch (InterruptedException ignored) { }
                    List<ScanResult> results = w.getScanResults();
                    // Clé = SSID + bande : un même nom peut exister en 2,4 GHz ET en
                    // 5 GHz. La caméra ne prend QUE le 2,4 GHz, il faut donc garder
                    // les deux lignes et pouvoir choisir la bonne.
                    Map<String, Net> best = new LinkedHashMap<>();
                    if (results != null) {
                        for (ScanResult r : results) {
                            if (r == null || r.SSID == null) continue;
                            String ssid = r.SSID.trim();
                            if (ssid.isEmpty() || ssid.startsWith("<")) continue;
                            String caps = r.capabilities == null ? "" : r.capabilities;
                            boolean wpa3 = caps.contains("SAE") || caps.contains("WPA3")
                                    || caps.contains("OWE");
                            boolean secured = caps.contains("WPA") || caps.contains("WEP")
                                    || caps.contains("EAP") || wpa3;
                            int freq = r.frequency;
                            int band = (freq > 2000 && freq < 2500) ? 24
                                    : (freq >= 5000 ? 5 : 0);
                            Net net = new Net(ssid, r.level,
                                    WifiManager.calculateSignalLevel(r.level, 5), secured,
                                    looksLikeCameraHotspot(ssid), freq, wpa3);
                            String key = ssid + "|" + band;
                            Net old = best.get(key);
                            if (old == null || net.rssi > old.rssi) best.put(key, net);
                        }
                    }
                    out.addAll(best.values());
                    // Caméra d'abord, puis 2,4 GHz avant 5 GHz (incompatible caméra),
                    // puis par force du signal.
                    out.sort((a, b) -> {
                        if (a.cameraLike != b.cameraLike) return a.cameraLike ? -1 : 1;
                        if (a.is24() != b.is24()) return a.is24() ? -1 : 1;
                        return Integer.compare(b.rssi, a.rssi);
                    });
                    if (out.isEmpty()) {
                        error = "Aucun réseau visible pour l'instant. Attends 30 s puis actualise.";
                    }
                }
            } catch (Throwable t) {
                error = "Scan Wi-Fi impossible : " + t.getMessage();
            }
            final String e = error;
            if (cb != null) cb.onResult(out, e);
        }, "zakia-wifi-scan").start();
    }
}
