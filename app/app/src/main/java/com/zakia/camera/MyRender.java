package com.zakia.camera;

import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** Rendu YUV (I420/NV12) vers OpenGL — porté de YSxLite (com.ysxlite.cam.utils.MyRender). */
public class MyRender implements GLSurfaceView.Renderer {
    private static final String TAG = "MyRender";

    boolean bNeedSleep = true;
    int mHeight = 0;
    ByteBuffer mUByteBuffer = null;
    ByteBuffer mVByteBuffer = null;
    int mWidth = 0;
    ByteBuffer mYByteBuffer = null;
    FloatBuffer positionBuffer = null;
    final float[] positionBufferData;
    int positionSlot = 0;
    int programHandle = 0;
    int texRangeSlot = 0;
    FloatBuffer textCoodBuffer = null;
    final float[] textCoodBufferData;
    int[] texture = new int[3];
    int[] textureSlot = new int[3];
    int vertexShader = 0;
    byte[] yuvData = null;
    int yuvFragmentShader = 0;

    public MyRender(GLSurfaceView gLSurfaceView) {
        this.textCoodBufferData = new float[]{0f,0f, 0f,1f, 1f,0f, 1f,1f};
        this.positionBufferData = new float[]{-1f,1f, -1f,-1f, 1f,1f, 1f,-1f};
        gLSurfaceView.setEGLContextClientVersion(2);
    }

    public static int compileShader(String src, int type) {
        int shader = GLES20.glCreateShader(type);
        if (shader != 0) {
            GLES20.glShaderSource(shader, src);
            GLES20.glCompileShader(shader);
            int[] compiled = new int[1];
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0);
            if (compiled[0] == 0) {
                Log.e(TAG, "compile shader err: " + GLES20.glGetShaderInfoLog(shader));
                GLES20.glDeleteShader(shader);
                return 0;
            }
        }
        return shader;
    }

    public long createShaders() {
        String vert = "attribute vec4 aPosition;\nattribute vec2 aTexCoord;\nvarying vec2 vTexCoord;\nvoid main(){gl_Position=aPosition;vTexCoord=aTexCoord;}\n";
        String frag = "precision mediump float;\nvarying vec2 vTexCoord;\nuniform sampler2D Ytex;\nuniform sampler2D Utex;\nuniform sampler2D Vtex;\nvoid main(){\nfloat y=texture2D(Ytex,vTexCoord).r;\nfloat u=texture2D(Utex,vTexCoord).r-0.5;\nfloat v=texture2D(Vtex,vTexCoord).r-0.5;\nfloat r=y+1.402*v;\nfloat g=y-0.344*u-0.714*v;\nfloat b=y+1.772*u;\ngl_FragColor=vec4(r,g,b,1.0);\n}\n";
        this.vertexShader = compileShader(vert, GLES20.GL_VERTEX_SHADER);
        this.yuvFragmentShader = compileShader(frag, GLES20.GL_FRAGMENT_SHADER);
        this.programHandle = GLES20.glCreateProgram();
        GLES20.glAttachShader(this.programHandle, this.vertexShader);
        GLES20.glAttachShader(this.programHandle, this.yuvFragmentShader);
        GLES20.glLinkProgram(this.programHandle);
        this.positionSlot = GLES20.glGetAttribLocation(this.programHandle, "aPosition");
        this.texRangeSlot = GLES20.glGetAttribLocation(this.programHandle, "aTexCoord");
        this.textureSlot[0] = GLES20.glGetUniformLocation(this.programHandle, "Ytex");
        this.textureSlot[1] = GLES20.glGetUniformLocation(this.programHandle, "Utex");
        this.textureSlot[2] = GLES20.glGetUniformLocation(this.programHandle, "Vtex");
        this.texture[0] = createTexture();
        this.texture[1] = createTexture();
        this.texture[2] = createTexture();
        this.positionBuffer = ByteBuffer.allocateDirect(this.positionBufferData.length*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        this.positionBuffer.put(this.positionBufferData).position(0);
        this.textCoodBuffer = ByteBuffer.allocateDirect(this.textCoodBufferData.length*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        this.textCoodBuffer.put(this.textCoodBufferData).position(0);
        return this.programHandle;
    }

    private int createTexture() {
        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return t[0];
    }

    public void onSurfaceCreated(GL10 gl, EGLConfig config) { createShaders(); }
    public void onSurfaceChanged(GL10 gl, int width, int height) { GLES20.glViewport(0,0,width,height); this.mWidth=width; this.mHeight=height; }

    public void onDrawFrame(GL10 gl) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        if (this.yuvData == null || this.mYByteBuffer == null) return;
        GLES20.glUseProgram(this.programHandle);
        GLES20.glEnableVertexAttribArray(this.positionSlot);
        GLES20.glVertexAttribPointer(this.positionSlot, 2, GLES20.GL_FLOAT, false, 0, this.positionBuffer);
        GLES20.glEnableVertexAttribArray(this.texRangeSlot);
        GLES20.glVertexAttribPointer(this.texRangeSlot, 2, GLES20.GL_FLOAT, false, 0, this.textCoodBuffer);

        uploadTex(this.texture[0], this.mYByteBuffer, this.mWidth, this.mHeight);
        uploadTex(this.texture[1], this.mUByteBuffer, this.mWidth/2, this.mHeight/2);
        uploadTex(this.texture[2], this.mVByteBuffer, this.mWidth/2, this.mHeight/2);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, this.texture[0]);
        GLES20.glUniform1i(this.textureSlot[0], 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, this.texture[1]);
        GLES20.glUniform1i(this.textureSlot[1], 1);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, this.texture[2]);
        GLES20.glUniform1i(this.textureSlot[2], 2);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    private void uploadTex(int tex, ByteBuffer buf, int w, int h) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        buf.position(0);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, w, h, 0, GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, buf);
    }

    public void setYuv(byte[] data, int w, int h) {
        if (w <= 0 || h <= 0) return;
        if (this.mYByteBuffer == null || this.mYByteBuffer.capacity() != w*h) {
            this.mYByteBuffer = ByteBuffer.allocateDirect(w*h);
            this.mUByteBuffer = ByteBuffer.allocateDirect((w/2)*(h/2));
            this.mVByteBuffer = ByteBuffer.allocateDirect((w/2)*(h/2));
        }
        this.mWidth = w; this.mHeight = h;
        System.arraycopy(data, 0, this.mYByteBuffer.array(), 0, w*h);
        System.arraycopy(data, w*h, this.mUByteBuffer.array(), 0, (w/2)*(h/2));
        System.arraycopy(data, w*h+(w/2)*(h/2), this.mVByteBuffer.array(), 0, (w/2)*(h/2));
        this.yuvData = data;
    }
}
