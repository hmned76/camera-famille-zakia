package com.zakia.camera;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;

/**
 * Écrit un fichier AVI MJPEG à partir de trames JPEG — lisible par VLC,
 * Windows Media Player et la plupart des lecteurs Android.
 * (Clip d'enregistrement sur détection de mouvement.)
 */
public class MjpegAviWriter {

    /**
     * @param out   flux de sortie
     * @param jpegs trames JPEG (dans l'ordre)
     * @param w     largeur des images
     * @param h     hauteur des images
     * @param fps   images par seconde (2 ou 3 pour ces caméras)
     */
    public static void write(OutputStream out, List<byte[]> jpegs, int w, int h, int fps) throws IOException {
        int n = jpegs.size();
        if (n == 0) throw new IOException("aucune trame");

        // tailles des chunks 'movi'
        long moviSize = 0;
        for (byte[] j : jpegs) moviSize += 8 + j.length + (j.length & 1);

        int headerSize = 4 + // 'movi'
                (int) moviSize;

        // ---- streams intermédiaires (on écrit directement, en calculant les tailles) ----
        // structure simplifiée mais valide :
        // RIFF('AVI ') { LIST('hdrl'){ avih(56) LIST('strl'){ strh(56) strf(40) } } LIST('movi'){ 00dc frames } idx1 }
        int strlSize = 4 /* LIST size field */ + 8 + 56 + 8 + 40; // 'strl' contenu
        int hdrlSize = 4 + 8 + 56 + 8 + strlSize;
        long idx1Size = 16L * n;

        long riffSize = 8 + (8 + hdrlSize) + (8 + headerSize) + (8 + idx1Size);

        writeFour(out, "RIFF");
        writeLE32(out, (int) riffSize);
        writeFour(out, "AVI ");

        // ---- LIST hdrl ----
        writeFour(out, "LIST");
        writeLE32(out, hdrlSize);
        writeFour(out, "hdrl");

        // avih (56 octets de données)
        writeFour(out, "avih");
        writeLE32(out, 56);
        writeLE32(out, 1000000 / fps); // dwMicroSecPerFrame
        writeLE32(out, 0);             // dwMaxBytesPerSec (inconnu)
        writeLE32(out, 0);              // dwPaddingGranularity
        writeLE32(out, 0x10);          // dwFlags : AVIF_HASINDEX
        writeLE32(out, n);              // dwTotalFrames
        writeLE32(out, 0);              // dwInitialFrames
        writeLE32(out, 1);              // dwStreams
        writeLE32(out, 0);              // dwSuggestedBufferSize
        writeLE32(out, w);             // dwWidth
        writeLE32(out, h);              // dwHeight
        for (int i = 0; i < 4; i++) writeLE32(out, 0); // réservés

        // LIST strl
        writeFour(out, "LIST");
        writeLE32(out, strlSize);
        writeFour(out, "strl");

        // strh (56 octets de données)
        writeFour(out, "strh");
        writeLE32(out, 56);
        writeFour(out, "vids");
        writeFour(out, "MJPG");
        writeLE32(out, 0);       // dwFlags
        writeLE16(out, 0);       // wPriority
        writeLE16(out, 0);       // wLanguage
        writeLE32(out, 0);       // dwInitialFrames
        writeLE32(out, fps);     // dwScale
        writeLE32(out, 1);       // dwRate  → fps = dwRate/dwScale... inversé : dwRate/dwScale = fps
        writeLE32(out, 0);      // dwStart
        writeLE32(out, n);       // dwLength (trames)
        writeLE32(out, w * 3);   // dwSuggestedBufferSize
        writeLE32(out, 0);       // dwQuality
        writeLE32(out, 0);       // dwSampleSize
        writeLE16(out, 0); writeLE16(out, 0); writeLE16(out, 0); writeLE16(out, 0); // rcFrame

        // strf (40 octets : BITMAPINFOHEADER)
        writeFour(out, "strf");
        writeLE32(out, 40);
        writeLE32(out, 40);      // biSize
        writeLE32(out, w);        // biWidth
        writeLE32(out, h);        // biHeight
        writeLE16(out, 1);        // biPlanes
        writeLE16(out, 24);       // biBitCount
        writeLE32(out, 0);        // biCompression (MJPG géré par le fourcc)
        writeLE32(out, w * h * 3);// biSizeImage
        for (int i = 0; i < 4; i++) writeLE32(out, 0); // résolution/ppm/réservés

        // ---- LIST movi ----
        writeFour(out, "LIST");
        writeLE32(out, headerSize);
        writeFour(out, "movi");

        long[] offsets = new long[n];
        int[] sizes = new int[n];
        int pos = 4; // après 'movi'
        for (int i = 0; i < n; i++) {
            byte[] j = jpegs.get(i);
            writeFour(out, "00dc");
            writeLE32(out, j.length);
            out.write(j);
            if ((j.length & 1) == 1) out.write(0); // alignement pair
            offsets[i] = pos;
            sizes[i] = j.length;
            pos += 8 + j.length + (j.length & 1);
        }

        // ---- idx1 ----
        writeFour(out, "idx1");
        writeLE32(out, (int) idx1Size);
        for (int i = 0; i < n; i++) {
            writeFour(out, "00dc");
            writeLE32(out, 0x10); // AVIIF_KEYFRAME
            writeLE32(out, (int) offsets[i]);
            writeLE32(out, sizes[i]);
        }
        out.flush();
    }

    private static void writeFour(OutputStream o, String s) throws IOException {
        o.write(s.charAt(0)); o.write(s.charAt(1)); o.write(s.charAt(2)); o.write(s.charAt(3));
    }
    private static void writeLE32(OutputStream o, int v) throws IOException {
        o.write(v & 0xFF); o.write((v >> 8) & 0xFF);
        o.write((v >> 16) & 0xFF); o.write((v >> 24) & 0xFF);
    }
    private static void writeLE16(OutputStream o, int v) throws IOException {
        o.write(v & 0xFF); o.write((v >> 8) & 0xFF);
    }
}
