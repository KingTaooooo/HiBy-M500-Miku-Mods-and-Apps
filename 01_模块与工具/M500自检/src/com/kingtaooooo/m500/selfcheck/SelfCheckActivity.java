package com.kingtaooooo.m500.selfcheck;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * M500 自检
 * 作者：KingTaooooo
 *
 * 一个只读的状态检查器：把散在各个 Magisk 模块、LSPosed 模块、自制 App 里的东西统一看一遍，
 * 有异常就在桌面通知里报一条；需要给官方写反馈时，一键把 logcat / dumpsys / 模块清单打包。
 */
public class SelfCheckActivity extends Activity {

    private static final int BG = 0xFF0F1416;
    private static final int CARD = 0xFF161E20;
    private static final int TEXT = 0xFFE6F2F1;
    private static final int SUB = 0xFF93A3A4;
    private static final int ACCENT = 0xFF39C5BB;
    private static final int OK_C = 0xFF4CD964;
    private static final int WARN_C = 0xFFFFB300;
    private static final int FAIL_C = 0xFFFF5252;
    /** 每次检查的结果文本落盘位置，供 PC 端脚本自动判读 */
    private static final String REPORT_PATH = "/data/local/tmp/.selfcheck_last.txt";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private LinearLayout rows;
    private TextView summaryView;
    private TextView timeView;
    private Button reBtn;
    private Button expBtn;
    private List<Checks.Item> last;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        buildUi();
        runCheck();
    }

    /* ------------------------------ 界面 ------------------------------ */

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setPadding(dp(18), dp(22), dp(18), dp(10));

        TextView title = new TextView(this);
        title.setText("M500 自检");
        title.setTextSize(23);
        title.setTextColor(TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title);

        TextView sub = new TextView(this);
        sub.setText("只读检查，不改动任何系统状态");
        sub.setTextSize(12);
        sub.setTextColor(SUB);
        sub.setPadding(0, dp(4), 0, 0);
        head.addView(sub);

        timeView = new TextView(this);
        timeView.setTextSize(11);
        timeView.setTextColor(SUB);
        timeView.setPadding(0, dp(8), 0, 0);
        head.addView(timeView);

        summaryView = new TextView(this);
        summaryView.setTextSize(14);
        summaryView.setTextColor(ACCENT);
        summaryView.setTypeface(Typeface.DEFAULT_BOLD);
        summaryView.setPadding(0, dp(10), 0, 0);
        head.addView(summaryView);

        root.addView(head);

        ScrollView scroll = new ScrollView(this);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scroll.setLayoutParams(slp);
        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(dp(14), dp(4), dp(14), dp(10));
        scroll.addView(rows);
        root.addView(scroll);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(14), dp(8), dp(14), dp(18));

        reBtn = new Button(this);
        reBtn.setText("重新自检");
        reBtn.setTextSize(14);
        reBtn.setAllCaps(false);
        reBtn.setTextColor(TEXT);
        reBtn.setBackground(round(0xFF1F3B3A, 12, 0xFF1F8F88));
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, dp(46), 1f);
        lp1.rightMargin = dp(10);
        reBtn.setLayoutParams(lp1);
        reBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                runCheck();
            }
        });
        bar.addView(reBtn);

        expBtn = new Button(this);
        expBtn.setText("导出诊断包");
        expBtn.setTextSize(14);
        expBtn.setAllCaps(false);
        expBtn.setTextColor(TEXT);
        expBtn.setBackground(round(0xFF26312F, 12, 0xFF39C5BB));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(46), 1f);
        expBtn.setLayoutParams(lp2);
        expBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                export();
            }
        });
        bar.addView(expBtn);

        root.addView(bar);

        // 顶部留出状态栏高度
        View statusBar = new View(this);
        statusBar.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0));
        root.setFitsSystemWindows(true);
        setContentView(root);
    }

    private GradientDrawable round(int fill, int radiusDp, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    /* ------------------------------ 检查 ------------------------------ */

    private void runCheck() {
        reBtn.setEnabled(false);
        summaryView.setText("正在检查…");
        timeView.setText("");
        new Thread(new Runnable() {
            public void run() {
                final List<Checks.Item> items = Checks.run(SelfCheckActivity.this);
                writeLastReport(items);
                ui.post(new Runnable() {
                    public void run() {
                        last = items;
                        render(items);
                        reBtn.setEnabled(true);
                    }
                });
            }
        }).start();
    }

    /**
     * 把本次结果落一份文本到 /data/local/tmp/.selfcheck_last.txt。
     * 目的是让 PC 端脚本（自检灵敏度验证）能自动判读结果，不必截图 OCR。
     * 格式：首两行 TIME= / SUMMARY=，之后每行 LEVEL|名称|详情。
     */
    private void writeLastReport(List<Checks.Item> items) {
        StringBuilder sb = new StringBuilder();
        sb.append("TIME=").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date())).append('\n');
        sb.append("SUMMARY=").append(Checks.summary(items)).append('\n');
        for (Checks.Item it : items) {
            String lv = it.level == Checks.OK ? "OK" : (it.level == Checks.WARN ? "WARN" : "FAIL");
            sb.append(lv).append('|').append(it.name).append('|')
              .append(it.detail == null ? "" : it.detail.replace('\n', ' ')).append('\n');
        }
        String esc = sb.toString().replace("'", "'\\''");
        Checks.su("printf '%s' '" + esc + "' > " + REPORT_PATH + " 2>/dev/null; chmod 644 " + REPORT_PATH);
    }

    private void render(List<Checks.Item> items) {
        rows.removeAllViews();
        for (Checks.Item it : items) {
            rows.addView(rowOf(it));
        }
        timeView.setText("检查时间 " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date()));
        summaryView.setText(Checks.summary(items));
        int fail = 0, warn = 0;
        for (Checks.Item it : items) {
            if (it.level == Checks.FAIL) fail++;
            else if (it.level == Checks.WARN) warn++;
        }
        summaryView.setTextColor(fail > 0 ? FAIL_C : (warn > 0 ? WARN_C : OK_C));
    }

    private View rowOf(Checks.Item it) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(CARD, 14, 0));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);

        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);

        TextView name = new TextView(this);
        name.setText(it.name);
        name.setTextSize(15);
        name.setTextColor(TEXT);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        name.setLayoutParams(nlp);
        line.addView(name);

        TextView chip = new TextView(this);
        int c;
        String t;
        if (it.level == Checks.OK) {
            c = OK_C;
            t = "通过";
        } else if (it.level == Checks.WARN) {
            c = WARN_C;
            t = "注意";
        } else {
            c = FAIL_C;
            t = "异常";
        }
        chip.setText(t);
        chip.setTextSize(11);
        chip.setTextColor(c);
        chip.setPadding(dp(8), dp(3), dp(8), dp(3));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setColor(Color.argb(38, Color.red(c), Color.green(c), Color.blue(c)));
        cbg.setCornerRadius(dp(8));
        chip.setBackground(cbg);
        line.addView(chip);

        card.addView(line);

        if (it.detail != null && !it.detail.isEmpty()) {
            TextView d = new TextView(this);
            d.setText(it.detail);
            d.setTextSize(12);
            d.setTextColor(it.level == Checks.OK ? SUB : 0xFFCFD8D7);
            d.setLineSpacing(dp(2), 1f);
            d.setPadding(0, dp(7), 0, 0);
            card.addView(d);
        }
        return card;
    }

    /* ------------------------------ 导出 ------------------------------ */

    private void export() {
        if (expBtn == null) return;
        expBtn.setEnabled(false);
        toast("正在打包诊断包…");
        final List<Checks.Item> snapshot = last;
        new Thread(new Runnable() {
            public void run() {
                String stamp = new SimpleDateFormat("yyyyMMdd_HHmm", Locale.CHINA).format(new Date());
                String name = "M500诊断包_" + stamp + ".zip";
                File tmp = new File(getCacheDir(), name);
                String result;
                try {
                    ZipOutputStream z = new ZipOutputStream(
                            new BufferedOutputStream(new FileOutputStream(tmp)));
                    put(z, "01_系统信息.txt", Checks.su(
                            "getprop | grep -E 'ro.product|ro.build|ro.magisk|sys.m500'; echo; uptime; echo; date"));
                    put(z, "02_电池与电源.txt", Checks.su(
                            "dumpsys battery; echo '--- power ---'; dumpsys power | grep -E 'mWakefulness|mScreenOffTimeoutSetting|mDoze|mStayOn|mHoldingDisplaySuspendBlocker'; "
                                    + "echo '--- deviceidle ---'; dumpsys deviceidle | head -30"));
                    put(z, "03_界面电池状态.txt", Checks.su(
                            "dumpsys activity service com.android.systemui/.SystemUIService 2>/dev/null | grep -A8 'BatteryController state'; "
                                    + "echo '--- charging windows ---'; dumpsys window windows | grep -iE 'charg|ripple' | head -20"));
                    put(z, "04_Magisk模块.txt", Checks.su(
                            "ls -l /data/adb/modules; for m in /data/adb/modules/*; do echo \"===== $m\"; head -8 $m/module.prop 2>/dev/null; "
                                    + "[ -e $m/disable ] && echo 'STATE=DISABLED'; [ -e $m/remove ] && echo 'STATE=REMOVE'; done"));
                    put(z, "05_电池时间线.txt", Checks.su("tail -300 " + Checks.TIMELINE));
                    put(z, "06_日志.txt", Checks.su("logcat -d -v time -t 4000"));
                    put(z, "07_自检结果.txt", renderText(snapshot));
                    z.close();

                    String dst = "/sdcard/Download/" + name;
                    String r = Checks.su("mkdir -p /sdcard/Download; cp -f '" + tmp.getAbsolutePath() + "' '" + dst
                            + "'; chmod 644 '" + dst + "'; ls -l '" + dst + "'").trim();
                    result = r.isEmpty() ? ("已生成：" + dst) : ("已生成：" + dst + "\n" + r);
                } catch (Throwable t) {
                    result = "导出失败：" + t;
                }
                final String msg = result;
                ui.post(new Runnable() {
                    public void run() {
                        expBtn.setEnabled(true);
                        toast(msg);
                    }
                });
            }
        }).start();
    }

    private String renderText(List<Checks.Item> items) {
        StringBuilder sb = new StringBuilder();
        sb.append("M500 自检结果   ")
                .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date()))
                .append('\n');
        if (items == null) {
            sb.append("（本次未运行检查）\n");
            return sb.toString();
        }
        sb.append(Checks.summary(items)).append("\n\n");
        for (Checks.Item it : items) {
            sb.append(it.level == Checks.OK ? "[通过] " : (it.level == Checks.WARN ? "[注意] " : "[异常] "))
                    .append(it.name).append('\n');
            if (it.detail != null) sb.append("        ").append(it.detail).append('\n');
        }
        return sb.toString();
    }

    private void put(ZipOutputStream z, String entry, String content) throws Exception {
        z.putNextEntry(new ZipEntry(entry));
        z.write((content == null ? "" : content).getBytes("UTF-8"));
        z.closeEntry();
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }
}
