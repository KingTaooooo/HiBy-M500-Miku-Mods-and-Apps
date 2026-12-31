package com.kingtaooooo.m500.cuesplit;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 整轨拆分：扫存储里的 CUE 分轨表，按表把整轨逐首写成 FLAC。
 * 只读入 CUE 与整轨文件，产物写在整轨所在目录。
 */
public class MainActivity extends Activity {

    static final int C_BG = 0xFF04161A, C_CARD = 0xFF0C2629, C_LINE = 0x3339C5BB;
    static final int C_TEXT = 0xFFE9F7F6, C_DIM = 0xFF7FA8A6, C_CYAN = 0xFF39C5BB;
    static final int C_OK = 0xFF35D07A, C_WARN = 0xFFF2A93B, C_GREY = 0xFF8B9AA3, C_BAD = 0xFFFF5C7A;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<CueParser.Album> albums = new ArrayList<>();

    private LinearLayout listBox;
    private TextView tvCount;
    private TextView tvStatus;
    private ProgressBar bar;
    private TextView btnScan, btnStop;
    private volatile boolean scanning;
    private volatile boolean splitting;
    private volatile boolean cancelFlag;

    private static final String PREFS = "split_pref";
    private static final String KEY_ROOT = "last_root";

    /* ------------------------------------------------------------------ */

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(C_BG);
        getWindow().setNavigationBarColor(C_BG);
        setContentView(buildUi());
        startScan();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!hasAllFiles() && albums.isEmpty() && !scanning) {
            startScan();
        }
    }

    /* ---------- 界面 ---------- */

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF04161A, 0xFF06232A, 0xFF04161A}));
        final int padTop = dp(26);
        final int padBottom = dp(12);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setBackground(themedHeader());
        head.setPadding(dp(20), padTop, dp(20), padBottom);
        root.addView(head, new LinearLayout.LayoutParams(-1, -2));

        TextView kicker = text(modelHead() + " · CUE SPLIT", 10, C_CYAN);
        kicker.setLetterSpacing(0.12f);
        head.addView(kicker);

        TextView title = text("整轨拆分", 26, C_TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title, lp(0, dp(6)));

        TextView sub = text("扫描存储中的 CUE 与同一目录下的整轨文件，按分轨表逐首写出 FLAC", 12, C_DIM);
        head.addView(sub, lp(0, dp(14)));

        tvCount = text("正在查找分轨表", 13, C_CYAN);
        head.addView(tvCount, lp(0, dp(10)));

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(0);
        head.addView(bar, lp(dp(10), 0, 0));

        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets ins) {
                v.setPadding(0, ins.getSystemWindowInsetTop(), 0, 0);
                return ins;
            }
        });

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(dp(20), dp(4), dp(20), dp(4));
        root.addView(btns);

        btnScan = btn("重新扫描", C_CYAN);
        btnStop = btn("停止", C_GREY);
        btns.addView(btnScan, rowLp(true));
        btns.addView(btnStop, rowLp(false));

        tvStatus = text("仅读取 CUE 与整轨文件，产物写入整轨所在目录", 11, C_DIM);
        tvStatus.setPadding(dp(20), dp(4), dp(20), dp(8));
        root.addView(tvStatus);

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setClipToPadding(false);
        sv.setPadding(dp(14), 0, dp(14), dp(12));
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        sv.addView(listBox, new ScrollView.LayoutParams(-1, -2));
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));

        btnScan.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startScan(); }
        });
        btnStop.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!splitting) {
                    toast("当前没有进行中的拆分");
                    return;
                }
                cancelFlag = true;
                btnStop.setEnabled(false);
                btnStop.setText("正在停止");
            }
        });
        return root;
    }

    private String modelHead() {
        String m = Build.MODEL == null ? "" : Build.MODEL.trim();
        String brand = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        if (m.isEmpty()) return brand;
        String[] p = m.split("_+");
        String head = p.length == 0 ? m : p[0];
        return head.isEmpty() ? m : head;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private TextView btn(String s, int color) {
        TextView b = text(s, 14, color);
        b.setGravity(Gravity.CENTER);
        b.setBackground(round(0x1A39C5BB, 0x5539C5BB, 14));
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    private LinearLayout.LayoutParams rowLp(boolean first) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(46), first ? 1.4f : 1f);
        p.setMargins(first ? 0 : dp(8), 0, 0, 0);
        return p;
    }

    private LinearLayout.LayoutParams lp(int top, int bottom) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, top, 0, bottom);
        return p;
    }

    private LinearLayout.LayoutParams lp(int top, int bottom, int unused) {
        return lp(top, bottom);
    }

    private Drawable themedHeader() {
        try {
            android.graphics.Bitmap bmp = BitmapFactory.decodeResource(getResources(), R.drawable.bg_header);
            if (bmp != null) {
                BitmapDrawable bd = new BitmapDrawable(getResources(), bmp);
                bd.setGravity(Gravity.FILL);
                GradientDrawable scrim = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[]{0xF204161A, 0xD904161A, 0x7004161A});
                GradientDrawable fade = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{0x0004161A, 0x6004161A, 0xF804161A});
                return new LayerDrawable(new Drawable[]{bd, scrim, fade});
            }
        } catch (Throwable ignored) { }
        return new ColorDrawable(C_BG);
    }

    private GradientDrawable card() {
        GradientDrawable d = new GradientDrawable();
        d.setColor(C_CARD);
        d.setCornerRadius(dp(16));
        d.setStroke(dp(1), C_LINE);
        return d;
    }

    private GradientDrawable round(int fill, int stroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(dp(1), stroke);
        return d;
    }

    private GradientDrawable pill(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(9));
        return d;
    }

    /* ---------- 权限 ---------- */

    private boolean hasAllFiles() {
        if (Build.VERSION.SDK_INT < 30) return true;
        return Environment.isExternalStorageManager();
    }

    private void askAllFiles() {
        if (Build.VERSION.SDK_INT < 30) return;
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (Exception ignored) { }
        }
        Toast.makeText(this, "授权后返回即可继续", Toast.LENGTH_SHORT).show();
    }

    /* ---------- 扫描 ---------- */

    private void startScan() {
        if (scanning) return;
        if (splitting) {
            toast("拆分正在进行，请先停止");
            return;
        }
        if (!hasAllFiles()) {
            listBox.removeAllViews();
            tvCount.setText("需要文件访问权限");
            tvStatus.setText("授予文件访问权限后才能读取 CUE 并写入分轨文件");
            LinearLayout box = emptyCard("未授予文件访问权限", "用于读取 CUE 与整轨文件，并把分轨结果写到同一目录。");
            TextView go = btn("前往授权", C_CYAN);
            go.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { askAllFiles(); }
            });
            LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(-1, dp(44));
            glp.topMargin = dp(12);
            box.addView(go, glp);
            listBox.addView(box, itemLp());
            return;
        }
        scanning = true;
        albums.clear();
        listBox.removeAllViews();
        bar.setProgress(0);
        tvCount.setText("正在查找分轨表");
        tvStatus.setText("读取 CUE 表头与整轨时长，不修改任何文件");
        new Thread(new Runnable() {
            public void run() {
                final List<File> cues = new ArrayList<>();
                for (File root : roots()) {
                    List<File> found = new ArrayList<>();
                    CueParser.findCues(root, 5, found);
                    for (File f : found) {
                        boolean dup = false;
                        for (File x : cues) if (x.getAbsolutePath().equals(f.getAbsolutePath())) dup = true;
                        if (!dup) cues.add(f);
                    }
                }
                final List<CueParser.Album> parsed = new ArrayList<>();
                for (File c : CueParser.sortByName(cues)) {
                    try {
                        CueParser.Album a = CueParser.parse(c);
                        if (a.problem == null && a.audioPath == null) a.problem = "未找到对应的整轨文件";
                        if (a.problem == null && wav24(a)) a.problem = "24 位 WAV 暂不支持，请先转为 FLAC";
                        if (a.problem == null) a.durationMs = durationOf(a.audioPath);
                        parsed.add(a);
                    } catch (Exception e) {
                        CueParser.Album a = new CueParser.Album();
                        a.cuePath = c.getAbsolutePath();
                        a.title = c.getName();
                        a.problem = "分轨表无法解析";
                        parsed.add(a);
                    }
                }
                ui.post(new Runnable() {
                    public void run() {
                        albums.clear();
                        albums.addAll(parsed);
                        scanning = false;
                        render();
                    }
                });
            }
        }).start();
    }

    private List<File> roots() {
        List<File> out = new ArrayList<>();
        File primary = Environment.getExternalStorageDirectory();
        if (primary != null) out.add(primary);
        try {
            File[] dirs = getExternalFilesDirs(null);
            if (dirs != null) {
                for (File d : dirs) {
                    if (d == null) continue;
                    File p = d;
                    for (int i = 0; i < 4 && p != null; i++) p = p.getParentFile();
                    if (p != null && p.isDirectory()) {
                        boolean dup = false;
                        for (File x : out) if (x.getAbsolutePath().equals(p.getAbsolutePath())) dup = true;
                        if (!dup) out.add(p);
                    }
                }
            }
        } catch (Exception ignored) { }
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        String extra = sp.getString(KEY_ROOT, null);
        if (!TextUtils.isEmpty(extra)) {
            File f = new File(extra);
            if (f.isDirectory()) out.add(f);
        }
        return out;
    }

    private long durationOf(String path) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(path);
            String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return d == null ? 0 : Long.parseLong(d);
        } catch (Exception e) {
            return 0;
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    /* ---------- 列表 ---------- */

    private LinearLayout.LayoutParams itemLp() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, dp(5), 0, dp(5));
        return p;
    }

    /** 一段说明卡：标题 + 一句正文，用来放空状态与权限引导 */
    private LinearLayout emptyCard(String title, String body) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(card());
        box.setPadding(dp(14), dp(12), dp(14), dp(12));

        TextView t = text(title, 14, C_TEXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(t);

        TextView d = text(body, 12, C_DIM);
        d.setLineSpacing(dp(3), 1f);
        box.addView(d, lp(dp(8), 0));
        return box;
    }

    private TextView tagOf(boolean ok, String s) {
        TextView tag = text(s, 11, ok ? C_BG : C_BG);
        tag.setPadding(dp(9), dp(3), dp(9), dp(3));
        tag.setBackground(pill(ok ? C_OK : C_WARN));
        return tag;
    }

    private void render() {
        listBox.removeAllViews();
        if (albums.isEmpty()) {
            tvCount.setText("未找到分轨表");
            tvStatus.setText("请将 CUE 与对应的整轨文件放在同一目录后重新扫描");
            listBox.addView(emptyCard("没有找到分轨表",
                    "未在存储中找到 CUE 分轨表文件。把 CUE 与同名整轨放在同一目录后重新扫描即可。"),
                    itemLp());
            return;
        }
        int ready = 0;
        for (CueParser.Album a : albums) if (a.problem == null) ready++;
        tvCount.setText("已找到 " + albums.size() + " 张分轨表，其中 " + ready + " 张可拆分");
        tvStatus.setText("点卡片查看曲目并开始拆分，产物写入整轨所在目录");

        for (final CueParser.Album a : albums) {
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setBackground(card());
            box.setPadding(dp(14), dp(12), dp(14), dp(12));

            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            box.addView(top);

            TextView name = text(a.title == null ? "未命名专辑" : a.title, 14, C_TEXT);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            top.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));

            TextView tag = tagOf(a.problem == null, a.problem == null ? "可拆分" : "无法读取");
            if (a.problem != null) tag.setBackground(pill(C_WARN));
            top.addView(tag, new LinearLayout.LayoutParams(-2, -2));

            TextView meta = text("", 11, C_DIM);
            meta.setPadding(0, dp(6), 0, 0);
            if (a.problem != null) {
                meta.setText("无法读取：" + a.problem);
                meta.setTextColor(C_WARN);
            } else {
                meta.setText(a.tracks.size() + " 首 · " + fmtDur(a.durationMs)
                        + " · " + srcTag(a) + " · " + shortPath(a.cuePath));
            }
            box.addView(meta);

            if (a.problem == null) {
                box.setClickable(true);
                box.setFocusable(true);
                box.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) { showAlbum(a); }
                });
            }
            listBox.addView(box, itemLp());
        }
    }

    private String shortPath(String p) {
        if (p == null) return "";
        return p.replace("/storage/emulated/0/", "").replace("/storage/", "");
    }

    private boolean wav24(CueParser.Album a) {
        String n = a.audioPath.toLowerCase(Locale.ROOT);
        return (n.endsWith(".wav") || n.endsWith(".wave")) && Probe.bitDepth(a.audioPath) >= 24;
    }

    private String srcTag(CueParser.Album a) {
        int bits = Probe.bitDepth(a.audioPath);
        String n = a.audioPath == null ? "" : a.audioPath.toLowerCase(Locale.ROOT);
        String fmt = n.endsWith(".flac") ? "FLAC" : (n.endsWith(".wav") ? "WAV" : "音频");
        if (bits == 24) return fmt + " 24 位";
        if (bits == 16) return fmt + " 16 位";
        return fmt;
    }

    private String fmtDur(long ms) {
        if (ms <= 0) return "时长未知";
        long s = ms / 1000;
        return String.format(Locale.ROOT, "%d 分 %02d 秒", s / 60, s % 60);
    }

    private String fmtMs(long ms) {
        long s = ms / 1000;
        return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    private void showAlbum(final CueParser.Album a) {
        final Dialog dlg = new Dialog(this);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(round(0xFF0C2629, 0x6639C5BB, 18));
        box.setPadding(dp(16), dp(14), dp(16), dp(12));

        TextView head = text(a.title == null ? "未命名专辑" : a.title, 15, C_TEXT);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(head);

        TextView subh = text(a.tracks.size() + " 首 · " + fmtDur(a.durationMs), 11, C_DIM);
        box.addView(subh, lp(dp(5), 0));

        ScrollView sc = new ScrollView(this);
        LinearLayout lines = new LinearLayout(this);
        lines.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < a.tracks.size(); i++) {
            CueParser.Track t = a.tracks.get(i);
            TextView row = text(String.format(Locale.ROOT, "%02d  %s", t.num,
                    t.title == null ? "未命名" : t.title), 12, C_TEXT);
            row.setSingleLine(true);
            row.setEllipsize(TextUtils.TruncateAt.END);
            String start = fmtMs(t.startMs);
            String len = (t.endMs > 0 && t.endMs > t.startMs) ? fmtMs(t.endMs - t.startMs) : "至末尾";
            TextView row2 = text(start + " · " + len, 11, C_DIM);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.topMargin = dp(7);
            lines.addView(row, rlp);
            lines.addView(row2, new LinearLayout.LayoutParams(-1, -2));
        }
        sc.addView(lines, new ViewGroup.LayoutParams(-1, -2));
        final int maxH = dp(300);
        box.addView(sc, lp(dp(10), 0));

        final ScrollView scf = sc;
        sc.post(new Runnable() {
            public void run() {
                int h = lines.getHeight();
                ViewGroup.LayoutParams lp = scf.getLayoutParams();
                lp.height = (h > 0 && h < maxH) ? h : maxH;
                scf.setLayoutParams(lp);
            }
        });

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        box.addView(btns, lp(dp(12), 0));

        TextView cancel = btn("取消", C_GREY);
        TextView go = btn("开始拆分", C_CYAN);
        btns.addView(cancel, rowLp(true));
        btns.addView(go, rowLp(false));
        cancel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { dlg.dismiss(); }
        });
        go.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dlg.dismiss();
                doSplit(a);
            }
        });

        dlg.setContentView(box);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0x00000000));
            w.setDimAmount(0.6f);
        }
        dlg.show();
        if (w != null) {
            w.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.9f), -2);
        }
    }

    /* ---------- 拆分 ---------- */

    private void doSplit(final CueParser.Album a) {
        if (splitting) return;
        splitting = true;
        cancelFlag = false;
        bar.setProgress(0);
        btnStop.setText("停止");
        btnStop.setEnabled(true);
        btnStop.setTextColor(C_CYAN);
        btnScan.setEnabled(false);
        btnScan.setAlpha(0.5f);
        tvCount.setText("正在拆分 " + a.title);
        tvStatus.setText("正在准备");

        final File outDir = makeOutDir(a);
        new Thread(new Runnable() {
            public void run() {
                Splitter.Outcome r = null;
                String err = null;
                try {
                    r = Splitter.split(a, outDir, new Splitter.Callback() {
                        public void onProgress(final int done, final int total, final String text) {
                            ui.post(new Runnable() {
                                public void run() {
                                    if (total > 0) bar.setProgress((int) (done * 100L / total));
                                    tvCount.setText("正在拆分 " + done + " / " + total);
                                    tvStatus.setText(text);
                                }
                            });
                        }
                        public boolean isCanceled() { return cancelFlag; }
                    });
                } catch (final Exception e) {
                    err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                }
                Verify.Report vrep = null;
                if (r != null && !r.canceled && err == null) {
                    long[] expect = new long[a.tracks.size()];
                    for (int i = 0; i < a.tracks.size(); i++) {
                        long s = a.tracks.get(i).startMs;
                        long e = (i + 1 < a.tracks.size()) ? a.tracks.get(i + 1).startMs : a.durationMs;
                        expect[i] = Math.max(0, e - s);
                    }
                    try { vrep = Verify.run(outDir, expect); } catch (Exception ignored) { }
                }
                final Verify.Report vres = vrep;
                final Splitter.Outcome res = r;
                final String error = err;
                ui.post(new Runnable() {
                    public void run() {
                        splitting = false;
                        cancelFlag = false;
                        btnScan.setEnabled(true);
                        btnScan.setAlpha(1f);
                        btnStop.setText("停止");
                        btnStop.setEnabled(true);
                        btnStop.setTextColor(C_GREY);
                        if (error != null) {
                            tvCount.setText("拆分未完成");
                            tvStatus.setText(error);
                            writeLog("失败 " + a.title + " 原因 " + error);
                        } else if (res != null && res.canceled) {
                            tvCount.setText("已停止拆分");
                            tvStatus.setText("已完成 " + res.ok + " 首，产物保留在 " + shortPath(res.dir));
                            writeLog("已停止 " + a.title + " 已完成 " + res.ok + " 首");
                        } else if (res != null) {
                            bar.setProgress(100);
                            tvCount.setText("已生成 " + res.ok + " 首，" + res.message);
                            tvStatus.setText(vres == null ? "产物在 " + shortPath(res.dir)
                                    : vres.summary + (vres.issues.isEmpty() ? "" : "，" + vres.issues.get(0)));
                            writeLog("完成 " + a.title + " " + res.ok + " 首 → " + res.dir + " " + res.message
                                    + (vres == null ? "" : "；" + vres.summary
                                    + (vres.issues.isEmpty() ? "" : "，问题：" + TextUtils.join("；", vres.issues))));
                        }
                    }
                });
            }
        }).start();
    }

    private File makeOutDir(CueParser.Album a) {
        File dir = new File(a.cuePath).getParentFile();
        String base = a.title == null ? "分轨" : a.title.trim();
        base = base.replaceAll("[\\\\/:*?\"<>|]", "_");
        File out = new File(dir, base);
        int n = 2;
        while (out.exists()) out = new File(dir, base + " (" + n++ + ")");
        return out;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void writeLog(String line) {
        try {
            String ts = new SimpleDateFormat("MM-dd HH:mm", Locale.ROOT).format(new Date());
            File f = new File(getFilesDir(), "split.log");
            FileOutputStream fo = new FileOutputStream(f, true);
            OutputStreamWriter w = new OutputStreamWriter(fo, "UTF-8");
            w.write(ts + "\t" + line + "\n");
            w.close();
        } catch (Exception ignored) { }
    }
}
