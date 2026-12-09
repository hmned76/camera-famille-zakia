package com.zakia.camera;

/**
 * Détecteur de mouvement par comparaison d'images — simple et fiable :
 * chaque trame MJPEG est réduite en gris 32x24 et comparée à la précédente.
 * Un score au-dessus du seuil = mouvement.
 */
public class MotionDetector {

    private static final int W = 32, H = 24;
    /** Dimensions de décodage (les mêmes que W/H — utilisées par le service). */
    public static final int W_FIX = 32, H_FIX = 24;
    /** Seuil par défaut : moyenne de différence de gris (0-255). */
    public static final int DEFAULT_THRESHOLD = 14;

    private int[] prev = null;
    private int threshold = DEFAULT_THRESHOLD;
    private int lastScore = 0;

    public void setThreshold(int t) { threshold = t; }
    public int getLastScore() { return lastScore; }

    /**
     * Nourrit le détecteur avec une trame JPEG décodée en petite image.
     * @param gray image en niveaux de gris W*H (obtenue via decodeGray)
     * @return vrai si MOUVEMENT détecté sur cette trame
     */
    public boolean feed(int[] gray) {
        if (gray == null || gray.length != W * H) return false;
        if (prev == null) {
            prev = gray.clone();
            lastScore = 0;
            return false;
        }
        int diff = 0;
        for (int i = 0; i < gray.length; i++) {
            diff += Math.abs(gray[i] - prev[i]);
        }
        lastScore = diff / gray.length;
        boolean motion = lastScore > threshold;
        // ne mémoriser la référence que lentement (le fond évolue : luminosité)
        if (!motion) {
            for (int i = 0; i < gray.length; i++) {
                prev[i] = (prev[i] * 7 + gray[i] * 3) / 10;
            }
        } else {
            // pendant le mouvement, garder la référence du DÉBUT du mouvement
            // (sinon un objet qui s'arrête devient « invisible »)
        }
        return motion;
    }

    public void reset() { prev = null; lastScore = 0; }
}
