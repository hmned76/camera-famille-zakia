package com.zakia.camera;

/**
 * Verrou de l'application : le code famille est demandé à chaque ouverture.
 * Si l'app reste en arrière-plan plus de 2 minutes, le code est redemandé
 * au retour (comme un vrai cadenas).
 */
public final class AppLock {

    /** Durée en arrière-plan avant de redemander le code. */
    public static final long RELOCK_MS = 120_000;

    private static volatile boolean unlocked = false;
    private static volatile long backgroundAt = 0;
    private static int startedCount = 0;

    private AppLock() { }

    public static synchronized void onActivityStarted() {
        if (startedCount == 0 && backgroundAt > 0
                && System.currentTimeMillis() - backgroundAt > RELOCK_MS) {
            unlocked = false; // trop longtemps en arrière-plan → on verrouille
        }
        startedCount++;
    }

    public static synchronized void onActivityStopped() {
        startedCount = Math.max(0, startedCount - 1);
        if (startedCount == 0) backgroundAt = System.currentTimeMillis();
    }

    public static boolean needsCode() { return !unlocked; }

    public static void markUnlocked() {
        unlocked = true;
        backgroundAt = 0;
    }
}
