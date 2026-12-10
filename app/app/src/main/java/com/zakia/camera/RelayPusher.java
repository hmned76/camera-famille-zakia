package com.zakia.camera;

import android.util.Log;

import org.json.JSONArray;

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

    private static final MediaType JPEG = MediaType.parse("image/jpeg");
    private static final long MIN_INTERVAL_MS = 350; // ~3 images/s par caméra

    private static final ConcurrentHashMap<String, Long> LAST = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Boolean> BUSY = new ConcurrentHashMap<>();

    /** Caméras connues (remplies dès qu'une image est poussée). */
    private static final Set<String> KNOWN = ConcurrentHashMap.newKeySet();
    /** Messages vocaux pas encore remis à un gestionnaire de caméra. */
    private static final Map<String, byte[]> PENDING_TALK = new ConcurrentHashMap<>();

    /** true si un viewer regarde le site (le serveur nous le dit). */
    private static volatile boolean wanted = false;
    private static volatile boolean pollerStarted = false;

    private static final OkHttpClient CLIENT;

    static {
        Dispatcher d = new Dispatcher();
        d.setMaxRequests(8);
        d.setMaxRequestsPerHost(8);
        CLIENT = new OkHttpClient.Builder()
                .dispatcher(d)
                .connectTimeout(5, TimeUnit.SECONDS)
                .writeTimeout(8, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build();
    }

    private RelayPusher() { }

    private static List<String> bases() {
        LinkedHashSet<String> s = new LinkedHashSet<>();
        s.add(activeBase);
        s.add(BASE_PUBLIC);
        s.add(BASE_LAN);
        return new ArrayList<>(s);
    }

    /**
     * Démarre la surveillance : demande au serveur si quelqu'un regarde le
     * direct (économie batterie) et récupère les commandes du site.
     */
    public static synchronized void start() {
        if (pollerStarted) return;
        pollerStarted = true;

        Thread need = new Thread(() -> {
            while (true) {
                boolean ok = false;
                for (String base : bases()) {
                    try {
                        Request r = new Request.Builder()
                                .url(base + "?action=need&key=" + KEY)
                                .build();
                        try (Response resp = CLIENT.newCall(r).execute()) {
                            String body = resp.body() != null ? resp.body().string() : "";
                            activeBase = base;
                            wanted = "1".equals(body.trim());
                            ok = true;
                            break;
                        }
                    } catch (Throwable ignored) { /* essayer l'adresse suivante */ }
                }
                if (!ok) {
                    wanted = false;
                    activeBase = BASE_PUBLIC; // on retentera l'URL publique en premier
                }
                try { Thread.sleep(5000); } catch (InterruptedException e) { return; }
            }
        }, "relay-need-poller");
        need.setDaemon(true);
        need.start();

        Thread cmds = new Thread(() -> {
            while (true) {
                try {
                    pollCommands();
                    retryPendingTalk();
                } catch (Throwable ignored) { }
                try { Thread.sleep(1500); } catch (InterruptedException e) { return; }
            }
        }, "relay-command-poller");
        cmds.setDaemon(true);
        cmds.start();
    }

    /** Envoie une image du flux (jpg[0..len]) vers le site. */
    public static void push(String cameraName, byte[] jpg, int len) {
        if (jpg == null || len <= 0) return;
        final String folder = PlaybackActivity.safeFolderName(cameraName);
        KNOWN.add(folder);
        if (!wanted) return;                 // personne ne regarde → on n'envoie rien
        long now = System.currentTimeMillis();

        Long prev = LAST.get(folder);
        if (prev != null && now - prev < MIN_INTERVAL_MS) return;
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

    /* --------------------------- Commandes site --------------------------- */

    private static void pollCommands() {
        for (String cam : new ArrayList<>(KNOWN)) {
            String body = null;
            for (String base : bases()) {
                try (Response resp = CLIENT.newCall(new Request.Builder()
                        .url(base + "?action=commands&key=" + KEY + "&cam=" + android.net.Uri.encode(cam))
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
