package com.kingtaooooo.m500.nowakeonplug;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import java.io.FileInputStream;

/**
 * M500 插电防亮屏 v1.4
 * 作用域：系统框架（system_server）
 *
 * 目的：这台机器在充电中，framework 层的 battery 状态会抖动（误报 AC/USB 未供电），
 *      PowerManagerService 因此反复判定"插入/拔出"并唤醒屏幕，导致息屏下突然亮屏且常亮。
 *
 * 判据：物理供电是否在线（mp2731-charger 的 online 节点，直读 sysfs，
 *      读不到再退回 Magisk 模块导出的 sys.m500.chg_online 属性）。
 *      v1.4：不再读 tcpm-source-psy 的 online —— 该节点在 SELinux 里是 u:object_r:sysfs:s0，
 *      system_server 域无权读，每次读都失败并留下一条 avc 审计记录（实测插着线时每 8 秒一次，
 *      累积几千条）。mp2731-charger/online 是 sysfs_batteryinfo，本来就是给 framework 读的。
 * 策略：
 *   1) 供电在线 + 上一次也在线（充电中又收到插拔判定）= 抖动，抑制唤醒；
 *   2) 供电在线 + 上一次离线（真的插上线）= 放行一次，给用户插入反馈；
 *   3) 供电离线（真的拔线）= 放行；
 *   4) 判据读不到 = 放行，保持系统原生行为，不冒险。
 *
 * 作者：KingTaooooo
 */
public class NoWakeOnPlug implements IXposedHookLoadPackage {

    private static final String TAG = "[M500NoWake] ";
    private static final String PROP_ONLINE = "sys.m500.chg_online";
    private static final String[] ONLINE_PATHS = {
            "/sys/class/power_supply/mp2731-charger/online"
    };

    /** 0=未探测 1=sysfs 可读 -1=sysfs 不可读 */
    private static int sysfsState = 0;
    /** 上一次采样到的物理供电状态：-1 未知 0 离线 1 在线（只用于发现 0→1 的真插入） */
    private static int lastSeen = -1;
    /** 最近一次"物理供电从离线变在线"的时刻；0 表示没有待消费的真插入 */
    private static long lastInsertAt = 0L;
    /** 真插入后允许放行的时间窗（毫秒） */
    private static final long INSERT_WINDOW_MS = 3000L;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) throws Throwable {
        if (!"android".equals(lp.packageName)) {
            return;
        }
        try {
            Class<?> pms = Class.forName("com.android.server.power.PowerManagerService", false, lp.classLoader);
            XposedBridge.log(TAG + "v1.4 hooked: " + pms.getName());
            probeSysfs();

            XposedBridge.hookAllMethods(pms, "shouldWakeUpWhenPluggedOrUnpluggedLocked", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (!Boolean.TRUE.equals(param.getResult())) {
                        return; // 系统本来就没打算唤醒，不用管
                    }
                    int on = readOnline();
                    observe(on);                 // 先把"刚从离线变在线"识别出来
                    boolean permit;
                    if (on == 1) {
                        // 物理在充电：只有最近一次真插入的 3 秒窗口内才放行，其余都是抖动
                        long now = System.currentTimeMillis();
                        permit = lastInsertAt > 0 && (now - lastInsertAt) < INSERT_WINDOW_MS;
                        if (permit) {
                            lastInsertAt = 0L; // 一次真插入只放行一次
                        }
                    } else {
                        permit = true;                // 离线或判据不可用：交给系统原生处理
                    }
                    if (permit) {
                        XposedBridge.log(TAG + "pass plug/unplug wake, online=" + on);
                    } else {
                        param.setResult(Boolean.FALSE);
                        XposedBridge.log(TAG + "suppressed fake plug/unplug wake, online=" + on);
                    }
                }
            });

            XposedBridge.hookAllMethods(pms, "handleBatteryStateChangedLocked", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    observe(readOnline());     // 拔线时不会被唤醒，靠这里把离线状态记下来
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "init failed: " + t);
        }
    }

    private static void probeSysfs() {
        int v = readSysfs();
        if (v >= 0) {
            sysfsState = 1;
            XposedBridge.log(TAG + "sysfs online readable, value=" + v);
        } else {
            sysfsState = -1;
            XposedBridge.log(TAG + "sysfs online NOT readable, fallback to prop " + PROP_ONLINE);
        }
    }

    private static int readSysfs() {
        for (String p : ONLINE_PATHS) {
            FileInputStream in = null;
            try {
                in = new FileInputStream(p);
                byte[] buf = new byte[8];
                int n = in.read(buf);
                if (n <= 0) continue;
                String s = new String(buf, 0, n).trim();
                if (s.startsWith("1")) return 1;
                if (s.startsWith("0")) return 0;
            } catch (Throwable ignored) {
                // 继续尝试下一个节点
            } finally {
                if (in != null) {
                    try { in.close(); } catch (Throwable ignored) { }
                }
            }
        }
        return -1;
    }

    private static int readOnline() {
        if (sysfsState != -1) {
            int v = readSysfs();
            if (v >= 0) return v;
            if (sysfsState == 1) sysfsState = -1;
        }
        String p = getProp(PROP_ONLINE);
        if ("1".equals(p)) return 1;
        if ("0".equals(p)) return 0;
        return -1;
    }

    /**
     * 记录最新的物理供电状态；检测到"离线→在线"时打上真插入时间戳。
     * 拔线时 PowerManagerService 通常不唤醒屏幕，所以不能只靠唤醒回调更新状态，
     * 否则拔完再插会被误判成充电中的抖动。
     */
    private static void observe(int on) {
        if (on < 0 || on == lastSeen) {
            return;
        }
        if (on == 1 && lastSeen == 0) {
            lastInsertAt = System.currentTimeMillis();
            XposedBridge.log(TAG + "real insert, online=1");
        } else {
            XposedBridge.log(TAG + "online -> " + on);
        }
        lastSeen = on;
    }

    private static String getProp(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method m = sp.getMethod("get", String.class);
            Object v = m.invoke(null, key);
            return v == null ? "" : v.toString();
        } catch (Throwable t) {
            return "";
        }
    }
}
