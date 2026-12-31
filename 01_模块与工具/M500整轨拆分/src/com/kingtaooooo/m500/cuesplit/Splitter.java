package com.kingtaooooo.m500.cuesplit;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/** 整轨 → 分轨：单次解码、按 CUE 边界切换编码器、FLAC 编码 + 自写标签头；24 位源走 float 输入保留位深。 */
public final class Splitter {

    public interface Callback {
        void onProgress(int done, int total, String text);
        boolean isCanceled();
    }

    public static final class Outcome {
        public int ok;
        public int fail;
        public String dir;
        public String message = "";
        public boolean canceled;
        public int bitDepth;
    }

    private static final int ENC_16 = 2;
    private static final int ENC_FLOAT = 4;
    private static final int ENC_32 = 21;

    private Splitter() {}

    public static Outcome split(CueParser.Album album, File outDir, Callback cb) throws Exception {
        Outcome out = new Outcome();
        out.dir = outDir.getAbsolutePath();
        long t0 = System.currentTimeMillis();

        int srcBits = Probe.bitDepth(album.audioPath);
        int outBits = srcBits >= 24 ? 24 : 16;
        out.bitDepth = outBits;

        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(album.audioPath);
        int trackIdx = -1;
        String mime = null;
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat f = ex.getTrackFormat(i);
            String m = f.getString(MediaFormat.KEY_MIME);
            if (m != null && m.startsWith("audio/")) { trackIdx = i; mime = m; break; }
        }
        if (trackIdx < 0) { ex.release(); throw new IOException("源文件没有可解码的音轨"); }
        MediaFormat fmt = ex.getTrackFormat(trackIdx);
        ex.selectTrack(trackIdx);

        int sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
        int ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        if (ch > 2) { ex.release(); throw new IOException("源文件为 " + ch + " 声道，暂不支持"); }

        boolean raw = "audio/raw".equals(mime);
        int rawEnc = ENC_16;
        if (raw && fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) rawEnc = fmt.getInteger(MediaFormat.KEY_PCM_ENCODING);

        long durUs = fmt.containsKey(MediaFormat.KEY_DURATION) ? fmt.getLong(MediaFormat.KEY_DURATION) : 0;
        long totalSamples = durUs > 0 ? durUs * sr / 1_000_000L : 0;
        if (totalSamples <= 0) { ex.release(); throw new IOException("无法读取源文件时长"); }

        MediaCodec dec = null;
        if (!raw) {
            dec = MediaCodec.createDecoderByType(mime);
            dec.configure(fmt, null, null, 0);
            dec.start();
        }

        List<CueParser.Track> tracks = new ArrayList<>();
        List<long[]> spans = new ArrayList<>();
        for (int i = 0; i < album.tracks.size(); i++) {
            CueParser.Track t = album.tracks.get(i);
            long s = t.startMs * sr / 1000L;
            long e = (i + 1 < album.tracks.size()) ? album.tracks.get(i + 1).startMs * sr / 1000L : totalSamples;
            if (e > totalSamples) e = totalSamples;
            if (s >= totalSamples) continue;
            if (e <= s) continue;
            tracks.add(t);
            spans.add(new long[]{s, e});
        }
        if (tracks.isEmpty()) { ex.release(); if (dec != null) dec.release(); throw new IOException("分轨表里没有有效曲目"); }
        if (!outDir.exists() && !outDir.mkdirs()) { ex.release(); if (dec != null) dec.release(); throw new IOException("无法创建输出目录"); }

        byte[] cover = Cover.picturePayload(album.audioPath);
        PcmReader reader = new PcmReader(ex, dec, ch, raw, rawEnc, outBits == 24);
        int bytesPerFrame = ch * (outBits == 24 ? 4 : 2);
        TrackWriter writer = null;
        int idx = 0;
        long pos = 0;
        boolean finished = false;

        while (true) {
            if (cb != null && cb.isCanceled()) { out.canceled = true; break; }
            if (!reader.read()) break;
            byte[] pcm = reader.pcm;
            int frames = reader.frames;
            int used = 0;
            while (used < frames) {
                if (idx >= tracks.size()) { finished = true; break; }
                long abs = pos + used;
                long s = spans.get(idx)[0];
                long e = spans.get(idx)[1];
                if (abs < s) {
                    used += (int) Math.min(frames - used, s - abs);
                    continue;
                }
                if (abs >= e) {
                    if (writer != null) {
                        writer.finish();
                        out.ok++;
                        if (cb != null) cb.onProgress(out.ok, tracks.size(), "已完成 " + tracks.get(idx).title);
                        writer = null;
                    }
                    idx++;
                    continue;
                }
                if (writer == null) {
                    CueParser.Track t = tracks.get(idx);
                    File of = new File(outDir, fileName(t, idx + 1));
                    writer = new TrackWriter(of, sr, ch, outBits, e - s, tags(album, tracks, idx, t), cover);
                }
                int take = (int) Math.min(frames - used, e - abs);
                writer.feed(pcm, used * bytesPerFrame, take * bytesPerFrame, bytesPerFrame);
                used += take;
            }
            pos += frames;
            if (finished) break;
            if (cb != null && idx < tracks.size()) cb.onProgress(out.ok, tracks.size(), "正在拆分 " + tracks.get(idx).title);
        }

        if (writer != null) {
            if (out.canceled) writer.abort();
            else { writer.finish(); out.ok++; }
        }

        ex.release();
        if (dec != null) { try { dec.stop(); } catch (Exception ignored) { } dec.release(); }

        long dt = (System.currentTimeMillis() - t0) / 1000;
        out.message = "用时 " + dt + " 秒";
        return out;
    }

    private static String fileName(CueParser.Track t, int order) {
        int num = t.num > 0 ? t.num : order;
        String title = (t.title == null || t.title.trim().isEmpty()) ? String.format("%02d", num) : t.title.trim();
        return String.format("%02d %s.flac", num, sanitize(title));
    }

    private static String sanitize(String s) {
        return s.replaceAll("[\\\\/:*?\"<>|]", "_").replaceAll("\\s+$", "");
    }

    private static List<String> tags(CueParser.Album a, List<CueParser.Track> all, int idx, CueParser.Track t) {
        List<String> tags = new ArrayList<>();
        String title = (t.title == null || t.title.trim().isEmpty()) ? String.format("Track %02d", t.num) : t.title.trim();
        tags.add("TITLE=" + title);
        String artist = (t.performer != null && !t.performer.isEmpty()) ? t.performer : a.performer;
        if (artist != null && !artist.isEmpty()) tags.add("ARTIST=" + artist);
        if (a.performer != null && !a.performer.isEmpty()) tags.add("ALBUMARTIST=" + a.performer);
        if (a.title != null && !a.title.isEmpty()) tags.add("ALBUM=" + a.title);
        tags.add("TRACKNUMBER=" + (t.num > 0 ? t.num : idx + 1));
        tags.add("TRACKTOTAL=" + all.size());
        tags.add("DISCNUMBER=1");
        if (a.date != null && !a.date.isEmpty()) tags.add("DATE=" + a.date);
        if (a.genre != null && !a.genre.isEmpty()) tags.add("GENRE=" + a.genre);
        if (t.isrc != null && !t.isrc.isEmpty()) tags.add("ISRC=" + t.isrc);
        return tags;
    }

    // ---------------- 编码器 ----------------

    private static final class TrackWriter {
        private final RandomAccessFile raf;
        private final MediaCodec enc;
        private final int sr;
        private final int bytesPerFrame;
        private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        private long ptsFrames;
        private boolean firstData = true;
        private final File file;

        TrackWriter(File f, int sampleRate, int channels, int bits, long totalSamples, List<String> tags, byte[] cover) throws IOException {
            this.file = f;
            this.sr = sampleRate;
            this.bytesPerFrame = channels * (bits == 24 ? 4 : 2);
            byte[] hdr = FlacHeader.header(sampleRate, channels, bits, totalSamples, tags, cover);
            raf = new RandomAccessFile(f, "rw");
            raf.setLength(0);
            raf.write(hdr);

            enc = MediaCodec.createEncoderByType("audio/flac");
            MediaFormat mf = MediaFormat.createAudioFormat("audio/flac", sampleRate, channels);
            mf.setInteger(MediaFormat.KEY_BIT_RATE, 1536 * 1024);
            mf.setInteger("complexity", 5);
            mf.setInteger(MediaFormat.KEY_PCM_ENCODING, bits == 24 ? ENC_FLOAT : ENC_16);
            enc.configure(mf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            enc.start();
        }

        void feed(byte[] pcm, int off, int len, int frameBytes) throws IOException {
            int written = 0;
            while (written < len) {
                int inIdx = enc.dequeueInputBuffer(20000);
                if (inIdx < 0) { drain(false); continue; }
                ByteBuffer ib = enc.getInputBuffer(inIdx);
                ib.clear();
                int n = Math.min(len - written, ib.capacity());
                ib.put(pcm, off + written, n);
                enc.queueInputBuffer(inIdx, 0, n, ptsFrames * 1_000_000L / sr, 0);
                written += n;
                ptsFrames += (long) n / Math.max(1, frameBytes);
                drain(false);
            }
        }

        private void drain(boolean untilEos) throws IOException {
            while (true) {
                int outIdx = enc.dequeueOutputBuffer(info, untilEos ? 50000 : 0);
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (untilEos) continue; else return;
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED || outIdx == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                    continue;
                } else if (outIdx >= 0) {
                    ByteBuffer ob = enc.getOutputBuffer(outIdx);
                    if (ob != null && info.size > 0) {
                        byte[] b = new byte[info.size];
                        ob.position(info.offset);
                        ob.get(b, 0, info.size);
                        int start = 0;
                        if (firstData) { firstData = false; start = FlacHeader.skipEmbeddedMetadata(b, 0, b.length); }
                        if (b.length - start > 0) raf.write(b, start, b.length - start);
                    }
                    enc.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
                }
            }
        }

        void finish() throws IOException {
            int inIdx;
            do { inIdx = enc.dequeueInputBuffer(50000); } while (inIdx < 0);
            enc.queueInputBuffer(inIdx, 0, 0, ptsFrames * 1_000_000L / sr, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            drain(true);
            try { enc.stop(); } catch (Exception ignored) { }
            enc.release();
            raf.close();
        }

        void abort() {
            try { enc.stop(); } catch (Exception ignored) { }
            try { enc.release(); } catch (Exception ignored) { }
            try { raf.close(); } catch (Exception ignored) { }
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    // ---------------- 解码器 ----------------

    private static final class PcmReader {
        private final MediaExtractor ex;
        private final MediaCodec dec;
        private final int ch;
        private final boolean raw;
        private final boolean wantFloat;
        private int enc;
        private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        private final ByteBuffer rawBuf;
        byte[] pcm;
        int frames;
        private boolean inEos, outEos;

        PcmReader(MediaExtractor ex, MediaCodec dec, int ch, boolean raw, int rawEnc, boolean wantFloat) {
            this.ex = ex; this.dec = dec; this.ch = ch; this.raw = raw;
            this.wantFloat = wantFloat;
            this.enc = raw ? rawEnc : ENC_16;
            this.rawBuf = ByteBuffer.allocateDirect(65536);
        }

        boolean read() throws IOException {
            while (!outEos) {
                if (raw) {
                    rawBuf.clear();
                    int size = ex.readSampleData(rawBuf, 0);
                    if (size < 0) { outEos = true; return false; }
                    convert(rawBuf, 0, size);
                    ex.advance();
                    if (frames > 0) return true;
                    continue;
                }
                if (!inEos) {
                    int inIdx = dec.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer ib = dec.getInputBuffer(inIdx);
                        ib.clear();
                        int size = ex.readSampleData(ib, 0);
                        if (size < 0) {
                            dec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inEos = true;
                        } else {
                            dec.queueInputBuffer(inIdx, 0, size, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int outIdx = dec.dequeueOutputBuffer(info, 10000);
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = dec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) enc = of.getInteger(MediaFormat.KEY_PCM_ENCODING);
                    continue;
                }
                if (outIdx >= 0) {
                    ByteBuffer ob = dec.getOutputBuffer(outIdx);
                    boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    if (info.size > 0 && ob != null) {
                        convert(ob, info.offset, info.size);
                        dec.releaseOutputBuffer(outIdx, false);
                        if (eos) outEos = true;
                        if (frames > 0) return true;
                        if (outEos) return false;
                    } else {
                        dec.releaseOutputBuffer(outIdx, false);
                        if (eos) { outEos = true; return false; }
                    }
                }
            }
            return false;
        }

        private int inBytesPerSample() {
            return enc == ENC_FLOAT ? 4 : (enc == ENC_32 ? 4 : 2);
        }

        /** 统一成目标格式：24 位输出要 float（-1..1），16 位输出要 s16le。 */
        private void convert(ByteBuffer b, int off, int len) {
            int inBps = inBytesPerSample();
            int n = len / inBps;
            frames = n / ch;
            if (wantFloat) {
                float[] f = new float[n];
                if (enc == ENC_FLOAT) {
                    ByteBuffer v = b.duplicate().order(ByteOrder.LITTLE_ENDIAN);
                    v.position(off);
                    for (int i = 0; i < n; i++) f[i] = v.getFloat();
                } else if (enc == ENC_32) {
                    ByteBuffer v = b.duplicate().order(ByteOrder.LITTLE_ENDIAN);
                    v.position(off);
                    for (int i = 0; i < n; i++) f[i] = v.getInt() / 2147483648f;
                } else {
                    ByteBuffer v = b.duplicate().order(ByteOrder.LITTLE_ENDIAN);
                    v.position(off);
                    for (int i = 0; i < n; i++) f[i] = v.getShort() / 32768f;
                }
                byte[] o = new byte[n * 4];
                ByteBuffer w = ByteBuffer.wrap(o).order(ByteOrder.LITTLE_ENDIAN);
                for (int i = 0; i < n; i++) w.putFloat(f[i]);
                pcm = o;
                return;
            }
            byte[] o = new byte[n * 2];
            if (enc == ENC_FLOAT) {
                ByteBuffer v = b.duplicate().order(ByteOrder.LITTLE_ENDIAN);
                v.position(off);
                for (int i = 0; i < n; i++) {
                    float x = v.getFloat() * 32767f;
                    int s = Math.round(x);
                    if (s > 32767) s = 32767; if (s < -32768) s = -32768;
                    o[i * 2] = (byte) (s & 0xFF);
                    o[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
                }
            } else if (enc == ENC_32) {
                ByteBuffer v = b.duplicate().order(ByteOrder.LITTLE_ENDIAN);
                v.position(off);
                for (int i = 0; i < n; i++) {
                    int s = v.getInt() >> 16;
                    o[i * 2] = (byte) (s & 0xFF);
                    o[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
                }
            } else {
                ByteBuffer v = b.duplicate();
                v.position(off);
                v.get(o, 0, n * 2);
            }
            pcm = o;
        }
    }
}
