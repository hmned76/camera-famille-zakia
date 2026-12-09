package com.zakia.camera;

import android.os.Bundle;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;

/**
 * Écran Live (phase 1 : interface + intégration SDK en cours).
 * Le flux vidéo est rendu via le moteur natif du SDK (libvdp.so).
 * Boutons PTZ + zoom + enregistrement seront connectés au SDK (IlnkApiMgr.AvCtrl).
 */
public class LiveActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_live);
        String uid = getIntent().getStringExtra("uid");
        String name = getIntent().getStringExtra("name");
        TextView title = findViewById(R.id.tv_title);
        title.setText(name != null ? name : (uid != null ? uid : "Live"));
    }
}
