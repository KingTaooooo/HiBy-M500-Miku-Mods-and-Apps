package com.kingtaooooo.m500.r128;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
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
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends Activity {

    /** ReplayGain 2.0 参考响度。 */
    private static final double TARGET_LUFS = -18.0;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<File> tracks = new ArrayList<>();
    private final Map<String, double[]> cache = new HashMap<>();   // path -> {lufs, peak, length, mtime}
    private final Map<String, FlacTags.Info> infos = new HashMap<>();
    private final Map<String, TextView> rowLines = new HashMap<>();
    private final Map<String, View> rowDots = new HashMap<>();
    private LinearLayout listBox;
    private TextView statusLine;
    private Button btnAnalyze, btnWrite, btnClear;
    private volatile boolean busy;

    @Override
    protected void onCreate(Bundle s) {
        super.onCreate(s);
        buildUi();
        loadCache();
        if (!hasStorage()) {
            new AlertDialog.Builder(this)
                    .setTitle("需要文件访问权限")
                    .setMessage("回放增益需要读取音乐文件所在目录，用于分析响度并向文件写入标签。请在接下来的系统页面中允许访问所有文件。")
                    .setPositiveButton("前往设置", (d, w) -> {
                        Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } else {
            scan();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (hasStorage() && tracks.isEmpty() && !busy) scan();
    }

    private boolean hasStorage() {
        return Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager();
    }

    private void buildUi() {
        // 初音绿主题（与 M500 MIKU 版系统观感一致）
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xff04161a, 0xff06232a, 0xff04161a});
        root.setBackground(bg);

        int pad = dp(16);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setBackground(themedHeader());
        head.setPadding(pad, dp(22), pad, dp(14));
        head.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)));
        TextView title = new TextView(this);
        title.setText("回放增益");
        title.setTextColor(0xffeefbfa);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 25);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setShadowLayer(dp(6), 0, dp(1), 0xaa001014);
        head.addView(title);
        View rule = new View(this);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(dp(34), dp(3));
        rlp.topMargin = dp(8);
        rule.setLayoutParams(rlp);
        rule.setBackground(roundRect(C_TEAL, 0, 0, 2));
        head.addView(rule);
        TextView sub = new TextView(this);
        sub.setText("分析曲库响度并写入 ReplayGain 标签，海贝音乐回放增益开关即可生效");
        sub.setTextColor(0xffc7e7e5);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sub.setPadding(0, dp(8), 0, dp(4));
        head.addView(sub);
        TextView model = new TextView(this);
        model.setText("本机型号 " + (Build.MANUFACTURER == null ? "" : Build.MANUFACTURER) + " " + Build.MODEL);
        model.setTextColor(0xff7fb3b0);
        model.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        head.addView(model);
        root.addView(head);

        statusLine = new TextView(this);
        statusLine.setTextColor(0xff8fc4c1);
        statusLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusLine.setPadding(pad, dp(10), pad, dp(8));
        root.addView(statusLine);

        ScrollView sv = new ScrollView(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        sv.setLayoutParams(lp);
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(pad, 0, pad, dp(8));
        sv.addView(listBox);
        root.addView(sv);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(pad, dp(8), pad, dp(14));
        btnAnalyze = new Button(this);
        btnAnalyze.setText("开始分析");
        stylePrimary(btnAnalyze);
        btnWrite = new Button(this);
        btnWrite.setText("写入标签");
        styleSecondary(btnWrite, C_TEAL);
        btnClear = new Button(this);
        btnClear.setText("清除标签");
        styleSecondary(btnClear, C_DIM);
        for (Button b : new Button[]{btnAnalyze, btnWrite, btnClear}) {
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, dp(44), 1f);
            blp.leftMargin = b == btnAnalyze ? 0 : dp(6);
            blp.rightMargin = b == btnClear ? 0 : dp(6);
            b.setLayoutParams(blp);
            b.setAllCaps(false);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            bar.addView(b);
        }
        root.addView(bar);

        btnAnalyze.setOnClickListener(v -> startAnalyze());
        btnWrite.setOnClickListener(v -> confirmWrite());
        btnClear.setOnClickListener(v -> confirmClear());

        setContentView(root);
    }

    private Drawable themedHeader() {
        Bitmap bmp = BitmapFactory.decodeResource(getResources(), R.drawable.bg_header);
        BitmapDrawable bd = new BitmapDrawable(getResources(), bmp);
        bd.setGravity(Gravity.FILL);
        GradientDrawable scrim = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xF204161A, 0xD904161A, 0x7004161A});
        return new LayerDrawable(new Drawable[]{bd, scrim});
    }

    private GradientDrawable roundRect(int fill, int stroke, int strokeDp, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        if (stroke != 0 && strokeDp > 0) d.setStroke(dp(strokeDp), stroke);
        return d;
    }

    private void stylePrimary(Button b) {
        b.setBackground(roundRect(C_TEAL, 0, 0, 22));
        b.setTextColor(0xff04211f);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
    }

    private void styleSecondary(Button b, int accent) {
        b.setBackground(roundRect(0x00102628, accent, 1, 22));
        b.setTextColor(accent);
    }

    private static final int C_TEAL = 0xff39c5bb;
    private static final int C_TEAL_DIM = 0xff1f6f6b;
    private static final int C_CARD = 0xff0c2629;
    private static final int C_CARD_EDGE = 0xff1d4548;
    private static final int C_TEXT = 0xffe9f7f6;
    private static final int C_DIM = 0xff7fa8a6;
    private static final int C_PINK = 0xfff06292;

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    // ---------------- 扫描 ----------------

    private void scan() {
        tracks.clear();
        infos.clear();
        List<File> roots = new ArrayList<>();
        File[] ext = getExternalFilesDirs(null);
        for (File f : ext) {
            if (f == null) continue;
            // /storage/XXXX-XXXX/Android/data/<pkg>/files -> /storage/XXXX-XXXX
            File p = f.getParentFile();
            for (int i = 0; i < 3 && p != null; i++) p = p.getParentFile();
            if (p != null) addRoot(roots, new File(p, "Music"));
        }
        addRoot(roots, new File(Environment.getExternalStorageDirectory(), "Music"));
        for (File r : roots) collect(r, tracks);
        tracks.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        statusLine.setText(String.format(Locale.ROOT, "共 %d 个可分析文件，来源 %d 个音乐目录", tracks.size(), roots.size()));
        render(null);
    }

    private void addRoot(List<File> roots, File f) {
        if (!f.isDirectory()) return;
        try {
            String canon = f.getCanonicalPath();
            for (File r : roots) if (r.getCanonicalPath().equals(canon)) return;
        } catch (Exception ignored) { }
        roots.add(f);
    }

    private void collect(File dir, List<File> out) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) {
                if (!f.getName().startsWith(".")) collect(f, out);
            } else if (FlacTags.isFlac(f)) {
                try {
                    String canon = f.getCanonicalPath();
                    boolean dup = false;
                    for (File o : out) if (o.getCanonicalPath().equals(canon)) { dup = true; break; }
                    if (!dup) out.add(f);
                } catch (Exception ignored) { out.add(f); }
            }
        }
    }

    // ---------------- 缓存 ----------------

    private File cacheFile() {
        return new File(getFilesDir(), "analysis.tsv");
    }

    private void loadCache() {
        File f = cacheFile();
        if (!f.exists()) return;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] a = line.split("\t");
                if (a.length < 5) continue;
                try {
                    cache.put(a[0], new double[]{Double.parseDouble(a[1]), Double.parseDouble(a[2]),
                            Double.parseDouble(a[3]), Double.parseDouble(a[4])});
                } catch (NumberFormatException ignored) { }
            }
        } catch (Exception ignored) { }
    }

    private void saveCache() {
        try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(cacheFile()), StandardCharsets.UTF_8)) {
            for (Map.Entry<String, double[]> e : cache.entrySet()) {
                double[] v = e.getValue();
                w.write(e.getKey() + "\t" + v[0] + "\t" + v[1] + "\t" + v[2] + "\t" + v[3] + "\n");
            }
        } catch (Exception ignored) { }
    }

    private double[] cached(File f) {
        double[] v = cache.get(f.getAbsolutePath());
        if (v == null) return null;
        if (v[2] != f.length() || v[3] != f.lastModified()) return null;
        return v;
    }

    // ---------------- 分析 ----------------

    private void startAnalyze() {
        if (busy || tracks.isEmpty()) return;
        busy = true;
        btnAnalyze.setEnabled(false);
        btnWrite.setEnabled(false);
        btnClear.setEnabled(false);
        new Thread(() -> {
            int done = 0, skip = 0;
            final int total = tracks.size();
            for (File f : tracks) {
                done++;
                final int d = done;
                if (cached(f) != null) { skip++; final int sk = skip; ui.post(() -> statusLine.setText("正在分析 " + d + "/" + total + "（已有缓存 " + sk + "）")); continue; }
                ui.post(() -> statusLine.setText("正在分析 " + d + "/" + total + "：" + f.getName()));
                try {
                    Loudness.Result r = Loudness.analyze(f.getAbsolutePath());
                    if (!Double.isNaN(r.lufs)) {
                        cache.put(f.getAbsolutePath(), new double[]{r.lufs, r.peak, f.length(), f.lastModified()});
                        ui.post(() -> updateRow(f));
                    }
                } catch (Exception ignored) { }
            }
            saveCache();
            ui.post(() -> {
                busy = false;
                btnAnalyze.setEnabled(true);
                btnWrite.setEnabled(true);
                btnClear.setEnabled(true);
                int n = 0;
                for (File f : tracks) if (cached(f) != null) n++;
                statusLine.setText("分析完成：成功 " + n + " 首，共 " + total + " 首");
                render(null);
            });
        }).start();
    }

    // ---------------- 写入 ----------------

    private List<File> pendingWrite() {
        List<File> out = new ArrayList<>();
        for (File f : tracks) {
            if (cached(f) == null) continue;
            FlacTags.Info info = infos.get(f.getAbsolutePath());
            if (info == null) {
                try {
                    info = FlacTags.read(f);
                    infos.put(f.getAbsolutePath(), info);
                } catch (Exception e) {
                    continue;
                }
            }
            if (!FlacTags.hasGain(info.tags)) out.add(f);
        }
        return out;
    }

    private void confirmSingle(File f) {
        if (busy) return;
        final double[] c = cached(f);
        final FlacTags.Info info = infos.get(f.getAbsolutePath());
        final boolean isFlac = FlacTags.isFlac(f);
        String body;
        if (!isFlac) body = "该文件不是 FLAC 格式，只能分析响度，无法写入标签。";
        else if (c == null) body = "该文件尚未完成响度分析，请先开始分析。";
        else body = String.format(Locale.ROOT,
                "响度 %.1f LUFS，按参考响度 %.0f LUFS 写入增益 %+.1f dB 与峰值 %.3f。\n\n仅改写标签区，音频数据原样保留；写入失败会自动还原原文件。",
                c[0], TARGET_LUFS, TARGET_LUFS - c[0], c[1]);
        new AlertDialog.Builder(this)
                .setTitle(f.getName().replaceAll("\\.[fF][lL][aA][cC]$", ""))
                .setMessage(body)
                .setPositiveButton(isFlac && c != null ? "写入" : "关闭", (d, w) -> {
                    if (isFlac && c != null) writeOne(f, c);
                })
                .setNegativeButton(isFlac && c != null ? "取消" : null, null)
                .show();
    }

    private void writeOne(File f, double[] c) {
        busy = true;
        btnAnalyze.setEnabled(false);
        btnWrite.setEnabled(false);
        btnClear.setEnabled(false);
        new Thread(() -> {
            boolean ok;
            String err = "";
            try {
                Map<String, String> add = new LinkedHashMap<>();
                add.put(FlacTags.K_TRACK_GAIN, String.format(Locale.ROOT, "%+.2f dB", TARGET_LUFS - c[0]));
                add.put(FlacTags.K_TRACK_PEAK, String.format(Locale.ROOT, "%.6f", c[1]));
                FlacTags.write(f, add);
                cache.put(f.getAbsolutePath(), new double[]{c[0], c[1], f.length(), f.lastModified()});
                saveCache();
                ok = true;
            } catch (Exception ex) {
                ok = false;
                err = ex.getMessage() == null ? "" : ex.getMessage();
            }
            infos.remove(f.getAbsolutePath());
            final boolean fOk = ok;
            final String fErr = err;
            ui.post(() -> {
                busy = false;
                btnAnalyze.setEnabled(true);
                btnWrite.setEnabled(true);
                btnClear.setEnabled(true);
                statusLine.setText(fOk ? "已写入 1 首的响度增益标签" : "写入失败：1 首");
                if (!fOk && !TextUtils.isEmpty(fErr))
                    Toast.makeText(this, "未能写入：" + fErr, Toast.LENGTH_LONG).show();
                render(fOk ? f.getAbsolutePath() : null);
            });
        }).start();
    }

        private void confirmWrite() {
        if (busy) return;
        final List<File> todo = pendingWrite();
        if (todo.isEmpty()) {
            Toast.makeText(this, "没有待写入的文件。请先完成分析，或曲库中的文件已写入回放增益标签。", Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("写入回放增益标签")
                .setMessage("将向 " + todo.size() + " 个 FLAC 文件写入 REPLAYGAIN_TRACK_GAIN 与峰值标签，参考响度 " +
                        String.format(Locale.ROOT, "%.0f", TARGET_LUFS) + " LUFS。\n\n只改写标签区，音频数据原样保留；写入前会自动校验，失败即还原原文件。")
                .setPositiveButton("写入", (d, w) -> doWrite(todo))
                .setNegativeButton("取消", null)
                .show();
    }

    private void doWrite(List<File> todo) {
        busy = true;
        btnAnalyze.setEnabled(false);
        btnWrite.setEnabled(false);
        btnClear.setEnabled(false);
        new Thread(() -> {
            // 按专辑标签（ALBUM + 专辑艺人）聚合；同一目录里几十首不同专辑时不能当一张专辑算
            Map<String, List<File>> albums = new LinkedHashMap<>();
            for (File f : todo) {
                String key;
                try {
                    Map<String, String> tg = FlacTags.read(f).tags;
                    String al = tg.get("ALBUM");
                    String ar = tg.get("ALBUMARTIST");
                    if (ar == null) ar = tg.get("ARTIST");
                    if (al == null || al.trim().isEmpty()) {
                        key = "solo:" + f.getAbsolutePath();
                    } else {
                        key = (ar == null ? "" : ar.trim()) + "|" + al.trim();
                    }
                } catch (Exception ex) {
                    key = "solo:" + f.getAbsolutePath();
                }
                albums.computeIfAbsent(key, k -> new ArrayList<>()).add(f);
            }
            int ok = 0, fail = 0;
            final String[] lastErr = {""};
            for (Map.Entry<String, List<File>> e : albums.entrySet()) {
                List<File> fs = e.getValue();
                double energy = 0; double peak = 0; int cnt = 0;
                for (File f : fs) {
                    double[] c = cached(f);
                    if (c == null) continue;
                    energy += Math.pow(10, c[0] / 10.0);
                    peak = Math.max(peak, c[1]);
                    cnt++;
                }
                boolean multi = cnt >= 2 && !e.getKey().startsWith("solo:");
                String albumGain = null;
                String albumPeak = null;
                if (multi) {
                    double albumLufs = 10 * Math.log10(energy / cnt);
                    albumGain = String.format(Locale.ROOT, "%+.2f dB", TARGET_LUFS - albumLufs);
                    albumPeak = String.format(Locale.ROOT, "%.6f", peak);
                }
                for (File f : fs) {
                    final String nm = f.getName();
                    ui.post(() -> statusLine.setText("正在写入：" + nm));
                    double[] c = cached(f);
                    if (c == null) { fail++; continue; }
                    Map<String, String> add = new LinkedHashMap<>();
                    add.put(FlacTags.K_TRACK_GAIN, String.format(Locale.ROOT, "%+.2f dB", TARGET_LUFS - c[0]));
                    add.put(FlacTags.K_TRACK_PEAK, String.format(Locale.ROOT, "%.6f", c[1]));
                    if (albumGain != null) {
                        add.put(FlacTags.K_ALBUM_GAIN, albumGain);
                        add.put(FlacTags.K_ALBUM_PEAK, albumPeak);
                    }
                    try {
                        FlacTags.write(f, add);
                        ok++;
                        double[] c2 = cache.get(f.getAbsolutePath());
                        if (c2 != null) cache.put(f.getAbsolutePath(), new double[]{c2[0], c2[1], f.length(), f.lastModified()});
                    } catch (Exception ex) {
                        fail++;
                        lastErr[0] = ex.getMessage() == null ? "" : ex.getMessage();
                    }
                    infos.remove(f.getAbsolutePath());
                }
            }
            final int fOk = ok, fFail = fail;
            ui.post(() -> {
                busy = false;
                btnAnalyze.setEnabled(true);
                btnWrite.setEnabled(true);
                statusLine.setText("写入完成：成功 " + fOk + " 首" + (fFail > 0 ? "，失败 " + fFail + " 首" : ""));
                if (fFail > 0 && !TextUtils.isEmpty(lastErr[0])) {
                    Toast.makeText(this, "有文件未能写入：" + lastErr[0], Toast.LENGTH_LONG).show();
                }
                render(null);
            });
        }).start();
    }

    // ---------------- 清除 ----------------

    private List<File> taggedFiles() {
        List<File> out = new ArrayList<>();
        for (File f : tracks) {
            FlacTags.Info info = infos.get(f.getAbsolutePath());
            if (info == null) {
                try {
                    info = FlacTags.read(f);
                    infos.put(f.getAbsolutePath(), info);
                } catch (Exception e) {
                    continue;
                }
            }
            if (FlacTags.hasGain(info.tags)) out.add(f);
        }
        return out;
    }

    private void confirmClear() {
        if (busy) return;
        final List<File> todo = taggedFiles();
        if (todo.isEmpty()) {
            Toast.makeText(this, "没有已写入回放增益标签的文件。", Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("清除回放增益标签")
                .setMessage("将删除 " + todo.size() + " 个文件中的 ReplayGain 标签，恢复为未写入状态。音频数据不做改动，清除后可重新分析并写入。")
                .setPositiveButton("清除", (d, w) -> doClear(todo))
                .setNegativeButton("取消", null)
                .show();
    }

    private void doClear(List<File> todo) {
        busy = true;
        btnAnalyze.setEnabled(false);
        btnWrite.setEnabled(false);
        btnClear.setEnabled(false);
        new Thread(() -> {
            int ok = 0, fail = 0;
            final String[] lastErr = {""};
            for (File f : todo) {
                final String nm = f.getName();
                ui.post(() -> statusLine.setText("正在清除：" + nm));
                try {
                    FlacTags.write(f, new LinkedHashMap<>());
                    ok++;
                    double[] c = cache.get(f.getAbsolutePath());
                    if (c != null) cache.put(f.getAbsolutePath(), new double[]{c[0], c[1], f.length(), f.lastModified()});
                } catch (Exception ex) {
                    fail++;
                    lastErr[0] = ex.getMessage() == null ? "" : ex.getMessage();
                }
                infos.remove(f.getAbsolutePath());
            }
            saveCache();
            final int fOk = ok, fFail = fail;
            ui.post(() -> {
                busy = false;
                btnAnalyze.setEnabled(true);
                btnWrite.setEnabled(true);
                btnClear.setEnabled(true);
                btnClear.setEnabled(true);
                statusLine.setText("清除完成：成功 " + fOk + " 首" + (fFail > 0 ? "，失败 " + fFail + " 首" : ""));
                if (fFail > 0 && !TextUtils.isEmpty(lastErr[0]))
                    Toast.makeText(this, "有文件未能清除：" + lastErr[0], Toast.LENGTH_LONG).show();
                render(null);
            });
        }).start();
    }

    // ---------------- 列表 ----------------

    private void render(String highlight) {
        listBox.removeAllViews();
        rowLines.clear();
        rowDots.clear();
        for (File f : tracks) {
            double[] c = cached(f);
            FlacTags.Info info = infos.get(f.getAbsolutePath());
            if (info == null) {
                try {
                    info = FlacTags.read(f);
                    infos.put(f.getAbsolutePath(), info);
                } catch (Exception ignored) { }
            }
            boolean tagged = info != null && FlacTags.hasGain(info.tags);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(roundRect(f.getAbsolutePath().equals(highlight) ? 0xff123b3a : C_CARD,
                    tagged ? 0xff2c7d78 : C_CARD_EDGE, 1, 16));
            int p = dp(12);
            card.setPadding(p, dp(10), p, dp(10));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.bottomMargin = dp(8);
            card.setLayoutParams(clp);

            LinearLayout nameRow = new LinearLayout(this);
            nameRow.setOrientation(LinearLayout.HORIZONTAL);
            nameRow.setGravity(Gravity.CENTER_VERTICAL);
            View dot = new View(this);
            GradientDrawable dg = new GradientDrawable();
            dg.setShape(GradientDrawable.OVAL);
            dg.setColor(tagged ? C_TEAL : C_TEAL_DIM);
            dot.setBackground(dg);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(7), dp(7));
            dlp.rightMargin = dp(8);
            nameRow.addView(dot, dlp);
            TextView name = new TextView(this);
            name.setText(f.getName().replaceAll("\\.[fF][lL][aA][cC]$", ""));
            name.setTextColor(C_TEXT);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            nameRow.addView(name);
            card.addView(nameRow);

            TextView line1 = new TextView(this);
            String spec = info == null ? "无法读取元数据"
                    : String.format(Locale.ROOT, "%d Hz / %d bit / %s", info.sampleRate, info.bits,
                    info.samples > 0 && info.sampleRate > 0 ? fmtTime(info.samples / (double) info.sampleRate) : "--");
            line1.setText(spec);
            line1.setTextColor(C_DIM);
            line1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            line1.setPadding(dp(15), dp(3), 0, 0);
            card.addView(line1);

            TextView line2 = new TextView(this);
            if (c == null) {
                line2.setText("响度 尚未分析");
                line2.setTextColor(0xff6d8f8d);
            } else {
                double gain = TARGET_LUFS - c[0];
                String tag = tagged ? "已写入 " + FlacTags.gainText(info.tags) + " dB" : "未写入标签";
                line2.setText(String.format(Locale.ROOT, "响度 %.1f LUFS　增益 %+.1f dB　峰值 %.3f　%s", c[0], gain, c[1], tag));
                line2.setTextColor(tagged ? C_TEAL : 0xffa9cfcc);
            }
            line2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            line2.setPadding(dp(15), dp(4), 0, 0);
            card.addView(line2);
            rowLines.put(f.getAbsolutePath(), line2);
            rowDots.put(f.getAbsolutePath(), dot);

            card.setOnClickListener(v -> confirmSingle(f));
            listBox.addView(card);
        }
        if (tracks.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText(hasStorage() ? "未找到 FLAC 文件。请确认音乐文件位于内置存储或存储卡的 Music 目录。" : "尚未获得文件访问权限。");
            tv.setTextColor(0xff9e9e9e);
            tv.setPadding(0, dp(20), 0, 0);
            tv.setGravity(Gravity.CENTER_HORIZONTAL);
            listBox.addView(tv);
        }
    }

    private void updateRow(File f) {
        TextView line2 = rowLines.get(f.getAbsolutePath());
        if (line2 == null) return;
        double[] c = cached(f);
        if (c == null) return;
        FlacTags.Info info = infos.get(f.getAbsolutePath());
        boolean tagged = info != null && FlacTags.hasGain(info.tags);
        String tag = tagged ? "已写入 " + FlacTags.gainText(info.tags) + " dB" : "未写入标签";
        line2.setText(String.format(Locale.ROOT, "响度 %.1f LUFS　增益 %+.1f dB　峰值 %.3f　%s",
                c[0], TARGET_LUFS - c[0], c[1], tag));
        line2.setTextColor(tagged ? C_TEAL : 0xffa9cfcc);
        View dot = rowDots.get(f.getAbsolutePath());
        if (dot != null) {
            GradientDrawable dg = new GradientDrawable();
            dg.setShape(GradientDrawable.OVAL);
            dg.setColor(tagged ? C_TEAL : C_TEAL_DIM);
            dot.setBackground(dg);
        }
    }

    private static String fmtTime(double sec) {
        int s = (int) Math.round(sec);
        return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }
}
