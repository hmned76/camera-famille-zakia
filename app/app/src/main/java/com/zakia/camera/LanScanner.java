package com.zakia.camera;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Détection de n'importe quelle caméra reliée au routeur.
 * - teste les ports typiques d'une caméra (80 HTTP, 554 RTSP, 8080, 8899 ONVIF)
 * - scanne le sous-réseau du Wi-Fi ACTUEL du téléphone (ex: réseau "Virgin")
 *   PLUS le réseau maison 192.168.100.x
 * - filtre les appareils qui ne sont PAS des caméras (Pi-hole, routeur, NAS...)
 */
public class LanScanner {

    /** Plage du réseau maison (d'après la discussion du projet : 192.168.100.x). */
    public static final String DEFAULT_PREFIX = "192.168.100.";
    /** Ports typiques d'une caméra IP (mêmes que le portail web, config.php). */
    public static final int[] DEFAULT_PORTS = {80, 554, 8080, 8899};

    public interface Callback { void onResult(List<String> ips); }

    /** Scanne la plage et rend la liste des IP qui ont un port caméra ouvert. */
    public static void scan(Callback cb) {
        // sous-réseau détecté + réseau maison connu
        List<String> prefixes = new ArrayList<>();
        String p = localSubnetPrefix();
        if (p != null && !prefixes.contains(p)) prefixes.add(p);
        if (!prefixes.contains(DEFAULT_PREFIX)) prefixes.add(DEFAULT_PREFIX);
        scan(prefixes, DEFAULT_PORTS, cb);
    }

    public static void scan(String prefix, int[] ports, Callback cb) {
        List<String> one = new ArrayList<>();
        one.add(prefix);
        scan(one, ports, cb);
    }

    public static void scan(List<String> prefixes, int[] ports, Callback cb) {
        new Thread(() -> {
            ConcurrentHashMap<String, Boolean> found = new ConcurrentHashMap<>();
            List<String> ips = new ArrayList<>();
            for (String prefix : prefixes) {
                for (int i = 1; i <= 254; i++) ips.add(prefix + i);
            }
            // .1 = le routeur lui-même (port 80 toujours ouvert) → pas une caméra
            ips.remove(prefixes.get(0) + "1");
            String selfIp = localIpAddress();
            if (selfIp != null) ips.remove(selfIp);
            ExecutorService pool = Executors.newFixedThreadPool(64);
            for (final String ip : ips) {
                for (final int port : ports) {
                    pool.submit(() -> {
                        try (Socket s = new Socket()) {
                            s.connect(new InetSocketAddress(ip, port), 400);
                            found.putIfAbsent(ip, true);
                        } catch (Throwable ignored) { }
                    });
                }
            }
            pool.shutdown();
            try { pool.awaitTermination(8, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            pool.shutdownNow();

            // Filtre : ne garder que les VRAIES caméras
            List<String> candidates = new ArrayList<>(found.keySet());
            java.util.Collections.sort(candidates, (a, b) -> {
                int na = Integer.parseInt(a.substring(a.lastIndexOf('.') + 1));
                int nb = Integer.parseInt(b.substring(b.lastIndexOf('.') + 1));
                return Integer.compare(na, nb);
            });
            List<String> out = new ArrayList<>();
            for (String ip : candidates) {
                if (looksLikeCamera(ip)) out.add(ip);
            }
            if (cb != null) cb.onResult(out);
        }, "zakia-lanscan").start();
    }

    /**
     * Vérifie que l'appareil est une caméra et non un autre appareil
     * (Pi-hole, routeur, NAS...). Critères : port RTSP ouvert, ou page web
     * contenant un mot-clé caméra, ou port ONVIF 8899 ouvert.
     */
    private static boolean looksLikeCamera(String ip) {
        // RTSP (554) ou ONVIF (8899) ouvert → quasi certain que c'est une caméra
        if (portOpen(ip, 554, 600) || portOpen(ip, 8899, 600)) return true;
        // Sinon on regarde la page HTTP : le HTML d'une caméra contient un mot-clé
        String html = httpGet(ip, 80);
        if (html == null) html = httpGet(ip, 8080);
        if (html != null) {
            String low = html.toLowerCase();
            // Faux positifs typiques du réseau maison
            if (low.contains("pi-hole") || low.contains("openwrt") || low.contains("router")
                    || low.contains("fritz") || low.contains("nas") || low.contains("synology")) return false;
            if (low.contains("camera") || low.contains("caméra") || low.contains("ipcam")
                    || low.contains("onvif") || low.contains("hikvision") || low.contains("dahua")
                    || low.contains("ptz") || low.contains("webcam") || low.contains("surveillance")
                    || low.contains("video") || low.contains("cctv") || low.contains("ipc")) return true;
        }
        return false;
    }

    private static boolean portOpen(String ip, int port, int timeoutMs) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(ip, port), timeoutMs);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String httpGet(String ip, int port) {
        try {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                    new java.net.URL("http://" + ip + ":" + port + "/").openConnection();
            c.setConnectTimeout(800);
            c.setReadTimeout(1200);
            java.io.InputStream in = c.getInputStream();
            byte[] buf = new byte[2048];
            int n = in.read(buf);
            in.close();
            c.disconnect();
            return n > 0 ? new String(buf, 0, n, "UTF-8") : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Sous-réseau du Wi-Fi actuel (ex: "192.168.0." pour le réseau "Virgin"). */
    private static String localSubnetPrefix() {
        String ip = localIpAddress();
        if (ip == null) return null;
        int dot = ip.lastIndexOf('.');
        return dot > 0 ? ip.substring(0, dot + 1) : null;
    }

    /** IP locale du téléphone sur le Wi-Fi (null si en 4G/5G). */
    private static String localIpAddress() {
        try {
            for (java.util.Enumeration<java.net.NetworkInterface> en =
                     java.net.NetworkInterface.getNetworkInterfaces(); en.hasMoreElements(); ) {
                java.net.NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (java.net.InetAddress a : java.util.Collections.list(ni.getInetAddresses())) {
                    String s = a.getHostAddress();
                    if (s != null && s.contains(".") && !s.startsWith("127.")) return s;
                }
            }
        } catch (Throwable ignored) { }
        return null;
    }
}
