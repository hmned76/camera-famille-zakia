package com.zakia.camera;

import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;

import com.ilnk.bean.IlnkDevice;
import com.ilnk.bean.IntegerBean;
import com.ilnk.utils.IlnkUtils;

/**
 * Écran Live : affiche le flux vidéo de la caméra (H.264 via AvcDecoder + MyRender)
 * + boutons PTZ/zoom. PTZ réels envoyés via le SDK (à calibrer).
 */
public class LiveActivity extends AppCompatActivity implements ZakiaApp.SdkVideoListener {

    private static final String TAG = "LiveActivity";

    private String uid, name;
    private GLSurfaceView glView;
    private MyRender render;
    private com.ilnk.utils.AvcDecoder avcDec;
    private IlnkDevice device;
    private boolean videoStarted = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_live);
        uid = getIntent().getStringExtra("uid");
        name = getIntent().getStringExtra("name");
        TextView title = findViewById(R.id.tv_title);
        title.setText(name != null ? name : (uid != null ? uid : "Live"));

        glView = findViewById(R.id.gl_video);
        render = new MyRender(glView);
        glView.setRenderer(render);
        glView.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);

        TextView status = findViewById(R.id.tv_status);
        status.setText("Connexion à la caméra...");

        ZakiaApp.addVideoListener(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (uid == null) return;
        StatusBridge.recheck(uid, (u, online, code) -> runOnUiThread(() -> {
            TextView status = findViewById(R.id.tv_status);
            if (!online) {
                status.setText("Caméra hors ligne (code " + code + ")");
                return;
            }
            status.setText("Caméra en ligne — démarrage du flux...");
            startLive();
        }));
    }

    private void startLive() {
        if (videoStarted) return;
        videoStarted = true;
        int session = StatusBridge.sessionFor(uid);
        if (device == null) {
            device = IlnkUtils.buildDevice(uid, uid, "");
            if (device == null) {
                device = new IlnkDevice();
                device.setDevId(uid);
                device.setDevName(uid);
                device.setUser(com.ilnk.constants.IlnkConstant.DEFAULT_DEV_USR);
                device.setPwd(com.ilnk.constants.IlnkConstant.DEFAULT_DEV_PWD);
            }
            device.setAutoConn(5);
            StatusBridge.fillNetwork(device, uid);
        }
        device.setSit(session);

        try {
            IntegerBean ib = new IntegerBean();
            ib.setValue(1);
            com.ilnk.IlnkApiMgr.SynCmdSend(uid, session, 1, 0, ib);
            Log.d(TAG, "cmdVideoCtrl(1) envoyé, session=" + session);
        } catch (Throwable t) {
            Log.e(TAG, "cmdVideoCtrl failed", t);
        }
    }

    private void startHwDec(String devId, int session) {
        try {
            if (com.ilnk.utils.IlnkUtils.IsSupportAvcCodec()) {
                avcDec = new com.ilnk.utils.AvcDecoder(devId, 0, 0, 0);
                avcDec.setCallback(new com.ilnk.utils.AvcDecoder.ICallBack() {
                    @Override
                    public void onDecFrame(String s, int sit, int stream, byte[] yuv, int w, int h) {
                    }
                    @Override
                    public void onDecFrame(String s, int sit, int stream, byte[] yuv, int w, int h, int srcSize, int srcPts) {
                        if (yuv != null && w > 0 && h > 0) {
                            render.setYuv(yuv, w, h);
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Log.e(TAG, "startHwDec failed", t);
        }
    }

    @Override
    public void onH264(String devId, int sit, byte[] buf, int len, int frameType, int param) {
        if (devId == null || !devId.equalsIgnoreCase(uid)) return;
        if (avcDec == null) startHwDec(devId, sit);
        if (avcDec != null && buf != null && len > 0) {
            byte[] copy = new byte[len];
            System.arraycopy(buf, 0, copy, 0, len);
            avcDec.putData(copy, frameType, len, param);
        }
    }

    @Override
    public void onMjpg(String devId, int sit, byte[] jpg, int len) {
        // MJPEG non implémenté (affichage direct) — à venir
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            if (device != null) {
                IntegerBean ib = new IntegerBean();
                ib.setValue(0);
                com.ilnk.IlnkApiMgr.SynCmdSend(uid, device.getSit(), 1, 0, ib);
            }
        } catch (Throwable ignored) { }
        videoStarted = false;
        try { com.ilnk.IlnkApiMgr.DevDisconnect(uid); } catch (Throwable ignored) { }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ZakiaApp.removeVideoListener(this);
        avcDec = null;
    }
}
