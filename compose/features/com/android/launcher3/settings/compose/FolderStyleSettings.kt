/*
 * Copyright 2025-2026 AxionOS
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
package com.android.launcher3.settings.compose

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.android.axion.compose.preferences.ListPreference
import com.android.axion.compose.preferences.PreferenceGroup
import com.android.launcher3.ConstantItem
import com.android.launcher3.LauncherPrefsExt
import com.android.launcher3.R

/** Look of the folders and of the dock. The first choice of each list is the usual look. */
@Composable
internal fun FolderStyleScreen() {
    val ownDockBar = rememberLauncherPreference(LauncherPrefsExt.WORKSPACE_DOCK_BACKGROUND)
    PreferenceGroup(title = stringResource(R.string.folder_style_folders_category)) {
        item {
            StylePreference(
                LauncherPrefsExt.FOLDER_LAYOUT,
                R.string.folder_layout_title,
                "grid" to R.string.folder_layout_grid,
                "featured" to R.string.folder_layout_featured,
                "row" to R.string.folder_layout_row,
                "cover" to R.string.folder_layout_cover,
            )
        }
        item {
            StylePreference(
                LauncherPrefsExt.FOLDER_SHAPE,
                R.string.folder_shape_title,
                "default" to R.string.folder_shape_default,
                "rounded" to R.string.folder_shape_rounded,
                "circle" to R.string.folder_shape_circle,
                "squircle" to R.string.folder_shape_squircle,
                "flower" to R.string.folder_shape_flower,
            )
        }
        item {
            StylePreference(
                LauncherPrefsExt.FOLDER_OPEN_STYLE,
                R.string.folder_open_title,
                "panel" to R.string.folder_open_panel,
                "full" to R.string.folder_open_full,
            )
        }
    }
    // The dock bar of the launcher itself takes the place of these styles.
    if (!ownDockBar.value) {
        PreferenceGroup(title = stringResource(R.string.folder_style_dock_category)) {
            item {
                StylePreference(
                    LauncherPrefsExt.DOCK_STYLE,
                    R.string.dock_style_title,
                    "capsule" to R.string.dock_style_capsule,
                    "rounded" to R.string.dock_style_rounded,
                    "full" to R.string.dock_style_full,
                    "search" to R.string.dock_style_search,
                    "clear" to R.string.dock_style_clear,
                )
            }
        }
    }
}

@Composable
private fun StylePreference(
    item: ConstantItem<String>,
    @StringRes titleRes: Int,
    vararg choices: Pair<String, Int>,
) {
    val preference = rememberLauncherPreference(item)
    ListPreference(
        title = stringResource(titleRes),
        options = choices.map { (value, nameRes) -> value to stringResource(nameRes) },
        value = preference.value.takeIf { now -> choices.any { it.first == now } }
            ?: choices[0].first,
        onValueChange = preference.onChange,
    )
}
