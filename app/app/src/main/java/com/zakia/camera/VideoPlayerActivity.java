package com.zakia.camera;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;
import android.widget.MediaController;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import java.io.File;

/** Lecteur intégré : évite les écrans noirs des galeries qui ne gèrent pas
 *  les formats des clips (MP4 H.264 de l'app ou anciens AVI MJPEG). */
public class VideoPlayerActivity extends AppCompatActivity {

    private File file;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_video_player);
        String path = getIntent().getStringExtra("path");
        TextView status = findViewById(R.id.tv_video_status);
        Button other = findViewById(R.id.btn_other_player);
        if (path == null) {
            status.setText("Clip introuvable.");
            other.setEnabled(false);
            return;
        }
        file = new File(path);
        status.setText(file.getName() + " — " + (file.length() / 1024 / 1024) + " Mo");

        VideoView vv = findViewById(R.id.vv_clip);
        MediaController mc = new MediaController(this);
        mc.setAnchorView(vv);
        vv.setMediaController(mc);
        vv.setVideoPath(path);
        vv.setOnPreparedListener(mp -> {
            status.setText(file.getName() + " — lecture en cours");
            vv.start();
        });
        vv.setOnErrorListener((mp, what, extra) -> {
            String msg = "Impossible de décoder ce clip (erreur " + what + "/" + extra + ").";
            if (file.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".avi")) {
                msg += " Les anciens AVI MJPEG doivent être convertis en MP4.";
            }
            status.setText(msg);
            CrashReporter.mark("Lecture ECHEC " + file.getName() + " (" + what + "/" + extra + ")");
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
            return true;
        });

        other.setOnClickListener(v -> openExternal());
    }

    private void openExternal() {
        if (file == null || !file.exists()) return;
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", file);
            String mime = file.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".avi")
                    ? "video/x-msvideo" : "video/mp4";
            Intent intent = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, "Lire le clip avec…"));
        } catch (Exception e) {
            Toast.makeText(this, "Aucun autre lecteur : " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }
}
