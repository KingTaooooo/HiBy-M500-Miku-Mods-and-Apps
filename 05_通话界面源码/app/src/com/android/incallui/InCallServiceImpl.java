package com.android.incallui;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.telecom.Call;
import android.telecom.InCallService;

import com.android.dialer.CallActivity;
import com.android.dialer.CallCenter;
import com.android.dialer.CallState;
import com.android.dialer.R;

/**
 * 系统 Telecom 绑定到这个服务，来电与通话状态都从这里进来。
 * 包名/类名必须是 com.android.incallui.InCallServiceImpl：
 * Telecom 的 DefaultDialerCache 把 mSystemDialerComponentName 构造为
 * ComponentName(config_defaultDialer="com.android.dialer",
 * incall_default_class="com.android.incallui.InCallServiceImpl")，
 * 而 patch 后的 bindToServices 只在这个组件与默认拨号器的 InCallService 严格相等时才绑定。
 */
public class InCallServiceImpl extends InCallService {

    private static final String CHANNEL = "incoming_call";
    private static final int NOTE_ID = 1001;

    private final Handler mMain = new Handler(Looper.getMainLooper());

    private final Call.Callback mCallback = new Call.Callback() {
        @Override
        public void onStateChanged(Call call, int state) {
            CallCenter.get().setCall(call);
            if (state == CallState.RINGING) {
                showIncoming();
            } else if (state == CallState.DISCONNECTED) {
                cancelNotification();
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        CallCenter.get().setService(this);
        createChannel();
    }

    @Override
    public void onDestroy() {
        CallCenter.get().setService(null);
        cancelNotification();
        super.onDestroy();
    }

    @Override
    public void onCallAdded(Call call) {
        super.onCallAdded(call);
        call.registerCallback(mCallback);
        CallCenter.get().setService(this);
        CallCenter.get().setCall(call);
        if (call.getState() == CallState.RINGING) {
            showIncoming();
        } else {
            openUi();
        }
    }

    @Override
    public void onCallRemoved(Call call) {
        super.onCallRemoved(call);
        call.unregisterCallback(mCallback);
        CallCenter.get().clearCall(call);
        cancelNotification();
    }

    private void openUi() {
        Intent i = new Intent(this, CallActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        try {
            startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    private void createChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "来电", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("来电与通话状态");
        ch.enableVibration(false);
        ch.setSound(null, null);
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);
    }

    /** 来电：直接拉界面，同时用全屏通知兜底（防后台启动限制）。 */
    private void showIncoming() {
        openUi();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        Intent full = new Intent(this, CallActivity.class);
        full.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 1, full,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("来电")
                .setContentText("点按查看")
                .setCategory(Notification.CATEGORY_CALL)
                .setOngoing(true)
                .setAutoCancel(false)
                .setFullScreenIntent(pi, true)
                .setContentIntent(pi)
                .build();
        try {
            nm.notify(NOTE_ID, n);
        } catch (Throwable ignored) {
        }
    }

    private void cancelNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            try {
                nm.cancel(NOTE_ID);
            } catch (Throwable ignored) {
            }
        }
    }
}
