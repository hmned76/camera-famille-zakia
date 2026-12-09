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
 * Détection de n'importe quelle caméra reliée au routeur maison (192.168.100.1).
 * Teste chaque IP de la plage 192.168.100.1 → 254 sur les ports typiques
 * d'une caméra (80 HTTP, 554 RTSP, 8080, 8899 ONVIF...).
 * Fonctionne même si la caméra ne répond pas au multicast ONVIF.
 */
public class LanScanner {

    /** Plage du réseau maison (d'après la discussion du projet : 192.168.100.x). */
    public static final String DEFAULT_PREFIX = "192.168.100.";
    /** Ports typiques d'une caméra IP (mêmes que le portail web, config.php). */
    public static final int[] DEFAULT_PORTS = {80, 554, 8080, 8899};

    public interface Callback { void onResult(List<String> ips); }

    /** Scanne la plage et rend la liste des IP qui ont un port caméra ouvert. */
    public static void scan(Callback cb) {
        scan(DEFAULT_PREFIX, DEFAULT_PORTS, cb);
    }

    public static void scan(String prefix, int[] ports, Callback cb) {
        new Thread(() -> {
            ConcurrentHashMap<String, Boolean> found = new ConcurrentHashMap<>();
            List<String> ips = new ArrayList<>();
            for (int i = 1; i <= 254; i++) ips.add(prefix + i);
            // .1 = le routeur lui-même (port 80 toujours ouvert) → pas une caméra
            ips.remove(prefix + "1");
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
            List<String> out = new ArrayList<>(found.keySet());
            java.util.Collections.sort(out, (a, b) -> {
                int na = Integer.parseInt(a.substring(a.lastIndexOf('.') + 1));
                int nb = Integer.parseInt(b.substring(b.lastIndexOf('.') + 1));
                return Integer.compare(na, nb);
            });
            if (cb != null) cb.onResult(out);
        }, "zakia-lanscan").start();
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
