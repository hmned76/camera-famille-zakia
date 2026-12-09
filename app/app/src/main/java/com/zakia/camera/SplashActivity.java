package com.zakia.camera;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import androidx.appcompat.app.AppCompatActivity;

/** Écran d'ouverture (style YooSee) : logo + nom de l'app, puis accueil. */
public class SplashActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_splash);
        SharedPreferences p = getSharedPreferences("zakia_cameras", MODE_PRIVATE);
        boolean unlocked = p.getBoolean("app_lock_passed", false);
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (unlocked) {
                startActivity(new Intent(this, MainActivity.class));
            } else {
                startActivity(new Intent(this, LockActivity.class));
            }
            finish();
        }, 1400);
    }
}
