package com.zakia.camera;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Écrit un clip H.264/MP4 à partir de trames JPEG — lisible par la galerie
 * Android, VLC, Nextcloud et la plupart des lecteurs, contrairement au
 * MJPEG-AVI que les téléphones ne savent pas décoder.
 *
 * L'horodatage de chaque image est calculé à partir du fps (pas de l'heure
 * d'encodage) : la durée de la vidéo reste exacte même si l'encodage est rapide.
 */
public final class Mp4Writer {

    public interface FrameSource { byte[] nextJpeg() throws IOException; }

    private static final String MIME = "video/avc";
    private static final int BITRATE = 1_200_000;
    private static final int KEYFRAME_SEC = 2;

    private Mp4Writer() { }

    public static void write(File out, FrameSource source, int width, int height, int fps)
            throws IOException {
        width &= ~1;
        height &= ~1;
        if (width < 16 || height < 16 || fps < 1) throw new IOException("paramètres vidéo invalides");

        MediaCodec codec = null;
        MediaMuxer muxer = null;
        try {
            codec = MediaCodec.createEncoderByType(MIME);
            int colorFormat = pickColorFormat(codec);
            CrashReporter.mark("MP4: encodeur format=" + colorFormat + " " + width + "x" + height);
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
            byte[] jpeg;

            while ((jpeg = source.nextJpeg()) != null) {
                Bitmap bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
                if (bmp == null) continue;
                Bitmap scaled = (bmp.getWidth() == width && bmp.getHeight() == height)
                        ? bmp
                        : Bitmap.createScaledBitmap(bmp, width, height, true);
                try {
                    scaled.getPixels(pixels, 0, width, 0, 0, width, height);
                } finally {
                    if (scaled != bmp) scaled.recycle();
                    bmp.recycle();
                }
                rgbToYuv420(pixels, width, height, yuv, colorFormat);

                long ptsUs = (count * 1_000_000L) / fps;
                int idx = codec.dequeueInputBuffer(10_000_000);
                if (idx < 0) throw new IOException("encodeur vidéo bloqué");
                ByteBuffer in = codec.getInputBuffer(idx);
                if (in == null) throw new IOException("tampon encodeur indisponible");
                in.clear();
                in.put(yuv);
                codec.queueInputBuffer(idx, 0, yuv.length, ptsUs, 0);
                drain(codec, info, mux, 0);
                count++;
            }
            if (count == 0) throw new IOException("aucune trame JPEG");

            long endPtsUs = (count * 1_000_000L) / fps;
            codec.queueInputBuffer(-1, 0, 0, endPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            long deadline = System.currentTimeMillis() + 20_000;
            while (!drain(codec, info, mux, 100_000)) {
                if (System.currentTimeMillis() > deadline) throw new IOException("encodage trop long");
            }
            if (!mux.started) throw new IOException("piste MP4 non créée");
            muxer.stop();
            CrashReporter.mark("MP4: " + count + " trames, " + out.length() + " o");
        } catch (RuntimeException e) {
            throw new IOException("encodage H.264 impossible : " + e.getMessage(), e);
        } finally {
            if (muxer != null) {
                try { muxer.release(); } catch (Throwable ignored) { }
            }
            if (codec != null) {
                try { codec.stop(); } catch (Throwable ignored) { }
                try { codec.release(); } catch (Throwable ignored) { }
            }
        }
    }

    private static int pickColorFormat(MediaCodec codec) throws IOException {
        int[] formats = codec.getCodecInfo().getCapabilitiesForType(MIME).colorFormats;
        boolean semiPlanar = false;
        for (int f : formats) {
            if (f == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) return f;
            if (f == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) semiPlanar = true;
        }
        if (semiPlanar) return MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar;
        throw new IOException("format YUV420 non pris en charge par l'encodeur");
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
        boolean semi = colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar;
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
