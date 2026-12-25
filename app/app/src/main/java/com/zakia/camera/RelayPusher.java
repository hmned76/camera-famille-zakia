package com.zakia.camera;

import android.util.Log;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Dispatcher;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Relais live : envoie les images du flux caméra au serveur (web/relay.php)
 * pour que le site affiche un vrai direct (~3 images/s) au lieu d'une photo
 * toutes les 30 s.
 *
 * Il récupère aussi les commandes du site (lampe, position, message vocal)
 * et les transmet à {@link SiteCommands}.
 *
 * Fonctionne à la maison (Wi-Fi) comme en 4G : l'app pousse vers l'URL
 * publique du portail.
 */
public final class RelayPusher {

    private static final String TAG = "RelayPusher";

    // URL publique du portail (fonctionne partout)
    private static final String BASE_PUBLIC = "https://famille-zakia.tailcd768a.ts.net/relay.php";
    // Secours : le serveur sur le réseau de la maison (si le DNS public bloque)
    private static final String BASE_LAN = "http://192.168.100.199:8088/relay.php";
    private static volatile String activeBase = BASE_PUBLIC;
    // Clé partagée avec web/config.local.php ($RELAY_KEY) — injectée au build
    private static final String KEY = "12cc9cfff7e3b8fe4ef849af07e6e477";
    /** Version de l'app, visible dans les journaux du serveur (diagnostic). */
    public static final String APP_VER = "6.18.1";

    /** URL de base du relais utilisée (publique ou LAN de secours). */
    public static String publicBaseUrl() {
        return activeBase != null && activeBase.startsWith("http") ? activeBase : BASE_PUBLIC;
    }

    /** Clé partagée du relais (accès protégé pour l'import de la photo). */
    public static String relayKey() { return KEY; }

    private static final MediaType JPEG = MediaType.parse("image/jpeg");
    private static final MediaType AUDIO = MediaType.parse("application/octet-stream");
    private static final long MIN_INTERVAL_WIFI_MS = 350;  // ~3 images/s sur Wi‑Fi
    private static final long MIN_INTERVAL_MOBILE_MS = 650; // ~1,5 image/s en 4G/5G

    /** Vrai si le téléphone est sur Wi‑Fi (mis à jour sur changement de réseau). */
    private static volatile boolean onWifi = false;

    private static final ConcurrentHashMap<String, Long> LAST = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Boolean> BUSY = new ConcurrentHashMap<>();
    /** Audio caméra : regroupe les petites trames G.711 en paquets de ~100 ms. */
    private static final Map<String, ByteArrayOutputStream> AUDIO_BUFFERS = new ConcurrentHashMap<>();
    private static final Map<String, Long> AUDIO_LAST = new ConcurrentHashMap<>();
    private static final Set<String> AUDIO_BUSY = ConcurrentHashMap.newKeySet();
    private static final Set<String> AUDIO_WANTED = ConcurrentHashMap.newKeySet();
    private static final Object AUDIO_LOCK = new Object();

    /** Caméras connues (remplies dès qu'une image est poussée). */
    private static final Set<String> KNOWN = ConcurrentHashMap.newKeySet();

    /** Déclare une caméra connue même si aucune image n'a encore été poussée
     *  (permet de recevoir les commandes site/reconnect dès le démarrage). */
    public static void seedKnown(String cameraName) {
        if (cameraName == null) return;
        String folder = PlaybackActivity.safeFolderName(cameraName);
        if (!folder.isEmpty()) KNOWN.add(folder);
    }
    /** Messages vocaux pas encore remis à un gestionnaire de caméra. */
    private static final Map<String, byte[]> PENDING_TALK = new ConcurrentHashMap<>();

    /** true sur le téléphone passerelle ; false sur un 2e téléphone « observateur ». */
    private static volatile boolean enabled = true;
    /** true si un viewer regarde le site (le serveur nous le dit). */
    private static volatile boolean wanted = false;
    private static volatile boolean pollerStarted = false;
    /** Dernier instant où quelqu'un regardait (pour relâcher la cadence si inactif). */
    private static volatile long lastActiveMs = 0;

    private static final OkHttpClient CLIENT;

    static {
        Dispatcher d = new Dispatcher();
        d.setMaxRequests(8);
        d.setMaxRequestsPerHost(8);
        CLIENT = new OkHttpClient.Builder()
                .dispatcher(d)
                .connectTimeout(3, TimeUnit.SECONDS)
                .writeTimeout(8, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build();
    }

    private RelayPusher() { }

    /**
     * Changement de réseau (Wi‑Fi ↔ 4G/5G) : on repart de l'URL publique et on
     * jette les connexions ouvertes sur l'ancien réseau (sinon chaque requête
     * attend un timeout et tout paraît très lent en 4G).
     */
    public static void setNetwork(boolean wifi) {
        onWifi = wifi;
        activeBase = BASE_PUBLIC;
        wanted = false;
        AUDIO_WANTED.clear();
        LAST.clear();
        try { CLIENT.connectionPool().evictAll(); } catch (Throwable ignored) { }
    }

    /** L'adresse LAN de la maison n'est utile que sur le Wi‑Fi de la maison. */
    private static boolean onHomeLan() {
        if (!onWifi) return false;
        try {
            java.util.Enumeration<java.net.NetworkInterface> en =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                java.net.NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (java.net.InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    java.net.InetAddress a = ia.getAddress();
                    if (a instanceof java.net.Inet4Address
                            && a.getHostAddress().startsWith("192.168.100.")) return true;
                }
            }
        } catch (Throwable ignored) { }
        return false;
    }

    private static long minIntervalMs() {
        return onWifi ? MIN_INTERVAL_WIFI_MS : MIN_INTERVAL_MOBILE_MS;
    }

    /**
     * Le site signale qu'il regarde (commande « reconnect ») : on pousse les
     * images dès maintenant, sans attendre le prochain cycle « need ».
     * Le poller corrigera tout seul à la prochaine réponse du serveur.
     */
    public static void forceWanted() {
        wanted = true;
        lastActiveMs = System.currentTimeMillis();
    }

    /** Fréquence de « quelqu'un regarde ? » : plus réactif en 4G/5G. */
    private static long needIntervalMs() {
        // Réactif quand quelqu'un regarde (ou vient de regarder) ; sinon on
        // relâche la cadence pour économiser batterie/chauffe en 4G/5G.
        if (wanted || System.currentTimeMillis() - lastActiveMs < 120000) {
            return onWifi ? 1000 : 1500;
        }
        return onWifi ? 2000 : 3000;
    }

    /** Fréquence de récupération des commandes du site (lampe, position…). */
    private static long commandsIntervalMs() {
        if (wanted || System.currentTimeMillis() - lastActiveMs < 120000) {
            return onWifi ? 1000 : 900;
        }
        return onWifi ? 1200 : 1500;
    }

    private static List<String> bases() {
        LinkedHashSet<String> s = new LinkedHashSet<>();
        s.add(activeBase);
        s.add(BASE_PUBLIC);
        if (onHomeLan()) s.add(BASE_LAN); // jamais en 4G/5G : éviter les délais d'attente
        return new ArrayList<>(s);
    }

    private static String relaySafe(String value) {
        return value == null ? "" : value.trim().replaceAll("[^A-Za-z0-9]+", "_").replaceAll("^_+|_+$", "");
    }

    /** N'envoie le son que pour la caméra dont le visiteur a cliqué « Écouter ». */
    private static void updateAudioWanted() {
        boolean ok = false;
        for (String base : bases()) {
            try (Response response = CLIENT.newCall(new Request.Builder()
                    .url(base + "?action=audio_need&key=" + KEY)
                    .build()).execute()) {
                String body = response.body() != null ? response.body().string() : "[]";
                JSONArray arr = new JSONArray(body);
                Set<String> current = ConcurrentHashMap.newKeySet();
                for (int i = 0; i < arr.length(); i++) {
                    String key = relaySafe(arr.optString(i, ""));
                    if (!key.isEmpty()) current.add(key);
                }
                AUDIO_WANTED.clear();
                AUDIO_WANTED.addAll(current);
                activeBase = base;
                ok = true;
                break;
            } catch (Throwable ignored) { }
        }
        if (!ok) AUDIO_WANTED.clear();
    }

    /**
     * Démarre la surveillance : demande au serveur si quelqu'un regarde le
     * direct (économie batterie) et récupère les commandes du site.
     */
    public static synchronized void start() {
        enabled = true;
        if (pollerStarted) return;
        pollerStarted = true;

        Thread need = new Thread(() -> {
            while (true) {
                if (!enabled) {
                    try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
                    continue;
                }
                boolean ok = false;
                for (String base : bases()) {
                    try {
                        Request r = new Request.Builder()
                                .url(base + "?action=need&key=" + KEY + "&v=" + APP_VER)
                                .build();
                        try (Response resp = CLIENT.newCall(r).execute()) {
                            String body = resp.body() != null ? resp.body().string() : "";
                            activeBase = base;
                            wanted = "1".equals(body.trim());
                            if (wanted) lastActiveMs = System.currentTimeMillis();
                            ok = true;
                            break;
                        }
                    } catch (Throwable ignored) { /* essayer l'adresse suivante */ }
                }
                if (!ok) {
                    wanted = false;
                    activeBase = BASE_PUBLIC; // on retentera l'URL publique en premier
                }
                if (wanted) updateAudioWanted();
                else AUDIO_WANTED.clear();
                try { Thread.sleep(needIntervalMs()); } catch (InterruptedException e) { return; }
            }
        }, "relay-need-poller");
        need.setDaemon(true);
        need.start();

        Thread cmds = new Thread(() -> {
            while (true) {
                if (!enabled) {
                    try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
                    continue;
                }
                try {
                    pollCommands();
                    retryPendingTalk();
                } catch (Throwable ignored) { }
                try { Thread.sleep(commandsIntervalMs()); } catch (InterruptedException e) { return; }
            }
        }, "relay-command-poller");
        cmds.setDaemon(true);
        cmds.start();
    }

    /** Met le relais en pause (téléphone « observateur », pas la passerelle). */
    public static void stop() {
        enabled = false;
        wanted = false;
        AUDIO_WANTED.clear();
        LAST.clear();
        synchronized (AUDIO_LOCK) {
            for (ByteArrayOutputStream buffer : AUDIO_BUFFERS.values()) buffer.reset();
        }
    }

    /** Envoie une image du flux (jpg[0..len]) vers le site. */
    public static void push(String cameraName, byte[] jpg, int len) {
        if (!enabled || jpg == null || len <= 0) return;
        final String folder = PlaybackActivity.safeFolderName(cameraName);
        KNOWN.add(folder);
        if (!wanted) return;                 // personne ne regarde → on n'envoie rien
        long now = System.currentTimeMillis();

        Long prev = LAST.get(folder);
        if (prev != null && now - prev < minIntervalMs()) return;
        if (Boolean.TRUE.equals(BUSY.get(folder))) return; // pas d'empilement si réseau lent

        LAST.put(folder, now);
        BUSY.put(folder, true);

        final byte[] copy = Arrays.copyOf(jpg, len);
        String url = activeBase + "?action=push&key=" + KEY + "&cam=" + android.net.Uri.encode(folder);
        Request req = new Request.Builder()
                .url(url)
                .post(RequestBody.create(copy, JPEG))
                .build();

        CLIENT.newCall(req).enqueue(new Callback() {
            @Override public void onFailure(Call call, java.io.IOException e) {
                BUSY.put(folder, false); // silencieux : la prochaine image réessaiera
            }
            @Override public void onResponse(Call call, Response response) {
                response.close();
                BUSY.put(folder, false);
            }
        });
    }

    /** Relaye les trames audio reçues du SDK, uniquement quand un visiteur
     *  regarde le direct. Les octets sont du G.711 A-law et restent éphémères. */
    public static void pushAudio(String cameraName, byte[] data, int len) {
        if (!enabled || data == null || len <= 0) return;
        final String folder = PlaybackActivity.safeFolderName(cameraName);
        final String key = relaySafe(folder);
        if (!wanted || !AUDIO_WANTED.contains(key)) {
            synchronized (AUDIO_LOCK) {
                ByteArrayOutputStream old = AUDIO_BUFFERS.get(folder);
                if (old != null) old.reset();
            }
            return;
        }
        KNOWN.add(folder);
        byte[] chunk = null;
        synchronized (AUDIO_LOCK) {
            if (!wanted || !enabled || !AUDIO_WANTED.contains(key)) return;
            ByteArrayOutputStream buffer = AUDIO_BUFFERS.computeIfAbsent(folder, k -> new ByteArrayOutputStream());
            buffer.write(data, 0, Math.min(len, data.length));
            long now = System.currentTimeMillis();
            long prev = AUDIO_LAST.getOrDefault(folder, 0L);
            // Au plus ~100 ms de latence. Si le réseau est lent, on regroupe
            // jusqu'à 1 s au lieu d'empiler des milliers de requêtes.
            if (buffer.size() > 8000) {
                buffer.reset(); // une perte courte vaut mieux qu'un son en retard
                AUDIO_LAST.put(folder, now);
                return;
            }
            if (now - prev < 100 || buffer.size() < 160) return;
            if (AUDIO_BUSY.contains(folder)) return;
            chunk = buffer.toByteArray();
            buffer.reset();
            AUDIO_BUSY.add(folder);
            AUDIO_LAST.put(folder, now);
        }
        if (chunk == null) return;
        String url = activeBase + "?action=audio_push&key=" + KEY + "&cam=" + android.net.Uri.encode(folder);
        Request req = new Request.Builder().url(url).post(RequestBody.create(chunk, AUDIO)).build();
        CLIENT.newCall(req).enqueue(new Callback() {
            @Override public void onFailure(Call call, java.io.IOException e) {
                synchronized (AUDIO_LOCK) { AUDIO_BUSY.remove(folder); }
            }
            @Override public void onResponse(Call call, Response response) {
                response.close();
                synchronized (AUDIO_LOCK) { AUDIO_BUSY.remove(folder); }
            }
        });
    }

    /** Client HTTP partagé pour les observateurs (images relayées + commandes). */
    public static OkHttpClient sharedClient() {
        return OBSERVER_CLIENT;
    }

    private static final OkHttpClient OBSERVER_CLIENT = new OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build();

    /* --------------------------- Commandes site --------------------------- */

    private static void pollCommands() {
        for (String cam : new ArrayList<>(KNOWN)) {
            String body = null;
            for (String base : bases()) {
                try (Response resp = CLIENT.newCall(new Request.Builder()
                        .url(base + "?action=commands&key=" + KEY + "&v=" + APP_VER + "&cam=" + android.net.Uri.encode(cam))
                        .build()).execute()) {
                    activeBase = base;
                    if (resp.body() != null) body = resp.body().string();
                    break;
                } catch (Throwable ignored) { }
            }
            if (body == null) continue;
            try {
                JSONArray arr = new JSONArray(body);
                for (int i = 0; i < arr.length(); i++) {
                    String c = arr.optString(i, "");
                    if (c.isEmpty()) continue;
                    if ("talk".equals(c)) {
                        downloadTalk(cam);
                    } else if (!SiteCommands.dispatch(cam, c)) {
                        Log.w(TAG, "Aucune caméra « " + cam + " » pour la commande " + c);
                    }
                }
            } catch (Throwable ignored) { }
        }
    }

    private static void downloadTalk(String cam) {
        for (String base : bases()) {
            try (Response resp = CLIENT.newCall(new Request.Builder()
                    .url(base + "?action=talkaudio&key=" + KEY + "&cam=" + android.net.Uri.encode(cam))
                    .build()).execute()) {
                activeBase = base;
                if (resp.body() != null) {
                    byte[] wav = resp.body().bytes();
                    if (wav.length > 200 && !SiteCommands.talk(cam, wav)) {
                        PENDING_TALK.put(cam, wav); // caméra pas encore prête : on réessaiera
                    }
                }
                return;
            } catch (Throwable ignored) { }
        }
    }

    private static void retryPendingTalk() {
        for (Map.Entry<String, byte[]> e : new ArrayList<>(PENDING_TALK.entrySet())) {
            if (SiteCommands.talk(e.getKey(), e.getValue())) {
                PENDING_TALK.remove(e.getKey());
            }
        }
    }
}
