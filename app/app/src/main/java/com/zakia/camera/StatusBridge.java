package com.zakia.camera;

import android.util.Log;

import com.ilnk.bean.IlnkDevice;
import com.ilnk.constants.IlnkConstant;
import com.ilnk.utils.IlnkUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/** Une seule connexion P2P partagée entre l'accueil et l'écran Live. */
public final class StatusBridge {
    private static final String TAG = "StatusBridge";
    private static final ConcurrentHashMap<String, Integer> statuses = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Integer> sessions = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, List<CheckCallback>> pending = new ConcurrentHashMap<>();

    private StatusBridge() { }

    /** Mot de passe P2P : les caméras Yoosee/Gwell « legacy » (ID 100 % numérique,
     *  ex. 19596003) utilisent « 123 » par défaut, pas « admin ». */
    private static String pwdFor(String uid) {
        try {
            if (IlnkUtils.formatP2pID(uid) == null) return "123";
        } catch (Throwable ignored) { }
        return IlnkConstant.DEFAULT_DEV_PWD;
    }

    public interface CheckCallback { void onDone(String uid, boolean online, int status); }

    /** Appelé par le callback natif. On mémorise le statut ET le numéro de session.
     *  Miroir du modèle UI d'YSxLite (UpdateDevStatus) : le gestionnaire garde son
     *  propre cycle, notre copie sert aux LED et au Live. */
    static void onSessionEvent(String uid, int session, int status) {
        statuses.put(uid.toUpperCase(), status);
        if (session >= 0) sessions.put(uid.toUpperCase(), session);
        Log.d(TAG, "session dev=" + uid + " sit=" + session + " status=" + status);
        try {
            if (ZakiaApp.nodesMgr != null) {
                IlnkDevice d = ZakiaApp.nodesMgr.gDeviceGet(0, uid, 0);
                if (d != null && d.getStatus() != status) {
                    d.setStatus(status);
                    d.setSit(session);
                }
            }
        } catch (Throwable ignored) { }
    }

    public static int sessionFor(String uid) {
        Integer value = sessions.get(uid.toUpperCase());
        if (value != null) return value;
        try {
            IlnkDevice d = ZakiaApp.nodesMgr == null ? null : ZakiaApp.nodesMgr.gDeviceGet(0, uid, 0);
            if (d != null && d.getSit() >= 0) return d.getSit();
        } catch (Throwable ignored) { }
        return 0;
    }

    /** Test de connexion — MÉCANIQUE YSxLite stricte :
     *  YSxLite ne fait JAMAIS de DevConnect manuel depuis l'interface. Elle enregistre
     *  la caméra dans IlnkP2pNodesMgr (mot de passe « admin », autoConn=5) : c'est le
     *  gestionnaire qui ouvre la session et la maintient (reconnexion auto, même en 4G
     *  via le relais). On attend l'événement de session, sans jamais déconnecter. */
    /** Reconnexion complète : efface le statut cached (session morte → statut 10
     *  périmé) et relance le cycle du gestionnaire, comme YSxLite qui rétablit
     *  ses sessions via thSessionReStartEx quand elles tombent. */
    public static void recheck(String uid, CheckCallback cb) {
        if (uid == null || uid.trim().isEmpty()) { cb.onDone(uid, false, -997); return; }
        String key = uid.toUpperCase();
        statuses.remove(key);
        sessions.remove(key);
        try {
            if (ZakiaApp.nodesMgr != null) {
                IlnkDevice d = ZakiaApp.nodesMgr.gDeviceGet(0, uid, 0);
                if (d != null) {
                    d.setStatus(-1);        // forcer le gestionnaire à reconnecter
                    d.setSit(-1);
                    d.setPwd(pwdFor(uid));
                    d.setAutoConn(5);
                    ZakiaApp.nodesMgr.gDevListUpdateOne(d);
                }
                ZakiaApp.nodesMgr.nodeChkAtOnce();
            }
        } catch (Throwable ignored) { }
        new Thread(() -> {
            // laisser le gestionnaire tenter la reconnexion avant de retester
            try { Thread.sleep(4000); } catch (InterruptedException e) { return; }
            check(uid, cb);
        }, "zakia-recheck-" + key).start();
    }

    public static void check(String uid, CheckCallback cb) {
        if (uid == null || uid.trim().isEmpty()) { cb.onDone(uid, false, -997); return; }
        String key = uid.toUpperCase();
        Integer current = statuses.get(key);
        if (current != null && current == 10) { cb.onDone(uid, true, 10); return; }
        List<CheckCallback> callbacks = new ArrayList<>();
        callbacks.add(cb);
        List<CheckCallback> existing = pending.putIfAbsent(key, callbacks);
        if (existing != null) { synchronized (existing) { existing.add(cb); } return; }
        new Thread(() -> {
            int finalStatus = statuses.getOrDefault(key, -999);
            try {
                if (!ZakiaApp.isSdkReady()) { finalStatus = -998; return; }
                if (ZakiaApp.nodesMgr == null) { finalStatus = -996; return; }

                // 1) enregistrer la caméra : le gestionnaire ouvre la session LUI-MÊME
                //    (gDevlistAddDev → thSessionStartEx → DevConnect interne)
                IlnkDevice dev = IlnkUtils.buildDevice(uid, uid, pwdFor(uid));
                if (dev == null) {
                    // ID numérique legacy (Yoosee/Gwell, ex. 19596003) : buildDevice
                    // passe par formatP2pID qui le refuse. On construit l'appareil
                    // à la main pour que le gestionnaire tente quand même la session.
                    dev = new IlnkDevice();
                    dev.setDevId(uid);
                    dev.setDevName(uid);
                    dev.setUser(IlnkConstant.DEFAULT_DEV_USR);
                    dev.setPwd(pwdFor(uid));
                }
                dev.setAutoConn(5);
                if (!ZakiaApp.nodesMgr.gDevlistAddDev(dev)) {
                    IlnkDevice existingDev = ZakiaApp.nodesMgr.gDeviceGet(0, uid, 0);
                    if (existingDev != null) {
                        existingDev.setPwd(pwdFor(uid));
                        existingDev.setAutoConn(5);
                        ZakiaApp.nodesMgr.gDevListUpdateOne(existingDev);
                    }
                }

                // 2) forcer un cycle de vérification immédiat (comme nodeChkAtOnce d'YSxLite)
                try { ZakiaApp.nodesMgr.nodeChkAtOnce(); } catch (Throwable ignored) { }

                // 3) attendre l'événement de session — le relais 4G peut être lent :
                //    YSxLite laisse le gestionnaire réessayer sans couper. On patiente
                //    jusqu'à 60 s en sortant dès que ça passe à 10.
                long end = System.currentTimeMillis() + 60000;
                while (System.currentTimeMillis() < end) {
                    Integer s = statuses.get(key);
                    if (s != null) {
                        finalStatus = s;
                        if (s == 10) break;
                    }
                    Thread.sleep(1500);
                }
                Log.i(TAG, "statut final " + uid + " = " + finalStatus);
            } catch (Throwable t) {
                Log.e(TAG, "check failed " + uid, t);
            } finally {
                pending.remove(key);
                List<CheckCallback> copy;
                synchronized (callbacks) { copy = new ArrayList<>(callbacks); }
                final int result = finalStatus;
                for (CheckCallback c : copy) {
                    try { c.onDone(uid, result == 10, result); } catch (Throwable t) { Log.e(TAG, "callback", t); }
                }
            }
        }, "zakia-p2p-" + key).start();
    }
}
