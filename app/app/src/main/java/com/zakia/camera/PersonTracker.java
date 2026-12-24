package com.zakia.camera;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.Log;

import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.components.containers.Category;
import com.google.mediapipe.tasks.components.containers.Detection;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector;
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetectorResult;

import android.content.Context;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Détection locale des personnes dans le flux caméra.
 * Le modèle EfficientDet-Lite0 est embarqué dans assets; aucune image ne quitte
 * le téléphone pour l'analyse. En mode LIVE_STREAM, les images obsolètes sont
 * ignorées au lieu de s'accumuler.
 */
public final class PersonTracker implements AutoCloseable {
    private static final String TAG = "PersonTracker";
    private static final long MIN_FRAME_INTERVAL_MS = 1000;
    private static final float MIN_PERSON_SCORE = 0.36f;

    public interface Listener {
        void onPerson(float centerX, float centerY, float score, float area);
    }

    private final ObjectDetector detector;
    private final Listener listener;
    private final AtomicBoolean inFlight = new AtomicBoolean(false);
    private final AtomicInteger resultCount = new AtomicInteger(0);
    private final Context appContext;
    private final String cameraLabel;
    private volatile long lastSubmitted = 0;
    private volatile long lastAcceptedAt = 0;
    private volatile long lastDebugSaveAt = 0;
    private volatile boolean closed = false;

    public PersonTracker(Context context, String cameraLabel, Listener listener) throws Exception {
        this.listener = listener;
        this.cameraLabel = cameraLabel == null ? "cam" : cameraLabel;
        this.appContext = context.getApplicationContext();
        // GPU d'abord (beaucoup moins de chaleur CPU), repli CPU automatique
        // si l'accélérateur refuse le modèle ou l'appareil.
        ObjectDetector chosen;
        try {
            chosen = createDetector(context, true);
            Log.i(TAG, "IA sur GPU (moins de chauffe CPU)");
        } catch (Throwable gpuError) {
            Log.w(TAG, "GPU indisponible pour l'IA → repli CPU : " + gpuError);
            chosen = createDetector(context, false);
        }
        this.detector = chosen;
    }

    private ObjectDetector createDetector(Context context, boolean gpu) {
        BaseOptions.Builder baseBuilder = BaseOptions.builder()
                .setModelAssetPath("person_detector.tflite");
        if (gpu) baseBuilder.setDelegate(com.google.mediapipe.tasks.core.Delegate.GPU);
        ObjectDetector.ObjectDetectorOptions options =
                ObjectDetector.ObjectDetectorOptions.builder()
                        .setBaseOptions(baseBuilder.build())
                        .setRunningMode(RunningMode.LIVE_STREAM)
                        .setDisplayNamesLocale("en")
                        // Seuil bas pour le diagnostic : on voit les scores faibles
                        // dans les journaux, mais le suivi exige toujours 0,36.
                        .setScoreThreshold(0.30f)
                        .setMaxResults(5)
                        .setResultListener(this::onResult)
                        .setErrorListener(error -> {
                            inFlight.set(false);
                            Log.w(TAG, "Erreur de détection : " + error.getMessage());
                        })
                        .build();
        return ObjectDetector.createFromOptions(context.getApplicationContext(), options);
    }

    /** Soumet au plus ~1 image/s et abandonne les images si l'IA est occupée. */
    public void submit(byte[] jpeg, int len) {
        if (closed || jpeg == null || len <= 0) return;
        long now = SystemClock.uptimeMillis();
        if (!inFlight.compareAndSet(false, true)) {
            // Garde-fou : si un résultat ne revient jamais (bug natif, image
            // illisible), on débloque après 10 s sinon l'IA resterait muette.
            if (now - lastAcceptedAt > 10000) {
                Log.w(TAG, "Aucun résultat depuis 10 s → déblocage du détecteur");
                inFlight.set(false);
                return;
            }
            return;
        }
        lastAcceptedAt = now;
        if (now - lastSubmitted < MIN_FRAME_INTERVAL_MS) {
            inFlight.set(false);
            return;
        }
        lastSubmitted = now;
        Bitmap bitmap = null;
        MPImage image = null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            // Pleine résolution : le modèle redimensionne lui-même, mieux vaut
            // lui donner le flux complet que une image déjà réduite.
            opts.inSampleSize = 1;
            bitmap = BitmapFactory.decodeByteArray(jpeg, 0, len, opts);
            if (bitmap == null) throw new IllegalArgumentException("JPEG illisible");
            // Diagnostic : garder quelques images telles que l'IA les voit.
            saveDebugFrame(bitmap);
            image = new BitmapImageBuilder(bitmap).build();
            detector.detectAsync(image, now);
            // Le callback ferme MPImage et Bitmap après la fin de l'inférence.
            bitmap = null;
            image = null;
        } catch (Throwable t) {
            if (image != null) image.close();
            if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
            inFlight.set(false);
            Log.w(TAG, "Image non envoyée au détecteur", t);
        }
    }

    /** Enregistre ~1 image de diagnostic toutes les 30 s (tests uniquement). */
    private void saveDebugFrame(Bitmap bitmap) {
        try {
            // Une image de diagnostic toutes les 30 s au maximum, indépendamment
            // du compteur de résultats (l'ancien compteur sauvait trop rarement).
            long nowMs = SystemClock.elapsedRealtime();
            if (nowMs - lastDebugSaveAt < 30000) return;
            lastDebugSaveAt = nowMs;
            File dir = new File(appContext.getExternalFilesDir(null), "person-debug");
            if (!dir.exists()) dir.mkdirs();
            String safeCam = cameraLabel.replaceAll("[^A-Za-z0-9]+", "_");
            File out = new File(dir, "ia-" + safeCam + "-" + System.currentTimeMillis() + ".jpg");
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(out)) {
                bitmap.compress(Bitmap.CompressFormat.JPEG, 70, fos);
            }
            File[] files = dir.listFiles();
            if (files != null && files.length > 6) {
                java.util.Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
                for (int i = 6; i < files.length; i++) files[i].delete();
            }
            Log.d(TAG, "Image de diagnostic enregistrée : " + out.getName());
        } catch (Throwable t) {
            Log.w(TAG, "Image de diagnostic non enregistrée", t);
        }
    }

    private void onResult(ObjectDetectorResult result, MPImage input) {
        try {
            Detection best = null;
            float bestScore = 0f;
            StringBuilder labels = new StringBuilder();
            for (Detection detection : result.detections()) {
                for (Category category : detection.categories()) {
                    String label = category.categoryName();
                    String displayName = category.displayName();
                    if (labels.length() < 180) {
                        if (labels.length() > 0) labels.append(", ");
                        labels.append(label == null || label.isEmpty() ? "?" : label)
                                .append(':')
                                .append(String.format(java.util.Locale.US, "%.2f", category.score()));
                    }
                    boolean isPerson = "person".equalsIgnoreCase(label)
                            || "person".equalsIgnoreCase(displayName);
                    if (!isPerson) continue;
                    float score = category.score();
                    if (score >= MIN_PERSON_SCORE && score > bestScore) {
                        best = detection;
                        bestScore = score;
                    }
                }
            }
            if (best != null && listener != null) {
                RectF box = best.boundingBox();
                float cx = Math.max(0f, Math.min(1f, box.centerX() / Math.max(1, input.getWidth())));
                // Viser le HAUT du corps (torse/visage) : le centre de la boîte
                // d'une personne debout proche tombe sur les jambes, et la
                // caméra se braquerait vers le sol.
                float aimY = box.top + 0.30f * box.height();
                float cy = Math.max(0f, Math.min(1f, aimY / Math.max(1, input.getHeight())));
                float area = Math.max(0f, box.width() * box.height()
                        / (Math.max(1, input.getWidth()) * (float) Math.max(1, input.getHeight())));
                // Filtres de vraisemblance : une boîte quasi pleine d'écran ou
                // microscopique est presque toujours un faux positif.
                if (area > 0.85f || area < 0.01f) {
                    Log.d(TAG, "Boîte « person » improbable (surface="
                            + String.format(java.util.Locale.US, "%.2f", area) + ") ignorée");
                    return;
                }
                Log.i(TAG, "Personne détectée score="
                        + String.format(java.util.Locale.US, "%.2f", bestScore)
                        + " centre=(" + String.format(java.util.Locale.US, "%.2f,%.2f", cx, cy) + ")");
                listener.onPerson(cx, cy, bestScore, area);
            } else if (resultCount.incrementAndGet() % 8 == 0) {
                Log.d(TAG, "Pas de personne confirmée; catégories="
                        + (labels.length() == 0 ? "(aucune boîte)" : labels));
            }
        } catch (Throwable t) {
            Log.w(TAG, "Résultat de détection invalide", t);
        } finally {
            try { input.close(); } catch (Throwable ignored) { }
            inFlight.set(false);
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try { detector.close(); } catch (Throwable ignored) { }
    }
}
