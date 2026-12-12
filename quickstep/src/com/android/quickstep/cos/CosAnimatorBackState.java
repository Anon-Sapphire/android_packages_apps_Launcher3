/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.quickstep.cos;

import static com.android.launcher3.anim.AnimatorListeners.forEndCallback;

import android.animation.AnimatorSet;
import android.content.Context;

import androidx.annotation.Nullable;

import com.android.launcher3.Launcher;
import com.android.launcher3.LauncherAnimationRunner.AnimationResult;
import com.android.launcher3.LauncherState;
import com.android.launcher3.statemanager.StateManager;
import com.android.launcher3.util.RunnableList;
import com.android.quickstep.util.BackAnimState;
import com.android.quickstep.util.RectFSpringAnim;

/**
 * Lunaris {@code AnimatorBackState} with {@code registerStateAnimation = false}, used by the
 * ColorOS close animations. The content animation is not registered with the state manager, so
 * a new launch can run in parallel while home is still settling.
 *
 * AxionOS: written in Java so BackAnimState.kt stays untouched.
 */
public final class CosAnimatorBackState implements BackAnimState {
    @Nullable private final RectFSpringAnim mSpringAnim;
    @Nullable private final AnimatorSet mAnim;

    public CosAnimatorBackState(@Nullable RectFSpringAnim springAnim,
            @Nullable AnimatorSet anim) {
        mSpringAnim = springAnim;
        mAnim = anim;
    }

    @Override
    public void addOnAnimCompleteCallback(Runnable r) {
        RunnableList animWait = new RunnableList();
        if (mSpringAnim != null && mAnim != null) {
            int[] remaining = {2};
            Runnable onEnd = () -> {
                remaining[0]--;
                if (remaining[0] == 0) animWait.executeAllAndDestroy();
            };
            mSpringAnim.addAnimatorListener(forEndCallback(onEnd));
            mAnim.addListener(forEndCallback(onEnd));
        } else if (mSpringAnim != null) {
            mSpringAnim.addAnimatorListener(forEndCallback(animWait::executeAllAndDestroy));
        } else if (mAnim != null) {
            mAnim.addListener(forEndCallback(animWait::executeAllAndDestroy));
        } else {
            animWait.executeAllAndDestroy();
        }
        animWait.add(r);
    }

    @Override
    public void applyToAnimationResult(AnimationResult result, Context c) {
        if (mSpringAnim != null && mSpringAnim.isCos() && mAnim != null) {
            mAnim.addListener(forEndCallback(mSpringAnim::detachWindow));
        }
        result.setAnimation(mAnim, c);
    }

    @Override
    public void start(StateManager<LauncherState, Launcher> stateManager) {
        if (mAnim != null) mAnim.start();
    }

    public void cancel() {
        if (mSpringAnim != null) {
            if (mSpringAnim.isCos()) mSpringAnim.detachWindow(); else mSpringAnim.cancel();
        }
        if (mAnim != null) mAnim.cancel();
    }
}
