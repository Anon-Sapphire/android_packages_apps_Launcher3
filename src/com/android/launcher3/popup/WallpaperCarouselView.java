/*
 * Copyright (C) 2027 The AxionAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.popup;

import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;
import static com.android.launcher3.util.Executors.THREAD_POOL_EXECUTOR;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.android.app.animation.Interpolators;
import com.android.launcher3.R;
import com.android.launcher3.Utilities;
import com.android.launcher3.util.Themes;

import java.util.List;

/**
 * The last wallpapers in a row, for the menu of the home screen. The current one is a wide card,
 * the others are pills. They always fill the width of the menu exactly.
 *
 * The widths move inside this view only, so choosing one never lays out the launcher again.
 */
public class WallpaperCarouselView extends ViewGroup {

    private static final long SELECT_DURATION_MS = 350;
    private static final long FADE_DURATION_MS = 200;
    private static final int PLACEHOLDER_COLOR = 0x33888888;

    private final List<WallpaperHistory.Entry> mEntries;
    private final float mSelectedWeight;
    private final float mPillWeight;
    private final int mChipHeight;
    private final float mSelectedRadius;
    private final int mGap;
    private final int mCheckSize;
    private final int mAccentColor;
    private final Drawable mTick;

    private int mSelected;
    private boolean mApplying;
    @Nullable private ValueAnimator mAnimator;

    public WallpaperCarouselView(Context context, WallpaperHistory.State state,
            int backgroundColor, float cornerRadius) {
        super(context);
        Resources res = getResources();
        mEntries = state.entries;
        mSelected = state.firstIsCurrent ? 0 : -1;
        mSelectedWeight = res.getDimension(R.dimen.wallpaper_carousel_selected_width);
        mPillWeight = res.getDimension(R.dimen.wallpaper_carousel_pill_width);
        mChipHeight = res.getDimensionPixelSize(R.dimen.wallpaper_carousel_chip_height);
        mSelectedRadius = res.getDimension(R.dimen.wallpaper_carousel_selected_radius);
        mGap = res.getDimensionPixelSize(R.dimen.wallpaper_carousel_item_gap);
        mCheckSize = res.getDimensionPixelSize(R.dimen.wallpaper_carousel_check_size);
        mAccentColor = Themes.getColorAccent(context);
        mTick = context.getDrawable(R.drawable.ic_wallpaper_tick).mutate();
        mTick.setTint(ColorUtils.calculateLuminance(mAccentColor) > 0.4
                ? ColorUtils.blendARGB(mAccentColor, Color.BLACK, 0.72f) : Color.WHITE);

        GradientDrawable background = new GradientDrawable();
        background.setColor(backgroundColor);
        background.setCornerRadius(cornerRadius);
        setBackground(background);
        int padding = res.getDimensionPixelSize(R.dimen.wallpaper_carousel_horizontal_padding);
        setPadding(padding, 0, padding, 0);

        for (int i = 0; i < mEntries.size(); i++) {
            Chip chip = new Chip(context);
            int index = i;
            chip.setContentDescription(
                    context.getString(R.string.wallpaper_carousel_item, index + 1));
            chip.setSelection(index == mSelected ? 1f : 0f);
            chip.setSelected(index == mSelected);
            chip.setOnClickListener(v -> onChipClicked(index));
            addView(chip);
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        Context app = getContext().getApplicationContext();
        for (int i = 0; i < mEntries.size(); i++) {
            Chip chip = (Chip) getChildAt(i);
            WallpaperHistory.Entry entry = mEntries.get(i);
            THREAD_POOL_EXECUTOR.execute(() -> {
                Bitmap preview = WallpaperHistory.loadPreview(app, entry);
                MAIN_EXECUTOR.execute(() -> {
                    if (preview != null && chip.isAttachedToWindow()) {
                        chip.setPreview(preview);
                    }
                });
            });
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (mAnimator != null) {
            mAnimator.cancel();
            mAnimator = null;
        }
    }

    private void onChipClicked(int index) {
        if (mApplying || index == mSelected) {
            return;
        }
        int previous = mSelected;
        mApplying = true;
        select(index);
        WallpaperHistory.applyAsync(getContext(), mEntries.get(index), success -> {
            mApplying = false;
            if (!success && isAttachedToWindow()) {
                select(previous);
            }
        });
    }

    private void select(int index) {
        mSelected = index;
        if (mAnimator != null) {
            mAnimator.cancel();
        }
        int count = getChildCount();
        float[] from = new float[count];
        for (int i = 0; i < count; i++) {
            Chip chip = (Chip) getChildAt(i);
            from[i] = chip.mSelection;
            chip.setSelected(i == index);
        }
        mAnimator = ValueAnimator.ofFloat(0f, 1f);
        mAnimator.setDuration(SELECT_DURATION_MS);
        mAnimator.setInterpolator(Interpolators.EMPHASIZED);
        mAnimator.addUpdateListener(animation -> {
            float progress = (float) animation.getAnimatedValue();
            for (int i = 0; i < count; i++) {
                ((Chip) getChildAt(i)).setSelection(
                        Utilities.mapRange(progress, from[i], i == index ? 1f : 0f));
            }
            layoutChips();
        });
        mAnimator.start();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(getDefaultSize(getSuggestedMinimumWidth(), widthMeasureSpec),
                getDefaultSize(mChipHeight, heightMeasureSpec));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        layoutChips();
    }

    private void layoutChips() {
        int count = getChildCount();
        float total = 0f;
        for (int i = 0; i < count; i++) {
            total += weightOf((Chip) getChildAt(i));
        }
        if (total <= 0f) {
            return;
        }
        int width = getWidth();
        float available = Math.max(0,
                width - getPaddingLeft() - getPaddingRight() - mGap * (count - 1));
        int top = (getHeight() - mChipHeight) / 2;
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        float start = getPaddingLeft();
        for (int i = 0; i < count; i++) {
            Chip chip = (Chip) getChildAt(i);
            float end = start + available * weightOf(chip) / total;
            int left = Math.round(rtl ? width - end : start);
            int right = Math.round(rtl ? width - start : end);
            chip.measure(MeasureSpec.makeMeasureSpec(right - left, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(mChipHeight, MeasureSpec.EXACTLY));
            chip.layout(left, top, right, top + mChipHeight);
            start = end + mGap;
        }
    }

    private float weightOf(Chip chip) {
        return Utilities.mapRange(chip.mSelection, mPillWeight, mSelectedWeight);
    }

    private final class Chip extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint mPlainPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix mMatrix = new Matrix();
        @Nullable private Bitmap mPreview;
        @Nullable private BitmapShader mShader;
        private float mPreviewAlpha;
        private float mSelection;

        Chip(Context context) {
            super(context);
        }

        void setSelection(float selection) {
            if (mSelection != selection) {
                mSelection = selection;
                invalidate();
            }
        }

        void setPreview(Bitmap preview) {
            mPreview = preview;
            mShader = new BitmapShader(preview, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            mPaint.setShader(mShader);
            updateMatrix();
            ValueAnimator fade = ValueAnimator.ofFloat(0f, 1f);
            fade.setDuration(FADE_DURATION_MS);
            fade.addUpdateListener(animation -> {
                mPreviewAlpha = (float) animation.getAnimatedValue();
                invalidate();
            });
            fade.start();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            updateMatrix();
        }

        /** Fills the chip with the middle of the picture. */
        private void updateMatrix() {
            if (mPreview == null || mShader == null || getWidth() == 0) {
                return;
            }
            float scale = Math.max(getWidth() / (float) mPreview.getWidth(),
                    getHeight() / (float) mPreview.getHeight());
            mMatrix.setScale(scale, scale);
            mMatrix.postTranslate((getWidth() - mPreview.getWidth() * scale) / 2f,
                    (getHeight() - mPreview.getHeight() * scale) / 2f);
            mShader.setLocalMatrix(mMatrix);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float width = getWidth();
            float height = getHeight();
            float pillRadius = Math.min(width, height) / 2f;
            float radius = Math.min(pillRadius,
                    Utilities.mapRange(mSelection, pillRadius, mSelectedRadius));
            if (mPreviewAlpha < 1f) {
                mPlainPaint.setColor(PLACEHOLDER_COLOR);
                canvas.drawRoundRect(0, 0, width, height, radius, radius, mPlainPaint);
            }
            if (mShader != null && mPreviewAlpha > 0f) {
                mPaint.setAlpha(Math.round(255 * mPreviewAlpha));
                canvas.drawRoundRect(0, 0, width, height, radius, radius, mPaint);
            }
            if (mSelection > 0f) {
                int alpha = Math.round(255 * Math.min(1f, mSelection));
                float checkRadius = mCheckSize / 2f * (0.6f + 0.4f * mSelection);
                mPlainPaint.setColor(mAccentColor);
                mPlainPaint.setAlpha(alpha);
                canvas.drawCircle(width / 2f, height / 2f, checkRadius, mPlainPaint);
                int tick = Math.round(checkRadius * 0.56f);
                int centerX = Math.round(width / 2f);
                int centerY = Math.round(height / 2f);
                mTick.setBounds(centerX - tick, centerY - tick, centerX + tick, centerY + tick);
                mTick.setAlpha(alpha);
                mTick.draw(canvas);
            }
        }
    }
}
