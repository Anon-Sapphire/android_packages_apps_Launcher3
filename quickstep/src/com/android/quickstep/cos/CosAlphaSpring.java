/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.quickstep.cos;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.os.SystemClock;
import android.view.RenderNodeAnimator;
import android.view.View;

import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

import com.android.launcher3.util.lunaris.SpringInterpolator;

import java.util.WeakHashMap;

/**
 * Alpha spring for the ColorOS animations, run on the RenderThread like Lunaris' Luminous.
 *
 * AxionOS: Luminous needs Lunaris framework hooks (retarget, last rendered value). This uses
 * the stock RenderNodeAnimator with the same spring curve; RenderNodeAnimator turns the Java
 * interpolator into a lookup table for the RenderThread. On cancel the current value comes
 * from the curve at the elapsed time. Falls back to a UI thread spring without hardware
 * acceleration.
 */
public final class CosAlphaSpring {

    private static final float DISTANCE_EPSILON = 1e-4f;

    private static final WeakHashMap<View, Run> sRuns = new WeakHashMap<>();

    private CosAlphaSpring() { }

    /** Springs the view alpha to {@code target}, taking over a running alpha spring. */
    public static void spring(View view, float target, float stiffness, float dampingRatio) {
        float velocity = 0f;
        Run old = sRuns.get(view);
        if (old != null) {
            velocity = old.velocity();
            cancel(view);
        }
        float from = view.getAlpha();
        float distance = target - from;
        float durationScale = ValueAnimator.getDurationScale();
        if (durationScale <= 0f || !view.isAttachedToWindow()
                || Math.abs(distance) < DISTANCE_EPSILON) {
            view.setAlpha(target);
            return;
        }
        if (!view.isHardwareAccelerated()) {
            springOnUiThread(view, from, target, stiffness, dampingRatio, velocity);
            return;
        }
        SpringInterpolator spring = new SpringInterpolator(stiffness, dampingRatio,
                velocity * durationScale / distance);
        long duration = spring.getDurationMillis();
        RenderNodeAnimator anim = new RenderNodeAnimator(RenderNodeAnimator.ALPHA, target);
        anim.setTarget(view);
        anim.setStartValue(from);
        anim.setDuration(duration);
        anim.setInterpolator(spring);
        Run run = new Run(anim, null, spring, from, target,
                Math.max(1L, (long) (duration * durationScale)));
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationStart(Animator animation) {
                run.startTime = SystemClock.uptimeMillis();
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (sRuns.get(view) == run) sRuns.remove(view);
            }
        });
        sRuns.put(view, run);
        if (view.getViewRootImpl() != null) {
            view.getViewRootImpl().notifyRendererOfExpensiveFrame();
        }
        anim.start();
    }

    private static void springOnUiThread(View view, float from, float target, float stiffness,
            float dampingRatio, float velocity) {
        SpringAnimation anim = new SpringAnimation(view, DynamicAnimation.ALPHA);
        anim.setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_ALPHA);
        anim.setStartValue(from);
        anim.setStartVelocity(velocity);
        anim.setSpring(new SpringForce(target)
                .setStiffness(stiffness)
                .setDampingRatio(dampingRatio));
        Run run = new Run(null, anim, null, from, target, 0L);
        anim.addEndListener((a, canceled, value, v) -> {
            if (sRuns.get(view) == run) sRuns.remove(view);
        });
        sRuns.put(view, run);
        anim.start();
    }

    /** Cancels a running alpha spring, leaving the alpha where it is on screen. */
    public static void cancel(View view) {
        Run run = sRuns.remove(view);
        if (run == null) return;
        if (run.renderAnim != null) {
            float value = run.value();
            run.renderAnim.cancel();
            view.setAlpha(value);
        } else if (run.uiAnim.isRunning()) {
            run.uiAnim.cancel();
        }
    }

    private static final class Run {
        final RenderNodeAnimator renderAnim;
        final SpringAnimation uiAnim;
        final SpringInterpolator spring;
        final float from;
        final float target;
        final long scaledDurationMillis;
        long startTime = -1L;

        Run(RenderNodeAnimator renderAnim, SpringAnimation uiAnim, SpringInterpolator spring,
                float from, float target, long scaledDurationMillis) {
            this.renderAnim = renderAnim;
            this.uiAnim = uiAnim;
            this.spring = spring;
            this.from = from;
            this.target = target;
            this.scaledDurationMillis = scaledDurationMillis;
        }

        private float fraction() {
            if (startTime < 0L) return 0f;
            float f = (float) (SystemClock.uptimeMillis() - startTime) / scaledDurationMillis;
            return Math.max(0f, Math.min(1f, f));
        }

        float value() {
            float v = from + (target - from) * spring.getInterpolation(fraction());
            return Math.max(0f, Math.min(1f, v));
        }

        /** Current velocity in alpha per second, to carry into the next spring. */
        float velocity() {
            if (uiAnim != null || startTime < 0L) return 0f;
            float f = fraction();
            if (f >= 1f) return 0f;
            double seconds = spring.getDurationMillis() / 1000.0;
            double timeScale = seconds * 1000.0 / scaledDurationMillis;
            return (float) ((target - from) * spring.velocityAt(f * seconds) * timeScale);
        }
    }
}
