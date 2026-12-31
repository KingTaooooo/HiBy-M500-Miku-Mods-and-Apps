package com.kingtaooooo.m500.r128;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** EBU R128 / ITU BS.1770-4 积分响度 + 样本峰值。K 加权两级滤波按采样率现算，不写死 48k 系数。 */
public final class Loudness {

    public static final class Result {
        public double lufs = Double.NaN;
        public double peak;          // 线性峰值 0..1
        public double durationSec;
        public long samples;
    }

    private static final int ENC_16 = 2, ENC_FLOAT = 4, ENC_32 = 21;

    private Loudness() {}

    public static Result analyze(String path) throws IOException {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null;
        try {
            ex.setDataSource(path);
            int idx = -1;
            String mime = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("audio/")) { idx = i; mime = m; break; }
            }
            if (idx < 0) throw new IOException("没有可解码的音轨");
            MediaFormat fmt = ex.getTrackFormat(idx);
            ex.selectTrack(idx);
            int sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            if (ch > 2) throw new IOException("声道数为 " + ch + "，暂不支持");

            boolean raw = "audio/raw".equals(mime);
            int enc = ENC_16;
            if (raw && fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) enc = fmt.getInteger(MediaFormat.KEY_PCM_ENCODING);
            if (!raw) {
                dec = MediaCodec.createDecoderByType(mime);
                dec.configure(fmt, null, null, 0);
                dec.start();
            }

            KWeight k = new KWeight(sr, ch);
            Segment seg = new Segment(sr, ch);
            Result r = new Result();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inEos = false, outEos = false;
            float[] buf = new float[8192 * 2];
            ByteBuffer rawBuf = ByteBuffer.allocateDirect(262144);

            while (!outEos) {
                if (!raw && !inEos) {
                    int inIdx = dec.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer ib = dec.getInputBuffer(inIdx);
                        ib.clear();
                        int sz = ex.readSampleData(ib, 0);
                        if (sz < 0) {
                            dec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inEos = true;
                        } else {
                            dec.queueInputBuffer(inIdx, 0, sz, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                ByteBuffer pcm = null;
                int off = 0, len = 0;
                if (raw) {
                    rawBuf.clear();
                    len = ex.readSampleData(rawBuf, 0);
                    if (len < 0) break;
                    pcm = rawBuf;
                    ex.advance();
                } else {
                    int outIdx = dec.dequeueOutputBuffer(info, 10000);
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat of = dec.getOutputFormat();
                        if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) enc = of.getInteger(MediaFormat.KEY_PCM_ENCODING);
                        continue;
                    }
                    if (outIdx < 0) continue;
                    if (info.size > 0) {
                        pcm = dec.getOutputBuffer(outIdx);
                        off = info.offset;
                        len = info.size;
                    }
                    outEos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    if (pcm == null) { dec.releaseOutputBuffer(outIdx, false); continue; }
                    process(pcm, off, len, enc, ch, k, seg, r, buf);
                    dec.releaseOutputBuffer(outIdx, false);
                    continue;
                }
                process(pcm, off, len, enc, ch, k, seg, r, buf);
            }

            seg.flushBlocks(k);
            r.lufs = k.integrated();
            r.samples = seg.totalFrames;
            r.durationSec = sr > 0 ? seg.totalFrames / (double) sr : 0;
            return r;
        } catch (Exception e) {
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            if (dec != null) { try { dec.stop(); } catch (Exception ignored) { } dec.release(); }
            ex.release();
        }
    }

    private static void process(ByteBuffer b, int off, int len, int enc, int ch,
                                KWeight k, Segment seg, Result r, float[] buf) {
        int bps = enc == ENC_16 ? 2 : 4;
        int frames = len / (bps * ch);
        if (frames <= 0) return;
        if (buf.length < frames * ch) buf = new float[frames * ch];  // 局部扩容后由调用复用无妨
        ByteBuffer v = b.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        v.position(off);
        if (enc == ENC_FLOAT) {
            for (int i = 0; i < frames * ch; i++) buf[i] = v.getFloat();
        } else if (enc == ENC_32) {
            for (int i = 0; i < frames * ch; i++) buf[i] = v.getInt() / 2147483648f;
        } else {
            for (int i = 0; i < frames * ch; i++) buf[i] = v.getShort() / 32768f;
        }
        seg.feed(buf, frames, k, r);
    }

    /** K 加权（高架 +4dB @1681.97Hz、RLB 高通 38.14Hz），S 型 biquad。 */
    private static final class KWeight {
        private final double[] sb = new double[3], sa = new double[3];
        private final double[] hb = new double[3], ha = new double[3];
        private double[][] sx, hx;   // 每声道滤波状态
        private final java.util.List<Double> blocks = new java.util.ArrayList<>();
        private final int ch;

        KWeight(int sr, int ch) {
            this.ch = ch;
            shelf(sb, sa, sr);
            highpass(hb, ha, sr);
            sx = new double[ch][4];
            hx = new double[ch][4];
        }

        void filter(float[] x, float[] y, int frames) {
            for (int c = 0; c < ch; c++) {
                double[] s = sx[c], h = hx[c];
                for (int i = 0; i < frames; i++) {
                    double v = x[i * ch + c];
                    double o1 = sb[0] * v + sb[1] * s[0] + sb[2] * s[1] - sa[1] * s[2] - sa[2] * s[3];
                    s[1] = s[0]; s[0] = v; s[3] = s[2]; s[2] = o1;
                    double o2 = hb[0] * o1 + hb[1] * h[0] + hb[2] * h[1] - ha[1] * h[2] - ha[2] * h[3];
                    h[1] = h[0]; h[0] = o1; h[3] = h[2]; h[2] = o2;
                    y[i * ch + c] = (float) o2;
                }
            }
        }

        void addBlock(double z) { blocks.add(z); }

        double integrated() {
            if (blocks.isEmpty()) return Double.NaN;
            double sum = 0; int n = 0;
            for (double z : blocks) {
                double l = -0.691 + 10 * Math.log10(z);
                if (l > -70) { sum += z; n++; }
            }
            if (n == 0) return Double.NaN;
            double rel = -0.691 + 10 * Math.log10(sum / n) - 10;
            double s2 = 0; int n2 = 0;
            for (double z : blocks) {
                double l = -0.691 + 10 * Math.log10(z);
                if (l > -70 && l > rel) { s2 += z; n2++; }
            }
            if (n2 == 0) return Double.NaN;
            return -0.691 + 10 * Math.log10(s2 / n2);
        }

        private static void shelf(double[] b, double[] a, int sr) {
            // ITU-R BS.1770-4 高频架式滤波器（与标准给出的 48k 系数逐位一致）
            double f0 = 1681.974450955533, G = 3.999843853973347, Q = 0.7071752369554196;
            double K = Math.tan(Math.PI * f0 / sr);
            double Vh = Math.pow(10, G / 20.0), Vb = Math.pow(Vh, 0.4996667741545416);
            double a0 = 1 + K / Q + K * K;
            b[0] = (Vh + Vb * K / Q + K * K) / a0;
            b[1] = 2 * (K * K - Vh) / a0;
            b[2] = (Vh - Vb * K / Q + K * K) / a0;
            a[1] = 2 * (K * K - 1) / a0;
            a[2] = (1 - K / Q + K * K) / a0;
            a[0] = 1;
        }

        private static void highpass(double[] b, double[] a, int sr) {
            // RLB 高通（38.14Hz，Q=0.500327）
            double f0 = 38.13547087602444, Q = 0.5003270373238773;
            double K = Math.tan(Math.PI * f0 / sr);
            double a0 = 1 + K / Q + K * K;
            b[0] = 1; b[1] = -2; b[2] = 1;
            a[1] = 2 * (K * K - 1) / a0;
            a[2] = (1 - K / Q + K * K) / a0;
            a[0] = 1;
        }
    }
    /** 400ms 块（100ms 步进）：先把 K 加权信号按 100ms 分段求均方，再 4 段合成一块。 */
    private static final class Segment {
        private final int sr, ch;
        private final int segFrames;
        private final double[] acc;
        private int pos;
        private final double[][] ring = new double[4][];
        private int ringIdx;
        private int filled;
        long totalFrames;
        private float[] kw;

        Segment(int sr, int ch) {
            this.sr = sr; this.ch = ch;
            this.segFrames = Math.max(1, (int) Math.round(sr * 0.1));
            this.acc = new double[ch];
            this.kw = new float[0];
        }

        void feed(float[] x, int frames, KWeight k, Result r) {
            if (kw.length < frames * ch) kw = new float[frames * ch];
            int done = 0;
            while (done < frames) {
                int n = Math.min(frames - done, segFrames - pos);
                float[] tmp = new float[n * ch];
                System.arraycopy(x, done * ch, tmp, 0, n * ch);
                float[] out = new float[n * ch];
                k.filter(tmp, out, n);
                for (int i = 0; i < n * ch; i++) {
                    float v = x[done * ch + i];
                    double av = Math.abs(v);
                    if (av > r.peak) r.peak = av;
                    acc[i % ch] += (double) out[i] * out[i];
                }
                pos += n;
                done += n;
                if (pos >= segFrames) {
                    double[] seg = new double[ch];
                    for (int c = 0; c < ch; c++) seg[c] = acc[c] / segFrames;
                    pushSegment(seg, k);
                    java.util.Arrays.fill(acc, 0);
                    pos = 0;
                }
            }
            totalFrames += frames;
        }

        private void pushSegment(double[] seg, KWeight k) {
            ring[ringIdx] = seg;
            ringIdx = (ringIdx + 1) % 4;
            filled = Math.min(4, filled + 1);
            if (filled == 4) {
                // 最近 4 段合成 400ms 块（75% 重叠）：块能量 = 4 段均方之和 / 4
                double z = 0;
                for (int i = 0; i < 4; i++) {
                    double[] s = ring[(ringIdx + i) % 4];
                    for (int c = 0; c < ch; c++) z += s[c];
                }
                k.addBlock(z / 4.0);
            }
        }

        void flushBlocks(KWeight k) {
            // 尾部不足 4 段时按已有段数凑一块（短文件也能给结论）
            if (filled >= 1 && filled < 4) {
                double z = 0;
                int cnt = 0;
                for (int i = 0; i < 4; i++) {
                    double[] s = ring[(ringIdx + i) % 4];
                    if (s == null) continue;
                    cnt++;
                    for (int c = 0; c < ch; c++) z += s[c];
                }
                if (cnt > 0) k.addBlock(z / cnt);
            }
        }
    }
}
