package com.zakia.camera;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;

/** Réglages : serveur Nextcloud (sauvegarde legacy : /Camera/<nom caméra>/). */
public class SettingsActivity extends AppCompatActivity {

    private CameraStore store;
    private EditText etUrl, etUser, etPass;
    private TextView tvResolved;
    private android.widget.EditText etNtfyUrl;
    /** Rafraîchit la section « maman » chaque seconde quand l’écran est ouvert. */
    private final android.os.Handler motherUiHandler = new android.os.Handler();
    private Runnable refreshMotherUi;
    private final Runnable motherUiTick = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed()) return;
            if (refreshMotherUi != null) refreshMotherUi.run();
            motherUiHandler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        store = new CameraStore(this);

        etUrl = findViewById(R.id.et_nc_url);
        etUser = findViewById(R.id.et_nc_user);
        etPass = findViewById(R.id.et_nc_pass);
        tvResolved = findViewById(R.id.tv_nc_resolved);
        String urlEnregistree = store.ncUrl();
        etUrl.setText(urlEnregistree == null || urlEnregistree.trim().isEmpty()
                ? WebDavClient.REMOTE_URL : urlEnregistree);
        String user = store.ncUser();
        etUser.setText(user == null || user.trim().isEmpty()
                ? BuildConfig.NC_DEFAULT_USER : user);
        String pass = store.ncPass();
        etPass.setText(pass == null || pass.isEmpty()
                ? BuildConfig.NC_DEFAULT_PASS : pass);
        updatePreview();

        android.widget.TextView tvVersion = findViewById(R.id.tv_settings_version);
        if (tvVersion != null) tvVersion.setText("Camera Famille Zakia — version " + ZakiaApp.appVersion());

        findViewById(R.id.btn_save).setOnClickListener(v -> {
            save();
            new AlertDialog.Builder(this).setMessage("Réglages enregistrés").setPositiveButton("OK", null).show();
        });

        findViewById(R.id.btn_test).setOnClickListener(v -> test());

        // Android ne doit jamais fermer l'app (elle est la passerelle du site web)
        findViewById(R.id.btn_battery).setOnClickListener(v -> {
            try {
                android.net.Uri uri = android.net.Uri.parse("package:" + getPackageName());
                startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, uri));
            } catch (Throwable t) {
                toast("Ouvre Réglages → Batterie → sans restriction pour cette app");
            }
        });

        // Passerelle principale : un seul téléphone envoie le direct au site.
        androidx.appcompat.widget.SwitchCompat swGateway =
                findViewById(R.id.sw_gateway);
        swGateway.setChecked(store.gatewayEnabled());
        androidx.appcompat.widget.SwitchCompat sw =
                findViewById(R.id.sw_motion);
        androidx.appcompat.widget.SwitchCompat swAutoTrack =
                findViewById(R.id.sw_auto_track);
        swAutoTrack.setChecked(store.autoTrackEnabled());
        swAutoTrack.setEnabled(store.gatewayEnabled() && store.motionEnabled());
        swAutoTrack.setOnCheckedChangeListener((btn, on) -> {
            if (on && (!store.gatewayEnabled() || !store.motionEnabled())) {
                swAutoTrack.setChecked(false);
                toast("Active d'abord la passerelle et la surveillance de mouvement.");
                return;
            }
            store.setAutoTrackEnabled(on);
            toast(on
                    ? "Suivi IA activé : courtes corrections PTZ vers la personne détectée."
                    : "Suivi PTZ automatique désactivé.");
        });

        // --- Suivre uniquement maman (reconnaissance du visage, 100 % local) ---
        androidx.appcompat.widget.SwitchCompat chkMotherConsent =
                findViewById(R.id.chk_mother_consent);
        android.widget.Button btnEnrollMother = findViewById(R.id.btn_enroll_mother);
        android.widget.TextView tvMotherStatus = findViewById(R.id.tv_mother_status);
        android.widget.TextView tvPeopleStatus = findViewById(R.id.tv_people_status);
        android.widget.Button btnAddPerson = findViewById(R.id.btn_add_person);
        androidx.appcompat.widget.SwitchCompat swUnknownAlert = findViewById(R.id.sw_unknown_alert);
        androidx.appcompat.widget.SwitchCompat swFollowMotherOnly =
                findViewById(R.id.sw_follow_mother_only);

        refreshMotherUi = () -> {
            boolean consent = store.motherConsent();
            chkMotherConsent.setChecked(consent);
            btnEnrollMother.setEnabled(consent && store.gatewayEnabled() && store.motionEnabled());
            boolean hasRef = store.hasMotherReference();
            int samples = store.motherSampleCount();
            long requestedAt = store.motherEnrollRequestedAt();
            boolean enrolling = requestedAt > 0
                    && System.currentTimeMillis() - requestedAt < 90000;
            String status;
            if (enrolling) {
                status = "⏳ Enregistrement en cours… place ta mère devant une caméra ("
                        + Math.max(1, (90000 - (System.currentTimeMillis() - requestedAt)) / 1000)
                        + " s restantes)";
            } else if (hasRef) {
                status = "✔ Référence enregistrée (" + samples + " échantillon(s)). "
                        + "Tu peux refaire l’enregistrement pour l’affiner.";
            } else {
                status = "Aucune référence enregistrée.";
            }
            tvMotherStatus.setText(status);
            // v6.17 : personnes connues (maman + autres)
            java.util.List<String> names = store.knownPeopleNames();
            StringBuilder people = new StringBuilder();
            for (String n : names) {
                if (people.length() > 0) people.append(", ");
                people.append(n);
            }
            tvPeopleStatus.setText(people.length() == 0
                    ? "Personnes connues : aucune — ajoute ta mère puis ta famille."
                    : "Personnes connues : " + people + " ✓");
            btnAddPerson.setEnabled(consent);
            swUnknownAlert.setChecked(store.unknownAlertEnabled());
            swUnknownAlert.setEnabled(!names.isEmpty());
            swFollowMotherOnly.setChecked(store.followMotherOnly());
            swFollowMotherOnly.setEnabled(hasRef && store.autoTrackEnabled());
        };
        refreshMotherUi.run();

        chkMotherConsent.setOnCheckedChangeListener((btn, ok) -> {
            store.setMotherConsent(ok);
            btnEnrollMother.setEnabled(ok && store.gatewayEnabled() && store.motionEnabled());
        });
        btnEnrollMother.setOnClickListener(v -> {
            if (!store.motherConsent()) {
                toast("Coche d’abord l’accord de ta mère.");
                return;
            }
            store.requestMotherEnrollment(System.currentTimeMillis());
            refreshMotherUi.run();
            toast("Enregistrement lancé (90 s) : place ta mère devant la caméra, face à elle, bien éclairée.");
        });
        android.widget.Button btnPhotoMother = findViewById(R.id.btn_photo_mother);
        btnPhotoMother.setOnClickListener(v -> {
            if (!store.motherConsent()) {
                toast("Coche d’abord l’accord de ta mère.");
                return;
            }
            android.content.Intent pick = new android.content.Intent(
                    android.content.Intent.ACTION_GET_CONTENT);
            pick.setType("image/*");
            try {
                startActivityForResult(
                        android.content.Intent.createChooser(pick, "Choisis une photo nette de ta mère"),
                        555);
            } catch (Throwable t) {
                toast("Impossible d’ouvrir la galerie : " + t);
            }
        });
        // v6.17 : ajouter une PERSONNE connue (fils, frère…) par photo.
        btnAddPerson.setOnClickListener(v -> {
            if (!store.motherConsent()) {
                toast("Coche d’abord l’accord (il couvre tout le visage analysé).");
                return;
            }
            android.content.Intent pick = new android.content.Intent(
                    android.content.Intent.ACTION_GET_CONTENT);
            pick.setType("image/*");
            try {
                startActivityForResult(
                        android.content.Intent.createChooser(pick, "Choisis une photo nette de la personne"),
                        556);
            } catch (Throwable t) {
                toast("Impossible d’ouvrir la galerie : " + t);
            }
        });
        // v6.17 : gérer (renommer/supprimer) les personnes connues.
        android.widget.Button btnManagePeople = findViewById(R.id.btn_manage_people);
        btnManagePeople.setOnClickListener(v -> {
            // v6.17.1 : des visages capturés par l'IA attendent l'identification.
            File dir = new File(getExternalFilesDir(null), "pending-faces");
            File[] pending = dir.listFiles((d, n) -> n.endsWith(".jpg"));
            if (pending != null && pending.length > 0) {
                java.util.Arrays.sort(pending, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
                String[] items = new String[pending.length];
                java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("HH:mm", java.util.Locale.FRANCE);
                for (int i = 0; i < pending.length; i++) {
                    items[i] = "👤 Visage capté à "
                            + fmt.format(new java.util.Date(pending[i].lastModified()))
                            + " — appuie pour identifier";
                }
                new android.app.AlertDialog.Builder(this)
                        .setTitle("Visages en attente d'identification (" + pending.length + ")")
                        .setItems(items, (dg, which) -> identifyPendingFace(pending[which]))
                        .setNeutralButton("Fermer", null)
                        .show();
                return;
            }
            java.util.List<String> names = store.knownPeopleNames();
            if (names.isEmpty()) {
                toast("Aucun visage en attente et aucune personne enregistrée — ajoute d’abord une photo.");
                return;
            }
            String[] arr = names.toArray(new String[0]);
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Personnes connues — appuie pour gérer")
                    .setItems(arr, (dg, which) -> {
                        String who = arr[which];
                        if ("maman".equalsIgnoreCase(who)) {
                            toast("❤️ Maman est l’objectif du suivi — elle ne se renomme pas.");
                            return;
                        }
                        new android.app.AlertDialog.Builder(this)
                                .setTitle(who)
                                .setItems(new String[]{"✏️ Renommer", "🗑 Supprimer"}, (d2, w2) -> {
                                    if (w2 == 0) {
                                        android.widget.EditText et = new android.widget.EditText(this);
                                        et.setHint("nouveau nom (ex : Ayoub Mned mon fils)");
                                        new android.app.AlertDialog.Builder(this)
                                                .setTitle("Renommer " + who)
                                                .setView(et)
                                                .setPositiveButton("OK", (d3, w3) -> {
                                                    store.renameKnownPerson(who, et.getText().toString());
                                                    refreshMotherUi.run();
                                                    toast("Renommé ✓");
                                                })
                                                .setNegativeButton("Annuler", null)
                                                .show();
                                    } else {
                                        store.removeKnownPerson(who);
                                        refreshMotherUi.run();
                                        toast(who + " supprimé(e) ✓");
                                    }
                                })
                                .show();
                    })
                    .show();
        });
        swUnknownAlert.setOnCheckedChangeListener((btn, on) -> {
            store.setUnknownAlertEnabled(on);
            toast(on
                    ? "Alerte inconnu activée : tu seras notifié si un visage inconnu apparaît."
                    : "Alerte inconnu désactivée.");
        });

        // --- v6.18 : pont des sonnettes (LinkLemo et apps similaires) ---
        androidx.appcompat.widget.SwitchCompat swDoorbell = findViewById(R.id.sw_doorbell_bridge);
        android.widget.EditText etDoorbellPkg = findViewById(R.id.et_doorbell_pkg);
        android.widget.Button btnNotifAccess = findViewById(R.id.btn_notif_access);
        etDoorbellPkg.setText(store.doorbellPackageFilter());
        swDoorbell.setChecked(store.doorbellBridgeEnabled());
        swDoorbell.setOnCheckedChangeListener((btn, on) -> {
            store.setDoorbellBridgeEnabled(on);
            store.setDoorbellPackageFilter(etDoorbellPkg.getText().toString().trim());
            if (on) {
                toast("Pont des sonnettes activé — installe l’app de sonnette ici et accorde l’accès aux notifications.");
                try {
                    startActivity(new android.content.Intent(
                            android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                } catch (Throwable ignored) { }
            } else {
                toast("Pont des sonnettes désactivé.");
            }
        });
        btnNotifAccess.setOnClickListener(v -> {
            try {
                startActivity(new android.content.Intent(
                        android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            } catch (Throwable t) {
                toast("Écran introuvable : " + t);
            }
        });
        swFollowMotherOnly.setOnCheckedChangeListener((btn, on) -> {
            if (on && !store.hasMotherReference()) {
                swFollowMotherOnly.setChecked(false);
                toast("Enregistre d’abord le visage de ta mère.");
                return;
            }
            if (on && !store.autoTrackEnabled()) {
                swFollowMotherOnly.setChecked(false);
                toast("Active d’abord « Suivre une personne ».");
                return;
            }
            store.setFollowMotherOnly(on);
            toast(on
                    ? "La caméra ne suivra que maman."
                    : "La caméra suivra toute personne détectée.");
        });

        // --- Alerte réveil de maman (notification locale + push ntfy) ---
        androidx.appcompat.widget.SwitchCompat swWakeAlert = findViewById(R.id.sw_wake_alert);
        etNtfyUrl = findViewById(R.id.et_ntfy_url);
        android.widget.Button btnTestWake = findViewById(R.id.btn_test_wake);
        etNtfyUrl.setText(store.ntfyUrl());
        // Sauvegarde automatique à chaque frappe : le lien ne se perd plus
        // en sortant de Réglages (demande utilisateur).
        etNtfyUrl.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                store.setNtfyUrl(s.toString().trim());
            }
        });
        swWakeAlert.setChecked(store.wakeAlertEnabled());
        swWakeAlert.setEnabled(store.hasMotherReference());
        swWakeAlert.setOnCheckedChangeListener((btn, on) -> {
            if (on && !store.hasMotherReference()) {
                swWakeAlert.setChecked(false);
                toast("Enregistre d’abord le visage de ta mère.");
                return;
            }
            store.setWakeAlertEnabled(on);
            store.setNtfyUrl(etNtfyUrl.getText().toString().trim());
            toast(on
                    ? "Alertes réveil activées (30 min d’absence). Configure ntfy sur ton téléphone pour le push."
                    : "Alertes réveil désactivées.");
        });
        btnTestWake.setOnClickListener(v -> {
            store.setNtfyUrl(etNtfyUrl.getText().toString().trim());
            WakeAlerter.notifyLocal(getApplicationContext(), "test");
            WakeAlerter.pushNtfy(etNtfyUrl.getText().toString().trim(), "test");
            toast("Notification de test envoyée (locale + push ntfy si l’URL est remplie).");
        });

        swGateway.setOnCheckedChangeListener((btn, on) -> {
            store.setGatewayEnabled(on);
            sw.setEnabled(on);
            swAutoTrack.setEnabled(on && store.motionEnabled());
            if (on) {
                RelayPusher.start();
                if (store.motionEnabled()) {
                    startForegroundService(new Intent(this, MotionRecorderService.class));
                }
                toast("Passerelle activée : ce téléphone alimente le site.");
            } else {
                RelayPusher.stop();
                stopService(new Intent(this, MotionRecorderService.class));
                toast("Mode observateur : ce téléphone ne perturbe pas la passerelle.");
            }
        });

        // Son optionnel : lit les trames audio type 6 avec AudioTrack.
        androidx.appcompat.widget.SwitchCompat swSound = findViewById(R.id.sw_sound);
        if (swSound != null) {
            swSound.setChecked(store.soundEnabled());
            swSound.setOnCheckedChangeListener((btn, on) -> {
                store.setSoundEnabled(on);
                toast(on ? "Son activé (expérimental) — ouvre une caméra pour écouter"
                         : "Son désactivé");
            });
        }

        // Enregistrement sur mouvement : démarre/arrête le service de surveillance
        sw.setChecked(store.motionEnabled());
        sw.setEnabled(store.gatewayEnabled());
        sw.setOnCheckedChangeListener((btn, on) -> {
            if (on && !store.gatewayEnabled()) {
                sw.setChecked(false);
                toast("Active d'abord « passerelle principale » pour surveiller les caméras.");
                return;
            }
            store.setMotionEnabled(on);
            swAutoTrack.setEnabled(on && store.gatewayEnabled());
            if (!on && store.autoTrackEnabled()) {
                store.setAutoTrackEnabled(false);
                swAutoTrack.setChecked(false);
            }
            if (on) {
                if (android.os.Build.VERSION.SDK_INT >= 33
                        && ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                                != PackageManager.PERMISSION_GRANTED) {
                    ActivityCompat.requestPermissions(this,
                            new String[]{Manifest.permission.POST_NOTIFICATIONS}, 78);
                }
                startForegroundService(new Intent(this, MotionRecorderService.class));
                toast("Surveillance de mouvement activée");
            } else {
                stopService(new Intent(this, MotionRecorderService.class));
                toast("Surveillance de mouvement désactivée");
            }
        });
    }

    /** v6.17.1 — identifie un visage capturé : photo + nom → personne connue. */
    private void identifyPendingFace(File jpg) {
        try {
            android.graphics.Bitmap face = android.graphics.BitmapFactory.decodeFile(jpg.getAbsolutePath());
            if (face == null) { toast("Visage illisible — ignoré"); jpg.delete(); return; }
            ImageView iv = new android.widget.ImageView(this);
            iv.setImageBitmap(face);
            iv.setAdjustViewBounds(true);
            iv.setPadding(8, 0, 8, 8);
            android.widget.EditText et = new android.widget.EditText(this);
            et.setHint("nom (ex : Ayoub Mned mon fils)");
            android.widget.LinearLayout box = new android.widget.LinearLayout(this);
            box.setOrientation(android.widget.LinearLayout.VERTICAL);
            box.setPadding(24, 8, 24, 0);
            box.addView(iv);
            box.addView(et);
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Qui est cette personne ?")
                    .setView(box)
                    .setPositiveButton("✅ Enregistrer comme connu", (d, w) -> {
                        String nom = et.getText().toString().trim();
                        if (nom.isEmpty()) { toast("Nom requis — le visage reste en attente"); return; }
                        try {
                            FaceEmbedding emb = new FaceEmbedding(getApplicationContext());
                            float[] vec;
                            try {
                                vec = emb.embed(face, new android.graphics.RectF(
                                        0, 0, face.getWidth(), face.getHeight()));
                            } finally {
                                emb.close();
                            }
                            if (vec == null) { toast("Empreinte impossible — réessaie"); return; }
                            store.addKnownPerson(nom, vec);
                            jpg.delete();
                            face.recycle();
                            refreshMotherUi.run();
                            toast("✅ « " + nom + " » reconnu désormais par l’IA");
                        } catch (Throwable t) {
                            toast("Erreur : " + t);
                        }
                    })
                    .setNeutralButton("🗑 Ignorer", (d, w) -> {
                        jpg.delete();
                        face.recycle();
                        toast("Ignoré ✓");
                    })
                    .show();
        } catch (Throwable t) {
            toast("Erreur : " + t);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode != 555 && requestCode != 556) return;
        boolean forPerson = requestCode == 556;
        try {
            android.net.Uri uri = data.getData();
            if (uri == null) { toast("Aucune photo choisie"); return; }
            // Décode en limitant la taille (une grande photo suffit à ~1280 px).
            android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            try (java.io.InputStream is = getContentResolver().openInputStream(uri)) {
                android.graphics.BitmapFactory.decodeStream(is, null, opts);
            }
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = Math.max(1, Math.max(
                    opts.outWidth, opts.outHeight) / 1280);
            android.graphics.Bitmap photo;
            try (java.io.InputStream is = getContentResolver().openInputStream(uri)) {
                photo = android.graphics.BitmapFactory.decodeStream(is, null, opts);
            }
            if (photo == null) { toast("Photo illisible"); return; }
            // Détecte le plus grand visage de la photo (BlazeFace, mode IMAGE).
            com.google.mediapipe.tasks.core.BaseOptions fBase =
                    com.google.mediapipe.tasks.core.BaseOptions.builder()
                            .setModelAssetPath("face_detector.tflite").build();
            com.google.mediapipe.tasks.vision.facedetector.FaceDetector.FaceDetectorOptions fOpts =
                    com.google.mediapipe.tasks.vision.facedetector.FaceDetector.FaceDetectorOptions.builder()
                            .setBaseOptions(fBase)
                            .setRunningMode(com.google.mediapipe.tasks.vision.core.RunningMode.IMAGE)
                            .setMinDetectionConfidence(0.35f)
                            .build();
            com.google.mediapipe.tasks.vision.facedetector.FaceDetector fd =
                    com.google.mediapipe.tasks.vision.facedetector.FaceDetector.createFromOptions(
                            getApplicationContext(), fOpts);
            com.google.mediapipe.framework.image.MPImage mpImg =
                    new com.google.mediapipe.framework.image.BitmapImageBuilder(photo).build();
            com.google.mediapipe.tasks.vision.facedetector.FaceDetectorResult res = fd.detect(mpImg);
            android.graphics.RectF best = null;
            float bestArea = 0f;
            for (com.google.mediapipe.tasks.components.containers.Detection d : res.detections()) {
                float s = 0f;
                for (com.google.mediapipe.tasks.components.containers.Category c : d.categories()) {
                    s = Math.max(s, c.score());
                }
                if (s < 0.30f) continue;
                android.graphics.RectF b = d.boundingBox();
                float area = b.width() * b.height();
                // Le PLUS GRAND visage gagne (tri par taille, pas par score).
                if (area > bestArea) { bestArea = area; best = b; }
            }
            mpImg.close();
            fd.close();
            if (best == null) {
                photo.recycle();
                toast("Aucun visage détecté dans cette photo — essaie une photo de face, nette.");
                return;
            }
            FaceEmbedding emb = new FaceEmbedding(getApplicationContext());
            try {
                best.inset(-best.width() * 0.10f, -best.height() * 0.10f);
                float[] vector = emb.embed(photo, best);
                if (vector == null) {
                    toast("Visage trop petit sur cette photo — essaie une photo plus rapprochée.");
                } else if (forPerson) {
                    // v6.17 : demande le NOM de la personne (fils, frère…).
                    final float[] vec = vector;
                    new android.app.AlertDialog.Builder(this)
                            .setTitle("Nom de la personne")
                            .setView(new android.widget.EditText(this) {{ setHint("ex : fils"); }})
                            .setPositiveButton("Enregistrer", (dg, w) -> {
                                android.widget.EditText et = (android.widget.EditText) ((android.app.AlertDialog) dg)
                                        .findViewById(android.R.id.edit);
                                String nom = et != null ? et.getText().toString().trim() : "";
                                if (nom.isEmpty()) { toast("Nom requis"); return; }
                                store.addKnownPerson(nom, vec);
                                refreshMotherUi.run();
                                toast("✅ « " + nom + " » enregistré(e) — l’IA le/la reconnaîtra");
                            })
                            .setNegativeButton("Annuler", null)
                            .show();
                } else {
                    store.addMotherReference(vector);
                    refreshMotherUi.run();
                    toast("Photo de maman ajoutée comme référence ✓");
                }
            } finally {
                emb.close();
                photo.recycle();
            }
        } catch (Throwable t) {
            toast("Photo non traitée : " + t);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        motherUiHandler.post(motherUiTick);
    }

    @Override
    protected void onPause() {
        motherUiHandler.removeCallbacks(motherUiTick);
        // Persiste le lien ntfy au cas où (double sécurité).
        if (etNtfyUrl != null && store != null) {
            store.setNtfyUrl(etNtfyUrl.getText().toString().trim());
        }
        super.onPause();
    }

    private void save() {
        store.setNextcloud(etUrl.getText().toString().trim(),
                etUser.getText().toString().trim(),
                etPass.getText().toString().trim());
        updatePreview();
    }

    private void updatePreview() {
        String base = WebDavClient.buildBase(etUrl.getText().toString().trim(), etUser.getText().toString().trim());
        tvResolved.setText("URL WebDAV : " + (base.isEmpty() ? "—" : base));
    }

    /** Teste la connexion ; essaie plusieurs variantes et affiche un diagnostic clair. */
    private void test() {
        String input = etUrl.getText().toString().trim();
        if (input.isEmpty()) {
            input = WebDavClient.REMOTE_URL;
            etUrl.setText(input);
        }
        save();
        String user = etUser.getText().toString().trim();
        String pass = etPass.getText().toString().trim();

        if (user.isEmpty()) {
            showResult(false, "Renseigne l'utilisateur Nextcloud (ex : serveur-mned).");
            return;
        }
        if (pass.isEmpty()) {
            showResult(false, "Renseigne le mot de passe d'application Nextcloud.\n"
                    + "Nextcloud → Paramètres → Sécurité → Mots de passe des applications.");
            return;
        }

        java.util.List<String> candidates = new java.util.ArrayList<>();
        // v5.4 : adresse saisie, puis adresse distante (4G/5G + Wi-Fi), puis LAN.
        String b1 = WebDavClient.buildBase(input, user);
        addCandidate(candidates, b1);
        addCandidate(candidates, WebDavClient.buildBase(WebDavClient.REMOTE_URL, user));
        addCandidate(candidates, WebDavClient.buildBase("192.168.100.199/nextcloud", user));
        // variante Nextcloud dans un sous-dossier /nextcloud
        if (!input.contains("/remote.php") && !input.toLowerCase().contains("/nextcloud")) {
            addCandidate(candidates, WebDavClient.buildBase(input + "/nextcloud", user));
        }
        // variante en HTTPS (si le serveur possède un certificat)
        if (input.startsWith("http://")) {
            addCandidate(candidates, WebDavClient.buildBase("https://" + input.substring(7), user));
        }
        // variante racine utilisateur (sans /Camera/) : suffit à prouver la connexion
        for (String c : new java.util.ArrayList<>(candidates)) {
            if (c.endsWith("/Camera/")) {
                addCandidate(candidates, c.substring(0, c.length() - "Camera/".length()));
            }
        }
        if (candidates.isEmpty()) { showResult(false, "Renseigne l'adresse du serveur."); return; }

        toast("Test en cours...");
        tryNext(candidates, 0, user, pass, null);
    }

    private static void addCandidate(java.util.List<String> list, String url) {
        if (url != null && !url.isEmpty() && !list.contains(url)) list.add(url);
    }

    private void tryNext(java.util.List<String> candidates, int i, String user, String pass, String lastError) {
        if (i >= candidates.size()) {
            showResult(false, friendly(lastError));
            return;
        }
        String base = candidates.get(i);
        WebDavClient.list(base, user, pass, (ok, entries, message) -> runOnUiThread(() -> {
            if (ok) {
                store.setNcBase(base);
                tvResolved.setText("✔ Connecté — URL WebDAV : " + base);
                showResult(true, "Connexion Nextcloud OK !\n\nURL enregistrée :\n" + base
                        + "\n\n" + entries.size() + " élément(s) dans le dossier.");
            } else {
                // v5.4 : ne jamais abandonner sur « Failed to connect » :
                // l'adresse LAN échoue en 4G/5G et la suivante (distante) réussit.
                tryNext(candidates, i + 1, user, pass, message);
            }
        }));
    }

    /** Vrai si l'erreur signifie « impossible de joindre le serveur » (pas un 401/404). */
    private static boolean unreachable(String error) {
        if (error == null) return false;
        String e = error.toLowerCase();
        if (e.contains("http 4")) return false;
        return e.contains("unknownhost") || e.contains("connect") || e.contains("timeout")
                || e.contains("network") || e.contains("unreachable");
    }

    /** Transforme l'erreur technique en conseil compréhensible. */
    private String friendly(String error) {
        if (error == null) return "Connexion impossible.";
        String e = error.toLowerCase();
        if (e.contains("unknownhost") || e.contains("connect") || e.contains("timeout")
                || e.contains("network") || e.contains("unreachable")) {
            return "Connexion impossible : le téléphone n'arrive pas à joindre le serveur.\n\n"
                    + "• Utilise l'adresse distante (marche en Wi-Fi ET 4G/5G) :\n"
                    + "  " + WebDavClient.REMOTE_URL + "\n"
                    + "• Vérifie que le téléphone a une connexion Internet.\n\n"
                    + "Détail : " + error;
        }
        if (e.contains("401")) {
            return "Utilisateur ou mot de passe refusé.\n\n"
                    + "• Utilisateur : serveur-mned\n"
                    + "• Mot de passe : mot de passe d'application Nextcloud (pas celui du compte).\n\n"
                    + "Détail : " + error;
        }
        if (e.contains("404")) {
            return "Adresse introuvable.\n\n• Essaie : " + WebDavClient.REMOTE_URL + "\n\n"
                    + "Détail : " + error;
        }
        if (e.contains("423")) {
            return "Fichier verrouillé dans Nextcloud. Réessaie dans une minute.\n\nDétail : " + error;
        }
        return "Connexion impossible.\n\nDétail : " + error;
    }

    private void showResult(boolean ok, String message) {
        new AlertDialog.Builder(this)
                .setTitle(ok ? "Nextcloud connecté" : "Connexion Nextcloud")
                .setMessage(message)
                .setPositiveButton("OK", null)
                .show();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
