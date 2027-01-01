/*
 * Copyright (C) 2026 AxionOS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.qsb;

import android.animation.ValueAnimator;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.Nullable;
import androidx.dynamicanimation.animation.FloatValueHolder;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

import com.android.launcher3.AxDockBackground;
import com.android.launcher3.LauncherPrefsExt;
import com.android.launcher3.R;
import com.android.launcher3.axion.glass.AxGlass;
import com.android.launcher3.axion.glass.AxGlassStyle;

/**
 * Small search pill above the dock. When music plays it moves aside for a small player, and both
 * stay in the middle together. The sizes are those of the same pills in Lunaris.
 *
 * Both lie on the still glass of the dock, without a live blur. A frame of the animation only moves
 * the edges of the two pills. At rest nothing is drawn, except the four small bars while music
 * plays and the row can be seen.
 */
public class AxHomeRow extends ViewGroup {

    private static final String TAG = "AxHomeRow";
    private static final int INK = 0xF2FFFFFF;
    private static final int PLAIN_FILL = 0x59000000;
    private static final int INSIDE_FILL = 0x33000000;
    private static final int PLAIN_RIM = 0x23FFFFFF;

    private static final float HEIGHT_DP = 36f;
    private static final float SEARCH_DP = 125f;
    private static final float PLAYER_DP = 144f;
    private static final float GAP_DP = 10f;
    private static final float DOCK_GAP_DP = 14f;

    private final float mDensity;
    private final SearchPill mSearch;
    private final Player mPlayer;
    private final AxNowPlaying mNowPlaying;
    private final SpringAnimation mSpring;

    /** 0: only the search pill, 1: the player has its place. A spring may pass both a little. */
    private float mOpen;
    private boolean mShowPlayer;

    public static int getPillHeight(DisplayMetrics metrics) {
        return Math.round(HEIGHT_DP * metrics.density);
    }

    /** Between the pills and the icons of the dock. */
    public static int getDockGap(DisplayMetrics metrics) {
        return Math.round(DOCK_GAP_DP * metrics.density);
    }

    public static boolean isEnabled(Context context) {
        return LauncherPrefsExt.HOTSEAT_HOME_ROW.get(context);
    }

    public AxHomeRow(Context context) {
        super(context);
        mDensity = getResources().getDisplayMetrics().density;
        // The glass draws a soft shadow around the pills.
        setClipChildren(false);
        setClipToPadding(false);
        mSearch = new SearchPill(context);
        mPlayer = new Player(context);
        mPlayer.setVisibility(INVISIBLE);
        addView(mSearch);
        addView(mPlayer);
        mNowPlaying = new AxNowPlaying(context, Math.round(HEIGHT_DP * mDensity), this::onMusic);
        mSpring = new SpringAnimation(new FloatValueHolder(0f));
        mSpring.setMinimumVisibleChange(1f / 700f);
        mSpring.setSpring(new SpringForce(0f)
                .setStiffness(330f).setDampingRatio(0.84f));
        mSpring.addUpdateListener((animation, value, velocity) -> setOpen(value));
        updateBackgrounds();
    }

    /** [search] runs on a tap on the search pill, [options] on a long press. */
    public void setActions(OnClickListener search, OnLongClickListener options) {
        mSearch.setOnClickListener(search);
        mSearch.setOnLongClickListener(options);
    }

    /** After the glass switch, the wallpaper or dark mode changed. */
    public void updateBackgrounds() {
        updateBackground(mSearch);
        updateBackground(mPlayer);
    }

    private void updateBackground(View pill) {
        Drawable glass = null;
        boolean inside = AxDockBackground.holdsSearch(getContext());
        if (!inside && AxGlass.isEnabled(getContext())) {
            glass = AxGlass.background(pill, AxGlassStyle.Companion.getROW());
        } else {
            AxGlass.clearBackground(pill);
        }
        if (glass != null) {
            if (pill.getBackground() != glass) pill.setBackground(glass);
            return;
        }
        GradientDrawable plain = pill.getBackground() instanceof GradientDrawable old
                ? old : new GradientDrawable();
        // On the plate of the dock only a light field, no glass on glass.
        plain.setColor(inside ? INSIDE_FILL : PLAIN_FILL);
        plain.setStroke(Math.max(1, Math.round(mDensity)), PLAIN_RIM);
        plain.setCornerRadius(1000f * mDensity);
        if (pill.getBackground() != plain) pill.setBackground(plain);
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        // Nothing listens to the players while an app covers the home screen.
        if (visibility == VISIBLE) mNowPlaying.start();
        else mNowPlaying.stop();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        mNowPlaying.stop();
        mSpring.cancel();
        setOpen(mShowPlayer ? 1f : 0f);
    }

    private void onMusic(@Nullable AxNowPlaying.State state) {
        if (state != null) mPlayer.setState(state);
        boolean show = state != null;
        if (!show) mPlayer.stopBars();
        if (show == mShowPlayer) return;
        mShowPlayer = show;
        float target = show ? 1f : 0f;
        if (!isAttachedToWindow() || !isShown() || !ValueAnimator.areAnimatorsEnabled()) {
            mSpring.cancel();
            setOpen(target);
            return;
        }
        mSpring.setStartValue(mOpen);
        mSpring.animateToFinalPosition(target);
    }

    private void setOpen(float open) {
        mOpen = open;
        placePills();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec),
                MeasureSpec.getSize(heightMeasureSpec));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        placePills();
    }

    private void placePills() {
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) return;
        int pill = Math.min(height, Math.round(HEIGHT_DP * mDensity));
        int top = (height - pill) / 2;
        int gap = Math.round(GAP_DP * mDensity);
        int search = Math.round(SEARCH_DP * mDensity);
        int fullPlayer = Math.min(Math.round(PLAYER_DP * mDensity),
                Math.max(pill, width - search - gap));
        int player = Math.max(pill, Math.round(fullPlayer * mOpen));
        // Both pills together are always in the middle.
        int taken = search + Math.round((gap + fullPlayer) * mOpen);
        int start = (width - taken) / 2;
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        int searchLeft = rtl ? width - start - search : start;
        int playerLeft = rtl ? searchLeft - gap - player : searchLeft + search + gap;

        mSearch.setRoom(search);
        mSearch.layout(searchLeft, top, searchLeft + search, top + pill);
        mPlayer.layout(playerLeft, top, playerLeft + player, top + pill);

        float alpha = Math.max(0f, Math.min(1f, (mOpen - 0.35f) / 0.5f));
        mPlayer.setAlpha(alpha);
        mPlayer.setVisibility(alpha > 0f ? VISIBLE : INVISIBLE);
    }

    private static void haptic(View view) {
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
    }

    /** Glass pill with a magnifier and the word Search. */
    private static final class SearchPill extends View {
        private final Paint mIcon = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint mText = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final String mLabel;
        private CharSequence mShortLabel;
        private int mRoom = -1;

        SearchPill(Context context) {
            super(context);
            float d = getResources().getDisplayMetrics().density;
            mIcon.setColor(INK);
            mIcon.setStyle(Paint.Style.STROKE);
            mIcon.setStrokeCap(Paint.Cap.ROUND);
            mIcon.setStrokeWidth(2f * d);
            mText.setColor(INK);
            // In dp: the pill does not grow with the font size.
            mText.setTextSize(15f * d);
            mLabel = context.getString(R.string.abandoned_search);
            mShortLabel = mLabel;
            setContentDescription(mLabel);
        }

        /** Width of the pill. A longer word is cut for it. */
        void setRoom(int room) {
            if (room == mRoom) return;
            mRoom = room;
            float d = getResources().getDisplayMetrics().density;
            mShortLabel = TextUtils.ellipsize(mLabel, mText, Math.max(0f, room - 52f * d),
                    TextUtils.TruncateAt.END);
            invalidate();
        }

        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            float cy = getHeight() / 2f;
            // Magnifier and word are in the middle together.
            float taken = 21f * d + mText.measureText(mShortLabel, 0, mShortLabel.length());
            float start = (getWidth() - taken) / 2f;
            float cx = rtl ? getWidth() - start - 6.5f * d : start + 6.5f * d;
            float r = 5.5f * d;
            canvas.drawCircle(cx - d, cy - d, r, mIcon);
            float a = r * 0.72f;
            canvas.drawLine(cx - d + a, cy - d + a, cx + 6f * d, cy + 6f * d, mIcon);

            float baseline = cy - (mText.ascent() + mText.descent()) / 2f;
            mText.setTextAlign(rtl ? Paint.Align.RIGHT : Paint.Align.LEFT);
            canvas.drawText(mShortLabel, 0, mShortLabel.length(),
                    rtl ? getWidth() - start - 21f * d : start + 21f * d, baseline, mText);
        }
    }

    /** Glass pill with the cover, the bars and three buttons. */
    private final class Player extends ViewGroup {
        private final Cover mCover;
        private final Bars mBars;
        private final Glyph mPrevious;
        private final Glyph mPlay;
        private final Glyph mNext;
        @Nullable private AxNowPlaying.State mState;

        Player(Context context) {
            super(context);
            mCover = new Cover(context);
            mBars = new Bars(context);
            mPrevious = new Glyph(context, Glyph.PREVIOUS, R.string.home_row_previous);
            mPlay = new Glyph(context, Glyph.PLAY, R.string.home_row_play);
            mNext = new Glyph(context, Glyph.NEXT, R.string.home_row_next);
            addView(mCover);
            addView(mBars);
            addView(mPrevious);
            addView(mPlay);
            addView(mNext);
            setOnClickListener(v -> openApp());
            mPrevious.setOnClickListener(v -> {
                if (mState == null) return;
                haptic(v);
                mState.controller.getTransportControls().skipToPrevious();
            });
            mNext.setOnClickListener(v -> {
                if (mState == null) return;
                haptic(v);
                mState.controller.getTransportControls().skipToNext();
            });
            mPlay.setOnClickListener(v -> {
                if (mState == null) return;
                haptic(v);
                if (mState.playing) mState.controller.getTransportControls().pause();
                else mState.controller.getTransportControls().play();
            });
        }

        void setState(AxNowPlaying.State state) {
            mState = state;
            mCover.setPicture(state.cover);
            mPlay.setType(state.playing ? Glyph.PAUSE : Glyph.PLAY,
                    state.playing ? R.string.home_row_pause : R.string.home_row_play);
            mBars.setPlaying(state.playing);
            setContentDescription(state.title);
        }

        void stopBars() {
            mBars.setPlaying(false);
        }

        private void openApp() {
            if (mState == null) return;
            haptic(this);
            Context context = getContext();
            PendingIntent screen = mState.controller.getSessionActivity();
            ActivityOptions options =
                    ActivityOptions.makeClipRevealAnimation(this, 0, 0, getWidth(), getHeight());
            try {
                if (screen != null && screen.isActivity()) {
                    options.setPendingIntentBackgroundActivityStartMode(
                            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                    screen.send(context, 0, null, null, null, null, options.toBundle());
                    return;
                }
            } catch (PendingIntent.CanceledException e) {
                Log.w(TAG, "The player has no screen any more");
            }
            Intent app = context.getPackageManager()
                    .getLaunchIntentForPackage(mState.controller.getPackageName());
            if (app == null) return;
            try {
                context.startActivity(app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        options.toBundle());
            } catch (ActivityNotFoundException | SecurityException e) {
                Log.w(TAG, "Can not open the player", e);
            }
        }

        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int w = r - l;
            int h = b - t;
            // Media controls keep their order in right-to-left languages.
            int margin = Math.round(h * 0.14f);
            int cover = h - 2 * margin;
            mCover.layout(margin, margin, margin + cover, margin + cover);
            int bars = Math.round(h * 0.5f);
            int barsLeft = margin + cover + Math.round(h * 0.14f);
            mBars.layout(barsLeft, 0, barsLeft + bars, h);
            int start = barsLeft + bars + Math.round(h * 0.06f);
            int cell = Math.max(0, (w - start - Math.round(h * 0.12f)) / 3);
            mPrevious.layout(start, 0, start + cell, h);
            mPlay.layout(start + cell, 0, start + 2 * cell, h);
            mNext.layout(start + 2 * cell, 0, start + 3 * cell, h);
        }
    }

    /** Round cover. A new picture fades in over the old one. */
    private static final class Cover extends View {
        private static final long FADE_MS = 260;

        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint mOldPaint =
                new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint mPlain = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix mMatrix = new Matrix();
        private Bitmap mPicture;
        private Bitmap mOld;
        private float mFade = 1f;
        private ValueAnimator mAnimator;

        Cover(Context context) {
            super(context);
            mPlain.setColor(0x38FFFFFF);
        }

        void setPicture(@Nullable Bitmap picture) {
            if (picture == mPicture) return;
            if (mAnimator != null) mAnimator.cancel();
            mOld = mPicture;
            mPicture = picture;
            setShader(mOldPaint, mOld);
            setShader(mPaint, mPicture);
            if (!isShown() || !ValueAnimator.areAnimatorsEnabled()) {
                mFade = 1f;
                mOld = null;
                invalidate();
                return;
            }
            mFade = 0f;
            mAnimator = ValueAnimator.ofFloat(0f, 1f).setDuration(FADE_MS);
            mAnimator.addUpdateListener(animator -> {
                mFade = (float) animator.getAnimatedValue();
                if (mFade >= 1f) {
                    mOld = null;
                    mOldPaint.setShader(null);
                }
                invalidate();
            });
            mAnimator.start();
        }

        private void setShader(Paint paint, @Nullable Bitmap picture) {
            if (picture == null) {
                paint.setShader(null);
                return;
            }
            BitmapShader shader =
                    new BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            float scale = getWidth() / (float) picture.getWidth();
            mMatrix.setScale(scale, scale);
            shader.setLocalMatrix(mMatrix);
            paint.setShader(shader);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            setShader(mOldPaint, mOld);
            setShader(mPaint, mPicture);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float c = getWidth() / 2f;
            if (mFade < 1f) drawOne(canvas, c, mOld, mOldPaint, 1f);
            drawOne(canvas, c, mPicture, mPaint, mFade);
        }

        private void drawOne(Canvas canvas, float c, Bitmap picture, Paint paint, float alpha) {
            if (picture == null) {
                mPlain.setAlpha(Math.round(0x38 * alpha));
                canvas.drawCircle(c, c, c, mPlain);
                // A note: a head, a stem and a flag.
                mPlain.setAlpha(Math.round(0xE0 * alpha));
                float u = c / 10f;
                canvas.drawCircle(c - 1.6f * u, c + 3.4f * u, 2.2f * u, mPlain);
                canvas.drawRect(c - 0.4f * u, c - 5f * u, c + 0.7f * u, c + 3.4f * u, mPlain);
                canvas.drawRect(c - 0.4f * u, c - 5f * u, c + 3.8f * u, c - 3.2f * u, mPlain);
                return;
            }
            paint.setAlpha(Math.round(255 * alpha));
            canvas.drawCircle(c, c, c, paint);
        }
    }

    /**
     * Four bars that move while music plays. They draw 24 times a second instead of with every
     * frame of the display, only their own small place, and not at all while they can not be seen.
     */
    private static final class Bars extends View {
        private static final long STEP_MS = 42;
        private static final float[] SPEED = {0.0083f, 0.0109f, 0.0071f, 0.0097f};

        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mBar = new RectF();
        private final Runnable mStep = this::step;
        private boolean mPlaying;
        private boolean mSeen;
        private boolean mRunning;
        /** 0: flat, 1: full height. */
        private float mLevel;

        Bars(Context context) {
            super(context);
            mPaint.setColor(INK);
        }

        void setPlaying(boolean playing) {
            if (mPlaying == playing) return;
            mPlaying = playing;
            run();
        }

        @Override
        public void onVisibilityAggregated(boolean isVisible) {
            super.onVisibilityAggregated(isVisible);
            mSeen = isVisible;
            run();
        }

        private void run() {
            boolean moves = mSeen && ValueAnimator.areAnimatorsEnabled()
                    && (mPlaying || mLevel > 0f);
            if (!moves) {
                removeCallbacks(mStep);
                mRunning = false;
                mLevel = mPlaying ? 0.6f : 0f;
                invalidate();
            } else if (!mRunning) {
                mRunning = true;
                postOnAnimation(mStep);
            }
        }

        private void step() {
            if (!mRunning) return;
            mLevel += mPlaying ? Math.min(0.2f, 1f - mLevel) : -Math.min(0.2f, mLevel);
            if (mLevel < 0.01f && !mPlaying) mLevel = 0f;
            invalidate();
            if (mPlaying || mLevel > 0f) postOnAnimationDelayed(mStep, STEP_MS);
            else mRunning = false;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            // Four bars with three gaps, a gap a little narrower than a bar.
            float bar = w / 6.7f;
            float pitch = (w - bar) / 3f;
            long now = SystemClock.uptimeMillis();
            for (int i = 0; i < SPEED.length; i++) {
                double wave = 0.5 + 0.5 * Math.sin(now * SPEED[i] + i * 1.7);
                float tall = Math.max(bar, h * (0.1f + 0.36f * (float) wave * mLevel));
                float left = i * pitch;
                mBar.set(left, (h - tall) / 2f, left + bar, (h + tall) / 2f);
                canvas.drawRoundRect(mBar, bar / 2f, bar / 2f, mPaint);
            }
        }
    }

    /** A media button. */
    private static final class Glyph extends View {
        static final int PREVIOUS = 0;
        static final int PLAY = 1;
        static final int PAUSE = 2;
        static final int NEXT = 3;

        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();
        private final float mUnit;
        private int mType;

        Glyph(Context context, int type, int description) {
            super(context);
            mUnit = getResources().getDisplayMetrics().density;
            mPaint.setColor(INK);
            mPaint.setStyle(Paint.Style.FILL_AND_STROKE);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            mPaint.setStrokeWidth(1.6f * mUnit);
            mType = type;
            setContentDescription(context.getString(description));
            build();
        }

        void setType(int type, int description) {
            if (type == mType) return;
            mType = type;
            setContentDescription(getContext().getString(description));
            build();
            invalidate();
        }

        /** Around 0,0. */
        private void build() {
            mPath.reset();
            switch (mType) {
                case PLAY -> triangle(-4.2f, 5.8f, 6.6f);
                case PAUSE -> {
                    mPath.addRect(u(-5.2f), u(-6.2f), u(-2.4f), u(6.2f), Path.Direction.CW);
                    mPath.addRect(u(2.4f), u(-6.2f), u(5.2f), u(6.2f), Path.Direction.CW);
                }
                case PREVIOUS -> {
                    triangle(5.4f, -3f, 5.4f);
                    mPath.addRect(u(-5.6f), u(-5.2f), u(-4.6f), u(5.2f), Path.Direction.CW);
                }
                case NEXT -> {
                    triangle(-5.4f, 3f, 5.4f);
                    mPath.addRect(u(4.6f), u(-5.2f), u(5.6f), u(5.2f), Path.Direction.CW);
                }
            }
        }

        private float u(float value) {
            return value * mUnit;
        }

        private void triangle(float base, float tip, float half) {
            mPath.moveTo(u(base), u(-half));
            mPath.lineTo(u(tip), 0f);
            mPath.lineTo(u(base), u(half));
            mPath.close();
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> press(0.84f, 80);
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> press(1f, 180);
            }
            return super.onTouchEvent(event);
        }

        private void press(float scale, long time) {
            animate().cancel();
            animate().scaleX(scale).scaleY(scale).setDuration(time).start();
        }

        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.translate(getWidth() / 2f, getHeight() / 2f);
            canvas.drawPath(mPath, mPaint);
        }
    }
}
