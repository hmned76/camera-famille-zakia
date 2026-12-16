package com.zakia.camera;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;

/**
 * Dernier filet de sécurité : si une trame ou un appel SDK natif fait tout de même
 * planter l'app, on garde la stack trace sur le téléphone ET on l'envoie au portail.
 * Cela permet de corriger précisément sans attendre un retour visuel de l'utilisateur.
 */
public final class CrashReporter {

    private static final String TAG = "CrashReporter";
    private static final String KEY = "12cc9cfff7e3b8fe4ef849af07e6e477";
    private static final String URL = "https://famille-zakia.tailcd768a.ts.net/relay.php"
            + "?action=crash&key=" + KEY;
    private static final MediaType TEXT = MediaType.parse("text/plain; charset=utf-8");

    private CrashReporter() { }

    public static void install(Context ctx) {
        try {
            final Thread.UncaughtExceptionHandler previous =
                    Thread.getDefaultUncaughtExceptionHandler();
            final Context app = ctx.getApplicationContext();
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
                try {
                    StringWriter sw = new StringWriter();
                    PrintWriter pw = new PrintWriter(sw);
                    pw.println("=== " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.FRANCE)
                            .format(new Date()) + " ===");
                    pw.println("App version: " + ZakiaApp.appVersion());
                    pw.println("Thread: " + thread.getName());
                    error.printStackTrace(pw);
                    pw.flush();
                    final String report = sw.toString();

                    File dir = app.getExternalFilesDir("crashes");
                    if (dir != null) {
                        try {
                            if (!dir.exists()) dir.mkdirs();
                            File f = new File(dir, "crash-" + System.currentTimeMillis() + ".txt");
                            try (FileOutputStream os = new FileOutputStream(f)) {
                                os.write(report.getBytes("UTF-8"));
                            }
                        } catch (Throwable ignored) { }
                    }

                    new Thread(() -> {
                        try {
                            OkHttpClient client = new OkHttpClient.Builder()
                                    .connectTimeout(3, TimeUnit.SECONDS)
                                    .writeTimeout(6, TimeUnit.SECONDS)
                                    .readTimeout(6, TimeUnit.SECONDS)
                                    .retryOnConnectionFailure(false)
                                    .build();
                            RequestBody body = RequestBody.create(report.getBytes("UTF-8"), TEXT);
                            Request req = new Request.Builder().url(URL).post(body).build();
                            client.newCall(req).execute().close();
                        } catch (Throwable ignored) { }
                    }, "zakia-crash-report").start();

                    Log.e(TAG, "Crash enregistré", error);
                } catch (Throwable ignored) { }

                if (previous != null) previous.uncaughtException(thread, error);
                else System.exit(1);
            });
        } catch (Throwable ignored) { }
    }
}
