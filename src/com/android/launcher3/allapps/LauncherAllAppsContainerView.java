/*
 * Copyright (C) 2017 The Android Open Source Project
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
package com.android.launcher3.allapps;

import static com.android.launcher3.LauncherPrefsExt.ALL_APPS_DRAWER_LAYOUT_MODE;
import static com.android.launcher3.util.Executors.ORDERED_BG_EXECUTOR;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;

import com.android.launcher3.Launcher;
import com.android.launcher3.LauncherPrefChangeListener;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.LauncherState;
import com.android.launcher3.allapps.BaseAllAppsAdapter.AdapterItem;
import com.android.launcher3.model.data.AppInfo;
import com.android.launcher3.model.data.ItemInfo;
import com.android.launcher3.statemanager.StateManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

/**
 * AllAppsContainerView with launcher specific callbacks
 */
public class LauncherAllAppsContainerView extends ActivityAllAppsContainerView<Launcher>
        implements AxDrawerBoard.Host {

    private static final long REFRESH_DELAY_MS = 1500;

    public LauncherAllAppsContainerView(Context context) {
        this(context, null);
    }

    public LauncherAllAppsContainerView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public LauncherAllAppsContainerView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    private final LauncherPrefChangeListener mLayoutListener = key -> updateGroupedDrawer();
    private final Runnable mRefreshBoard = this::refreshBoard;
    // No initial values: the constructor of the base class calls methods that read them.
    private AxDrawerBoard mBoard;
    private AxDrawerBoard.Backdrop mBackdrop;

    @Override
    protected void onFinishInflate() {
        super.onFinishInflate();
        updateGroupedDrawer();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        LauncherPrefs.get(getContext()).addListener(mLayoutListener, ALL_APPS_DRAWER_LAYOUT_MODE);
        updateGroupedDrawer();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        LauncherPrefs.get(getContext()).removeListener(mLayoutListener,
                ALL_APPS_DRAWER_LAYOUT_MODE);
        removeCallbacks(mRefreshBoard);
    }

    private void refreshBoard() {
        if (mBoard != null) mBoard.refresh();
    }

    private void updateGroupedDrawer() {
        boolean grouped = AxSmartDrawerManager.isGrouped(getContext());
        if (grouped == (mBoard != null)) return;
        if (grouped) {
            mBoard = new AxDrawerBoard(getContext(), this);
            mBackdrop = mBoard.getBackdrop();
            addView(mBackdrop, 0, fullSize());
            addView(mBoard, fullSize());
            mBoard.setInsets(mInsets);
            mBoard.refresh();
        } else {
            removeView(mBoard);
            removeView(mBackdrop);
            mBoard = null;
            mBackdrop = null;
        }
        invalidate();
        invalidateHeader();
    }

    /** From edge to edge, also where the list keeps a distance. */
    private LayoutParams fullSize() {
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
        lp.addRule(ALIGN_PARENT_LEFT);
        lp.addRule(ALIGN_PARENT_TOP);
        lp.addRule(ALIGN_PARENT_RIGHT);
        lp.addRule(ALIGN_PARENT_BOTTOM);
        lp.setMargins(-getPaddingLeft(), -getPaddingTop(), -getPaddingRight(),
                -getPaddingBottom());
        return lp;
    }

    @Override
    public void setPadding(int left, int top, int right, int bottom) {
        super.setPadding(left, top, right, bottom);
        if (mBoard == null) return;
        mBoard.setLayoutParams(fullSize());
        mBackdrop.setLayoutParams(fullSize());
    }

    @Override
    public void onViewAdded(View child) {
        super.onViewAdded(child);
        // Buttons of the work tab may come later, the cards stay above them.
        if (mBoard != null && child != mBoard && mBoard.getParent() == this) {
            mBoard.bringToFront();
        }
    }

    /** Whether the cards are in front. During a search the list takes their place. */
    private boolean isBoardInFront() {
        return mBoard != null && !mBoard.isSearching();
    }

    @Override
    protected boolean drawChild(Canvas canvas, View child, long drawingTime) {
        if (isBoardInFront() && child != mBoard && child != mBackdrop) return false;
        return super.drawChild(canvas, child, drawingTime);
    }

    @Override
    public void addChildrenForAccessibility(ArrayList<View> outChildren) {
        if (isBoardInFront()) {
            outChildren.add(mBoard);
        } else {
            super.addChildrenForAccessibility(outChildren);
        }
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        return !isBoardInFront() && super.onInterceptTouchEvent(ev);
    }

    @Override
    public boolean shouldContainerScroll(MotionEvent ev) {
        return isBoardInFront() ? mBoard.canPull() : super.shouldContainerScroll(ev);
    }

    @Override
    protected int getHeaderColor(float blendRatio) {
        return mBoard != null ? Color.TRANSPARENT : super.getHeaderColor(blendRatio);
    }

    @Override
    public void drawOnScrimWithScaleAndBottomOffset(Canvas canvas, float scale,
            int bottomOffsetPx) {
        if (mBoard == null) {
            super.drawOnScrimWithScaleAndBottomOffset(canvas, scale, bottomOffsetPx);
        }
    }

    @Override
    public void onAppsUpdated() {
        super.onAppsUpdated();
        refreshBoard();
    }

    @Override
    public void onAppOpened(ItemInfo item) {
        if (mBoard == null) return;
        String pkg = item.getTargetPackage();
        Context context = getContext().getApplicationContext();
        ORDERED_BG_EXECUTOR.execute(() -> AxDrawerGroups.noteOpened(context, pkg));
        // Sort again when the app is open, not while it opens.
        removeCallbacks(mRefreshBoard);
        postDelayed(mRefreshBoard, REFRESH_DELAY_MS);
    }

    @Override
    public boolean isGroupedDrawer() {
        return mBoard != null;
    }

    @Override
    public void setGroupedDrawerOpen(float open, float range) {
        if (mBoard != null) mBoard.setOpen(open, range);
    }

    @Override
    public void setGroupedDrawerByHand(boolean byHand) {
        if (mBoard != null) mBoard.setByHand(byHand);
    }

    @Override
    public boolean isGroupedDrawerSearching() {
        return mBoard != null && mBoard.isSearching();
    }

    @Override
    public boolean setGroupedDrawerBackScale(float scale) {
        if (mBoard == null) return false;
        mBoard.setBackScale(scale);
        return true;
    }

    @Override
    public void openSearch() {
        openBoardSearch();
    }

    @Override
    public void openBoardSearch() {
        if (mBoard != null) mBoard.setSearching(true);
        super.openSearch();
    }

    @Override
    public void setSearchResults(ArrayList<AdapterItem> results) {
        // Typing on a hardware keyboard starts a search without a touch.
        if (results != null && mBoard != null && isShown()) mBoard.setSearching(true);
        super.setSearchResults(results);
    }

    @Override
    public void resetAndScrollToPrivateSpaceHeader() {
        // The private space is part of the list.
        if (mBoard != null) mBoard.setSearching(true);
        super.resetAndScrollToPrivateSpaceHeader();
    }

    @Override
    public void onBoardSearchChanged() {
        invalidate();
    }

    @Override
    public boolean isSmartDrawerExpanded() {
        if (mBoard == null) return super.isSmartDrawerExpanded();
        return mBoard.isSearching() || mBoard.wantsBack();
    }

    @Override
    public boolean collapseSmartDrawerCategory() {
        if (mBoard == null) return super.collapseSmartDrawerCategory();
        if (!mBoard.isSearching()) return mBoard.back();
        getSearchUiManager().resetSearch();
        mBoard.setSearching(false);
        return true;
    }

    @Override
    public void reset(boolean animate, boolean exitSearch, boolean clearScrim) {
        super.reset(animate, exitSearch, clearScrim);
        if (mBoard != null && exitSearch) mBoard.closeEverything();
    }

    /** All apps but those of the private space, which has its own place at the end of the list. */
    @Override
    public AppInfo[] getBoardApps() {
        Predicate<ItemInfo> isPrivate = mPrivateProfileManager.getItemInfoMatcher();
        return Arrays.stream(getAppsStore().getApps()).filter(app -> !isPrivate.test(app))
                .toArray(AppInfo[]::new);
    }

    @Override
    public AllAppsStore getBoardStore() {
        return getAppsStore();
    }

    @Override
    public List<String> getBoardPredictions() {
        return AxSmartDrawerManager.INSTANCE.get(getContext()).getPredictionKeys();
    }

    @Override
    protected int computeNavBarScrimHeight(WindowInsets insets) {
        return insets.getTappableElementInsets().bottom;
    }

    @Override
    public boolean isInAllApps() {
        return mActivityContext.getStateManager().isInStableState(LauncherState.ALL_APPS);
    }

    @Override
    public boolean shouldFloatingSearchBarBePillWhenUnfocused() {
        if (!isSearchBarFloating()) {
            return false;
        }
        Launcher launcher = mActivityContext;
        StateManager<LauncherState, Launcher> manager = launcher.getStateManager();
        if (manager.isInTransition() && manager.getTargetState() != null) {
            return manager.getTargetState().shouldFloatingSearchBarUsePillWhenUnfocused(launcher);
        }
        return manager.getCurrentStableState()
                .shouldFloatingSearchBarUsePillWhenUnfocused(launcher);
    }

    @Override
    public int getFloatingSearchBarRestingMarginBottom() {
        if (!isSearchBarFloating()) {
            return super.getFloatingSearchBarRestingMarginBottom();
        }
        Launcher launcher = mActivityContext;
        StateManager<LauncherState, Launcher> stateManager = launcher.getStateManager();

        // We want to rest at the current state's resting position, unless we are in transition and
        // the target state's resting position is higher (that way if we are closing the keyboard,
        // we can stop translating at that point).
        int currentStateMarginBottom = stateManager.getCurrentStableState()
                .getFloatingSearchBarRestingMarginBottom(launcher);
        int targetStateMarginBottom = -1;
        if (stateManager.isInTransition() && stateManager.getTargetState() != null) {
            targetStateMarginBottom = stateManager.getTargetState()
                    .getFloatingSearchBarRestingMarginBottom(launcher);
            if (targetStateMarginBottom < 0) {
                // Go ahead and move offscreen.
                return targetStateMarginBottom;
            }
        }
        return Math.max(targetStateMarginBottom, currentStateMarginBottom);
    }

    @Override
    public int getFloatingSearchBarRestingMarginStart() {
        if (!isSearchBarFloating()) {
            return super.getFloatingSearchBarRestingMarginStart();
        }

        StateManager<LauncherState, Launcher> stateManager = mActivityContext.getStateManager();

        // Special case to not expand the search bar when exiting All Apps on phones.
        if (stateManager.getCurrentStableState() == LauncherState.ALL_APPS
                && mActivityContext.getDeviceProfile().getDeviceProperties().isPhone()) {
            return LauncherState.ALL_APPS.getFloatingSearchBarRestingMarginStart(mActivityContext);
        }

        if (stateManager.isInTransition() && stateManager.getTargetState() != null) {
            return stateManager.getTargetState()
                    .getFloatingSearchBarRestingMarginStart(mActivityContext);
        }
        return stateManager.getCurrentStableState()
                .getFloatingSearchBarRestingMarginStart(mActivityContext);
    }

    @Override
    public int getFloatingSearchBarRestingMarginEnd() {
        if (!isSearchBarFloating()) {
            return super.getFloatingSearchBarRestingMarginEnd();
        }

        StateManager<LauncherState, Launcher> stateManager = mActivityContext.getStateManager();

        // Special case to not expand the search bar when exiting All Apps on phones.
        if (stateManager.getCurrentStableState() == LauncherState.ALL_APPS
                && mActivityContext.getDeviceProfile().getDeviceProperties().isPhone()) {
            return LauncherState.ALL_APPS.getFloatingSearchBarRestingMarginEnd(mActivityContext);
        }

        if (stateManager.isInTransition() && stateManager.getTargetState() != null) {
            return stateManager.getTargetState()
                    .getFloatingSearchBarRestingMarginEnd(mActivityContext);
        }
        return stateManager.getCurrentStableState()
                .getFloatingSearchBarRestingMarginEnd(mActivityContext);
    }
}
