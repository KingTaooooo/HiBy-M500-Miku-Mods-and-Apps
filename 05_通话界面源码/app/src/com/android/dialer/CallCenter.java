package com.android.dialer;

import android.telecom.Call;
import android.telecom.CallAudioState;
import android.telecom.InCallService;

import java.util.ArrayList;
import java.util.List;

/** 进程内通话状态中枢，InCallService 与界面共享。 */
public class CallCenter {

    private static CallCenter sInst;

    public static CallCenter get() {
        if (sInst == null) {
            synchronized (CallCenter.class) {
                if (sInst == null) sInst = new CallCenter();
            }
        }
        return sInst;
    }

    public interface Listener {
        void onCallUpdated();
    }

    private final List<Listener> mListeners = new ArrayList<>();
    private Call mCall;
    private InCallService mService;
    private boolean mMuted;
    private boolean mSpeaker;

    public void setService(InCallService s) {
        mService = s;
        if (s != null) {
            // 把当前音频路由状态同步回来
            try {
                CallAudioState st = s.getCallAudioState();
                if (st != null) {
                    mSpeaker = st.getRoute() == CallAudioState.ROUTE_SPEAKER;
                }
            } catch (Throwable ignored) {
            }
        }
    }

    public synchronized void setCall(Call c) {
        mCall = c;
        notifyListeners();
    }

    public synchronized void clearCall(Call c) {
        if (mCall == c) {
            mCall = null;
            mMuted = false;
            mSpeaker = false;
            notifyListeners();
        }
    }

    public Call getCall() {
        return mCall;
    }

    public boolean isMuted() {
        return mMuted;
    }

    public boolean isSpeaker() {
        return mSpeaker;
    }

    public void answer() {
        Call c = mCall;
        if (c != null) {
            try {
                c.answer(android.telecom.VideoProfile.STATE_AUDIO_ONLY);
            } catch (Throwable ignored) {
            }
        }
    }

    public void hangup() {
        Call c = mCall;
        if (c == null) return;
        try {
            c.disconnect();
        } catch (Throwable ignored) {
        }
    }

    public void toggleMute() {
        mMuted = !mMuted;
        if (mService != null) {
            try {
                mService.setMuted(mMuted);
            } catch (Throwable ignored) {
            }
        }
        notifyListeners();
    }

    public void toggleSpeaker() {
        mSpeaker = !mSpeaker;
        if (mService != null) {
            try {
                mService.setAudioRoute(mSpeaker ? CallAudioState.ROUTE_SPEAKER
                        : CallAudioState.ROUTE_EARPIECE);
            } catch (Throwable ignored) {
            }
        }
        notifyListeners();
    }

    public void playDtmf(char ch) {
        Call c = mCall;
        if (c == null) return;
        try {
            c.playDtmfTone(ch);
            c.stopDtmfTone();
        } catch (Throwable ignored) {
        }
    }

    public void addListener(Listener l) {
        if (l != null && !mListeners.contains(l)) mListeners.add(l);
    }

    public void removeListener(Listener l) {
        mListeners.remove(l);
    }

    private void notifyListeners() {
        List<Listener> copy = new ArrayList<>(mListeners);
        for (Listener l : copy) {
            try {
                l.onCallUpdated();
            } catch (Throwable ignored) {
            }
        }
    }
}
