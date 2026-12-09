package com.zakia.camera;

import android.util.Log;
import com.ilnk.IlnkApiMgr;
import com.ilnk.bean.IlnkDevice;
import com.ilnk.utils.IlnkUtils;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Vérifie si une caméra est joignable via P2P (local OU à distance par 5G).
 * Même mécanique que YSxLite : DevConnect -> événement session (iLnk_Event type 0) -> DevDisconnect.
 */
public class StatusBridge {

    private static final String TAG = "StatusBridge";

    /** Statuts de session reçus du SDK (calibrés sur le terrain). */
    private static final java.util.Map<String, AtomicInteger> lastStatus = new java.util.concurrent.ConcurrentHashMap<>();

    /** Appelé par ZakiaApp.iLnk_Event quand type == 0 (statut de session). */
    static void onSessionEvent(String devId, int status) {
        AtomicInteger a = lastStatus.get(devId);
        if (a != null) { a.set(status); Log.d(TAG, "session dev=" + devId + " status=" + status); }
    }

    public interface CheckCallback {
        void onDone(String uid, boolean online, int status);
    }

    /** Test de connexion rapide (sans flux vidéo). */
    public static void check(String uid, CheckCallback cb) {
        new Thread(() -> {
            int status = -999;
            boolean connected = false;
            try {
                if (!ZakiaApp.isSdkReady()) { cb.onDone(uid, false, -998); return; }

                IlnkDevice dev = IlnkUtils.buildDevice(uid, uid, "");
                if (dev == null) { cb.onDone(uid, false, -997); return; }

                AtomicInteger slot = new AtomicInteger(-999);
                lastStatus.put(uid, slot);

                CountDownLatch latch = new CountDownLatch(1);
                // L'écouteur est enregistré AVANT DevConnect : l'événement de
                // session peut arriver dès la fin de l'appel DevConnect.
                ZakiaApp.SdkEventListener listener = (devId, session, type, buf, len) -> {
                    if (type == 0 && uid.equalsIgnoreCase(devId)) {
                        int s = slot.get();
                        // Dans le SDK, status == 10 = caméra réellement connectée (prête)
                        if (s == 10) latch.countDown();
                    }
                };
                ZakiaApp.addListener(listener);
                try {
                    int ret = IlnkApiMgr.DevConnect(dev, 0);
                    Log.d(TAG, "DevConnect(" + uid + ") ret=" + ret);

                    // la connexion P2P peut prendre plusieurs secondes
                    latch.await(10, TimeUnit.SECONDS);
                    status = slot.get();
                    connected = (status == 10);
                } finally {
                    // Retirer l'écouteur : sinon la liste grossit à chaque
                    // vérification (fuite de mémoire + callbacks en double).
                    ZakiaApp.removeListener(listener);
                }
            } catch (Throwable t) {
                Log.e(TAG, "check failed " + uid, t);
            } finally {
                try { IlnkApiMgr.DevDisconnect(uid); } catch (Throwable ignored) { }
                lastStatus.remove(uid);
            }
            final boolean ok = connected;
            final int st = status;
            cb.onDone(uid, ok, st);
        }, "zakia-status").start();
    }
}
