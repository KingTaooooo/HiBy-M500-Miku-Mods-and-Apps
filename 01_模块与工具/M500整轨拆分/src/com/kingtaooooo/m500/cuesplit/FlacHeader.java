package com.kingtaooooo.m500.cuesplit;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/** 手写 FLAC 元数据头：fLaC + STREAMINFO + VORBIS_COMMENT。帧数据由编码器输出，头由这里生成。 */
public final class FlacHeader {

    private FlacHeader() {}

    public static final Charset UTF8 = Charset.forName("UTF-8");

    /** 头长度固定可预算，便于先占位写帧、最后回填。 */
    public static int headerLength(int sampleRate, int channels, int bits, long totalSamples, List<String> tags) {
        byte[] vc = vorbisComment("KingTaooooo M500 CueSplit 1.0", tags);
        return 4 + (4 + 34) + (4 + vc.length);
    }

    public static byte[] header(int sampleRate, int channels, int bits, long totalSamples, List<String> tags) {
        return header(sampleRate, channels, bits, totalSamples, tags, null);
    }

    public static byte[] header(int sampleRate, int channels, int bits, long totalSamples, List<String> tags, byte[] picture) {
        byte[] vc = vorbisComment("KingTaooooo M500 CueSplit 1.0", tags);
        int cap = 4 + 38 + 4 + vc.length + (picture == null ? 0 : 4 + picture.length);
        ByteArrayOutputStream o = new ByteArrayOutputStream(cap);
        o.write('f'); o.write('L'); o.write('a'); o.write('C');

        // STREAMINFO（必须是第一块，一定不是最后一块）
        o.write(0x00);
        o.write(0); o.write(0); o.write(34);
        byte[] si = streamInfo(sampleRate, channels, bits, totalSamples);
        o.write(si, 0, si.length);

        // VORBIS_COMMENT
        o.write(picture == null ? 0x84 : 0x04);
        int n = vc.length;
        o.write((n >>> 16) & 0xFF); o.write((n >>> 8) & 0xFF); o.write(n & 0xFF);
        o.write(vc, 0, n);

        if (picture != null) {
            o.write(0x86);  // last=1, type=6 PICTURE
            int pn = picture.length;
            o.write((pn >>> 16) & 0xFF); o.write((pn >>> 8) & 0xFF); o.write(pn & 0xFF);
            o.write(picture, 0, pn);
        }
        return o.toByteArray();
    }

    /** 34 字节 STREAMINFO：块大小固定 4096（libFLAC 编码器默认一帧 4096），md5 留空。 */
    private static byte[] streamInfo(int sampleRate, int channels, int bits, long totalSamples) {
        byte[] b = new byte[34];
        putInt16(b, 0, 4096);              // min block size
        putInt16(b, 2, 4096);              // max block size
        b[4] = 0; b[5] = 0; b[6] = 0;      // min frame size 未知
        b[7] = 0; b[8] = 0; b[9] = 0;      // max frame size 未知
        // sample rate(20) | channels-1(3) | bits-1(5) | total samples(36)
        long sr = sampleRate & 0xFFFFF;
        b[10] = (byte) ((sr >>> 12) & 0xFF);
        b[11] = (byte) ((sr >>> 4) & 0xFF);
        b[12] = (byte) (((sr & 0x0F) << 4) | (((channels - 1) & 0x07) << 1) | (((bits - 1) >>> 4) & 0x01));
        b[13] = (byte) ((((bits - 1) & 0x0F) << 4) | (int) ((totalSamples >>> 32) & 0x0F));
        b[14] = (byte) ((totalSamples >>> 24) & 0xFF);
        b[15] = (byte) ((totalSamples >>> 16) & 0xFF);
        b[16] = (byte) ((totalSamples >>> 8) & 0xFF);
        b[17] = (byte) (totalSamples & 0xFF);
        // 18..33 md5 全 0（不校验）
        return b;
    }

    private static void putInt16(byte[] b, int off, int v) {
        b[off] = (byte) ((v >>> 8) & 0xFF);
        b[off + 1] = (byte) (v & 0xFF);
    }

    private static byte[] vorbisComment(String vendor, List<String> tags) {
        List<String> all = new ArrayList<>();
        if (tags != null) all.addAll(tags);
        ByteArrayOutputStream o = new ByteArrayOutputStream(256);
        byte[] v = vendor.getBytes(UTF8);
        le32(o, v.length); o.write(v, 0, v.length);
        le32(o, all.size());
        for (String t : all) {
            if (t == null) continue;
            byte[] x = t.getBytes(UTF8);
            le32(o, x.length); o.write(x, 0, x.length);
        }
        return o.toByteArray();
    }

    private static void le32(ByteArrayOutputStream o, int v) {
        o.write(v & 0xFF); o.write((v >>> 8) & 0xFF); o.write((v >>> 16) & 0xFF); o.write((v >>> 24) & 0xFF);
    }

    /** 编码器若自带 fLaC 元数据块，跳过它；返回应写入的起始偏移。 */
    public static int skipEmbeddedMetadata(byte[] buf, int off, int len) {
        int p = off;
        int end = off + len;
        if (end - p >= 4 && buf[p] == 'f' && buf[p + 1] == 'L' && buf[p + 2] == 'a' && buf[p + 3] == 'C') {
            p += 4;
            while (p + 4 <= end) {
                int type = (buf[p] & 0x7F);
                int isLast = (buf[p] & 0x80) >>> 7;
                int size = ((buf[p + 1] & 0xFF) << 16) | ((buf[p + 2] & 0xFF) << 8) | (buf[p + 3] & 0xFF);
                p += 4 + size;
                if (isLast == 1) break;
                if (type == 127) break;
            }
            return Math.min(p, end);
        }
        return off;
    }

    /** 供外部复用（省得重复实现）。 */
    public static void closeQuietly(java.io.Closeable c) {
        if (c == null) return;
        try { c.close(); } catch (IOException ignored) { }
    }
}
