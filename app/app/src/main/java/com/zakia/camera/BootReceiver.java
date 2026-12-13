package com.zakia.camera;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Relance la surveillance vidéo automatiquement :
 * - après un redémarrage du téléphone (BOOT_COMPLETED) ;
 * - après une mise à jour de l'application (MY_PACKAGE_REPLACED).
 * Le service est START_STICKY : Android le relance aussi seul s'il est tué
 * en mémoire ; ce récepteur couvre le cas du téléphone éteint/rallumé.
 */
public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "BootReceiver";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent == null) return;
        String a = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) return;
        if (!new CameraStore(ctx).gatewayEnabled()) {
            Log.i(TAG, "Téléphone observateur : pas de surveillance automatique");
            return;
        }
        Log.i(TAG, "Démarrage auto (" + a + ") : lancement de la surveillance");
        try {
            ctx.startForegroundService(new Intent(ctx, MotionRecorderService.class));
        } catch (Throwable t) {
            // Sur certaines versions, le démarrage en arrière-plan peut être refusé :
            // l'utilisateur n'aura qu'à ouvrir l'app une fois.
            Log.e(TAG, "Impossible de démarrer le service automatiquement", t);
        }
    }
}
