/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.taskbar;

import android.content.Intent;
import android.view.View;

import com.android.launcher3.AbstractFloatingView;
import com.android.launcher3.Launcher;
import com.android.launcher3.LauncherSettings.Favorites;
import com.android.launcher3.model.data.ItemInfo;
import com.android.launcher3.model.data.WorkspaceItemInfo;
import com.android.launcher3.util.Executors;
import com.android.quickstep.AbsSwipeUpHandler;
import com.android.quickstep.cos.CosAppAnimation;
import com.android.quickstep.views.RecentsView;

/**
 * ColorOS: taskbar app launches while the close-to-home flight is running start from the home
 * icon, in parallel with the flight (Lunaris TaskbarActivityContext#onTaskbarIconClicked).
 */
final class CosTaskbarHomeFlight {

    private CosTaskbarHomeFlight() { }

    static void onTaskbarIconClicked(TaskbarActivityContext context, View view) {
        Object tag = view.getTag();
        TaskbarControllers controllers = context.getControllers();
        RecentsView recents = controllers.uiController.getRecentsView();
        if (context.isPrimaryDisplay()
                && CosAppAnimation.isEnabled(context)
                && !context.isInDesktopMode() && !context.isTaskbarShowingDesktopTasks()
                && (recents == null || !recents.isSplitSelectionActive())
                && tag instanceof ItemInfo item
                && item.itemType == Favorites.ITEM_TYPE_APPLICATION
                && (!(item instanceof WorkspaceItemInfo workspaceItem)
                        || (!workspaceItem.isDisabled() && !workspaceItem.isPromise()))) {
            Runnable fallback = () -> context.getMainThreadHandler().post(() -> {
                if (!context.isDestroyed() && view.getTag() == item) {
                    context.onTaskbarIconClickedAfterHomeFlight(view);
                }
            });
            Executors.MAIN_EXECUTOR.execute(() -> {
                if (!AbsSwipeUpHandler.finishHomeFlightForLaunch(
                        () -> launchHomeIconAfterFlight(context, item, fallback))) {
                    fallback.run();
                }
            });
            return;
        }
        context.onTaskbarIconClickedAfterHomeFlight(view);
    }

    private static void launchHomeIconAfterFlight(TaskbarActivityContext context, ItemInfo item,
            Runnable fallback) {
        Launcher launcher = Launcher.ACTIVITY_TRACKER.getCreatedContext();
        if (launcher == null || launcher.isDestroyed() || item.getIntent() == null) {
            fallback.run();
            return;
        }
        View homeIcon = launcher.getFirstHomeElementForAppClose(
                null, item.getTargetPackage(), item.user);
        if (homeIcon == null || !homeIcon.isAttachedToWindow()
                || homeIcon.getWidth() <= 0 || homeIcon.getHeight() <= 0) {
            fallback.run();
            return;
        }
        launcher.closeOpenViews();
        launcher.startActivitySafely(homeIcon, new Intent(item.getIntent()), item);
        context.getMainThreadHandler().post(() -> {
            if (context.isDestroyed()) return;
            TaskbarControllers controllers = context.getControllers();
            controllers.uiController.onTaskbarIconLaunched(item);
            controllers.taskbarStashController.updateAndAnimateTransientTaskbar(true);
            controllers.keyboardQuickSwitchController.closeQuickSwitchView(false);
            controllers.taskbarPopupController.maybeCloseMultiInstanceMenu();
            AbstractFloatingView.closeAllOpenViews(context);
        });
    }
}
