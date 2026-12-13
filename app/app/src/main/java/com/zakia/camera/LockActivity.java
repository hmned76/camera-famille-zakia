package com.zakia.camera;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;

/**
 * Verrou de l'application : le code famille (défini par le propriétaire)
 * est exigé à chaque ouverture de l'app (et après 2 min en arrière-plan).
 */
public class LockActivity extends AppCompatActivity {

    /** Le code famille — changez-le ici si besoin. */
    public static final String CODE_FAMILLE = "zakia2026";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_lock);

        EditText etCode = findViewById(R.id.et_code);
        TextView tvError = findViewById(R.id.tv_lock_error);
        TextView tvVersion = findViewById(R.id.tv_lock_version);
        if (tvVersion != null) tvVersion.setText("Version " + ZakiaApp.appVersion());

        findViewById(R.id.btn_unlock).setOnClickListener(v -> {
            String code = etCode.getText().toString().trim();
            if (code.equals(CODE_FAMILLE)) {
                SharedPreferences p = getSharedPreferences("zakia_cameras", MODE_PRIVATE);
                p.edit().putBoolean("app_lock_passed", true).apply();
                AppLock.markUnlocked();
                startActivity(new android.content.Intent(this, MainActivity.class));
                finish();
            } else {
                tvError.setText("Code incorrect — réessayez.");
                Toast.makeText(this, "Code incorrect", Toast.LENGTH_SHORT).show();
            }
        });
    }
}
