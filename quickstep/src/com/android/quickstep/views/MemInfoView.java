/*
 * Copyright (C) 2027 The AxionAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.quickstep.views;

import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;
import static com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR;

import android.app.ActivityManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.text.format.Formatter;
import android.util.AttributeSet;
import android.util.Log;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.android.launcher3.R;

/**
 * Free and total memory below the buttons of Recents. It asks the system for one cheap number, and
 * only while it is really on the screen.
 */
public class MemInfoView extends TextView {

    private static final String TAG = "MemInfoView";
    private static final long UPDATE_INTERVAL_MS = 3000;
    private static final int[] KNOWN_SIZES_GB = {1, 2, 3, 4, 6, 8, 12, 16, 18, 24, 32, 48, 64};

    private final ActivityManager mActivityManager;
    private final Runnable mRequest = this::requestUpdate;
    private boolean mRunning;

    public MemInfoView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        mActivityManager = context.getSystemService(ActivityManager.class);
        setOnClickListener(v -> openRunningServices());
    }

    @Override
    public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        setRunning(isVisible);
    }

    @Override
    protected void onDetachedFromWindow() {
        setRunning(false);
        super.onDetachedFromWindow();
    }

    private void setRunning(boolean running) {
        if (mRunning == running) {
            return;
        }
        mRunning = running;
        Handler handler = MAIN_EXECUTOR.getHandler();
        handler.removeCallbacks(mRequest);
        if (running) {
            requestUpdate();
        }
    }

    private void requestUpdate() {
        UI_HELPER_EXECUTOR.execute(() -> {
            ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
            mActivityManager.getMemoryInfo(info);
            MAIN_EXECUTOR.execute(() -> onMemoryInfo(info));
        });
    }

    private void onMemoryInfo(ActivityManager.MemoryInfo info) {
        if (!mRunning) {
            return;
        }
        String text = getContext().getString(R.string.recents_meminfo_text,
                Formatter.formatShortFileSize(getContext(), info.availMem),
                getTotalGb(info.totalMem));
        // The view has a fixed size, so this only draws it again.
        if (!text.contentEquals(getText())) {
            setText(text);
        }
        Handler handler = MAIN_EXECUTOR.getHandler();
        handler.removeCallbacks(mRequest);
        handler.postDelayed(mRequest, UPDATE_INTERVAL_MS);
    }

    /** The kernel keeps a part for itself, so round up to the size that is built in. */
    private static int getTotalGb(long bytes) {
        double size = bytes / (1024.0 * 1024.0 * 1024.0);
        for (int known : KNOWN_SIZES_GB) {
            if (size <= known) {
                return known;
            }
        }
        return (int) Math.ceil(size);
    }

    private void openRunningServices() {
        Intent intent = new Intent(Intent.ACTION_MAIN)
                .setClassName("com.android.settings",
                        "com.android.settings.Settings$DevRunningServicesActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        try {
            getContext().startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            Log.w(TAG, "Unable to open the running services", e);
        }
    }
}
