package com.zakia.camera;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.ArrayList;
import java.util.List;

/**
 * Ajout de caméra par Wi-Fi : recherche des caméras présentes sur le réseau local
 * (même mécanisme que YSxLite : SDK DevSearch). Style YooSee : liste simple.
 */
public class AddScanActivity extends AppCompatActivity {

    private FoundAdapter adapter;
    private CameraStore store;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_add_scan);
        store = new CameraStore(this);

        adapter = new FoundAdapter(new ArrayList<>());
        RecyclerView rv = findViewById(R.id.rv_found);
        rv.setLayoutManager(new LinearLayoutManager(this));
        rv.setAdapter(adapter);

        findViewById(R.id.btn_search).setOnClickListener(v -> search());
        search();
    }

    private void search() {
        TextView status = findViewById(R.id.tv_status);
        status.setText("Recherche des caméras sur le Wi-Fi...");
        Button b = findViewById(R.id.btn_search);
        b.setEnabled(false);
        SdkBridge.searchLan(found -> runOnUiThread(() -> {
            b.setEnabled(true);
            adapter.items.clear();
            adapter.items.addAll(found);
            adapter.notifyDataSetChanged();
            status.setText(found.isEmpty()
                    ? "Aucune caméra trouvée. Vérifie que la caméra est allumée et sur le même Wi-Fi."
                    : found.size() + " caméra(s) trouvée(s) — touche pour ajouter");
        }));
    }

    class FoundAdapter extends RecyclerView.Adapter<VH> {
        final List<SdkBridge.Found> items;
        FoundAdapter(List<SdkBridge.Found> items) { this.items = items; }
        @NonNull @Override public VH onCreateViewHolder(@NonNull ViewGroup p, int vt) {
            return new VH(LayoutInflater.from(p.getContext()).inflate(R.layout.item_found_camera, p, false));
        }
        @Override public void onBindViewHolder(@NonNull VH h, int pos) {
            SdkBridge.Found f = items.get(pos);
            h.uid.setText(f.uid);
            h.ip.setText("IP : " + f.ip);
            h.itemView.setOnClickListener(v -> {
                store.add(f.uid, f.uid);
                Toast.makeText(AddScanActivity.this, "Caméra ajoutée : " + f.uid, Toast.LENGTH_SHORT).show();
            });
        }
        @Override public int getItemCount() { return items.size(); }
    }

    static class VH extends RecyclerView.ViewHolder {
        TextView uid, ip;
        VH(View v) { super(v); uid = v.findViewById(R.id.tv_uid); ip = v.findViewById(R.id.tv_ip); }
    }
}
