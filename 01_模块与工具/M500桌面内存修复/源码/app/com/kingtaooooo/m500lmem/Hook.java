package com.kingtaooooo.m500lmem;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Parcel;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InputStream;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * M500 桌面内存修复 v2.3（loadDrawable 真入口拦截）
 *
 * 桌面上的海贝音乐小部件每次刷封面，都把一张 1000x1000 位图送进 com.android.launcher3
 * （显示区只有 136x119），旧图不回收，累积 148~296 份、592MB~1.18GB。
 *
 * v1.3 覆盖 6 条可能的入口：
 *   Parcel 反序列化 / BitmapFactory 解码 / ImageDecoder 解码 /
 *   ImageView.setImageBitmap / setImageDrawable / setImageURI
 * 大图统一缩到 256，并把原图 recycle。
 *
 * 结构性事实（2027-01-01 桌面图标内存审计，契约条目，勿按旧思路改）：
 *   本机系统**不向桌面投递 TRIM_MEMORY_UI_HIDDEN(20)**。实测把桌面置于后台 6 s 后，
 *   launcher3 的 hasShownUi=true 而 pendingUiClean 仍为 true，即 AMS 侧 pendingUiClean
 *   没有被消费，回调没有发出；实际回收发生在 TRIM_MEMORY_BACKGROUND(40) 或自身生命周期节点。
 *   因此：任何「把清理挂在 L20 / UI_HIDDEN 上」的写法对桌面形同虚设，不要再按 L20 设计；
 *   回收只能挂 L15 RUNNING_CRITICAL / L80 COMPLETE（见 trimHook），主力仍是本类自身的缩图路径。
 *   审计与数据见 02_报告/桌面图标内存审计-2027-01-01.md 第四段 P2。
 *
 * 运行期配置：/data/local/tmp/m500lmem.cfg  verbose shrink max target
 */
public class Hook implements IXposedHookLoadPackage {

    private static int BIG = 512;
    private static int TARGET = 256;
    private static int VERBOSE = 1;
    private static int SHRINK = 1;
    // 帧图上限定为长边 480：桌宠实际显示宽度约 240 px（720×1280 屏），480 已有 2 倍
    // 余量，帧图从 27×2.0MB 降到 27×0.9MB。v2.1 用的 720 是 3 倍过采样，属于白占内存。
    private static int FRAME_TARGET = 480;
    // 仅用于验收：>0 时把桌宠下一次状态切换强行改成 Birthday，用完置 0
    private static int FORCE_BIRTHDAY = 0;
    private static int forceLeft = 0;

    private static int parcelLogs = 0;
    private static int ivLogs = 0;
    private static int decLogs = 0;
    private static int rvLogs = 0;
    private static int idLogs = 0;
    private static int drLogs = 0;
    private static int uriLogs = 0;
    private static int cbLogs = 0;
    private static int csLogs = 0;

    private static final String CFG = "/data/local/tmp/m500lmem.cfg";

    private static void loadCfg() {
        try {
            File f = new File(CFG);
            if (!f.exists()) return;
            BufferedReader r = new BufferedReader(new FileReader(f));
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                int p = line.indexOf('=');
                if (p <= 0) continue;
                String k = line.substring(0, p).trim();
                int v;
                try {
                    v = Integer.parseInt(line.substring(p + 1).trim());
                } catch (Throwable t) {
                    continue;
                }
                if ("verbose".equals(k)) VERBOSE = v;
                else if ("shrink".equals(k)) SHRINK = v;
                else if ("max".equals(k)) BIG = v;
                else if ("target".equals(k)) TARGET = v;
                else if ("frame".equals(k)) FRAME_TARGET = v;
                else if ("forcebirthday".equals(k)) FORCE_BIRTHDAY = v;
            }
            r.close();
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) throws Throwable {
        if (lp == null || lp.packageName == null) return;
        loadCfg();
        if ("com.hiby.widget".equals(lp.packageName) || "com.hiby.music".equals(lp.packageName)) {
            installProviderHooks(lp);
            return;
        }
        if (!"com.android.launcher3".equals(lp.packageName)) return;
        XposedBridge.log("[M500LMem] v2.3 启动 verbose=" + VERBOSE + " shrink=" + SHRINK
                + " max=" + BIG + " target=" + TARGET + " frame=" + FRAME_TARGET + " pid=" + android.os.Process.myPid());

        // G) 内存紧张时放掉帧缓存（v2.2）：帧图是强引用池，进过一次生日动画就一直挂在桌面进程里。
        //    系统发 RUNNING_CRITICAL(15) 或 COMPLETE(80) 时清空集合交给 GC。
        //    不 recycle：Drawable 可能正在播，recycle 会崩。UI_HIDDEN(20) 也不清——本机实测系统
        //    根本不向桌面发这一档（见文件头结构性事实），而且桌面每次被别的应用盖住都会收到它，
        //    清了就变成每次回桌面都要重解一遍动画。
        try {
            XC_MethodHook trimHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        int lv = (Integer) param.args[0];
                        if (lv != 15 && lv != 80) return;
                        int n = framePool.size();
                        int m = frameCache.size();
                        frameCache.clear();
                        framePool.clear();
                        if (n > 0 || m > 0) {
                            XposedBridge.log("[M500LMem] trim lv=" + lv + " 放掉帧缓存 " + n + " 张 / " + m + " 项");
                        }
                    } catch (Throwable t) { }
                }
            };
            XposedHelpers.findAndHookMethod("android.app.Application", lp.classLoader,
                    "onTrimMemory", int.class, trimHook);
            XposedHelpers.findAndHookMethod("android.app.Activity", lp.classLoader,
                    "onTrimMemory", int.class, trimHook);
            XposedBridge.log("[M500LMem] trim 释放钩子 ok");
        } catch (Throwable t) {
            XposedBridge.log("[M500LMem] trim 钩子 FAIL: " + t);
        }

        // F) 验收专用：把桌宠的随机状态改成 Birthday，用于复现 149 帧解码
        if (FORCE_BIRTHDAY > 0) {
            try {
                forceLeft = FORCE_BIRTHDAY;
                Class<?> smCls = XposedHelpers.findClass(
                        "com.android.launcher3.floatmiku.statemachine.StateMachine", lp.classLoader);
                Class<?> stType = XposedHelpers.findClass(
                        "com.android.launcher3.floatmiku.statemachine.state.StateType", lp.classLoader);
                final Class<?> stTypeF = stType;
                XposedBridge.hookAllMethods(smCls, "nextState", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (forceLeft <= 0) return;
                            forceLeft--;
                            Object sm = param.thisObject;
                            Object map = XposedHelpers.getObjectField(sm, "statesMap");
                            Object bd = XposedHelpers.getStaticObjectField(stTypeF, "Birthday");
                            if (!(map instanceof java.util.Map)) return;
                            Object st = ((java.util.Map) map).get(bd);
                            if (st == null) return;
                            XposedHelpers.setObjectField(sm, "currentState", st);
                            XposedHelpers.callMethod(st, "enter");
                            XposedBridge.log("[M500LMem] 验收：强制进入 Birthday 状态，剩余=" + forceLeft);
                        } catch (Throwable t) { XposedBridge.log(t); }
                    }
                });
                XposedBridge.log("[M500LMem] 强制生日状态钩子 ok 次数=" + FORCE_BIRTHDAY);
            } catch (Throwable t) {
                XposedBridge.log("[M500LMem] 强制生日状态钩子 FAIL: " + t);
            }
        }

        // A) Parcel 反序列化
        try {
            Class<?> bmpCls = XposedHelpers.findClass("android.graphics.Bitmap", lp.classLoader);
            Object creator = XposedHelpers.getStaticObjectField(bmpCls, "CREATOR");
            Class<?> creatorCls = creator.getClass();
            XposedHelpers.findAndHookMethod(creatorCls, "createFromParcel", Parcel.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Bitmap b = asBitmap(param.getResult());
                        if (b == null) return;
                        parcelLogs++;
                        logBig("parcel", b, parcelLogs);
                        if (SHRINK == 1) {
                            Bitmap small = shrinkOne(b, "parcel");
                            if (small != null) param.setResult(small);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(t);
                    }
                }
            });
            XposedBridge.log("[M500LMem] parcel hook ok: " + creatorCls.getName());
        } catch (Throwable t) {
            XposedBridge.log("[M500LMem] parcel hook FAIL: " + t);
        }

        // B) BitmapFactory 解码
        try {
            XC_MethodHook decHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Bitmap b = asBitmap(param.getResult());
                        if (b == null) return;
                        decLogs++;
                        logBig("decode", b, decLogs);
                        if (SHRINK == 1 && isBig(b)) {
                            Bitmap small = shrinkOne(b, "decode");
                            if (small != null) param.setResult(small);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(t);
                    }
                }
            };
            XposedHelpers.findAndHookMethod("android.graphics.BitmapFactory", lp.classLoader,
                    "decodeStream", InputStream.class, Rect.class, BitmapFactory.Options.class, decHook);
            XposedHelpers.findAndHookMethod("android.graphics.BitmapFactory", lp.classLoader,
                    "decodeFile", String.class, BitmapFactory.Options.class, decHook);
            XposedHelpers.findAndHookMethod("android.graphics.BitmapFactory", lp.classLoader,
                    "decodeByteArray", byte[].class, int.class, int.class, BitmapFactory.Options.class, decHook);
            XposedHelpers.findAndHookMethod("android.graphics.BitmapFactory", lp.classLoader,
                    "decodeFileDescriptor", java.io.FileDescriptor.class, Rect.class, BitmapFactory.Options.class, decHook);
            XposedBridge.log("[M500LMem] bitmapfactory hook ok");
        } catch (Throwable t) {
            XposedBridge.log("[M500LMem] bitmapfactory hook FAIL: " + t);
        }

        // C) ImageDecoder 解码（Android 10+ 新路径，绕开 BitmapFactory）
        try {
            XC_MethodHook idHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object r = param.getResult();
                        Bitmap b = asBitmap(r);
                        if (b != null) {
                            idLogs++;
                            logBig("imagedecoder", b, idLogs);
                            if (SHRINK == 1 && isBig(b)) {
                                Bitmap small = shrinkOne(b, "imagedecoder");
                                if (small != null) param.setResult(small);
                            }
                            return;
                        }
                        if (r instanceof BitmapDrawable) {
                            Bitmap db = ((BitmapDrawable) r).getBitmap();
                            if (db != null) {
                                drLogs++;
                                logBig("imagedecoder-drawable", db, drLogs);
                                if (SHRINK == 1 && isBig(db)) {
                                    Bitmap small = scaleOnly(db);
                                    if (small != null) {
                                        param.setResult(new BitmapDrawable(null, small));
                                    }
                                }
                            }
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(t);
                    }
                }
            };
            Class<?> srcCls = XposedHelpers.findClass("android.graphics.ImageDecoder$Source", lp.classLoader);
            Class<?> lisCls = XposedHelpers.findClass("android.graphics.ImageDecoder$OnHeaderDecodedListener", lp.classLoader);
            XposedHelpers.findAndHookMethod("android.graphics.ImageDecoder", lp.classLoader, "decodeBitmap",
                    srcCls, lisCls, idHook);
            XposedHelpers.findAndHookMethod("android.graphics.ImageDecoder", lp.classLoader, "decodeBitmap",
                    srcCls, idHook);
            XposedHelpers.findAndHookMethod("android.graphics.ImageDecoder", lp.classLoader, "decodeDrawable",
                    srcCls, lisCls, idHook);
            XposedHelpers.findAndHookMethod("android.graphics.ImageDecoder", lp.classLoader, "decodeDrawable",
                    srcCls, idHook);
            XposedBridge.log("[M500LMem] imagedecoder hook ok");
        } catch (Throwable t) {
            XposedBridge.log("[M500LMem] imagedecoder hook FAIL: " + t);
        }

        // C2) 位图创建/缩放路径（v1.6 诊断）：谁在桌面进程里造出大图，就打谁的调用栈
        try {
            XC_MethodHook cbHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Bitmap b = asBitmap(param.getResult());
                        if (b == null) return;
                        cbLogs++;
                        logBigStack("createBitmap", b, cbLogs);
                    } catch (Throwable t) { XposedBridge.log(t); }
                }
            };
            XC_MethodHook csHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object a0 = (param.args != null && param.args.length > 0) ? param.args[0] : null;
                        Bitmap src = asBitmap(a0);
                        Bitmap out = asBitmap(param.getResult());
                        csLogs++;
                        if (src != null && isBig(src)) {
                            logBigStack("createScaledBitmap SRC", src, csLogs);
                        } else if (out != null && isBig(out)) {
                            logBigStack("createScaledBitmap OUT", out, csLogs);
                        }
                    } catch (Throwable t) { XposedBridge.log(t); }
                }
            };
            Class<?> bmpC = XposedHelpers.findClass("android.graphics.Bitmap", lp.classLoader);
            XposedHelpers.findAndHookMethod(bmpC, "createScaledBitmap",
                    Bitmap.class, int.class, int.class, boolean.class, csHook);
            try {
                XposedHelpers.findAndHookMethod(bmpC, "createBitmap",
                        Bitmap.class, int.class, int.class, int.class, int.class,
                        android.graphics.Matrix.class, boolean.class, cbHook);
                XposedBridge.log("[M500LMem] createBitmap7 hook ok");
            } catch (Throwable t1) { XposedBridge.log("[M500LMem] createBitmap7 FAIL: " + t1); }
            try {
                XposedHelpers.findAndHookMethod(bmpC, "createBitmap",
                        int.class, int.class, Bitmap.Config.class, cbHook);
                XposedBridge.log("[M500LMem] createBitmap3 hook ok");
            } catch (Throwable t2) { XposedBridge.log("[M500LMem] createBitmap3 FAIL: " + t2); }
            XposedBridge.log("[M500LMem] scaled hook ok");
        } catch (Throwable t) {
            XposedBridge.log("[M500LMem] create hook FAIL: " + t);
        }

        // E) 根因：floatmiku 生日动画把 149 张 1000×1000 的 birthdayNN.png 全尺寸解码并全部保留
        //    （149×4MB≈596MB，且其中只有 27 种不同内容）。这里把每一帧按显示尺寸重采样并做
        //    内容去重，相同画面的不同帧共用一个位图。
        try {
            XC_MethodHook bdHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object d = param.getResult();
                        gdLogs++;
                        if (gdLogs <= 5) {
                            String cn = (d == null) ? "null" : d.getClass().getName();
                            String nm;
                            try {
                                nm = ((Resources) param.thisObject).getResourceEntryName(((Integer) param.args[0]).intValue());
                            } catch (Throwable t) { nm = "?"; }
                            int bw = -1, bh = -1;
                            if (d instanceof BitmapDrawable) {
                                Bitmap tb = ((BitmapDrawable) d).getBitmap();
                                if (tb != null) { bw = tb.getWidth(); bh = tb.getHeight(); }
                            }
                            XposedBridge.log("[M500LMem] getDrawable #" + gdLogs + " name=" + nm
                                    + " -> " + cn + " " + bw + "x" + bh);
                        }
                        if (!(d instanceof BitmapDrawable)) return;
                        Bitmap b = ((BitmapDrawable) d).getBitmap();
                        if (b == null || !isBig(b)) return;
                        Resources res = (Resources) param.thisObject;
                        int id = ((Integer) param.args[0]).intValue();
                        String name;
                        try {
                            name = res.getResourceEntryName(id);
                        } catch (Throwable t) {
                            return;
                        }
                        if (name == null || !name.startsWith("birthday")) return;
                        Drawable cached = frameCache.get(id);
                        if (cached == null) {
                            Bitmap small = sharedFrame(b);
                            if (small == null) return;
                            BitmapDrawable nb = new BitmapDrawable(res, small);
                            int origW = ((Drawable) d).getIntrinsicWidth();
                            int dmDpi = res.getDisplayMetrics().densityDpi;
                            if (origW > 0 && dmDpi > 0) {
                                int dens = Math.round(small.getWidth() * (float) dmDpi / origW);
                                if (dens > 0) small.setDensity(dens);
                            }
                            cached = nb;
                            frameCache.put(id, cached);
                            frameLogs++;
                            if (frameLogs <= 6) {
                                XposedBridge.log("[M500LMem] 生日帧 " + name + " "
                                        + b.getWidth() + "x" + b.getHeight() + " -> "
                                        + small.getWidth() + "x" + small.getHeight());
                            }
                        }
                        param.setResult(cached);
                    } catch (Throwable t) { XposedBridge.log(t); }
                }
            };
            Class<?> themeCls = XposedHelpers.findClass("android.content.res.Resources$Theme", lp.classLoader);
            XposedHelpers.findAndHookMethod("android.content.res.Resources", lp.classLoader,
                    "getDrawable", int.class, bdHook);
            XposedHelpers.findAndHookMethod("android.content.res.Resources", lp.classLoader,
                    "getDrawable", int.class, themeCls, bdHook);
            try {
                XposedHelpers.findAndHookMethod("android.content.res.Resources", lp.classLoader,
                        "getDrawableForDensity", int.class, int.class, themeCls, bdHook);
                XposedHelpers.findAndHookMethod("android.content.res.Resources", lp.classLoader,
                        "getDrawableForDensity", int.class, int.class, bdHook);
            } catch (Throwable t3) { XposedBridge.log("[M500LMem] getDrawableForDensity 不可用: " + t3); }
            XposedBridge.log("[M500LMem] birthday 帧钩子 ok");
        } catch (Throwable t) {
            XposedBridge.log("[M500LMem] birthday 帧钩子 FAIL: " + t);
        }

        // E1) 真正的入口（simpleperf 实测调用链）：
        //     AnimationDrawable.inflate -> inflateChildElements -> TypedArray.getDrawableForDensity
        //     -> ResourcesImpl.loadDrawable -> loadDrawableForCookie -> decodeImageDrawable
        //     -> ImageDecoder.decodeDrawableImpl。既绕过公开 getDrawable，也绕过 Resources 包装层。
        //     所以直接挂 ResourcesImpl.loadDrawable 的所有重载，命中大图即降采样+内容去重。
        try {
            XC_MethodHook ldB = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object d = param.getResult();
                        if (d == null) return;
                        Resources res = null;
                        int rid = 0;
                        if (param.args != null) {
                            for (int i = 0; i < param.args.length; i++) {
                                Object a = param.args[i];
                                if (a == null) continue;
                                if (res == null && a instanceof Resources) {
                                    res = (Resources) a;
                                } else if (rid == 0 && a.getClass().getName().equals("android.content.res.TypedValue")) {
                                    try {
                                        java.lang.reflect.Field rf = a.getClass().getField("resourceId");
                                        rid = rf.getInt(a);
                                    } catch (Throwable t) { }
                                }
                            }
                        }
                        if (res == null && param.thisObject instanceof Resources) res = (Resources) param.thisObject;
                        if (d instanceof android.graphics.drawable.AnimationDrawable) {
                            animLogs++;
                            if (animLogs <= 5) {
                                XposedBridge.log("[M500LMem] loadDrawable 得到帧动画 "
                                        + ((android.graphics.drawable.AnimationDrawable) d).getNumberOfFrames()
                                        + " 帧");
                            }
                            return;
                        }
                        if (!(d instanceof BitmapDrawable)) return;
                        Bitmap b = ((BitmapDrawable) d).getBitmap();
                        if (b == null || b.isRecycled()) return;
                        ldLogs++;
                        String nm = "?";
                        try {
                            if (res != null && rid != 0) nm = res.getResourceEntryName(rid);
                        } catch (Throwable t) { }
                        if (ldLogs <= 5) {
                            XposedBridge.log("[M500LMem] loadDrawable #" + ldLogs + " name=" + nm
                                    + " " + b.getWidth() + "x" + b.getHeight()
                                    + " " + b.getConfig() + " big=" + isBig(b));
                        }
                        if (!isBig(b)) return;
                        Bitmap small = sharedFrame(b);
                        if (small == null || small == b) return;
                        BitmapDrawable nb = new BitmapDrawable(res, small);
                        try {
                            int origW = b.getWidth();
                            int dmDpi = (res != null) ? res.getDisplayMetrics().densityDpi : 320;
                            if (origW > 0 && dmDpi > 0) {
                                int dens = Math.round(small.getWidth() * (float) dmDpi / origW);
                                if (dens > 0) small.setDensity(dens);
                            }
                        } catch (Throwable t) { }
                        param.setResult(nb);
                        frameLogs++;
                        if (frameLogs <= 5) {
                            XposedBridge.log("[M500LMem] loadDrawable 帧缩放 " + nm + " "
                                    + b.getWidth() + "x" + b.getHeight() + " -> "
                                    + small.getWidth() + "x" + small.getHeight()
                                    + " 累计=" + frameLogs);
                        }
                    } catch (Throwable t) { XposedBridge.log(t); }
                }
            };
            int n1 = XposedBridge.hookAllMethods(Resources.class, "loadDrawable", ldB).size();
            Class<?> implCls = XposedHelpers.findClass("android.content.res.ResourcesImpl", lp.classLoader);
            int n2 = XposedBridge.hookAllMethods(implCls, "loadDrawable", ldB).size();
            XposedBridge.log("[M500LMem] loadDrawable 钩子 ok：Resources=" + n1 + " ResourcesImpl=" + n2);
        } catch (Throwable t) {
            XposedBridge.log("[M500LMem] loadDrawable 钩子 FAIL: " + t);
        }

        // E2) 桌宠帧动画的真正入口：AnimationDrawable.addFrame 逐帧加入 1000×1000 的 birthdayNN
        try {
            XC_MethodHook afHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object d = (param.args != null && param.args.length > 0) ? param.args[0] : null;
                        if (!(d instanceof BitmapDrawable)) return;
                        Bitmap b = ((BitmapDrawable) d).getBitmap();
                        if (b == null || !isBig(b)) return;
                        Bitmap small = sharedFrame(b);
                        if (small == null) return;
                        param.args[0] = new BitmapDrawable(null, small);
                        frameLogs++;
                        if (frameLogs <= 8) {
                            XposedBridge.log("[M500LMem] 动画帧缩放 " + b.getWidth() + "x" + b.getHeight()
                                    + " -> " + small.getWidth() + "x" + small.getHeight()
                                    + " 累计=" + frameLogs);
                        }
                    } catch (Throwable t) { XposedBridge.log(t); }
                }
            };
            XposedHelpers.findAndHookMethod("android.graphics.drawable.AnimationDrawable", lp.classLoader,
                    "addFrame", Drawable.class, int.class, afHook);
            XposedBridge.log("[M500LMem] AnimationDrawable.addFrame 钩子 ok");
        } catch (Throwable t) {
            XposedBridge.log("[M500LMem] AnimationDrawable 钩子 FAIL: " + t);
        }

        // D) ImageView.setImageBitmap
        try {
            XposedHelpers.findAndHookMethod("android.widget.ImageView", lp.classLoader,
                    "setImageBitmap", Bitmap.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Bitmap b = asBitmap(param.args[0]);
                                if (b == null) return;
                                ivLogs++;
                                logBig("setImageBitmap", b, ivLogs);
                                if (SHRINK == 1 && isBig(b)) {
                                    Bitmap small = shrinkOne(b, "imageview");
                                    if (small != null) param.args[0] = small;
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(t);
                            }
                        }
                    });
            XposedBridge.log("[M500LMem] imageview.setImageBitmap hook ok");
        } catch (Throwable t) {
            XposedBridge.log("[M500LMem] imageview.setImageBitmap hook FAIL: " + t);
        }

        // E) ImageView.setImageDrawable
        try {
            XposedHelpers.findAndHookMethod("android.widget.ImageView", lp.classLoader,
                    "setImageDrawable", Drawable.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object d = param.args[0];
                                if (!(d instanceof BitmapDrawable)) return;
                                Bitmap b = ((BitmapDrawable) d).getBitmap();
                                if (b == null) return;
                                drLogs++;
                                logBig("setImageDrawable", b, drLogs);
                                // 只替换成缩略图，绝不 recycle：原图可能还被微件/RemoteViews 引用，
                                // 回收会导致下一次绘制用已回收位图（v1.3 的“微件加载错误”就是这么来的）。
                                if (SHRINK == 1 && isBig(b)) {
                                    Bitmap small = scaleOnly(b);
                                    if (small != null) {
                                        param.args[0] = new BitmapDrawable(null, small);
                                    }
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(t);
                            }
                        }
                    });
            XposedBridge.log("[M500LMem] imageview.setImageDrawable hook ok");
        } catch (Throwable t) {
            XposedBridge.log("[M500LMem] imageview.setImageDrawable hook FAIL: " + t);
        }

        // F) ImageView.setImageURI（RemoteViews 的 setImageViewUri 走这里）
        try {
            XposedHelpers.findAndHookMethod("android.widget.ImageView", lp.classLoader,
                    "setImageURI", Uri.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                uriLogs++;
                                if (VERBOSE == 1 && (uriLogs <= 5 || uriLogs % 200 == 0)) {
                                    XposedBridge.log("[M500LMem] setImageURI 第" + uriLogs + "次 " + param.args[0]);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(t);
                            }
                        }
                    });
            XposedBridge.log("[M500LMem] imageview.setImageURI hook ok");
        } catch (Throwable t) {
            XposedBridge.log("[M500LMem] imageview.setImageURI hook FAIL: " + t);
        }

        // G) RemoteViews 应用（看动作清单）
        if (VERBOSE == 1) {
            try {
                XposedHelpers.findAndHookMethod("android.widget.RemoteViews", lp.classLoader, "apply",
                        Context.class, ViewGroup.class, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                try {
                                    rvLogs++;
                                    if (rvLogs <= 5 || rvLogs % 200 == 0) {
                                        String s = String.valueOf(param.thisObject);
                                        if (s.length() > 700) s = s.substring(0, 700);
                                        XposedBridge.log("[M500LMem] rv#" + rvLogs + " " + s);
                                    }
                                } catch (Throwable t) {
                                    XposedBridge.log(t);
                                }
                            }
                        });
                XposedHelpers.findAndHookMethod("android.widget.RemoteViews", lp.classLoader, "applyAsync",
                        Context.class, ViewGroup.class, XposedHelpers.findClass("android.widget.RemoteViews$AsyncApplyParams", lp.classLoader), new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                try {
                                    rvLogs++;
                                    if (rvLogs <= 5 || rvLogs % 200 == 0) {
                                        String s = String.valueOf(param.thisObject);
                                        if (s.length() > 700) s = s.substring(0, 700);
                                        XposedBridge.log("[M500LMem] rvAsync#" + rvLogs + " " + s);
                                    }
                                } catch (Throwable t) {
                                    XposedBridge.log(t);
                                }
                            }
                        });
                XposedBridge.log("[M500LMem] remoteviews hook ok");
            } catch (Throwable t) {
                XposedBridge.log("[M500LMem] remoteviews hook FAIL: " + t);
            }
        }

        // H) AppWidgetHostView.updateAppWidget：打印每次下发到桌面的 RemoteViews 动作清单
        try {
            XposedHelpers.findAndHookMethod("android.appwidget.AppWidgetHostView", lp.classLoader,
                    "updateAppWidget", XposedHelpers.findClass("android.widget.RemoteViews", lp.classLoader), new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                rvLogs++;
                                if (rvLogs <= 5 || rvLogs % 200 == 0) {
                                    String s = String.valueOf(param.args[0]);
                                    if (s.length() > 900) s = s.substring(0, 900);
                                    XposedBridge.log("[M500LMem] host#" + rvLogs + " " + s);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(t);
                            }
                        }
                    });
            XposedBridge.log("[M500LMem] appwidgethostview hook ok");
        } catch (Throwable t) {
            XposedBridge.log("[M500LMem] appwidgethostview hook FAIL: " + t);
        }
    }

    private static Bitmap asBitmap(Object o) {
        return (o instanceof Bitmap) ? (Bitmap) o : null;
    }

    private static boolean isBig(Bitmap b) {
        return b.getWidth() >= BIG || b.getHeight() >= BIG;
    }

    private static void logBigStack(String tag, Bitmap b, int n) {
        try {
            if (b == null || n > 8) return;
            int w = b.getWidth();
            int h = b.getHeight();
            if (w < BIG && h < BIG) return;
            // v2.3：只留一行摘要（原来打 10 层完整栈，110 s 内日志就到 12 KB/min，排障时纯噪音）。
            // 仍保留首个项目内调用点，够定位到是哪个入口放进来这张大图。
            StackTraceElement[] st = new Throwable().getStackTrace();
            String at = "";
            for (int i = 0; i < st.length; i++) {
                String cn = st[i].getClassName();
                if (cn == null) continue;
                // 跳过观察者自己与框架/Xposed 桥管道，只留真正把大图放进来的那一层。
                // 只打 类.方法:行，不打文件名——发行包里文件名是 r8-map-id 一长串，纯噪声。
                if (cn.startsWith("com.kingtaooooo") || cn.startsWith("de.robv")
                        || cn.startsWith("java.") || cn.startsWith("com.android.internal.os")
                        || cn.startsWith("android.os.") || cn.contains("XposedBridge")) {
                    continue;
                }
                at = st[i].getClassName() + "." + st[i].getMethodName() + ":" + st[i].getLineNumber();
                at = " at " + at;
                break;
            }
            XposedBridge.log("[M500LMem] ALLOC " + tag + " " + w + "x" + h
                    + " " + b.getConfig() + " bytes=" + b.getByteCount() + at);
        } catch (Throwable t) { XposedBridge.log(t); }
    }

    private static void logBig(String tag, Bitmap b, int n) {
        if (b == null) return;
        if (!isBig(b)) return;
        if (VERBOSE != 1) return;
        if (n > 20 && n % 100 != 0) return;
        XposedBridge.log("[M500LMem] " + tag + " " + b.getWidth() + "x" + b.getHeight()
                + " 第" + n + "次 " + b.getConfig());
    }

    // ===== 微件提供方（com.hiby.widget / com.hiby.music）侧的根因修复 =====
    // 官方文档：用 partiallyUpdateAppWidget 塞 setImageViewBitmap 会把新动作追加到
    // system_server 缓存的 RemoteViews 上，旧图不会释放，直到下一次“完整” updateAppWidget。
    // 海贝音乐卡每秒刷新一次进度，如果每次都塞同一张封面位图，就会一秒泄漏一张。
    // 对策：同一视图、同一张内容相同的位图，第二次起直接拦掉，不再生成这个动作。
    private static final java.util.HashMap<Integer, Bitmap> lastSent = new java.util.HashMap<Integer, Bitmap>();
    private static int pvSet = 0, pvSkip = 0, upFull = 0, upPart = 0;

    private static void installProviderHooks(XC_LoadPackage.LoadPackageParam lp) {
        try {
            XposedHelpers.findAndHookMethod("android.widget.RemoteViews", lp.classLoader,
                    "setImageViewBitmap", int.class, Bitmap.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Bitmap b = asBitmap(param.args[1]);
                                if (b == null) return;
                                int id = ((Integer) param.args[0]).intValue();
                                Bitmap prev = lastSent.get(id);
                                boolean dup = prev != null && prev != b
                                        && !prev.isRecycled() && !b.isRecycled()
                                        && prev.getWidth() == b.getWidth()
                                        && prev.getHeight() == b.getHeight()
                                        && prev.sameAs(b);
                                if (dup) {
                                    pvSkip++;
                                    if (pvSkip <= 5 || pvSkip % 200 == 0) {
                                        XposedBridge.log("[M500LMem] 跳过重复封面 view=" + id
                                                + " " + b.getWidth() + "x" + b.getHeight() + " 累计跳过=" + pvSkip);
                                    }
                                    param.setResult(null);
                                    return;
                                }
                                lastSent.put(id, b);
                                pvSet++;
                                if (pvSet <= 8) {
                                    XposedBridge.log("[M500LMem] 发送封面 view=" + id + " "
                                            + b.getWidth() + "x" + b.getHeight() + " " + b.getConfig());
                                }
                            } catch (Throwable t) { XposedBridge.log(t); }
                        }
                    });
            XposedBridge.log("[M500LMem] provider setImageViewBitmap hook ok");
        } catch (Throwable t) {
            XposedBridge.log("[M500LMem] provider bitmap hook FAIL: " + t);
        }

        try {
            Class<?> rvCls = XposedHelpers.findClass("android.widget.RemoteViews", lp.classLoader);
            XC_MethodHook full = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    upFull++;
                    if (upFull <= 5 || upFull % 100 == 0) {
                        XposedBridge.log("[M500LMem] updateAppWidget(完整) 第" + upFull + "次");
                    }
                }
            };
            XC_MethodHook part = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    upPart++;
                    if (upPart <= 5 || upPart % 100 == 0) {
                        XposedBridge.log("[M500LMem] partiallyUpdateAppWidget(局部) 第" + upPart + "次");
                    }
                }
            };
            XposedHelpers.findAndHookMethod("android.appwidget.AppWidgetManager", lp.classLoader,
                    "updateAppWidget", int[].class, rvCls, full);
            XposedHelpers.findAndHookMethod("android.appwidget.AppWidgetManager", lp.classLoader,
                    "updateAppWidget", int.class, rvCls, full);
            XposedHelpers.findAndHookMethod("android.appwidget.AppWidgetManager", lp.classLoader,
                    "partiallyUpdateAppWidget", int[].class, rvCls, part);
            XposedHelpers.findAndHookMethod("android.appwidget.AppWidgetManager", lp.classLoader,
                    "partiallyUpdateAppWidget", int.class, rvCls, part);
            XposedBridge.log("[M500LMem] provider update 方式统计 hook ok");
        } catch (Throwable t) {
            XposedBridge.log("[M500LMem] provider update hook FAIL: " + t);
        }
    }

    // 去重缓存必须强引用：AnimationDrawable.inflate 会对同一资源反复取图，
    // 一旦弱化就会每次重新解码 149 帧（实测 PSS 反而从 201MB 涨到 335MB）。
    // 因此用强引用 + 硬上限：最多缓存 FRAME_POOL_MAX 张 720 图，超出后不再纳入（不回收别人的位图）。
    private static final java.util.HashMap<Integer, Drawable> frameCache = new java.util.HashMap<Integer, Drawable>();
    private static final java.util.ArrayList<Bitmap> framePool = new java.util.ArrayList<Bitmap>();
    private static final int FRAME_POOL_MAX = 64;
    private static int frameLogs = 0;
    private static int gdLogs = 0;
    private static int ldLogs = 0;
    private static int animLogs = 0;

    /** 把 1000×1000 的生日动画帧缩到显示尺寸；相同画面复用同一张位图。 */
    private static Bitmap sharedFrame(Bitmap src) {
        try {
            if (src == null || src.isRecycled()) return null;
            if (src.getConfig() == Bitmap.Config.HARDWARE) return null;
            int w = src.getWidth();
            int h = src.getHeight();
            float sc = (float) FRAME_TARGET / Math.max(w, h);
            if (sc >= 1f) return null;
            int nw = Math.max(1, Math.round(w * sc));
            int nh = Math.max(1, Math.round(h * sc));
            Bitmap small = Bitmap.createScaledBitmap(src, nw, nh, true);
            if (small == null || small == src) return null;
            for (int i = 0; i < framePool.size(); i++) {
                Bitmap p = framePool.get(i);
                if (p == null || p.isRecycled()) continue;
                if (p.getWidth() == small.getWidth() && p.getHeight() == small.getHeight()
                        && p.sameAs(small)) {
                    small.recycle();
                    return p;
                }
            }
            if (framePool.size() < FRAME_POOL_MAX) framePool.add(small);
            return small;
        } catch (Throwable t) {
            XposedBridge.log(t);
            return null;
        }
    }

    private static Bitmap scaleOnly(Bitmap bm) {
        try {
            if (bm == null || bm.isRecycled()) return null;
            int w = bm.getWidth();
            int h = bm.getHeight();
            if (w < BIG && h < BIG) return null;
            if (bm.getConfig() == Bitmap.Config.HARDWARE) return null;
            float sc = (float) TARGET / Math.max(w, h);
            int nw = Math.max(1, Math.round(w * sc));
            int nh = Math.max(1, Math.round(h * sc));
            Bitmap small = Bitmap.createScaledBitmap(bm, nw, nh, true);
            if (small == null || small == bm) return null;
            if (VERBOSE == 1) {
                XposedBridge.log("[M500LMem] scale(不回收) " + w + "x" + h + " -> " + nw + "x" + nh);
            }
            return small;
        } catch (Throwable t) {
            XposedBridge.log(t);
            return null;
        }
    }

    private static Bitmap shrinkOne(Bitmap bm, String src) {
        if (bm == null) return null;
        try {
            if (bm.isRecycled()) return null;
            int w = bm.getWidth();
            int h = bm.getHeight();
            if (w < BIG && h < BIG) return null;
            Bitmap.Config cfg = bm.getConfig();
            if (cfg == Bitmap.Config.HARDWARE) return null;
            float sc = (float) TARGET / Math.max(w, h);
            int nw = Math.max(1, Math.round(w * sc));
            int nh = Math.max(1, Math.round(h * sc));
            Bitmap small = Bitmap.createScaledBitmap(bm, nw, nh, true);
            if (small == null || small == bm) return null;
            if (VERBOSE == 1) {
                XposedBridge.log("[M500LMem] shrink " + src + " " + w + "x" + h + " -> " + nw + "x" + nh);
            }
            bm.recycle();
            return small;
        } catch (Throwable t) {
            XposedBridge.log(t);
            return null;
        }
    }
}
