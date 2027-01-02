/*
 * Copyright (C) 2027 AxionOS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.allapps;

import static com.android.launcher3.LauncherPrefsExt.ALL_APPS_GROUPED_HIDDEN;
import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;
import static com.android.launcher3.util.Executors.ORDERED_BG_EXECUTOR;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Looper;
import android.os.MessageQueue;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.android.launcher3.BubbleTextView;
import com.android.launcher3.Insettable;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.Utilities;
import com.android.launcher3.axion.glass.AxGlass;
import com.android.launcher3.icons.BitmapInfo;
import com.android.launcher3.model.data.AppInfo;
import com.android.launcher3.touch.ItemClickHandler;
import com.android.launcher3.touch.ItemLongClickListener;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The grouped app drawer: cards of apps that can be resized, moved, removed and added again.
 *
 * <p>Everything that moves is driven by springs that follow the finger and can turn around at any
 * moment. While the drawer opens each card is one hardware layer until it has arrived. An open
 * drawer closes as one piece like the normal drawer: one layer that moves down and fades. So a
 * frame only moves finished pictures. Nothing is drawn while nothing moves.
 *
 * <p>Lengths are in units of 1/1080 of the screen width, see {@link #u(float)}.
 */
final class AxDrawerBoard extends ViewGroup implements Insettable {

    /** What the board needs from the drawer around it. */
    interface Host {
        AppInfo[] getBoardApps();

        AllAppsStore getBoardStore();

        List<String> getBoardPredictions();

        /** The user asked for the search field. */
        void openBoardSearch();

        /** The cards or the list came to the front. */
        void onBoardSearchChanged();
    }

    private static final int FULL = AxDrawerGroups.FULL;
    private static final int HALF = AxDrawerGroups.HALF;

    private static final float FULL_W = 928;
    private static final float HALF_W = 442;
    private static final float GAP = 44;
    private static final float ROW_1 = 262;
    private static final float ROW_2 = 436;
    private static final float ROW_STEP = ROW_2 - ROW_1;
    private static final float LABEL = 92;
    private static final float RADIUS = 84;
    /** Room around a card for the edit handles, so that its layer does not cut them off. */
    private static final float MARGIN = 26;
    private static final float EDIT_SHIFT = 130;
    private static final int MAX_RANK = 4;
    private static final int DARK_INK = 0xFF2B2029;

    /** Upper cards are quicker when the drawer opens, lower cards when it closes. */
    private static final float[] OPEN_STIFFNESS = {640, 470, 350, 265, 210};
    private static final float[] CLOSE_STIFFNESS = {420, 500, 600, 720, 820};

    private static final int NONE = 0;
    private static final int WAIT = 1;
    private static final int RESIZE = 2;
    private static final int DRAG = 3;
    private static final int LIFT_DELAY_MS = 170;
    private static final int SWAP_PAUSE_MS = 220;

    private final Host mHost;
    private final LayoutInflater mInflater;
    private final Content mContent;
    private final Scroller mScroll;
    private final Backdrop mBackdrop;
    private final Strip mTopStrip;
    private final Strip mBottomStrip;
    private final Pill mPill;
    private final Dots mDots;
    private final LinearLayout mBar;
    private final TextView mAdd;
    private final TextView mDone;

    private final Map<String, AppInfo> mApps = new HashMap<>();
    private final Map<String, Card> mCards = new HashMap<>();
    private final ArrayDeque<Card> mToFill = new ArrayDeque<>();
    private List<AxDrawerGroups.Group> mGroups = new ArrayList<>();
    private int mBuild;
    private boolean mRefreshLater;

    private final Rect mInsets = new Rect();
    private float mUnit = 1;
    private float mSide;
    private int mShape;
    /** The colours of the theme. A change of the theme makes the launcher and this view again. */
    private final boolean mLight;
    /** Text and everything that is drawn in lines. */
    private final int mInk;
    private final int mMenuShade;
    private final int mSheetShade;
    /** A thin line around the cards, so that they do not get lost on a white wallpaper. */
    private final int mEdgeColor;
    private int mTint;

    private float mOpen;
    private boolean mUp = true;
    /** The drawer was open and closes now, all cards together. */
    private boolean mWhole;
    private boolean mByHand;
    private float mRange;
    private boolean mEditing;
    private boolean mSearching;

    private final Spring mEdit = new Spring(0, 300, .9f, .002f);
    private final Spring mShift = new Spring(0, 260, .85f, .2f);
    private final Spring mShown = new Spring(1, 420, 1f, .004f);
    private Popup mMenu;
    private Popup mSheet;
    private final List<Popup> mPopups = new ArrayList<>();

    private boolean mPosted;
    private long mLastFrame;
    private float mTime;
    private final Choreographer.FrameCallback mFrame = this::onFrame;
    private final MessageQueue.IdleHandler mFillWhenIdle = () -> {
        Card card = mToFill.poll();
        if (card != null) card.fill();
        return !mToFill.isEmpty();
    };

    AxDrawerBoard(Context context, Host host) {
        super(context);
        mHost = host;
        mInflater = LayoutInflater.from(context);
        mLight = !Utilities.isDarkTheme(context);
        mInk = mLight ? DARK_INK : Color.WHITE;
        mMenuShade = mLight ? 0x1F3C2332 : 0x33000000;
        mSheetShade = mLight ? 0x383C2332 : 0x73000000;
        mEdgeColor = mLight ? 0x1F46283C : 0;
        mTint = AxGlass.drawerTint(mLight);
        setClipChildren(false);

        mBackdrop = new Backdrop(context, mLight);
        mContent = new Content(context);
        mScroll = new Scroller(context);
        mScroll.addView(mContent, new LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT));
        addView(mScroll);
        mTopStrip = new Strip(context, true);
        addView(mTopStrip);
        mBottomStrip = new Strip(context, false);
        addView(mBottomStrip);
        mPill = new Pill(context);
        mPill.setOnClickListener(v -> mHost.openBoardSearch());
        addView(mPill);
        mDots = new Dots(context);
        mDots.setOnClickListener(v -> openMenu());
        addView(mDots);

        mBar = new LinearLayout(context);
        mBar.setGravity(Gravity.END);
        mAdd = barButton("+");
        mAdd.setContentDescription(context.getText(R.string.grouped_drawer_add));
        mAdd.setOnClickListener(v -> openAddSheet());
        mDone = barButton(context.getText(R.string.grouped_drawer_done));
        mDone.setOnClickListener(v -> setEditing(false));
        mBar.setVisibility(GONE);
        addView(mBar);
        // Also needed when the screen is exactly 1080 wide and the unit never changes.
        onUnitChanged();
        // Asks for the picture of the wallpaper early.
        updateBackdrop();
    }

    /** The view that belongs behind this one and behind the list. */
    Backdrop getBackdrop() {
        return mBackdrop;
    }

    private TextView barButton(CharSequence text) {
        TextView button = new TextView(getContext());
        button.setText(text);
        button.setTextColor(mLight ? Color.WHITE : DARK_INK);
        button.setTypeface(Typeface.create(Typeface.DEFAULT, 600, false));
        button.setGravity(Gravity.CENTER);
        button.setIncludeFontPadding(false);
        button.setSingleLine();
        button.setEllipsize(TextUtils.TruncateAt.END);
        mBar.addView(button);
        return button;
    }

    /** One 1/1080 of the width in pixels. */
    private float u(float units) {
        return units * mUnit;
    }

    private int px(float units) {
        return Math.round(units * mUnit);
    }

    private static float clamp01(float v) {
        return v < 0 ? 0 : Math.min(v, 1);
    }

    private static float mix(float a, float b, float t) {
        return a + (b - a) * t;
    }

    /** 0 below {@code from}, 1 above {@code to}, with soft ends. */
    private static float smooth(float v, float from, float to) {
        float t = clamp01((v - from) / (to - from));
        return t * t * (3 - 2 * t);
    }

    // ------------------------------------------------------------------ size and place

    @Override
    public void setInsets(Rect insets) {
        mInsets.set(insets);
        requestLayout();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        int h = MeasureSpec.getSize(heightSpec);
        float unit = Math.max(1, Math.min(w, h)) / 1080f;
        if (unit != mUnit) {
            mUnit = unit;
            onUnitChanged();
        }
        mSide = (w / mUnit - FULL_W) / 2;
        setMeasuredDimension(w, h);
        int shape = Objects.hash(w, h, mInsets.top);
        if (shape != mShape) {
            mShape = shape;
            place(false);
        }
        measure(mScroll, w, h);
        measure(mTopStrip, w, px(190) + Math.max(0, mInsets.top - px(92)));
        measure(mBottomStrip, w, px(330));
        measure(mPill, px(628), px(150));
        measure(mDots, px(130), px(150));
        measure(mBar, px(FULL_W), px(112));
        for (Popup p : mPopups) p.measure(w, h);
    }

    private static void measure(View view, int w, int h) {
        view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = r - l;
        int h = b - t;
        mScroll.layout(0, 0, w, h);
        mTopStrip.layout(0, 0, w, mTopStrip.getMeasuredHeight());
        mBottomStrip.layout(0, h - mBottomStrip.getMeasuredHeight(), w, h);
        int pillX = (w - mPill.getMeasuredWidth()) / 2;
        int pillY = pillTop(h);
        mPill.layout(pillX, pillY, pillX + mPill.getMeasuredWidth(),
                pillY + mPill.getMeasuredHeight());
        int dotsX = pillX + mPill.getMeasuredWidth() - mDots.getMeasuredWidth();
        mDots.layout(dotsX, pillY, dotsX + mDots.getMeasuredWidth(),
                pillY + mDots.getMeasuredHeight());
        int barY = Math.max(px(124), mInsets.top + px(24));
        mBar.layout((w - mBar.getMeasuredWidth()) / 2, barY,
                (w + mBar.getMeasuredWidth()) / 2, barY + mBar.getMeasuredHeight());
        for (Popup p : mPopups) p.layout(w, h);
        if (changed) apply();
    }

    private int pillTop(int height) {
        return height - Math.max(px(176), mInsets.bottom + px(56)) - px(150);
    }

    private float top() {
        return Math.max(172, mInsets.top / mUnit + 78);
    }

    private void onUnitChanged() {
        LinearLayout.LayoutParams add = new LinearLayout.LayoutParams(px(112), px(112));
        add.setMarginEnd(px(26));
        mAdd.setLayoutParams(add);
        mAdd.setTextSize(0, u(64));
        mAdd.setBackground(pillDrawable(mInk, u(56)));
        mDone.setLayoutParams(new LinearLayout.LayoutParams(px(270), px(112)));
        mDone.setPadding(px(24), 0, px(24), 0);
        mDone.setTextSize(0, u(45));
        mDone.setBackground(pillDrawable(mInk, u(56)));
        for (Card c : mCards.values()) c.onUnitChanged();
    }

    private static GradientDrawable pillDrawable(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private static float heightOf(AxDrawerGroups.Group g) {
        return g.cols == HALF ? ROW_2 : ROW_1 + (g.rows - 1) * ROW_STEP;
    }

    /** Gives every card its place. Two half cards share a row. */
    private void place(boolean animate) {
        float y = top();
        float leftHeight = -1;
        for (AxDrawerGroups.Group g : mGroups) {
            Card c = mCards.get(g.id);
            if (c == null || g.removed) continue;
            float h = heightOf(g);
            if (g.cols == FULL) {
                if (leftHeight >= 0) y += leftHeight + LABEL;
                leftHeight = -1;
                c.moveTo(mSide, y, animate);
                y += h + LABEL;
            } else if (leftHeight < 0) {
                c.moveTo(mSide, y, animate);
                leftHeight = h;
            } else {
                c.moveTo(mSide + HALF_W + GAP, y, animate);
                y += Math.max(leftHeight, h) + LABEL;
                leftHeight = -1;
            }
        }
        if (leftHeight >= 0) y += leftHeight + LABEL;
        mContent.setContentHeight(y + 300);
        updateRanks();
        if (animate) kick();
    }

    private void updateRanks() {
        float scrolled = mScroll.getScrollY() / mUnit;
        for (Card c : mCards.values()) {
            int row = (int) ((c.mY.target - scrolled - top()) / 440);
            c.mRank = Math.max(0, Math.min(MAX_RANK, row));
        }
    }

    // ------------------------------------------------------------------ apps

    /** Sorts the apps again in the background. Waits while the drawer is open. */
    void refresh() {
        if (mOpen > 0 && !mCards.isEmpty()) {
            mRefreshLater = true;
            updateOpenIcons();
            return;
        }
        mRefreshLater = false;
        Context context = getContext();
        Map<String, AppInfo> apps = new LinkedHashMap<>();
        for (AppInfo app : mHost.getBoardApps()) {
            String key = PinnedAppsStore.encode(context, app);
            if (key != null) apps.put(key, app);
        }
        if (apps.isEmpty()) return;
        List<String> predicted = new ArrayList<>(mHost.getBoardPredictions());
        int build = ++mBuild;
        ORDERED_BG_EXECUTOR.execute(() -> {
            List<AxDrawerGroups.Group> groups = AxDrawerGroups.build(context, apps, predicted);
            MAIN_EXECUTOR.execute(() -> {
                if (build != mBuild) return;
                if (mOpen > 0 && !mCards.isEmpty()) {
                    mRefreshLater = true;
                    return;
                }
                bind(apps, groups);
            });
        });
    }

    /** An app that goes away or gets a new icon while the drawer is open. */
    private void updateOpenIcons() {
        Map<String, AppInfo> apps = new HashMap<>();
        for (AppInfo app : mHost.getBoardApps()) {
            String key = PinnedAppsStore.encode(getContext(), app);
            if (key != null) apps.put(key, app);
        }
        if (apps.isEmpty()) return;
        boolean gone = false;
        for (AxDrawerGroups.Group g : mGroups) {
            List<String> left = new ArrayList<>(g.keys);
            if (!left.removeIf(key -> !apps.containsKey(key))) continue;
            g.keys = left;
            gone = true;
        }
        mApps.clear();
        mApps.putAll(apps);
        for (Card c : mCards.values()) c.fill();
        if (gone) kick();
    }

    private void bind(Map<String, AppInfo> apps, List<AxDrawerGroups.Group> groups) {
        mApps.clear();
        mApps.putAll(apps);
        mGroups = groups;
        Set<String> ids = new HashSet<>();
        mToFill.clear();
        for (AxDrawerGroups.Group g : groups) {
            ids.add(g.id);
            Card c = mCards.get(g.id);
            if (c == null) {
                c = new Card(getContext());
                mCards.put(g.id, c);
                mContent.addView(c);
            }
            c.bind(g);
            if (!g.removed) mToFill.add(c);
        }
        for (String id : new ArrayList<>(mCards.keySet())) {
            if (!ids.contains(id)) mContent.removeView(mCards.remove(id));
        }
        place(false);
        apply();
        // The icons are made one card at a time while the launcher has nothing else to do.
        if (mOpen > 0) {
            fillNow();
        } else if (!mToFill.isEmpty()) {
            Looper.getMainLooper().getQueue().removeIdleHandler(mFillWhenIdle);
            Looper.getMainLooper().getQueue().addIdleHandler(mFillWhenIdle);
        }
    }

    private void fillNow() {
        for (Card c; (c = mToFill.poll()) != null; ) c.fill();
    }

    private void save() {
        AxDrawerGroups.save(getContext(), mGroups);
    }

    private BubbleTextView newIcon(ViewGroup parent) {
        BubbleTextView icon = (BubbleTextView) mInflater.inflate(R.layout.all_apps_icon, parent,
                false);
        icon.setTextColor(mInk);
        return icon;
    }

    // ------------------------------------------------------------------ open, close, back

    void setByHand(boolean byHand) {
        mByHand = byHand;
    }

    /** 0 is closed, 1 is open. Called for each step of the finger or the animation. */
    void setOpen(float open, float range) {
        open = clamp01(open);
        mRange = range;
        if (open == mOpen) return;
        if (mOpen == 0) onStartOpening();
        if (mOpen == 1) updateRanks();
        if (open == 0 || open == 1) {
            setWhole(false);
        } else if (mOpen == 1) {
            setWhole(true);
        }
        mUp = open > mOpen;
        mOpen = open;
        if (!mUp && open < .95f) {
            // The drawer goes away: what lies on top goes with it.
            if (mMenu != null) mMenu.close();
            if (mSheet != null) mSheet.close();
        }
        if (open == 0) {
            for (Card c : mCards.values()) c.mOpenness.jump(0);
            closeEverything();
            apply();
            if (mRefreshLater) refresh();
            return;
        }
        if (mWhole && !mPosted) {
            // Nothing else moves: the place of this frame is known, no need to wait for the next.
            apply();
        } else {
            kick();
        }
    }

    private void setWhole(boolean whole) {
        if (whole == mWhole) return;
        mWhole = whole;
        mScroll.setLayerType(whole ? LAYER_TYPE_HARDWARE : LAYER_TYPE_NONE, null);
        if (whole) return;
        mScroll.setAlpha(1);
        mScroll.setTranslationY(0);
    }

    private void onStartOpening() {
        updateBackdrop();
        fillNow();
        if (!AxAllAppsDisplayPrefs.INSTANCE.get(getContext())
                .shouldRememberPosition(getContext())) {
            mScroll.scrollTo(0, 0);
        }
        updateRanks();
        mShown.jump(mSearching ? 0 : 1);
    }

    /** Takes over the picture and the colour of the current wallpaper. */
    void updateBackdrop() {
        Bitmap backdrop = AxGlass.drawerBackdrop(getContext(), mLight);
        int tint = AxGlass.drawerTint(mLight);
        mBackdrop.setPicture(backdrop);
        mTopStrip.setBackdrop(backdrop);
        mBottomStrip.setBackdrop(backdrop);
        if (tint == mTint) return;
        mTint = tint;
        mPill.invalidate();
        for (Card c : mCards.values()) c.invalidate();
    }

    /** Everything back to how the drawer looks when it opens the next time. */
    void closeEverything() {
        setEditing(false);
        mEdit.jump(0);
        mShift.jump(0);
        for (Popup p : new ArrayList<>(mPopups)) p.remove();
        mMenu = null;
        mSheet = null;
        setSearching(false);
        mShown.jump(1);
        mScroll.setScaleX(1);
        mScroll.setScaleY(1);
    }

    /** The back gesture makes the cards a little smaller. */
    void setBackScale(float scale) {
        mScroll.setPivotX(getWidth() / 2f);
        mScroll.setPivotY(getHeight() / 2f);
        mScroll.setScaleX(scale);
        mScroll.setScaleY(scale);
    }

    boolean isSearching() {
        return mSearching;
    }

    void setSearching(boolean searching) {
        if (searching == mSearching) return;
        mSearching = searching;
        if (searching) {
            setEditing(false);
            if (mMenu != null) mMenu.close();
            if (mSheet != null) mSheet.close();
        }
        mShown.target = searching ? 0 : 1;
        mHost.onBoardSearchChanged();
        kick();
    }

    /** Whether a pull down at this moment may close the drawer. */
    boolean canPull() {
        return !mEditing && mMenu == null && mSheet == null && mScroll.getScrollY() <= 0;
    }

    boolean wantsBack() {
        return mSheet != null || mMenu != null || mEditing;
    }

    /** Closes what lies on top. False if there is nothing, then the drawer itself may close. */
    boolean back() {
        if (mSheet != null) {
            mSheet.close();
        } else if (mMenu != null) {
            mMenu.close();
        } else if (mEditing) {
            setEditing(false);
        } else {
            return false;
        }
        return true;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        // Nothing below the board may be touched through it.
        return !mSearching;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        return !mSearching && super.dispatchTouchEvent(event);
    }

    // ------------------------------------------------------------------ frames

    private void kick() {
        if (mPosted || !isAttachedToWindow()) return;
        mPosted = true;
        Choreographer.getInstance().postFrameCallback(mFrame);
    }

    private void onFrame(long now) {
        mPosted = false;
        float dt = mLastFrame == 0 ? 1 / 120f : Math.min((now - mLastFrame) / 1e9f, 1 / 30f);
        mLastFrame = now;
        if (step(dt)) {
            kick();
        } else {
            mLastFrame = 0;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        Choreographer.getInstance().removeFrameCallback(mFrame);
        mPosted = false;
        mLastFrame = 0;
    }

    private boolean step(float dt) {
        boolean moving = mEdit.step(dt);
        moving |= mShift.step(dt);
        moving |= mShown.step(dt);
        boolean opening = false;
        for (Card c : mCards.values()) {
            c.mOpenness.tune((mUp ? OPEN_STIFFNESS : CLOSE_STIFFNESS)[c.mRank], mUp ? .78f : 1f);
            c.mOpenness.target = mWhole ? 1 : mOpen;
            c.mOpening = c.mOpenness.step(dt);
            opening |= c.mOpening;
            moving |= c.step(dt);
        }
        for (Popup p : new ArrayList<>(mPopups)) moving |= p.step(dt);
        moving |= mContent.scrollWhileDragging(dt);
        if (mEditing || mEdit.value > 0) {
            mTime += dt;
            // The cards tremble as long as they can be moved.
            moving |= ValueAnimator.areAnimatorsEnabled();
        }
        apply();
        return moving || opening;
    }

    private void apply() {
        float scrolled = mScroll.getScrollY() / mUnit - mShift.value;
        float bottom = getHeight() / mUnit;
        float gone = 1 - mOpen;
        float shown = (mWhole ? 1 : smooth(mOpen, .16f, .5f)) * mShown.value;
        for (Card c : mCards.values()) c.apply(shown, scrolled, bottom);
        mContent.setTranslationY(u(mShift.value));
        float strips = smooth(mOpen, .5f, 1);
        float pill = smooth(mOpen, .35f, .85f);
        float pillDown = u(gone * 240);
        float backdrop = smooth(mOpen, 0, .7f);
        if (mWhole) {
            // As the normal drawer: with the finger one to one, alone a short way with a fade.
            strips = pill = 1 - (mByHand ? smooth(gone, .12f, .6f) : smooth(gone, 0, .5f));
            backdrop = 1 - (mByHand ? smooth(gone, .35f, .95f) : smooth(gone, .2f, .9f));
            pillDown = mRange * (mByHand ? gone : .22f * gone * (.4f + .6f * gone));
            mScroll.setAlpha(pill);
            mScroll.setTranslationY(pillDown);
        }
        mBackdrop.show(backdrop, 1 - clamp01(mShown.value));

        strips *= mShown.value;
        mTopStrip.show(strips);
        mBottomStrip.show(strips);
        pill *= mShown.value;
        pillDown += u((1 - mShown.value) * 60);
        mPill.setAlpha(pill);
        mPill.setTranslationY(pillDown);
        mPill.setVisibility(pill > 0 ? VISIBLE : INVISIBLE);
        float dots = pill * (1 - clamp01(mEdit.value));
        mDots.setAlpha(dots);
        mDots.setTranslationY(pillDown);
        mDots.setVisibility(dots > .01f ? VISIBLE : INVISIBLE);
        float edit = clamp01(mEdit.value) * shown;
        mBar.setVisibility(edit > .01f ? VISIBLE : GONE);
        mBar.setAlpha(edit);
        mBar.setTranslationY(-u(30) * (1 - mEdit.value));
    }

    // ------------------------------------------------------------------ edit, menu, sheets

    private void setEditing(boolean editing) {
        if (editing == mEditing) return;
        mEditing = editing;
        if (!editing) {
            mContent.cancelTouch();
            save();
        }
        mEdit.target = editing ? 1 : 0;
        mShift.target = editing ? EDIT_SHIFT : 0;
        kick();
    }

    private void openMenu() {
        if (mMenu != null || mEditing) return;
        LinearLayout list = new LinearLayout(getContext());
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, px(30), 0, px(30));
        list.addView(menuRow(R.string.grouped_drawer_edit, () -> setEditing(true)));
        list.addView(menuRow(R.string.grouped_drawer_hide, this::openHideSheet));
        mMenu = new Popup(list, 590, 330, mMenuShade) {
            @Override
            void place(int w, int h) {
                int right = mPill.getRight();
                int y = mPill.getTop() - px(38) - px(330);
                at(right - px(590), y, px(560), px(330));
            }

            @Override
            void onClosed() {
                mMenu = null;
            }
        };
        mMenu.open();
    }

    private TextView menuRow(int text, Runnable action) {
        TextView row = new TextView(getContext());
        row.setText(text);
        row.setTextColor(mInk);
        row.setTextSize(0, u(45));
        row.setTypeface(Typeface.create(Typeface.DEFAULT, 500, false));
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(px(64), 0, px(48), 0);
        row.setSingleLine();
        row.setEllipsize(TextUtils.TruncateAt.END);
        row.setLayoutParams(new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(135)));
        row.setOnClickListener(v -> {
            if (mMenu != null) mMenu.close();
            action.run();
        });
        return row;
    }

    private void openSheet(CharSequence title, RecyclerView list, int contentHeight,
            float fromX, float fromY, Runnable onClosed) {
        if (mSheet != null) return;
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        TextView head = new TextView(getContext());
        head.setText(title);
        head.setTextColor(mInk);
        head.setTextSize(0, u(50));
        head.setTypeface(Typeface.create(Typeface.DEFAULT, 600, false));
        head.setGravity(Gravity.CENTER);
        head.setPadding(px(60), px(16), px(60), 0);
        head.setSingleLine();
        head.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(head, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(140)));
        list.setOverScrollMode(OVER_SCROLL_NEVER);
        list.setClipToPadding(false);
        list.setPadding(px(20), 0, px(20), px(40));
        box.addView(list, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        // The round corners cut off what scrolls below them.
        box.setClipToOutline(true);
        mSheet = new Popup(box, FULL_W, 140, mSheetShade) {
            @Override
            void place(int w, int h) {
                int room = h - mInsets.top - mInsets.bottom - px(300);
                int height = Math.min(room, px(180) + contentHeight);
                int width = px(FULL_W);
                int x = (w - width) / 2;
                int y = mInsets.top + (h - mInsets.top - mInsets.bottom - height) / 2;
                at(x, y, fromX - x, fromY - y);
                this.height = height;
            }

            @Override
            void onClosed() {
                mSheet = null;
                if (onClosed != null) onClosed.run();
            }
        };
        mSheet.open();
    }

    /** The card itself grows to a panel with the names of its apps. */
    private void openGroup(Card card) {
        if (mSheet != null) return;
        List<String> keys = new ArrayList<>(card.mGroup.keys);
        keys.removeIf(key -> !mApps.containsKey(key));
        if (keys.isEmpty()) return;
        mSheet = new GroupPopup(card, keys);
        mSheet.open();
    }

    private void openHideSheet() {
        LauncherPrefs prefs = LauncherPrefs.get(getContext());
        Set<String> before = prefs.get(ALL_APPS_GROUPED_HIDDEN);
        Set<String> hidden = new LinkedHashSet<>(before);
        List<String> keys = new ArrayList<>(mApps.keySet());
        keys.sort((a, b) -> String.valueOf(mApps.get(a).title)
                .compareToIgnoreCase(String.valueOf(mApps.get(b).title)));
        RecyclerView grid = new RecyclerView(getContext());
        grid.setLayoutManager(new GridLayoutManager(getContext(), 4));
        grid.setAdapter(new IconAdapter(keys, hidden));
        openSheet(getContext().getText(R.string.grouped_drawer_hide), grid,
                px(250) * ((keys.size() + 3) / 4), getWidth() / 2f, mPill.getTop(), () -> {
                    if (hidden.equals(before)) return;
                    prefs.put(ALL_APPS_GROUPED_HIDDEN, hidden);
                    for (AxDrawerGroups.Group g : mGroups) {
                        List<String> left = new ArrayList<>(g.keys);
                        left.removeAll(hidden);
                        g.keys = left;
                    }
                    for (Card c : mCards.values()) c.fill();
                    // Apps that are shown again find their group when the drawer is closed.
                    mRefreshLater = true;
                    kick();
                });
    }

    private void openAddSheet() {
        List<AxDrawerGroups.Group> removed = new ArrayList<>();
        for (AxDrawerGroups.Group g : mGroups) if (g.removed) removed.add(g);
        RecyclerView list = new RecyclerView(getContext());
        list.setLayoutManager(new LinearLayoutManager(getContext()));
        list.setAdapter(new GroupAdapter(removed));
        openSheet(getContext().getText(removed.isEmpty() ? R.string.grouped_drawer_add_none
                        : R.string.grouped_drawer_add), list, px(140) * removed.size(),
                getWidth() * .7f, mBar.getBottom(), null);
    }

    private void setRemoved(AxDrawerGroups.Group g, boolean removed) {
        g.removed = removed;
        mGroups.remove(g);
        mGroups.add(g);
        Card c = mCards.get(g.id);
        if (c == null) return;
        if (!removed) {
            c.fill();
            place(false);
        }
        c.mPresence.target = removed ? 0 : 1;
        place(true);
        save();
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        Holder(View view) {
            super(view);
        }
    }

    /** Apps with their names. With a set of hidden apps a tap hides the app or shows it again. */
    private final class IconAdapter extends RecyclerView.Adapter<Holder> {
        private final List<String> mKeys;
        private final Set<String> mHidden;

        IconAdapter(List<String> keys, Set<String> hidden) {
            mKeys = keys;
            mHidden = hidden;
            mKeys.removeIf(key -> !mApps.containsKey(key));
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            BubbleTextView icon = newIcon(parent);
            icon.setLayoutParams(new RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT,
                    px(250)));
            return new Holder(icon);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            BubbleTextView icon = (BubbleTextView) holder.itemView;
            String key = mKeys.get(position);
            AppInfo app = mApps.get(key);
            if (app == null) return;
            icon.reset();
            icon.applyFromApplicationInfo(app);
            if (mHidden == null) {
                icon.setOnClickListener(ItemClickHandler.INSTANCE);
                icon.setOnLongClickListener(ItemLongClickListener.INSTANCE_ALL_APPS);
                return;
            }
            icon.setAlpha(mHidden.contains(key) ? .35f : 1);
            icon.setOnClickListener(v -> {
                if (!mHidden.remove(key)) mHidden.add(key);
                v.setAlpha(mHidden.contains(key) ? .35f : 1);
            });
        }

        @Override
        public int getItemCount() {
            return mKeys.size();
        }
    }

    private final class GroupAdapter extends RecyclerView.Adapter<Holder> {
        private final List<AxDrawerGroups.Group> mRemoved;

        GroupAdapter(List<AxDrawerGroups.Group> removed) {
            mRemoved = removed;
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            TextView row = menuRow(R.string.grouped_drawer_add, () -> { });
            row.setLayoutParams(new RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT,
                    px(140)));
            return new Holder(row);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            AxDrawerGroups.Group g = mRemoved.get(position);
            ((TextView) holder.itemView).setText(g.title);
            holder.itemView.setOnClickListener(v -> {
                if (mSheet != null) mSheet.close();
                setRemoved(g, false);
            });
        }

        @Override
        public int getItemCount() {
            return mRemoved.size();
        }
    }

    /** A box that grows out of the place that was touched, above a darker board. */
    private abstract class Popup {
        final View mShade;
        final View mBox;
        final Spring mGrow = new Spring(0, 420, .8f, .0008f);
        int mBoxX;
        int mBoxY;
        private float mPivotX;
        private float mPivotY;
        final int width;
        int height;
        boolean mClosing;
        private boolean mPlaced;

        Popup(View box, float w, float h, int shade) {
            width = px(w);
            height = px(h);
            mBox = box;
            GradientDrawable back = pillDrawable((mTint & 0xFFFFFF) | panelAlpha() << 24,
                    u(RADIUS));
            back.setStroke(Math.max(1, px(3)), 0x2EFFFFFF);
            box.setBackground(back);
            box.setClickable(true);
            mShade = new View(getContext());
            mShade.setBackgroundColor(shade);
            mShade.setOnClickListener(v -> close());
            mShade.setContentDescription(getContext().getText(R.string.grouped_drawer_done));
        }

        /** Calls {@link #at} with the place of the box and the point it grows from. */
        abstract void place(int boardWidth, int boardHeight);

        abstract void onClosed();

        void at(int x, int y, float pivotX, float pivotY) {
            mBoxX = x;
            mBoxY = y;
            mPivotX = pivotX;
            mPivotY = pivotY;
        }

        void open() {
            mPopups.add(this);
            mShade.setAlpha(0);
            addView(mShade);
            addView(mBox);
            onMoving(true);
            mGrow.target = 1;
            kick();
        }

        void close() {
            if (mClosing) return;
            mClosing = true;
            // What lies below can be touched again at once.
            mShade.setClickable(false);
            onMoving(true);
            tuneClose();
            mGrow.target = 0;
            kick();
        }

        void tuneClose() {
            mGrow.tune(520, 1);
        }

        void remove() {
            if (!mPopups.remove(this)) return;
            removeView(mShade);
            removeView(mBox);
            onClosed();
        }

        void measure(int w, int h) {
            place(w, h);
            AxDrawerBoard.measure(mShade, w, h);
            AxDrawerBoard.measure(mBox, width, height);
        }

        void layout(int w, int h) {
            mShade.layout(0, 0, w, h);
            mBox.layout(mBoxX, mBoxY, mBoxX + width, mBoxY + height);
            mBox.setPivotX(mPivotX);
            mBox.setPivotY(mPivotY);
            mPlaced = true;
            show(mGrow.value, popupAlpha());
        }

        /** Fades with the drawer when that goes away first. */
        private float popupAlpha() {
            return smooth(mOpen, .3f, .9f);
        }

        /** One step of the way between the touched place and the whole box. */
        void show(float grow, float alpha) {
            float scale = mix(.6f, 1, grow);
            mBox.setScaleX(scale);
            mBox.setScaleY(scale);
            mBox.setAlpha(clamp01(grow * 1.4f) * alpha);
            mShade.setAlpha(clamp01(grow) * alpha);
        }

        void onMoving(boolean moving) {
            mBox.setLayerType(moving ? LAYER_TYPE_HARDWARE : LAYER_TYPE_NONE, null);
        }

        boolean step(float dt) {
            // The first frame makes the icons and takes longer, the movement starts after it.
            if (!mPlaced) return true;
            boolean moving = mGrow.step(dt);
            if (moving || mOpen < 1) show(mGrow.value, popupAlpha());
            if (moving) {
                if (mGrow.value == mGrow.target && !mClosing) onMoving(false);
                return true;
            }
            if (mClosing) remove();
            return false;
        }
    }

    /**
     * A card that becomes a panel. Background, rim and icons start exactly where the card has them
     * and go back there, so one thing changes its size and nothing appears or is cut off.
     */
    private final class GroupPopup extends Popup {
        private final Card mCard;
        private final GroupBox mGroupBox;
        private int mScrollFrom = -1;

        GroupPopup(Card card, List<String> keys) {
            this(card, keys, new GroupBox(getContext(), card), Math.min(4, keys.size()));
        }

        private GroupPopup(Card card, List<String> keys, GroupBox box, int columns) {
            super(box, columns == 4 ? FULL_W : 260 + 190 * columns,
                    210 + 250 * ((keys.size() + columns - 1) / columns), mSheetShade);
            mCard = card;
            mGroupBox = box;
            mGrow.tune(300, .84f);
            box.setBackground(null);
            box.mGrid.setLayoutManager(new GridLayoutManager(getContext(), columns));
            box.mGrid.setAdapter(new IconAdapter(keys, null));
        }

        @Override
        void place(int w, int h) {
            int room = h - mInsets.top - mInsets.bottom - px(300);
            int rows = (mGroupBox.mGrid.getAdapter().getItemCount()
                    + columns() - 1) / columns();
            height = Math.min(room, px(210) + px(250) * rows);
            at((w - width) / 2, mInsets.top + (h - mInsets.top - mInsets.bottom - height) / 2,
                    0, 0);
        }

        private int columns() {
            return ((GridLayoutManager) mGroupBox.mGrid.getLayoutManager()).getSpanCount();
        }

        @Override
        void tuneClose() {
            mGrow.tune(330, .96f);
            mScrollFrom = mGroupBox.mGrid.computeVerticalScrollOffset();
            mGroupBox.mGrid.stopScroll();
        }

        @Override
        void onMoving(boolean moving) {
            mGroupBox.setMoving(moving, mClosing);
        }

        @Override
        void show(float grow, float alpha) {
            grow = Math.max(0, grow);
            if (mScrollFrom > 0) {
                // A scrolled list goes back to its start on the way.
                int want = Math.round(mScrollFrom * clamp01(grow));
                mGroupBox.mGrid.scrollBy(0,
                        want - mGroupBox.mGrid.computeVerticalScrollOffset());
            }
            mGroupBox.show(grow, u(mCard.mX.value) - mBoxX,
                    u(mCard.mY.value) - mScroll.getScrollY() - mBoxY);
            mGroupBox.setAlpha(alpha);
            mShade.setAlpha(clamp01(grow) * alpha);
            mCard.setLent(1 - smooth(grow, 0, .45f));
        }

        @Override
        void onClosed() {
            mCard.setLent(-1);
            mSheet = null;
        }
    }

    /** What is inside a {@link GroupPopup}: a title and a grid in a rectangle of any size. */
    private final class GroupBox extends LinearLayout {
        final RecyclerView mGrid;
        private final Card mCard;
        private final TextView mTitle;
        private final RectF mFrame = new RectF();
        private final RectF mLine = new RectF();
        private final Rect mClip = new Rect();
        private final Rect mIcon = new Rect();
        private final Matrix mMatrix = new Matrix();
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mCardRim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float mGrown;
        private boolean mLocked;

        GroupBox(Context context, Card card) {
            super(context);
            mCard = card;
            setOrientation(VERTICAL);
            setWillNotDraw(false);
            mCardRim.setStyle(Paint.Style.STROKE);
            mTitle = new TextView(context);
            mTitle.setText(card.mGroup.title);
            mTitle.setTextColor(mInk);
            mTitle.setTextSize(0, u(50));
            mTitle.setTypeface(Typeface.create(Typeface.DEFAULT, 600, false));
            mTitle.setGravity(Gravity.CENTER);
            mTitle.setPadding(px(60), px(16), px(60), 0);
            mTitle.setSingleLine();
            mTitle.setEllipsize(TextUtils.TruncateAt.END);
            mTitle.setAlpha(0);
            addView(mTitle, new LayoutParams(LayoutParams.MATCH_PARENT, px(150)));
            mGrid = new RecyclerView(context);
            mGrid.setOverScrollMode(OVER_SCROLL_NEVER);
            mGrid.setClipToPadding(false);
            mGrid.setPadding(px(20), 0, px(20), px(40));
            mGrid.setItemAnimator(null);
            // No icon may come back from the cache with the place it had while the panel moved.
            mGrid.setItemViewCacheSize(0);
            addView(mGrid, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
            setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(Math.round(mFrame.left), Math.round(mFrame.top),
                            Math.round(mFrame.right), Math.round(mFrame.bottom), u(RADIUS));
                }
            });
            setClipToOutline(true);
        }

        /** While it moves, the icons may be outside of the place the finished panel has. */
        void setMoving(boolean moving, boolean locked) {
            mLocked = locked;
            setClipChildren(!moving);
            mGrid.setClipChildren(!moving);
            if (!moving) mGrid.setClipBounds(null);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent event) {
            return !mLocked && super.dispatchTouchEvent(event);
        }

        /** 0 is the card with its corner at {@code x}, {@code y}, 1 is the whole panel. */
        void show(float grow, float x, float y) {
            mGrown = grow;
            float cardW = u(mCard.mW.value);
            float cardH = u(mCard.mH.value);
            mFrame.set(mix(x, 0, grow), mix(y, 0, grow), mix(x + cardW, getWidth(), grow),
                    mix(y + cardH, getHeight(), grow));
            invalidateOutline();
            invalidate();

            mTitle.setTranslationX(mFrame.centerX() - getWidth() / 2f);
            mTitle.setTranslationY(mFrame.top);
            mTitle.setAlpha(smooth(grow, .4f, .9f));

            float top = mGrid.getTop();
            if (grow < 1) {
                mClip.set((int) Math.floor(mFrame.left), (int) Math.floor(mix(y, top, grow) - top),
                        (int) Math.ceil(mFrame.right), (int) Math.ceil(mFrame.bottom - top));
                mGrid.setClipBounds(mClip);
            } else {
                mGrid.setClipBounds(null);
            }
            float names = smooth(grow, .35f, .9f);
            for (int i = 0; i < mGrid.getChildCount(); i++) {
                BubbleTextView icon = (BubbleTextView) mGrid.getChildAt(i);
                int index = mGrid.getChildAdapterPosition(icon);
                if (index < 0) continue;
                mCard.slot(index);
                icon.getIconBounds(mIcon);
                float endX = icon.getLeft() + mIcon.exactCenterX();
                float endY = icon.getTop() + mIcon.exactCenterY();
                float scale = mix(u(mCard.mSlot[2]) / Math.max(1, icon.getIconSize()), 1, grow);
                icon.setPivotX(mIcon.exactCenterX());
                icon.setPivotY(mIcon.exactCenterY());
                icon.setScaleX(scale);
                icon.setScaleY(scale);
                icon.setTranslationX((x + u(mCard.mSlot[0]) - endX) * (1 - grow));
                icon.setTranslationY((y + u(mCard.mSlot[1]) - top - endY) * (1 - grow));
                icon.setAlpha(mCard.mSlot[3] == 1 ? 1 : smooth(grow, .2f, .8f));
                if (BubbleTextView.TEXT_ALPHA_PROPERTY.get(icon) != names) {
                    BubbleTextView.TEXT_ALPHA_PROPERTY.set(icon, names);
                }
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float r = u(RADIUS);
            float solid = clamp01(mGrown);
            int alpha = Math.round(mix(Color.alpha(mTint), panelAlpha(), solid));
            mPaint.setStyle(Paint.Style.FILL);
            mPaint.setColor((mTint & 0xFFFFFF) | alpha << 24);
            canvas.drawRoundRect(mFrame, r, r, mPaint);
            float line = u(1.5f);
            mLine.set(mFrame);
            mLine.inset(line, line);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeWidth(u(3));
            mPaint.setColor(Math.round(0x2E * solid) << 24 | 0xFFFFFF);
            canvas.drawRoundRect(mLine, r - line, r - line, mPaint);
            if (solid < 1) {
                // The rim of the card, stretched to the size of this moment.
                float w = mFrame.width();
                float h = mFrame.height();
                Shader rim = rimShader(w, h);
                mMatrix.setTranslate(mFrame.left, mFrame.top);
                rim.setLocalMatrix(mMatrix);
                mCardRim.setShader(rim);
                mCardRim.setStrokeWidth(u(3));
                mCardRim.setAlpha(Math.round(255 * (1 - solid)));
                canvas.drawRoundRect(mLine, r - line, r - line, mCardRim);
            }
        }
    }

    /** How solid a panel is. What lies below shows more through a light panel than a dark one. */
    private int panelAlpha() {
        return mLight ? 0xFF : 0xF2;
    }

    /** Light on the edge of a card, brighter at two corners. */
    private Shader rimShader(float w, float h) {
        return new LinearGradient(0, 0, w * .35f, h, mLight
                ? new int[] {0xF2FFFFFF, 0x48FFFFFF, 0x30FFFFFF, 0x91FFFFFF}
                : new int[] {0x57FFFFFF, 0x0DFFFFFF, 0x08FFFFFF, 0x33FFFFFF},
                new float[] {0, .35f, .7f, 1}, Shader.TileMode.CLAMP);
    }

    // ------------------------------------------------------------------ one app, one card

    private static final class AppIcon {
        final BubbleTextView view;
        final Spring x;
        final Spring y;
        final Spring size;
        final Spring alpha;
        String key;
        AppInfo app;
        // The model puts a new icon into the same AppInfo, e.g. when the icon pack changes.
        BitmapInfo bitmap;
        float centerX;
        float centerY;

        AppIcon(BubbleTextView view, int index) {
            this.view = view;
            // Later icons are a little slower, so that they do not all arrive at once.
            float stiffness = Math.max(240, 430 - 26 * index);
            x = new Spring(0, stiffness, .76f, .1f);
            y = new Spring(0, stiffness, .76f, .1f);
            size = new Spring(0, stiffness, .76f, .1f);
            alpha = new Spring(0, stiffness, 1, .004f);
        }
    }

    private final class Card extends ViewGroup {
        final Spring mX = new Spring(0, 260, .82f, .1f);
        final Spring mY = new Spring(0, 260, .82f, .1f);
        final Spring mW = new Spring(FULL_W, 380, .74f, .1f);
        final Spring mH = new Spring(ROW_1, 380, .74f, .1f);
        final Spring mOpenness = new Spring(0, 400, .8f, .0008f);
        final Spring mPresence = new Spring(1, 380, .9f, .003f);
        final Spring mLift = new Spring(0, 420, .7f, .003f);
        int mRank;
        /** Still on its way while the drawer opens. */
        boolean mOpening;
        AxDrawerGroups.Group mGroup;

        private final List<AppIcon> mIcons = new ArrayList<>();
        private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mRim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mEdge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mHandle = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint mText = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mRect = new RectF();
        private final float[] mSlot = new float[4];
        private final Rect mBounds = new Rect();
        private CharSequence mName = "";
        private float mNameWidth = -1;
        private float mRimW = -1;
        private float mRimH = -1;
        private float mDrawnEdit;
        /** The icons are in two rows of two, whatever the width is at this moment. */
        private boolean mSquare;
        private boolean mSizing;
        private boolean mIconsMoving;
        /** At least 0 while a panel shows this card: then only the name is drawn, this strong. */
        private float mLent = -1;

        Card(Context context) {
            super(context);
            setWillNotDraw(false);
            setClipChildren(false);
            mRim.setStyle(Paint.Style.STROKE);
            mEdge.setStyle(Paint.Style.STROKE);
            mEdge.setColor(mEdgeColor);
            mText.setColor(mInk);
            mText.setTextAlign(Paint.Align.CENTER);
            mText.setTypeface(Typeface.create(Typeface.DEFAULT, 500, false));
            mHandle.setStrokeCap(Paint.Cap.ROUND);
            onUnitChanged();
            setOnClickListener(v -> onTap());
            setOnLongClickListener(v -> {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                setEditing(true);
                return true;
            });
        }

        void onUnitChanged() {
            mText.setTextSize(u(33));
            if (!mLight) mText.setShadowLayer(u(5), 0, u(1), 0x66000000);
            mRim.setStrokeWidth(u(3));
            mEdge.setStrokeWidth(u(3));
            mNameWidth = mRimW = -1;
            requestLayout();
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            mHost.getBoardStore().registerIconContainer(this);
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            mHost.getBoardStore().unregisterIconContainer(this);
        }

        void bind(AxDrawerGroups.Group group) {
            mGroup = group;
            setContentDescription(group.title);
            mNameWidth = -1;
            mSquare = group.cols == HALF;
            mW.jump(mSquare ? HALF_W : FULL_W);
            mH.jump(heightOf(group));
            mPresence.jump(group.removed ? 0 : 1);
            mLift.jump(0);
            requestLayout();
            invalidate();
        }

        // ---- icons

        private int capacity() {
            return mSquare ? 4 : 4 * mGroup.rows;
        }

        /** Icons with a place of their own. The rest shares the last place. */
        private int large() {
            int n = mGroup.keys.size();
            return n > capacity() ? capacity() - 1 : n;
        }

        /** Makes the icons this size needs. Icons that are there already stay. */
        void fill() {
            int n = mGroup.keys.size();
            int want = Math.min(n, large() + (n > capacity() ? 4 : 0));
            for (int i = 0; i < want; i++) {
                String key = mGroup.keys.get(i);
                AppInfo app = mApps.get(key);
                if (i >= mIcons.size()) {
                    AppIcon icon = new AppIcon(newIcon(this), i);
                    icon.view.setTextVisibility(false);
                    icon.view.setCenterVertically(false);
                    mIcons.add(icon);
                    addView(icon.view);
                    slot(i);
                    icon.x.jump(mSlot[0]);
                    icon.y.jump(mSlot[1]);
                    icon.size.jump(mSlot[2] * (mSizing ? .6f : 1));
                    icon.alpha.jump(mSizing ? 0 : mSlot[3]);
                }
                AppIcon icon = mIcons.get(i);
                if (app != null && (icon.app != app || icon.bitmap != app.bitmap
                        || !key.equals(icon.key))) {
                    icon.key = key;
                    icon.app = app;
                    icon.bitmap = app.bitmap;
                    icon.view.applyFromApplicationInfo(app);
                }
            }
            boolean touchable = !mSquare || n > 0;
            for (int i = 0; i < mIcons.size(); i++) {
                BubbleTextView view = mIcons.get(i).view;
                boolean own = touchable && i < Math.min(large(), n);
                view.setOnClickListener(own ? ItemClickHandler.INSTANCE : null);
                view.setOnLongClickListener(own ? ItemLongClickListener.INSTANCE_ALL_APPS : null);
                view.setClickable(own);
                view.setLongClickable(own);
                view.setImportantForAccessibility(own ? IMPORTANT_FOR_ACCESSIBILITY_AUTO
                        : IMPORTANT_FOR_ACCESSIBILITY_NO);
            }
            if (!mSizing && mOpen == 0) {
                for (int i = 0; i < mIcons.size(); i++) {
                    slot(i);
                    AppIcon icon = mIcons.get(i);
                    icon.x.jump(mSlot[0]);
                    icon.y.jump(mSlot[1]);
                    icon.size.jump(mSlot[2]);
                    icon.alpha.jump(mSlot[3]);
                }
            }
            mIconsMoving = true;
            kickIfOpen();
        }

        private void kickIfOpen() {
            if (mOpen > 0) kick();
        }

        private void cell(int i) {
            float w = mW.value;
            float h = mH.value;
            if (mSquare) {
                mSlot[0] = w / 2 + (i % 2 == 0 ? -98 : 98);
                mSlot[1] = h / 2 + (i < 2 ? -97 : 97);
            } else {
                mSlot[0] = w * (.5f + (i % 4 - 1.5f) * .232f);
                mSlot[1] = mGroup.rows == 1 ? h / 2 : 112 + 212 * (i / 4)
                        * ((h - 224) / (212 * (mGroup.rows - 1)));
            }
            if (getLayoutDirection() == LAYOUT_DIRECTION_RTL) mSlot[0] = w - mSlot[0];
        }

        /** Centre, size and alpha of icon {@code i} go to {@link #mSlot}. */
        private void slot(int i) {
            int large = large();
            int n = mGroup.keys.size();
            if (i < large) {
                cell(i);
                mSlot[2] = mSquare ? 160 : 164;
                mSlot[3] = 1;
                return;
            }
            cell(capacity() - 1);
            int j = i - large;
            if (i < n && n > capacity() && j < 4) {
                mSlot[0] += j % 2 == 0 ? -44 : 44;
                mSlot[1] += j < 2 ? -44 : 44;
                mSlot[2] = 72;
                mSlot[3] = 1;
            } else {
                mSlot[2] = 60;
                mSlot[3] = 0;
            }
        }

        // ---- size

        void moveTo(float x, float y, boolean animate) {
            if (this == mContent.mTouched && mContent.mMode == DRAG) {
                mContent.mHomeX = x;
                mContent.mHomeY = y;
                return;
            }
            if (animate) {
                mX.target = x;
                mY.target = y;
            } else {
                mX.jump(x);
                mY.jump(y);
            }
        }

        /** The corner follows the finger; the icons change their order on the way. */
        void resizeTo(float w, float h) {
            mSizing = true;
            w = Math.max(HALF_W - 24, Math.min(FULL_W + 16, w));
            float narrow = clamp01((FULL_W - w) / (FULL_W - HALF_W));
            h = Math.max(ROW_1 - 16, Math.min(heightFor(AxDrawerGroups.MAX_ROWS) + 16, h));
            // A narrow card always has two rows: it must be high enough in time.
            h = mix(h, ROW_2, (float) Math.sqrt(narrow));
            mW.tune(1500, 1);
            mH.tune(1500, 1);
            mW.target = w;
            mH.target = h;

            boolean square = w < 815;
            int cols = w > (FULL_W + HALF_W) / 2 ? FULL : HALF;
            int rows = square ? 2 : Math.max(1, Math.min(AxDrawerGroups.MAX_ROWS,
                    Math.round((h - ROW_1) / ROW_STEP) + 1));
            if (square != mSquare || cols != mGroup.cols || rows != mGroup.rows) {
                mSquare = square;
                mGroup.cols = cols;
                mGroup.rows = rows;
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                fill();
                AxDrawerBoard.this.place(true);
            }
            kick();
        }

        private float heightFor(int rows) {
            return ROW_1 + (rows - 1) * ROW_STEP;
        }

        void endResize() {
            mW.tune(380, .74f);
            mH.tune(380, .74f);
            mSquare = mGroup.cols == HALF;
            if (mSquare) mGroup.rows = 2;
            mW.target = mSquare ? HALF_W : FULL_W;
            mH.target = heightOf(mGroup);
            fill();
            AxDrawerBoard.this.place(true);
        }

        // ---- frames

        boolean step(float dt) {
            boolean moving = mX.step(dt);
            moving |= mY.step(dt);
            moving |= mPresence.step(dt);
            moving |= mLift.step(dt);
            boolean sizing = mW.step(dt);
            sizing |= mH.step(dt);
            if (sizing) {
                // Only the edges move. The parent lays the card out again when it has settled.
                setRight(px(mW.value + 2 * MARGIN));
                setBottom(px(mH.value + LABEL + MARGIN));
                invalidate();
            } else if (mSizing && mContent.mMode != RESIZE) {
                mSizing = false;
                requestLayout();
                invalidate();
            }
            if (sizing || mSizing || mIconsMoving) {
                boolean icons = false;
                for (int i = 0; i < mIcons.size(); i++) {
                    AppIcon icon = mIcons.get(i);
                    slot(i);
                    icon.x.target = mSlot[0];
                    icon.y.target = mSlot[1];
                    icon.size.target = mSlot[2];
                    icon.alpha.target = mSlot[3];
                    icons |= icon.x.step(dt);
                    icons |= icon.y.step(dt);
                    icons |= icon.size.step(dt);
                    icons |= icon.alpha.step(dt);
                    applyIcon(icon);
                }
                mIconsMoving = icons;
                moving |= icons;
            }
            return moving | sizing;
        }

        private void applyIcon(AppIcon icon) {
            float scale = icon.size.value * mUnit / Math.max(1, icon.view.getIconSize());
            icon.view.setPivotX(icon.centerX);
            icon.view.setPivotY(icon.centerY);
            icon.view.setScaleX(scale);
            icon.view.setScaleY(scale);
            icon.view.setTranslationX(u(icon.x.value + MARGIN) - icon.centerX);
            icon.view.setTranslationY(u(icon.y.value + MARGIN) - icon.centerY);
            icon.view.setAlpha(clamp01(icon.alpha.value));
        }

        void apply(float shown, float scrolled, float bottom) {
            float open = mOpenness.value;
            float y = mY.value + (1 - open) * (300 + 105 * mRank);
            float alpha = smooth(open, .05f, .5f) * shown * clamp01(mPresence.value);
            boolean onScreen = y - scrolled < bottom + 60
                    && y - scrolled + mH.value + LABEL > -60;
            // A card that ends below the screen has no need to be drawn on the way.
            boolean ends = mY.value - scrolled < bottom + 60;
            if (alpha < .004f || (!ends && open < 1)) {
                setVisibility(INVISIBLE);
                setLayer(false);
                return;
            }
            setVisibility(VISIBLE);
            // While all cards move as one, the layer of the whole list is enough.
            boolean moves = mOpening || (!mWhole && mOpen < 1) || mEdit.value > 0
                    || mShown.value < 1 || mPresence.value != 1 || mLift.value != 0;
            setLayer(onScreen && !mSizing && !mIconsMoving && moves);
            setAlpha(alpha);
            float edit = clamp01(mEdit.value);
            float scale = (mix(.84f, 1, clamp01(open)) + Math.max(0, open - 1) * .35f)
                    * (1 - .015f * edit) * mix(.8f, 1, clamp01(mPresence.value))
                    * (1 + .05f * mLift.value);
            setPivotX(u(mW.value / 2 + MARGIN));
            setPivotY(u(mH.value / 2 + MARGIN));
            setScaleX(scale);
            setScaleY(scale);
            setTranslationX(u(mX.value - MARGIN));
            setTranslationY(u(y - MARGIN));
            setTranslationZ(mLift.value > .01f ? 1 : 0);
            setRotation(edit == 0 ? 0
                    : (float) Math.sin(mTime * 9 + (mGroup.id.hashCode() & 7)) * .2f * edit);
            if (edit != mDrawnEdit) {
                mDrawnEdit = edit;
                invalidate();
            }
        }

        private void setLayer(boolean on) {
            int type = on ? LAYER_TYPE_HARDWARE : LAYER_TYPE_NONE;
            if (getLayerType() != type) setLayerType(type, null);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            for (AppIcon icon : mIcons) {
                int size = Math.round(icon.view.getIconSize() * 1.24f);
                AxDrawerBoard.measure(icon.view, size, size);
            }
            setMeasuredDimension(px(mW.value + 2 * MARGIN), px(mH.value + LABEL + MARGIN));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            for (AppIcon icon : mIcons) {
                BubbleTextView view = icon.view;
                view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
                view.getIconBounds(mBounds);
                icon.centerX = mBounds.exactCenterX();
                icon.centerY = mBounds.exactCenterY();
                applyIcon(icon);
            }
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            float w = u(mW.value);
            float h = u(mH.value);
            float r = u(RADIUS);
            canvas.save();
            canvas.translate(u(MARGIN), u(MARGIN));
            mRect.set(0, 0, w, h);
            mFill.setColor(mTint);
            if (mLent < 0) canvas.drawRoundRect(mRect, r, r, mFill);
            if (w != mRimW || h != mRimH) {
                mRimW = w;
                mRimH = h;
                mRim.setShader(rimShader(w, h));
            }
            float line = u(1.5f);
            mRect.inset(line, line);
            if (mLent < 0) {
                canvas.drawRoundRect(mRect, r - line, r - line, mRim);
                if (mEdgeColor != 0) {
                    mRect.inset(-2 * line, -2 * line);
                    canvas.drawRoundRect(mRect, r + line, r + line, mEdge);
                }
            }
            if (mNameWidth != w) {
                mNameWidth = w;
                mName = TextUtils.ellipsize(mGroup.title, mText, w - u(44),
                        TextUtils.TruncateAt.END);
            }
            float baseline = h + u(42) - (mText.ascent() + mText.descent()) / 2;
            mText.setAlpha(mLent < 0 ? 255 : Math.round(255 * mLent));
            canvas.drawText(mName, 0, mName.length(), w / 2, baseline, mText);
            canvas.restore();
            if (mLent >= 0) return;

            if (mSizing) {
                // The card can be smaller than its icons need for a few frames.
                canvas.save();
                canvas.clipRect(u(MARGIN), u(MARGIN), u(MARGIN) + w, u(MARGIN) + h);
                super.dispatchDraw(canvas);
                canvas.restore();
            } else {
                super.dispatchDraw(canvas);
            }
            if (mDrawnEdit > .01f) drawHandles(canvas, w, h);
        }

        private void drawHandles(Canvas canvas, float w, float h) {
            canvas.save();
            canvas.translate(u(MARGIN), u(MARGIN));
            mHandle.setStyle(Paint.Style.FILL);
            mHandle.setColor(mInk);
            canvas.drawCircle(u(18), u(18), u(37) * mDrawnEdit, mHandle);
            mHandle.setColor(mLight ? Color.WHITE : DARK_INK);
            canvas.drawRect(u(3), u(15), u(33), u(21), mHandle);
            mHandle.setStyle(Paint.Style.STROKE);
            mHandle.setStrokeWidth(u(19));
            mHandle.setColor(mInk);
            mHandle.setAlpha(Math.round(255 * mDrawnEdit));
            float arc = u(76);
            mRect.set(w - u(66) - arc, h - u(66) - arc, w - u(66) + arc, h - u(66) + arc);
            canvas.drawArc(mRect, 17, 56, false, mHandle);
            mHandle.setAlpha(255);
            canvas.restore();
        }

        // ---- touch

        /** A panel takes the place of this card. Negative: the card is itself again. */
        void setLent(float name) {
            if (name == mLent) return;
            mLent = name;
            invalidate();
        }

        /** Taps on an icon do not come here, so this also opens groups that show all apps. */
        private void onTap() {
            openGroup(this);
        }
    }

    // ------------------------------------------------------------------ the scrolling part

    private final class Scroller extends ScrollView {
        Scroller(Context context) {
            super(context);
            setVerticalScrollBarEnabled(false);
            setOverScrollMode(OVER_SCROLL_NEVER);
            setClipChildren(false);
            setFillViewport(true);
        }
    }

    /** Holds the cards. While editing it takes all touches itself. */
    private final class Content extends ViewGroup {
        private final int mSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        private final Runnable mLiftCard = this::startDrag;
        private float mContentHeight;
        private Card mTouched;
        private int mMode = NONE;
        private float mStartX;
        private float mStartY;
        private float mStartW;
        private float mStartH;
        private float mScreenY;
        private float mHomeX;
        private float mHomeY;
        private long mLastSwap;

        Content(Context context) {
            super(context);
            setClipChildren(false);
        }

        void setContentHeight(float height) {
            if (height == mContentHeight) return;
            mContentHeight = height;
            requestLayout();
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            for (int i = 0; i < getChildCount(); i++) getChildAt(i).measure(0, 0);
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), px(mContentHeight));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            for (int i = 0; i < getChildCount(); i++) {
                View card = getChildAt(i);
                card.layout(0, 0, card.getMeasuredWidth(), card.getMeasuredHeight());
            }
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent event) {
            return mEditing;
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (!mEditing) return false;
            float x = event.getX() / mUnit;
            float y = event.getY() / mUnit;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    onDown(x, y);
                    break;
                case MotionEvent.ACTION_MOVE:
                    mScreenY = event.getY() + getTranslationY() - mScroll.getScrollY();
                    onMove(x, y);
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    cancelTouch();
                    break;
                default:
                    break;
            }
            return true;
        }

        private void onDown(float x, float y) {
            cancelTouch();
            for (AxDrawerGroups.Group g : mGroups) {
                Card c = mCards.get(g.id);
                if (c == null || g.removed) continue;
                float cx = x - c.mX.value;
                float cy = y - c.mY.value;
                if (cx < -40 || cy < -40 || cx > c.mW.value + 30 || cy > c.mH.value + 30) continue;
                if (cx < 84 && cy < 84) {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    setRemoved(g, true);
                    return;
                }
                mTouched = c;
                mStartX = x;
                mStartY = y;
                mStartW = c.mW.value;
                mStartH = c.mH.value;
                if (cx > c.mW.value - 120 && cy > c.mH.value - 120) {
                    mMode = RESIZE;
                    mScroll.requestDisallowInterceptTouchEvent(true);
                } else {
                    mMode = WAIT;
                    postDelayed(mLiftCard, LIFT_DELAY_MS);
                }
                return;
            }
        }

        private void startDrag() {
            if (mMode != WAIT || mTouched == null) return;
            mMode = DRAG;
            mScroll.requestDisallowInterceptTouchEvent(true);
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            mHomeX = mTouched.mX.target;
            mHomeY = mTouched.mY.target;
            mStartX -= mTouched.mX.value;
            mStartY -= mTouched.mY.value;
            mTouched.mLift.target = 1;
            kick();
        }

        private void onMove(float x, float y) {
            if (mMode == WAIT) {
                if (Math.hypot(x - mStartX, y - mStartY) * mUnit > mSlop) cancelTouch();
            } else if (mMode == RESIZE) {
                mTouched.resizeTo(mStartW + x - mStartX, mStartH + y - mStartY);
            } else if (mMode == DRAG) {
                mTouched.mX.jump(x - mStartX);
                mTouched.mY.jump(y - mStartY);
                swapIfOverCard();
                kick();
            }
        }

        private void swapIfOverCard() {
            long now = System.currentTimeMillis();
            if (now - mLastSwap < SWAP_PAUSE_MS) return;
            float x = mTouched.mX.value + mTouched.mW.value / 2;
            float y = mTouched.mY.value + mTouched.mH.value / 2;
            for (AxDrawerGroups.Group g : mGroups) {
                Card c = mCards.get(g.id);
                if (c == null || c == mTouched || g.removed) continue;
                if (x < c.mX.target || x > c.mX.target + c.mW.target
                        || y < c.mY.target || y > c.mY.target + c.mH.target) continue;
                int to = mGroups.indexOf(g);
                mGroups.remove(mTouched.mGroup);
                mGroups.add(to, mTouched.mGroup);
                mLastSwap = now;
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                place(true);
                return;
            }
        }

        /** Near the top or the bottom the list scrolls below the card that is held. */
        boolean scrollWhileDragging(float dt) {
            if (mMode != DRAG) return false;
            float edge = u(260);
            float speed = mScreenY < edge ? mScreenY / edge - 1
                    : Math.max(0, 1 - (mScroll.getHeight() - mScreenY) / edge);
            if (speed == 0) return true;
            int before = mScroll.getScrollY();
            mScroll.scrollBy(0, Math.round(speed * u(1900) * dt));
            float moved = (mScroll.getScrollY() - before) / mUnit;
            if (moved != 0) {
                mTouched.mY.jump(mTouched.mY.value + moved);
                swapIfOverCard();
            }
            return true;
        }

        void cancelTouch() {
            removeCallbacks(mLiftCard);
            Card card = mTouched;
            int mode = mMode;
            mTouched = null;
            mMode = NONE;
            if (card == null || mode < RESIZE) return;
            if (mode == RESIZE) {
                card.endResize();
            } else {
                card.mLift.target = 0;
                card.mX.target = mHomeX;
                card.mY.target = mHomeY;
            }
            save();
            kick();
        }
    }

    // ------------------------------------------------------------------ small drawn parts

    /** Lets the cards fade into the background at an edge. The fade is a finished picture. */
    private static final class Strip extends View {
        private final boolean mAtTop;
        private final Paint mPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Rect mTo = new Rect();
        private Bitmap mBackdrop;
        private Bitmap mFade;

        Strip(Context context, boolean top) {
            super(context);
            mAtTop = top;
        }

        void setBackdrop(Bitmap backdrop) {
            if (backdrop == mBackdrop) return;
            mBackdrop = backdrop;
            mFade = null;
            invalidate();
        }

        void show(float alpha) {
            setAlpha(alpha);
            setVisibility(alpha > .01f ? VISIBLE : INVISIBLE);
        }

        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            mFade = null;
        }

        private Bitmap makeFade() {
            int whole = ((View) getParent()).getHeight();
            int h = Math.max(2, mBackdrop.getHeight() * getHeight() / Math.max(1, whole));
            h = Math.min(h, mBackdrop.getHeight());
            // More lines than the picture has, so that the fade has no steps.
            Bitmap out = Bitmap.createBitmap(mBackdrop.getWidth(), h * 4,
                    Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(out);
            int from = mAtTop ? 0 : mBackdrop.getHeight() - h;
            canvas.drawBitmap(mBackdrop, new Rect(0, from, out.getWidth(), from + h),
                    new Rect(0, 0, out.getWidth(), out.getHeight()), mPaint);
            Paint mask = new Paint();
            mask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            float solid = out.getHeight() * (mAtTop ? .48f : .75f);
            float clear = mAtTop ? out.getHeight() * .95f : 0;
            mask.setShader(new LinearGradient(0, solid, 0, clear, Color.BLACK, Color.TRANSPARENT,
                    Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, out.getWidth(), out.getHeight(), mask);
            return out;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (mBackdrop == null || getHeight() == 0) return;
            if (mFade == null) mFade = makeFade();
            mTo.set(0, 0, getWidth(), getHeight());
            canvas.drawBitmap(mFade, null, mTo, mPaint);
        }
    }

    private final class Pill extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint mText = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final CharSequence mLabel;

        Pill(Context context) {
            super(context);
            mLabel = context.getText(R.string.grouped_drawer_search);
            setContentDescription(mLabel);
            mText.setColor(mInk);
            mText.setTypeface(Typeface.create(Typeface.DEFAULT, 500, false));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            mPaint.setStyle(Paint.Style.FILL);
            // Nearly solid: what scrolls below it must not disturb the text.
            mPaint.setColor((mTint & 0xFFFFFF) | 0xE0000000);
            canvas.drawRoundRect(0, 0, w, h, h / 2, h / 2, mPaint);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeWidth(u(3));
            mPaint.setColor(mLight ? 0xD9FFFFFF : 0x40FFFFFF);
            float line = u(1.5f);
            canvas.drawRoundRect(line, line, w - line, h - line, h / 2, h / 2, mPaint);
            mPaint.setColor(mInk);
            mPaint.setStrokeWidth(u(5));
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            float x = u(76);
            canvas.drawCircle(x, h / 2 - u(3), u(25), mPaint);
            canvas.drawLine(x + u(19), h / 2 + u(15), x + u(31), h / 2 + u(27), mPaint);
            mText.setTextSize(u(46));
            CharSequence label = TextUtils.ellipsize(mLabel, mText, w - u(130) - u(140),
                    TextUtils.TruncateAt.END);
            float textX = rtl ? w - u(140) - mText.measureText(label, 0, label.length()) : u(130);
            canvas.drawText(label, 0, label.length(), textX,
                    h / 2 - (mText.ascent() + mText.descent()) / 2, mText);
        }
    }

    private final class Dots extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Dots(Context context) {
            super(context);
            mPaint.setColor(mInk);
            setContentDescription(context.getText(R.string.grouped_drawer_menu));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            for (int i = -1; i <= 1; i++) {
                canvas.drawCircle(getWidth() / 2f, getHeight() / 2f + u(19) * i, u(5.5f), mPaint);
            }
        }
    }

    /** The blurred wallpaper behind the drawer. */
    static final class Backdrop extends View {
        private final Paint mPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Rect mTo = new Rect();
        private Bitmap mPicture;
        private final boolean mLight;
        private float mSearch;

        Backdrop(Context context, boolean light) {
            super(context);
            mLight = light;
            setAlpha(0);
        }

        void setPicture(Bitmap picture) {
            if (picture == mPicture) return;
            mPicture = picture;
            invalidate();
        }

        /** The list of search results needs a calmer background in the colour of the theme. */
        void show(float alpha, float search) {
            setAlpha(alpha);
            if (search == mSearch) return;
            mSearch = search;
            invalidate();
        }

        @Override
        public boolean hasOverlappingRendering() {
            return mSearch > 0;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (mPicture == null) {
                // Live wallpaper: it stays visible through a pane.
                canvas.drawColor(mLight ? 0xCCFAF4F7 : 0xCC1A1418);
            } else {
                mTo.set(0, 0, getWidth(), getHeight());
                canvas.drawBitmap(mPicture, null, mTo, mPaint);
            }
            if (mSearch > 0) {
                int surface = getContext().getColor(R.color.materialColorSurfaceDim);
                canvas.drawColor((surface & 0xFFFFFF) | Math.round(0xE6 * mSearch) << 24);
            }
        }
    }

    /** A damped spring. It keeps its speed when the target changes. */
    private static final class Spring {
        float value;
        float target;
        private float mSpeed;
        private float mStiffness;
        private float mDamping;
        private final float mRest;

        Spring(float value, float stiffness, float ratio, float rest) {
            this.value = target = value;
            mRest = rest;
            tune(stiffness, ratio);
        }

        void tune(float stiffness, float ratio) {
            mStiffness = stiffness;
            mDamping = 2 * ratio * (float) Math.sqrt(stiffness);
        }

        void jump(float to) {
            value = target = to;
            mSpeed = 0;
        }

        /** @return whether it still moves. */
        boolean step(float dt) {
            if (value == target && mSpeed == 0) return false;
            if (!ValueAnimator.areAnimatorsEnabled()) {
                jump(target);
                return true;
            }
            int parts = Math.max(1, (int) Math.ceil(dt / .004f));
            float part = dt / parts;
            for (int i = 0; i < parts; i++) {
                mSpeed += (mStiffness * (target - value) - mDamping * mSpeed) * part;
                value += mSpeed * part;
            }
            if (Math.abs(target - value) < mRest && Math.abs(mSpeed) < mRest * 40) jump(target);
            return true;
        }
    }
}
