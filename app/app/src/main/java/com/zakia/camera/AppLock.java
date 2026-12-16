package com.zakia.camera;

/** Verrou désactivé : l'app s'ouvre sans code. */
public final class AppLock {
    public static final long RELOCK_MS = 120_000;
    private AppLock() { }
    public static synchronized void onActivityStarted() { }
    public static synchronized void onActivityStopped() { }
    public static boolean needsCode() { return false; }
    public static void markUnlocked() { }
}
