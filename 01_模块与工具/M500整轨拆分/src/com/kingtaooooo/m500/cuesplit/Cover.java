package com.kingtaooooo.m500.cuesplit;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.util.Arrays;

/** 封面：优先取源 FLAC 内嵌 PICTURE 块，退化为同目录封面图片；产出可直接写进输出 FLAC 的块负载。 */
public final class Cover {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    private Cover() {}

    /** 返回 PICTURE 元数据块负载（不含块头），没有封面返回 null。 */
    public static byte[] picturePayload(String audioPath) {
        try {
            if (audioPath.toLowerCase().endsWith(".flac")) {
                byte[] p = fromFlac(audioPath);
                if (p != null) return p;
            }
            return fromFolder(new File(audioPath).getParentFile());
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] fromFlac(String path) throws IOException {
        RandomAccessFile f = new RandomAccessFile(new File(path), "r");
        try {
            byte[] magic = new byte[4];
            if (f.read(magic) < 4) return null;
            if (magic[0] != 'f' || magic[1] != 'L' || magic[2] != 'a' || magic[3] != 'C') return null;
            while (true) {
                int head = f.read();
                if (head < 0) return null;
                boolean last = (head & 0x80) != 0;
                int type = head & 0x7F;
                byte[] sz = new byte[3];
                if (f.read(sz) < 3) return null;
                int size = ((sz[0] & 0xFF) << 16) | ((sz[1] & 0xFF) << 8) | (sz[2] & 0xFF);
                if (type == 6) {
                    byte[] payload = new byte[size];
                    f.readFully(payload);
                    return payload;
                }
                f.seek(f.getFilePointer() + size);
                if (last) return null;
            }
        } finally {
            f.close();
        }
    }

    private static byte[] fromFolder(File dir) throws IOException {
        if (dir == null) return null;
        String[] names = {"cover.jpg", "cover.jpeg", "folder.jpg", "folder.jpeg", "front.jpg", "封面.jpg", "album.jpg"};
        File img = null;
        for (String n : names) {
            File c = new File(dir, n);
            if (c.isFile()) { img = c; break; }
        }
        if (img == null) {
            File[] all = dir.listFiles();
            if (all != null) {
                Arrays.sort(all);
                for (File c : all) {
                    String n = c.getName().toLowerCase();
                    if (c.isFile() && (n.endsWith(".jpg") || n.endsWith(".jpeg"))) { img = c; break; }
                }
            }
        }
        if (img == null) return null;
        byte[] data = new byte[(int) img.length()];
        java.io.FileInputStream in = new java.io.FileInputStream(img);
        try { int r = 0; while (r < data.length) { int n = in.read(data, r, data.length - r); if (n < 0) break; r += n; } } finally { in.close(); }
        if (data.length < 100) return null;
        boolean jpeg = (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8;
        String mime = jpeg ? "image/jpeg" : "image/png";
        boolean png = (data[0] & 0xFF) == 0x89;
        if (!jpeg && !png) return null;
        int[] wh = jpeg ? jpegSize(data) : pngSize(data);
        return build(3, mime, "", wh[0], wh[1], jpeg ? 24 : 32, 0, data);
    }

    private static byte[] build(int type, String mime, String desc, int w, int h, int depth, int colors, byte[] data) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(data.length + 64);
        be32(o, type);
        byte[] m = mime.getBytes(UTF8);
        be32(o, m.length); o.write(m, 0, m.length);
        byte[] d = desc.getBytes(UTF8);
        be32(o, d.length); o.write(d, 0, d.length);
        be32(o, w); be32(o, h); be32(o, depth); be32(o, colors);
        be32(o, data.length);
        o.write(data, 0, data.length);
        return o.toByteArray();
    }

    private static void be32(ByteArrayOutputStream o, int v) {
        o.write((v >>> 24) & 0xFF); o.write((v >>> 16) & 0xFF); o.write((v >>> 8) & 0xFF); o.write(v & 0xFF);
    }

    private static int[] jpegSize(byte[] b) {
        int i = 2;
        while (i + 9 < b.length) {
            if ((b[i] & 0xFF) != 0xFF) { i++; continue; }
            int marker = b[i + 1] & 0xFF;
            if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) { i += 2; continue; }
            int len = ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
            if (marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                int h = ((b[i + 5] & 0xFF) << 8) | (b[i + 6] & 0xFF);
                int w = ((b[i + 7] & 0xFF) << 8) | (b[i + 8] & 0xFF);
                return new int[]{w, h};
            }
            i += 2 + len;
        }
        return new int[]{0, 0};
    }

    private static int[] pngSize(byte[] b) {
        if (b.length < 24) return new int[]{0, 0};
        int w = ((b[16] & 0xFF) << 24) | ((b[17] & 0xFF) << 16) | ((b[18] & 0xFF) << 8) | (b[19] & 0xFF);
        int h = ((b[20] & 0xFF) << 24) | ((b[21] & 0xFF) << 16) | ((b[22] & 0xFF) << 8) | (b[23] & 0xFF);
        return new int[]{w, h};
    }
}
