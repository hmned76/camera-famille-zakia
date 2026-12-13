package com.zakia.camera;

import com.ilnk.IlnkApiMgr;
import com.ilnk.bean.P2pNodeBase;
import com.ilnk.utils.IlnkUtils;

import java.util.ArrayList;
import java.util.List;

/** Pont vers le SDK P2P : recherche des caméras sur le réseau Wi-Fi local. */
public class SdkBridge {

    public static class Found {
        public String uid;
        public String ip;
        /** Nom éventuel renvoyé par la caméra (souvent vide avant appairage). */
        public String name;
        public int type;
        Found(String uid, String ip, String name, int type) {
            this.uid = uid; this.ip = ip; this.name = name; this.type = type;
        }
    }

    public interface SearchCallback {
        void onResult(List<Found> found);
    }

    private static volatile List<Found> lastFound = new ArrayList<>();

    /** Dernière liste trouvée (pour pré-remplir le nom dans l'assistant). */
    public static List<Found> lastFound() {
        return new ArrayList<>(lastFound);
    }

    /** Nom de caméra connu pour un UID, sinon chaîne vide. */
    public static String nameFor(String uid) {
        if (uid == null) return "";
        for (Found f : lastFound) {
            if (uid.equalsIgnoreCase(f.uid) && f.name != null && !f.name.trim().isEmpty()) return f.name.trim();
        }
        return "";
    }

    /** Même mécanisme que l'écran d'ajout YSxLite : DevSearch(16, 3, ...). */
    public static void searchLan(SearchCallback cb) {
        new Thread(() -> {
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
                            if (!dup) out.add(new Found(uid, ip, nm, node.getiType()));
                        }
                    }
                }
            } catch (Throwable ignored) { }
            lastFound = out;
            if (cb != null) cb.onResult(out);
        }, "zakia-search").start();
    }
}
