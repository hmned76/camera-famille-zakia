package com.zakia.camera;

import android.util.Log;
import com.ilnk.IlnkApiMgr;
import com.ilnk.bean.IlnkDevice;
import com.ilnk.constants.IlnkConstant;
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

    /** Appelé par ZakiaApp.iLnk_Event quand type == 0 (statut de session). */
    static void onSessionEvent(String devId, int status) {
        Log.d(TAG, "session dev=" + devId + " status=" + status);
    }

    public interface CheckCallback {
        void onDone(String uid, boolean online, int status);
    }

    /**
     * Test de connexion — MÉCANIQUE YSxLite complète :
     * 1. DevQuery : le serveur P2P est interrogé (bon serveur PYF pour « PT »)
     * 2. DevConnect avec le mot de passe « admin » : la session s'établit
     * 3. le statut passe à 10 (caméra en ligne) → LED verte
     */
    /** UID actuellement en cours de vérification (évite les doubles sessions). */
    private static final java.util.Set<String> checking = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Dernière tentative par UID (anti-martèlement : le serveur P2P ralentit si on abuse). */
    private static final java.util.Map<String, Long> lastAttempt = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long RETRY_COOLDOWN_MS = 30000;

    public static void check(String uid, CheckCallback cb) {
        if (!checking.add(uid)) { cb.onDone(uid, false, -995); return; } // déjà en cours
        Long last = lastAttempt.get(uid);
        if (last != null && System.currentTimeMillis() - last < RETRY_COOLDOWN_MS) {
            checking.remove(uid);
            cb.onDone(uid, false, -994); // trop tôt pour retenter
            return;
        }
        lastAttempt.put(uid, System.currentTimeMillis());
        new Thread(() -> {
            int status = -999;
            try {
                if (!ZakiaApp.isSdkReady()) { cb.onDone(uid, false, -998); return; }
                if (ZakiaApp.nodesMgr == null) { cb.onDone(uid, false, -996); return; }

                IlnkDevice dev = IlnkUtils.buildDevice(uid, uid, IlnkConstant.DEFAULT_DEV_PWD);
                if (dev == null) { cb.onDone(uid, false, -997); return; }
                dev.setAutoConn(5);
                if (!ZakiaApp.nodesMgr.gDevlistAddDev(dev)) {
                    IlnkDevice existing = ZakiaApp.nodesMgr.gDeviceGet(0, uid, 0);
                    if (existing != null) {
                        existing.setPwd(IlnkConstant.DEFAULT_DEV_PWD);
                        existing.setAutoConn(5);
                        ZakiaApp.nodesMgr.gDevListUpdateOne(existing);
                    }
                }

                // écouteur de l'événement de session (type 0) — MÉCANIQUE YSxLite :
                // c'est LUI qui porte le statut (10 = caméra en ligne)
                CountDownLatch latch = new CountDownLatch(1);
                AtomicInteger slot = new AtomicInteger(-999);
                ZakiaApp.SdkEventListener listener = (devId, session, type, buf, len) -> {
                    if (type == 0 && uid.equalsIgnoreCase(devId) && buf != null && len >= 4) {
                        int s = java.nio.ByteBuffer.wrap(buf).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt();
                        slot.set(s);
                        if (s == 10) latch.countDown();
                    }
                };
                ZakiaApp.addListener(listener);
                try {
                    int qret = IlnkApiMgr.DevQuery(uid);
                    int cret = IlnkApiMgr.DevConnect(dev, 0);
                    Log.d(TAG, "DevQuery(" + uid + ") ret=" + qret + ", DevConnect ret=" + cret);
                    // la session progresse (1 → 2 → 10) : la réponse arrive en < 1 s
                    latch.await(15, TimeUnit.SECONDS);
                } finally {
                    ZakiaApp.removeListener(listener);
                }
                status = slot.get();
                Log.d(TAG, "status(" + uid + ")=" + status);
            } catch (Throwable t) {
                Log.e(TAG, "check failed " + uid, t);
                try { IlnkApiMgr.DevDisconnect(uid); } catch (Throwable ignored) { }
            }
            checking.remove(uid);
            // Si la session est ÉTABLIE (10), on la GARDE ouverte comme YSxLite :
            // la caméra reste joignable et le serveur ne nous bloque pas.
            final int st = status;
            cb.onDone(uid, st == 10, st);
        }, "zakia-status").start();
    }
}
