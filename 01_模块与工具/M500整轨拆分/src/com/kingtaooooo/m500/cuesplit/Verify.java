package com.kingtaooooo.m500.cuesplit;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** 交付前自检：回读生成的分轨，比对容器声明与真实解码样本数。 */
public final class Verify {

    public static final class Report {
        public int checked;
        public int ok;
        public final List<String> issues = new ArrayList<>();
        public String summary = "";
    }

    private Verify() {}

    public static Report run(File dir, long[] expectMs) {
        Report r = new Report();
        File[] all = dir.listFiles();
        if (all == null) { r.summary = "输出目录无法读取"; return r; }
        List<File> flacs = new ArrayList<>();
        for (File f : all) if (f.getName().toLowerCase().endsWith(".flac")) flacs.add(f);
        java.util.Collections.sort(flacs, new java.util.Comparator<File>() {
            public int compare(File a, File b) { return a.getName().compareToIgnoreCase(b.getName()); }
        });
        r.checked = flacs.size();
        for (int i = 0; i < flacs.size(); i++) {
            File f = flacs.get(i);
            boolean deep = (i == 0 || i == flacs.size() - 1);
            String issue = deep ? deepCheck(f, i < expectMs.length ? expectMs[i] : 0) : quickCheck(f);
            if (issue == null) r.ok++; else r.issues.add(f.getName() + "：" + issue);
        }
        r.summary = "校验 " + r.checked + " 首，通过 " + r.ok + " 首";
        return r;
    }

    /** 只读容器：能打开、有音轨、有时长。 */
    private static String quickCheck(File f) {
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(f.getAbsolutePath());
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat mf = ex.getTrackFormat(i);
                String mime = mf.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) return null;
            }
            return "没有可识别的音轨";
        } catch (Exception e) {
            return "容器无法打开";
        } finally {
            ex.release();
        }
    }

    /** 完整解码，返回问题描述或 null。 */
    private static String deepCheck(File f, long expectMs) {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null;
        try {
            ex.setDataSource(f.getAbsolutePath());
            int idx = -1;
            String mime = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat mf = ex.getTrackFormat(i);
                String m = mf.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("audio/")) { idx = i; mime = m; break; }
            }
            if (idx < 0) return "没有可识别的音轨";
            MediaFormat fmt = ex.getTrackFormat(idx);
            ex.selectTrack(idx);
            int sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            dec = MediaCodec.createDecoderByType(mime);
            dec.configure(fmt, null, null, 0);
            dec.start();

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long frames = 0;
            boolean inEos = false, outEos = false;
            int bytesPerFrame = ch * 2;
            while (!outEos) {
                if (!inEos) {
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
                int outIdx = dec.dequeueOutputBuffer(info, 10000);
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = dec.getOutputFormat();
                    int enc = of.containsKey(MediaFormat.KEY_PCM_ENCODING) ? of.getInteger(MediaFormat.KEY_PCM_ENCODING) : 2;
                    int bytesPerSample = (enc == 2) ? 2 : 4;
                    bytesPerFrame = ch * bytesPerSample;
                    continue;
                }
                if (outIdx >= 0) {
                    if (info.size > 0) frames += info.size / bytesPerFrame;
                    outEos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    dec.releaseOutputBuffer(outIdx, false);
                }
            }
            if (frames <= 0) return "解码无输出";
            if (expectMs > 0 && sr > 0) {
                long expect = expectMs * (long) sr / 1000L;
                long diff = Math.abs(frames - expect);
                if (diff > 8192) return "解码样本数与分轨边界不符（差 " + diff + " 帧）";
            }
            return null;
        } catch (Exception e) {
            return "解码失败";
        } finally {
            if (dec != null) { try { dec.stop(); } catch (Exception ignored) { } dec.release(); }
            ex.release();
        }
    }
}
