/*
 * Copyright (C) 2024-2026 Lunaris AOSP
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.quickstep.util;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
import static android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
import static android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
import static android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
import static android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
import static android.view.WindowManager.LayoutParams.TYPE_STATUS_BAR_ADDITIONAL;

import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;
import static com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.PixelFormat;
import android.hardware.HardwareBuffer;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.WindowManagerGlobal;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.window.ScreenCaptureInternal;
import android.window.ScreenCaptureInternal.ScreenshotHardwareBuffer;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Plays a screen-off animation of Lunaris over everything and then lets the device sleep: takes a
 * picture of the screen, shows it in a window of its own and hands it to
 * {@link ScreenOffEffectView}.
 */
public final class ScreenOffSuctionAnimator {

    @FunctionalInterface
    public interface SleepAction {
        void sleep(boolean animationCompleted);
    }

    private static final String TAG = "ScreenOffSuction";

    private static final long START_TIMEOUT_MS = 300L;
    private static final long SLEEP_TIMEOUT_MS = 1800L;
    private static final long RESTORE_DURATION_MS = 240L;

    private final Context mContext;
    private final Handler mHandler = new Handler(Looper.getMainLooper());

    private Context mWindowContext;
    private WindowManager mWindowManager;
    private OverlayRoot mView;
    private boolean mViewAdded;
    private HardwareBuffer mBuffer;
    private Bitmap mBitmap;
    private ValueAnimator mAnimator;
    private View mNavRoot;
    private float mNavAlpha = 1f;
    private boolean mNavHidden;
    private SleepAction mSleepAction;
    private int mStyle = ScreenOffEffectView.STYLE_SUCTION;
    private boolean mActive;
    private boolean mListening;
    private int mDisplayId = Display.INVALID_DISPLAY;
    private int mGeneration;

    private final Runnable mSleepTimeout = this::restore;
    private final Runnable mStartTimeout = this::sleepNow;

    private final DisplayManager.DisplayListener mDisplayListener =
            new DisplayManager.DisplayListener() {
                @Override
                public void onDisplayAdded(int displayId) { }

                @Override
                public void onDisplayRemoved(int displayId) {
                    if (displayId == mDisplayId) {
                        mSleepAction = null;
                        teardown();
                    }
                }

                @Override
                public void onDisplayChanged(int displayId) {
                    if (displayId == mDisplayId && isDisplayAsleep()) {
                        mSleepAction = null;
                        teardown();
                    }
                }
            };

    public ScreenOffSuctionAnimator(@NonNull Context context) {
        mContext = context;
    }

    public boolean isRunning() {
        return mActive;
    }

    public boolean start(float rawX, float rawY, @Nullable View navRoot, int style,
            @NonNull SleepAction sleepAction) {
        if (mActive || !ValueAnimator.areAnimatorsEnabled()) {
            return false;
        }
        final Display display = mContext.getDisplay();
        if (display == null || display.getState() != Display.STATE_ON) {
            return false;
        }
        mActive = true;
        mStyle = style;
        mDisplayId = display.getDisplayId();
        mSleepAction = sleepAction;
        mNavRoot = navRoot;
        final int generation = ++mGeneration;
        final int displayId = mDisplayId;
        registerDisplayListener();
        UI_HELPER_EXECUTOR.execute(() -> {
            final ScreenshotHardwareBuffer shot = capture(displayId);
            MAIN_EXECUTOR.execute(() -> onCaptured(generation, shot, rawX, rawY));
        });
        return true;
    }

    public void destroy() {
        mSleepAction = null;
        teardown();
        mWindowManager = null;
        mWindowContext = null;
    }

    @Nullable
    private static ScreenshotHardwareBuffer capture(int displayId) {
        try {
            final ScreenCaptureInternal.SynchronousScreenCaptureListener listener =
                    ScreenCaptureInternal.createSyncCaptureListener();
            WindowManagerGlobal.getWindowManagerService().captureDisplay(displayId, null, listener);
            return listener.getBuffer();
        } catch (Exception e) {
            Log.w(TAG, "Unable to capture display " + displayId, e);
            return null;
        }
    }

    private void onCaptured(int generation, @Nullable ScreenshotHardwareBuffer shot,
            float rawX, float rawY) {
        if (generation != mGeneration || !mActive) {
            if (shot != null) {
                shot.getHardwareBuffer().close();
            }
            return;
        }
        final Bitmap bitmap = shot != null ? shot.asBitmap() : null;
        if (bitmap == null) {
            if (shot != null) {
                shot.getHardwareBuffer().close();
            }
            sleepNow();
            return;
        }
        mBuffer = shot.getHardwareBuffer();
        mBitmap = bitmap;
        try {
            attachOverlay(generation, bitmap, rawX, rawY);
        } catch (RuntimeException e) {
            Log.w(TAG, "Unable to show screen-off overlay", e);
            sleepNow();
        }
    }

    private void attachOverlay(int generation, Bitmap bitmap, float rawX, float rawY) {
        if (mWindowManager == null) {
            mWindowContext = mContext.createWindowContext(TYPE_STATUS_BAR_ADDITIONAL, null);
            mWindowManager = mWindowContext.getSystemService(WindowManager.class);
        }
        final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                MATCH_PARENT, MATCH_PARENT, TYPE_STATUS_BAR_ADDITIONAL,
                FLAG_NOT_FOCUSABLE | FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS
                        | FLAG_HARDWARE_ACCELERATED,
                PixelFormat.OPAQUE);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.setTitle(TAG);
        lp.setFitInsetsTypes(0);
        lp.layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.windowAnimations = 0;
        final ColorSpace colorSpace = bitmap.getColorSpace();
        if (colorSpace != null && colorSpace.isWideGamut()) {
            lp.setColorMode(ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT);
        }
        mView = new OverlayRoot(mWindowContext, generation, bitmap, rawX, rawY, mStyle);
        mWindowManager.addView(mView, lp);
        mViewAdded = true;
        mHandler.postDelayed(mStartTimeout, START_TIMEOUT_MS);
    }

    private void onOverlayShown(int generation) {
        if (generation != mGeneration || mView == null || mAnimator != null) {
            return;
        }
        mHandler.removeCallbacks(mStartTimeout);
        if (mNavRoot != null && mNavRoot.isAttachedToWindow()) {
            mNavAlpha = mNavRoot.getAlpha();
            mNavRoot.setAlpha(0f);
            mNavHidden = true;
        }
        mAnimator = ValueAnimator.ofFloat(0f, 1f);
        mAnimator.setDuration(ScreenOffEffectView.durationFor(mStyle));
        mAnimator.setInterpolator(new LinearInterpolator());
        mAnimator.addUpdateListener(a -> {
            if (mView != null) {
                mView.setProgress(a.getAnimatedFraction());
            }
        });
        mAnimator.addListener(new AnimatorListenerAdapter() {
            private boolean mCancelled;

            @Override
            public void onAnimationCancel(Animator animation) {
                mCancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (!mCancelled && generation == mGeneration) {
                    requestSleep();
                }
            }
        });
        mAnimator.start();
    }

    private void requestSleep() {
        mAnimator = null;
        final SleepAction action = mSleepAction;
        mSleepAction = null;
        if (action == null) {
            return;
        }
        mHandler.removeCallbacks(mSleepTimeout);
        mHandler.postDelayed(mSleepTimeout, SLEEP_TIMEOUT_MS);
        action.sleep(true);
    }

    private void sleepNow() {
        final SleepAction action = mSleepAction;
        mSleepAction = null;
        teardown();
        if (action != null) {
            action.sleep(false);
        }
    }

    private void restore() {
        if (mView == null) {
            teardown();
            return;
        }
        final int generation = mGeneration;
        mView.animate()
                .alpha(0f)
                .setDuration(RESTORE_DURATION_MS)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    if (generation == mGeneration) {
                        teardown();
                    }
                })
                .start();
        if (mNavHidden && mNavRoot != null) {
            mNavRoot.animate().alpha(mNavAlpha).setDuration(RESTORE_DURATION_MS).start();
            mNavHidden = false;
        }
    }

    private void teardown() {
        mGeneration++;
        mHandler.removeCallbacks(mStartTimeout);
        mHandler.removeCallbacks(mSleepTimeout);
        unregisterDisplayListener();
        if (mAnimator != null) {
            final ValueAnimator animator = mAnimator;
            mAnimator = null;
            animator.cancel();
        }
        if (mView != null) {
            mView.animate().cancel();
            if (mViewAdded && mWindowManager != null) {
                try {
                    mWindowManager.removeViewImmediate(mView);
                } catch (IllegalArgumentException e) {
                    Log.w(TAG, "Overlay already removed", e);
                }
            }
            mViewAdded = false;
            mView = null;
        }
        if (mNavRoot != null && mNavHidden) {
            mNavRoot.setAlpha(mNavAlpha);
        }
        mNavHidden = false;
        mNavRoot = null;
        if (mBitmap != null) {
            mBitmap.recycle();
            mBitmap = null;
        }
        if (mBuffer != null) {
            mBuffer.close();
            mBuffer = null;
        }
        mActive = false;
    }

    private void registerDisplayListener() {
        if (mListening) {
            return;
        }
        final DisplayManager dm = mContext.getSystemService(DisplayManager.class);
        if (dm == null) {
            return;
        }
        dm.registerDisplayListener(mDisplayListener, mHandler,
                DisplayManager.EVENT_TYPE_DISPLAY_CHANGED
                        | DisplayManager.EVENT_TYPE_DISPLAY_STATE
                        | DisplayManager.EVENT_TYPE_DISPLAY_REMOVED);
        mListening = true;
    }

    private void unregisterDisplayListener() {
        if (!mListening) {
            return;
        }
        final DisplayManager dm = mContext.getSystemService(DisplayManager.class);
        if (dm != null) {
            dm.unregisterDisplayListener(mDisplayListener);
        }
        mListening = false;
    }

    private boolean isDisplayAsleep() {
        final DisplayManager dm = mContext.getSystemService(DisplayManager.class);
        final Display display = dm != null ? dm.getDisplay(mDisplayId) : null;
        if (display == null) {
            return true;
        }
        final int state = display.getState();
        return state == Display.STATE_OFF
                || state == Display.STATE_DOZE
                || state == Display.STATE_DOZE_SUSPEND;
    }

    private final class OverlayRoot extends FrameLayout {

        private final int mToken;
        private final ScreenOffEffectView mEffect;

        OverlayRoot(Context context, int token, Bitmap content, float rawX, float rawY,
                int style) {
            super(context);
            mToken = token;
            setBackgroundColor(Color.BLACK);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            mEffect = new ScreenOffEffectView(context, content, style, 1f);
            mEffect.setTapOnScreen(rawX, rawY);
            addView(mEffect, new LayoutParams(MATCH_PARENT, MATCH_PARENT));
        }

        void setProgress(float progress) {
            mEffect.setProgress(progress);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            getViewTreeObserver().registerFrameCommitCallback(() -> onOverlayShown(mToken));
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (oldw > 0 && oldh > 0 && (w != oldw || h != oldh)) {
                post(ScreenOffSuctionAnimator.this::sleepNow);
            }
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent event) {
            return true;
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(MotionEvent event) {
            return true;
        }
    }
}
