package com.zakia.camera;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import android.util.Base64;

/**
 * Upload d'un clip vers Nextcloud via WebDAV (PUT).
 * Destination cible : /srv/camera/<camera>/<date>/ sur le serveur Ubuntu .199
 * (monté dans Nextcloud ou accessible via le dossier partagé Nextcloud).
 */
public class WebDavUploader {

    public interface Callback {
        void onDone(boolean ok, String message);
    }

    private final String baseUrl; // ex: https://192.168.100.199/remote.php/dav/files/USER/Camera
    private final String user;
    private final String pass;

    public WebDavUploader(String baseUrl, String user, String pass) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl : baseUrl + "/";
        this.user = user;
        this.pass = pass;
    }

    /** Upload le fichier local vers <baseUrl>/<remotePath>. Crée le dossier parent via MKCOL si besoin. */
    public void upload(Path localFile, String remotePath, Callback cb) {
        new Thread(() -> {
            try {
                ensureDirs(remotePath);
                String target = baseUrl + encodePath(remotePath);
                HttpURLConnection conn = (HttpURLConnection) new URL(target).openConnection();
                conn.setRequestMethod("PUT");
                conn.setDoOutput(true);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(60000);
                String auth = Base64.encodeToString((user + ":" + pass).getBytes("UTF-8"), Base64.NO_WRAP);
                conn.setRequestProperty("Authorization", "Basic " + auth);
                try (OutputStream os = conn.getOutputStream()) {
                    Files.copy(localFile, os);
                    os.flush();
                }
                int code = conn.getResponseCode();
                conn.disconnect();
                boolean ok = code == 200 || code == 201 || code == 204;
                if (cb != null) cb.onDone(ok, "HTTP " + code);
            } catch (Exception e) {
                if (cb != null) cb.onDone(false, e.getMessage());
            }
        }).start();
    }

    /** Crée récursivement les dossiers du chemin distant (MKCOL). */
    private void ensureDirs(String remotePath) {
        String[] parts = remotePath.split("/");
        String path = "";
        for (int i = 0; i < parts.length - 1; i++) {
            if (parts[i].isEmpty()) continue;
            path += "/" + parts[i];
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(baseUrl + encodePath(path + "/")).openConnection();
                conn.setRequestMethod("MKCOL");
                conn.setConnectTimeout(10000);
                String auth = Base64.encodeToString((user + ":" + pass).getBytes("UTF-8"), Base64.NO_WRAP);
                conn.setRequestProperty("Authorization", "Basic " + auth);
                conn.getResponseCode();
                conn.disconnect();
            } catch (Exception ignored) { }
        }
    }

    private static String encodePath(String p) {
        StringBuilder sb = new StringBuilder();
        for (String seg : p.split("/")) {
            if (seg.isEmpty()) continue;
            sb.append('/').append(java.net.URLEncoder.encode(seg).replace("+", "%20"));
        }
        return sb.toString();
    }
}
