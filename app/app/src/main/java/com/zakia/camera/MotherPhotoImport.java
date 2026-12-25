package com.zakia.camera;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.RectF;
import android.util.Log;

import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.components.containers.Detection;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.facedetector.FaceDetector;
import com.google.mediapipe.tasks.vision.facedetector.FaceDetectorResult;

import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * v6.14 — import de la photo de maman depuis le serveur : si aucune référence
 * de visage n'existe et que l'accord est donné, l'app télécharge la photo
 * déposée sur le relais (photo_put par la famille), détecte le plus grand
 * visage, calcule l'empreinte et l'ajoute comme référence. 100 % local après
 * le téléchargement initial de l'image.
 */
final class MotherPhotoImport {
    private static final String TAG = "MotherPhotoImport";
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build();

    interface Done { void onResult(boolean ok, String message); }

    private MotherPhotoImport() { }

    /** Une tentative par appel : exécuté au démarrage du service si la
     *  référence n'existe pas encore et que l'accord est donné. */
    static void maybeImport(Context context, CameraStore store, Done done) {
        if (store.hasMotherReference()) {
            done.onResult(false, "référence déjà enregistrée");
            return;
        }
        if (!store.motherConsent()) {
            done.onResult(false, "sans accord de ta mère");
            return;
        }
        new Thread(() -> {
            try {
                String url = RelayPusher.publicBaseUrl()
                        + "?action=photo_get&key=" + RelayPusher.relayKey();
                Request r = new Request.Builder().url(url).build();
                byte[] jpg;
                try (Response resp = CLIENT.newCall(r).execute()) {
                    if (!resp.isSuccessful() || resp.body() == null) {
                        done.onResult(false, "photo absente sur le serveur (HTTP "
                                + resp.code() + ")");
                        return;
                    }
                    jpg = resp.body().bytes();
                }
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(jpg, 0, jpg.length, opts);
                opts.inJustDecodeBounds = false;
                opts.inSampleSize = Math.max(1, Math.max(opts.outWidth, opts.outHeight) / 1280);
                Bitmap photo = BitmapFactory.decodeByteArray(jpg, 0, jpg.length, opts);
                if (photo == null) { done.onResult(false, "photo illisible"); return; }
                Log.d(TAG, "Photo téléchargée : " + jpg.length + " octets, décodée "
                        + photo.getWidth() + "x" + photo.getHeight());

                BaseOptions base = BaseOptions.builder()
                        .setModelAssetPath("face_detector.tflite").build();
                FaceDetector.FaceDetectorOptions fopts =
                        FaceDetector.FaceDetectorOptions.builder()
                                .setBaseOptions(base)
                                .setRunningMode(RunningMode.IMAGE)
                                .setMinDetectionConfidence(0.30f)
                                .build();
                FaceDetector fd = FaceDetector.createFromOptions(
                        context.getApplicationContext(), fopts);
                MPImage img = new BitmapImageBuilder(photo).build();
                FaceDetectorResult res = fd.detect(img);
                RectF best = null;
                float bestArea = 0f;
                for (Detection d : res.detections()) {
                    float s = 0f;
                    for (com.google.mediapipe.tasks.components.containers.Category c
                            : d.categories()) s = Math.max(s, c.score());
                    if (s < 0.30f) continue;
                    RectF b = d.boundingBox();
                    float area = b.width() * b.height();
                    // Le PLUS GRAND visage gagne (un petit faux positif sur le
                    // décor pouvait gagner avec le tri par score).
                    if (area > bestArea) { bestArea = area; best = b; }
                }
                best.inset(-best.width() * 0.10f, -best.height() * 0.10f);
                Log.d(TAG, "Visage retenu : " + best.width() + "x" + best.height()
                        + " à (" + best.left + "," + best.top + ")");
                // COPIE avant img.close() : MediaPipe peut recycler le bitmap.
                Bitmap photoForEmbed = photo.copy(Bitmap.Config.ARGB_8888, false);
                img.close();
                fd.close();
                FaceEmbedding emb = new FaceEmbedding(context.getApplicationContext());
                float[] vector;
                try {
                    vector = emb.embed(photoForEmbed, best);
                } finally {
                    emb.close();
                }
                photoForEmbed.recycle();
                try { photo.recycle(); } catch (Throwable ignored) { }
                if (vector == null) { done.onResult(false, "empreinte du visage impossible"); return; }
                store.addMotherReference(vector);
                Log.i(TAG, "Photo importée à distance → empreinte maman ajoutée ✓");
                done.onResult(true, "référence de maman ajoutée depuis la photo");
            } catch (Throwable t) {
                Log.w(TAG, "Import photo impossible : " + t);
                done.onResult(false, "erreur : " + t);
            }
        }, "mother-photo-import").start();
    }
}
