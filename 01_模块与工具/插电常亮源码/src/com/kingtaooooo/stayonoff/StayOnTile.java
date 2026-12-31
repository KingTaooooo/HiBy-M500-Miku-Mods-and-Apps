package com.kingtaooooo.stayonoff;

import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

public class StayOnTile extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        update();
    }

    @Override
    public void onClick() {
        super.onClick();
        final int target = current() != 0 ? 0 : MainActivity.ON;
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                try {
                    Settings.Global.putInt(getContentResolver(), MainActivity.KEY, target);
                    ok = current() == target;
                } catch (Throwable ignored) {
                }
                if (!ok) {
                    MainActivity.su("settings put global " + MainActivity.KEY + " " + target);
                }
                try {
                    android.os.Handler h = new android.os.Handler(getMainLooper());
                    h.post(new Runnable() {
                        @Override
                        public void run() {
                            update();
                        }
                    });
                } catch (Throwable ignored) {
                }
            }
        }).start();
    }

    private int current() {
        return Settings.Global.getInt(getContentResolver(), MainActivity.KEY, MainActivity.ON);
    }

    private void update() {
        Tile t = getQsTile();
        if (t == null) return;
        boolean on = current() != 0;
        t.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.setLabel(on ? "插电常亮" : "正常息屏");
        t.updateTile();
    }
}
