package com.kingtaooooo.m500.libcheck;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * 曲库遍历：MediaStore 索引 + 共享存储目录遍历，两路合并去重。
 * 走两路的原因：DSD/APE 这类海贝索引不到 MediaStore 里的格式，只能靠目录扫；
 * 而 Android 13+ 的分区存储又不保证目录遍历能看到所有文件，MediaStore 更权威。
 */
public class Finder {

    private static final String[] EXTS = {
            ".flac", ".wav", ".ape", ".dsf", ".dff", ".mp3", ".m4a",
            ".aac", ".ogg", ".opus", ".aiff", ".aif", ".wv", ".alac"
    };

    /** 明显不是曲库的目录，遍历时跳过（统一小写比较） */
    private static final HashSet<String> SKIP = new HashSet<String>(Arrays.asList(
            "android", "dcim", "lost.dir", "tencent", "obb", "pictures", "movies", ".thumbnails"
    ));

    public static List<String> find(Context ctx) {
        LinkedHashSet<String> all = new LinkedHashSet<String>();

        // 1) MediaStore
        Cursor c = null;
        try {
            ContentResolver cr = ctx.getContentResolver();
            c = cr.query(MediaStore.Files.getContentUri("external"),
                    new String[]{MediaStore.Files.FileColumns.DATA},
                    null, null, null);
            if (c != null) {
                while (c.moveToNext()) {
                    String p = c.getString(0);
                    if (p != null && isAudio(p)) all.add(p);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Throwable ignored) { }
        }

        // 2) 目录遍历
        try {
            File base = Environment.getExternalStorageDirectory();
            if (base != null && base.isDirectory()) walk(base, 0, all);
        } catch (Throwable ignored) {
        }

        ArrayList<String> list = new ArrayList<String>(all);
        Collections.sort(list, String.CASE_INSENSITIVE_ORDER);
        return list;
    }

    private static void walk(File dir, int depth, LinkedHashSet<String> out) {
        if (depth > 7) return;
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            String name = f.getName();
            if (f.isDirectory()) {
                if (name.startsWith(".")) continue;
                if (SKIP.contains(name.toLowerCase(Locale.ROOT))) continue;
                walk(f, depth + 1, out);
            } else if (isAudio(name)) {
                out.add(f.getAbsolutePath());
            }
        }
    }

    static boolean isAudio(String p) {
        String lower = p.toLowerCase(Locale.ROOT);
        for (String e : EXTS) if (lower.endsWith(e)) return true;
        return false;
    }
}
