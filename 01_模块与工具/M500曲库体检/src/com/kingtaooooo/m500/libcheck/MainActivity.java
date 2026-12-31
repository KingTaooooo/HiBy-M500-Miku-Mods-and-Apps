package com.kingtaooooo.m500.libcheck;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;

/**
 * 曲库体检：扫共享存储里的音频文件，逐首解一小段做频谱判断，
 * 把「可能经过有损转码/升采样」的文件挑出来。
 * 全程只读：不写标签、不改音频、不碰播放链路。
 */
public class MainActivity extends Activity {

    static final int V_OK = 0, V_SUSPECT = 1, V_UNKNOWN = 2, V_UNSUP = 3;

    static final int C_BG = 0xFF04161A, C_CARD = 0xFF0C2629, C_LINE = 0x3339C5BB;
    static final int C_TEXT = 0xFFE9F7F6, C_DIM = 0xFF7FA8A6, C_CYAN = 0xFF39C5BB;
    static final int C_OK = 0xFF35D07A, C_WARN = 0xFFF2A93B, C_GREY = 0xFF8B9AA3, C_BAD = 0xFFFF5C7A;

    static final String STATE = "scan.tsv";

    private final Handler h = new Handler(Looper.getMainLooper());
    private final ArrayList<Item> items = new ArrayList<Item>();
    private final HashMap<String, String[]> cache = new HashMap<String, String[]>();
    private Adapter adapter;

    private TextView tvStatus, tvSub, tvCount;
    private ProgressBar bar;
    private Button btnStart, btnStop, btnClear;

    private volatile boolean running = false, stopFlag = false;
    private int total = 0, done = 0, nOk = 0, nSus = 0, nUnk = 0, nUns = 0;

    static class Item {
        String path, name, claim, detail;
        long mtime;
        int verdict, cutoff, edge;
    }

    /* ------------------------------------------------------------------ */

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(C_BG);
        getWindow().setNavigationBarColor(C_BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF04161A, 0xFF06232A, 0xFF04161A});
        root.setBackground(bg);
        setContentView(root);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setBackground(themedHeader());
        head.setPadding(dp(20), dp(26), dp(20), dp(12));
        root.addView(head, new LinearLayout.LayoutParams(-1, -2));

        TextView kicker = text(modelLine(), 10, C_CYAN);
        kicker.setLetterSpacing(0.12f);
        head.addView(kicker);

        TextView title = text("曲库体检", 26, C_TEXT);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        head.addView(title, lp(0, dp(6)));

        tvSub = text("扫描曲库，识别可能由有损升频或转码得到的“无损”音频", 12, C_DIM);
        head.addView(tvSub, lp(0, dp(14)));

        tvCount = text("尚未开始", 13, C_CYAN);
        head.addView(tvCount, lp(0, dp(10)));

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(0);
        head.addView(bar, lp(dp(10), 0, 0));

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(dp(20), dp(4), dp(20), dp(4));
        root.addView(btns);

        btnStart = btn("开始体检", C_CYAN);
        btnStop = btn("停止", C_GREY);
        btnClear = btn("清空结果", C_GREY);
        btns.addView(btnStart, rowLp(true));
        btns.addView(btnStop, rowLp(false));
        btns.addView(btnClear, rowLp(false));

        tvStatus = text("仅读取文件头与片段音频，不修改任何文件", 11, C_DIM);
        tvStatus.setPadding(dp(20), dp(4), dp(20), dp(8));
        root.addView(tvStatus);

        ListView lv = new ListView(this);
        lv.setDivider(null);
        lv.setDividerHeight(0);
        lv.setPadding(dp(14), 0, dp(14), dp(12));
        lv.setClipToPadding(false);
        lv.setBackgroundColor(C_BG);
        root.addView(lv, new LinearLayout.LayoutParams(-1, 0, 1f));

        adapter = new Adapter();
        lv.setAdapter(adapter);
        lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) { showItem(items.get(pos)); }
        });

        btnStart.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { askPermissionThenScan(); }
        });
        btnStop.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!running) { toast("当前没有进行中的体检"); return; }
                stopFlag = true;
                tvStatus.setText("正在停止，已完成的结果将保留");
            }
        });
        btnClear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (running) { toast("请先停止体检再清空结果"); return; }
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("清空体检结果？")
                        .setMessage("仅删除本机的体检记录，不影响任何音频文件。下次体检将重新解析全部文件。")
                        .setPositiveButton("清空", new android.content.DialogInterface.OnClickListener() {
                            public void onClick(android.content.DialogInterface d, int w) {
                                items.clear(); cache.clear();
                                nOk = nSus = nUnk = nUns = done = total = 0;
                                new File(getFilesDir(), STATE).delete();
                                adapter.notifyDataSetChanged();
                                paint("尚未开始");
                            }
                        })
                        .setNegativeButton("取消", null)
                        .show();
            }
        });

        loadState();
    }

    /* ---------- 扫描 ---------- */

    private void askPermissionThenScan() {
        if (running) { toast("体检正在进行"); return; }
        String perm = Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_AUDIO"
                : "android.permission.READ_EXTERNAL_STORAGE";
        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{perm}, 7);
            return;
        }
        startScan();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (code == 7) {
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) startScan();
            else toast("缺少读取音频的权限，无法扫描曲库");
        }
    }

    private void startScan() {
        running = true;
        stopFlag = false;
        btnStart.setEnabled(false);
        btnStart.setAlpha(0.5f);
        tvStatus.setText("正在读取曲库…");
        new Thread(new Runnable() {
            public void run() {
                List<String> files;
                try {
                    files = Finder.find(MainActivity.this);
                } catch (Throwable t) {
                    files = new ArrayList<String>();
                }
                total = files.size();
                if (total == 0) {
                    h.post(new Runnable() {
                        public void run() {
                            running = false;
                            btnStart.setEnabled(true);
                            btnStart.setAlpha(1f);
                            tvStatus.setText("曲库中未找到音频文件，请确认已授予读取音频权限");
                        }
                    });
                    return;
                }
                for (String p : files) {
                    if (stopFlag) break;
                    final Item it = analyze(p);
                    h.post(new Runnable() {
                        public void run() { push(it); }
                    });
                }
                h.post(new Runnable() {
                    public void run() {
                        running = false;
                        btnStart.setEnabled(true);
                        btnStart.setAlpha(1f);
                        tvStatus.setText(stopFlag ? "已停止，结果已保留（下次体检将跳过未改动的文件）" : "体检完成");
                        paint(null);
                    }
                });
            }
        }).start();
    }

    private Item analyze(String path) {
        Item it = new Item();
        it.path = path;
        it.name = new File(path).getName();
        it.mtime = new File(path).lastModified();
        String[] c = cache.get(path);
        if (c != null && c[0].equals(String.valueOf(it.mtime))) {
            it.verdict = Integer.parseInt(c[1]);
            it.cutoff = Integer.parseInt(c[2]);
            it.edge = Integer.parseInt(c[3]);
            it.claim = c[4];
            it.detail = c[5];
            return it;
        }
        AudioCheck.Result r = AudioCheck.check(path);
        it.verdict = r.verdict;
        it.cutoff = r.cutoffHz;
        it.edge = r.edgeDb;
        it.claim = r.claim;
        it.detail = r.detail;
        saveState(it);
        return it;
    }

    private void push(Item it) {
        items.add(it);
        done++;
        if (it.verdict == V_OK) nOk++;
        else if (it.verdict == V_SUSPECT) nSus++;
        else if (it.verdict == V_UNKNOWN) nUnk++;
        else nUns++;
        sortItems();
        adapter.notifyDataSetChanged();
        paint(null);
    }

    private void sortItems() {
        Collections.sort(items, new Comparator<Item>() {
            public int compare(Item a, Item b) {
                int ra = rank(a.verdict), rb = rank(b.verdict);
                if (ra != rb) return ra - rb;
                return String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name);
            }
        });
    }

    private static int rank(int v) {
        if (v == V_SUSPECT) return 0;
        if (v == V_UNKNOWN) return 1;
        if (v == V_UNSUP) return 2;
        return 3;
    }

    private void paint(String force) {
        if (force != null) {
            tvCount.setText(force);
        } else {
            tvCount.setText("已扫 " + done + "/" + total + " · 可疑 " + nSus + " · 正常 " + nOk
                    + " · 待确认 " + nUnk + " · 无法读取 " + nUns);
        }
        if (total > 0) bar.setProgress((int) (done * 100L / total));
    }

    /* ---------- 状态落盘 ---------- */

    private File stateFile() { return new File(getFilesDir(), STATE); }

    private void loadState() {
        File f = stateFile();
        if (!f.exists()) return;
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                String[] p = line.split("\t", 7);
                if (p.length < 7) continue;
                cache.put(p[6], new String[]{p[0], p[1], p[2], p[3], p[4], p[5]});
            }
            if (!cache.isEmpty()) tvStatus.setText("本机已有 " + cache.size() + " 首的体检记录，未改动的将直接复用");
        } catch (Throwable ignored) {
        } finally {
            if (br != null) try { br.close(); } catch (Throwable ignored) { }
        }
    }

    private void saveState(Item it) {
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(stateFile(), true);
            String line = it.mtime + "\t" + it.verdict + "\t" + it.cutoff + "\t" + it.edge + "\t"
                    + it.claim + "\t" + it.detail.replace('\t', ' ') + "\t" + it.path + "\n";
            out.write(line.getBytes("UTF-8"));
        } catch (Throwable ignored) {
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) { }
        }
    }

    /* ---------- 单曲详情 ---------- */

    /** 从「声明格式」里取采样率（kHz），例如 "FLAC 24bit/44.1kHz" → 44.1；读不到返回 0 */
    private double claimKhz(String claim) {
        if (claim == null) return 0;
        int i = claim.lastIndexOf('/');
        if (i < 0) return 0;
        String s = claim.substring(i + 1).trim();
        int k = s.indexOf("kHz");
        if (k <= 0) return 0;
        try {
            return Double.parseDouble(s.substring(0, k));
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 按截止点占奈奎斯特的比例推断来源码率档位：约 0.73→128k、0.83→192k、0.92→320k */
    private String sourceGuess(Item it) {
        double khz = claimKhz(it.claim);
        if (it.cutoff <= 0 || khz <= 0) return "无法推断";
        double ratio = (it.cutoff / 1000.0) / (khz / 2.0);
        if (ratio >= 0.97) return "接近全频带，未见编码截止";
        if (ratio >= 0.88) return "约 320kbps 级有损编码";
        if (ratio >= 0.78) return "约 192kbps 级有损编码";
        return "约 128kbps 级有损编码";
    }

    private void showItem(final Item it) {
        String verdict = it.verdict == V_SUSPECT ? "可疑"
                : it.verdict == V_OK ? "正常"
                : it.verdict == V_UNSUP ? "无法读取" : "待确认";
        StringBuilder msg = new StringBuilder();
        msg.append("声明格式：").append(TextUtils.isEmpty(it.claim) ? "-" : it.claim).append('\n');
        msg.append("判断：").append(verdict).append('\n');
        msg.append("依据：").append(it.detail).append('\n');
        if (it.cutoff > 0) {
            msg.append("实测截止：").append(String.format(java.util.Locale.CHINA, "%.1fkHz", it.cutoff / 1000.0))
                    .append("（台阶 ").append(it.edge).append("dB）\n");
        }
        if (it.verdict == V_SUSPECT) {
            msg.append("推断来源：").append(sourceGuess(it)).append('\n');
            msg.append("建议：重新获取该曲的无损版本后替换本文件\n");
        }
        msg.append("路径：").append(it.path);

        String def = defaultPkg();
        String pos = (def == null || !installed(def)) ? "用播放器打开" : "用" + labelOf(def) + "打开";
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(it.name)
                .setMessage(msg.toString())
                .setPositiveButton(pos, new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) { openInPlayer(it.path); }
                })
                .setNeutralButton("复制路径", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) { copy(it.path); }
                })
                .setNegativeButton("关闭", null)
                .create();
        dlg.show();
        // 已记住播放器时，长按该按钮可清除记忆，下次重新选择
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                setDefaultPkg(null);
                if (v instanceof Button) ((Button) v).setText("用播放器打开");
                toast("已取消默认打开方式，下次将重新选择");
                return true;
            }
        });
    }

    /* ---------- 记住上次选择的播放器 ---------- */

    static final String PREFS = "player_pref", KEY_PKG = "last_pkg";

    private String defaultPkg() {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_PKG, null);
    }

    private void setDefaultPkg(String pkg) {
        android.content.SharedPreferences.Editor e = getSharedPreferences(PREFS, MODE_PRIVATE).edit();
        if (pkg == null) e.remove(KEY_PKG); else e.putString(KEY_PKG, pkg);
        e.apply();
    }

    private boolean installed(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private String labelOf(String pkg) {
        try {
            return getPackageManager().getApplicationInfo(pkg, 0).loadLabel(getPackageManager()).toString();
        } catch (Throwable t) {
            return pkg;
        }
    }

    /** 能打开这类音频的应用（按包名去重，排除自己），返回 {包名, 应用名}；海贝音乐排最前 */
    private List<String[]> players(Uri uri) {
        List<String[]> all = new ArrayList<>();
        Intent probe = new Intent(Intent.ACTION_VIEW);
        probe.setDataAndType(uri, "audio/*");
        List<android.content.pm.ResolveInfo> rs = getPackageManager().queryIntentActivities(probe, 0);
        HashMap<String, String> seen = new HashMap<>();
        for (android.content.pm.ResolveInfo ri : rs) {
            if (ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (pkg == null || pkg.equals(getPackageName()) || seen.containsKey(pkg)) continue;
            seen.put(pkg, "1");
            CharSequence lb = ri.loadLabel(getPackageManager());
            all.add(new String[]{pkg, lb == null ? pkg : lb.toString()});
        }
        // 海贝音乐固定排第一：本机自带，绝大多数情况就是要它；其余保持系统原有顺序
        Collections.sort(all, new Comparator<String[]>() {
            public int compare(String[] x, String[] y) {
                return rank(x[0]) - rank(y[0]);
            }
        });
        return all;
    }

    private int rank(String pkg) {
        if ("com.hiby.music".equals(pkg)) return 0;
        return 1;
    }

    private void openInPlayer(String path) {
        Uri uri = resolve(path);                 // 音频表（绝大多数格式在这）
        if (uri == null) uri = resolveFile(path); // 文件表（DSD/APE 这类常只出现在 Files 里）
        if (uri == null) {
            copy(path);
            toast("未找到该文件的媒体记录，路径已复制");
            return;
        }
        // 1) 记住过就直接用它
        String def = defaultPkg();
        if (def != null && installed(def) && playWith(uri, def)) return;
        if (def != null) setDefaultPkg(null);
        // 2) 只有一个能打开的：直接用它并记住
        final List<String[]> list = players(uri);
        if (list.isEmpty()) {
            copy(path);
            toast("没有可打开该文件的应用，路径已复制");
            return;
        }
        if (list.size() == 1) {
            if (playWith(uri, list.get(0)[0])) {
                setDefaultPkg(list.get(0)[0]);
                return;
            }
        }
        // 3) 多个：列出应用名让用户选，选中即记住
        final Uri u = uri;
        String[] labels = new String[list.size()];
        for (int i = 0; i < list.size(); i++) labels[i] = list.get(i)[1];
        new AlertDialog.Builder(this)
                .setTitle("打开方式")
                .setItems(labels, new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        String pkg = list.get(w)[0];
                        if (playWith(u, pkg)) {
                            setDefaultPkg(pkg);
                            toast("已将" + list.get(w)[1] + "设为默认打开方式");
                        } else {
                            copy(path);
                            toast("该应用无法打开此文件，路径已复制");
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 优先点名某个包（避免弹“用哪个应用打开”），pkg 为 null 时走系统默认/选择器 */
    private boolean playWith(Uri uri, String pkg) {
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "audio/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        // 独立任务打开播放器：否则播放器页面会叠进体检自己的任务，
        // 之后从桌面/启动器点「曲库体检」只会把该任务提到前台，看到的还是播放器。
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (pkg != null) i.setPackage(pkg);
        try {
            startActivity(i);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** MediaStore.Files 里按路径找 content Uri，兜住没进音频表的那批文件 */
    private Uri resolveFile(String path) {
        Cursor c = null;
        try {
            c = getContentResolver().query(MediaStore.Files.getContentUri("external"),
                    new String[]{MediaStore.Files.FileColumns._ID},
                    MediaStore.Files.FileColumns.DATA + "=?",
                    new String[]{path}, null);
            if (c != null && c.moveToFirst()) {
                return ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), c.getLong(0));
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Throwable ignored) { }
        }
        return null;
    }

    private Uri resolve(String path) {
        Cursor c = null;
        try {
            c = getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Audio.Media._ID},
                    MediaStore.Audio.Media.DATA + "=?",
                    new String[]{path}, null);
            if (c != null && c.moveToFirst()) {
                return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, c.getLong(0));
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Throwable ignored) { }
        }
        return null;
    }

    private void copy(String s) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("path", s));
            toast("已复制文件路径");
        } catch (Throwable ignored) { }
    }

    /* ---------- 列表 ---------- */

    private class Adapter extends BaseAdapter {
        public int getCount() { return items.size(); }
        public Object getItem(int i) { return items.get(i); }
        public long getItemId(int i) { return i; }

        public View getView(int pos, View cv, ViewGroup parent) {
            LinearLayout box;
            TextView name, meta, tag;
            if (cv == null) {
                box = new LinearLayout(MainActivity.this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setBackground(card());
                box.setPadding(dp(14), dp(12), dp(14), dp(12));

                LinearLayout top = new LinearLayout(MainActivity.this);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);
                box.addView(top);

                name = text("", 14, C_TEXT);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                top.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));

                tag = text("", 11, C_BG);
                tag.setPadding(dp(9), dp(3), dp(9), dp(3));
                top.addView(tag, new LinearLayout.LayoutParams(-2, -2));

                meta = text("", 11, C_DIM);
                meta.setPadding(0, dp(6), 0, 0);
                box.addView(meta);

                box.setTag(new Object[]{name, tag, meta});
            } else {
                box = (LinearLayout) cv;
                Object[] t = (Object[]) box.getTag();
                name = (TextView) t[0];
                tag = (TextView) t[1];
                meta = (TextView) t[2];
            }
            Item it = items.get(pos);
            name.setText(it.name);
            if (it.verdict == V_SUSPECT) {
                tag.setText("可疑");
                tag.setBackground(pill(C_BAD));
                tag.setTextColor(Color.WHITE);
            } else if (it.verdict == V_OK) {
                tag.setText("正常");
                tag.setBackground(pill(C_OK));
                tag.setTextColor(C_BG);
            } else if (it.verdict == V_UNSUP) {
                tag.setText("无法读取");
                tag.setBackground(pill(C_GREY));
                tag.setTextColor(C_BG);
            } else {
                tag.setText("待确认");
                tag.setBackground(pill(C_WARN));
                tag.setTextColor(C_BG);
            }
            meta.setText((it.claim.isEmpty() ? "" : it.claim + " · ") + it.detail);

            LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(-1, -2);
            lp2.setMargins(0, dp(5), 0, dp(5));
            box.setLayoutParams(lp2);
            return box;
        }
    }

    /* ---------- 机型行：必须运行时读，分享出去别人的机器不是 M500 ---------- */

    /**
     * ro.product.model 形如 M500_MIKU_4G（4G 版）/ M500_MIKU_WIFI（WiFi 版），
     * 首段为机型，其余段拼成副标：HiBy M500 · MIKU 4G。
     */
    private static String modelLine() {
        String m = Build.MODEL;
        if (m == null) m = "";
        m = m.trim();
        if (m.length() == 0) return "音频设备";
        String[] p = m.split("_+");
        String head = p[0];
        if (head.length() == 0) return m;
        StringBuilder tail = new StringBuilder();
        for (int i = 1; i < p.length; i++) {
            if (p[i].length() == 0) continue;
            if (tail.length() > 0) tail.append(' ');
            tail.append(p[i]);
        }
        String line = head.startsWith("M500") ? ("HiBy " + head) : head;
        if (tail.length() > 0) line += " · " + tail;
        return line;
    }

    /* ---------- 小工具 ---------- */

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private Button btn(String s, int color) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setTextColor(color);
        b.setBackground(round(0x1A39C5BB, 0x5539C5BB, 14));
        b.setStateListAnimator(null);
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

    private android.graphics.drawable.Drawable themedHeader() {
        android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeResource(getResources(), R.drawable.bg_header);
        android.graphics.drawable.BitmapDrawable bd =
                new android.graphics.drawable.BitmapDrawable(getResources(), bmp);
        bd.setGravity(Gravity.FILL);
        GradientDrawable scrim = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xF204161A, 0xD904161A, 0x7004161A});
        return new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{bd, scrim});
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

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
