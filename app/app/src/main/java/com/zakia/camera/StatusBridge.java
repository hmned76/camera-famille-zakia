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

    public interface CheckCallback { void onDone(String uid, boolean online, int status); }

    /** Dernier code d'état connu pour une caméra (-999 si inconnu). */
    public static int lastStatus(String uid) {
        if (uid == null) return -999;
        Integer v = statuses.get(uid.toUpperCase());
        return v == null ? -999 : v;
    }

    /** ID « legacy » 100 % numérique (Yoosee/Gwell, ex. 19596003). */
    private static boolean isLegacyNumeric(String uid) {
        if (uid == null || uid.isEmpty()) return false;
        for (int i = 0; i < uid.length(); i++) {
            if (!Character.isDigit(uid.charAt(i))) return false;
        }
        return true;
    }

    /** Mots de passe à essayer. Les caméras à ID numérique (Yoosee) n'utilisent pas
     *  « admin » : on essaie « 123 » (défaut Yoosee), puis « admin », puis vide. */
    private static List<String> passwordCandidates(String uid) {
        List<String> p = new ArrayList<>();
        if (isLegacyNumeric(uid)) {
            p.add("123");
            p.add("admin");
            p.add("");
        } else {
            p.add(IlnkConstant.DEFAULT_DEV_PWD);
        }
        return p;
    }

    /** Renseigne IP + MAC : DevConnectEx1 refuse de se connecter si la MAC est nulle. */
    private static void fillNetwork(IlnkDevice d, String uid) {
        try {
            SdkBridge.Found f = SdkBridge.findFor(uid);
            if (f != null) {
                if (f.ip != null && !f.ip.isEmpty()) d.setIpAddr(f.ip);
                if (f.mac != null && !f.mac.isEmpty()) d.setMacAddr(f.mac);
            }
        } catch (Throwable ignored) { }
    }

    /** Applique un mot de passe et force le gestionnaire à retenter la session. */
    private static void applyPassword(String uid, String pwd) {
        try {
            if (ZakiaApp.nodesMgr == null) return;
            IlnkDevice d = ZakiaApp.nodesMgr.gDeviceGet(0, uid, 0);
            if (d != null) {
                d.setStatus(-1);
                d.setSit(-1);
                d.setPwd(pwd);
                d.setAutoConn(5);
                fillNetwork(d, uid);
                ZakiaApp.nodesMgr.gDevListUpdateOne(d);
            }
            ZakiaApp.nodesMgr.nodeChkAtOnce();
        } catch (Throwable ignored) { }
    }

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
                    d.setPwd(passwordCandidates(uid).get(0));
                    d.setAutoConn(5);
                    fillNetwork(d, uid);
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

                List<String> pwds = passwordCandidates(uid);
                boolean legacy = isLegacyNumeric(uid);

                // 1) enregistrer la caméra : le gestionnaire ouvre la session LUI-MÊME
                //    (gDevlistAddDev → thSessionStartEx → DevConnect interne)
                IlnkDevice dev = IlnkUtils.buildDevice(uid, uid, pwds.get(0));
                if (dev == null) {
                    // ID numérique legacy (Yoosee/Gwell, ex. 19596003) : buildDevice
                    // passe par formatP2pID qui le refuse. On construit l'appareil
                    // à la main pour que le gestionnaire tente quand même la session.
                    dev = new IlnkDevice();
                    dev.setDevId(uid);
                    dev.setDevName(uid);
                    dev.setUser(IlnkConstant.DEFAULT_DEV_USR);
                    dev.setPwd(pwds.get(0));
                }
                dev.setAutoConn(5);
                fillNetwork(dev, uid);
                if (!ZakiaApp.nodesMgr.gDevlistAddDev(dev)) {
                    IlnkDevice existingDev = ZakiaApp.nodesMgr.gDeviceGet(0, uid, 0);
                    if (existingDev != null) {
                        existingDev.setPwd(pwds.get(0));
                        existingDev.setAutoConn(5);
                        fillNetwork(existingDev, uid);
                        ZakiaApp.nodesMgr.gDevListUpdateOne(existingDev);
                    }
                }

                // 2) forcer un cycle de vérification immédiat (comme nodeChkAtOnce d'YSxLite)
                try { ZakiaApp.nodesMgr.nodeChkAtOnce(); } catch (Throwable ignored) { }

                // 3) attendre l'événement de session. Pour les caméras Yoosee à ID
                //    numérique, plusieurs mots de passe sont essayés automatiquement.
                long now = System.currentTimeMillis();
                long end = now + (legacy ? 80000 : 60000);
                long phaseEnd = now + (legacy ? 16000 : 60000);
                int pi = 0;
                while (System.currentTimeMillis() < end) {
                    Integer s = statuses.get(key);
                    if (s != null) {
                        finalStatus = s;
                        if (s == 10) break;                 // authentifié → en ligne
                        if (s == 3 || s == 4) break;         // ID invalide / hors ligne
                        if (s == 11) {                       // mauvais mot de passe
                            if (pi < pwds.size() - 1) {
                                pi++;
                                statuses.remove(key);
                                applyPassword(uid, pwds.get(pi));
                                phaseEnd = System.currentTimeMillis() + 16000;
                                continue;
                            }
                            break;
                        }
                    }
                    if (System.currentTimeMillis() > phaseEnd) {
                        if (pi < pwds.size() - 1) {
                            pi++;
                            statuses.remove(key);
                            applyPassword(uid, pwds.get(pi));
                            phaseEnd = System.currentTimeMillis() + 16000;
                            continue;
                        }
                        if (!legacy) continue;               // laisser le temps au relais
                        break;
                    }
                    Thread.sleep(1000);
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
