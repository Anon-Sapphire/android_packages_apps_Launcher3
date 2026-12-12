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
 *
 * Adapted for the AxionOS launcher: wraps the stock unlock controller, which
 * still runs when the ColorOS workspace reveal is switched off
 * (persist.sys.ax.unlock_anim=false).
 */

package com.android.quickstep;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Rect;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemProperties;
import android.util.Log;
import android.view.animation.LinearInterpolator;

import com.android.launcher3.LauncherState;
import com.android.launcher3.Utilities;
import com.android.launcher3.uioverrides.QuickstepLauncher;
import com.android.launcher3.util.Executors;
import com.android.launcher3.util.InteractionBoost;
import com.android.launcher3.util.ScreenOnTracker;
import com.android.quickstep.util.HomeUnlockReveal;
import com.android.systemui.shared.system.smartspace.ILauncherUnlockAnimationController;

import java.util.concurrent.CountDownLatch;

public final class HomeUnlockRevealController extends ILauncherUnlockAnimationController.Stub {
    private static final String TAG = "HomeUnlockReveal";
    private static final String PROP_ENABLED = "persist.sys.ax.unlock_anim";
    private static final long PREPARE_TIMEOUT_MS = 2000;
    private static final int PREPARE_BOOST_MS = 300;

    private static HomeUnlockRevealController sInstance;

    private QuickstepLauncher mLauncher;
    private final ILauncherUnlockAnimationController mFallback;
    private HomeUnlockReveal mWorkspaceAnimation;
    private ValueAnimator mAnimator;
    private boolean mAnimatingToUnlocked;
    private boolean mPrepared;
    /** Whether the current unlock was handed to the stock controller. */
    private boolean mUsingFallback;
    private final Runnable mPrepareTimeout = new Runnable() {
        @Override
        public void run() {
            cancel();
        }
    };
    private final ScreenOnTracker.ScreenOnListener mScreenOnListener =
            new ScreenOnTracker.ScreenOnListener() {
                @Override
                public void onScreenOnChanged(boolean isOn) {
                    if (!isOn) cancel();
                }
            };
    private final Runnable mSystemUiConnectionListener = new Runnable() {
        @Override
        public void run() {
            if (mLauncher != null && !proxy().isActive()) {
                cancel();
            }
        }
    };

    /** Called from QuickstepLauncher.setupViews with the stock controller. */
    public static ILauncherUnlockAnimationController wrap(QuickstepLauncher launcher,
            ILauncherUnlockAnimationController fallback) {
        try {
            if (sInstance != null) sInstance.destroy();
            sInstance = new HomeUnlockRevealController(launcher, fallback);
            return sInstance;
        } catch (Throwable t) {
            Log.e(TAG, "Falling back to the stock unlock animation", t);
            sInstance = null;
            return fallback;
        }
    }

    public static void onLauncherPause(QuickstepLauncher launcher) {
        HomeUnlockRevealController c = sInstance;
        if (c != null && c.mLauncher == launcher) c.cancel();
    }

    public static void onLauncherStateSetStart(QuickstepLauncher launcher, LauncherState state) {
        if (state != LauncherState.NORMAL) onLauncherPause(launcher);
    }

    public static void onLauncherDestroyed(QuickstepLauncher launcher) {
        HomeUnlockRevealController c = sInstance;
        if (c != null && c.mLauncher == launcher) {
            c.destroy();
            sInstance = null;
        }
    }

    private HomeUnlockRevealController(QuickstepLauncher launcher,
            ILauncherUnlockAnimationController fallback) {
        mLauncher = launcher;
        mFallback = fallback;
        mWorkspaceAnimation = new HomeUnlockReveal(launcher);
        ((ScreenOnTracker) ScreenOnTracker.INSTANCE.get(launcher)).addListener(mScreenOnListener);
        proxy().addOnStateChangeListener(mSystemUiConnectionListener);
    }

    private SystemUiProxy proxy() {
        return (SystemUiProxy) SystemUiProxy.INSTANCE.get(mLauncher);
    }

    private static boolean isFeatureOn() {
        return com.android.quickstep.cos.CosSettings.unlockAnimation()
                || com.android.quickstep.cos.CosSettings.unlockOriginStyle();
    }

    @Override
    public void prepareForUnlock(final boolean animateSmartspace,
            final Rect lockscreenSmartspaceBounds, final int selectedPage) {
        mUsingFallback = !isFeatureOn();
        Log.i(TAG, "prepareForUnlock fallback=" + mUsingFallback);
        if (mUsingFallback) {
            if (mFallback != null) {
                try {
                    mFallback.prepareForUnlock(animateSmartspace, lockscreenSmartspaceBounds,
                            selectedPage);
                } catch (RemoteException ignored) {
                }
            }
            return;
        }
        final Runnable prepare = new Runnable() {
            @Override
            public void run() {
                cancel();
                if (isEnabled()) {
                    // The unlock is about to start: get the CPU up before the first frame.
                    InteractionBoost.request(PREPARE_BOOST_MS);
                    mPrepared = mWorkspaceAnimation.prepareForUnlock();
                    Log.i(TAG, "prepared=" + mPrepared);
                    if (mPrepared) {
                        mLauncher.getDragLayer().postDelayed(mPrepareTimeout, PREPARE_TIMEOUT_MS);
                    }
                }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            prepare.run();
            return;
        }
        final CountDownLatch done = new CountDownLatch(1);
        Executors.MAIN_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    prepare.run();
                } catch (Throwable t) {
                    Log.e(TAG, "Unable to prepare workspace unlock", t);
                } finally {
                    done.countDown();
                }
            }
        });
        try {
            done.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void setUnlockAmount(final float amount, final boolean forceIfAnimating) {
        if (mUsingFallback) {
            if (mFallback != null) {
                try {
                    mFallback.setUnlockAmount(amount, forceIfAnimating);
                } catch (RemoteException ignored) {
                }
            }
            return;
        }
        Executors.MAIN_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                if (!isEnabled()) {
                    cancel();
                    return;
                }
                if (Float.isNaN(amount) || Float.isInfinite(amount)
                        || (mAnimator != null && !forceIfAnimating)) {
                    return;
                }
                if (mAnimator != null && mAnimatingToUnlocked && amount >= 1f) {
                    return;
                }
                mLauncher.getDragLayer().removeCallbacks(mPrepareTimeout);
                stopAnimator();
                if (amount >= 1f) {
                    cancel();
                } else if (mPrepared && mWorkspaceAnimation.finishPreparation()) {
                    mWorkspaceAnimation.setUnlockAmount(Utilities.boundToRange(amount, 0f, 1f));
                    mLauncher.getDragLayer().postDelayed(mPrepareTimeout, PREPARE_TIMEOUT_MS);
                } else {
                    cancel();
                }
            }
        });
    }

    @Override
    public void playUnlockAnimation(final boolean unlocked, final long duration,
            final long startDelay) {
        if (mUsingFallback) {
            if (mFallback != null) {
                try {
                    mFallback.playUnlockAnimation(unlocked, duration, startDelay);
                } catch (RemoteException ignored) {
                }
            }
            return;
        }
        Executors.MAIN_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                startUnlockAnimation(unlocked, duration, startDelay);
            }
        });
    }

    private void startUnlockAnimation(final boolean unlocked, long duration, long startDelay) {
        Log.i(TAG, "play unlocked=" + unlocked + " duration=" + duration + " delay=" + startDelay
                + " prepared=" + mPrepared + " enabled=" + isEnabled());
        if (!isEnabled()) {
            cancel();
            return;
        }
        if (unlocked && (!mPrepared || !mWorkspaceAnimation.isPrepared())) {
            // The preparation timed out, e.g. the PIN took longer than PREPARE_TIMEOUT_MS.
            // The keyguard still covers home here, so prepare again instead of skipping
            // the reveal; otherwise home appears without any animation.
            cancel();
            mPrepared = mWorkspaceAnimation.prepareForUnlock();
            Log.i(TAG, "late prepare=" + mPrepared);
        }
        if (!mPrepared || !mWorkspaceAnimation.isPrepared()) {
            cancel();
            return;
        }
        mLauncher.getDragLayer().removeCallbacks(mPrepareTimeout);
        stopAnimator();
        if (!mWorkspaceAnimation.finishPreparation()) {
            cancel();
            return;
        }
        float from = mWorkspaceAnimation.getUnlockAmount();
        float to = unlocked ? 1f : 0f;
        if (duration <= 0 || from == to) {
            cancel();
            return;
        }
        ValueAnimator animator = ValueAnimator.ofFloat(from, to);
        mAnimator = animator;
        mAnimatingToUnlocked = unlocked;
        animator.setDuration(Math.round(
                mWorkspaceAnimation.getDuration() * Math.abs(to - from)));
        long revealStartDelay = Math.max(0L, startDelay);
        animator.setStartDelay(unlocked ? revealStartDelay / 2 : revealStartDelay);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator value) {
                if (!isEnabled() || mWorkspaceAnimation == null
                        || !mWorkspaceAnimation.isPrepared()) {
                    cancel();
                } else {
                    mWorkspaceAnimation.setUnlockAmount((Float) value.getAnimatedValue());
                    if (unlocked && mWorkspaceAnimation.isFinished()) {
                        cancel();
                    }
                }
            }
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mAnimator == animation) {
                    mAnimator = null;
                    cancel();
                }
            }
        });
        Log.i(TAG, "animating " + animator.getDuration() + "ms");
        // Home resumes during the reveal; keep the CPU up for the whole animation and let
        // the renderer ramp up before the first frame.
        InteractionBoost.request((int) (animator.getStartDelay() + animator.getDuration()));
        InteractionBoost.requestForAnimation(mLauncher.getDragLayer());
        animator.start();
    }

    @Override
    public void setSmartspaceSelectedPage(int selectedPage) {
        if (mFallback != null) {
            try {
                mFallback.setSmartspaceSelectedPage(selectedPage);
            } catch (RemoteException ignored) {
            }
        }
    }

    @Override
    public void setSmartspaceVisibility(int visibility) {
        if (mFallback != null) {
            try {
                mFallback.setSmartspaceVisibility(visibility);
            } catch (RemoteException ignored) {
            }
        }
    }

    @Override
    public void dispatchSmartspaceStateToSysui() {
        if (mFallback != null) {
            try {
                mFallback.dispatchSmartspaceStateToSysui();
            } catch (RemoteException ignored) {
            }
        }
    }

    private boolean isEnabled() {
        return mLauncher != null && mWorkspaceAnimation != null
                && ValueAnimator.areAnimatorsEnabled() && isFeatureOn();
    }

    private void stopAnimator() {
        mAnimatingToUnlocked = false;
        if (mAnimator != null) {
            ValueAnimator animator = mAnimator;
            mAnimator = null;
            animator.cancel();
        }
    }

    public void cancel() {
        stopAnimator();
        if (mLauncher != null) {
            mLauncher.getDragLayer().removeCallbacks(mPrepareTimeout);
        }
        if (mWorkspaceAnimation != null) {
            mWorkspaceAnimation.reset();
        }
        mPrepared = false;
        if (mLauncher != null && mLauncher.getHotseat() != null) {
            mLauncher.getHotseat().postInvalidate();
        }
    }

    public void destroy() {
        if (mLauncher == null) {
            return;
        }
        cancel();
        ((ScreenOnTracker) ScreenOnTracker.INSTANCE.get(mLauncher))
                .removeListener(mScreenOnListener);
        proxy().removeOnStateChangeListener(mSystemUiConnectionListener);
        mWorkspaceAnimation = null;
        mLauncher = null;
    }
}
