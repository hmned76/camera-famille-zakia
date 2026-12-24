package com.zakia.camera;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Stockage local des caméras (UID + nom) et des réglages Nextcloud. */
public class CameraStore {

    public static class Cam {
        public String uid;    // ex: PTZD157159LZYDD
        public String name;   // ex: Salon
        public Cam(String uid, String name) { this.uid = uid; this.name = name; }
    }

    /** Vrai UID de caméra P2P : exclut les entrées LAN/ONVIF et la caméra
     *  fantôme « XXX… » qui faisait tourner l'app dans le vide. */
    public static boolean isP2pUid(String uid) {
        if (uid == null) return false;
        String u = uid.trim().toUpperCase(java.util.Locale.ROOT);
        return !u.isEmpty() && !u.startsWith("LAN-")
                && !u.startsWith("ONVIF-") && !u.startsWith("XXX");
    }

    private static final String PREFS = "zakia_cameras";
    private static final String KEY_CAMS = "cams";
    private static final String KEY_NC_URL = "nc_url";     // ex: https://192.168.100.199/remote.php/dav/files/USER
    private static final String KEY_NC_USER = "nc_user";
    private static final String KEY_NC_PASS = "nc_pass";

    private final SharedPreferences prefs;

    public CameraStore(Context ctx) {
        prefs = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public List<Cam> list() {
        List<Cam> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString(KEY_CAMS, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                out.add(new Cam(o.optString("uid"), o.optString("name")));
            }
        } catch (Exception ignored) { }
        return out;
    }

    public void save(List<Cam> cams) {
        try {
            JSONArray arr = new JSONArray();
            for (Cam c : cams) {
                JSONObject o = new JSONObject();
                o.put("uid", c.uid);
                o.put("name", c.name);
                arr.put(o);
            }
            prefs.edit().putString(KEY_CAMS, arr.toString()).apply();
        } catch (Exception ignored) { }
    }

    public void add(String uid, String name) {
        List<Cam> cams = list();
        for (Cam c : cams) if (c.uid.equalsIgnoreCase(uid)) return;
        cams.add(new Cam(uid, name));
        save(cams);
    }

    public Cam findByUid(String uid) {
        if (uid == null) return null;
        for (Cam c : list()) if (uid.equalsIgnoreCase(c.uid)) return c;
        return null;
    }

    public void rename(String uid, String newName) {
        List<Cam> cams = list();
        for (Cam c : cams) if (c.uid.equalsIgnoreCase(uid)) { c.name = newName; break; }
        save(cams);
    }

    public void remove(String uid) {
        List<Cam> cams = list();
        for (int i = cams.size() - 1; i >= 0; i--)
            if (cams.get(i).uid.equalsIgnoreCase(uid)) cams.remove(i);
        save(cams);
    }

    // --- Statut connexion (LED) : ensemble des UIDs détectés en ligne ---
    private final java.util.Set<String> online = new java.util.HashSet<>();

    public void setOnline(String uid, boolean up) {
        if (up) online.add(uid); else online.remove(uid);
    }
    public boolean isOnline(String uid) { return online.contains(uid); }

    // --- Réglages Nextcloud (sauvegarde /srv/camera) ---
    public String ncUrl()  {
        String u = prefs.getString(KEY_NC_URL, "");
        return (u == null || u.trim().isEmpty()) ? WebDavClient.REMOTE_URL : u;
    }
    public String ncUser() { return prefs.getString(KEY_NC_USER, ""); }
    public String ncPass() { return prefs.getString(KEY_NC_PASS, ""); }

    // --- Enregistrement sur mouvement ---
    /** v4.8 : activée par défaut (sauvegarde sur mouvement demandée par l'utilisateur). */
    public boolean motionEnabled() { return prefs.getBoolean("motion_enabled", true); }
    public void setMotionEnabled(boolean on) {
        prefs.edit().putBoolean("motion_enabled", on).apply();
    }

    /** Suivi PTZ logiciel facultatif : désactivé jusqu'à activation explicite. */
    public boolean autoTrackEnabled() { return prefs.getBoolean("auto_track_enabled", false); }
    public void setAutoTrackEnabled(boolean on) {
        prefs.edit().putBoolean("auto_track_enabled", on).apply();
    }

    // --- Reconnaissance du visage de maman (100 % local) ---
    /** Accord de la mère : précondition à tout enregistrement de visage. */
    public boolean motherConsent() { return prefs.getBoolean("mother_consent", false); }
    public void setMotherConsent(boolean ok) {
        prefs.edit().putBoolean("mother_consent", ok).apply();
    }

    /** Instant (millis) de la dernière demande d'enregistrement, 0 = aucune. */
    public long motherEnrollRequestedAt() { return prefs.getLong("mother_enroll_at", 0L); }
    public void requestMotherEnrollment(long nowMs) {
        prefs.edit().putLong("mother_enroll_at", nowMs).apply();
    }
    public void clearMotherEnrollmentRequest() {
        prefs.edit().putLong("mother_enroll_at", 0L).apply();
    }

    /** Empreinte de référence (JSON de 192 floats L2-normalisés) ou null. */
    public float[] motherReference() {
        String json = prefs.getString("mother_reference", null);
        if (json == null || json.isEmpty()) return null;
        try {
            org.json.JSONArray arr = new org.json.JSONArray(json);
            float[] out = new float[arr.length()];
            for (int i = 0; i < arr.length(); i++) out[i] = (float) arr.getDouble(i);
            return out.length == 192 ? out : null;
        } catch (Throwable t) {
            return null;
        }
    }
    public void setMotherReference(float[] emb, int samples) {
        if (emb == null) {
            prefs.edit().remove("mother_reference").remove("mother_samples").apply();
            return;
        }
        try {
            org.json.JSONArray arr = new org.json.JSONArray();
            for (float v : emb) arr.put(v);
            prefs.edit().putString("mother_reference", arr.toString())
                    .putInt("mother_samples", samples).apply();
        } catch (Throwable t) {
            // put(double) refuse NaN/Infini : jamais attendu avec un modèle sain.
        }
    }
    public int motherSampleCount() { return prefs.getInt("mother_samples", 0); }
    public boolean hasMotherReference() { return motherReference() != null; }
    public void forgetMother() {
        prefs.edit().remove("mother_reference").remove("mother_samples")
                .putBoolean("follow_mother_only", false)
                .putLong("mother_enroll_at", 0L).apply();
    }

    /** Ne suivre QUE maman (les autres visages sont ignorés). */
    public boolean followMotherOnly() { return prefs.getBoolean("follow_mother_only", false); }
    public void setFollowMotherOnly(boolean on) {
        prefs.edit().putBoolean("follow_mother_only", on).apply();
    }

    /** Son de la caméra : activé par défaut comme en v4.3/v4.4 (le lecteur
     *  audio natif OpenSL ES du SDK joue le flux). Désactivable dans Réglages. */
    public boolean soundEnabled() { return prefs.getBoolean("sound_enabled", true); }
    public void setSoundEnabled(boolean on) {
        prefs.edit().putBoolean("sound_enabled", on).apply();
    }

    // --- Passerelle du site (un seul téléphone doit envoyer le direct) ---
    /** true par défaut : ce téléphone alimente le site (relais + surveillance). */
    public boolean gatewayEnabled() { return prefs.getBoolean("gateway_enabled", true); }
    public void setGatewayEnabled(boolean on) {
        prefs.edit().putBoolean("gateway_enabled", on).apply();
    }

    /** URL WebDAV complète validée par le test de connexion (sinon vide). */
    public String ncBase() { return prefs.getString("nc_base", ""); }
    public void setNcBase(String base) { prefs.edit().putString("nc_base", base).apply(); }

    public void setNextcloud(String url, String user, String pass) {
        prefs.edit().putString(KEY_NC_URL, url)
                .putString(KEY_NC_USER, user)
                .putString(KEY_NC_PASS, pass).apply();
    }
}
