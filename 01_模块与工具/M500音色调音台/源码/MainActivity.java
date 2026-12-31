package com.kingtaooooo.m500sound;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * M500 音色调音台 v1.0
 * 作者：KingTaooooo
 *
 * 把 SA 驱动里存在、但系统设置没暴露的音频开关做成入口：
 * 增益三档、涡轮增压、声道平衡、DSD 增益补偿、平衡 PO/LO。
 * 数字滤波器（含 NOS）、输出功率模式、DRE 系统「设置-音频设置」里已有，本 App 不重复做。
 *
 * 节点来源：
 *   /sys/devices/platform/sa_sound_setting/{gain,lrbalance,dsd_compensate,bal_po_lo_switch}
 *   /sys/devices/platform/soc/soc:hiby,sound-plat/turbo   （只写节点，读不回来）
 *   /sys/devices/platform/sa_sound_setting/turbo          （可读写镜像，两个节点同时写，回读用这一侧）
 */
public class MainActivity extends Activity {

    private static final String S = "/sys/devices/platform/sa_sound_setting/";
    private static final String P = "/sys/devices/platform/soc/soc:hiby,sound-plat/";

    private static final int C_CYAN = 0xFF39C5BB;
    private static final int C_CYAN_D = 0xFF1D9A93;
    private static final int C_PINK = 0xFFE12885;
    private static final int C_PINK_D = 0xFFB01566;
    private static final int C_GREEN = 0xFF7ED6A5;
    private static final int C_ORANGE = 0xFFFFB74D;
    private static final int C_GREY = 0xFF9CBCBF;
    private static final int C_DIM = 0xFF8FB3B8;
    private static final int C_FOOT = 0xFF5E8288;
    private static final int C_INK = 0xFF06222A;

    private static final String[] FILTER_VAL = {
            "slow_rolloff_low_latency",
            "fast_rolloff_low_latency",
            "slow_rolloff_phase_compensated",
            "fast_rolloff_phase_compensated",
            "nos"};
    private static final String[] FILTER_NAME = {
            "慢滚降·低延迟", "快滚降·低延迟", "慢滚降·相位补偿", "快滚降·相位补偿", "NOS·非过采样"};
    private static final String[] GAIN_VAL = {"low", "middle", "high"};
    private static final String[] GAIN_NAME = {"低", "中", "高"};
    private static final String[] TIMBRE_VAL = {"monitor", "warm", "tube_frist", "tube_second"};
    private static final String[] TIMBRE_NAME = {"纯净", "温润", "电子管·Ⅰ", "电子管·Ⅱ"};
    private static final String[] LO_VAL = {"high", "middle", "low"};
    private static final String[] LO_NAME = {"高", "中", "低"};

    // v3.61 新增：固件里有、系统设置没暴露的硬件级音频开关
    private static final String[] AB_VAL = {"zoom_ab", "zoom_a"};
    private static final String[] AB_NAME = {"甲乙类", "甲类"};
    private static final String[] TY_VAL = {"transistor_n", "transistor_t"};
    private static final String[] TY_NAME = {"晶体管", "电子管"};
    private static final String[] HYPER_VAL = {"hyper_disable", "hyper_enable"};
    private static final String[] HYPER_NAME = {"常规", "Hyper"};
    private static final String[] PP_VAL = {"power_p", "power_pplus"};
    private static final String[] PP_NAME = {"P", "P+"};
    private static final String[] DSDF_VAL = {"dsd_low", "dsd_middle", "dsd_high"};
    private static final String[] DSDF_NAME = {"低", "中", "高"};
    private static final String[] DSDBW_VAL = {"narrow_bandwidth", "wide_bandwith"};
    private static final String[] DSDBW_NAME = {"窄带", "宽带"};
    /** 前置增益范围：对齐厂商「每档 6 dB」口径，只开放 −6…+6，不碰极限 */
    private static final int PG_MIN = -6;
    private static final int PG_MAX = 6;

    // 一键音效参数列：滤波 / 增益 / 功率 / DRE / 音色 / 涡轮 / 放大类别 / 前置增益 / 放大器件 / Hyper / 电源轨 / DSD 滤波 / DSD 带宽
    private static final String[] PRESET_NAME = {"ACG 燃曲", "纯净 HIFI", "抒情人声", "古典大厅", "模拟韵味", "低音澎湃", "小音量夜听"};
    // 每档预设对应最适合的曲风与参照口径，作为按钮第二行小字
    private static final String[] PRESET_DESC = {
            "动画 / J-POP / 电子",
            "器乐 / 原声 / 试听",
            "人声 / 抒情 / 民谣",
            "交响 / 室内 / 大编制",
            "磁带 / 黑胶 / 复古",
            "摇滚 / 鼓点 / 电子",
            "深夜 / 睡前"};
    private static final String[][] PRESET_SET = {
            // 燃曲：对照索尼 EQ「ロック」（低域与中高域两端强调）与「ジャズ」的锐度，快滚降低延迟保瞬态；
            // 放大走甲类 + Hyper（凯音 C9ii：Hyper 建在甲类工况上）
            {"fast_rolloff_low_latency", "low", "hpower_enable", "dremode_disable", "monitor", "on",
                    "zoom_a", "0", "transistor_n", "hyper_enable", "power_p", "dsd_high", "wide_bandwith"},
            // 纯净：对照索尼「直接源」与 iFi Bit-Perfect，全部旁通只留线性相位快滚降 + 甲乙类 + P
            {"fast_rolloff_phase_compensated", "low", "hpower_disable", "dremode_disable", "monitor", "off",
                    "zoom_ab", "0", "transistor_n", "hyper_disable", "power_p", "dsd_middle", "wide_bandwith"},
            // 人声：对照索尼「ポップス」（中域突出）与飞傲人声口径，暖音色 + 甲类 + DSD 窄带贴耳
            {"slow_rolloff_low_latency", "low", "hpower_enable", "dremode_disable", "warm", "off",
                    "zoom_a", "0", "transistor_n", "hyper_disable", "power_p", "dsd_low", "narrow_bandwidth"},
            // 古典：相位补偿慢滚降（细节与定位）+ 中增益 + DRE 开（弱音降噪）+ P+ 动态余量
            {"slow_rolloff_phase_compensated", "middle", "hpower_enable", "dremode_enable", "monitor", "off",
                    "zoom_ab", "0", "transistor_n", "hyper_disable", "power_pplus", "dsd_middle", "wide_bandwith"},
            // 韵味：对照海贝 Darwin「Analog」与索尼「黑胶处理器」，NOS + 电子管音色 + 电子管器件 + 甲类
            {"nos", "low", "hpower_enable", "dremode_disable", "tube_frist", "off",
                    "zoom_a", "0", "transistor_t", "hyper_disable", "power_p", "dsd_low", "narrow_bandwidth"},
            // 低音澎湃：对照海贝 MSEB「低音下潜深 + 弹性足」与索尼「ロック」，慢滚降低延迟喂低频
            {"slow_rolloff_low_latency", "high", "hpower_enable", "dremode_disable", "tube_second", "on",
                    "zoom_a", "0", "transistor_n", "hyper_disable", "power_p", "dsd_low", "wide_bandwith"},
            // 夜听：对照索尼「ユニーク」（小音量下低域高频都提一点）与动态音量均衡，靠 DRE 降底噪 + 前级 +2
            {"slow_rolloff_phase_compensated", "low", "hpower_disable", "dremode_enable", "warm", "off",
                    "zoom_ab", "2", "transistor_n", "hyper_disable", "power_p", "dsd_middle", "wide_bandwith"},
    };
    // 带霓虹灯牌特效的两项：ACG 燃曲与纯净 HIFI（这台机器的两条主线）
    private static final boolean[] PRESET_HERO = {true, true, false, false, false, false, false};
    private static final String CONF_DIR = "/data/misc/m500sound";
    private static final String CONF_FILE = CONF_DIR + "/last.conf";

    private TextView tvTitle, tvSub;
    private TextView tvLock;
    private final TextView[] gainSeg = new TextView[3];
    private final TextView[] filtSeg = new TextView[5];
    private final TextView[] timbreSeg = new TextView[4];
    private final TextView[] loSeg = new TextView[3];
    private final TextView[] presetSeg = new TextView[PRESET_NAME.length];
    private TextView segTurboOn, segTurboOff, segOutPo, segOutLo;
    private MikuSwitch autoSwitch;
    private MikuSwitch guardSwitch;
    /** v3.59：切档静音保护（默认开）。关掉后行为与 v3.58 完全一致 */
    private boolean silentGuard = true;
    private final HeroBg[] heroBgs = new HeroBg[PRESET_NAME.length];
    private TextView segHpStd, segHpHigh, segDreOff, segDreOn;
    private TextView tvBalVal, tvDsdVal;
    private final TextView[] abSeg = new TextView[2];
    private final TextView[] tySeg = new TextView[2];
    private final TextView[] hyperSeg = new TextView[2];
    private final TextView[] ppSeg = new TextView[2];
    private final TextView[] dsdfSeg = new TextView[3];
    private final TextView[] dsdbwSeg = new TextView[2];
    private TextView tvPgVal;
    private String abClass = "zoom_ab";
    private String ampType = "transistor_n";
    private String hyper = "hyper_disable";
    private String ppMode = "power_p";
    private String dsdFilter = "dsd_middle";
    private String dsdBw = "wide_bandwith";
    private int pregain = 0;

    private String gain = "low";
    private String filter = "slow_rolloff_phase_compensated";
    private String outMode = "bal_po";
    private String hpMode = "hpower_enable";
    private String timbre = "monitor";
    private String loGain = "high";
    private boolean dre = false;
    private int lrbal = 0;
    private int dsd = 6;
    private boolean turbo = false;
    private volatile boolean autoRestore = false;
    private int presetSel = 0;

    private volatile boolean busy = false;
    private volatile long busyAt = 0;
    private TextView tvLoDesc;
    private SharedPreferences sp;
    private final Handler h = new Handler();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        sp = getSharedPreferences("m500sound", Context.MODE_PRIVATE);
        turbo = sp.getBoolean("turbo", false);
        autoRestore = sp.getBoolean("auto_restore", false);
        silentGuard = sp.getBoolean("silent_guard", true);

        getWindow().setStatusBarColor(0x00000000);
        getWindow().setNavigationBarColor(0x00000000);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);

        FrameLayout root = new FrameLayout(this);
        root.addView(new Backdrop(this), new FrameLayout.LayoutParams(-1, -1));

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setClipToPadding(false);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        boolean land = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        col.setGravity(land ? Gravity.CENTER : (Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        if (land) {
            int wpx = getResources().getDisplayMetrics().widthPixels;
            col.setPadding(dp(40), dp(14), (int) (wpx * 0.40f), dp(14));
        } else {
            int hpx = getResources().getDisplayMetrics().heightPixels;
            col.setPadding(dp(26), (int) (hpx * 0.16f), dp(26), dp(24));
        }
        sv.addView(col, new ScrollView.LayoutParams(-1, -2));
        root.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);

        // 每次启动对齐一次：开机沿用开关对应的开机脚本必须与当前状态一致
        syncServiceScript();

        final int baseL = col.getPaddingLeft();
        final int baseT = col.getPaddingTop();
        final int baseR = col.getPaddingRight();
        final int baseB = col.getPaddingBottom();
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets ins) {
                col.setPadding(baseL, baseT + ins.getSystemWindowInsetTop(),
                        baseR, baseB + ins.getSystemWindowInsetBottom());
                return ins;
            }
        });

        LinearLayout kickerRow = new LinearLayout(this);
        kickerRow.setOrientation(LinearLayout.HORIZONTAL);
        kickerRow.setGravity(Gravity.CENTER_VERTICAL);

        View kl = new View(this);
        kl.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x00E12885, 0xAAE12885}));
        View kr2 = new View(this);
        kr2.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xAAE12885, 0x00E12885}));

        TextView kicker = text("M500 · SOUND TUNING", 10, C_PINK);
        kicker.setLetterSpacing(0.3f);
        kicker.setTypeface(Typeface.DEFAULT_BOLD);
        kicker.setGravity(Gravity.CENTER);

        LinearLayout.LayoutParams lklp = new LinearLayout.LayoutParams(dp(26), Math.max(1, dp(1)));
        lklp.rightMargin = dp(9);
        LinearLayout.LayoutParams rklp = new LinearLayout.LayoutParams(dp(26), Math.max(1, dp(1)));
        rklp.leftMargin = dp(9);
        kickerRow.addView(kl, lklp);
        kickerRow.addView(kicker, new LinearLayout.LayoutParams(-2, -2));
        kickerRow.addView(kr2, rklp);

        LinearLayout.LayoutParams krlp = new LinearLayout.LayoutParams(-2, -2);
        krlp.gravity = Gravity.CENTER_HORIZONTAL;
        krlp.bottomMargin = dp(8);
        col.addView(kickerRow, krlp);

        NeonTitle nt = new NeonTitle(this);
        nt.setText("音色调音台");
        nt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        nt.setTypeface(Typeface.DEFAULT_BOLD);
        nt.setGravity(Gravity.CENTER);
        tvTitle = nt;
        col.addView(tvTitle, lp(0, dp(2)));

        tvSub = text("", 12, C_GREY);
        col.addView(tvSub, lp(0, dp(12)));

        // ---------- 增益 ----------
        LinearLayout cGain = card(col);
        cGain.addView(label("增益", "低、中、高三档，切换即时生效"));
        LinearLayout rg = rowInline();
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            gainSeg[i] = seg(GAIN_NAME[i], 0);
            rg.addView(gainSeg[i], segLp(i < 2));
            gainSeg[i].setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { applyGain(GAIN_VAL[idx]); }
            });
        }
        cGain.addView(rg, lp(dp(10), 0));

        // ---------- 输出功率 ----------
        LinearLayout cHp = card(col);
        cHp.addView(label("输出功率", "高功率推力更大，功耗与发热略高"));
        LinearLayout rh = rowInline();
        segHpStd = seg("低功率", 14);
        segHpHigh = seg("高功率", 14);
        rh.addView(segHpStd, segLp(true));
        rh.addView(segHpHigh, segLp(false));
        segHpStd.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { applyHp("hpower_disable"); }
        });
        segHpHigh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { applyHp("hpower_enable"); }
        });
        cHp.addView(rh, lp(dp(10), 0));

        // ---------- 涡轮 ----------
        LinearLayout cTurbo = card(col);
        cTurbo.addView(label("涡轮增压", "更大推力，功耗与发热同步上升"));
        LinearLayout rt = rowInline();
        segTurboOff = seg("关", 0);
        segTurboOn = seg("开", 0);
        rt.addView(segTurboOff, segLp(true));
        rt.addView(segTurboOn, segLp(false));
        segTurboOff.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { applyTurbo(false); }
        });
        segTurboOn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { applyTurbo(true); }
        });
        cTurbo.addView(rt, lp(dp(10), 0));

        // ---------- DRE ----------
        LinearLayout cDre = card(col);
        cDre.addView(label("DRE 模式", "CS43198 动态范围增强，默认关闭"));
        LinearLayout rr = rowInline();
        segDreOff = seg("关", 15);
        segDreOn = seg("开", 15);
        rr.addView(segDreOff, segLp(true));
        rr.addView(segDreOn, segLp(false));
        segDreOff.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { applyDre(false); }
        });
        segDreOn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { applyDre(true); }
        });
        cDre.addView(rr, lp(dp(10), 0));

        // ---------- 声道平衡 ----------
        LinearLayout cBal = card(col);
        cBal.addView(label("声道平衡", "0 为居中，正值偏右"));
        LinearLayout rb = rowInline();
        tvBalVal = text("0", 18, C_INK);
        tvBalVal.setTypeface(Typeface.DEFAULT_BOLD);
        tvBalVal.setGravity(Gravity.CENTER);
        rb.addView(circle("－"), circleLp(true));
        rb.addView(tvBalVal, new LinearLayout.LayoutParams(0, dp(46), 1f));
        rb.addView(circle("＋"), circleLp(false));
        ((TextView) rb.getChildAt(0)).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { applyLrbal(lrbal - 1); }
        });
        ((TextView) rb.getChildAt(2)).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { applyLrbal(lrbal + 1); }
        });
        cBal.addView(rb, lp(dp(10), 0));

        // ---------- DSD 补偿 ----------
        LinearLayout cDsd = card(col);
        cDsd.addView(label("DSD 增益补偿", "0–6 dB，补偿 DSD 相对 PCM 的电平差"));
        LinearLayout rd = rowInline();
        tvDsdVal = text("6", 18, C_CYAN);
        tvDsdVal.setTypeface(Typeface.DEFAULT_BOLD);
        tvDsdVal.setGravity(Gravity.CENTER);
        rd.addView(circle("－"), circleLp(true));
        rd.addView(tvDsdVal, new LinearLayout.LayoutParams(0, dp(46), 1f));
        rd.addView(circle("＋"), circleLp(false));
        ((TextView) rd.getChildAt(0)).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { applyDsd(dsd - 1); }
        });
        ((TextView) rd.getChildAt(2)).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { applyDsd(dsd + 1); }
        });
        cDsd.addView(rd, lp(dp(10), 0));

        // ---------- 数字滤波器 ----------
        LinearLayout cFilt = card(col);
        cFilt.addView(label("数字滤波器", "CS43198 高频滚降方式与相位特性"));
        LinearLayout rf1 = rowInline();
        LinearLayout rf2 = rowInline();
        LinearLayout rf3 = rowInline();
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            boolean full = (i == 4);
            filtSeg[i] = seg(FILTER_NAME[i], full ? 13 : 12);
            LinearLayout host = i < 2 ? rf1 : (i < 4 ? rf2 : rf3);
            host.addView(filtSeg[i], full ? new LinearLayout.LayoutParams(-1, -2) : segLp(i == 0 || i == 2));
            filtSeg[i].setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { applyFilter(FILTER_VAL[idx]); }
            });
        }
        cFilt.addView(rf1, lp(dp(10), dp(8)));
        cFilt.addView(rf2, lp(0, 0));
        cFilt.addView(rf3, lp(0, dp(8)));

        // ---------- 输出模式 ----------
        LinearLayout cOut = card(col);
        cOut.addView(label("平衡口输出", "4.4mm 平衡口 · PO 耳机输出 / LO 线路输出（固定最大电平）"));
        LinearLayout ro = rowInline();
        segOutPo = seg("平衡 耳机口", 13);
        segOutLo = seg("平衡 线路口", 13);
        ro.addView(segOutPo, segLp(true));
        ro.addView(segOutLo, segLp(false));
        segOutPo.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { applyOut("bal_po"); }
        });
        segOutLo.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { applyOut("bal_lo"); }
        });
        cOut.addView(ro, lp(dp(10), 0));

        // ---------- 放大类别（硬件） ----------
        LinearLayout cAb = card(col);
        cAb.addView(label("放大类别", "4.4mm 平衡口放大级 · 甲类静态电流更大、人声厚暖、低频冲击略减；甲乙类低频紧实、动态更足；选甲类时电源轨自动切至 P"));
        LinearLayout rab = rowInline();
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            abSeg[i] = seg(AB_NAME[i], 14);
            rab.addView(abSeg[i], segLp(i == 0));
            abSeg[i].setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    // 在 P+ 下选甲类：连带把电源轨落回 P，不让它先冲突再回弹
                    if (idx == 1 && "power_pplus".equals(ppMode)) { applyClassA(); return; }
                    final String val = AB_VAL[idx];
                    applyNode("balpo_po_a_ab", val, "放大类别：" + AB_NAME[idx], new Runnable() {
                        public void run() { abClass = val; paintAb(); }
                    });
                }
            });
        }
        cAb.addView(rab, lp(dp(10), 0));

        // ---------- 前置增益 ----------
        LinearLayout cPg = card(col);
        cPg.addView(label("前置增益", "范围 −6 至 +6，0 为出厂值；正值提升电平、负值衰减，提高后底噪同步上升"));
        LinearLayout rpg = rowInline();
        tvPgVal = text("0", 18, C_CYAN);
        tvPgVal.setTypeface(Typeface.DEFAULT_BOLD);
        tvPgVal.setGravity(Gravity.CENTER);
        rpg.addView(circle("－"), circleLp(true));
        rpg.addView(tvPgVal, new LinearLayout.LayoutParams(0, dp(46), 1f));
        rpg.addView(circle("＋"), circleLp(false));
        ((TextView) rpg.getChildAt(0)).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { applyPregain(pregain - 1); }
        });
        ((TextView) rpg.getChildAt(2)).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { applyPregain(pregain + 1); }
        });
        cPg.addView(rpg, lp(dp(10), 0));

        // ---------- 增强模式 ----------
        LinearLayout cEnh = card(col);
        cEnh.addView(label("增强模式", "放大器件与电源轨 · 改动即时生效；Hyper 宜配合甲类，甲类下电源轨限定为 P"));
        LinearLayout rty = rowInline();
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            tySeg[i] = seg(TY_NAME[i], 13);
            rty.addView(tySeg[i], segLp(i == 0));
            tySeg[i].setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    final String val = TY_VAL[idx];
                    applyNode("balpo_po_t_n", val, "放大器件：" + TY_NAME[idx], new Runnable() {
                        public void run() { ampType = val; paintTy(); }
                    });
                }
            });
        }
        cEnh.addView(rty, lp(dp(10), dp(8)));
        LinearLayout rhy = rowInline();
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            hyperSeg[i] = seg(HYPER_NAME[i], 13);
            rhy.addView(hyperSeg[i], segLp(i == 0));
            hyperSeg[i].setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    final String val = HYPER_VAL[idx];
                    applyNode("hyper_mode", val, "Hyper 模式：" + HYPER_NAME[idx], new Runnable() {
                        public void run() { hyper = val; paintHyper(); }
                    });
                }
            });
        }
        LinearLayout rpp = rowInline();
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            ppSeg[i] = seg(PP_NAME[i], 13);
            rpp.addView(ppSeg[i], segLp(i == 0));
            ppSeg[i].setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    final String val = PP_VAL[idx];
                    applyNode("power_p_pplus", val, "电源轨：" + PP_NAME[idx], new Runnable() {
                        public void run() { ppMode = val; paintPp(); }
                    });
                }
            });
        }
        cEnh.addView(rhy, lp(0, 0));
        cEnh.addView(rpp, lp(0, 0));
        // 互锁状态行：紧贴电源轨，当前是否被甲类锁定一眼可见
        tvLock = text("", 11, C_GREY);
        tvLock.setPadding(0, dp(10), 0, 0);
        cEnh.addView(tvLock, lp(0, 0));

        // ---------- DSD 路径 ----------
        LinearLayout cDf = card(col);
        cDf.addView(label("DSD 滤波", "DSD 解码后的高频截止设定，低档位衰减更多、听感更柔和"));
        LinearLayout rdf = rowInline();
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            dsdfSeg[i] = seg(DSDF_NAME[i], 13);
            rdf.addView(dsdfSeg[i], segLp(i < 2));
            dsdfSeg[i].setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    final String val = DSDF_VAL[idx];
                    applyNode("dsd_filter", val, "DSD 滤波：" + DSDF_NAME[idx], new Runnable() {
                        public void run() { dsdFilter = val; paintDsdf(); }
                    });
                }
            });
        }
        cDf.addView(rdf, lp(dp(10), dp(8)));
        LinearLayout rdb = rowInline();
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            dsdbwSeg[i] = seg(DSDBW_NAME[i], 13);
            rdb.addView(dsdbwSeg[i], segLp(i == 0));
            dsdbwSeg[i].setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    final String val = DSDBW_VAL[idx];
                    applyNode("dsd_digital_filter", val, "DSD 带宽：" + DSDBW_NAME[idx], new Runnable() {
                        public void run() { dsdBw = val; paintDsdbw(); }
                    });
                }
            });
        }
        cDf.addView(rdb, lp(0, 0));

        // ---------- 音色 ----------
        LinearLayout cTimbre = card(col);
        cTimbre.addView(label("音色", "CS43198 音色模式，电子管两档为音色模拟"));
        LinearLayout rt1 = rowInline();
        LinearLayout rt2 = rowInline();
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            timbreSeg[i] = seg(TIMBRE_NAME[i], 12);
            LinearLayout host = i < 2 ? rt1 : rt2;
            host.addView(timbreSeg[i], segLp(i % 2 == 0));
            timbreSeg[i].setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { applyTimbre(TIMBRE_VAL[idx]); }
            });
        }
        cTimbre.addView(rt1, lp(dp(10), dp(8)));
        cTimbre.addView(rt2, lp(0, 0));

        // ---------- 线路口增益 ----------
        LinearLayout cLo = card(col);
        LinearLayout loLabel = label("线路口增益", "仅 4.4mm 线路口生效，切到线路口后可调");
        tvLoDesc = (TextView) loLabel.getChildAt(1);
        cLo.addView(loLabel);
        LinearLayout rl = rowInline();
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            loSeg[i] = seg(LO_NAME[i], 14);
            rl.addView(loSeg[i], segLp(i < 2));
            loSeg[i].setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { applyLoGain(LO_VAL[idx]); }
            });
        }
        cLo.addView(rl, lp(dp(10), 0));

        // ---------- 预设音效 ----------
        LinearLayout cPreset = card(col);
        LinearLayout head = rowInline();
        head.addView(label("预设音效", "按曲风统一设定滤波、音色、推力与放大方式"),
                new LinearLayout.LayoutParams(0, -2, 1f));
        autoSwitch = new MikuSwitch(this);
        head.addView(autoSwitch, new LinearLayout.LayoutParams(dp(72), dp(39)));
        autoSwitch.setOnCheckedChangeListener(new MikuSwitch.OnCheckedChangeListener() {
            public void onCheckedChanged(boolean checked) { applyAuto(checked); }
        });
        cPreset.addView(head);
        // 两列排布，数量为奇数时最后一项居中
        int rowCount = (PRESET_NAME.length + 1) / 2;
        LinearLayout[] presetRows = new LinearLayout[rowCount];
        for (int r = 0; r < rowCount; r++) presetRows[r] = rowInline();
        for (int i = 0; i < PRESET_NAME.length; i++) {
            final int idx = i;
            presetSeg[i] = seg(PRESET_NAME[i], 13);
            presetText(presetSeg[i], i, 0x99CFE3E4);
            LinearLayout row = presetRows[i / 2];
            boolean solo = i == PRESET_NAME.length - 1 && PRESET_NAME.length % 2 == 1;
            if (solo) {
                row.addView(new View(this), new LinearLayout.LayoutParams(0, -1, 0.5f));
                row.addView(presetSeg[i], new LinearLayout.LayoutParams(0, -2, 1f));
                row.addView(new View(this), new LinearLayout.LayoutParams(0, -1, 0.5f));
            }
            if (PRESET_HERO[i]) {
                presetSeg[i].setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                presetSeg[i].setLetterSpacing(0.09f);
                presetSeg[i].setPadding(dp(14), dp(12), dp(14), dp(12));
                presetSeg[i].setTextColor(C_CYAN);
                styleHero(presetSeg[i], i, false);
            }
            if (!solo) row.addView(presetSeg[i], segLp(i % 2 == 0));
            presetSeg[i].setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { applyPreset(idx); }
            });
        }
        for (int r = 0; r < rowCount; r++) {
            int top = r == 0 ? dp(8) : 0;
            int bottom = r == rowCount - 1 ? dp(10) : 0;
            cPreset.addView(presetRows[r], lp(top, bottom));
        }

        // ---------- 切换静音保护 ----------
        LinearLayout cGuard = card(col);
        LinearLayout ghead = rowInline();
        ghead.addView(label("切换静音保护", "切换音效时短暂静音，抑制切换杂音"),
                new LinearLayout.LayoutParams(0, -2, 1f));
        guardSwitch = new MikuSwitch(this);
        ghead.addView(guardSwitch, new LinearLayout.LayoutParams(dp(72), dp(39)));
        guardSwitch.setChecked(silentGuard, false);
        guardSwitch.setOnCheckedChangeListener(new MikuSwitch.OnCheckedChangeListener() {
            public void onCheckedChanged(boolean checked) {
                setSilentGuard(checked);
            }
        });
        cGuard.addView(ghead);

        // 显示顺序：一键音效置顶（一键配好全部参数），紧跟切换静音保护，再往下是各项单项开关
        // col 前 3 个子 View 是 kicker / 标题 / 副标题，卡片从 index 3 开始
        LinearLayout[] order = {cPreset, cGuard, cFilt, cHp, cDre, cTimbre, cGain, cTurbo, cBal, cAb, cPg, cEnh, cDf, cDsd, cLo, cOut};
        for (int i = 0; i < order.length; i++) col.removeView(order[i]);
        for (int i = 0; i < order.length; i++) col.addView(order[i], 3 + i);

        // ---------- 恢复默认 ----------
        TextView btnReset = ghost("恢复默认设置", 14);
        col.addView(btnReset, lpb(dp(16)));
        btnReset.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (busy) { toast("正在处理，请稍候"); return; }
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("恢复默认设置？")
                        .setMessage("所有设置将恢复为出厂默认值。")
                        .setPositiveButton("恢复默认", new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) { doReset(); }
                        })
                        .setNegativeButton("取消", null)
                        .show();
            }
        });

        TextView foot = text(modelLine(), 10, C_FOOT);
        foot.setLetterSpacing(0.15f);
        foot.setGravity(android.view.Gravity.CENTER);
        col.addView(foot, lp(dp(22), dp(6)));

        ensureRestoreScript();
        h.post(new Runnable() {
            public void run() {
                if (!busy) refresh();
            }
        });
    }

    /**
     * 底部机型行：读本机实际型号，不写死。
     * ro.product.model 形如 M500_MIKU_4G（4G 版）/ M500_MIKU_WIFI（WiFi 版），
     * 首段为机型，其余段拼成副标题：HiBy M500 · MIKU 4G。
     */
    private static String modelLine() {
        String m = Build.MODEL;
        if (m == null) m = "";
        m = m.trim();
        if (m.length() == 0) return "HiBy M500";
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

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        for (int i = 0; i < heroBgs.length; i++) if (heroBgs[i] != null) heroBgs[i].stop();
        super.onDestroy();
    }

    // ---------- 刷新 ----------

    private void refresh() {
        String dump = runRoot(
                "echo G=$(cat " + S + "gain 2>/dev/null);"
                        + "echo H=$(cat " + S + "high_power_mode 2>/dev/null);"
                        + "echo R=$(cat " + S + "dre_mode 2>/dev/null);"
                        + "echo B=$(cat " + S + "lrbalance 2>/dev/null);"
                        + "echo D=$(cat " + S + "dsd_compensate 2>/dev/null);"
                        + "echo F=$(cat " + S + "digital_filter 2>/dev/null);"
                        + "echo O=$(cat " + S + "bal_po_lo_switch 2>/dev/null);"
                        + "echo T=$(cat " + S + "timbre 2>/dev/null);"
                        + "echo L=$(cat " + S + "lo_gain 2>/dev/null);"
                        + "echo AB=$(cat " + S + "balpo_po_a_ab 2>/dev/null);"
                        + "echo PG=$(cat " + S + "pregain 2>/dev/null);"
                        + "echo TY=$(cat " + S + "balpo_po_t_n 2>/dev/null);"
                        + "echo HY=$(cat " + S + "hyper_mode 2>/dev/null);"
                        + "echo PP=$(cat " + S + "power_p_pplus 2>/dev/null);"
                        + "echo DF=$(cat " + S + "dsd_filter 2>/dev/null);"
                        + "echo DB=$(cat " + S + "dsd_digital_filter 2>/dev/null)");
        String g = "", hh = "", rr = "", bb = "", dd = "", f = "", o = "", t = "", lg = "";
        String ab = "", pg = "", ty = "", hy = "", pp = "", df = "", db = "";
        for (String line : dump.split("\n")) {
            line = line.trim();
            if (line.startsWith("G=")) g = line.substring(2).trim();
            else if (line.startsWith("H=")) hh = line.substring(2).trim();
            else if (line.startsWith("R=")) rr = line.substring(2).trim();
            else if (line.startsWith("B=")) bb = line.substring(2).trim();
            else if (line.startsWith("D=")) dd = line.substring(2).trim();
            else if (line.startsWith("F=")) f = line.substring(2).trim();
            else if (line.startsWith("O=")) o = line.substring(2).trim();
            else if (line.startsWith("T=")) t = line.substring(2).trim();
            else if (line.startsWith("L=")) lg = line.substring(2).trim();
            else if (line.startsWith("AB=")) ab = line.substring(3).trim();
            else if (line.startsWith("PG=")) pg = line.substring(3).trim();
            else if (line.startsWith("TY=")) ty = line.substring(3).trim();
            else if (line.startsWith("HY=")) hy = line.substring(3).trim();
            else if (line.startsWith("PP=")) pp = line.substring(3).trim();
            else if (line.startsWith("DF=")) df = line.substring(3).trim();
            else if (line.startsWith("DB=")) db = line.substring(3).trim();
        }
        if (!TextUtils.isEmpty(g)) gain = g;
        if (!TextUtils.isEmpty(hh)) hpMode = hh;
        if (!TextUtils.isEmpty(rr)) dre = rr.contains("enable");
        if (!TextUtils.isEmpty(f)) filter = f;
        if (!TextUtils.isEmpty(o)) outMode = o;
        if (!TextUtils.isEmpty(t)) timbre = t;
        if (!TextUtils.isEmpty(lg)) loGain = lg;
        lrbal = num(bb, lrbal);
        dsd = num(dd, dsd);
        if (!TextUtils.isEmpty(ab)) abClass = ab;
        if (!TextUtils.isEmpty(ty)) ampType = ty;
        if (!TextUtils.isEmpty(hy)) hyper = hy;
        if (!TextUtils.isEmpty(pp)) ppMode = pp;
        if (!TextUtils.isEmpty(df)) dsdFilter = df;
        if (!TextUtils.isEmpty(db)) dsdBw = db;
        pregain = num(pg, pregain);

        paintGain();
        paintHp();
        paintTurbo();
        paintDre();
        paintBal();
        paintDsd();
        paintFilter();
        paintOut();
        paintTimbre();
        paintLoGain();
        paintPreset();
        paintAuto();
        paintGuard();
        paintAb();
        paintPg();
        paintTy();
        paintHyper();
        paintPp();
        paintDsdf();
        paintDsdbw();

        tvSub.setText(subText());
    }

    // 副标题：三行总览（滤波功率DRE / 音色增益涡轮平衡 / 放大前级器件Hyper电源轨DSD）
    private String subText() {
        return "滤波 " + shortFilterName(filter) + " · 功率 " + ("hpower_enable".equals(hpMode) ? "高" : "低")
                + " · DRE " + (dre ? "开" : "关")
                + "\n音色 " + timbreName(timbre) + " · 增益 " + gainName(gain) + " · 涡轮 " + (turbo ? "开" : "关")
                + " · 平衡 " + lrbal + " · DSD " + dsd + " · " + ("bal_lo".equals(outMode) ? "线路" : "耳机")
                + "\n放大 " + ("zoom_a".equals(abClass) ? "甲类" : "甲乙类") + " · 前级 " + pregain
                + " · " + ("transistor_t".equals(ampType) ? "电子管" : "晶体管")
                + " · " + ("hyper_enable".equals(hyper) ? "Hyper" : "常规")
                + " · " + ("power_pplus".equals(ppMode) ? "P+" : "P")
                + " · DSD滤波 " + dsdfName(dsdFilter) + " · 带宽 " + dsdbwName(dsdBw);
    }

    private static String dsdfName(String v) {
        for (int i = 0; i < DSDF_VAL.length; i++) if (DSDF_VAL[i].equals(v)) return DSDF_NAME[i];
        return v;
    }

    private static String dsdbwName(String v) {
        for (int i = 0; i < DSDBW_VAL.length; i++) if (DSDBW_VAL[i].equals(v)) return DSDBW_NAME[i];
        return v;
    }

    private static int num(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    private static String gainName(String v) {
        for (int i = 0; i < GAIN_VAL.length; i++) if (GAIN_VAL[i].equals(v)) return GAIN_NAME[i];
        return v;
    }

    private static String timbreName(String v) {
        for (int i = 0; i < TIMBRE_VAL.length; i++) if (TIMBRE_VAL[i].equals(v)) return TIMBRE_NAME[i];
        return v;
    }

    private static String loGainName(String v) {
        for (int i = 0; i < LO_VAL.length; i++) if (LO_VAL[i].equals(v)) return LO_NAME[i];
        return v;
    }

    // ---------- 写操作 ----------

    private void applyGain(String v) {
        if (busy && System.currentTimeMillis() - busyAt > 8000) busy = false;
        if (busy) { toast("上一操作尚未完成，请稍候"); return; }
        busy = true;
        busyAt = System.currentTimeMillis();
        final String val = v;
        final String old = gain;
        gain = val;
        paintGain();
        refreshSub();
        new Thread(new Runnable() {
            public void run() {
                String r = guardedSwitch("echo " + val + " > " + S + "gain; cat " + S + "gain");
                busy = false;
                if (r.equals(val)) {
                    ui("增益已切到「" + gainName(val) + "」", C_CYAN);
                } else {
                    gain = old;
                    runOnUiThread(new Runnable() { public void run() { paintGain(); refreshSub(); } });
                    ui("切换未生效", C_ORANGE);
                }
            }
        }).start();
    }

    private void applyTimbre(String v) {
        if (busy && System.currentTimeMillis() - busyAt > 8000) busy = false;
        if (busy) { toast("上一操作尚未完成，请稍候"); return; }
        busy = true;
        busyAt = System.currentTimeMillis();
        final String val = v;
        final String old = timbre;
        timbre = val;
        paintTimbre();
        refreshSub();
        new Thread(new Runnable() {
            public void run() {
                String r = guardedSwitch("echo " + val + " > " + S + "timbre; cat " + S + "timbre");
                busy = false;
                if (val.equals(r)) {
                    ui("音色：" + timbreName(val), C_CYAN);
                } else {
                    timbre = old;
                    runOnUiThread(new Runnable() { public void run() { paintTimbre(); refreshSub(); } });
                    ui("音色切换未生效", C_ORANGE);
                }
            }
        }).start();
    }

    private void applyLoGain(String v) {
        if (!"bal_lo".equals(outMode)) {
            ui("线路口增益只在 4.4mm 线路口生效，先把输出切到「平衡 线路口」", C_ORANGE);
            toast("请先切换到线路口");
            return;
        }
        if (busy && System.currentTimeMillis() - busyAt > 8000) busy = false;
        if (busy) { toast("上一操作尚未完成，请稍候"); return; }
        busy = true;
        busyAt = System.currentTimeMillis();
        final String val = v;
        final String old = loGain;
        loGain = val;
        paintLoGain();
        new Thread(new Runnable() {
            public void run() {
                String r = runRoot("echo " + val + " > " + S + "lo_gain; cat " + S + "lo_gain").trim();
                busy = false;
                if (val.equals(r)) {
                    ui("线路口增益：" + loGainName(val), C_CYAN);
                } else {
                    loGain = old;
                    runOnUiThread(new Runnable() { public void run() { paintLoGain(); } });
                    ui("线路口增益切换未生效", C_ORANGE);
                }
            }
        }).start();
    }

    private void applyPreset(final int idx) {
        if (!autoRestore) return;
        if (busy && System.currentTimeMillis() - busyAt > 8000) busy = false;
        if (busy) { toast("上一操作尚未完成，请稍候"); return; }
        busy = true;
        busyAt = System.currentTimeMillis();
        final String[] p = PRESET_SET[idx];
        final String nf = p[0], ng = p[1], nh = p[2], nd = p[3], nt = p[4];
        final String nab = p[6], npg = p[7], nat = p[8], nhm = p[9], npp = p[10], ndf = p[11], ndw = p[12];
        final boolean nturbo = "on".equals(p[5]);
        filter = nf;
        gain = ng;
        hpMode = nh;
        dre = "dremode_enable".equals(nd);
        timbre = nt;
        turbo = nturbo;
        abClass = nab;
        pregain = num(npg, 0);
        ampType = nat;
        hyper = nhm;
        ppMode = npp;
        dsdFilter = ndf;
        dsdBw = ndw;
        sp.edit().putBoolean("turbo", nturbo).apply();
        runOnUiThread(new Runnable() {
            public void run() {
                paintFilter();
                paintGain();
                paintHp();
                paintDre();
                paintTimbre();
                paintTurbo();
                paintAb();
                paintPg();
                paintTy();
                paintHyper();
                paintPp();
                paintDsdf();
                paintDsdbw();
                refreshSub();
            }
        });
        new Thread(new Runnable() {
            public void run() {
                String r = guardedSwitch("setprop vendor.audio.hiby.hw.digital_filter " + nf
                        + "; settings put global vendor.audio.hiby.hw.digital_filter " + nf
                        + "; setprop vendor.audio.hiby.high_power " + nh
                        + "; settings put global vendor.audio.hiby.high_power " + nh
                        + "; setprop vendor.audio.hiby.dre_mode " + nd
                        + "; settings put global vendor.audio.hiby.dre_mode " + nd
                        + "; echo " + ng + " > " + S + "gain"
                        + "; echo " + nt + " > " + S + "timbre"
                        + "; echo " + (nturbo ? "on" : "off") + " > " + S + "turbo"
                        + "; echo " + (nturbo ? "on" : "off") + " > " + P + "turbo"
                        + "; echo " + nab + " > " + S + "balpo_po_a_ab"
                        + "; setprop vendor.audio.hiby.hw.balpo_po_a_ab " + nab
                        + "; echo " + npg + " > " + S + "pregain"
                        + "; echo " + nat + " > " + S + "balpo_po_t_n"
                        + "; echo " + nhm + " > " + S + "hyper_mode"
                        + "; echo " + npp + " > " + S + "power_p_pplus"
                        + "; echo " + ndf + " > " + S + "dsd_filter"
                        + "; echo " + ndw + " > " + S + "dsd_digital_filter"
                        + "; sleep 0.2"
                        + "; echo F=$(cat " + S + "digital_filter)"
                        + "; echo G=$(cat " + S + "gain)"
                        + "; echo T=$(cat " + S + "timbre)"
                        + "; echo AB=$(cat " + S + "balpo_po_a_ab)"
                        + "; echo PG=$(cat " + S + "pregain)"
                        + "; echo AT=$(cat " + S + "balpo_po_t_n)"
                        + "; echo HM=$(cat " + S + "hyper_mode)"
                        + "; echo PP=$(cat " + S + "power_p_pplus)"
                        + "; echo DF=$(cat " + S + "dsd_filter)"
                        + "; echo DW=$(cat " + S + "dsd_digital_filter)"
                        + "; echo R=$(cat " + S + "dre_mode)"
                        + "; echo TB=$(cat " + S + "turbo)");
                busy = false;
                boolean ok = r.contains(nf) && r.contains(ng) && r.contains(nt) && r.contains(nd)
                        && r.contains(nab) && r.contains("PG=" + npg) && r.contains(nat)
                        && r.contains(nhm) && r.contains(npp) && r.contains(ndf) && r.contains(ndw)
                        && r.contains("TB=" + (nturbo ? "on" : "off"));
                if (!ok) {
                    ui("预设套用未完全生效", C_ORANGE);
                }
                saveSoon();
            }
        }).start();
    }

    // 把当前调音存到设备上，开机由常驻脚本写回
    private void saveSoon() {
        h.removeCallbacks(saveR);
        h.postDelayed(saveR, 600);
    }

    // 立即落盘（开关这类关键状态不能等合并延迟，一关就得写进去）
    private void saveConfNow() {
        final String[] lines = {
                "auto_restore=" + (autoRestore ? "on" : "off"),
                "filter=" + filter,
                "high_power=" + hpMode,
                "dre=" + (dre ? "dremode_enable" : "dremode_disable"),
                "gain=" + gain,
                "timbre=" + timbre,
                "turbo=" + (turbo ? "on" : "off"),
                "lrbalance=" + lrbal,
                "dsd_compensate=" + dsd,
                "lo_gain=" + loGain,
                "silent_guard=" + (silentGuard ? "on" : "off"),
                "ab_class=" + abClass,
                "pregain=" + pregain,
                "amp_type=" + ampType,
                "hyper=" + hyper,
                "p_pplus=" + ppMode,
                "dsd_filter=" + dsdFilter,
                "dsd_bw=" + dsdBw
        };
        seq().execute(new Runnable() {
            public void run() {
                StringBuilder sb = new StringBuilder("mkdir -p " + CONF_DIR + "; rm -f " + CONF_FILE);
                for (String ln : lines) sb.append("; echo '").append(ln).append("' >> ").append(CONF_FILE);
                sb.append("; chmod 644 ").append(CONF_FILE);
                runRoot(sb.toString());
            }
        });
    }

    private final Runnable saveR = new Runnable() {
        public void run() { saveConfNow(); }
    };

    // 所有"写脚本 / 开机挂脚本"的 root 操作排队执行，避免慢线程互相覆盖
    private java.util.concurrent.ExecutorService seq;

    private synchronized java.util.concurrent.ExecutorService seq() {
        if (seq == null) seq = java.util.concurrent.Executors.newSingleThreadExecutor();
        return seq;
    }

    private void ensureRestoreScript() {
        seq().execute(new Runnable() {
            public void run() {
                StringBuilder sb = new StringBuilder();
                sb.append("mkdir -p ").append(CONF_DIR)
                        .append("; F=").append(CONF_DIR).append("/restore.sh; rm -f $F");
                for (String ln : RESTORE_LINES) sb.append("; echo '").append(ln).append("' >> $F");
                sb.append("; chmod 755 $F");
                runRoot(sb.toString());
                syncSvcNow();
            }
        });
    }

    // 开机由系统以 root 身份执行恢复脚本，App 不参与
    private void syncServiceScript() {
        seq().execute(new Runnable() {
            public void run() { syncSvcNow(); }
        });
    }

    // 只在串行线程内调用：现读开关最新值，旧任务不会把新状态改回去
    private void syncSvcNow() {
        boolean on = autoRestore;
        runRoot("[ -d /data/adb/service.d ] || exit 0;"
                + "rm -f /data/adb/service.d/m500sound_restore.sh.off;"
                + (on
                ? "printf '#!/system/bin/sh\\nsleep 32\\nsh /data/misc/m500sound/restore.sh\\n' > /data/adb/service.d/m500sound_restore.sh;"
                + "chmod 755 /data/adb/service.d/m500sound_restore.sh;"
                : "rm -f /data/adb/service.d/m500sound_restore.sh;"));
    }

    private static final String[] RESTORE_LINES = {
            "#!/system/bin/sh",
            "C=/data/misc/m500sound/last.conf",
            "[ -f \"$C\" ] || exit 0",
            "S=/sys/devices/platform/sa_sound_setting",
            "P=/sys/devices/platform/soc/soc:hiby,sound-plat",
            "v() { grep \"^$1=\" \"$C\" | head -n 1 | cut -d= -f2; }",
            "a=$(v auto_restore)",
            "[ \"$a\" = \"off\" ] && exit 0",
            "f=$(v filter)",
            "[ -n \"$f\" ] && setprop vendor.audio.hiby.hw.digital_filter \"$f\"",
            "[ -n \"$f\" ] && settings put global vendor.audio.hiby.hw.digital_filter \"$f\"",
            "h=$(v high_power)",
            "[ -n \"$h\" ] && setprop vendor.audio.hiby.high_power \"$h\"",
            "[ -n \"$h\" ] && settings put global vendor.audio.hiby.high_power \"$h\"",
            "d=$(v dre)",
            "[ -n \"$d\" ] && setprop vendor.audio.hiby.dre_mode \"$d\"",
            "[ -n \"$d\" ] && settings put global vendor.audio.hiby.dre_mode \"$d\"",
            "g=$(v gain)",
            "[ -n \"$g\" ] && echo \"$g\" > $S/gain",
            "t=$(v timbre)",
            "[ -n \"$t\" ] && echo \"$t\" > $S/timbre",
            "tb=$(v turbo)",
            "[ -n \"$tb\" ] && echo \"$tb\" > $S/turbo",
            "[ -n \"$tb\" ] && echo \"$tb\" > $P/turbo",
            "lb=$(v lrbalance)",
            "[ -n \"$lb\" ] && echo \"$lb\" > $S/lrbalance",
            "dc=$(v dsd_compensate)",
            "[ -n \"$dc\" ] && echo \"$dc\" > $S/dsd_compensate",
            "lg=$(v lo_gain)",
            "[ -n \"$lg\" ] && echo \"$lg\" > $S/lo_gain",
            "ab=$(v ab_class)",
            "[ -n \"$ab\" ] && echo \"$ab\" > $S/balpo_po_a_ab",
            "[ -n \"$ab\" ] && setprop vendor.audio.hiby.hw.balpo_po_a_ab \"$ab\"",
            "pg=$(v pregain)",
            "[ -n \"$pg\" ] && echo \"$pg\" > $S/pregain",
            "at=$(v amp_type)",
            "[ -n \"$at\" ] && echo \"$at\" > $S/balpo_po_t_n",
            "hm=$(v hyper)",
            "[ -n \"$hm\" ] && echo \"$hm\" > $S/hyper_mode",
            "pp=$(v p_pplus)",
            "[ -n \"$pp\" ] && echo \"$pp\" > $S/power_p_pplus",
            "df=$(v dsd_filter)",
            "[ -n \"$df\" ] && echo \"$df\" > $S/dsd_filter",
            "dw=$(v dsd_bw)",
            "[ -n \"$dw\" ] && echo \"$dw\" > $S/dsd_digital_filter",
            "G=$(cat $S/gain 2>/dev/null)",
            "T=$(cat $S/timbre 2>/dev/null)",
            "echo \"$(date +%H:%M:%S) restored gain=$G timbre=$T\" >> /data/misc/m500sound/last.log"
    };

    // 关掉预设音效 = 音色回到出厂默认（不只是把按钮置灰）
    private void applyAuto(boolean v) {
        autoRestore = v;
        sp.edit().putBoolean("auto_restore", v).commit();
        paintAuto();
        paintPreset();
        h.removeCallbacks(saveR);
        if (v) {
            saveConfNow();
            syncServiceScript();
            // 打开即让高亮的那一项真正生效，避免“亮着 ACG 却是默认参数”
            if (presetHitIndex() < 0) applyPreset(presetSel);
            return;
        }
        busy = true;
        busyAt = System.currentTimeMillis();
        new Thread(new Runnable() {
            public void run() {
                guardedSwitch(defaultNodesCmd());
                busy = false;
                runOnUiThread(new Runnable() {
                    public void run() {
                        resetFieldsToDefault();
                        saveConfNow();
                        syncServiceScript();
                        refresh();
                    }
                });
            }
        }).start();
    }

    // 出厂默认值：每张卡片的第一档
    private static String defaultNodesCmd() {
        return "echo low > " + S + "gain;"
                + "setprop vendor.audio.hiby.high_power hpower_disable;"
                + "settings put global vendor.audio.hiby.high_power hpower_disable;"
                + "setprop vendor.audio.hiby.dre_mode dremode_disable;"
                + "settings put global vendor.audio.hiby.dre_mode dremode_disable;"
                + "setprop vendor.audio.hiby.hw.digital_filter slow_rolloff_low_latency;"
                + "settings put global vendor.audio.hiby.hw.digital_filter slow_rolloff_low_latency;"
                + "echo 0 > " + S + "lrbalance;"
                + "echo 6 > " + S + "dsd_compensate;"
                + "echo bal_po > " + S + "bal_po_lo_switch;"
                + "echo monitor > " + S + "timbre;"
                + "echo high > " + S + "lo_gain;"
                + "echo off > " + S + "turbo;"
                + "echo off > " + P + "turbo;"
                + "echo zoom_ab > " + S + "balpo_po_a_ab;"
                + "setprop vendor.audio.hiby.hw.balpo_po_a_ab zoom_ab;"
                + "echo 0 > " + S + "pregain;"
                + "echo transistor_n > " + S + "balpo_po_t_n;"
                + "echo hyper_disable > " + S + "hyper_mode;"
                + "echo power_p > " + S + "power_p_pplus;"
                + "echo dsd_middle > " + S + "dsd_filter;"
                + "echo wide_bandwith > " + S + "dsd_digital_filter";
    }

    private void resetFieldsToDefault() {
        hpMode = "hpower_disable";
        dre = false;
        turbo = false;
        timbre = "monitor";
        loGain = "high";
        filter = "slow_rolloff_low_latency";
        gain = "low";
        outMode = "bal_po";
        lrbal = 0;
        dsd = 6;
        abClass = "zoom_ab";
        pregain = 0;
        ampType = "transistor_n";
        hyper = "hyper_disable";
        ppMode = "power_p";
        dsdFilter = "dsd_middle";
        dsdBw = "wide_bandwith";
        silentGuard = true;
        sp.edit().putBoolean("turbo", false).apply();
        sp.edit().putBoolean("silent_guard", true).apply();
    }

    private void paintAuto() {
        if (autoSwitch == null) return;
        autoSwitch.setChecked(autoRestore, false);
    }

    private void applyTurbo(boolean on) {
        if (busy && System.currentTimeMillis() - busyAt > 8000) busy = false;
        if (busy) { toast("上一操作尚未完成，请稍候"); return; }
        busy = true;
        busyAt = System.currentTimeMillis();
        final boolean v = on;
        turbo = v;
        sp.edit().putBoolean("turbo", v).apply();
        paintTurbo();
        refreshSub();
        new Thread(new Runnable() {
            public void run() {
                String r = runRoot("echo " + (v ? "on" : "off") + " > " + S + "turbo; echo " + (v ? "on" : "off") + " > " + P + "turbo; cat " + S + "turbo").trim();
                sleep(20);
                busy = false;
                if (r.length() > 0 && r.endsWith(v ? "on" : "off")) {
                    ui("涡轮增压已" + (v ? "打开" : "关闭"), C_CYAN);
                } else {
                    turbo = !v;
                    sp.edit().putBoolean("turbo", !v).apply();
                    paintTurbo();
                    refreshSub();
                    ui("设定未生效", C_ORANGE);
                }
            }
        }).start();
    }

    private void applyLrbal(int v) {
        if (busy && System.currentTimeMillis() - busyAt > 8000) busy = false;
        if (busy) { toast("上一操作尚未完成，请稍候"); return; }
        if (v < -10) v = -10;
        if (v > 10) v = 10;
        busy = true;
        busyAt = System.currentTimeMillis();
        final int val = v;
        final int old = lrbal;
        lrbal = val;
        paintBal();
        refreshSub();
        new Thread(new Runnable() {
            public void run() {
                String r = runRoot("echo " + val + " > " + S + "lrbalance; cat " + S + "lrbalance").trim();
                busy = false;
                if (num(r, -999) == val) {
                    ui("声道平衡：" + val, C_CYAN);
                } else {
                    lrbal = old;
                    runOnUiThread(new Runnable() { public void run() { paintBal(); refreshSub(); } });
                    ui("平衡设定未生效", C_ORANGE);
                }
            }
        }).start();
    }

    private void applyDsd(int v) {
        if (busy && System.currentTimeMillis() - busyAt > 8000) busy = false;
        if (busy) { toast("上一操作尚未完成，请稍候"); return; }
        if (v < 0) v = 0;
        if (v > 6) v = 6;
        busy = true;
        busyAt = System.currentTimeMillis();
        final int val = v;
        final int old = dsd;
        dsd = val;
        paintDsd();
        refreshSub();
        new Thread(new Runnable() {
            public void run() {
                String r = runRoot("echo " + val + " > " + S + "dsd_compensate; cat " + S + "dsd_compensate").trim();
                busy = false;
                if (num(r, -999) == val) {
                    ui("DSD 增益补偿：" + val, C_CYAN);
                } else {
                    dsd = old;
                    runOnUiThread(new Runnable() { public void run() { paintDsd(); refreshSub(); } });
                    ui("DSD 补偿设定未生效", C_ORANGE);
                }
            }
        }).start();
    }

    /** v3.61：通用节点切换——写节点后回读校验；甲类额外同步系统属性，和系统设置口径一致 */
    private void applyNode(final String node, final String val, final String okText, final Runnable setState) {
        if (busy && System.currentTimeMillis() - busyAt > 8000) busy = false;
        if (busy) { toast("上一操作尚未完成，请稍候"); return; }
        busy = true;
        busyAt = System.currentTimeMillis();
        setState.run();
        refreshSub();
        new Thread(new Runnable() {
            public void run() {
                String r = "";
                try {
                    r = guardedSwitch("echo " + val + " > " + S + node + "; cat " + S + node).trim();
                    if (val.equals(r) && "balpo_po_a_ab".equals(node)) {
                        runRoot("setprop vendor.audio.hiby.hw.balpo_po_a_ab " + val);
                    }
                    // 甲类与 P+ 电源轨互斥（凯音 N8ii 等同类电路明确不可并用，甲类静态电流大，抬高电源轨会超出耗散）
                    String note = okText;
                    if (val.equals(r)) {
                        if ("balpo_po_a_ab".equals(node) && "zoom_a".equals(val) && "power_pplus".equals(ppMode)) {
                            runRoot("echo power_p > " + S + "power_p_pplus");
                            ppMode = "power_p";
                            runOnUiThread(new Runnable() { public void run() { paintPp(); refreshSub(); } });
                            note = okText + "，电源轨已自动切回 P";
                        } else if ("power_p_pplus".equals(node) && "power_pplus".equals(val) && "zoom_a".equals(abClass)) {
                            runRoot("echo zoom_ab > " + S + "balpo_po_a_ab; setprop vendor.audio.hiby.hw.balpo_po_a_ab zoom_ab");
                            abClass = "zoom_ab";
                            runOnUiThread(new Runnable() { public void run() { paintAb(); refreshSub(); } });
                            note = okText + "，放大类别已自动切回甲乙类";
                        }
                        ui(note, C_CYAN);
                        saveSoon();
                    } else {
                        ui("设定未生效", C_ORANGE);
                        runOnUiThread(new Runnable() { public void run() { refresh(); } });
                    }
                } finally {
                    busy = false;
                }
            }
        }).start();
    }

    /** P+ 状态下选择甲类：一次写入甲类并把电源轨落回 P，随后 P+ 进入锁定 */
    private void applyClassA() {
        if (busy && System.currentTimeMillis() - busyAt > 8000) busy = false;
        if (busy) { toast("上一操作尚未完成，请稍候"); return; }
        busy = true;
        busyAt = System.currentTimeMillis();
        abClass = "zoom_a";
        ppMode = "power_p";
        paintAb();
        paintPp();
        refreshSub();
        new Thread(new Runnable() {
            public void run() {
                try {
                    String r = guardedSwitch("echo zoom_a > " + S + "balpo_po_a_ab"
                            + "; setprop vendor.audio.hiby.hw.balpo_po_a_ab zoom_a"
                            + "; echo power_p > " + S + "power_p_pplus"
                            + "; cat " + S + "balpo_po_a_ab"
                            + "; cat " + S + "power_p_pplus").trim();
                    if (r.contains("zoom_a") && r.contains("power_p")) {
                        ui("放大类别：甲类，电源轨已切至 P", C_CYAN);
                        saveSoon();
                    } else {
                        ui("设定未生效", C_ORANGE);
                        runOnUiThread(new Runnable() { public void run() { refresh(); } });
                    }
                } finally {
                    busy = false;
                }
            }
        }).start();
    }

    private void applyPregain(int v) {
        if (busy && System.currentTimeMillis() - busyAt > 8000) busy = false;
        if (busy) { toast("上一操作尚未完成，请稍候"); return; }
        if (v < PG_MIN) v = PG_MIN;
        if (v > PG_MAX) v = PG_MAX;
        busy = true;
        busyAt = System.currentTimeMillis();
        final int val = v;
        final int old = pregain;
        pregain = val;
        paintPg();
        refreshSub();
        new Thread(new Runnable() {
            public void run() {
                try {
                    String r = runRoot("echo " + val + " > " + S + "pregain; cat " + S + "pregain").trim();
                    if (num(r, -999) == val) {
                        ui("前置增益：" + val, C_CYAN);
                        saveSoon();
                    } else {
                        pregain = old;
                        runOnUiThread(new Runnable() { public void run() { paintPg(); refreshSub(); } });
                        ui("前置增益设定未生效", C_ORANGE);
                    }
                } finally {
                    busy = false;
                }
            }
        }).start();
    }

    /** setprop 之后节点由 init 的 property trigger 写入，实测是同步的；这里最多兜底等 6×40ms。 */
    private static String waitNode(String node, String expect) {
        return "; for i in 1 2 3 4 5 6; do r=$(cat " + node + "); [ \"$r\" = \"" + expect + "\" ] && break; sleep 0.04; done; echo $r";
    }

    private void applyHp(String v) {
        if (busy && System.currentTimeMillis() - busyAt > 8000) busy = false;
        if (busy) { toast("上一操作尚未完成，请稍候"); return; }
        busy = true;
        busyAt = System.currentTimeMillis();
        final String val = v;
        final String old = hpMode;
        hpMode = val;
        paintHp();
        refreshSub();
        new Thread(new Runnable() {
            public void run() {
                String r = guardedSwitch("setprop vendor.audio.hiby.high_power " + val
                        + "; settings put global vendor.audio.hiby.high_power " + val
                        + waitNode(S + "high_power_mode", val));
                busy = false;
                if (val.equals(r)) {
                    ui("输出功率：" + ("hpower_enable".equals(val) ? "高功率" : "低功率"), C_CYAN);
                } else {
                    hpMode = old;
                    runOnUiThread(new Runnable() { public void run() { paintHp(); refreshSub(); } });
                    ui("功率切换未生效", C_ORANGE);
                }
            }
        }).start();
    }

    private void applyDre(final boolean on) {
        if (busy && System.currentTimeMillis() - busyAt > 8000) busy = false;
        if (busy) { toast("上一操作尚未完成，请稍候"); return; }
        busy = true;
        busyAt = System.currentTimeMillis();
        final String val = on ? "dremode_enable" : "dremode_disable";
        final boolean old = dre;
        dre = on;
        paintDre();
        refreshSub();
        new Thread(new Runnable() {
            public void run() {
                String r = guardedSwitch("setprop vendor.audio.hiby.dre_mode " + val
                        + "; settings put global vendor.audio.hiby.dre_mode " + val
                        + waitNode(S + "dre_mode", val));
                busy = false;
                if (val.equals(r)) {
                    ui("DRE 模式：" + (on ? "已开启" : "已关闭"), C_CYAN);
                } else {
                    dre = old;
                    runOnUiThread(new Runnable() { public void run() { paintDre(); refreshSub(); } });
                    ui("DRE 模式切换未生效", C_ORANGE);
                }
            }
        }).start();
    }

    private void applyFilter(String v) {
        if (busy && System.currentTimeMillis() - busyAt > 8000) busy = false;
        if (busy) { toast("上一操作尚未完成，请稍候"); return; }
        busy = true;
        busyAt = System.currentTimeMillis();
        final String val = v;
        final String old = filter;
        filter = val;
        paintFilter();
        refreshSub();
        new Thread(new Runnable() {
            public void run() {
                String r = guardedSwitch("setprop vendor.audio.hiby.hw.digital_filter " + val
                        + "; settings put global vendor.audio.hiby.hw.digital_filter " + val
                        + waitNode(S + "digital_filter", val));
                busy = false;
                if (val.equals(r)) {
                    ui("滤波器已切换：" + filterName(val), C_CYAN);
                } else {
                    filter = old;
                    runOnUiThread(new Runnable() { public void run() { paintFilter(); refreshSub(); } });
                    ui("滤波器切换未生效", C_ORANGE);
                }
            }
        }).start();
    }

    private void applyOut(String v) {
        if (busy && System.currentTimeMillis() - busyAt > 8000) busy = false;
        if (busy) { toast("上一操作尚未完成，请稍候"); return; }
        if ("bal_lo".equals(v) && !"bal_lo".equals(outMode)) {
            new AlertDialog.Builder(this)
                    .setTitle("切换到线路输出？")
                    .setMessage("线路输出（LO）是固定电平，不受音量键控制。\n\n"
                            + "· 只接带 4.4mm 平衡输入的耳放、功放、有源音箱、录音设备\n"
                            + "· 切换前请先拔下 4.4mm 耳机\n"
                            + "· 接好后先把后级音量调小，再逐步调大")
                    .setPositiveButton("我已拔下耳机，继续", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) { doApplyOut("bal_lo"); }
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        doApplyOut(v);
    }

    private void doApplyOut(String v) {
        busy = true;
        busyAt = System.currentTimeMillis();
        final String val = v;
        final String old = outMode;
        outMode = val;
        paintOut();
        paintLoGain();
        refreshSub();
        new Thread(new Runnable() {
            public void run() {
                String r = guardedSwitch("echo " + val + " > " + S + "bal_po_lo_switch; cat " + S + "bal_po_lo_switch");
                busy = false;
                if (val.equals(r)) {
                    ui("输出：" + ("bal_lo".equals(val) ? "平衡 线路口" : "平衡 耳机口"), C_CYAN);
                } else {
                    outMode = old;
                    runOnUiThread(new Runnable() { public void run() { paintOut(); refreshSub(); } });
                    ui("输出切换未生效", C_ORANGE);
                }
            }
        }).start();
    }

    private void doReset() {
        busy = true;
        busyAt = System.currentTimeMillis();
        ui("正在恢复默认设置", C_DIM);
        new Thread(new Runnable() {
            public void run() {
                guardedSwitch(defaultNodesCmd());
                busy = false;
                runOnUiThread(new Runnable() {
                    public void run() {
                        resetFieldsToDefault();
                        // 预设音效开关一同回到关闭状态
                        autoRestore = false;
                        sp.edit().putBoolean("auto_restore", false).commit();
                        paintAuto();
                        saveConfNow();
                        syncServiceScript();
                        refresh();
                    }
                });
            }
        }).start();
    }

    private void refreshSub() {
        tvSub.setText(subText());
        paintPreset();
    }

    private static String shortFilterName(String v) {
        if ("nos".equals(v)) return "NOS";
        if (v == null || v.isEmpty()) return "-";
        String lat = v.contains("low_latency") ? "低延迟" : "相补偿";
        return (v.startsWith("slow") ? "慢" : "快") + lat;
    }

    // ---------- 切换静音保护（v3.59） ----------

    /**
     * 播放中切档会触发 DAC 重配，耳朵听到的是极短的顿音甚至轻微爆音。
     * 这里在写节点前先暂停、写完再拉起，把重配动作藏进停顿里。
     * 三条硬约束：
     *  1) 没在播放时不加任何延迟（不能给静态场景凭空变慢）；
     *  2) 暂停没生效也照常切换，绝不让播放卡在暂停态；
     *  3) 拉不起来时补一次媒体键，仍失败就交给用户手动点，不静默。
     */
    private boolean musicPlaying() {
        try {
            android.media.AudioManager am =
                    (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
            return am != null && am.isMusicActive();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 包一次节点写入：返回写入并读回后的结果串，调用方按原逻辑校验 */
    private String guardedSwitch(String writeCmd) {
        boolean playing = silentGuard && musicPlaying();
        if (playing) {
            runRoot("cmd media_session dispatch pause");
            for (int i = 0; i < 12 && musicPlaying(); i++) {
                sleep(100);
            }
        }
        String r = runRoot(writeCmd).trim();
        if (playing) {
            runRoot("cmd media_session dispatch play");
            boolean back = false;
            for (int i = 0; i < 6; i++) {
                sleep(150);
                if (musicPlaying()) { back = true; break; }
            }
            if (!back) {
                runRoot("input keyevent 126");
                for (int i = 0; i < 6; i++) {
                    sleep(150);
                    if (musicPlaying()) { back = true; break; }
                }
            }
            if (!back) ui("已切换，播放未自动恢复", C_ORANGE);
        }
        return r;
    }

    private void setSilentGuard(boolean on) {
        silentGuard = on;
        sp.edit().putBoolean("silent_guard", on).commit();
        saveSoon();
    }

    private void paintGuard() {
        if (guardSwitch != null) guardSwitch.setChecked(silentGuard, true);
    }

    // ---------- 绘制状态 ----------

    private void paintGain() {
        for (int i = 0; i < 3; i++) styleSeg(gainSeg[i], GAIN_VAL[i].equals(gain), 14);
    }

    private void paintHp() {
        styleSeg(segHpStd, "hpower_disable".equals(hpMode), 14);
        styleSeg(segHpHigh, "hpower_enable".equals(hpMode), 14);
    }

    private void paintDre() {
        styleSeg(segDreOff, !dre, 15);
        styleSeg(segDreOn, dre, 15);
    }

    private void paintTurbo() {
        styleSeg(segTurboOff, !turbo, 15);
        styleSeg(segTurboOn, turbo, 15);
    }

    private void paintTimbre() {
        for (int i = 0; i < 4; i++) styleSeg(timbreSeg[i], TIMBRE_VAL[i].equals(timbre), 12);
    }

    private void paintLoGain() {
        boolean active = "bal_lo".equals(outMode);
        float base = active ? 1f : 0.38f;
        if (tvLoDesc != null) tvLoDesc.setText(active ? "三档对应 4.4mm 线路输出的电平，改动即时生效" : "仅 4.4mm 线路口生效，切到线路口后可调");
        for (int i = 0; i < 3; i++) {
            styleSeg(loSeg[i], active && LO_VAL[i].equals(loGain), 14);
            loSeg[i].setAlpha(base);
            loSeg[i].setTag(base);
        }
    }

    private void paintBal() {
        tvBalVal.setText(String.valueOf(lrbal));
        tvBalVal.setTextColor(lrbal == 0 ? C_CYAN : C_PINK);
    }

    private void paintDsd() {
        tvDsdVal.setText(String.valueOf(dsd));
        tvDsdVal.setTextColor(C_CYAN);
    }

    private void paintAb() {
        for (int i = 0; i < 2; i++) styleSeg(abSeg[i], AB_VAL[i].equals(abClass), 14);
        updateLock();
    }

    private void paintPp() {
        for (int i = 0; i < 2; i++) styleSeg(ppSeg[i], PP_VAL[i].equals(ppMode), 13);
        updateLock();
    }

    // 甲类与 P+ 互斥，状态行贴在电源轨下面，一眼能看出当前是自由组合还是被锁
    private void updateLock() {
        if (tvLock == null) return;
        if ("zoom_a".equals(abClass)) {
            tvLock.setText("当前设定：甲类，电源轨限定为 P；切回甲乙类后可选 P+");
            tvLock.setTextColor(C_CYAN);
        } else if ("power_pplus".equals(ppMode)) {
            tvLock.setText("当前设定：P+，选择甲类时电源轨将自动切至 P");
            tvLock.setTextColor(C_CYAN);
        } else {
            tvLock.setText("放大类别与电源轨可分别设定");
            tvLock.setTextColor(C_GREY);
        }
        // 只有 P+ 会被锁住；甲类始终可选，选它时电源轨自动落回 P
        boolean pOn = "power_pplus".equals(ppMode);
        lockSeg(ppSeg[1], "zoom_a".equals(abClass) && !pOn);
        lockSeg(abSeg[1], false);
    }

    private void paintPg() {
        if (tvPgVal == null) return;
        tvPgVal.setText(String.valueOf(pregain));
        tvPgVal.setTextColor(pregain == 0 ? C_CYAN : C_PINK);
    }

    private void paintTy() {
        for (int i = 0; i < 2; i++) styleSeg(tySeg[i], TY_VAL[i].equals(ampType), 13);
    }

    private void paintHyper() {
        for (int i = 0; i < 2; i++) styleSeg(hyperSeg[i], HYPER_VAL[i].equals(hyper), 13);
    }

    private void paintDsdf() {
        for (int i = 0; i < 3; i++) styleSeg(dsdfSeg[i], DSDF_VAL[i].equals(dsdFilter), 13);
    }

    private void paintDsdbw() {
        for (int i = 0; i < 2; i++) styleSeg(dsdbwSeg[i], DSDBW_VAL[i].equals(dsdBw), 13);
    }

    private void paintFilter() {
        for (int i = 0; i < 5; i++) styleSeg(filtSeg[i], FILTER_VAL[i].equals(filter), i == 4 ? 13 : 12);
    }

    private void paintPreset() {
        if (!autoRestore) {
            for (int i = 0; i < PRESET_NAME.length; i++) {
                if (PRESET_HERO[i]) styleHero(presetSeg[i], i, false);
                else styleSeg(presetSeg[i], false, 13);
                presetText(presetSeg[i], i, 0x7FCFE3E4);
                presetSeg[i].setAlpha(0.38f);
                presetSeg[i].setTag(0.38f);
            }
            return;
        }
        int hit = presetHitIndex();
        // 完全一致就选它；否则固定选第一项，保证恢复默认后打开开关看到的就是第一项
        int sel = hit >= 0 ? hit : 0;
        presetSel = sel;
        for (int i = 0; i < PRESET_NAME.length; i++) {
            presetSeg[i].setAlpha(1f);
            presetSeg[i].setTag(1f);
            if (PRESET_HERO[i]) {
                styleHero(presetSeg[i], i, i == sel);
                presetText(presetSeg[i], i, i == sel ? 0x9906222A : 0x9939C5BB);
            } else {
                styleSeg(presetSeg[i], i == sel, 13);
                presetText(presetSeg[i], i, i == sel ? 0x8C06222A : 0x99CFE3E4);
            }
        }
    }

    // 预设按钮两行：第一行曲风名，第二行最贴合的曲风小字
    private void presetText(TextView v, int idx, int descColor) {
        if (v == null) return;
        SpannableStringBuilder b = new SpannableStringBuilder(PRESET_NAME[idx] + "\n");
        int s = b.length();
        b.append(PRESET_DESC[idx]);
        b.setSpan(new RelativeSizeSpan(0.68f), s, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new ForegroundColorSpan(descColor), s, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new StyleSpan(Typeface.NORMAL), s, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        v.setText(b);
        v.setLineSpacing(dp(3), 1f);
    }

    // 霓虹灯牌样式：青粉渐变 + 外光 + 环绕弧 + 斜纹 + 流光（HeroBg 自绘，每个按钮一份，各自独立开关）
    private void styleHero(TextView v, int idx, boolean on) {
        if (heroBgs[idx] == null) {
            heroBgs[idx] = new HeroBg();
            heroBgs[idx].setDensity(getResources().getDisplayMetrics().density);
            v.setBackground(heroBgs[idx]);
        }
        heroBgs[idx].setOn(on);
        v.setTextColor(on ? 0xFF06222A : C_CYAN);
        v.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    // 当前全部参数与哪一个预设完全一致，-1 表示都不一致
    private int presetHitIndex() {
        String dreV = dre ? "dremode_enable" : "dremode_disable";
        String tbV = turbo ? "on" : "off";
        String pgV = String.valueOf(pregain);
        for (int i = 0; i < PRESET_SET.length; i++) {
            String[] p = PRESET_SET[i];
            if (p[0].equals(filter) && p[1].equals(gain) && p[2].equals(hpMode)
                    && p[3].equals(dreV) && p[4].equals(timbre) && p[5].equals(tbV)
                    && p[6].equals(abClass) && p[7].equals(pgV) && p[8].equals(ampType)
                    && p[9].equals(hyper) && p[10].equals(ppMode)
                    && p[11].equals(dsdFilter) && p[12].equals(dsdBw)) {
                return i;
            }
        }
        return -1;
    }

    private void styleSegNear(TextView v) {
        if (v == null) return;
        v.setTextColor(C_CYAN);
        v.setTypeface(Typeface.DEFAULT);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0x2239C5BB);
        g.setStroke(dp(1), 0x9939C5BB);
        g.setCornerRadius(dp(20));
        v.setBackground(g);
    }

    private void paintOut() {
        styleSeg(segOutPo, "bal_po".equals(outMode), 13);
        styleSeg(segOutLo, "bal_lo".equals(outMode), 13);
        // 线路口增益只在 LO 下有效：PO 时整组置灰不可点，与互锁项同一套做法
        boolean loOn = "bal_lo".equals(outMode);
        for (int i = 0; i < 3; i++) lockSeg(loSeg[i], !loOn);
    }

    private static String filterName(String v) {
        for (int i = 0; i < FILTER_VAL.length; i++) if (FILTER_VAL[i].equals(v)) return FILTER_NAME[i];
        return v;
    }

    private void styleSeg(TextView v, boolean on, int sp) {
        if (v == null) return;
        v.setTextColor(on ? C_INK : 0xFFCFE3E4);
        v.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        v.setBackground(new SegBg(dp(20), dp(1), on));
    }

    /** 互锁锁定的选项：置灰并禁止点击 */
    private void lockSeg(TextView v, boolean locked) {
        if (v == null) return;
        v.setEnabled(!locked);
        v.setAlpha(locked ? 0.32f : 1f);
    }

    // ---------- 底层 ----------

    private String runRoot(String cmd) {
        StringBuilder sb = new StringBuilder();
        java.lang.Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            // 看门狗：没有授权时 su 会挂着等弹窗，读流前必须有个兜底把它踢掉，
            // 否则刷新线程（甚至是 onCreate 里的首刷）会一直卡住，界面看着像"点了没反应"
            final java.lang.Process fp = p;
            Thread wd = new Thread(new Runnable() {
                public void run() {
                    try {
                        Thread.sleep(3000);
                    } catch (Throwable ignored) {
                    }
                    try {
                        fp.destroy();
                    } catch (Throwable ignored) {
                    }
                }
            });
            wd.setDaemon(true);
            wd.start();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String l;
            while ((l = br.readLine()) != null) sb.append(l).append('\n');
            br.close();
            p.waitFor();
        } catch (Throwable ignored) {
        } finally {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
        return sb.toString();
    }

    private void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    // 底部不再放常驻状态文字：成功路径完全静默，只有出错才短暂提示
    private void ui(final String msg, final int color) {
        saveSoon();
        if (color == C_ORANGE) toast(msg);
    }

    private void toast(final String msg) {
        runOnUiThread(new Runnable() {
            public void run() {
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
            }
        });
    }

    // ---------- 视图工具 ----------

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(new CardBg(dp(20), dp(1)));
        c.setPadding(dp(17), dp(14), dp(17), dp(15));
        parent.addView(c, lpc(dp(12)));
        return c;
    }

    private LinearLayout label(String title, String desc) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        View bar = new View(this);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF5BE0D4, 0xFFE12885});
        bg.setCornerRadius(dp(2));
        bar.setBackground(bg);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(3), dp(15));
        blp.rightMargin = dp(8);
        head.addView(bar, blp);

        TextView t = text(title, 15, 0xFF6FE6DB);
        t.setGravity(Gravity.START);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        wrap.addView(head, new LinearLayout.LayoutParams(-1, -2));

        TextView d = text(desc, 11, C_FOOT);
        d.setGravity(Gravity.START);
        d.setPadding(dp(11), dp(4), 0, 0);
        wrap.addView(d, new LinearLayout.LayoutParams(-1, -2));

        // 标题下的一条渐隐分隔线，把“卡片标题”和“控件”分开
        View div = new View(this);
        GradientDrawable dg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x5539C5BB, 0x0D39C5BB});
        div.setBackground(dg);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        dlp.topMargin = dp(9);
        wrap.addView(div, dlp);
        return wrap;
    }

    private LinearLayout rowInline() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private TextView seg(String s, int sp) {
        final TextView v = text(s, sp <= 0 ? 14 : sp, 0xFFCFE3E4);
        v.setPadding(dp(6), dp(11), dp(6), dp(11));
        v.setBackground(new SegBg(dp(20), dp(1), false));
        v.setClickable(true);
        v.setFocusable(true);
        v.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View view, MotionEvent e) {
                int a = e.getAction();
                if (a == MotionEvent.ACTION_DOWN) {
                    view.setTag(view.getAlpha());
                    view.setAlpha(0.82f);
                } else {
                    Object base = view.getTag();
                    view.setAlpha(base instanceof Float ? (Float) base : 1f);
                }
                return false;
            }
        });
        return v;
    }

    private LinearLayout.LayoutParams segLp(boolean rightGap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.rightMargin = rightGap ? dp(7) : 0;
        return lp;
    }

    private TextView circle(String s) {
        final TextView v = text(s, 21, 0xFF7FEDE2);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        g.setGradientRadius(dp(25));
        g.setColors(new int[]{0xFF21505A, 0xFF0C252D, 0xFF071B21});
        g.setStroke(dp(1), 0x7A39C5BB);
        v.setBackground(g);
        v.setClickable(true);
        v.setFocusable(true);
        v.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View view, MotionEvent e) {
                view.setAlpha(e.getAction() == MotionEvent.ACTION_DOWN ? 0.75f : 1f);
                return false;
            }
        });
        return v;
    }

    private LinearLayout.LayoutParams circleLp(boolean left) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(46), dp(46));
        if (left) lp.rightMargin = dp(8); else lp.leftMargin = dp(8);
        return lp;
    }

    private TextView ghost(String s, int sp) {
        final TextView v = text(s, sp, 0xFF8AF0E4);
        v.setPadding(dp(24), 0, dp(24), 0);
        v.setMinWidth(dp(240));
        v.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF153B44, 0xFF0A232A});
        g.setCornerRadius(dp(26));
        g.setStroke(dp(1), 0x8C39C5BB);
        v.setBackground(g);
        v.setClickable(true);
        v.setFocusable(true);
        v.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View view, MotionEvent e) {
                view.setAlpha(e.getAction() == MotionEvent.ACTION_DOWN ? 0.8f : 1f);
                return false;
            }
        });
        return v;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private LinearLayout.LayoutParams lp(int top, int bottom) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = top;
        lp.bottomMargin = bottom;
        return lp;
    }

    private LinearLayout.LayoutParams lpc(int bottom) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = bottom;
        return lp;
    }

    private LinearLayout.LayoutParams lpb(int bottom) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(52));
        lp.bottomMargin = bottom;
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        return lp;
    }

    static class Backdrop extends View {
        private final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final RectF dst = new RectF();
        private final Bitmap port;
        private final Bitmap land;

        Backdrop(Context c) {
            super(c);
            port = BitmapFactory.decodeResource(c.getResources(), R.drawable.bg_splash);
            land = BitmapFactory.decodeResource(c.getResources(), R.drawable.bg_land);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            canvas.drawColor(0xFF000000);
            Bitmap art = w > h ? land : port;
            if (art != null && !art.isRecycled()) {
                float s = Math.max((float) w / art.getWidth(), (float) h / art.getHeight());
                float dw = art.getWidth() * s;
                float dh = art.getHeight() * s;
                dst.set((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f);
                canvas.drawBitmap(art, null, dst, p);
            }
        }
    }
}





