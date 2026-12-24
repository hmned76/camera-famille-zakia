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

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Détection locale des personnes dans le flux caméra.
 * Le modèle EfficientDet-Lite0 est embarqué dans assets; aucune image ne quitte
 * le téléphone pour l'analyse. En mode LIVE_STREAM, les images obsolètes sont
 * ignorées au lieu de s'accumuler.
 */
public final class PersonTracker implements AutoCloseable {
    private static final String TAG = "PersonTracker";
    private static final long MIN_FRAME_INTERVAL_MS = 650;
    private static final float MIN_PERSON_SCORE = 0.42f;

    public interface Listener {
        void onPerson(float centerX, float centerY, float score, float area);
    }

    private final ObjectDetector detector;
    private final Listener listener;
    private final AtomicBoolean inFlight = new AtomicBoolean(false);
    private volatile long lastSubmitted = 0;
    private volatile boolean closed = false;

    public PersonTracker(Context context, Listener listener) throws Exception {
        this.listener = listener;
        BaseOptions base = BaseOptions.builder()
                .setModelAssetPath("person_detector.tflite")
                .build();
        ObjectDetector.ObjectDetectorOptions options =
                ObjectDetector.ObjectDetectorOptions.builder()
                        .setBaseOptions(base)
                        .setRunningMode(RunningMode.LIVE_STREAM)
                        .setScoreThreshold(MIN_PERSON_SCORE)
                        .setMaxResults(5)
                        .setResultListener(this::onResult)
                        .setErrorListener(error -> {
                            inFlight.set(false);
                            Log.w(TAG, "Erreur de détection : " + error.getMessage());
                        })
                        .build();
        detector = ObjectDetector.createFromOptions(context.getApplicationContext(), options);
    }

    /** Soumet au plus 1,5 image/s et abandonne les images si l'IA est occupée. */
    public void submit(byte[] jpeg, int len) {
        if (closed || jpeg == null || len <= 0 || !inFlight.compareAndSet(false, true)) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastSubmitted < MIN_FRAME_INTERVAL_MS) {
            inFlight.set(false);
            return;
        }
        lastSubmitted = now;
        Bitmap bitmap = null;
        MPImage image = null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = 2;
            bitmap = BitmapFactory.decodeByteArray(jpeg, 0, len, opts);
            if (bitmap == null) throw new IllegalArgumentException("JPEG illisible");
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

    private void onResult(ObjectDetectorResult result, MPImage input) {
        try {
            Detection best = null;
            float bestScore = 0f;
            for (Detection detection : result.detections()) {
                for (Category category : detection.categories()) {
                    String label = category.categoryName();
                    if (label == null || !label.equalsIgnoreCase("person")) continue;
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
                float cy = Math.max(0f, Math.min(1f, box.centerY() / Math.max(1, input.getHeight())));
                float area = Math.max(0f, box.width() * box.height()
                        / (Math.max(1, input.getWidth()) * (float) Math.max(1, input.getHeight())));
                listener.onPerson(cx, cy, bestScore, area);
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
