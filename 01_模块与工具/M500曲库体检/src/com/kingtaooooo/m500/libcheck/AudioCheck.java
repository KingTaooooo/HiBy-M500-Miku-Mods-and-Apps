package com.kingtaooooo.m500.libcheck;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

/**
 * 单文件只读体检：解一小段 → 加窗 FFT → 判断高频是否被硬截止。
 * 全程不改文件、不写标签、不碰播放链路。
 *
 * 判据分三层：
 *  L1 容器/编码声明的采样率与位深（FLAC STREAMINFO、WAV fmt，读不到退回 MediaFormat）；
 *  L2 频谱最高能量频率（cutoff）：从奈奎斯特往下找第一段连续高于峰值 -75dB 的bin；
 *  L3 截止处的台阶高度（edge）：截止带下方均值减上方均值，>=25dB 视为硬截止。
 */
public class AudioCheck {

    public static class Result {
        public int verdict = MainActivity.V_UNKNOWN;
        public String claim = "";
        public String detail = "";
        public int cutoffHz = 0;
        public int edgeDb = 0;
    }

    private static final int N = 8192;          // FFT 点数
    private static final int MAX_BLOCKS = 24;   // 最多累积多少段（约 24×0.19s@44.1k）
    private static final long BUDGET_MS = 9000; // 单文件时间预算

    public static Result check(String path) {
        Result r = new Result();
        String ext = ext(path);
        int[] hdr = headerClaim(path, ext);      // [采样率, 位深]，读不到为 0
        MediaExtractor ex = null;
        MediaCodec dec = null;
        try {
            ex = new MediaExtractor();
            ex.setDataSource(path);
            int ti = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("audio/")) { ti = i; fmt = f; break; }
            }
            if (ti < 0 || fmt == null) {
                r.claim = claimText(ext, hdr[0], hdr[1]);
                r.detail = "文件中不含音频轨";
                r.verdict = MainActivity.V_UNSUP;
                return r;
            }
            String mime = fmt.getString(MediaFormat.KEY_MIME);
            int fs = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : hdr[0];
            int bits = hdr[1];
            try {
                // 部分解码器会给出 bits-per-sample（MediaFormat 里没有公开常量，只能按 key 名取）
                if (fmt.containsKey("bits-per-sample")) bits = fmt.getInteger("bits-per-sample");
            } catch (Throwable ignored) {
            }
            int ch = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            if (hdr[0] > 0) fs = hdr[0];
            if (hdr[1] > 0) bits = hdr[1];
            r.claim = claimText(ext, fs, bits);
            if (fs <= 0) {
                r.detail = "未能读取采样率";
                r.verdict = MainActivity.V_UNKNOWN;
                return r;
            }

            ex.selectTrack(ti);
            if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                long d = fmt.getLong(MediaFormat.KEY_DURATION);
                if (d > 3000000L) ex.seekTo(d * 2 / 5, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
            }

            dec = MediaCodec.createDecoderByType(mime);
            dec.configure(fmt, null, null, 0);
            dec.start();

            final long t0 = System.currentTimeMillis();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            double[] win = hanning(N);
            double[] acc = new double[N / 2];
            float[] frame = new float[N];
            int fill = 0, blocks = 0, outCh = ch, pcmEnc = AudioFormat.ENCODING_PCM_16BIT;
            boolean eos = false;

            while (!eos && blocks < MAX_BLOCKS && System.currentTimeMillis() - t0 < BUDGET_MS) {
                int inIdx = dec.dequeueInputBuffer(4000);
                if (inIdx >= 0) {
                    ByteBuffer ib = dec.getInputBuffer(inIdx);
                    int sz = ib == null ? -1 : ex.readSampleData(ib, 0);
                    if (sz < 0) {
                        dec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        eos = true;
                    } else {
                        dec.queueInputBuffer(inIdx, 0, sz, ex.getSampleTime(), 0);
                        ex.advance();
                    }
                }
                int outIdx = dec.dequeueOutputBuffer(info, 4000);
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = dec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) outCh = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) pcmEnc = of.getInteger(MediaFormat.KEY_PCM_ENCODING);
                } else if (outIdx >= 0) {
                    if (info.size > 0) {
                        ByteBuffer ob = dec.getOutputBuffer(outIdx);
                        if (ob != null) {
                            ob.position(info.offset);
                            ob.limit(info.offset + info.size);
                            ob.order(ByteOrder.LITTLE_ENDIAN);
                            if (outCh < 1) outCh = 1;
                            if (pcmEnc == AudioFormat.ENCODING_PCM_FLOAT) {
                                int n = info.size / 4;
                                for (int i = 0; i + outCh <= n; i += outCh) {
                                    float s = 0;
                                    for (int c = 0; c < outCh; c++) s += ob.getFloat();
                                    frame[fill++] = s / outCh;
                                    if (fill == N) { fftPower(frame, win, acc); blocks++; fill = 0; if (blocks >= MAX_BLOCKS) break; }
                                }
                            } else {
                                int n = info.size / 2;
                                for (int i = 0; i + outCh <= n; i += outCh) {
                                    float s = 0;
                                    for (int c = 0; c < outCh; c++) s += ob.getShort();
                                    frame[fill++] = s / (outCh * 32768f);
                                    if (fill == N) { fftPower(frame, win, acc); blocks++; fill = 0; if (blocks >= MAX_BLOCKS) break; }
                                }
                            }
                        }
                    }
                    dec.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) eos = true;
                }
            }

            if (blocks < 2) {
                r.detail = "样本不足，无法分析（文件太短或解码失败）";
                r.verdict = MainActivity.V_UNKNOWN;
                return r;
            }
            return judge(r, acc, blocks, fs);
        } catch (Throwable t) {
            r.verdict = MainActivity.V_UNSUP;
            if (r.claim.isEmpty()) r.claim = claimText(ext, hdr[0], hdr[1]);
            r.detail = "本机解码器无法解析（" + shortReason(t) + "）";
            return r;
        } finally {
            try { if (dec != null) { dec.stop(); dec.release(); } } catch (Throwable ignored) { }
            try { if (ex != null) ex.release(); } catch (Throwable ignored) { }
        }
    }

    /* ---------- 频谱判定 ---------- */

    private static Result judge(Result r, double[] acc, int blocks, int fs) {
        int half = N / 2;
        double[] db = new double[half];
        double peak = -200;
        int peakBin = 0;
        for (int i = 1; i < half; i++) {
            db[i] = 10 * Math.log10(acc[i] / blocks / (N * N / 4.0) + 1e-24);
            if (i * fs / N >= 1000 && db[i] > peak) { peak = db[i]; peakBin = i; }
        }
        if (peak < -110) {
            r.detail = "整段几乎无声，无法判定";
            r.verdict = MainActivity.V_UNKNOWN;
            return r;
        }

        double binHz = (double) fs / N;
        int from = (int) Math.max(8, 12000 / binHz);          // 只找 12kHz 以上
        int to = (int) (half * 0.985);
        int cut = -1;
        for (int i = to; i > from + 2; i--) {
            if (db[i] > peak - 75 && db[i - 1] > peak - 80 && db[i - 2] > peak - 85) { cut = i; break; }
        }
        if (cut < 0) {
            r.detail = "12kHz 以上无可测能量（录音本身高频不足），无法判定";
            r.verdict = MainActivity.V_UNKNOWN;
            return r;
        }
        double cutoffHz = cut * binHz;
        r.cutoffHz = (int) Math.round(cutoffHz);

        double nyq = fs / 2.0;
        double ratio = cutoffHz / nyq;
        String cutTxt = String.format(Locale.CHINA, "%.1fkHz", cutoffHz / 1000.0);

        // 截止已经贴到奈奎斯特：上方没频段可比，直接算正常（不能拿空的对比带算出巨大的假台阶）
        if (ratio >= 0.94) {
            r.edgeDb = 0;
            r.verdict = MainActivity.V_OK;
            r.detail = "高频延伸到 " + cutTxt + "，无硬截止（奈奎斯特 "
                    + String.format(Locale.CHINA, "%.1fkHz", nyq / 1000.0) + "）";
            if (peakBin <= 1) r.verdict = MainActivity.V_UNKNOWN;
            return r;
        }

        int loA = Math.max(2, (int) (cut * 0.82)), loB = Math.max(3, (int) (cut * 0.97));
        int hiA = (int) (cut * 1.03), hiB = (int) Math.min(half - 2, cut * 1.30);
        if (hiB <= hiA + 1) {
            r.verdict = MainActivity.V_UNKNOWN;
            r.detail = "高频到 " + cutTxt + " 后已到奈奎斯特，频段太窄，不下结论";
            return r;
        }
        double lo = avg(db, loA, loB), hi = avg(db, hiA, hiB);
        double edge = lo - hi;
        r.edgeDb = (int) Math.round(edge);
        String edgeTxt = String.valueOf(r.edgeDb);

        if (edge >= 25 && hi < peak - 55) {
            r.verdict = MainActivity.V_SUSPECT;
            r.detail = "高频在 " + cutTxt + " 处陡降 " + edgeTxt + "dB，截止以上几乎只剩底噪"
                    + (fs >= 88200 && cutoffHz < 24000
                    ? "；声明 " + (fs / 1000) + "kHz 但内容只到 " + cutTxt + "，属升采样迹象" : "");
        } else {
            r.verdict = MainActivity.V_UNKNOWN;
            r.detail = "高频到 " + cutTxt + " 后缓降（台阶仅 " + edgeTxt + "dB），无硬截止，不下结论";
        }
        if (peakBin <= 1) r.verdict = MainActivity.V_UNKNOWN;
        return r;
    }

    private static double avg(double[] a, int from, int to) {
        if (to <= from) return -200;
        double s = 0;
        for (int i = from; i <= to; i++) s += a[i];
        return s / (to - from + 1);
    }

    private static double[] hanning(int n) {
        double[] w = new double[n];
        for (int i = 0; i < n; i++) w[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (n - 1));
        return w;
    }

    /** 原位基 2 FFT，累加功率谱（省掉每次分配） */
    private static void fftPower(float[] frame, double[] win, double[] acc) {
        double[] re = new double[N];
        double[] im = new double[N];
        for (int i = 0; i < N; i++) re[i] = frame[i] * win[i];
        int j = 0;
        for (int i = 1; i < N; i++) {
            int bit = N >> 1;
            while ((j & bit) != 0) { j ^= bit; bit >>= 1; }
            j |= bit;
            if (i < j) {
                double t = re[i]; re[i] = re[j]; re[j] = t;
            }
        }
        for (int len = 2; len <= N; len <<= 1) {
            double ang = -2 * Math.PI / len;
            double wr = Math.cos(ang), wi = Math.sin(ang);
            for (int i = 0; i < N; i += len) {
                double cr = 1, ci = 0;
                for (int k = 0; k < len / 2; k++) {
                    int a = i + k, b = i + k + len / 2;
                    double tr = re[b] * cr - im[b] * ci;
                    double ti = re[b] * ci + im[b] * cr;
                    re[b] = re[a] - tr; im[b] = im[a] - ti;
                    re[a] += tr; im[a] += ti;
                    double ncr = cr * wr - ci * wi;
                    ci = cr * wi + ci * wr;
                    cr = ncr;
                }
            }
        }
        for (int i = 0; i < N / 2; i++) acc[i] += re[i] * re[i] + im[i] * im[i];
    }

    /* ---------- 容器头里的声明值 ---------- */

    /** 返回 [采样率, 位深]，读不到给 0 */
    private static int[] headerClaim(String path, String ext) {
        int[] r = new int[]{0, 0};
        RandomAccessFile f = null;
        try {
            f = new RandomAccessFile(path, "r");
            byte[] head = new byte[64 * 1024];
            int n = f.read(head);
            if (n <= 0) return r;
            if ("flac".equals(ext) && n > 42 && head[0] == 'f' && head[1] == 'L' && head[2] == 'a' && head[3] == 'C') {
                // fLaC(4) + 块头(4) + STREAMINFO：采样率/声道/位深/总样本数在 STREAMINFO 内 10..17 字节，即文件偏移 18..25
                long v = 0;
                for (int i = 18; i < 26; i++) v = (v << 8) | (head[i] & 0xFFL);
                int fs = (int) ((v >>> 44) & 0xFFFFFL);
                int bits = (int) (((v >>> 36) & 0x1FL) + 1);
                r[0] = fs; r[1] = bits;
            } else if ("wav".equals(ext) && n > 44) {
                int pos = 12;
                while (pos + 8 < n) {
                    String id = new String(head, pos, 4, "US-ASCII");
                    int len = ((head[pos + 4] & 0xFF)) | ((head[pos + 5] & 0xFF) << 8)
                            | ((head[pos + 6] & 0xFF) << 16) | ((head[pos + 7] & 0xFF) << 24);
                    if ("fmt ".equals(id) && pos + 24 < n) {
                        r[1] = ((head[pos + 22] & 0xFF)) | ((head[pos + 23] & 0xFF) << 8);
                        r[0] = ((head[pos + 12] & 0xFF)) | ((head[pos + 13] & 0xFF) << 8)
                                | ((head[pos + 14] & 0xFF) << 16) | ((head[pos + 15] & 0xFF) << 24);
                        break;
                    }
                    if (len <= 0) break;
                    pos += 8 + len + (len & 1);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try { if (f != null) f.close(); } catch (Throwable ignored) { }
        }
        return r;
    }

    static String claimText(String ext, int fs, int bits) {
        StringBuilder sb = new StringBuilder(label(ext));
        if (bits > 0) sb.append(' ').append(bits).append("bit");
        if (fs > 0) sb.append('/').append(fs % 1000 == 0 ? (fs / 1000) + "kHz" : String.format(Locale.CHINA, "%.1fkHz", fs / 1000.0));
        return sb.toString();
    }

    static String label(String ext) {
        if ("flac".equals(ext)) return "FLAC";
        if ("wav".equals(ext)) return "WAV";
        if ("ape".equals(ext)) return "APE";
        if ("dsf".equals(ext) || "dff".equals(ext) || "dsd".equals(ext)) return "DSD";
        if ("mp3".equals(ext)) return "MP3";
        if ("m4a".equals(ext) || "aac".equals(ext)) return "AAC";
        if ("ogg".equals(ext) || "opus".equals(ext)) return "OGG";
        if ("aiff".equals(ext) || "aif".equals(ext)) return "AIFF";
        return "音频";
    }

    static String ext(String path) {
        int dot = path.lastIndexOf('.');
        return dot < 0 ? "" : path.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String shortReason(Throwable t) {
        String m = t.getClass().getSimpleName();
        String s = t.getMessage();
        return s == null || s.isEmpty() ? m : m + " " + s;
    }
}
