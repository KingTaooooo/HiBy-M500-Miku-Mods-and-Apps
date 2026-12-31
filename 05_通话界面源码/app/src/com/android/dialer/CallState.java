package com.android.dialer;

/** android.telecom.Call.State 是 @SystemApi，公开 SDK 拿不到，这里按 AOSP 数值复刻。 */
public final class CallState {
    public static final int NEW = 0;
    public static final int DIALING = 1;
    public static final int RINGING = 2;
    public static final int HOLDING = 3;
    public static final int ACTIVE = 4;
    public static final int DISCONNECTED = 6;
    public static final int ABORTED = 8;
    public static final int CONNECTING = 9;
    public static final int DISCONNECTING = 10;
    public static final int SELECT_PHONE_ACCOUNT = 11;
    public static final int AUDIO_PROCESSING = 12;
    public static final int SIMULATED_RINGING = 13;

    private CallState() {
    }
}
