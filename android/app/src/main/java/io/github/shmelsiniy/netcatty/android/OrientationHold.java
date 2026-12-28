package io.github.shmelsiniy.netcatty.android;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.hardware.SensorManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Display;
import android.view.OrientationEventListener;

final class OrientationHold {
    private static final String STATE = "heldOrientation";
    private static final long STEADY_MS = 3000;
    private static final int SLACK = 30;
    private static int held;

    private final Activity activity;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable release = this::release;
    private OrientationEventListener listener;
    private boolean releasing;
    private int leftIn;

    OrientationHold(Activity activity) {
        this.activity = activity;
    }

    static void forget() {
        held = 0;
    }

    void restore(Bundle state) {
        if (held == 0 && state != null) held = state.getInt(STATE, 0);
        if (held != 0 && !activity.isInMultiWindowMode()) apply();
    }

    void save(Bundle state) {
        state.putInt(STATE, held);
    }

    void pause() {
        leftIn = activity.getResources().getConfiguration().orientation;
    }

    void start() {
        stopListening();
        if (held == 0) return;
        listener = new OrientationEventListener(activity, SensorManager.SENSOR_DELAY_NORMAL) {
            @Override public void onOrientationChanged(int degrees) {
                if (listener == this) turned(degrees);
            }
        };
        if (listener.canDetectOrientation()) listener.enable();
        else release();
    }

    void stop() {
        stopListening();
        if (activity.isChangingConfigurations() || activity.isFinishing() || activity.isInMultiWindowMode()
                || !detects()) return;
        boolean wanted = leftIn == Configuration.ORIENTATION_LANDSCAPE
                || (leftIn == Configuration.ORIENTATION_PORTRAIT && naturalLandscape() && !autoRotate());
        if (wanted) {
            held = leftIn;
            apply();
        } else if (held != 0) {
            release();
        }
    }

    void release() {
        stopListening();
        held = 0;
        activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
    }

    private void apply() {
        activity.setRequestedOrientation(held == Configuration.ORIENTATION_LANDSCAPE
                ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
    }

    private void stopListening() {
        handler.removeCallbacks(release);
        releasing = false;
        if (listener != null) listener.disable();
        listener = null;
    }

    private void turned(int degrees) {
        int seen = 0;
        if (degrees != OrientationEventListener.ORIENTATION_UNKNOWN) {
            int quarter = ((degrees + 45) / 90) % 4;
            int away = Math.abs(((degrees + 45) % 90) - 45);
            if (away <= SLACK) {
                boolean sideways = quarter % 2 == 1;
                seen = sideways != naturalLandscape()
                        ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
            }
        }
        boolean agreed = seen != 0 && (seen != held || autoRotate());
        if (agreed == releasing) return;
        releasing = agreed;
        if (agreed) handler.postDelayed(release, STEADY_MS);
        else handler.removeCallbacks(release);
    }

    private boolean detects() {
        return new OrientationEventListener(activity) {
            @Override public void onOrientationChanged(int degrees) {}
        }.canDetectOrientation();
    }

    private boolean naturalLandscape() {
        Display.Mode mode = activity.getWindowManager().getDefaultDisplay().getMode();
        return mode.getPhysicalWidth() > mode.getPhysicalHeight();
    }

    private boolean autoRotate() {
        return Settings.System.getInt(activity.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 0) == 1;
    }
}
