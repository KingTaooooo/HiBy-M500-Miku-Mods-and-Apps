package com.kingtaooooo.m500.cuesplit;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/** 直接读容器判断源位深，避免被解码器输出格式糊弄。 */
public final class Probe {

    private Probe() {}

    /** 返回 16 / 24 / 0（未知）。 */
    public static int bitDepth(String path) {
        String n = path.toLowerCase();
        try {
            if (n.endsWith(".flac")) return flacBits(path);
            if (n.endsWith(".wav") || n.endsWith(".wave")) return wavBits(path);
        } catch (Exception ignored) { }
        return 0;
    }

    private static int flacBits(String path) throws IOException {
        RandomAccessFile f = new RandomAccessFile(new File(path), "r");
        try {
            byte[] h = new byte[26];
            if (f.read(h) < 26) return 0;
            if (h[0] != 'f' || h[1] != 'L' || h[2] != 'a' || h[3] != 'C') return 0;
            int bits = (((h[20] & 0x01) << 4) | ((h[21] & 0xFF) >> 4)) + 1;
            return bits >= 24 ? 24 : 16;
        } finally {
            f.close();
        }
    }

    private static int wavBits(String path) throws IOException {
        RandomAccessFile f = new RandomAccessFile(new File(path), "r");
        try {
            byte[] h = new byte[4];
            f.read(h);
            if (h[0] != 'R' || h[1] != 'I' || h[2] != 'F' || h[3] != 'F') return 0;
            f.seek(12);
            while (f.getFilePointer() + 8 <= f.length()) {
                byte[] id = new byte[4];
                byte[] sz = new byte[4];
                f.read(id);
                f.read(sz);
                int size = (sz[0] & 0xFF) | ((sz[1] & 0xFF) << 8) | ((sz[2] & 0xFF) << 16) | ((sz[3] & 0xFF) << 24);
                if (id[0] == 'f' && id[1] == 'm' && id[2] == 't' && id[3] == ' ') {
                    byte[] fmt = new byte[Math.min(size, 16)];
                    f.read(fmt);
                    int bits = (fmt[14] & 0xFF) | ((fmt[15] & 0xFF) << 8);
                    return bits >= 24 ? 24 : 16;
                }
                f.seek(f.getFilePointer() + size + (size % 2));
            }
            return 0;
        } finally {
            f.close();
        }
    }
}
