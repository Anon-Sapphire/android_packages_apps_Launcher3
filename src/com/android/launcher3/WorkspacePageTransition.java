/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3;

import android.graphics.Camera;
import android.graphics.Matrix;
import android.util.ArrayMap;
import android.view.View;

/**
 * Styles for swiping between home pages, based on the Lunaris page transitions.
 *
 * Only render properties of the pages change here. The pages are hardware layers while they
 * scroll, so a frame moves finished textures and never redraws icons.
 */
final class WorkspacePageTransition {
    static final String STYLE_SLIDE = "slide";

    private static final float STACK_SCALE = 0.74f;
    private static final float FOCAL_LENGTH = 0.5f;
    private static final int SLIDE = 0;
    private static final int STACK = 1;
    private static final int CUBE = 2;
    private static final int FADE = 3;
    private static final int ZOOM = 4;
    private static final int FLIP = 5;
    private static final int TILT = 6;

    private final Workspace<?> mWorkspace;
    private final ArrayMap<View, Transformation> mTransformations = new ArrayMap<>();
    private final int[] mVisiblePages = new int[2];
    private final Camera mTiltCamera = new Camera();
    private final Matrix mTiltMatrix = new Matrix();
    private final float[] mTiltPoint = new float[2];
    private int mStyle = SLIDE;

    WorkspacePageTransition(Workspace<?> workspace) {
        mWorkspace = workspace;
    }

    boolean isActive() {
        return !mTransformations.isEmpty();
    }

    /** False for the plain swipe, which needs no work at all. */
    boolean isEnabled() {
        return mStyle != SLIDE;
    }

    /** The page that leaves has to be drawn above the page that waits below it. */
    boolean drawsInReverse() {
        return isActive() && mStyle == STACK;
    }

    void setStyle(String style) {
        int selected = switch (style == null ? STYLE_SLIDE : style) {
            case "stack" -> STACK;
            case "cube" -> CUBE;
            case "fade" -> FADE;
            case "zoom" -> ZOOM;
            case "flip" -> FLIP;
            case "tilt" -> TILT;
            default -> SLIDE;
        };
        if (mStyle != selected) {
            reset();
            mStyle = selected;
        }
    }

    /**
     * @param edgeTranslation how far the first page (above 0) or the last one (below 0) is pulled
     *                        away from its edge
     */
    void apply(float edgeTranslation) {
        int pageCount = mWorkspace.getPageCount();
        int panelCount = mWorkspace.getPanelCount();
        int scrollX = mWorkspace.getScrollX();
        int screenCenter = scrollX + mWorkspace.getMeasuredWidth() / 2;
        float density = mWorkspace.getResources().getDisplayMetrics().density;
        for (int group = 0; group < pageCount; group += panelCount) {
            int end = Math.min(group + panelCount, pageCount);
            int left = Integer.MAX_VALUE;
            int right = Integer.MIN_VALUE;
            for (int i = group; i < end; i++) {
                View page = mWorkspace.getPageAt(i);
                if (!mTransformations.containsKey(page)) {
                    mTransformations.put(page, new Transformation(page));
                    // A page draws one finished layer, so its alpha goes straight to that layer.
                    // Else every frame of a fade needs another buffer as large as the screen.
                    page.forceHasOverlappingRendering(false);
                }
                left = Math.min(left, page.getLeft());
                right = Math.max(right, page.getRight());
            }
            View firstPage = mWorkspace.getPageAt(group);
            // Below 0: the page is still to the right, above 0: it leaves to the left.
            float progress = mWorkspace.getScrollProgress(screenCenter, firstPage, group);
            float distance = Math.min(1f, Math.abs(progress));
            float width = right - left;
            float pinned = scrollX - mWorkspace.getScrollForPage(group);
            float scale = 1f;
            float alpha = 1f;
            float translation = 0f;
            float rotation = 0f;
            float pivot = (left + right) / 2f;
            float cameraDistance = 0f;
            switch (mStyle) {
                case STACK:
                    if (progress < 0f) {
                        float z = (1f - FOCAL_LENGTH / (FOCAL_LENGTH + distance))
                                / (1f - FOCAL_LENGTH / (FOCAL_LENGTH + 1f));
                        scale = 1f - z * (1f - STACK_SCALE);
                        alpha = 1f - distance;
                        translation = -distance * width;
                    }
                    break;
                case CUBE:
                    rotation = -90f * progress;
                    pivot = progress > 0f ? right : left;
                    cameraDistance = 4200f;
                    break;
                case FADE:
                    translation = pinned * 0.88f;
                    alpha = Math.max(0f, 1f - 1.6f * distance);
                    break;
                case ZOOM:
                    translation = pinned;
                    scale = 1f + 0.45f * Math.max(-1f, Math.min(1f, progress));
                    alpha = Math.max(0f, 1f - 1.6f * distance);
                    break;
                case FLIP:
                    translation = pinned;
                    rotation = -180f * progress;
                    scale = 1f - 0.65f * distance;
                    alpha = distance < 0.5f ? 1f : 0f;
                    cameraDistance = 3500f;
                    break;
                case TILT:
                    rotation = 16.7f * progress;
                    translation = getTiltTranslation(rotation, width, firstPage.getHeight());
                    break;
            }
            int pageScroll = mWorkspace.getScrollForPage(group);
            if ((edgeTranslation > 0f && pageScroll == mWorkspace.mMinScroll)
                    || (edgeTranslation < 0f && pageScroll == mWorkspace.mMaxScroll)) {
                translation = edgeTranslation;
                scale = 1f;
                alpha = 1f;
                rotation = 0f;
                pivot = (left + right) / 2f;
            }
            for (int i = group; i < end; i++) {
                View page = mWorkspace.getPageAt(i);
                Transformation original = mTransformations.get(page);
                page.setPivotX(pivot - page.getLeft());
                page.setPivotY(page.getHeight() / 2f);
                page.setTranslationX(original.translationX + translation);
                page.setScaleX(original.scaleX * scale);
                page.setScaleY(original.scaleY * scale);
                page.setAlpha(original.alpha * alpha);
                page.setRotationY(original.rotationY + rotation);
                page.setCameraDistance(cameraDistance > 0f
                        ? cameraDistance * density : original.cameraDistance);
            }
        }
    }

    private float getTiltTranslation(float rotation, float width, float height) {
        mTiltMatrix.reset();
        mTiltCamera.save();
        mTiltCamera.rotateY(Math.abs(rotation));
        mTiltCamera.getMatrix(mTiltMatrix);
        mTiltCamera.restore();
        mTiltMatrix.preTranslate(-width / 2f, -height / 2f);
        mTiltMatrix.postTranslate(width / 2f, height / 2f);
        mTiltPoint[0] = width;
        mTiltPoint[1] = height;
        mTiltMatrix.mapPoints(mTiltPoint);
        return (width - mTiltPoint[0]) * Math.signum(rotation);
    }

    float getOriginalTranslationX(View page) {
        Transformation original = mTransformations.get(page);
        return original == null ? page.getTranslationX() : original.translationX;
    }

    /** The pages that would be on screen without the style, which also are the ones it shows. */
    int[] getVisibleChildrenRange() {
        float visibleLeft = 0f;
        float visibleRight = mWorkspace.getMeasuredWidth();
        float scale = mWorkspace.getScaleX();
        if (scale > 0f && scale < 1f) {
            float center = visibleRight / 2f;
            visibleLeft = center - center / scale;
            visibleRight = center + center / scale;
        }
        mVisiblePages[0] = -1;
        mVisiblePages[1] = -1;
        for (int i = 0; i < mWorkspace.getPageCount(); i++) {
            View page = mWorkspace.getPageAt(i);
            float left = page.getLeft() + getOriginalTranslationX(page) - mWorkspace.getScrollX();
            if (left <= visibleRight && left + page.getMeasuredWidth() >= visibleLeft) {
                if (mVisiblePages[0] == -1) {
                    mVisiblePages[0] = i;
                }
                mVisiblePages[1] = i;
            }
        }
        return mVisiblePages;
    }

    void reset() {
        for (int i = 0; i < mTransformations.size(); i++) {
            mTransformations.valueAt(i).restore(mTransformations.keyAt(i));
        }
        mTransformations.clear();
    }

    private static final class Transformation {
        final float translationX;
        final float scaleX;
        final float scaleY;
        final float alpha;
        final float rotationY;
        final float cameraDistance;
        final float pivotX;
        final float pivotY;
        final boolean pivotSet;

        Transformation(View page) {
            translationX = page.getTranslationX();
            scaleX = page.getScaleX();
            scaleY = page.getScaleY();
            alpha = page.getAlpha();
            rotationY = page.getRotationY();
            cameraDistance = page.getCameraDistance();
            pivotX = page.getPivotX();
            pivotY = page.getPivotY();
            pivotSet = page.isPivotSet();
        }

        void restore(View page) {
            page.forceHasOverlappingRendering(true);
            page.setTranslationX(translationX);
            page.setScaleX(scaleX);
            page.setScaleY(scaleY);
            page.setAlpha(alpha);
            page.setRotationY(rotationY);
            page.setCameraDistance(cameraDistance);
            if (pivotSet) {
                page.setPivotX(pivotX);
                page.setPivotY(pivotY);
            } else {
                page.resetPivot();
            }
        }
    }
}
