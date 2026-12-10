package com.zakia.camera;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pont entre le site web et le téléphone : le site dépose des commandes
 * (lampe, position PTZ, message vocal…) que le relais récupère.
 *
 * Chaque caméra surveillée (service) ou ouverte en Live enregistre ici son
 * gestionnaire. Le gestionnaire exécute la commande avec la session SDK
 * courante de la caméra.
 */
public final class SiteCommands {

    public interface Handler {
        /** Commande texte : « lamp:1 », « ir:0 », « ptz:0:1:0 », « center »… */
        void onCommand(String cameraName, String cmd);

        /** Message vocal WAV à jouer vers le haut-parleur de la caméra. */
        default void onTalk(String cameraName, byte[] wav) { }
    }

    private static final Map<String, Handler> HANDLERS = new ConcurrentHashMap<>();

    private SiteCommands() { }

    /** Clé commune avec les dossiers Nextcloud (insensible à la casse). */
    public static String key(String cameraName) {
        return PlaybackActivity.safeFolderName(cameraName).toLowerCase(Locale.ROOT);
    }

    public static void register(String cameraName, Handler h) {
        if (cameraName == null || h == null) return;
        HANDLERS.put(key(cameraName), h);
    }

    public static void unregister(String cameraName, Handler h) {
        if (cameraName == null || h == null) return;
        HANDLERS.remove(key(cameraName), h);
    }

    public static Handler find(String cameraName) {
        if (cameraName == null) return null;
        return HANDLERS.get(key(cameraName));
    }

    /** Envoie une commande texte au gestionnaire de la caméra. */
    public static boolean dispatch(String cameraName, String cmd) {
        Handler h = find(cameraName);
        if (h == null) return false;
        try { h.onCommand(cameraName, cmd); return true; } catch (Throwable ignored) { return false; }
    }

    /** Envoie un message vocal au gestionnaire de la caméra. */
    public static boolean talk(String cameraName, byte[] wav) {
        Handler h = find(cameraName);
        if (h == null || wav == null || wav.length < 200) return false;
        try { h.onTalk(cameraName, wav); return true; } catch (Throwable ignored) { return false; }
    }
}
