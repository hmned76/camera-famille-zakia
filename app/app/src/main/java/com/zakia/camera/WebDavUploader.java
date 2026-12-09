package com.zakia.camera;

import java.io.File;

/**
 * Upload d'un clip vers Nextcloud via WebDAV (PUT).
 * Destination cible : Camera/<nom de la caméra>/<date>/ sur le serveur Ubuntu .199
 *
 * IMPORTANT (historique du projet) : HttpURLConnection refuse PROPFIND/MKCOL
 * sur ce Nextcloud — tout passe par WebDavClient, basé sur OkHttp.
 */
public class WebDavUploader {

    public interface Callback {
        void onDone(boolean ok, String message);
    }

    private final String baseUrl; // ex: http://192.168.100.199/nextcloud/remote.php/dav/files/USER/Camera/
    private final String user;
    private final String pass;

    public WebDavUploader(String baseUrl, String user, String pass) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl : baseUrl + "/";
        this.user = user;
        this.pass = pass;
    }

    /**
     * Upload le fichier local vers <baseUrl>/<remotePath> (ex: "Caméra 1/2026-12-09/clip.mp4").
     * Crée d'abord les dossiers parents manquants (MKCOL via OkHttp).
     */
    public void upload(File localFile, String remotePath, Callback cb) {
        // ex: remotePath = "salle  TV/2026-12-09/clip.mp4"
        int slash = remotePath.lastIndexOf('/');
        String dirs = slash <= 0 ? "" : remotePath.substring(0, slash);   // "salle  TV/2026-12-09"
        String name = remotePath.substring(slash + 1);                   // "clip.mp4"
        // IMPORTANT : encoder CHAQUE segment (les espaces de « salle  TV »
        // cassaient l'URL → OkHttp plantait → upload silencieusement raté !)
        StringBuilder encDirs = new StringBuilder();
        for (String seg : dirs.split("/")) {
            if (seg.isEmpty()) continue;
            encDirs.append('/').append(java.net.URLEncoder.encode(seg).replace("+", "%20"));
        }
        String folderUrl = baseUrl + (encDirs.length() == 0 ? "" : encDirs.toString() + "/");
        WebDavClient.ensureFolders(baseUrl, user, pass, dirs, (ok, msg) -> {
            if (!ok) { if (cb != null) cb.onDone(false, "Création des dossiers impossible (MKCOL) : " + msg); return; }
            WebDavClient.upload(folderUrl, user, pass, localFile, name, (ok2, message) -> {
                if (cb != null) cb.onDone(ok2, message);
            });
        });
    }
}
