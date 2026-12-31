package com.kingtaooooo.m500sound;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * 通知栏下拉磁贴：一键打开音色调音台。
 * 副标题显示当前增益档与滤波器（读 SA 驱动节点，需 root）。
 */
public class SoundTileService extends TileService {

    private static final String S = "/sys/devices/platform/sa_sound_setting/";

    @Override
    public void onStartListening() {
        super.onStartListening();
        Tile t = getQsTile();
        if (t == null) return;
        t.setLabel("音色调音台");
        t.setState(Tile.STATE_INACTIVE);
        t.updateTile();
        refreshSubtitleAsync();
    }

    private void refreshSubtitleAsync() {
        new Thread(new Runnable() {
            public void run() {
                String g = sh("cat " + S + "gain");
                String f = sh("cat " + S + "digital_filter");
                String gainCn;
                if ("high".equals(g)) gainCn = "增益高";
                else if ("middle".equals(g)) gainCn = "增益中";
                else gainCn = "增益低";
                String filtCn;
                if (f == null || f.length() == 0) filtCn = "";
                else if (f.equals("nos")) filtCn = "NOS";
                else if (f.startsWith("slow")) filtCn = "慢滚降";
                else if (f.startsWith("fast")) filtCn = "快滚降";
                else filtCn = "";
                final String sub = filtCn.isEmpty() ? gainCn : (gainCn + " · " + filtCn);
                try {
                    Tile t = getQsTile();
                    if (t != null) {
                        t.setSubtitle(sub);
                        t.updateTile();
                    }
                } catch (Exception ignored) {
                }
            }
        }).start();
    }

    private String sh(String cmd) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            final Process fp = p;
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
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line = r.readLine();
            r.close();
            return line == null ? "" : line.trim();
        } catch (Exception e) {
            return "";
        } finally {
            if (p != null) p.destroy();
        }
    }

    @Override
    public void onClick() {
        Intent it = new Intent(this, MainActivity.class);
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (Build.VERSION.SDK_INT >= 34) {
            PendingIntent pi = PendingIntent.getActivity(this, 0, it,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            startActivityAndCollapse(pi);
        } else {
            startActivityAndCollapse(it);
        }
    }
}
