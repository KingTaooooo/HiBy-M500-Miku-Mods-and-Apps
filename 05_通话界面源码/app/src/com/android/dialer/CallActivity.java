package com.android.dialer;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.telecom.Call;
import android.telephony.TelephonyManager;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 来电 / 通话界面。 */
public class CallActivity extends Activity implements CallCenter.Listener {

    private TextView mState;
    private TextView mName;
    private TextView mNumber;
    private TextView mCarrier;
    private TextView mTimer;
    private PulseView mPulse;
    private LinearLayout mBottom;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private Runnable mTicker;
    private int mLastState = -1;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(0xFF061018);
        getWindow().setNavigationBarColor(0xFF051016);
        try {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } catch (Throwable ignored) {
        }
        buildUi();
        CallCenter.get().addListener(this);
        render();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        render();
    }

    @Override
    protected void onDestroy() {
        CallCenter.get().removeListener(this);
        stopTicker();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        // 通话界面不允许返回退出
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private TextView text(float sp, int color) {
        TextView t = new TextView(this);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        return t;
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF061018, 0xFF0B202A, 0xFF04100F});
        root.setBackground(bg);
        setContentView(root);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding((int) dp(22), (int) dp(42), (int) dp(22), (int) dp(26));
        root.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mState = text(15, 0xCC6FE9DE);
        mState.setLetterSpacing(0.28f);
        col.addView(mState, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        mPulse = new PulseView(this);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams((int) dp(206), (int) dp(206));
        plp.topMargin = (int) dp(16);
        col.addView(mPulse, plp);

        mName = text(26, 0xFFFFFFFF);
        mName.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = (int) dp(12);
        col.addView(mName, nlp);

        mNumber = text(15, 0xFF8FA9B4);
        mNumber.setLetterSpacing(0.06f);
        LinearLayout.LayoutParams numlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        numlp.topMargin = (int) dp(8);
        col.addView(mNumber, numlp);

        mCarrier = text(12, 0xFF5F7C86);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = (int) dp(7);
        col.addView(mCarrier, clp);

        mTimer = text(14, 0xCC6FE9DE);
        mTimer.setLetterSpacing(0.08f);
        mTimer.setVisibility(View.GONE);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = (int) dp(9);
        col.addView(mTimer, tlp);

        View spacer = new View(this);
        col.addView(spacer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        mBottom = new LinearLayout(this);
        mBottom.setOrientation(LinearLayout.HORIZONTAL);
        mBottom.setGravity(Gravity.CENTER);
        col.addView(mBottom, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void render() {
        Call call = CallCenter.get().getCall();
        if (call == null) {
            finish();
            return;
        }
        int state = call.getState();
        Call.Details d = call.getDetails();

        String number = "";
        if (d != null && d.getHandle() != null) {
            String ssp = d.getHandle().getSchemeSpecificPart();
            if (ssp != null) number = ssp;
        }
        String name = d != null ? d.getCallerDisplayName() : null;
        if (TextUtils.isEmpty(name)) name = lookupContact(number);
        if (TextUtils.isEmpty(name)) name = number;
        if (TextUtils.isEmpty(name)) name = "未知号码";

        boolean ringing = state == CallState.RINGING;
        boolean talking = state == CallState.ACTIVE || state == CallState.HOLDING;
        boolean dialing = state == CallState.DIALING || state == CallState.CONNECTING;

        if (ringing) mState.setText("来电");
        else if (dialing) mState.setText("正在呼叫");
        else if (talking) mState.setText("通话中");
        else mState.setText("");

        mPulse.setInitial(name);
        mPulse.setPulsing(ringing);

        mName.setText(name);
        boolean showNumber = !number.equals(name) && !TextUtils.isEmpty(number);
        mNumber.setText(showNumber ? prettyNumber(number) : "");
        mNumber.setVisibility(showNumber ? View.VISIBLE : View.GONE);

        String carrier = carrierName();
        mCarrier.setText(carrier);
        mCarrier.setVisibility(TextUtils.isEmpty(carrier) ? View.GONE : View.VISIBLE);

        if (talking) {
            mTimer.setVisibility(View.VISIBLE);
            startTicker();
        } else if (dialing) {
            mTimer.setVisibility(View.VISIBLE);
            mTimer.setText("等待接通");
            stopTicker();
        } else {
            mTimer.setVisibility(View.GONE);
            stopTicker();
        }

        if (state != mLastState) {
            mLastState = state;
            buildButtons(ringing);
        }
    }

    private void buildButtons(boolean ringing) {
        mBottom.removeAllViews();
        if (ringing) {
            mBottom.addView(btn(R.drawable.ic_hangup, 0xFFF03A50, "挂断", 84, false, new Runnable() {
                public void run() {
                    CallCenter.get().hangup();
                }
            }));
            addGap(52);
            mBottom.addView(btn(R.drawable.ic_answer, 0xFF2BCE79, "接听", 84, false, new Runnable() {
                public void run() {
                    CallCenter.get().answer();
                }
            }));
        } else {
            mBottom.addView(btn(R.drawable.ic_mute, 0xFF25454E, "静音", 62,
                    CallCenter.get().isMuted(), new Runnable() {
                        public void run() {
                            CallCenter.get().toggleMute();
                        }
                    }));
            addGap(18);
            mBottom.addView(btn(R.drawable.ic_speaker, 0xFF25454E, "免提", 62,
                    CallCenter.get().isSpeaker(), new Runnable() {
                        public void run() {
                            CallCenter.get().toggleSpeaker();
                        }
                    }));
            addGap(18);
            mBottom.addView(btn(R.drawable.ic_hangup, 0xFFF03A50, "挂断", 70, false, new Runnable() {
                public void run() {
                    CallCenter.get().hangup();
                }
            }));
        }
    }

    private CircleButton btn(int icon, int tint, String label, int sizeDp, boolean active,
                             final Runnable action) {
        CircleButton b = new CircleButton(this, icon, tint, label);
        b.setActive(active);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                action.run();
            }
        });
        b.setLayoutParams(new LinearLayout.LayoutParams((int) dp(sizeDp),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return b;
    }

    private void addGap(int dp) {
        View v = new View(this);
        mBottom.addView(v, new LinearLayout.LayoutParams((int) dp(dp), 1));
    }

    @Override
    public void onCallUpdated() {
        mHandler.post(new Runnable() {
            public void run() {
                if (!isFinishing()) render();
            }
        });
    }

    private void startTicker() {
        if (mTicker != null) {
            updateTimer();
            return;
        }
        mTicker = new Runnable() {
            @Override
            public void run() {
                updateTimer();
                mHandler.postDelayed(this, 1000);
            }
        };
        mHandler.post(mTicker);
    }

    private void stopTicker() {
        if (mTicker != null) {
            mHandler.removeCallbacks(mTicker);
            mTicker = null;
        }
    }

    private void updateTimer() {
        Call call = CallCenter.get().getCall();
        if (call == null) return;
        long base = 0;
        if (call.getDetails() != null) {
            base = call.getDetails().getConnectTimeMillis();
        }
        long sec = base > 0 ? Math.max(0, (System.currentTimeMillis() - base) / 1000) : 0;
        mTimer.setText(String.format("%02d:%02d", sec / 60, sec % 60));
    }

    private String lookupContact(String number) {
        if (TextUtils.isEmpty(number)) return null;
        Cursor c = null;
        try {
            Uri uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                    Uri.encode(number));
            c = getContentResolver().query(uri,
                    new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (!TextUtils.isEmpty(n)) return n;
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        return null;
    }

    private String carrierName() {
        try {
            TelephonyManager tm = getSystemService(TelephonyManager.class);
            if (tm != null) {
                String n = tm.getNetworkOperatorName();
                if (!TextUtils.isEmpty(n)) return n;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String prettyNumber(String n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n.length(); i++) {
            sb.append(n.charAt(i));
            if ((i + 1) % 4 == 0 && i != n.length() - 1) sb.append(' ');
        }
        return sb.toString();
    }
}
