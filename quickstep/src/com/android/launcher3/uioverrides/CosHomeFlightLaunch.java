/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.uioverrides;

import android.content.Intent;
import android.view.View;

import com.android.launcher3.model.data.ItemInfo;
import com.android.launcher3.util.RunnableList;
import com.android.quickstep.AbsSwipeUpHandler;

/**
 * ColorOS: a launch during the close-to-home flight runs in parallel with it
 * (Lunaris QuickstepLauncher#startActivitySafely).
 */
final class CosHomeFlightLaunch {

    private CosHomeFlightLaunch() { }

    static RunnableList startActivitySafely(QuickstepLauncher launcher, View v, Intent intent,
            ItemInfo item) {
        RunnableList deferred = new RunnableList();
        if (AbsSwipeUpHandler.finishHomeFlightForLaunch(() -> {
            if (launcher.isDestroyed()) {
                deferred.executeAllAndDestroy();
                return;
            }
            RunnableList actual = launcher.startActivitySafelyAfterHomeFlight(v, intent, item);
            if (actual == null) deferred.executeAllAndDestroy();
            else actual.add(deferred::executeAllAndDestroy);
        }, deferred::executeAllAndDestroy)) {
            return deferred;
        }
        return launcher.startActivitySafelyAfterHomeFlight(v, intent, item);
    }
}
