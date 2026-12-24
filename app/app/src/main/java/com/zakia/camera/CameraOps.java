package com.zakia.camera;

import android.util.Log;

import com.ilnk.IlnkApiMgr;
import com.ilnk.bean.IntegerBean;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Exécution des commandes envoyées depuis le site web, avec la même
 * mécanique que l'écran Live de l'application.
 */
public final class CameraOps {

    private static final String TAG = "CameraOps";

    /** PTZ : file sérialisée, sinon le STOP peut dépasser la dernière direction. */
    private static final ExecutorService PTZ_QUEUE = Executors.newSingleThreadExecutor();

    private CameraOps() { }

    public static void exec(String uid, int sit, String cmd) {
        if (uid == null || cmd == null) return;
        if (sit < 0) sit = 0;
        try {
            if (cmd.startsWith("lamp:")) {
                setInt(uid, sit, IlnkApiMgr.AvCtrl.PEER_LIGHTFILL_ONOFF, cmd.endsWith(":1"));
            } else if (cmd.startsWith("ir:")) {
                setInt(uid, sit, IlnkApiMgr.AvCtrl.PEER_IRCUT_ONOFF, cmd.endsWith(":1"));
            } else if (cmd.startsWith("mic:")) {
                // Même commande que le bouton micro de l'écran Live.
                setRaw(uid, sit, 3, cmd.endsWith(":1") ? 1 : 0);
            } else if (cmd.startsWith("speaker:")) {
                setRaw(uid, sit, 2, cmd.endsWith(":1") ? 1 : 0);
            } else if (cmd.equals("center")) {
                // Même séquence que le bouton « recentrer » de l'écran Live.
                ptz(uid, sit, 0, 10, 10);
                ptz(uid, sit, 0, 10, 0);
            } else if (cmd.startsWith("ptz:")) {
                String[] p = cmd.split(":");
                if (p.length == 4) {
                    ptz(uid, sit, Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "Commande impossible : " + cmd, t);
        }
    }

    /** Éclairage / IR (AV_CMD). */
    private static void setInt(String uid, int sit, int subCmd, boolean on) {
        IntegerBean b = new IntegerBean();
        b.setValue(on ? 1 : 0);
        IlnkApiMgr.AsynCmdSend(uid, sit, IlnkApiMgr.CmdType.AV_CMD, subCmd, b);
        Log.d(TAG, "AV cmd=" + subCmd + " value=" + (on ? 1 : 0));
    }

    private static void setRaw(String uid, int sit, int subCmd, int value) {
        IntegerBean b = new IntegerBean();
        b.setValue(value);
        IlnkApiMgr.AsynCmdSend(uid, sit, IlnkApiMgr.CmdType.AV_CMD, subCmd, b);
        Log.d(TAG, "AV cmd=" + subCmd + " value=" + value);
    }

    /** PTZ : commande CUSTOM 20553 (type, param, value) — identique à l'écran Live. */
    public static void ptz(String uid, int sit, int type, int param, int value) {
        PTZ_QUEUE.execute(() -> {
            try {
                sendPtzNow(uid, sit, type, param, value);
                Log.d(TAG, "PTZ type=" + type + " param=" + param + " value=" + value);
            } catch (Throwable t) {
                Log.e(TAG, "PTZ impossible", t);
            }
        });
    }

    /**
     * Impulsion courte et bornée pour le suivi du mouvement.
     * Un seul déplacement puis STOP, dans la même file sérialisée que les
     * commandes manuelles. Aucune répétition tant qu'une direction est tenue.
     */
    public static void ptzPulse(String uid, int sit, int direction, int durationMs) {
        if (uid == null || sit < 0 || direction < 0 || direction > 3) return;
        final int boundedMs = Math.max(150, Math.min(350, durationMs));
        PTZ_QUEUE.execute(() -> {
            try {
                sendPtzNow(uid, sit, 0, direction, 0);
                Thread.sleep(boundedMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Throwable t) {
                Log.e(TAG, "PTZ impulsion impossible", t);
            } finally {
                try {
                    sendPtzNow(uid, sit, 0, 12, 0); // STOP
                    Log.i(TAG, "PTZ auto direction=" + direction + " durée=" + boundedMs + " ms + STOP");
                } catch (Throwable t) {
                    Log.e(TAG, "PTZ STOP impossible après impulsion", t);
                }
            }
        });
    }

    private static void sendPtzNow(String uid, int sit, int type, int param, int value) {
        byte[] pkt = new byte[24];
        pkt[0] = 0x01; pkt[1] = 0x0A;
        pkt[2] = (byte) (20553 >> 8);
        pkt[3] = (byte) 20553;
        pkt[4] = 0x00; pkt[5] = 0x10;
        pkt[6] = (byte) 0xFF; pkt[7] = (byte) 0xFF;
        putIntBE(pkt, 12, type);
        putIntBE(pkt, 16, param);
        putIntBE(pkt, 20, value);
        IlnkApiMgr.CustCmdSend(uid, sit, pkt);
    }

    private static void putIntBE(byte[] a, int off, int v) {
        a[off] = (byte) (v >> 24);
        a[off + 1] = (byte) (v >> 16);
        a[off + 2] = (byte) (v >> 8);
        a[off + 3] = (byte) v;
    }
}
