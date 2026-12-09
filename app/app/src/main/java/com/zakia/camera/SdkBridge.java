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
        public int type;
        Found(String uid, String ip, int type) { this.uid = uid; this.ip = ip; this.type = type; }
    }

    public interface SearchCallback {
        void onResult(List<Found> found);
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
                        String raw = node.getsID() == null ? "" : node.getsID().trim();
                        String uid = IlnkUtils.formatP2pID(raw);
                        String ip = node.getsIP() == null ? "" : node.getsIP().trim();
                        if (uid != null && !uid.isEmpty()) out.add(new Found(uid, ip, node.getiType()));
                    }
                }
            } catch (Throwable ignored) { }
            if (cb != null) cb.onResult(out);
        }, "zakia-search").start();
    }
}
