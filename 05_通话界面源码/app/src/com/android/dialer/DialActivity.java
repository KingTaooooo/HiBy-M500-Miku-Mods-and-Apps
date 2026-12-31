package com.android.dialer;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 拨号盘。 */
public class DialActivity extends Activity {

    private static final String[][] KEYS = {
            {"1", "2", "3"},
            {"4", "5", "6"},
            {"7", "8", "9"},
            {"*", "0", "#"}
    };

    private TextView mDisplay;
    private final StringBuilder mNumber = new StringBuilder();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(0xFF061018);
        getWindow().setNavigationBarColor(0xFF051016);
        buildUi();
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        Uri data = intent.getData();
        if (data != null && "tel".equals(data.getScheme())) {
            String s = data.getSchemeSpecificPart();
            if (s != null) {
                mNumber.setLength(0);
                mNumber.append(s);
                refresh();
            }
        }
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF061018, 0xFF0A1D26, 0xFF050F14}));
        setContentView(root);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding((int) dp(20), (int) dp(34), (int) dp(20), (int) dp(22));
        root.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 号码显示
        mDisplay = new TextView(this);
        mDisplay.setTextColor(0xFFFFFFFF);
        mDisplay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 32);
        mDisplay.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        mDisplay.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        mDisplay.setSingleLine(true);
        mDisplay.setPadding(0, (int) dp(10), (int) dp(4), (int) dp(10));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.1f);
        col.addView(mDisplay, dlp);

        // 键盘
        LinearLayout pad = new LinearLayout(this);
        pad.setOrientation(LinearLayout.VERTICAL);
        col.addView(pad, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 3.6f));

        for (String[] row : KEYS) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            pad.addView(r, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            for (String k : row) {
                FrameLayout cell = new FrameLayout(this);
                r.addView(cell, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.MATCH_PARENT, 1f));
                TextView key = makeKey(k);
                FrameLayout.LayoutParams klp = new FrameLayout.LayoutParams(
                        (int) dp(62), (int) dp(62), Gravity.CENTER);
                cell.addView(key, klp);
            }
        }

        // 底部操作
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER);
        col.addView(actions, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) dp(96)));

        CircleButton back = new CircleButton(this, R.drawable.ic_backspace, 0xFF243F49, "");
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mNumber.length() > 0) {
                    mNumber.deleteCharAt(mNumber.length() - 1);
                    refresh();
                }
            }
        });
        back.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                mNumber.setLength(0);
                refresh();
                return true;
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams((int) dp(54),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.rightMargin = (int) dp(28);
        actions.addView(back, blp);

        CircleButton call = new CircleButton(this, R.drawable.ic_answer, 0xFF2BCE79, "");
        call.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dial();
            }
        });
        actions.addView(call, new LinearLayout.LayoutParams((int) dp(72),
                ViewGroup.LayoutParams.WRAP_CONTENT));

        refresh();
    }

    private TextView makeKey(final String ch) {
        TextView t = new TextView(this);
        t.setText(ch);
        t.setTextColor(0xFFE8F6F7);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 27);
        t.setGravity(Gravity.CENTER);
        t.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        final GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x14FFFFFF);
        bg.setStroke((int) dp(1), 0x1FFFFFFF);
        t.setBackground(bg);
        t.setClickable(true);
        t.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, android.view.MotionEvent e) {
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                    bg.setColor(0x33FFFFFF);
                    v.setScaleX(0.94f);
                    v.setScaleY(0.94f);
                } else if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP
                        || e.getActionMasked() == android.view.MotionEvent.ACTION_CANCEL) {
                    bg.setColor(0x14FFFFFF);
                    v.setScaleX(1f);
                    v.setScaleY(1f);
                }
                return false;
            }
        });
        t.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mNumber.length() < 20) {
                    mNumber.append(ch);
                    refresh();
                }
            }
        });
        return t;
    }

    private void refresh() {
        if (mNumber.length() == 0) {
            mDisplay.setTextColor(0xFF3E5A64);
            mDisplay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
            mDisplay.setText("输入号码");
        } else {
            mDisplay.setTextColor(0xFFFFFFFF);
            mDisplay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 32);
            mDisplay.setText(mNumber.toString());
        }
    }

    private void dial() {
        if (mNumber.length() == 0) return;
        try {
            Intent i = new Intent(Intent.ACTION_CALL, Uri.parse("tel:" + mNumber.toString()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ignored) {
        }
    }
}
