package com.zakia.camera;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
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
 * Dernier filet de sécurité : trace des étapes de l'app et enregistrement des
 * plantages. Les plantages natifs du SDK ne passent pas par le handler Java :
 * la dernière étape envoyée au portail permet tout de même de les localiser.
 */
public final class CrashReporter {

    private static final String TAG = "CrashReporter";
    private static final String KEY = "12cc9cfff7e3b8fe4ef849af07e6e477";
    private static final String BASE = "https://famille-zakia.tailcd768a.ts.net/relay.php";
    private static final String URL_CRASH = BASE + "?action=crash&key=" + KEY;
    private static final String URL_TRACE = BASE + "?action=trace&key=" + KEY + "&s=";
    private static final MediaType TEXT = MediaType.parse("text/plain; charset=utf-8");

    private static Context app;

    private CrashReporter() { }

    public static void install(Context ctx) {
        try {
            app = ctx.getApplicationContext();
            // Une étape restée en mémoire = l'app a été coupée juste après : on la remonte.
            SharedPreferences p = app.getSharedPreferences("zakia_trace", Context.MODE_PRIVATE);
            String last = p.getString("last", "");
            long at = p.getLong("at", 0);
            if (!last.isEmpty() && at > 0 && System.currentTimeMillis() - at < 86400000L) {
                send("REPRISE après arrêt — dernière étape : " + last);
            }
            p.edit().remove("last").remove("at").apply();

            final Thread.UncaughtExceptionHandler previous =
                    Thread.getDefaultUncaughtExceptionHandler();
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
                    post(URL_CRASH, report);
                    Log.e(TAG, "Crash enregistré", error);
                } catch (Throwable ignored) { }

                if (previous != null) previous.uncaughtException(thread, error);
                else System.exit(1);
            });
        } catch (Throwable ignored) { }
    }

    /** Trace légère : dit au serveur quelle action vient d'être lancée. */
    public static void mark(String step) {
        try {
            if (step == null || step.isEmpty() || app == null) return;
            String s = step.length() > 110 ? step.substring(0, 110) : step;
            app.getSharedPreferences("zakia_trace", Context.MODE_PRIVATE)
                    .edit().putString("last", s).putLong("at", System.currentTimeMillis()).apply();
            send(s);
        } catch (Throwable ignored) { }
    }

    /** Efface la trace une fois l'étape terminée sans incident. */
    public static void clear() {
        try {
            if (app != null) app.getSharedPreferences("zakia_trace", Context.MODE_PRIVATE)
                    .edit().remove("last").remove("at").apply();
        } catch (Throwable ignored) { }
    }

    private static void send(String s) {
        try {
            new Thread(() -> {
                try {
                    okhttp3.Response r = new OkHttpClient.Builder()
                            .connectTimeout(3, TimeUnit.SECONDS)
                            .readTimeout(5, TimeUnit.SECONDS)
                            .writeTimeout(5, TimeUnit.SECONDS)
                            .retryOnConnectionFailure(false)
                            .build()
                            .newCall(new Request.Builder()
                                    .url(URL_TRACE + Uri.encode(s)).build()).execute();
                    r.close();
                } catch (Throwable ignored) { }
            }, "zakia-trace").start();
        } catch (Throwable ignored) { }
    }

    private static void post(String url, String body) {
        new Thread(() -> {
            try {
                RequestBody b = RequestBody.create(body.getBytes("UTF-8"), TEXT);
                Request req = new Request.Builder().url(url).post(b).build();
                okhttp3.Response r = new OkHttpClient.Builder()
                        .connectTimeout(3, TimeUnit.SECONDS)
                        .writeTimeout(6, TimeUnit.SECONDS)
                        .readTimeout(6, TimeUnit.SECONDS)
                        .retryOnConnectionFailure(false)
                        .build().newCall(req).execute();
                r.close();
            } catch (Throwable ignored) { }
        }, "zakia-crash-report").start();
    }
}
