package com.zakia.camera;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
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

    /** Références du visage de maman (jusqu'à 3 empreintes : direct + photos). */
    public java.util.List<float[]> motherReferences() {
        java.util.List<float[]> out = new java.util.ArrayList<>();
        String json = prefs.getString("mother_refs", null);
        if (json != null && !json.isEmpty()) {
            try {
                org.json.JSONArray arr = new org.json.JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    org.json.JSONArray e = arr.getJSONArray(i);
                    if (e.length() != 192) continue;
                    float[] emb = new float[192];
                    for (int j = 0; j < 192; j++) emb[j] = (float) e.getDouble(j);
                    out.add(emb);
                }
            } catch (Throwable ignored) { }
        }
        // Compatibilité avec l'ancien format (une seule empreinte).
        String legacy = prefs.getString("mother_reference", null);
        if (out.isEmpty() && legacy != null && !legacy.isEmpty()) {
            try {
                org.json.JSONArray arr = new org.json.JSONArray(legacy);
                if (arr.length() == 192) {
                    float[] emb = new float[192];
                    for (int j = 0; j < 192; j++) emb[j] = (float) arr.getDouble(j);
                    out.add(emb);
                }
            } catch (Throwable ignored) { }
        }
        return out;
    }

    /** Remplace la première référence (échantillons du direct). */
    public void setMotherReference(float[] emb, int samples) {
        if (emb == null) {
            prefs.edit().remove("mother_refs").remove("mother_reference")
                    .remove("mother_samples").apply();
            return;
        }
        try {
            java.util.List<float[]> refs = new java.util.ArrayList<>();
            java.util.List<float[]> existing = motherReferences();
            if (!existing.isEmpty()) refs.add(existing.get(0)); // échantillons du direct
            else refs.add(emb);
            saveMotherRefs(refs);
            prefs.edit().putInt("mother_samples", samples).apply();
        } catch (Throwable ignored) { }
    }

    /** Ajoute une référence (ex : une photo), max 3 au total. */
    public void addMotherReference(float[] emb) {
        if (emb == null) return;
        try {
            java.util.List<float[]> refs = new java.util.ArrayList<>(motherReferences());
            if (refs.size() >= 3) return;
            refs.add(emb);
            saveMotherRefs(refs);
        } catch (Throwable ignored) { }
    }

    private void saveMotherRefs(java.util.List<float[]> refs) throws org.json.JSONException {
        org.json.JSONArray arr = new org.json.JSONArray();
        for (float[] e : refs) {
            org.json.JSONArray a = new org.json.JSONArray();
            for (float v : e) a.put(v);
            arr.put(a);
        }
        prefs.edit().putString("mother_refs", arr.toString()).apply();
    }
    public int motherSampleCount() { return prefs.getInt("mother_samples", 0); }
    public boolean hasMotherReference() { return !motherReferences().isEmpty(); }
    public void forgetMother() {
        prefs.edit().remove("mother_refs").remove("mother_reference")
                .remove("mother_samples")
                .putBoolean("follow_mother_only", false)
                .putLong("mother_enroll_at", 0L).apply();
    }

    /** Ne suivre QUE maman (les autres visages sont ignorés). */
    public boolean followMotherOnly() { return prefs.getBoolean("follow_mother_only", false); }
    public void setFollowMotherOnly(boolean on) {
        prefs.edit().putBoolean("follow_mother_only", on).apply();
    }

    // --- v6.17 : personnes connues (fils, frères…) + alerte inconnu ---
    /** Liste des personnes connues AUTRES que maman : JSON [{name, refs:[[...]]}]. */
    private java.util.List<Object[]> readKnownPeopleExtra() {
        java.util.List<Object[]> out = new java.util.ArrayList<>();
        String json = prefs.getString("known_people", null);
        if (json == null) return out;
        try {
            org.json.JSONArray arr = new org.json.JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.getJSONObject(i);
                String name = o.optString("name", "");
                org.json.JSONArray rArr = o.optJSONArray("refs");
                if (name.isEmpty() || rArr == null) continue;
                java.util.List<float[]> refs = new java.util.ArrayList<>();
                for (int j = 0; j < rArr.length() && j < 5; j++) {
                    org.json.JSONArray e = rArr.getJSONArray(j);
                    if (e.length() != 192) continue;
                    float[] emb = new float[192];
                    for (int k = 0; k < 192; k++) emb[k] = (float) e.getDouble(k);
                    refs.add(emb);
                }
                if (!refs.isEmpty()) out.add(new Object[]{name, refs});
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /** Toutes les personnes connues : maman en premier (références du direct),
     *  puis les autres (fils, frères…). */
    public java.util.List<Object[]> knownPeopleAll() {
        java.util.List<Object[]> out = new java.util.ArrayList<>();
        if (!motherReferences().isEmpty()) {
            out.add(new Object[]{"maman", motherReferences()});
        }
        out.addAll(readKnownPeopleExtra());
        return out;
    }

    /** Ajoute (ou enrichit) une personne connue avec une empreinte. */
    public void addKnownPerson(String name, float[] emb) {
        if (name == null || name.trim().isEmpty() || emb == null) return;
        try {
            String clean = name.trim();
            if ("maman".equalsIgnoreCase(clean)) {
                addMotherReference(emb); // maman vit dans mother_refs
                return;
            }
            java.util.List<Object[]> extras = readKnownPeopleExtra();
            for (Object[] p : extras) {
                if (clean.equalsIgnoreCase((String) p[0])) {
                    java.util.List<float[]> refs = (java.util.List<float[]>) p[1];
                    if (refs.size() < 5) refs.add(emb);
                    p[1] = refs;
                    saveKnownPeopleExtra(extras);
                    return;
                }
            }
            java.util.List<float[]> refs = new java.util.ArrayList<>();
            refs.add(emb);
            extras.add(new Object[]{clean, refs});
            saveKnownPeopleExtra(extras);
        } catch (Throwable t) {
            Log.w("CameraStore", "Ajout personne connue impossible : " + t);
        }
    }

    private void saveKnownPeopleExtra(java.util.List<Object[]> extras) throws org.json.JSONException {
        org.json.JSONArray arr = new org.json.JSONArray();
        for (Object[] p : extras) {
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("name", (String) p[0]);
            org.json.JSONArray rArr = new org.json.JSONArray();
            for (float[] e : (java.util.List<float[]>) p[1]) {
                org.json.JSONArray a = new org.json.JSONArray();
                for (float v : e) a.put(v);
                rArr.put(a);
            }
            o.put("refs", rArr);
            arr.put(o);
        }
        prefs.edit().putString("known_people", arr.toString()).apply();
    }

    /** Noms des personnes connues (pour l'affichage Réglages). */
    public java.util.List<String> knownPeopleNames() {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (!motherReferences().isEmpty()) out.add("maman");
        for (Object[] p : readKnownPeopleExtra()) out.add((String) p[0]);
        return out;
    }

    /** Renomme une personne connue (maman garde son nom d'objectif). */
    public void renameKnownPerson(String oldName, String newName) {
        if (oldName == null || newName == null) return;
        String clean = newName.trim();
        if (clean.isEmpty()) return;
        if ("maman".equalsIgnoreCase(oldName)) return; // l'objectif ne change pas
        try {
            java.util.List<Object[]> extras = readKnownPeopleExtra();
            for (Object[] p : extras) {
                if (oldName.equalsIgnoreCase((String) p[0])) {
                    p[0] = clean;
                    saveKnownPeopleExtra(extras);
                    return;
                }
            }
        } catch (Throwable t) {
            Log.w("CameraStore", "Renommage impossible : " + t);
        }
    }

    /** Supprime une personne connue (maman reste toujours). */
    public void removeKnownPerson(String name) {
        if (name == null || "maman".equalsIgnoreCase(name)) return;
        try {
            java.util.List<Object[]> extras = readKnownPeopleExtra();
            java.util.List<Object[]> out = new java.util.ArrayList<>();
            for (Object[] p : extras) {
                if (!name.equalsIgnoreCase((String) p[0])) out.add(p);
            }
            saveKnownPeopleExtra(out);
        } catch (Throwable t) {
            Log.w("CameraStore", "Suppression impossible : " + t);
        }
    }

    /** Me notifier si une personne INCONNUE apparaît. */
    public boolean unknownAlertEnabled() { return prefs.getBoolean("unknown_alert_enabled", false); }
    public void setUnknownAlertEnabled(boolean on) {
        prefs.edit().putBoolean("unknown_alert_enabled", on).apply();
    }

    // --- v6.18 : pont des sonnettes (LinkLemo et apps similaires) ---
    /** Capte les notifications de l'app de sonnette sur cet appareil. */
    public boolean doorbellBridgeEnabled() { return prefs.getBoolean("doorbell_bridge_enabled", false); }
    public void setDoorbellBridgeEnabled(boolean on) {
        prefs.edit().putBoolean("doorbell_bridge_enabled", on).apply();
    }
    /** Mot-clé du paquet de l'app de sonnette (ex : « lemo »). */
    public String doorbellPackageFilter() { return prefs.getString("doorbell_pkg_filter", "fchan"); }
    public void setDoorbellPackageFilter(String f) {
        prefs.edit().putString("doorbell_pkg_filter", f == null ? "" : f.trim()).apply();
    }

    // --- Alerte réveil de maman ---
    /** Me notifier quand maman réapparaît après 30 min d'absence. */
    public boolean wakeAlertEnabled() { return prefs.getBoolean("wake_alert_enabled", false); }
    public void setWakeAlertEnabled(boolean on) {
        prefs.edit().putBoolean("wake_alert_enabled", on).apply();
    }
    /** URL ntfy (ex : https://ntfy.sh/zakia-maman-xxxx) pour le push famille. */
    public String ntfyUrl() { return prefs.getString("ntfy_url", ""); }
    public void setNtfyUrl(String url) {
        prefs.edit().putString("ntfy_url", url == null ? "" : url.trim()).apply();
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
