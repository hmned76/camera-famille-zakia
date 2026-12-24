package com.zakia.camera;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.util.Log;

import org.tensorflow.lite.Interpreter;

import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;

/**
 * Embarque le modèle MobileFaceNet (entrée 112×112, sortie 192 valeurs) et
 * fournit la comparaison de visages par cosine. Tout reste sur le téléphone :
 * les images ne sont jamais transmises, seules des distances numériques sont
 * utilisées en interne.
 */
final class FaceEmbedding {
    private static final String TAG = "FaceEmbedding";
    private static final int SIZE = 112;

    private final Interpreter interpreter;

    FaceEmbedding(Context context) throws Exception {
        AssetFileDescriptor fd = context.getAssets().openFd("mobile_face_net.tflite");
        try (FileInputStream fis = new FileInputStream(fd.getFileDescriptor())) {
            FileChannel channel = fis.getChannel();
            ByteBuffer model = channel.map(FileChannel.MapMode.READ_ONLY,
                    fd.getStartOffset(), fd.getDeclaredLength());
            interpreter = new Interpreter(model,
                    new Interpreter.Options().setNumThreads(2));
        }
    }

    boolean isReady() {
        return interpreter != null;
    }

    /** Extrait le visage de la zone, redimensionne en 112×112 et renvoie
     *  l'empreinte L2-normalisée, ou null si impossible. */
    float[] embed(Bitmap frame, RectF faceBox) {
        if (interpreter == null || frame == null || faceBox == null) return null;
        int w = frame.getWidth(), h = frame.getHeight();
        int left = Math.max(0, (int) faceBox.left);
        int top = Math.max(0, (int) faceBox.top);
        int right = Math.min(w, (int) Math.ceil(faceBox.right));
        int bottom = Math.min(h, (int) Math.ceil(faceBox.bottom));
        int cw = right - left, ch = bottom - top;
        if (cw < 24 || ch < 24) return null; // visage trop petit pour être fiable
        try {
            Bitmap crop = Bitmap.createBitmap(frame, left, top, cw, ch);
            Bitmap scaled = Bitmap.createScaledBitmap(crop, SIZE, SIZE, true);
            if (scaled != crop) crop.recycle();
            int[] pixels = new int[SIZE * SIZE];
            scaled.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE);
            scaled.recycle();
            float[][][][] input = new float[1][SIZE][SIZE][3];
            for (int i = 0; i < SIZE * SIZE; i++) {
                int p = pixels[i];
                input[0][i / SIZE][i % SIZE][0] = ((p >> 16) & 0xFF) / 127.5f - 1f; // R
                input[0][i / SIZE][i % SIZE][1] = ((p >> 8) & 0xFF) / 127.5f - 1f;  // G
                input[0][i / SIZE][i % SIZE][2] = (p & 0xFF) / 127.5f - 1f;         // B
            }
            float[][] output = new float[1][192];
            synchronized (this) {
                interpreter.run(input, output);
            }
            float[] emb = output[0];
            double norm = 0;
            for (float v : emb) norm += (double) v * v;
            norm = Math.sqrt(norm);
            if (norm < 1e-6) return null;
            for (int i = 0; i < emb.length; i++) emb[i] /= (float) norm;
            return emb;
        } catch (Throwable t) {
            Log.w(TAG, "Empreinte de visage impossible : " + t);
            return null;
        }
    }

    /** Similarité cosine de deux empreintes L2-normalisées ([-1, 1]). */
    static float similarity(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length) return -1f;
        double dot = 0;
        for (int i = 0; i < a.length; i++) dot += (double) a[i] * b[i];
        return (float) Math.max(-1, Math.min(1, dot));
    }

    /** Moyenne L2-normalisée d'un ensemble d'empreintes. */
    static float[] average(java.util.List<float[]> list) {
        if (list == null || list.isEmpty()) return null;
        int n = list.get(0).length;
        double[] acc = new double[n];
        for (float[] e : list) {
            for (int i = 0; i < n; i++) acc[i] += e[i];
        }
        float[] out = new float[n];
        double norm = 0;
        for (int i = 0; i < n; i++) {
            out[i] = (float) (acc[i] / list.size());
            norm += (double) out[i] * out[i];
        }
        norm = Math.sqrt(norm);
        if (norm < 1e-6) return null;
        for (int i = 0; i < n; i++) out[i] /= (float) norm;
        return out;
    }

    void close() {
        if (interpreter != null) {
            try { interpreter.close(); } catch (Throwable ignored) { }
        }
    }
}
