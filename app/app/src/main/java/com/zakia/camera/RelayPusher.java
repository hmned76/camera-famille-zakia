package com.zakia.camera;

import java.util.Arrays;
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
 * Fonctionne à la maison (Wi-Fi) comme en 4G : l'app pousse vers l'URL
 * publique du portail.
 */
public final class RelayPusher {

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

    /** true si un viewer regarde le site (le serveur nous le dit). */
    private static volatile boolean wanted = false;
    private static volatile boolean pollerStarted = false;

    private static final OkHttpClient CLIENT;

    static {
        Dispatcher d = new Dispatcher();
        d.setMaxRequests(4);
        d.setMaxRequestsPerHost(4);
        CLIENT = new OkHttpClient.Builder()
                .dispatcher(d)
                .connectTimeout(5, TimeUnit.SECONDS)
                .writeTimeout(6, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build();
    }

    private RelayPusher() { }

    /**
     * Démarre la surveillance : toutes les 5 s, demande au serveur si quelqu'un
     * regarde le direct. Si oui, les images sont envoyées ; sinon on ne consomme
     * ni batterie ni données pour rien.
     */
    public static synchronized void start() {
        if (pollerStarted) return;
        pollerStarted = true;
        Thread t = new Thread(() -> {
            while (true) {
                boolean ok = false;
                for (String base : new String[]{BASE_PUBLIC, BASE_LAN}) {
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
        t.setDaemon(true);
        t.start();
    }

    /** Envoie une image du flux (jpg[0..len]) vers le site. */
    public static void push(String cameraName, byte[] jpg, int len) {
        if (!wanted) return;                 // personne ne regarde → on n'envoie rien
        if (jpg == null || len <= 0) return;
        final String folder = PlaybackActivity.safeFolderName(cameraName);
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
}
