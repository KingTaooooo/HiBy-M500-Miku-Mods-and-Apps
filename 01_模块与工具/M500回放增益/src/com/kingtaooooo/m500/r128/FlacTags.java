package com.kingtaooooo.m500.r128;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** FLAC 元数据块读写：只重写 VORBIS_COMMENT，音频帧区整段原样搬移，不做任何转码。 */
public final class FlacTags {

    public static final String K_TRACK_GAIN = "REPLAYGAIN_TRACK_GAIN";
    public static final String K_TRACK_PEAK = "REPLAYGAIN_TRACK_PEAK";
    public static final String K_ALBUM_GAIN = "REPLAYGAIN_ALBUM_GAIN";
    public static final String K_ALBUM_PEAK = "REPLAYGAIN_ALBUM_PEAK";

    public static final class Info {
        public long audioOffset;
        public long audioLength;
        public Map<String, String> tags = new LinkedHashMap<>();
        public long samples;
        public int sampleRate;
        public int bits;
        public int channels;
    }

    private static final class Block {
        int type;
        byte[] data;
    }

    private FlacTags() {}

    public static boolean isFlac(File f) {
        if (!f.getName().toLowerCase(Locale.ROOT).endsWith(".flac")) return false;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] h = new byte[4];
            if (in.read(h) < 4) return false;
            if (h[0] == 'I' && h[1] == 'D' && h[2] == '3') return true;   // 带 ID3 前缀的 FLAC 也算
            return h[0] == 'f' && h[1] == 'L' && h[2] == 'a' && h[3] == 'C';
        } catch (IOException e) {
            return false;
        }
    }

    public static Info read(File f) throws IOException {
        List<Block> blocks = new ArrayList<>();
        Info info = new Info();
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long pos = 0;
            byte[] h = new byte[4];
            raf.readFully(h);
            if (h[0] == 'I' && h[1] == 'D' && h[2] == '3') {
                byte[] sz = new byte[6];
                raf.readFully(sz);
                int n = ((sz[0] & 0x7f) << 21) | ((sz[1] & 0x7f) << 14) | ((sz[2] & 0x7f) << 7) | (sz[3] & 0x7f);
                pos = 10 + n;
                raf.seek(pos);
                raf.readFully(h);
            }
            if (h[0] != 'f' || h[1] != 'L' || h[2] != 'a' || h[3] != 'C') throw new IOException("不是有效的 FLAC 文件");
            pos += 4;
            boolean last = false;
            byte[] hdr = new byte[4];
            while (!last) {
                raf.seek(pos);
                raf.readFully(hdr);
                last = (hdr[0] & 0x80) != 0;
                int type = hdr[0] & 0x7f;
                int len = ((hdr[1] & 0xff) << 16) | ((hdr[2] & 0xff) << 8) | (hdr[3] & 0xff);
                pos += 4;
                if (type == 127 || len < 0) throw new IOException("元数据块损坏");
                Block b = new Block();
                b.type = type;
                b.data = new byte[len];
                raf.seek(pos);
                raf.readFully(b.data);
                pos += len;
                blocks.add(b);
                if (blocks.size() > 128) throw new IOException("元数据块数量异常");
            }
            info.audioOffset = pos;
            info.audioLength = raf.length() - pos;

            for (Block b : blocks) {
                if (b.type == 0 && b.data.length >= 34) {
                    byte[] d = b.data;
                    info.sampleRate = ((d[10] & 0xff) << 12) | ((d[11] & 0xff) << 4) | ((d[12] & 0xf0) >> 4);
                    info.channels = ((d[12] & 0x0e) >> 1) + 1;
                    info.bits = (((d[12] & 0x01) << 4) | ((d[13] & 0xf0) >> 4)) + 1;
                    info.samples = ((long) (d[13] & 0x0f) << 32) | ((long) (d[14] & 0xff) << 24)
                            | ((long) (d[15] & 0xff) << 16) | ((long) (d[16] & 0xff) << 8) | (long) (d[17] & 0xff);
                } else if (b.type == 4) {
                    parseVorbis(b.data, info.tags);
                }
            }
            return info;
        }
    }

    private static void parseVorbis(byte[] d, Map<String, String> out) {
        int p = 0;
        int vlen = (d[0] & 0xff) | ((d[1] & 0xff) << 8) | ((d[2] & 0xff) << 16) | ((d[3] & 0xff) << 24);
        p = 4 + vlen;
        if (p + 4 > d.length) return;
        int count = (d[p] & 0xff) | ((d[p + 1] & 0xff) << 8) | ((d[p + 2] & 0xff) << 16) | ((d[p + 3] & 0xff) << 24);
        p += 4;
        for (int i = 0; i < count && p + 4 <= d.length; i++) {
            int len = (d[p] & 0xff) | ((d[p + 1] & 0xff) << 8) | ((d[p + 2] & 0xff) << 16) | ((d[p + 3] & 0xff) << 24);
            p += 4;
            if (len < 0 || p + len > d.length) return;
            String s = new String(d, p, len, java.nio.charset.StandardCharsets.UTF_8);
            p += len;
            int eq = s.indexOf('=');
            if (eq > 0) out.put(s.substring(0, eq).toUpperCase(Locale.ROOT), s.substring(eq + 1));
        }
    }

    /**
     * 写入 ReplayGain 标签：新增/替换 add 中键，删掉旧 REPLAYGAIN_* 键。
     * 先写同目录临时文件并校验，再原子替换，失败可回滚。
     */
    public static String write(File f, Map<String, String> add) throws IOException {
        List<Block> blocks = new ArrayList<>();
        Info before;
        long audioOffset;
        byte[] audioDigest;
        long mtime = f.lastModified();

        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long pos = 0;
            byte[] h = new byte[4];
            raf.readFully(h);
            if (h[0] == 'I' && h[1] == 'D' && h[2] == '3') {
                byte[] sz = new byte[6];
                raf.readFully(sz);
                int n = ((sz[0] & 0x7f) << 21) | ((sz[1] & 0x7f) << 14) | ((sz[2] & 0x7f) << 7) | (sz[3] & 0x7f);
                pos = 10 + n;
                raf.seek(pos);
                raf.readFully(h);
            }
            if (h[0] != 'f' || h[1] != 'L' || h[2] != 'a' || h[3] != 'C') throw new IOException("不是有效的 FLAC 文件");
            pos += 4;
            boolean last = false;
            byte[] hdr = new byte[4];
            while (!last) {
                raf.seek(pos);
                raf.readFully(hdr);
                last = (hdr[0] & 0x80) != 0;
                int type = hdr[0] & 0x7f;
                int len = ((hdr[1] & 0xff) << 16) | ((hdr[2] & 0xff) << 8) | (hdr[3] & 0xff);
                pos += 4;
                Block b = new Block();
                b.type = type;
                if (len > 0) {
                    b.data = new byte[len];
                    raf.seek(pos);
                    raf.readFully(b.data);
                    pos += len;
                } else {
                    b.data = new byte[0];
                }
                blocks.add(b);
            }
            audioOffset = pos;
            audioDigest = digestRange(raf, audioOffset, Math.min(65536, raf.length() - audioOffset));
        }

        // 组装新 VORBIS_COMMENT
        String vendor = "KingTaooooo M500 回放增益";
        List<String> keep = new ArrayList<>();
        for (Block b : blocks) {
            if (b.type != 4) continue;
            byte[] d = b.data;
            int vlen = (d[0] & 0xff) | ((d[1] & 0xff) << 8) | ((d[2] & 0xff) << 16) | ((d[3] & 0xff) << 24);
            if (vlen > 0 && vlen <= d.length - 4) vendor = new String(d, 4, vlen, java.nio.charset.StandardCharsets.UTF_8);
            int p = 4 + vlen;
            if (p + 4 > d.length) continue;
            int count = (d[p] & 0xff) | ((d[p + 1] & 0xff) << 8) | ((d[p + 2] & 0xff) << 16) | ((d[p + 3] & 0xff) << 24);
            p += 4;
            for (int i = 0; i < count && p + 4 <= d.length; i++) {
                int len = (d[p] & 0xff) | ((d[p + 1] & 0xff) << 8) | ((d[p + 2] & 0xff) << 16) | ((d[p + 3] & 0xff) << 24);
                p += 4;
                if (len < 0 || p + len > d.length) break;
                String s = new String(d, p, len, java.nio.charset.StandardCharsets.UTF_8);
                p += len;
                int eq = s.indexOf('=');
                String key = eq > 0 ? s.substring(0, eq).toUpperCase(Locale.ROOT) : "";
                if (key.startsWith("REPLAYGAIN_") || key.startsWith("R128_")) continue;
                if (add.containsKey(key)) continue;
                keep.add(s);
            }
        }
        for (Map.Entry<String, String> e : add.entrySet()) keep.add(e.getKey() + "=" + e.getValue());

        java.io.ByteArrayOutputStream vc = new java.io.ByteArrayOutputStream();
        byte[] vb = vendor.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        vc.write(le32(vb.length));
        vc.write(vb);
        vc.write(le32(keep.size()));
        for (String s : keep) {
            byte[] b = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            vc.write(le32(b.length));
            vc.write(b);
        }
        byte[] vcData = vc.toByteArray();
        if (vcData.length > 0xFFFFFF) throw new IOException("标签过大");

        boolean hasVc = false;
        for (Block b : blocks) if (b.type == 4) hasVc = true;
        if (!hasVc) {
            Block nb = new Block();
            nb.type = 4;
            nb.data = vcData;
            blocks.add(Math.min(1, blocks.size()), nb);
        } else {
            for (Block b : blocks) if (b.type == 4) b.data = vcData;
        }

        File tmp = new File(f.getParentFile(), f.getName() + ".rg.tmp");
        File bak = new File(f.getParentFile(), f.getName() + ".rg.bak");
        if (tmp.exists()) tmp.delete();
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(new byte[]{'f', 'L', 'a', 'C'});
            for (int i = 0; i < blocks.size(); i++) {
                Block b = blocks.get(i);
                boolean isLast = i == blocks.size() - 1;
                out.write((isLast ? 0x80 : 0) | b.type);
                out.write((b.data.length >> 16) & 0xff);
                out.write((b.data.length >> 8) & 0xff);
                out.write(b.data.length & 0xff);
                out.write(b.data);
            }
            try (FileInputStream in = new FileInputStream(f)) {
                long skip = audioOffset;
                while (skip > 0) {
                    long s = in.skip(skip);
                    if (s <= 0) break;
                    skip -= s;
                }
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            out.getFD().sync();
        }

        Info after = read(tmp);
        if (!add.keySet().equals(filterKeys(after.tags, add.keySet())))
            throw new IOException("写入后校验失败：标签未落盘");
        if (after.audioLength != f.length() - audioOffset)
            throw new IOException("写入后校验失败：音频帧长度不一致");

        if (bak.exists()) bak.delete();
        if (!f.renameTo(bak)) { tmp.delete(); throw new IOException("无法备份原文件（目录可能不可写）"); }
        if (!tmp.renameTo(f)) { bak.renameTo(f); tmp.delete(); throw new IOException("替换失败，原文件已还原"); }

        // 复查落盘结果，音频帧区逐字节摘要必须与原文件一致
        boolean ok;
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            Info chk = read(f);
            byte[] d2 = digestRange(raf, chk.audioOffset, Math.min(65536, raf.length() - chk.audioOffset));
            ok = java.util.Arrays.equals(audioDigest, d2) && filterKeys(chk.tags, add.keySet()).size() == add.size();
        }
        if (!ok) {
            f.delete();
            bak.renameTo(f);
            throw new IOException("音频帧校验不一致，已还原原文件");
        }
        bak.delete();
        f.setLastModified(mtime);
        return "OK";
    }

    private static java.util.Set<String> filterKeys(Map<String, String> tags, java.util.Set<String> keys) {
        java.util.Set<String> s = new java.util.LinkedHashSet<>();
        for (String k : keys) if (tags.containsKey(k)) s.add(k);
        return s;
    }

    private static byte[] le32(int v) {
        return new byte[]{(byte) v, (byte) (v >> 8), (byte) (v >> 16), (byte) (v >> 24)};
    }

    private static byte[] digestRange(RandomAccessFile raf, long off, long len) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            raf.seek(off);
            byte[] buf = new byte[1 << 16];
            long left = len;
            while (left > 0) {
                int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                if (n <= 0) break;
                md.update(buf, 0, n);
                left -= n;
            }
            return md.digest();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e.getMessage());
        }
    }

    /** 该曲是否已写入 ReplayGain 轨增益。 */
    public static boolean hasGain(Map<String, String> tags) {
        return tags.containsKey(K_TRACK_GAIN);
    }

    public static String gainText(Map<String, String> tags) {
        String g = tags.get(K_TRACK_GAIN);
        if (g == null) return "";
        return g.replace(" dB", "").replace("dB", "").trim();
    }
}
