package com.zakia.camera;

import android.content.Intent;
import android.net.Uri;
import android.util.Log;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Clips de mouvement sur Nextcloud ou conservés localement sur le téléphone. */
public class PlaybackActivity extends AppCompatActivity {

    private String uid, name;
    private RecAdapter adapter;
    private CameraStore store;
    private String currentPath = "";
    private boolean localMode = false;
    private int loadGeneration = 0;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView motionState;
    private Button btnConvert;
    private volatile boolean converting = false;

    private final Runnable statusRefresh = new Runnable() {
        @Override public void run() {
            updateMotionStatus();
            ui.postDelayed(this, 1500);
        }
    };
    private final Runnable listRefresh = new Runnable() {
        @Override public void run() {
            load(); // nouveaux clips visibles dès la fin de leur envoi
            ui.postDelayed(this, 15000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_playback);
        store = new CameraStore(this);
        uid = getIntent().getStringExtra("uid");
        name = getIntent().getStringExtra("name");
        ((TextView) findViewById(R.id.tv_title)).setText("Enregistrements — " + (name != null ? name : uid));
        motionState = findViewById(R.id.tv_motion_state);

        adapter = new RecAdapter(new ArrayList<>());
        RecyclerView rv = findViewById(R.id.rv_recordings);
        rv.setLayoutManager(new LinearLayoutManager(this));
        rv.setAdapter(adapter);

        Button server = findViewById(R.id.btn_server_recordings);
        Button phone = findViewById(R.id.btn_phone_recordings);
        Button refresh = findViewById(R.id.btn_refresh_recordings);
        btnConvert = findViewById(R.id.btn_convert_avi);
        server.setOnClickListener(v -> { localMode = false; currentPath = ""; load(); });
        phone.setOnClickListener(v -> { localMode = true; currentPath = ""; load(); });
        refresh.setOnClickListener(v -> load());
        btnConvert.setOnClickListener(v -> askConvertAll());

        load();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.removeCallbacks(statusRefresh);
        ui.removeCallbacks(listRefresh);
        ui.post(statusRefresh);
        ui.postDelayed(listRefresh, 15000);
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(statusRefresh);
        ui.removeCallbacks(listRefresh);
        super.onPause();
    }

    /** Chemin WebDAV du dossier courant. */
    private String currentUrl() {
        return WebDavClient.effectiveBase(store) + currentPath;
    }

    private void load() {
        final int request = ++loadGeneration;
        TextView status = findViewById(R.id.tv_status);
        if (btnConvert != null) btnConvert.setVisibility(View.GONE);
        if (localMode) {
            loadLocal(status);
            return;
        }
        if (store.ncPass().isEmpty()) {
            adapter.items.clear();
            adapter.notifyDataSetChanged();
            status.setText("Identifiants Nextcloud absents sur ce téléphone. Configure-les dans Réglages ⚙. "
                    + "Les clips déjà présents sur le téléphone sont dans l’onglet « Téléphone ».");
            return;
        }

        status.setText(currentPath.isEmpty()
                ? "Chargement des enregistrements Nextcloud…"
                : "Ouverture de « " + currentPath + " »…");
        String url = currentUrl();
        WebDavClient.list(url, store.ncUser(), store.ncPass(), (ok, entries, message) -> runOnUiThread(() -> {
            if (request != loadGeneration || localMode) return;
            if (!ok) {
                status.setText("Erreur Nextcloud : " + message
                        + "\n\nVérifie les réglages (engrenage ⚙ de l'accueil) :"
                        + "\n- connexion Internet (Wi-Fi ou 4G/5G)"
                        + "\n- utilisateur + mot de passe d'application");
                return;
            }

            List<WebDavClient.Entry> dirs = new ArrayList<>();
            List<WebDavClient.Entry> files = new ArrayList<>();
            String currentNormalized = normalizedPath(url);
            for (WebDavClient.Entry e : entries) {
                if (currentNormalized.equals(normalizedPath(e.href))) continue;
                (e.isDirectory ? dirs : files).add(e);
            }
            Collections.sort(dirs, (a, b) -> b.name.compareTo(a.name));
            Collections.sort(files, (a, b) -> b.name.compareTo(a.name));
            List<WebDavClient.Entry> items = new ArrayList<>();
            items.addAll(dirs);
            items.addAll(files);
            showItems(items);
            status.setText(items.isEmpty()
                    ? "Aucun enregistrement dans « " + (currentPath.isEmpty() ? "Camera" : currentPath) + " »."
                    : (currentPath.isEmpty() ? "Dossiers et clips Nextcloud : " : "Contenu de « " + currentPath + " » : ")
                            + items.size() + " élément(s)");
        }));
    }

    private void loadLocal(TextView status) {
        File dir = new File(getExternalFilesDir(""), "clips");
        File[] files = dir.listFiles((d, filename) -> {
            String low = filename.toLowerCase(Locale.ROOT);
            return (low.endsWith(".avi") || low.endsWith(".mp4")) && filename.startsWith(localPrefix());
        });
        List<WebDavClient.Entry> items = new ArrayList<>();
        long totalBytes = 0;
        int aviCount = 0;
        if (files != null) {
            for (File file : files) {
                WebDavClient.Entry e = new WebDavClient.Entry();
                e.name = file.getName();
                e.size = file.length();
                e.lastModified = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                        .format(new Date(file.lastModified()));
                e.localFile = file;
                items.add(e);
                totalBytes += file.length();
                if (e.name.toLowerCase(Locale.ROOT).endsWith(".avi")) aviCount++;
            }
        }
        Collections.sort(items, (a, b) -> Long.compare(b.localFile.lastModified(), a.localFile.lastModified()));
        showItems(items);
        btnConvert.setVisibility(aviCount > 0 ? View.VISIBLE : View.GONE);
        status.setText(items.isEmpty()
                ? "Aucun clip local pour cette caméra."
                : items.size() + " clip(s) sur ce téléphone — " + (totalBytes / 1024 / 1024) + " Mo. "
                    + (aviCount > 0 ? "\n" + aviCount + " ancien(s) AVI MJPEG : touche un clip pour le convertir en MP4, "
                            + "ou utilise le bouton ci-dessus." : "\nMP4 H.264 : lisibles directement par le téléphone."));
    }

    private String localPrefix() {
        String safe = (name == null ? "" : name).replaceAll("[^A-Za-z0-9]", "");
        return "clip_" + safe + "_";
    }

    private void showItems(List<WebDavClient.Entry> items) {
        adapter.items.clear();
        adapter.items.addAll(items);
        adapter.notifyDataSetChanged();
    }

    private static String normalizedPath(String url) {
        try {
            String path = Uri.parse(url).getPath();
            if (path == null) return "";
            return Uri.decode(path).replaceAll("/+$", "");
        } catch (Throwable ignored) { return url; }
    }

    private void updateMotionStatus() {
        if (motionState == null || store == null) return;
        if (!store.motionEnabled()) {
            motionState.setText("⏸ Enregistrement de mouvement désactivé dans Réglages.");
            return;
        }
        if (!MotionRecorderService.isRunning()) {
            motionState.setText("⚠ Service de surveillance arrêté. Reviens à l’accueil de l’APK pour le relancer.");
            return;
        }
        if (MotionRecorderService.isRecording(name)) {
            motionState.setText("🔴 ENREGISTREMENT MOUVEMENT EN COURS — " + name);
            return;
        }
        if (MotionRecorderService.isUploading(name)) {
            motionState.setText("📤 Clip capturé — envoi vers Nextcloud…");
            return;
        }
        long age = MotionRecorderService.frameAgeMs(name);
        if (age == Long.MAX_VALUE || age > 30000) {
            motionState.setText("⚠ Aucun flux vidéo récent pour « " + name
                    + " » : la détection et l’enregistrement ne peuvent pas fonctionner tant que la caméra reste rouge.");
            return;
        }
        String note = store.ncPass().isEmpty() ? " — Nextcloud non configuré, les clips restent sur le téléphone." : "";
        motionState.setText("🟢 Surveillance active pour « " + name + " » — aucun mouvement détecté." + note);
    }

    /** Nom de dossier sûr pour Nextcloud. */
    public static String safeFolderName(String s) {
        if (s == null || s.trim().isEmpty()) return "Camera";
        return s.trim().replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    class RecAdapter extends RecyclerView.Adapter<VH> {
        final List<WebDavClient.Entry> items;
        RecAdapter(List<WebDavClient.Entry> items) { this.items = items; }
        @NonNull @Override public VH onCreateViewHolder(@NonNull ViewGroup p, int vt) {
            return new VH(LayoutInflater.from(p.getContext()).inflate(R.layout.item_recording, p, false));
        }
        @Override public void onBindViewHolder(@NonNull VH h, int pos) {
            WebDavClient.Entry e = items.get(pos);
            boolean directory = e.isDirectory;
            h.name.setText((directory ? "📁 " : e.localFile != null ? "📱 " : "📄 ") + e.name);
            String details = directory ? "Dossier" : (e.size / 1024 / 1024) + " Mo";
            if (!directory && e.lastModified != null) details += " — " + e.lastModified;
            h.info.setText(details);
            h.delete.setVisibility(directory ? View.GONE : View.VISIBLE);
            h.itemView.setOnClickListener(v -> {
                if (!directory) open(e);
                else {
                    currentPath = (currentPath.isEmpty() ? "" : currentPath + "/") + e.name + "/";
                    localMode = false;
                    load();
                }
            });
            h.delete.setOnClickListener(v -> confirmDelete(e));
        }
        @Override public int getItemCount() { return items.size(); }
    }

    static class VH extends RecyclerView.ViewHolder {
        TextView name, info;
        ImageButton delete;
        VH(View v) {
            super(v);
            name = v.findViewById(R.id.tv_rec_name);
            info = v.findViewById(R.id.tv_rec_info);
            delete = v.findViewById(R.id.btn_delete_recording);
        }
    }

    private void confirmDelete(WebDavClient.Entry e) {
        boolean local = e.localFile != null;
        String message = local
                ? "Supprimer cette copie du téléphone ? Une copie déjà envoyée sur Nextcloud ne sera pas supprimée."
                : "Supprimer définitivement ce clip de Nextcloud ?";
        new AlertDialog.Builder(this)
                .setTitle("Supprimer le clip ?")
                .setMessage(message + "\n\n" + e.name)
                .setPositiveButton("Supprimer", (dialog, which) -> {
                    if (local) {
                        boolean deleted = e.localFile.delete();
                        Toast.makeText(this, deleted ? "Clip supprimé du téléphone" : "Suppression impossible",
                                Toast.LENGTH_LONG).show();
                        if (deleted) load();
                    } else {
                        Toast.makeText(this, "Suppression du clip Nextcloud…", Toast.LENGTH_SHORT).show();
                        WebDavClient.delete(e.href, store.ncUser(), store.ncPass(), (ok, msg) -> runOnUiThread(() -> {
                            Toast.makeText(this, ok ? "Clip supprimé de Nextcloud" : "Échec suppression : " + msg,
                                    Toast.LENGTH_LONG).show();
                            if (ok) load();
                        }));
                    }
                })
                .setNegativeButton("Annuler", null)
                .show();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(statusRefresh);
        ui.removeCallbacks(listRefresh);
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (!localMode && !currentPath.isEmpty()) {
            int slash = currentPath.lastIndexOf('/', currentPath.length() - 2);
            currentPath = slash >= 0 ? currentPath.substring(0, slash + 1) : "";
            load();
            return;
        }
        if (localMode) {
            localMode = false;
            currentPath = "";
            load();
            return;
        }
        super.onBackPressed();
    }

    private void open(WebDavClient.Entry e) {
        if (e.localFile != null) {
            if (isAvi(e.name)) askConvertOrOpen(e.localFile, e.name, dateFromHref(null));
            else openFile(e.localFile);
            return;
        }
        File dir = new File(getCacheDir(), "clips");
        if (!dir.exists()) dir.mkdirs();
        File dest = new File(dir, e.name);
        Toast.makeText(this, "Téléchargement du clip…", Toast.LENGTH_SHORT).show();
        WebDavClient.download(e.href, store.ncUser(), store.ncPass(), dest, (ok, message) -> runOnUiThread(() -> {
            if (!ok) { Toast.makeText(this, "Échec : " + message, Toast.LENGTH_LONG).show(); return; }
            if (isAvi(dest.getName())) askConvertOrOpen(dest, e.name, dateFromHref(e.href));
            else openFile(dest);
        }));
    }

    private static boolean isAvi(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).endsWith(".avi");
    }

    private static File mp4For(File avi) {
        String n = avi.getName();
        return new File(avi.getParentFile(), n.substring(0, n.length() - 4) + ".mp4");
    }

    /** Conversion AVI MJPEG → MP4 H.264, sans toucher au fichier d'origine. */
    private static boolean convertAviToMp4(File avi, File mp4) {
        File tmp = new File(mp4.getParentFile(), mp4.getName() + ".part");
        CrashReporter.mark("Conv: début " + avi.getName() + " (" + (avi.length() / 1024) + " Ko)");
        try (MjpegAviReader reader = new MjpegAviReader(avi)) {
            Mp4Writer.write(tmp, reader::nextJpeg, 640, 480, MotionRecorderService.FPS);
            if (mp4.exists() || !tmp.renameTo(mp4)) {
                tmp.delete();
                return true; // déjà converti
            }
            CrashReporter.mark("Conv: OK " + mp4.getName() + " (" + (mp4.length() / 1024) + " Ko)");
            return true;
        } catch (Throwable t) {
            Log.w("PlaybackActivity", "Conversion MP4 impossible : " + avi.getName(), t);
            CrashReporter.mark("Conv: ECHEC " + avi.getName() + " : " + t);
            tmp.delete();
            return false;
        }
    }

    /** Date du dossier Nextcloud (ex: .../2026-12-21/clip.avi), sinon date du fichier. */
    private static String dateFromHref(String href) {
        if (href != null) {
            Matcher m = Pattern.compile("/(\\d{4}-\\d{2}-\\d{2})/").matcher(href);
            if (m.find()) return m.group(1);
        }
        return null;
    }

    private static String dateOf(File avi, String dateHint) {
        if (dateHint != null) return dateHint;
        return new SimpleDateFormat("yyyy-MM-dd", Locale.FRANCE).format(new Date(avi.lastModified()));
    }

    /** Envoie le MP4 converti vers Nextcloud (Wi-Fi ou 4G/5G) ; bloque jusqu'au résultat. */
    private boolean uploadConverted(File mp4, String date) {
        if (store.ncPass().isEmpty()) return false;
        String remote = safeFolderName(name) + "/" + date + "/" + mp4.getName();
        final boolean[] result = new boolean[1];
        final CountDownLatch latch = new CountDownLatch(1);
        CrashReporter.mark("Conv: envoi " + remote);
        WebDavClient.uploadWithFallback(store, mp4, remote, (ok, msg) -> {
            result[0] = ok;
            CrashReporter.mark("Conv: upload " + (ok ? "OK " : "ECHEC ") + remote + " : " + msg);
            if (!ok) Log.w("PlaybackActivity", "Envoi MP4 échoué " + remote + " : " + msg);
            latch.countDown();
        });
        try { latch.await(180, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        return result[0];
    }

    private static final class Converted {
        final File avi, mp4;
        final boolean uploaded;
        Converted(File avi, File mp4, boolean uploaded) {
            this.avi = avi; this.mp4 = mp4; this.uploaded = uploaded;
        }
    }

    private void askConvertOrOpen(File avi, String displayName, String dateHint) {
        File mp4 = mp4For(avi);
        if (mp4.exists() && mp4.length() > 1000) {
            uploadIfNeeded(mp4, dateOf(avi, dateHint));
            openFile(mp4);
            return;
        }
        String note = store.ncPass().isEmpty()
                ? "\n\nNextcloud n’est pas configuré sur ce téléphone (Réglages ⚙ → Tester) : le MP4 restera local."
                : "\n\nLe MP4 sera aussi envoyé automatiquement sur Nextcloud.";
        new AlertDialog.Builder(this)
                .setTitle("Clip AVI (MJPEG)")
                .setMessage("Les téléphones Android ne lisent généralement pas ce format AVI. "
                        + "Le convertir en MP4 (H.264) pour le regarder ?" + note + "\n\n" + displayName)
                .setPositiveButton("Convertir en MP4", (d, w) -> convertOne(avi, dateHint))
                .setNeutralButton("Ouvrir tel quel", (d, w) -> openFile(avi))
                .setNegativeButton("Annuler", null)
                .show();
    }

    private void uploadIfNeeded(File mp4, String date) {
        if (store.ncPass().isEmpty()) return;
        new Thread(() -> {
            boolean ok = uploadConverted(mp4, date);
            runOnUiThread(() -> Toast.makeText(this,
                    ok ? "MP4 envoyé sur Nextcloud" : "Envoi Nextcloud impossible — le MP4 reste sur le téléphone",
                    Toast.LENGTH_LONG).show());
        }, "zakia-mp4-upload").start();
    }

    private void convertOne(File avi, String dateHint) {
        if (converting) { Toast.makeText(this, "Une conversion est déjà en cours", Toast.LENGTH_SHORT).show(); return; }
        converting = true;
        final File mp4 = mp4For(avi);
        final boolean hasNc = !store.ncPass().isEmpty();
        Toast.makeText(this, hasNc ? "Conversion MP4 puis envoi sur Nextcloud…" : "Conversion en MP4…",
                Toast.LENGTH_LONG).show();
        new Thread(() -> {
            boolean ok = convertAviToMp4(avi, mp4);
            boolean uploaded = ok && hasNc && uploadConverted(mp4, dateOf(avi, dateHint));
            runOnUiThread(() -> {
                converting = false;
                if (!ok) {
                    Toast.makeText(this, "Conversion impossible — ouverture de l'AVI", Toast.LENGTH_LONG).show();
                    openFile(avi);
                    return;
                }
                if (hasNc && !uploaded) {
                    new AlertDialog.Builder(this)
                            .setTitle("MP4 prêt — envoi Nextcloud raté")
                            .setMessage("Le MP4 est lisible sur le téléphone, mais l’envoi au serveur a échoué. "
                                    + "L’AVI d’origine est conservé.\n\n" + avi.getName())
                            .setPositiveButton("Lire le MP4", (d, w) -> { load(); openFile(mp4); })
                            .setNeutralButton("Réessayer l’envoi", (d, w) -> uploadIfNeeded(mp4, dateOf(avi, dateHint)))
                            .setNegativeButton("Fermer", (d, w) -> load())
                            .show();
                    return;
                }
                new AlertDialog.Builder(this)
                        .setTitle("MP4 prêt" + (hasNc ? " et envoyé sur Nextcloud" : ""))
                        .setMessage("Lire le clip vidéo ? Tu peux aussi supprimer l'ancien AVI du téléphone "
                                + "pour libérer de la place.")
                        .setPositiveButton("Lire + supprimer l'AVI", (d, w) -> {
                            if (avi.delete()) load();
                            openFile(mp4);
                        })
                        .setNeutralButton("Lire (garder l'AVI)", (d, w) -> { load(); openFile(mp4); })
                        .setNegativeButton("Plus tard", (d, w) -> load())
                        .show();
            });
        }, "zakia-avi-convert").start();
    }

    private void askConvertAll() {
        if (converting) { Toast.makeText(this, "Une conversion est déjà en cours", Toast.LENGTH_SHORT).show(); return; }
        File dir = new File(getExternalFilesDir(""), "clips");
        File[] avis = dir.listFiles((d, fn) -> isAvi(fn) && fn.startsWith(localPrefix()));
        if (avis == null || avis.length == 0) { Toast.makeText(this, "Aucun AVI à convertir", Toast.LENGTH_SHORT).show(); return; }
        String note = store.ncPass().isEmpty()
                ? "\n\nNextcloud n’est pas configuré sur ce téléphone (Réglages ⚙ → Tester) : seuls les MP4 locaux seront créés."
                : "\n\nChaque MP4 converti sera envoyé sur Nextcloud (Wi-Fi ou 4G/5G).";
        new AlertDialog.Builder(this)
                .setTitle("Convertir " + avis.length + " clip(s) AVI ?")
                .setMessage("Ils seront convertis en MP4 H.264, lisibles par le téléphone et Nextcloud. "
                        + "La conversion et l’envoi peuvent prendre plusieurs minutes. "
                        + "Les AVI ne sont pas supprimés automatiquement." + note)
                .setPositiveButton("Convertir", (d, w) -> convertAll(avis))
                .setNegativeButton("Annuler", null)
                .show();
    }

    private void convertAll(File[] avis) {
        converting = true;
        btnConvert.setEnabled(false);
        TextView status = findViewById(R.id.tv_status);
        final boolean hasNc = !store.ncPass().isEmpty();
        final ArrayList<Converted> readyToDelete = new ArrayList<>();
        final ArrayList<File> notUploaded = new ArrayList<>();
        new Thread(() -> {
            int done = 0, sent = 0;
            for (File avi : avis) {
                File mp4 = mp4For(avi);
                boolean uploaded = false;
                if (mp4.exists() && mp4.length() > 1000) {
                    uploaded = !hasNc || uploadConverted(mp4, dateOf(avi, null));
                } else if (convertAviToMp4(avi, mp4)) {
                    uploaded = !hasNc || uploadConverted(mp4, dateOf(avi, null));
                }
                if (uploaded) { readyToDelete.add(new Converted(avi, mp4, true)); sent++; }
                else notUploaded.add(avi);
                done++;
                final int n = done, up = sent;
                runOnUiThread(() -> status.setText("Conversion" + (hasNc ? " + envoi Nextcloud" : "")
                        + " : " + n + " / " + avis.length + " — " + up + " sur le serveur. Ne ferme pas l'écran."));
            }
            runOnUiThread(() -> {
                converting = false;
                btnConvert.setEnabled(true);
                load();
                if (readyToDelete.isEmpty()) {
                    Toast.makeText(this, "Aucun MP4 prêt à supprimer : vérifie la connexion Nextcloud",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                String msg = readyToDelete.size() + " clip(s) MP4 prêt(s)"
                        + (hasNc ? " et envoyé(s) sur Nextcloud" : " sur le téléphone")
                        + ".\nSupprimer les anciens AVI correspondants pour libérer de la place ?";
                if (!notUploaded.isEmpty()) {
                    msg += "\n\n" + notUploaded.size() + " clip(s) non envoyé(s) : leur AVI est conservé.";
                }
                new AlertDialog.Builder(this)
                        .setTitle("Conversion terminée")
                        .setMessage(msg)
                        .setPositiveButton("Supprimer les AVI convertis", (d, w) -> {
                            int deleted = 0;
                            for (Converted c : readyToDelete) if (c.avi.delete()) deleted++;
                            Toast.makeText(this, deleted + " AVI supprimé(s)", Toast.LENGTH_LONG).show();
                            load();
                        })
                        .setNegativeButton("Garder les AVI", null)
                        .show();
            });
        }, "zakia-avi-batch").start();
    }

    private void openFile(File file) {
        try {
            CrashReporter.mark("Lecture clip " + file.getName() + " (" + (file.length() / 1024) + " Ko)");
            startActivity(new Intent(this, VideoPlayerActivity.class)
                    .putExtra("path", file.getAbsolutePath()));
        } catch (Exception ex) {
            Toast.makeText(this, "Lecture impossible : " + ex.getMessage(), Toast.LENGTH_LONG).show();
        }
    }
}
