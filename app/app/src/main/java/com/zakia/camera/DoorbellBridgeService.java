package com.zakia.camera;

import android.app.Notification;
import android.content.Context;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * v6.18 — PONT DES SONNETTES : la tablette (toujours allumée à la maison) exécute
 * l'app de la sonnette Wi‑Fi (LinkLemo). Quand cette app reçoit une notification
 * de sonnerie, ce service la CAPTE (NotificationListenerService) et la transmet
 * instantanément :
 *  - notification locale sur la tablette ;
 *  - push ntfy vers le téléphone de la famille : « 🔔 On sonne à la porte ! ».
 *
 * Aucun son n'est analysé : on capte l'événement officiel de la sonnette.
 */
public class DoorbellBridgeService extends NotificationListenerService {
    private static final String TAG = "DoorbellBridge";
    private static volatile long lastForwardAt = 0;

    private static final String[] DOORBELL_WORDS =
            {"door", "ring", "bell", "sonnette", "appel", "visiteur", "knock", "visitor"};

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            CameraStore store = new CameraStore(getApplicationContext());
            if (!store.doorbellBridgeEnabled()) return;

            String pkg = sbn == null ? "" : (sbn.getPackageName() == null ? "" : sbn.getPackageName());
            String filter = store.doorbellPackageFilter().toLowerCase(Locale.ROOT);
            if (filter.isEmpty() || !pkg.toLowerCase(Locale.ROOT).contains(filter)) return;

            Notification notif = sbn.getNotification() == null ? null : sbn.getNotification();
            CharSequence title = notif == null ? null : notif.extras != null
                    ? notif.extras.getCharSequence(Notification.EXTRA_TITLE) : null;
            CharSequence text = notif == null ? null : notif.extras != null
                    ? notif.extras.getCharSequence(Notification.EXTRA_TEXT) : null;
            String t = title == null ? "" : title.toString();
            String x = text == null ? "" : text.toString();
            String hay = (t + " " + x).toLowerCase(Locale.ROOT);

            boolean match = false;
            for (String w : DOORBELL_WORDS) if (hay.contains(w)) { match = true; break; }
            if (!match) return; // batteries, mises à jour… : on ne transfère pas

            long now = System.currentTimeMillis();
            if (now - lastForwardAt < 20000) return; // anti-doublon 20 s
            lastForwardAt = now;

            String heure = new SimpleDateFormat("HH:mm", Locale.FRANCE).format(new Date());
            Log.i(TAG, "Sonnette captée (" + pkg + ") : " + t + " — " + x);

            WakeAlerter.notifyDoorbell(getApplicationContext(),
                    (t.isEmpty() ? "Sonnette" : t) + (x.isEmpty() ? "" : " — " + x));
            WakeAlerter.pushDoorbell(store.ntfyUrl(),
                    (t.isEmpty() ? "Sonnette" : t) + (x.isEmpty() ? "" : " — " + x), heure);
        } catch (Throwable t) {
            Log.w(TAG, "Pont sonnette : " + t);
        }
    }
}
