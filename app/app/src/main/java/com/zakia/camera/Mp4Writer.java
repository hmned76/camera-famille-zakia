package com.zakia.camera;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaRecorder;
import android.os.Build;
import android.view.Surface;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Écrit un clip H.264/MP4 à partir de trames JPEG — lisible par la galerie
 * Android, VLC, Nextcloud et la plupart des lecteurs, contrairement au
 * MJPEG-AVI que les téléphones ne savent pas décoder.
 *
 * Plusieurs stratégies d'encodage sont essayées dans l'ordre (les encodeurs
 * matériels diffèrent beaucoup selon les téléphones) :
 *   1. MediaCodec YUV420 semi-planar (NV12), horodatage exact
 *   2. MediaCodec YUV420 planaire (I420), horodatage exact
 *   3. MediaCodec YUV420 flexible (NV12), horodatage exact
 *   4. MediaRecorder SURFACE (API 26+), dessin Canvas → H.264/MP4
 * Chaque essai est vérifié (fichier non vide) avant d'être retenu.
 */
public final class Mp4Writer {

    public interface FrameSource { byte[] nextJpeg() throws IOException; }

    private static final String MIME = "video/avc";
    private static final int BITRATE = 1_200_000;
    private static final int KEYFRAME_SEC = 2;
    private static final int MAX_FRAMES = 400;

    private Mp4Writer() { }

    public static void write(File out, FrameSource source, int width, int height, int fps)
            throws IOException {
        width &= ~1;
        height &= ~1;
        if (width < 16 || height < 16 || fps < 1) throw new IOException("paramètres vidéo invalides");

        List<byte[]> frames = new ArrayList<>();
        byte[] jpeg;
        while ((jpeg = source.nextJpeg()) != null && frames.size() < MAX_FRAMES) frames.add(jpeg);
        if (frames.isEmpty()) throw new IOException("aucune trame JPEG");
        CrashReporter.mark("MP4: " + frames.size() + " trames JPEG lues");

        IOException last = null;
        if (Build.VERSION.SDK_INT >= 24) {
            int[] formats = {
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar,
                0x7F420888 // COLOR_FormatYUV420Flexible
            };
            for (int fmt : formats) {
                File tmp = new File(out.getParentFile(), out.getName() + ".part" + fmt);
                try {
                    writeCodec(tmp, frames, width, height, fps, fmt);
                    if (tmp.length() < 1000) throw new IOException("MP4 vide (" + tmp.length() + " o)");
                    if (!out.exists() && !tmp.renameTo(out)) throw new IOException("renommage impossible");
                    tmp.delete();
                    CrashReporter.mark("MP4: OK format=" + fmt + " " + (out.length() / 1024) + " Ko");
                    return;
                } catch (IOException | RuntimeException e) {
                    tmp.delete();
                    last = new IOException("encodeur format=" + fmt + " : " + e.getMessage(), e);
                    CrashReporter.mark("MP4: échec format=" + fmt + " : " + e.getMessage());
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 26) {
            File tmp = new File(out.getParentFile(), out.getName() + ".partrec");
            try {
                writeRecorder(tmp, frames, width, height, fps);
                if (tmp.length() < 1000) throw new IOException("MP4 vide (" + tmp.length() + " o)");
                if (!out.exists() && !tmp.renameTo(out)) throw new IOException("renommage impossible");
                tmp.delete();
                CrashReporter.mark("MP4: OK MediaRecorder " + (out.length() / 1024) + " Ko");
                return;
            } catch (IOException | RuntimeException e) {
                tmp.delete();
                last = new IOException("MediaRecorder : " + e.getMessage(), e);
                CrashReporter.mark("MP4: échec MediaRecorder : " + e.getMessage());
            }
        }
        throw last != null ? last : new IOException("aucun encodeur H.264 disponible");
    }

    /** Encodage par tampon YUV420 avec horodatage basé sur le fps. */
    private static void writeCodec(File out, List<byte[]> frames, int width, int height,
                                   int fps, int colorFormat) throws IOException {
        MediaCodec codec = null;
        MediaMuxer muxer = null;
        try {
            codec = MediaCodec.createEncoderByType(MIME);
            int[] supported = codec.getCodecInfo().getCapabilitiesForType(MIME).colorFormats;
            boolean ok = false;
            for (int f : supported) if (f == colorFormat) { ok = true; break; }
            if (!ok) throw new IOException("format non proposé par l'encodeur");

            MediaFormat fmt = MediaFormat.createVideoFormat(MIME, width, height);
            fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat);
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, BITRATE);
            fmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, KEYFRAME_SEC);
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
            muxer = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

            Mux mux = new Mux(muxer);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            byte[] yuv = new byte[width * height * 3 / 2];
            int[] pixels = new int[width * height];
            int count = 0;

            for (byte[] jpeg : frames) {
                Bitmap bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
                if (bmp == null) continue;
                Bitmap scaled = (bmp.getWidth() == width && bmp.getHeight() == height)
                        ? bmp : Bitmap.createScaledBitmap(bmp, width, height, true);
                try {
                    scaled.getPixels(pixels, 0, width, 0, 0, width, height);
                } finally {
                    if (scaled != bmp) scaled.recycle();
                    bmp.recycle();
                }
                rgbToYuv420(pixels, width, height, yuv, colorFormat);

                long ptsUs = (count * 1_000_000L) / fps;
                int idx = codec.dequeueInputBuffer(10_000_000);
                if (idx < 0) throw new IOException("encodeur bloqué");
                ByteBuffer in = codec.getInputBuffer(idx);
                if (in == null) throw new IOException("tampon indisponible");
                in.clear();
                in.put(yuv);
                codec.queueInputBuffer(idx, 0, yuv.length, ptsUs, 0);
                drain(codec, info, mux, 0);
                count++;
            }
            if (count == 0) throw new IOException("aucune image décodable");

            codec.queueInputBuffer(-1, 0, 0, (count * 1_000_000L) / fps,
                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            long deadline = System.currentTimeMillis() + 20_000;
            while (!drain(codec, info, mux, 100_000)) {
                if (System.currentTimeMillis() > deadline) throw new IOException("encodage trop long");
            }
            if (!mux.started) throw new IOException("piste MP4 non créée");
            muxer.stop();
        } finally {
            if (muxer != null) try { muxer.release(); } catch (Throwable ignored) { }
            if (codec != null) {
                try { codec.stop(); } catch (Throwable ignored) { }
                try { codec.release(); } catch (Throwable ignored) { }
            }
        }
    }

    /** Repli universel (API 26+) : MediaRecorder gère lui-même le format YUV. */
    private static void writeRecorder(File out, List<byte[]> frames, int width, int height, int fps)
            throws IOException {
        MediaRecorder rec = new MediaRecorder();
        Surface surface = null;
        try {
            rec.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            rec.setVideoSize(width, height);
            rec.setVideoFrameRate(fps);
            rec.setVideoEncodingBitRate(BITRATE);
            rec.setOutputFile(out.getAbsolutePath());
            rec.prepare();
            surface = rec.getSurface();
            rec.start();

            int[] pixels = new int[width * height];
            for (byte[] jpeg : frames) {
                Bitmap bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
                if (bmp == null) continue;
                Bitmap scaled = (bmp.getWidth() == width && bmp.getHeight() == height)
                        ? bmp : Bitmap.createScaledBitmap(bmp, width, height, true);
                Canvas canvas = null;
                try {
                    scaled.getPixels(pixels, 0, width, 0, 0, width, height);
                    canvas = surface.lockCanvas(null);
                    canvas.drawColor(Color.BLACK);
                    canvas.drawBitmap(scaled, 0, 0, null);
                } finally {
                    if (canvas != null) surface.unlockCanvasAndPost(canvas);
                    if (scaled != bmp) scaled.recycle();
                    bmp.recycle();
                }
                // Cadence faible mais non bloquante (~3 s pour un clip de 15 s).
                try { Thread.sleep(Math.max(30, 1000 / (fps * 5))); } catch (InterruptedException ignored) { }
            }
            rec.stop();
        } finally {
            if (surface != null) try { surface.release(); } catch (Throwable ignored) { }
            try { rec.release(); } catch (Throwable ignored) { }
        }
    }

    private static boolean drain(MediaCodec codec, MediaCodec.BufferInfo info, Mux mux, long timeoutUs)
            throws IOException {
        while (true) {
            int idx = codec.dequeueOutputBuffer(info, timeoutUs);
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) return false;
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                mux.track = mux.muxer.addTrack(codec.getOutputFormat());
                mux.muxer.start();
                mux.started = true;
                continue;
            }
            if (idx < 0) continue;
            if (mux.started && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0) {
                ByteBuffer buf = codec.getOutputBuffer(idx);
                if (buf != null) {
                    buf.position(info.offset);
                    buf.limit(info.offset + info.size);
                    mux.muxer.writeSampleData(mux.track, buf, info);
                }
            }
            codec.releaseOutputBuffer(idx, false);
            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return true;
        }
    }

    /** Conversion ARGB → YUV420 (BT.601, plage limitée), I420 ou NV12. */
    private static void rgbToYuv420(int[] px, int w, int h, byte[] out, int colorFormat) {
        boolean semi = colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
                || colorFormat == 0x7F420888;
        int y = 0;
        for (int row = 0; row < h; row++) {
            int off = row * w;
            for (int col = 0; col < w; col++) {
                int p = px[off + col];
                int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
                int luma = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                out[y++] = (byte) clamp(luma, 16, 235);
            }
        }
        int cSize = (w / 2) * (h / 2);
        int uPos = w * h;
        int vPos = semi ? uPos : uPos + cSize;
        int c = 0;
        for (int row = 0; row < h; row += 2) {
            int off = row * w;
            for (int col = 0; col < w; col += 2, c++) {
                int p = px[off + col];
                int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
                int u = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                int v = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                if (semi) {
                    out[uPos++] = (byte) clamp(u, 16, 240);
                    out[vPos++] = (byte) clamp(v, 16, 240);
                } else {
                    out[uPos + c] = (byte) clamp(u, 16, 240);
                    out[vPos + c] = (byte) clamp(v, 16, 240);
                }
            }
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }

    private static final class Mux {
        final MediaMuxer muxer;
        int track = -1;
        boolean started;
        Mux(MediaMuxer muxer) { this.muxer = muxer; }
    }
}
