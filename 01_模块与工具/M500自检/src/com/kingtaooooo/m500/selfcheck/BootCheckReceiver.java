package com.kingtaooooo.m500.selfcheck;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.util.List;

/**
 * 开机自检：开完机自动跑一遍，只在有问题时发一条通知，正常时不打扰。
 * 作者：KingTaooooo
 */
public class BootCheckReceiver extends BroadcastReceiver {

    private static final String CH = "m500_selfcheck";

    @Override
    public void onReceive(final Context ctx, Intent intent) {
        String action = intent == null ? "" : intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)) {
            return;
        }
        final PendingResult pr = goAsync();
        new Thread(new Runnable() {
            public void run() {
                try {
                    // 开机时各模块/系统界面还在启动，等一下再查更准
                    Thread.sleep(15000);
                    List<Checks.Item> items = Checks.run(ctx);
                    int bad = 0;
                    StringBuilder msg = new StringBuilder();
                    for (Checks.Item it : items) {
                        if (it.level != Checks.OK) {
                            bad++;
                            if (msg.length() < 60) {
                                if (msg.length() > 0) msg.append("、");
                                msg.append(it.name);
                            }
                        }
                    }
                    if (bad > 0) notifyIssue(ctx, bad, msg.toString(), Checks.summary(items));
                } catch (Throwable ignored) {
                } finally {
                    pr.finish();
                }
            }
        }).start();
    }

    private void notifyIssue(Context ctx, int bad, String names, String summary) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(new NotificationChannel(CH, "开机自检", NotificationManager.IMPORTANCE_LOW));
        }
        Intent i = new Intent(ctx, SelfCheckActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(ctx, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification n = new Notification.Builder(ctx, CH)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("M500 自检发现 " + bad + " 项需要注意")
                .setContentText(names)
                .setStyle(new Notification.BigTextStyle().bigText(summary + "\n" + names))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        nm.notify(1001, n);
    }
}
