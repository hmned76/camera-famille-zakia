package com.zakia.camera;

import android.util.Log;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Découverte automatique des caméras ONVIF sur le réseau (WS-Discovery, UDP multicast).
 * Permet de trouver une caméra branchée sur le routeur même si elle n'utilise pas
 * le protocole P2P du SDK (ex: futures caméras YooSee/ONVIF).
 */
public class OnvifDiscovery {

    private static final String TAG = "OnvifDiscovery";

    public static class Found {
        public String ip;
        public String uuid;
        Found(String ip, String uuid) { this.ip = ip; this.uuid = uuid; }
    }

    public interface Callback { void onResult(List<Found> found); }

    private static final String PROBE =
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
            + "<e:Envelope xmlns:e=\"http://www.w3.org/2003/05/soap-envelope\""
            + " xmlns:w=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\""
            + " xmlns:d=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\""
            + " xmlns:dn=\"http://www.onvif.org/ver10/network/wsdl\">"
            + "<e:Header><w:MessageID>uuid:zakia-probe</w:MessageID>"
            + "<w:To e:mustUnderstand=\"true\">urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>"
            + "<w:Action e:mustUnderstand=\"true\">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action>"
            + "</e:Header><e:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></e:Body>"
            + "</e:Envelope>";

    public static void discover(Callback cb) {
        new Thread(() -> {
            Set<String> ips = new LinkedHashSet<>();
            List<Found> out = new ArrayList<>();
            android.net.wifi.WifiManager.MulticastLock lock = null;
            try {
                // Sans ce verrou, le Wi-Fi du téléphone filtre les réponses multicast
                // des caméras → aucune caméra ONVIF détectée.
                android.content.Context appCtx = ZakiaApp.getAppContext();
                if (appCtx != null) {
                    android.net.wifi.WifiManager wifi = (android.net.wifi.WifiManager)
                            appCtx.getApplicationContext().getSystemService(android.content.Context.WIFI_SERVICE);
                    if (wifi != null) {
                        lock = wifi.createMulticastLock("zakia-onvif");
                        lock.setReferenceCounted(false);
                        lock.acquire();
                    }
                }
            } catch (Throwable ignored) { }
            try (DatagramSocket socket = new DatagramSocket()) {
                socket.setSoTimeout(1200);
                byte[] data = PROBE.getBytes("UTF-8");
                InetAddress group = InetAddress.getByName("239.255.255.250");
                socket.send(new DatagramPacket(data, data.length, group, 3702));

                long end = System.currentTimeMillis() + 3500;
                byte[] buf = new byte[8192];
                while (System.currentTimeMillis() < end) {
                    try {
                        DatagramPacket p = new DatagramPacket(buf, buf.length);
                        socket.receive(p);
                        String resp = new String(p.getData(), 0, p.getLength(), "UTF-8");
                        String ip = p.getAddress().getHostAddress();
                        String uuid = null;
                        Matcher m = Pattern.compile("<[^>]*Address[^>]*>urn:uuid:([^<]+)<").matcher(resp);
                        if (m.find()) uuid = m.group(1).trim();
                        if (ips.add(ip)) out.add(new Found(ip, uuid));
                    } catch (Exception ignored) { }
                }
            } catch (Exception e) {
                Log.w(TAG, "discover: " + e.getMessage());
            }
            if (lock != null && lock.isHeld()) { try { lock.release(); } catch (Throwable ignored) { } }
            Log.d(TAG, "ONVIF trouvés=" + out.size());
            if (cb != null) cb.onResult(out);
        }, "onvif-disc").start();
    }
}
