/*
 * Copyright (C) 2026 AxionOS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3;

import android.animation.ObjectAnimator;
import android.view.animation.Interpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import com.android.launcher3.icons.FastBitmapDrawable;
import com.android.quickstep.cos.CosSettings;

/**
 * ColorOS-style press feedback for app icons: the icon sinks while it is held and springs back
 * with a small overshoot when it is let go.
 *
 * It replaces the stock press zoom (icon grows to 1.1x) and drives the same scale of the
 * {@link FastBitmapDrawable}, through its own scaleAnimation, so everything that reads the
 * pressed scale (app launch, drag, taskbar drag) stays in sync with what is on screen.
 */
public final class IconPressFeedback {

    static final float PRESSED_SCALE = 0.88f;
    private static final long PRESS_DURATION = 160;
    private static final long RELEASE_DURATION = 420;
    private static final Interpolator PRESS = new PathInterpolator(0.2f, 0f, 0f, 1f);
    private static final Interpolator RELEASE = new OvershootInterpolator(2.2f);

    private IconPressFeedback() { }

    /** Icons currently shown as pressed. */
    private static final Set<BubbleTextView> sDown =
            Collections.newSetFromMap(new WeakHashMap<>());

    /** Whether the switch is on. */
    public static boolean isEnabled(BubbleTextView view) {
        return CosSettings.iconPressFeedback(view.getContext());
    }

    /**
     * Called by BubbleTextView#drawableStateChanged before the state reaches the icon. Turns the
     * stock press zoom off while the effect is on, so the switch works without a restart.
     *
     * @return whether the effect handles this view
     */
    public static boolean beforeStateChange(BubbleTextView view) {
        FastBitmapDrawable icon = view.getIcon();
        if (icon == null || view.getShowingMinimalPopup()) {
            return false;
        }
        boolean feedback = isEnabled(view);
        icon.setAnimationEnabled(!feedback);
        return feedback;
    }

    /** Called by BubbleTextView#drawableStateChanged after the state reached the icon. */
    public static void afterStateChange(BubbleTextView view, boolean feedback) {
        FastBitmapDrawable icon = view.getIcon();
        if (!feedback || icon == null) {
            sDown.remove(view);
            return;
        }
        boolean pressed = false;
        for (int state : view.getDrawableState()) {
            if (state == android.R.attr.state_pressed) {
                pressed = true;
                break;
            }
        }
        boolean wasDown = sDown.contains(view);
        if (pressed == wasDown) {
            return;
        }
        if (pressed) {
            sDown.add(view);
        } else {
            sDown.remove(view);
        }
        apply(icon, pressed, icon.isVisible() && view.isAttachedToWindow());
    }

    /** Forgets the pressed state, e.g. when the icon is replaced or its scale is reset. */
    public static void reset(BubbleTextView view) {
        sDown.remove(view);
    }

    /**
     * Animates the icon to its pressed or released size.
     *
     * @param animate false to jump there, e.g. while the icon is not shown
     */
    public static void apply(FastBitmapDrawable icon, boolean pressed, boolean animate) {
        float target = pressed ? PRESSED_SCALE : 1f;
        ObjectAnimator running = icon.scaleAnimation;
        if (running != null) {
            running.cancel();
        }
        if (!animate) {
            icon.resetScale();
            if (pressed) {
                FastBitmapDrawable.SCALE.setValue(icon, target);
                // Keep an animator in place so getAnimatedScale() reports the pressed size.
                icon.scaleAnimation = ObjectAnimator.ofFloat(icon, FastBitmapDrawable.SCALE,
                        target).setDuration(0);
            }
            return;
        }
        ObjectAnimator anim = ObjectAnimator.ofFloat(icon, FastBitmapDrawable.SCALE, target);
        anim.setDuration(pressed ? PRESS_DURATION : RELEASE_DURATION);
        anim.setInterpolator(pressed ? PRESS : RELEASE);
        icon.scaleAnimation = anim;
        anim.start();
    }
}
