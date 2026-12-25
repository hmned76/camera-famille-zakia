package com.zakia.camera;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.Credentials;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Client WebDAV Nextcloud (OkHttp — supporte PROPFIND/MKCOL que HttpURLConnection refuse).
 * Dossiers : Camera/<nom de la caméra>/<date>/fichier.mp4
 */
public class WebDavClient {

    public static class Entry {
        public String href;
        public String name;
        public long size;
        public boolean isDirectory;
        public String lastModified;
        /** Rempli uniquement pour les clips locaux visibles dans PlaybackActivity. */
        public File localFile;
    }

    public interface ListCallback { void onResult(boolean ok, List<Entry> entries, String message); }
    public interface SimpleCallback { void onDone(boolean ok, String message); }

    private static final MediaType XML = MediaType.parse("application/xml; charset=utf-8");
    private static final MediaType OCTET = MediaType.parse("application/octet-stream");

    /** Dossiers déjà créés/vérifiés : évite un MKCOL inutile à chaque upload (économie batterie). */
    private static final java.util.Set<String> KNOWN_FOLDERS =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());

    /** Adresse publique du portail famille-zakia : diffuse /nextcloud vers
     *  Apache (127.0.0.1:80) via Tailscale Funnel.fonctionne en Wi-Fi ET 4G/5G,
     *  sans VPN ni même réseau sur le téléphone. */
    public static final String REMOTE_URL = "https://famille-zakia.tailcd768a.ts.net/nextcloud";

    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(180, TimeUnit.SECONDS)
            .build();

    /** URL WebDAV effective : priorité à l'adresse distante (4G/5G + Wi-Fi),
     *  sauf si l'utilisateur a validé une autre adresse non-LAN. */
    public static String effectiveBase(CameraStore store) {
        String user = store.ncUser();
        String base = store.ncBase();
        if (base != null && !base.isEmpty() && !isLanBase(base)) return base;
        String fromUrl = buildBase(store.ncUrl(), user);
        if (fromUrl != null && !fromUrl.isEmpty() && !isLanBase(fromUrl)) return fromUrl;
        return buildBase(REMOTE_URL, user);
    }

    /** Vrai pour les adresses qui ne sont joignables que depuis le Wi-Fi maison. */
    public static boolean isLanBase(String url) {
        if (url == null) return true;
        String u = url.toLowerCase(java.util.Locale.ROOT);
        return u.contains("192.168.100.199") || u.contains("127.0.0.1")
                || u.contains("localhost") || u.contains("192.168.")
                || u.contains("10.0.") || u.contains("100.81.67.82");
    }

    /** Upload avec repli automatique vers l'adresse distante si la première échoue. */
    public static void uploadWithFallback(CameraStore store, File local, String remotePath,
                                          WebDavUploader.Callback cb) {
        String primary = effectiveBase(store);
        String fallback = buildBase(REMOTE_URL, store.ncUser());
        new WebDavUploader(primary, store.ncUser(), store.ncPass()).upload(local, remotePath, (ok, msg) -> {
            if (ok || primary.equals(fallback)) {
                if (cb != null) cb.onDone(ok, msg);
                return;
            }
            try {
                CrashReporter.mark("Nextcloud: echo distant apres echec " + msg);
            } catch (Throwable ignored) { }
            new WebDavUploader(fallback, store.ncUser(), store.ncPass()).upload(local, remotePath, cb);
        });
    }

    /** Construit l'URL WebDAV de base à partir de la saisie utilisateur. */
    public static String buildBase(String input, String user) {
        if (input == null) input = "";
        String s = input.trim();
        if (s.isEmpty()) return "";
        String scheme = "http://";
        if (s.startsWith("https://")) { scheme = "https://"; s = s.substring(8); }
        else if (s.startsWith("http://")) { scheme = "http://"; s = s.substring(7); }

        if (s.contains("/remote.php/dav")) {
            if (!s.endsWith("/")) s += "/";
            return scheme + s;
        }

        String host;
        String prefix = "";
        int slash = s.indexOf('/');
        if (slash >= 0) { host = s.substring(0, slash); prefix = s.substring(slash); }
        else host = s;
        if (prefix.endsWith("/")) prefix = prefix.substring(0, prefix.length() - 1);

        String u = (user == null || user.isEmpty()) ? "" : user;
        return scheme + host + prefix + "/remote.php/dav/files/" + u + "/Camera/";
    }

    /** Encode uniquement les segments de chemin dangereux (espaces, accents). */
    public static String safeUrl(String url) {
        try {
            java.net.URI u = new java.net.URI(url);
            String schemeHost = u.getScheme() + "://" + u.getRawAuthority();
            String path = u.getRawPath() == null ? "" : u.getRawPath();
            StringBuilder sb = new StringBuilder(schemeHost);
            for (String seg : path.split("/")) {
                if (seg.isEmpty()) continue;
                if (seg.matches("[A-Za-z0-9\\-._~!$&'()*+,;=:@%]*")) sb.append('/').append(seg);
                else sb.append('/').append(java.net.URLEncoder.encode(seg, "UTF-8").replace("+", "%20"));
            }
            if (url.endsWith("/")) sb.append('/');
            return sb.toString();
        } catch (Exception e) {
            return url;
        }
    }

    private static String auth(String user, String pass) { return Credentials.basic(user, pass); }

    /** Liste les fichiers (PROPFIND Depth=1). */
    public static void list(String baseUrl, String user, String pass, ListCallback cb) {
        new Thread(() -> {
            try {
                String body = "<?xml version=\"1.0\"?><d:propfind xmlns:d=\"DAV:\"><d:prop>"
                        + "<d:displayname/><d:getcontentlength/><d:getlastmodified/><d:resourcetype/>"
                        + "</d:prop></d:propfind>";
                Request req = new Request.Builder()
                        .url(safeUrl(baseUrl))
                        .header("Authorization", auth(user, pass))
                        .header("Depth", "1")
                        .method("PROPFIND", RequestBody.create(body, XML))
                        .build();
                try (Response resp = CLIENT.newCall(req).execute()) {
                    int code = resp.code();
                    if (code != 207 && code != 200) {
                        cb.onResult(false, new ArrayList<>(), "HTTP " + code + (code == 401 ? " (identifiants refusés)" : code == 404 ? " (dossier introuvable)" : ""));
                        return;
                    }
                    ResponseBody rb = resp.body();
                    byte[] all = rb != null ? rb.bytes() : new byte[0];
                    // Le parseur DOIT être namespace-aware : sinon les éléments
                    // <d:response> sont introuvables (listage = 0 élément).
                    javax.xml.parsers.DocumentBuilderFactory dbf =
                            javax.xml.parsers.DocumentBuilderFactory.newInstance();
                    dbf.setNamespaceAware(true);
                    Document doc = dbf.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(all));
                    NodeList responses = doc.getElementsByTagNameNS("DAV:", "response");
                    List<Entry> out = new ArrayList<>();
                    for (int i = 0; i < responses.getLength(); i++) {
                        Element r = (Element) responses.item(i);
                        String href = text(r, "href");
                        if (href == null) continue;
                        Entry e = new Entry();
                        e.href = href.startsWith("http") ? href : originOf(baseUrl) + href;
                        String cleanHref = href.replaceAll("/+$", "");
                        String name = cleanHref.substring(cleanHref.lastIndexOf('/') + 1);
                        try { name = java.net.URLDecoder.decode(name, "UTF-8"); } catch (Exception ignored) { }
                        if (name.isEmpty()) continue;
                        e.name = name;
                        e.size = parseLong(text(r, "getcontentlength"));
                        e.isDirectory = r.getElementsByTagNameNS("DAV:", "collection").getLength() > 0;
                        e.lastModified = text(r, "getlastmodified");
                        out.add(e);
                    }
                    cb.onResult(true, out, "OK");
                }
            } catch (Exception ex) {
                cb.onResult(false, new ArrayList<>(), ex.getClass().getSimpleName() + ": " + ex.getMessage());
            }
        }, "webdav-list").start();
    }

    /** Télécharge un fichier distant. */
    public static void download(String url, String user, String pass, File dest, SimpleCallback cb) {
        new Thread(() -> {
            try {
                Request req = new Request.Builder().url(safeUrl(url))
                        .header("Authorization", auth(user, pass)).get().build();
                try (Response resp = CLIENT.newCall(req).execute()) {
                    if (!resp.isSuccessful() || resp.body() == null) {
                        cb.onDone(false, "HTTP " + resp.code()); return;
                    }
                    try (InputStream in = resp.body().byteStream();
                         java.io.FileOutputStream os = new java.io.FileOutputStream(dest)) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                    }
                    cb.onDone(true, dest.getAbsolutePath());
                }
            } catch (Exception ex) { cb.onDone(false, ex.getMessage()); }
        }, "webdav-dl").start();
    }

    /** Upload (PUT). */
    public static void upload(String folderUrl, String user, String pass, File local, String remoteName, SimpleCallback cb) {
        new Thread(() -> {
            try {
                Request req = new Request.Builder()
                        .url(safeUrl(folderUrl + remoteName))
                        .header("Authorization", auth(user, pass))
                        .put(RequestBody.create(local, OCTET))
                        .build();
                try (Response resp = CLIENT.newCall(req).execute()) {
                    cb.onDone(resp.isSuccessful(), "HTTP " + resp.code());
                }
            } catch (Exception ex) { cb.onDone(false, ex.getMessage()); }
        }, "webdav-put").start();
    }

    /** Supprime un fichier distant après confirmation explicite dans l'interface. */
    public static void delete(String url, String user, String pass, SimpleCallback cb) {
        new Thread(() -> {
            try {
                Request req = new Request.Builder()
                        .url(safeUrl(url))
                        .header("Authorization", auth(user, pass))
                        .method("DELETE", null)
                        .build();
                try (Response resp = CLIENT.newCall(req).execute()) {
                    cb.onDone(resp.isSuccessful(), "HTTP " + resp.code());
                }
            } catch (Exception ex) { cb.onDone(false, ex.getMessage()); }
        }, "webdav-delete").start();
    }

    /** Crée les dossiers (MKCOL) manquants d'un chemin relatif sous rootBase. */
    public static void ensureFolders(String rootBase, String user, String pass, String relative, SimpleCallback cb) {
        new Thread(() -> {
            String path = "";
            boolean ok = true;
            String message = "OK";
            for (String seg : relative.split("/")) {
                if (seg.isEmpty()) continue;
                path += "/" + seg;
                String fullUrl = rootBase + path.substring(1) + "/";
                if (KNOWN_FOLDERS.contains(fullUrl)) continue;
                try {
                    Request req = new Request.Builder()
                            .url(safeUrl(fullUrl))
                            .header("Authorization", auth(user, pass))
                            .method("MKCOL", RequestBody.create(new byte[0], null))
                            .build();
                    try (Response resp = CLIENT.newCall(req).execute()) {
                        int code = resp.code();
                        // 201 = créé, 405 = existe déjà, 301 = redirection (dossier existant avec un autre nom)
                        if (code != 201 && code != 405 && code != 301) {
                            ok = false; message = "MKCOL " + path + " : HTTP " + code;
                            break;
                        }
                        KNOWN_FOLDERS.add(fullUrl);
                    }
                } catch (Exception ex) {
                    ok = false; message = "MKCOL " + path + " : " + ex.getMessage();
                    break;
                }
            }
            if (cb != null) cb.onDone(ok, message);
        }, "webdav-mkcol").start();
    }

    private static String originOf(String url) {
        try { java.net.URL u = new java.net.URL(url); return u.getProtocol() + "://" + u.getAuthority(); }
        catch (Exception e) { return ""; }
    }

    private static String text(Element parent, String localName) {
        NodeList l = parent.getElementsByTagNameNS("DAV:", localName);
        return l.getLength() == 0 ? null : l.item(0).getTextContent();
    }

    private static long parseLong(String s) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return 0; }
    }
}
