package com.zakia.camera;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.components.containers.Category;
import com.google.mediapipe.tasks.components.containers.Detection;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.facedetector.FaceDetector;
import com.google.mediapipe.tasks.vision.facedetector.FaceDetectorResult;
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector;
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetectorResult;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Détection locale des personnes dans le flux caméra + reconnaissance du
 * visage de maman (100 % sur le téléphone) :
 * - EfficientDet-Lite0 détecte les « person » (GPU si disponible) ;
 * - BlazeFace détecte les visages ; MobileFaceNet calcule l'empreinte du
 *   visage et la compare à la référence enregistrée ;
 * - quand « Suivre uniquement maman » est actif, seuls les visages qui
 *   correspondent à la référence déclenchent le suivi.
 * Aucune image ne quitte le téléphone : seules des distances numériques sont
 * utilisées en interne.
 */
public final class PersonTracker implements AutoCloseable {
    private static final String TAG = "PersonTracker";
    private static final long MIN_FRAME_INTERVAL_MS = 650;
    private static final float MIN_PERSON_SCORE = 0.32f;
    /** Similarité cosine minimale pour reconnaître maman (0 à 1). */
    private static final float MOTHER_MATCH_THRESHOLD = 0.50f;
    /** Tolérance quand son visage n'est plus visible (elle tourne la tête…). */
    private static final long MOTHER_TTL_MS = 4500;
    private static final long ENROLL_WINDOW_MS = 90000;
    /** Absence de ce seuil → son visage réapparaît = « maman s'est réveillée ». */
    private static final long WAKE_GAP_MS = 30 * 60 * 1000L;
    /** Vu(e) pour la dernière fois, partagé entre toutes les caméras (process). */
    private static volatile long lastMotherSeenGlobal = 0;

    public interface Listener {
        void onPerson(float centerX, float centerY, float score, float area, boolean motherMatched);
    }

    private final ObjectDetector detector;
    private final FaceDetector faceDetector;
    private final FaceEmbedding faceEmbedding;
    private final Listener listener;
    private final CameraStore store;
    private final AtomicBoolean inFlight = new AtomicBoolean(false);
    private final AtomicInteger resultCount = new AtomicInteger(0);
    private final Context appContext;
    private final String cameraLabel;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile long lastSubmitted = 0;
    private volatile long lastAcceptedAt = 0;
    private volatile long lastDebugSaveAt = 0;
    private volatile long lastMotherMatchAt = 0;
    private volatile long lastGateLogAt = 0;
    private volatile long enrollWindowHandled = 0;
    private volatile long lastAutoLearnAt = 0;
    /** L'image soumise en cours d'analyse (pour l'empreinte du visage). */
    private volatile Bitmap currentFrame;
    private volatile boolean closed = false;

    public PersonTracker(Context context, String cameraLabel, Listener listener) throws Exception {
        this.listener = listener;
        this.cameraLabel = cameraLabel == null ? "cam" : cameraLabel;
        this.appContext = context.getApplicationContext();
        this.store = new CameraStore(this.appContext);
        FaceEmbedding emb;
        try {
            emb = new FaceEmbedding(this.appContext);
        } catch (Throwable t) {
            Log.w(TAG, "MobileFaceNet indisponible → reconnaissance de maman désactivée : " + t);
            emb = null;
        }
        this.faceEmbedding = emb;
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
        FaceDetector faces;
        try {
            faces = createFaceDetector(context);
        } catch (Throwable faceError) {
            // Sans détecteur de visage, le suivi retombe sur le haut du corps.
            Log.w(TAG, "Détecteur de visage indisponible → visée haut du corps : " + faceError);
            faces = null;
        }
        this.faceDetector = faces;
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

    /** Détecteur de visage : modèle GRANDE PORTEE (~5 m) pour voir les visages
     *  depuis une caméra de pièce ; repli courte portée si le modèle manque.
     *  Mode IMAGE, exécuté à la demande sur la même image que la personne. */
    private FaceDetector createFaceDetector(Context context) {
        BaseOptions base = BaseOptions.builder()
                .setModelAssetPath("face_detector.tflite")
                .build();
        FaceDetector.FaceDetectorOptions options =
                FaceDetector.FaceDetectorOptions.builder()
                        .setBaseOptions(base)
                        .setRunningMode(RunningMode.IMAGE)
                        .setMinDetectionConfidence(0.35f)
                        .build();
        return FaceDetector.createFromOptions(context.getApplicationContext(), options);
    }

    /** Soumet au plus ~1,5 image/s et abandonne les images si l'IA est occupée. */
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
            // MediaPipe peut recycler le bitmap interne après analyse : on
            // garde une COPIE pour l'empreinte du visage (reconnaissance).
            currentFrame = bitmap.copy(Bitmap.Config.ARGB_8888, false);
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

    /** Une détection « person » retenue pour le suivi, avec son visage. */
    private static class Candidate {
        RectF personBox;
        float personScore;
        RectF faceBox;      // null si aucun visage visible
        float faceScore;
        boolean faceEstimated; // zone de tête estimée (pas un vrai visage détecté)
        float[] embedding;  // null si MobileFaceNet indisponible
        float cosine;       // similarité avec la référence la plus proche
        String personName;  // nom de la personne reconnue (v6.17) ou null = inconnu
        float area;
    }

    private void onResult(ObjectDetectorResult result, MPImage input) {
        try {
            int imgW = Math.max(1, input.getWidth());
            int imgH = Math.max(1, input.getHeight());
            StringBuilder labels = new StringBuilder();
            List<Candidate> candidates = new ArrayList<>();
            for (Detection detection : result.detections()) {
                Candidate c = new Candidate();
                boolean isPerson = false;
                for (Category category : detection.categories()) {
                    String label = category.categoryName();
                    if (labels.length() < 180) {
                        if (labels.length() > 0) labels.append(", ");
                        labels.append(label == null || label.isEmpty() ? "?" : label)
                                .append(':')
                                .append(String.format(java.util.Locale.US, "%.2f", category.score()));
                    }
                    if ("person".equalsIgnoreCase(label)
                            || "person".equalsIgnoreCase(category.displayName())) {
                        isPerson = true;
                        c.personScore = Math.max(c.personScore, category.score());
                    }
                }
                if (!isPerson) continue;
                c.personBox = detection.boundingBox();
                c.area = Math.max(0f, c.personBox.width() * c.personBox.height()
                        / (imgW * (float) imgH));
                // Filtres de vraisemblance : une boîte quasi pleine d'écran ou
                // microscopique est presque toujours un faux positif.
                if (c.area > 0.85f || c.area < 0.01f) continue;
                // Zone de TÊTE estimée : si BlazeFace ne détecte pas le visage
                // (trop loin, de profil), on utilise le haut de la boîte
                // personne (tête) pour la visée et l'empreinte. Sans cela,
                // l'enregistrement et la reconnaissance échouaient à 3 m.
                if (c.faceBox == null) {
                    float headW = c.personBox.width() * 0.55f;
                    float headH = c.personBox.height() * 0.26f;
                    float headCx = c.personBox.centerX();
                    c.faceBox = new RectF(headCx - headW / 2f,
                            c.personBox.top - headH * 0.06f,
                            headCx + headW / 2f,
                            c.personBox.top + headH);
                    c.faceEstimated = true;
                }
                candidates.add(c);
            }

            // Visages de l'image (une seule passe de BlazeFace).
            List<Detection> faces = null;
            if (faceDetector != null && !candidates.isEmpty()) {
                try {
                    FaceDetectorResult fr = faceDetector.detect(input);
                    faces = fr.detections();
                } catch (Throwable faceError) {
                    Log.w(TAG, "Détection de visage ratée : " + faceError);
                }
            }
            // Associe à chaque personne le meilleur visage qui la chevauche.
            if (faces != null) {
                for (Candidate c : candidates) {
                    RectF zone = new RectF(c.personBox);
                    zone.inset(-c.personBox.width() * 0.3f, -c.personBox.height() * 0.3f);
                    for (Detection f : faces) {
                        RectF fb = f.boundingBox();
                        if (!RectF.intersects(zone, fb)) continue;
                        float fs = 0f;
                        for (Category fc : f.categories()) fs = Math.max(fs, fc.score());
                        if (fs > c.faceScore) {
                            c.faceScore = fs;
                            c.faceBox = fb;
                        }
                    }
                }
            }

            // Empreintes + identification MULTI-PERSONNES (v6.17) : chaque
            // visage est comparé à TOUTES les personnes connues (maman en
            // premier, puis fils, frères… ajoutés via Réglages).
            boolean followOnly = store.followMotherOnly();
            java.util.List<float[]> refs = store.motherReferences();
            boolean enrollActive = isEnrollWindowActive();
            java.util.List<Object[]> people = store.knownPeopleAll();
            if (faceEmbedding != null && faceEmbedding.isReady()) {
                for (Candidate c : candidates) {
                    if (c.faceBox == null) continue;
                    RectF cropBox = new RectF(c.faceBox);
                    cropBox.inset(-c.faceBox.width() * 0.10f, -c.faceBox.height() * 0.10f);
                    c.embedding = faceEmbedding.embed(currentFrame, cropBox);
                    if (c.embedding != null && !people.isEmpty()) {
                        c.personName = null;
                        c.cosine = -1f;
                        for (Object[] p : people) {
                            String pname = (String) p[0];
                            @SuppressWarnings("unchecked")
                            java.util.List<float[]> prefs = (java.util.List<float[]>) p[1];
                            for (float[] r : prefs) {
                                float sim = FaceEmbedding.similarity(c.embedding, r);
                                if (sim > c.cosine) { c.cosine = sim; c.personName = pname; }
                            }
                        }
                    }
                }
            }

            // Fenêtre d'enregistrement : capturer/affiner la référence de maman.
            if (enrollActive) handleEnrollment(candidates, refs);

            // Recharge les références : l'enregistrement peut les avoir créées.
            refs = store.motherReferences();
            followOnly = store.followMotherOnly();
            long nowMs = System.currentTimeMillis();

            Candidate chosen = null;
            String via = null;
            Candidate unknownHere = null;
            if (followOnly && !refs.isEmpty() && !candidates.isEmpty()) {
                // 1) Un visage correspond à une personne connue ; on suit maman.
                Candidate mother = null;
                for (Candidate c : candidates) {
                    if (c.embedding == null) continue;
                    if (c.personName != null && c.cosine >= MOTHER_MATCH_THRESHOLD) {
                        if ("maman".equals(c.personName)) {
                            if (mother == null || c.cosine > mother.cosine) mother = c;
                        }
                        continue; // personne connue (fils…) : pas d'alerte
                    }
                    if (c.personScore >= 0.45f) {
                        // Visage présent mais inconnu de la famille → alerte.
                        if (unknownHere == null || c.cosine > unknownHere.cosine) unknownHere = c;
                    }
                }
                if (mother != null) {
                    chosen = mother;
                    lastMotherMatchAt = nowMs;
                    via = String.format(java.util.Locale.US, "maman ✓ cos=%.2f", mother.cosine);
                } else if (allFacesAbsent(candidates)) {
                    // 2) Son visage n'est plus visible mais elle l'était il y a
                    //    peu : continuité courte (elle tourne la tête…).
                    if (nowMs - lastMotherMatchAt <= MOTHER_TTL_MS) {
                        chosen = candidates.get(0);
                        for (Candidate c : candidates) {
                            if (c.personScore > chosen.personScore) chosen = c;
                        }
                        via = "continuité maman";
                    } else {
                        logThrottled("Visage de maman non visible → suivi en pause", 6000);
                    }
                } else if (unknownHere != null) {
                    // 3) Une personne INCONNUE est visible → alerte (v6.17).
                    logThrottled(String.format(java.util.Locale.US,
                            "Personne inconnue détectée (cos max famille=%.2f) → alerte",
                            unknownHere.cosine), 30000);
                    fireUnknownAlert(nowMs, unknownHere);
                } else {
                    logThrottled("Visage de maman non visible → suivi en pause", 6000);
                }
            } else {
                // Suivi génrique : la personne la mieux détectée.
                for (Candidate c : candidates) {
                    if (chosen == null || c.personScore > chosen.personScore) chosen = c;
                }
                if (chosen != null) {
                    via = chosen.faceBox != null
                            ? (chosen.faceEstimated ? "tête estimée" : "visage")
                            : "haut du corps";
                }
            }

            // Alerte « maman s'est réveillée » : son visage vient d'être reconnu
            // après une longue absence (30 min) — peu importe la caméra.
            boolean motherMatchedHere = false;
            for (Candidate c : candidates) {
                if (c.embedding != null && "maman".equals(c.personName)
                        && c.cosine >= MOTHER_MATCH_THRESHOLD) {
                    motherMatchedHere = true;
                    break;
                }
            }
            if (motherMatchedHere) {
                // v6.16.1 — APPRENTISSAGE AUTOMATIQUE : quand maman est reconnue
                // avec confiance sous un angle/éclairage NOUVEAU (différent des
                // références connues), l'IA l'ajoute comme référence. La
                // reconnaissance s'améliore d'elle-même dans les 3 caméras
                // (jour, nuit IR, hijab de couleur différente…).
                maybeAutoLearn(candidates, refs, nowMs);
                long prevSeen = lastMotherSeenGlobal;
                lastMotherSeenGlobal = nowMs;
                if (prevSeen != 0 && nowMs - prevSeen >= WAKE_GAP_MS
                        && store.wakeAlertEnabled()) {
                    Log.i(TAG, "Maman réapparaît après "
                            + (nowMs - prevSeen) / 60000 + " min → alerte réveil");
                    WakeAlerter.notifyLocal(appContext, cameraLabel);
                    WakeAlerter.pushNtfy(store.ntfyUrl(), cameraLabel);
                }
            }

            if (chosen != null && listener != null) {
                float cx, cy;
                if (chosen.faceBox != null) {
                    // Visée au milieu-haut de la zone visage/tête estimée.
                    float aimFaceY = chosen.faceBox.top + chosen.faceBox.height() * 0.45f;
                    cx = Math.max(0f, Math.min(1f, chosen.faceBox.centerX() / imgW));
                    cy = Math.max(0f, Math.min(1f, aimFaceY / imgH));
                } else {
                    float aimY = chosen.personBox.top + 0.30f * chosen.personBox.height();
                    cx = Math.max(0f, Math.min(1f, chosen.personBox.centerX() / imgW));
                    cy = Math.max(0f, Math.min(1f, aimY / imgH));
                }
                Log.i(TAG, "Personne détectée score="
                        + String.format(java.util.Locale.US, "%.2f", chosen.personScore)
                        + " visée=(" + String.format(java.util.Locale.US, "%.2f,%.2f", cx, cy) + ")"
                        + " [" + via + "]");
                // mamanMatched : le visage correspond à la référence → le suivi
                // est confirmé d'office (pas besoin de la double détection).
                boolean mamanMatched = via != null && via.startsWith("maman ✓");
                listener.onPerson(cx, cy, chosen.personScore, chosen.area, mamanMatched);
            } else if (candidates.isEmpty() && resultCount.incrementAndGet() % 8 == 0) {
                Log.d(TAG, "Pas de personne confirmée; catégories="
                        + (labels.length() == 0 ? "(aucune boîte)" : labels));
            }
        } catch (Throwable t) {
            Log.w(TAG, "Résultat de détection invalide", t);
        } finally {
            try { input.close(); } catch (Throwable ignored) { }
            Bitmap frame = currentFrame;
            currentFrame = null;
            if (frame != null && !frame.isRecycled()) frame.recycle();
            inFlight.set(false);
        }
    }

    private static boolean allFacesAbsent(List<Candidate> candidates) {
        for (Candidate c : candidates) if (c.faceBox != null) return false;
        return true;
    }

    private static float bestCosine(List<Candidate> candidates) {
        float best = -1f;
        for (Candidate c : candidates) best = Math.max(best, c.cosine);
        return best;
    }

    private void fireUnknownAlert(long nowMs, Candidate unknownHere) {
        if (!store.unknownAlertEnabled()) return;
        if (nowMs - lastUnknownAlertGlobal < 10 * 60 * 1000L) return; // max 1 / 10 min
        lastUnknownAlertGlobal = nowMs;
        Log.i(TAG, "Alerte personne inconnue (caméra " + cameraLabel + ")");
        WakeAlerter.notifyUnknown(appContext, cameraLabel);
        WakeAlerter.pushUnknown(store.ntfyUrl(), cameraLabel);
        // v6.17.1 — LE GÉNIE : capturer le visage de l'inconnu pour que la
        // famille l'identifie plus tard (Réglages → Gérer → nom).
        savePendingFace(unknownHere);
    }

    /** Capture le visage de l'inconnu dans « pending-faces » (max 10 gardés). */
    private void savePendingFace(Candidate c) {
        try {
            if (c.faceBox == null || currentFrame == null || currentFrame.isRecycled()) return;
            RectF crop = new RectF(c.faceBox);
            crop.inset(-crop.width() * 0.15f, -crop.height() * 0.15f);
            int l = Math.max(0, (int) crop.left);
            int t = Math.max(0, (int) crop.top);
            int r = Math.min(currentFrame.getWidth(), (int) Math.ceil(crop.right));
            int b = Math.min(currentFrame.getHeight(), (int) Math.ceil(crop.bottom));
            int w = r - l, h = b - t;
            if (w < 30 || h < 30) return;
            Bitmap face = Bitmap.createBitmap(currentFrame, l, t, w, h);
            int maxSide = 160;
            if (face.getWidth() > maxSide || face.getHeight() > maxSide) {
                float sc = Math.min(maxSide / (float) face.getWidth(),
                        maxSide / (float) face.getHeight());
                Bitmap small = Bitmap.createScaledBitmap(face,
                        Math.round(face.getWidth() * sc),
                        Math.round(face.getHeight() * sc), true);
                face.recycle();
                face = small;
            }
            File dir = new File(appContext.getExternalFilesDir(null), "pending-faces");
            if (!dir.exists()) dir.mkdirs();
            File out = new File(dir, "visage-" + System.currentTimeMillis() + ".jpg");
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(out)) {
                face.compress(Bitmap.CompressFormat.JPEG, 80, fos);
            }
            face.recycle();
            File[] files = dir.listFiles();
            if (files != null && files.length > 10) {
                java.util.Arrays.sort(files,
                        (a, b2) -> Long.compare(a.lastModified(), b2.lastModified()));
                for (int i = 0; i < files.length - 10; i++) files[i].delete();
            }
            Log.i(TAG, "Visage inconnu capturé pour identification : " + out.getName());
        } catch (Throwable t) {
            Log.w(TAG, "Capture du visage impossible : " + t);
        }
    }

    private static volatile long lastUnknownAlertGlobal = 0;

    private void logThrottled(String msg, long intervalMs) {
        long now = SystemClock.uptimeMillis();
        if (now - lastGateLogAt < intervalMs && lastGateLogAt != 0) return;
        lastGateLogAt = now;
        Log.d(TAG, msg);
    }

    /**
     * v6.16.1 — apprentissage automatique de maman : si son visage est reconnu
     * avec une confiance SOLIDE (cos ≥ 0,58) sous un point de vue NOUVEAU
     * (similitude avec les références existantes < 0,88), on ajoute cette
     * empreinte comme référence (max 3 au total, au plus 1 toutes les 10 min
     * par caméra). La reconnaissance couvre ainsi jour/nuit, angles et
     * couleurs de hijab dans les 3 caméras, sans aucune action de la famille.
     */
    private void maybeAutoLearn(List<Candidate> candidates, List<float[]> refs, long nowMs) {
        if (faceEmbedding == null || !faceEmbedding.isReady()) return;
        if (refs.size() >= 3 || nowMs - lastAutoLearnAt < 10 * 60 * 1000L) return;
        for (Candidate c : candidates) {
            if (c.embedding == null || c.cosine < 0.58f) continue;
            float closest = -1f;
            for (float[] r : refs) {
                closest = Math.max(closest, FaceEmbedding.similarity(c.embedding, r));
            }
            if (closest >= 0.88f) continue; // déjà connu, rien à apprendre
            store.addMotherReference(c.embedding);
            lastAutoLearnAt = nowMs;
            Log.i(TAG, "IA apprend un nouveau point de vue de maman (réf "
                    + (refs.size() + 1) + "/3, cos=" + String.format(java.util.Locale.US,
                    "%.2f", c.cosine) + ") — reconnaissance renforcée");
            return; // un seul ajout par analyse
        }
    }

    private boolean isEnrollWindowActive() {
        long at = store.motherEnrollRequestedAt();
        return at > 0 && System.currentTimeMillis() - at < ENROLL_WINDOW_MS
                && store.motherConsent();
    }

    /** Capture/affine les références de maman pendant la fenêtre de 90 s. */
    private void handleEnrollment(List<Candidate> candidates, List<float[]> refs) {
        long requestedAt = store.motherEnrollRequestedAt();
        long now = System.currentTimeMillis();
        // Fin de fenêtre : bilan (succès si au moins 1 échantillon retenu).
        if (now - requestedAt >= ENROLL_WINDOW_MS) {
            if (enrollWindowHandled != requestedAt) {
                enrollWindowHandled = requestedAt;
                int samples = store.motherSampleCount();
                store.clearMotherEnrollmentRequest();
                toast(samples >= 1
                        ? "Visage de maman enregistré ✓ (" + samples + " échantillon(s))"
                        : "Aucun visage capturé — réessaie (90 s devant la caméra)");
                Log.i(TAG, "Enregistrement maman terminé : " + samples + " échantillon(s)");
            }
            return;
        }
        for (Candidate c : candidates) {
            if (c.faceBox == null || c.embedding == null) continue;
            if (refs.isEmpty()) {
                store.setMotherReference(c.embedding, 1);
                refs = store.motherReferences();
                toast("1er échantillon du visage capturé ✓ continue à regarder la caméra");
                Log.i(TAG, "Enregistrement maman : 1re empreinte enregistrée");
            } else {
                // Affine la référence la plus proche si le visage correspond.
                float bestCos = -1f;
                int bestIdx = -1;
                for (int i = 0; i < refs.size(); i++) {
                    float cos = FaceEmbedding.similarity(c.embedding, refs.get(i));
                    if (cos > bestCos) { bestCos = cos; bestIdx = i; }
                }
                if (bestIdx >= 0 && bestCos >= MOTHER_MATCH_THRESHOLD
                        && store.motherSampleCount() < 15 && bestIdx == 0) {
                    java.util.List<float[]> pair = new ArrayList<>();
                    pair.add(refs.get(0));
                    pair.add(c.embedding);
                    float[] avg = FaceEmbedding.average(pair);
                    if (avg != null) {
                        store.setMotherReference(avg, store.motherSampleCount() + 1);
                        refs = store.motherReferences();
                        Log.i(TAG, "Enregistrement maman : empreinte affinée (cos="
                                + String.format(java.util.Locale.US, "%.2f", bestCos)
                                + ", total=" + store.motherSampleCount() + ")");
                    }
                }
            }
        }
    }

    private void toast(String msg) {
        mainHandler.post(() -> {
            try {
                Toast.makeText(appContext, msg, Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) { }
        });
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try { detector.close(); } catch (Throwable ignored) { }
        if (faceDetector != null) {
            try { faceDetector.close(); } catch (Throwable ignored) { }
        }
        if (faceEmbedding != null) faceEmbedding.close();
    }
}
