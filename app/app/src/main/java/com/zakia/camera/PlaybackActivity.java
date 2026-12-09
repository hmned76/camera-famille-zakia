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
import java.util.List;

/** Lecture des anciens enregistrements (détections de mouvement) d'une caméra. */
public class PlaybackActivity extends AppCompatActivity {

    private String uid, name;
    private RecAdapter adapter;
    private CameraStore store;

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

    private void load() {
        TextView status = findViewById(R.id.tv_status);
        status.setText("Chargement depuis Nextcloud...");
        // Dossier nommé comme la caméra (ex: Camera/Caméra 1/)
        String folder = PlaybackActivity.safeFolderName(name != null && !name.isEmpty() ? name : uid);
        String base = store.ncBase();
        if (base == null || base.isEmpty()) base = WebDavClient.buildBase(store.ncUrl(), store.ncUser());
        String url = base + folder + "/";
        WebDavClient.list(url, store.ncUser(), store.ncPass(), (ok, entries, message) -> runOnUiThread(() -> {
            adapter.items.clear();
            adapter.items.addAll(entries);
            adapter.notifyDataSetChanged();
            if (ok) {
                status.setText(entries.isEmpty()
                        ? "Aucun enregistrement dans le dossier « " + folder + " »."
                        : entries.size() + " enregistrement(s) — dossier « " + folder + " »");
            } else {
                status.setText("Dossier « " + folder + " » introuvable ou erreur : " + message);
            }
        }));
    }

    /** Nom de dossier sûr pour Nextcloud (nom de la caméra). */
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
            h.name.setText(e.name);
            h.info.setText(e.size > 0 ? (e.size / 1024) + " Ko" : "");
            h.itemView.setOnClickListener(v -> open(e));
        }
        @Override public int getItemCount() { return items.size(); }
    }

    static class VH extends RecyclerView.ViewHolder {
        TextView name, info;
        VH(View v) { super(v); name = v.findViewById(R.id.tv_rec_name); info = v.findViewById(R.id.tv_rec_info); }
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
