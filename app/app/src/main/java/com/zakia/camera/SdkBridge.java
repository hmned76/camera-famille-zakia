package com.zakia.camera;

import com.ilnk.IlnkApiMgr;
import com.ilnk.bean.P2pNodeBase;
import com.ilnk.utils.IlnkUtils;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Pont vers le SDK P2P : recherche des caméras sur le réseau Wi-Fi local. */
public class SdkBridge {

    public static class Found {
        public String uid;
        public String ip;
        /** Nom éventuel renvoyé par la caméra (souvent vide avant appairage). */
        public String name;
        public int type;
        /** Adresse MAC (indispensable au SDK pour une connexion directe sur le LAN). */
        public String mac;
        Found(String uid, String ip, String name, int type, String mac) {
            this.uid = uid; this.ip = ip; this.name = name; this.type = type; this.mac = mac;
        }
    }

    public interface SearchCallback {
        void onResult(List<Found> found);
    }

    private static final int P2P_DISCOVERY_PORT = 8899;
    private static final Pattern DIGITS = Pattern.compile("\\d+");

    private static volatile List<Found> lastFound = new ArrayList<>();

    /** Dernière liste trouvée (pour pré-remplir le nom dans l'assistant). */
    public static List<Found> lastFound() {
        return new ArrayList<>(lastFound);
    }

    /** Infos connues (IP/MAC) pour un UID déjà découvert sur le réseau. */
    public static Found findFor(String uid) {
        if (uid == null) return null;
        for (Found f : lastFound) {
            if (uid.equalsIgnoreCase(f.uid)) return f;
        }
        return null;
    }

    /** Nom de caméra connu pour un UID, sinon chaîne vide. */
    public static String nameFor(String uid) {
        if (uid == null) return "";
        for (Found f : lastFound) {
            if (uid.equalsIgnoreCase(f.uid) && f.name != null && !f.name.trim().isEmpty()) return f.name.trim();
        }
        return "";
    }

    // ================== découverte brute (IP + MAC) ==================
    // Le SDK expose l'IP mais pas la MAC ; or DevConnectEx1 exige une MAC non nulle
    // pour se connecter en direct sur le réseau local. On récupère donc la MAC en
    // parlant directement au protocole de découverte de la caméra (port UDP 8899).

    private static final class Raw {
        String ip;
        String mac;
        String id;
        int type;
    }

    private static List<Raw> rawDiscover(int ms) {
        List<Raw> out = new ArrayList<>();
        DatagramSocket sock = null;
        try {
            sock = new DatagramSocket();
            sock.setBroadcast(true);
            sock.setSoTimeout(500);
            byte[] probe = new byte[1024];
            ByteBuffer bb = ByteBuffer.wrap(probe);
            bb.putInt(0, 1);   // commande = recherche
            bb.putInt(8, 28);  // longueur utile (comme l'app d'origine)
            long end = System.currentTimeMillis() + Math.max(600, ms);
            boolean sent = false;
            while (System.currentTimeMillis() < end) {
                if (!sent) {
                    for (String dst : new String[]{"255.255.255.255", "192.168.100.255"}) {
                        try {
                            sock.send(new DatagramPacket(probe, probe.length,
                                    InetAddress.getByName(dst), P2P_DISCOVERY_PORT));
                        } catch (Throwable ignored) { }
                    }
                    sent = true;
                }
                byte[] buf = new byte[1500];
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    sock.receive(p);
                } catch (Throwable e) {
                    continue;
                }
                int len = p.getLength();
                if (len < 68) continue;
                Raw r = new Raw();
                r.ip = p.getAddress() == null ? "" : p.getAddress().getHostAddress();
                // MAC stockée en deux blocs inversés (identique au protocole Gwell)
                r.mac = String.format(java.util.Locale.ROOT, "%02x%02x%02x%02x%02x%02x",
                        buf[61] & 0xff, buf[60] & 0xff, buf[67] & 0xff,
                        buf[66] & 0xff, buf[65] & 0xff, buf[64] & 0xff);
                r.id = parseId(buf, len);
                r.type = ((buf[20] & 0xff) << 24) | ((buf[21] & 0xff) << 16)
                        | ((buf[22] & 0xff) << 8) | (buf[23] & 0xff);
                if (r.ip != null && !r.ip.isEmpty()) out.add(r);
            }
        } catch (Throwable ignored) {
        } finally {
            try { if (sock != null) sock.close(); } catch (Throwable ignored) { }
        }
        return out;
    }

    /** ID : soit une chaîne ASCII (PTZD…), soit un entier 32 bits (Yoosee 19596003). */
    private static String parseId(byte[] buf, int len) {
        StringBuilder sb = new StringBuilder();
        boolean hasLetter = false;
        boolean printable = true;
        for (int i = 16; i < Math.min(len, 40); i++) {
            int c = buf[i] & 0xff;
            if (c == 0) break;
            if (c < 0x20 || c > 0x7e) { printable = false; break; }
            char ch = (char) c;
            if (Character.isLetter(ch)) hasLetter = true;
            sb.append(ch);
        }
        if (printable && sb.length() > 0 && hasLetter) return sb.toString().trim();
        if (len >= 20) {
            int v = ((buf[16] & 0xff) << 24) | ((buf[17] & 0xff) << 16)
                    | ((buf[18] & 0xff) << 8) | (buf[19] & 0xff);
            if (v > 0) return String.valueOf(v);
        }
        return "";
    }

    /** Même mécanisme que l'écran d'ajout YSxLite : DevSearch(16, 3, ...). */
    public static void searchLan(SearchCallback cb) {
        new Thread(() -> {
            // 1) découverte brute d'abord : IP + MAC
            List<Raw> raws = rawDiscover(1600);
            Map<String, String> macByIp = new HashMap<>();
            for (Raw r : raws) {
                if (r.mac != null && !r.mac.isEmpty()) macByIp.put(r.ip, r.mac);
            }

            // 2) découverte du SDK (donne l'ID formaté + le nom)
            List<Found> out = new ArrayList<>();
            try {
                P2pNodeBase[] arr = new P2pNodeBase[16];
                int n = IlnkApiMgr.DevSearch(16, 3, arr);
                if (n > 0) {
                    for (int i = 0; i < n && i < arr.length; i++) {
                        P2pNodeBase node = arr[i];
                        if (node == null) continue;
                        String raw = node.getsID() == null ? "" : node.getsID().trim()
                                .replace("\"", "");
                        String uid = IlnkUtils.formatP2pID(raw);
                        // Les caméras Yoosee/Gwell « legacy » ont un ID 100 % numérique
                        // (ex. 19596003) que formatP2pID refuse (il exige ≥ 9 caractères
                        // avec des lettres). On garde alors l'ID brut, sinon la caméra
                        // est découverte puis jetée → elle n'apparaît jamais dans l'app.
                        if (uid == null || uid.trim().isEmpty()) uid = raw;
                        uid = uid == null ? "" : uid.trim();
                        String ip = node.getsIP() == null ? "" : node.getsIP().trim();
                        String nm = node.getsName() == null ? "" : node.getsName().trim();
                        if (uid != null && !uid.isEmpty()) {
                            boolean dup = false;
                            for (Found f : out) {
                                if (f.uid.equalsIgnoreCase(uid)) { dup = true; break; }
                            }
                            if (!dup) out.add(new Found(uid, ip, nm, node.getiType(), macByIp.get(ip)));
                        }
                    }
                }
            } catch (Throwable ignored) { }

            // 3) compléter avec la découverte brute : MAC manquante et caméras à ID
            //    numérique que le SDK n'expose pas toujours.
            for (Found f : out) {
                if ((f.mac == null || f.mac.isEmpty()) && f.ip != null) {
                    f.mac = macByIp.get(f.ip);
                }
            }
            for (Raw r : raws) {
                if (r.id == null || r.id.isEmpty() || !DIGITS.matcher(r.id).matches()) continue;
                boolean present = false;
                for (Found f : out) {
                    if (f.uid.equalsIgnoreCase(r.id) || (f.ip != null && f.ip.equals(r.ip))) {
                        present = true;
                        if (f.mac == null || f.mac.isEmpty()) f.mac = r.mac;
                        if (f.ip == null || f.ip.isEmpty()) f.ip = r.ip;
                        break;
                    }
                }
                if (!present) out.add(new Found(r.id, r.ip, "", r.type, r.mac));
            }

            lastFound = out;
            if (cb != null) cb.onResult(out);
        }, "zakia-search").start();
    }
}
