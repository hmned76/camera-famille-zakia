package com.zakia.camera;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;

/**
 * Lit les trames JPEG d'un clip AVI MJPEG écrit par {@link MjpegAviWriter}.
 * Sert à convertir les anciens clips .avi en .mp4 lisible par la galerie Android.
 */
public final class MjpegAviReader implements Closeable {

    private final DataInputStream in;
    private long moviRemaining;

    public MjpegAviReader(File file) throws IOException {
        in = new DataInputStream(new FileInputStream(file));
        try {
            if (!"RIFF".equals(readFour())) throw new IOException("pas un AVI (RIFF)");
            readU32(); // taille RIFF
            if (!"AVI ".equals(readFour())) throw new IOException("pas un AVI (AVI )");

            boolean found = false;
            while (true) {
                String id = readFour();
                long size = readU32() & 0xFFFFFFFFL;
                if ("LIST".equals(id)) {
                    String listType = readFour();
                    size = Math.max(0, size - 4);
                    if ("movi".equals(listType)) {
                        moviRemaining = size;
                        found = true;
                        break;
                    }
                    skipFully(size + (size & 1));
                } else if ("idx1".equals(id)) {
                    break; // index : les images sont dans LIST movi avant
                } else {
                    skipFully(size + (size & 1));
                }
            }
            if (!found) throw new IOException("liste movi absente");
        } catch (IOException | RuntimeException e) {
            close();
            throw e;
        }
    }

    /** Trame JPEG suivante, ou null à la fin du clip. */
    public byte[] nextJpeg() throws IOException {
        while (moviRemaining >= 8) {
            String id = readFour();
            long size = readU32() & 0xFFFFFFFFL;
            moviRemaining -= 8;
            long padded = size + (size & 1);
            boolean videoChunk = id.length() == 4 && id.endsWith("dc")
                    && size >= 4 && size <= 20_000_000;
            if (videoChunk) {
                byte[] data = new byte[(int) size];
                in.readFully(data);
                skipFully(size & 1);
                moviRemaining -= padded;
                if ((data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8) return data;
            } else {
                skipFully(padded);
                moviRemaining -= padded;
            }
        }
        return null;
    }

    private String readFour() throws IOException {
        byte[] b = new byte[4];
        in.readFully(b);
        return new String(b, "US-ASCII");
    }

    private int readU32() throws IOException {
        return (in.read() & 0xFF)
                | ((in.read() & 0xFF) << 8)
                | ((in.read() & 0xFF) << 16)
                | ((in.read() & 0xFF) << 24);
    }

    private void skipFully(long n) throws IOException {
        while (n > 0) {
            long skipped = in.skip(n);
            if (skipped <= 0) {
                if (in.read() < 0) throw new IOException("fin de fichier AVI inattendue");
                n--;
            } else {
                n -= skipped;
            }
        }
    }

    @Override
    public void close() throws IOException {
        in.close();
    }
}
