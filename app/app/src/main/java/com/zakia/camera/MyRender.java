package com.zakia.camera;

import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * Rendu OpenGL de la vidéo YUV420P décodée de la caméra (mécanique YSxLite :
 * AvcDecoder → YUV → MyRender.writeSample → GLSurfaceView).
 */
public class MyRender implements GLSurfaceView.Renderer {

    private static final String TAG = "MyRender";

    private final GLSurfaceView glView;
    private byte[] yuvData = null;
    private int width = 0, height = 0;
    private volatile boolean newData = false;

    private int programHandle = 0;
    private final int[] texture = new int[3];
    private ByteBuffer yBuf, uBuf, vBuf;
    private FloatBuffer coordBuffer;

    private static final String VERTEX_SHADER =
            "uniform mat4 uMVPMatrix;\n" +
            "attribute vec4 vPosition;\n" +
            "attribute vec2 aTexCoord;\n" +
            "varying vec2 vTexCoord;\n" +
            "void main() {\n" +
            "  vTexCoord = aTexCoord;\n" +
            "  gl_Position = vPosition;\n" +
            "}\n";

    private static final String FRAGMENT_SHADER =
            "uniform sampler2D Ytex;\n" +
            "uniform sampler2D Utex;\n" +
            "uniform sampler2D Vtex;\n" +
            "precision mediump float;\n" +
            "varying vec2 vTexCoord;\n" +
            "void main() {\n" +
            "  float y = texture2D(Ytex, vTexCoord).r;\n" +
            "  float u = texture2D(Utex, vTexCoord).r;\n" +
            "  float v = texture2D(Vtex, vTexCoord).r;\n" +
            "  gl_FragColor = vec4(y + 1.4022 * v - 0.7011,\n" +
            "                      y - 0.3456 * u - 0.7145 * v + 0.53005,\n" +
            "                      y + 1.771 * u - 0.8855, 1.0);\n" +
            "}\n";

    public MyRender(GLSurfaceView view) {
        this.glView = view;
        view.setEGLContextClientVersion(2);
    }

    /** Appelé par l'activité à chaque frame YUV décodée (w*height*3/2 octets).
     *  Une trame tronquée ou de taille incohérente ne doit JAMAIS faire planter l'app. */
    public void writeSample(byte[] yuv, int w, int h) {
        try {
            if (yuv == null || w <= 0 || h <= 0) return;
            long needLong = (long) w * h * 3 / 2;
            if (needLong <= 0 || needLong > Integer.MAX_VALUE || yuv.length < needLong) {
                Log.w(TAG, "Trame YUV ignorée : " + yuv.length + " octets pour " + w + "x" + h);
                return;
            }
            int need = (int) needLong;
            byte[] copy = new byte[need];
            System.arraycopy(yuv, 0, copy, 0, need);
            this.yuvData = copy;
            this.width = w;
            this.height = h;
            this.newData = true;
            if (glView != null) glView.requestRender();
        } catch (Throwable t) {
            Log.w(TAG, "writeSample ignoré", t);
        }
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        int vs = compile(VERTEX_SHADER, GLES20.GL_VERTEX_SHADER);
        int fs = compile(FRAGMENT_SHADER, GLES20.GL_FRAGMENT_SHADER);
        programHandle = GLES20.glCreateProgram();
        GLES20.glAttachShader(programHandle, vs);
        GLES20.glAttachShader(programHandle, fs);
        GLES20.glLinkProgram(programHandle);
        GLES20.glGenTextures(3, texture, 0);

        // plein écran : 2 triangles
        float[] quad = {
                -1f, 1f,
                -1f, -1f,
                1f, 1f,
                1f, -1f
        };
        float[] tex = {
                0f, 0f,
                0f, 1f,
                1f, 0f,
                1f, 1f
        };
        coordBuffer = ByteBuffer.allocateDirect(tex.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        coordBuffer.put(tex).position(0);

        FloatBuffer pb = ByteBuffer.allocateDirect(quad.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        pb.put(quad).position(0);
        posBuffer = pb;
        GLES20.glClearColor(0f, 0f, 0f, 1f);
    }

    private FloatBuffer posBuffer;

    @Override
    public void onDrawFrame(GL10 gl) {
        try {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            if (programHandle == 0 || posBuffer == null || coordBuffer == null) return;
            if (yuvData == null || width <= 0 || height <= 0) return;
            long needLong = (long) width * height * 3 / 2;
            if (needLong <= 0 || needLong > Integer.MAX_VALUE || yuvData.length < needLong) return;
            if (newData) {
                newData = false;
                int ySize = width * height;
                int uvSize = ySize / 4;
                yBuf = ByteBuffer.wrap(yuvData, 0, ySize);
                uBuf = ByteBuffer.wrap(yuvData, ySize, uvSize);
                vBuf = ByteBuffer.wrap(yuvData, ySize + uvSize, uvSize);
                upload(0, yBuf, width, height);
                upload(1, uBuf, width / 2, height / 2);
                upload(2, vBuf, width / 2, height / 2);
            }
            GLES20.glUseProgram(programHandle);
            int posSlot = GLES20.glGetAttribLocation(programHandle, "vPosition");
            int texSlot = GLES20.glGetAttribLocation(programHandle, "aTexCoord");
            posBuffer.position(0);
            GLES20.glVertexAttribPointer(posSlot, 2, GLES20.GL_FLOAT, false, 0, posBuffer);
            GLES20.glEnableVertexAttribArray(posSlot);
            coordBuffer.position(0);
            GLES20.glVertexAttribPointer(texSlot, 2, GLES20.GL_FLOAT, false, 0, coordBuffer);
            GLES20.glEnableVertexAttribArray(texSlot);

            for (int i = 0; i < 3; i++) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + i);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture[i]);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(programHandle,
                        new String[]{"Ytex", "Utex", "Vtex"}[i]), i);
            }
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(posSlot);
            GLES20.glDisableVertexAttribArray(texSlot);
        } catch (Throwable t) {
            Log.w(TAG, "Rendu vidéo ignoré (trame invalide)", t);
        }
    }

    private void upload(int index, ByteBuffer data, int w, int h) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture[index]);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, w, h,
                0, GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, data);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        GLES20.glViewport(0, 0, width, height);
    }

    private int compile(String src, int type) {
        int sh = GLES20.glCreateShader(type);
        GLES20.glShaderSource(sh, src);
        GLES20.glCompileShader(sh);
        return sh;
    }
}
