package com.kingtaooooo.m500.cuesplit;

import java.io.File;
import java.io.FileFilter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** CUE 分轨表解析：支持 FILE / TRACK / TITLE / PERFORMER / INDEX 00|01 / REM DATE|GENRE / ISRC。 */
public final class CueParser {

    public static final class Track {
        public int num;
        public String title;
        public String performer;
        public String isrc;
        public long startMs;
        public long endMs;
        public String fileTitle;
    }

    public static final class Album {
        public String cuePath;
        public String audioPath;
        public String title;
        public String performer;
        public String date;
        public String genre;
        public long durationMs;
        public String problem;
        public final List<Track> tracks = new ArrayList<>();
        public final List<String> files = new ArrayList<>();
    }

    private CueParser() {}

    private static final Pattern P_FILE = Pattern.compile("^FILE\\s+(.+?)\\s+(\\w+)?\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern P_TRACK = Pattern.compile("^TRACK\\s+(\\d+)\\s+(\\w+)\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern P_KEY = Pattern.compile("^([A-Za-z]+)\\s+(.*)$");
    private static final Pattern P_INDEX = Pattern.compile("^INDEX\\s+(\\d+)\\s+(\\d+):(\\d+):(\\d+)\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern P_REM = Pattern.compile("^REM\\s+(\\w+)\\s+(.*)$", Pattern.CASE_INSENSITIVE);

    public static String readText(File f) throws IOException {
        byte[] raw = Files.readAllBytes(f.toPath());
        int off = 0;
        if (raw.length >= 3 && (raw[0] & 0xFF) == 0xEF && (raw[1] & 0xFF) == 0xBB && (raw[2] & 0xFF) == 0xBF) off = 3;
        ByteBuffer buf = ByteBuffer.wrap(raw, off, raw.length - off);
        try {
            CharsetDecoder d = Charset.forName("UTF-8").newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return d.decode(buf).toString();
        } catch (CharacterCodingException e) {
            return new String(raw, off, raw.length - off, Charset.forName("GBK"));
        }
    }

    private static String unquote(String s) {
        s = s.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length() - 1);
        return s.trim();
    }

    /** 解析单个 CUE；只做文本层面的事，音频文件是否存在、多长由调用方补。 */
    public static Album parse(File cue) throws IOException {
        Album a = new Album();
        a.cuePath = cue.getAbsolutePath();
        String text = readText(cue);
        Track cur = null;
        int index = 0;
        for (String rawLine : text.split("\r?\n")) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;
            index++;

            Matcher mf = P_FILE.matcher(line);
            if (mf.matches()) {
                a.audioPath = resolveAudio(cue.getParentFile(), unquote(mf.group(1)));
                if (a.audioPath != null) a.files.add(a.audioPath);
                continue;
            }
            Matcher mt = P_TRACK.matcher(line);
            if (mt.matches()) {
                cur = new Track();
                cur.num = Integer.parseInt(mt.group(1));
                cur.startMs = -1;
                cur.endMs = -1;
                a.tracks.add(cur);
                continue;
            }
            Matcher mi = P_INDEX.matcher(line);
            if (mi.matches() && cur != null) {
                int idxNo = Integer.parseInt(mi.group(1));
                long ms = (Long.parseLong(mi.group(2)) * 60L + Long.parseLong(mi.group(3))) * 1000L
                        + (Long.parseLong(mi.group(4)) * 1000L) / 75L;
                if (idxNo == 1) {
                    if (cur.startMs < 0) cur.startMs = ms;
                } else if (idxNo == 0) {
                    if (cur.startMs < 0) cur.startMs = ms; // 只有 INDEX 00 时按它起
                }
                continue;
            }
            Matcher mr = P_REM.matcher(line);
            if (mr.matches()) {
                String k = mr.group(1).toUpperCase();
                String v = unquote(mr.group(2));
                if (k.equals("DATE")) a.date = v;
                else if (k.equals("GENRE")) a.genre = v;
                continue;
            }
            Matcher mk = P_KEY.matcher(line);
            if (mk.matches()) {
                String k = mk.group(1).toUpperCase();
                String v = unquote(mk.group(2));
                if (k.equals("TITLE")) {
                    if (cur == null) a.title = v; else cur.title = v;
                } else if (k.equals("PERFORMER")) {
                    if (cur == null) a.performer = v; else cur.performer = v;
                } else if (k.equals("ISRC")) {
                    if (cur != null) cur.isrc = v;
                }
                continue;
            }
        }

        // 补齐起止：起点缺失的轨道沿用上一轨终点；终点取下一轨起点
        long last = 0;
        for (Track t : a.tracks) {
            if (t.startMs < 0) t.startMs = last;
            last = t.startMs;
        }
        for (int i = 0; i < a.tracks.size(); i++) {
            Track t = a.tracks.get(i);
            t.endMs = (i + 1 < a.tracks.size()) ? a.tracks.get(i + 1).startMs : -1;
        }
        if (a.title == null || a.title.isEmpty()) a.title = stripExt(cue.getName());
        if (a.audioPath == null) a.problem = "分轨表未指定音频文件";
        java.util.LinkedHashSet<String> uniq = new java.util.LinkedHashSet<>(a.files);
        if (uniq.size() > 1) a.problem = "分轨表引用了 " + uniq.size() + " 个音频文件，暂不支持";
        return a;
    }

    private static String stripExt(String name) {
        int i = name.lastIndexOf('.');
        return i > 0 ? name.substring(0, i) : name;
    }

    /** CUE 里的 FILE 名可能与实际大小写/扩展名不同，做几层回退找真实文件。 */
    public static String resolveAudio(File dir, String name) {
        File f = new File(dir, name);
        if (f.isFile()) return f.getAbsolutePath();
        String base = stripExt(name);
        String[] exts = {".flac", ".wav", ".ape", ".wv", ".tak", ".mp3", ".m4a", ".aiff", ".aif", ".dsf", ".dff"};
        for (String e : exts) {
            File g = new File(dir, base + e);
            if (g.isFile()) return g.getAbsolutePath();
        }
        File[] all = dir.listFiles();
        if (all != null) {
            for (File g : all) {
                if (stripExt(g.getName()).equalsIgnoreCase(base) && g.isFile()) return g.getAbsolutePath();
            }
            for (File g : all) {
                if (g.isFile() && g.getName().toLowerCase().endsWith(".flac")) {
                    for (String e : exts) if (g.getName().equalsIgnoreCase(base + e)) return g.getAbsolutePath();
                }
            }
        }
        return null;
    }

    /** 递归找 CUE（深度受限，跳过隐藏目录）。 */
    public static void findCues(File root, int depth, List<File> out) {
        File[] list = root.listFiles();
        if (list == null) return;
        for (File f : list) {
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (f.isDirectory()) {
                if (depth > 1) findCues(f, depth - 1, out);
            } else if (n.toLowerCase().endsWith(".cue")) {
                out.add(f);
            }
        }
    }

    public static List<File> sortByName(List<File> in) {
        File[] arr = in.toArray(new File[0]);
        Arrays.sort(arr, new Comparator<File>() {
            public int compare(File x, File y) { return x.getName().compareToIgnoreCase(y.getName()); }
        });
        return new ArrayList<>(Arrays.asList(arr));
    }
}
