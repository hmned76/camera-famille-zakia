package com.zakia.camera;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Lecture des enregistrements Nextcloud — navigation complète :
 * - racine Camera/ : tous les dossiers (Caméra 1, Caméra 2… peu importe le nom)
 * - clic sur un dossier : entre et liste son contenu (dates, fichiers)
 * - bouton retour du téléphone : remonte d'un niveau
 * - clic sur un fichier vidéo : téléchargé puis ouvert dans le lecteur
 */
public class PlaybackActivity extends AppCompatActivity {

    private String uid, name;
    private RecAdapter adapter;
    private CameraStore store;
    private String currentPath = ""; // chemin relatif sous Camera/

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_playback);
        store = new CameraStore(this);
        uid = getIntent().getStringExtra("uid");
        name = getIntent().getStringExtra("name");
        String title = "Enregistrements — " + (name != null ? name : uid);
        ((TextView) findViewById(R.id.tv_title)).setText(title);

        adapter = new RecAdapter(new ArrayList<>());
        RecyclerView rv = findViewById(R.id.rv_recordings);
        rv.setLayoutManager(new LinearLayoutManager(this));
        rv.setAdapter(adapter);

        load();
    }

    /** Chemin WebDAV du dossier courant. */
    private String currentUrl() {
        String base = store.ncBase();
        if (base == null || base.isEmpty()) base = WebDavClient.buildBase(store.ncUrl(), store.ncUser());
        return base + currentPath;
    }

    private void load() {
        TextView status = findViewById(R.id.tv_status);
        status.setText(currentPath.isEmpty()
                ? "Chargement des enregistrements depuis Nextcloud..."
                : "Ouverture de « " + currentPath + " »...");
        String url = currentUrl();
        WebDavClient.list(url, store.ncUser(), store.ncPass(), (ok, entries, message) -> runOnUiThread(() -> {
            if (!ok) {
                status.setText("Erreur Nextcloud : " + message
                        + "\n\nVérifie les réglages (engrenage ⚙ de l'accueil) :"
                        + "\n- Wi-Fi/VPN vers le serveur .199"
                        + "\n- utilisateur + mot de passe d'application");
                return;
            }
            // Trier : dossiers (dates) d'abord, puis fichiers
            List<WebDavClient.Entry> dirs = new ArrayList<>();
            List<WebDavClient.Entry> files = new ArrayList<>();
            // PROPFIND renvoie aussi le dossier courant : l'exclure
            String cur = safeFolderName(currentPath.isEmpty() ? "" : currentPath);
            for (WebDavClient.Entry e : entries) {
                if (currentPath.isEmpty() && e.href.endsWith("/Camera/")) continue;
                if (!currentPath.isEmpty() && e.href.endsWith("/" + currentPath)) continue;
                (e.size > 0 ? files : dirs).add(e);
            }
            Collections.sort(dirs, (a, b) -> b.name.compareTo(a.name)); // plus récent d'abord
            Collections.sort(files, (a, b) -> b.name.compareTo(a.name));

            List<WebDavClient.Entry> items = new ArrayList<>();
            items.addAll(dirs);
            items.addAll(files);

            adapter.items.clear();
            adapter.items.addAll(items);
            adapter.notifyDataSetChanged();
            status.setText(items.isEmpty()
                    ? "Aucun enregistrement." + (currentPath.isEmpty() ? "" : "\n(dossier « " + currentPath + " »)")
                    : (currentPath.isEmpty() ? "Caméras/dossiers trouvés : " : "Contenu de « " + currentPath + " » : ")
                            + items.size() + " élément(s)");
        }));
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
            h.name.setText((e.size > 0 ? "📄 " : "📁 ") + e.name);
            h.info.setText(e.size > 0 ? (e.size / 1024 / 1024) + " Mo" : "dossier");
            h.itemView.setOnClickListener(v -> {
                if (e.size > 0) open(e);
                else {
                    // entrer dans le dossier
                    currentPath = (currentPath.isEmpty() ? "" : currentPath + "/") + e.name;
                    load();
                }
            });
        }
        @Override public int getItemCount() { return items.size(); }
    }

    static class VH extends RecyclerView.ViewHolder {
        TextView name, info;
        VH(View v) { super(v); name = v.findViewById(R.id.tv_rec_name); info = v.findViewById(R.id.tv_rec_info); }
    }

    @Override
    public void onBackPressed() {
        if (!currentPath.isEmpty()) {
            int slash = currentPath.lastIndexOf('/');
            currentPath = slash >= 0 ? currentPath.substring(0, slash) : "";
            load();
            return;
        }
        super.onBackPressed();
    }

    private void open(WebDavClient.Entry e) {
        File dir = new File(getCacheDir(), "clips");
        if (!dir.exists()) dir.mkdirs();
        File dest = new File(dir, e.name);
        Toast.makeText(this, "Téléchargement...", Toast.LENGTH_SHORT).show();
        WebDavClient.download(e.href, store.ncUser(), store.ncPass(), dest, (ok, message) -> runOnUiThread(() -> {
            if (!ok) { Toast.makeText(this, "Échec : " + message, Toast.LENGTH_LONG).show(); return; }
            try {
                Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", dest);
                Intent i = new Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, "video/*")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(i);
            } catch (Exception ex) {
                Toast.makeText(this, "Aucun lecteur vidéo : " + ex.getMessage(), Toast.LENGTH_LONG).show();
            }
        }));
    }
}
