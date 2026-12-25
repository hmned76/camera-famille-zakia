package com.zakia.camera;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Alerte « maman s'est réveillée » : quand son visage est reconnu après une
 * longue absence (elle dormait), on prévient :
 * - par une notification locale sur le téléphone passerelle ;
 * - par un push sur le téléphone de la famille via ntfy (optionnel, URL
 *   configurée dans Réglages). Le push ne contient qu'un texte : jamais
 *   d'image, jamais de données du visage.
 */
final class WakeAlerter {
    private static final String TAG = "WakeAlerter";
    static final String CHANNEL_ID = "zakia_maman";
    private static final MediaType TEXT = MediaType.parse("text/plain; charset=utf-8");
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build();

    private WakeAlerter() { }

    /** Notification locale sur le téléphone passerelle. */
    static void notifyLocal(Context context, String cameraName) {
        try {
            NotificationManager nm =
                    (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(CHANNEL_ID,
                        "Réveil de maman", NotificationManager.IMPORTANCE_HIGH));
            }
            Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                    ? new Notification.Builder(context, CHANNEL_ID)
                    : new Notification.Builder(context);
            b.setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                    .setContentTitle("Maman s'est réveillée")
                    .setContentText("Visage reconnu — caméra " + cameraName
                            + " — " + heure())
                    .setAutoCancel(true);
            nm.notify(2001, b.build());
            Log.i(TAG, "Notification locale envoyée (caméra " + cameraName + ")");
        } catch (Throwable t) {
            Log.w(TAG, "Notification locale impossible : " + t);
        }
    }

    /** Push ntfy vers le téléphone de la famille (URL ntfy.sh/<sujet>). */
    static void pushNtfy(String url, String cameraName) {
        if (url == null || url.trim().isEmpty()) return;
        try {
            String base = url.trim();
            if (!base.startsWith("http")) base = "https://" + base;
            if (okhttp3.HttpUrl.parse(base) == null) {
                Log.w(TAG, "URL ntfy invalide : " + base);
                return;
            }
            // Les en-têtes HTTP n'acceptent pas les accents (é, è…) :
            // titre en ASCII, le corps du message reste en français.
            String heure = heure();
            String body = "Ta mère s'est réveillée — visage reconnu\nCaméra : "
                    + cameraName + "\nHeure : " + heure;
            Request req = new Request.Builder()
                    .url(base)
                    .addHeader("Title", "Maman s'est reveillee")
                    .addHeader("Priority", "high")
                    .addHeader("Tags", "bell")
                    .post(RequestBody.create(body, TEXT))
                    .build();
            CLIENT.newCall(req).enqueue(new okhttp3.Callback() {
                @Override public void onFailure(okhttp3.Call call, java.io.IOException e) {
                    Log.w(TAG, "Push ntfy échoué : " + e);
                }
                @Override public void onResponse(okhttp3.Call call, Response response) {
                    Log.i(TAG, "Push ntfy : HTTP " + response.code());
                    response.close();
                }
            });
        } catch (Throwable t) {
            // Jamais de crash à cause d'une notification.
            Log.w(TAG, "Push ntfy impossible : " + t);
        }
    }

    /** Notification locale « on sonne à la porte » (tablette). */
    static void notifyDoorbell(Context context, String detail) {
        try {
            NotificationManager nm =
                    (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(CHANNEL_ID,
                        "Réveil de maman", NotificationManager.IMPORTANCE_HIGH));
            }
            Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                    ? new Notification.Builder(context, CHANNEL_ID)
                    : new Notification.Builder(context);
            b.setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentTitle("🔔 On sonne à la porte !")
                    .setContentText(detail)
                    .setAutoCancel(true);
            nm.notify(2003, b.build());
            Log.i(TAG, "Notification locale sonnette");
        } catch (Throwable t) {
            Log.w(TAG, "Notification locale impossible : " + t);
        }
    }

    /** Push ntfy « on sonne à la porte » vers le téléphone de la famille. */
    static void pushDoorbell(String url, String detail, String heure) {
        if (url == null || url.trim().isEmpty()) return;
        try {
            String base = url.trim();
            if (!base.startsWith("http")) base = "https://" + base;
            if (okhttp3.HttpUrl.parse(base) == null) return;
            String body = "🔔 On sonne à la porte !\n" + detail + "\nHeure : " + heure;
            Request req = new Request.Builder()
                    .url(base)
                    .addHeader("Title", "On sonne a la porte")
                    .addHeader("Priority", "high")
                    .addHeader("Tags", "doorbell")
                    .post(RequestBody.create(body, TEXT))
                    .build();
            CLIENT.newCall(req).enqueue(new okhttp3.Callback() {
                @Override public void onFailure(okhttp3.Call call, java.io.IOException e) {
                    Log.w(TAG, "Push ntfy échoué : " + e);
                }
                @Override public void onResponse(okhttp3.Call call, Response response) {
                    Log.i(TAG, "Push ntfy : HTTP " + response.code());
                    response.close();
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "Push ntfy impossible : " + t);
        }
    }

    /** Notification locale « personne inconnue » (téléphone passerelle). */
    static void notifyUnknown(Context context, String cameraName) {
        try {
            NotificationManager nm =
                    (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(CHANNEL_ID,
                        "Réveil de maman", NotificationManager.IMPORTANCE_HIGH));
            }
            Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                    ? new Notification.Builder(context, CHANNEL_ID)
                    : new Notification.Builder(context);
            b.setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle("Personne inconnue détectée")
                    .setContentText("Visage non reconnu — caméra " + cameraName
                            + " — " + heure())
                    .setAutoCancel(true);
            nm.notify(2002, b.build());
            Log.i(TAG, "Notification locale inconnu (caméra " + cameraName + ")");
        } catch (Throwable t) {
            Log.w(TAG, "Notification locale impossible : " + t);
        }
    }

    /** Push ntfy « personne inconnue » vers le téléphone de la famille. */    static void pushUnknown(String url, String cameraName) {
        if (url == null || url.trim().isEmpty()) return;
        try {
            String base = url.trim();
            if (!base.startsWith("http")) base = "https://" + base;
            if (okhttp3.HttpUrl.parse(base) == null) {
                Log.w(TAG, "URL ntfy invalide : " + base);
                return;
            }
            String heure = heure();
            String body = "Une personne inconnue est visible\nCaméra : "
                    + cameraName + "\nHeure : " + heure
                    + "\n(son visage est capturé — identifie-le dans Réglages → 📝 Gérer)";
            Request req = new Request.Builder()
                    .url(base)
                    .addHeader("Title", "Personne inconnue detectee")
                    .addHeader("Priority", "high")
                    .addHeader("Tags", "warning")
                    .post(RequestBody.create(body, TEXT))
                    .build();
            CLIENT.newCall(req).enqueue(new okhttp3.Callback() {
                @Override public void onFailure(okhttp3.Call call, java.io.IOException e) {
                    Log.w(TAG, "Push ntfy échoué : " + e);
                }
                @Override public void onResponse(okhttp3.Call call, Response response) {
                    Log.i(TAG, "Push ntfy : HTTP " + response.code());
                    response.close();
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "Push ntfy impossible : " + t);
        }
    }

    private static String heure() {
        return new SimpleDateFormat("HH:mm", Locale.FRANCE).format(new Date());
    }
}
