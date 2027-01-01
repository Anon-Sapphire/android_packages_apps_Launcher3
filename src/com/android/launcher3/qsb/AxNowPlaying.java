/*
 * Copyright (C) 2026 AxionOS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.qsb;

import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;
import static com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.Rect;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Handler;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.android.launcher3.notification.NotificationListener;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * What plays right now, for the home screen row. Every call to another process and the picture
 * work happen on the helper thread; the result arrives on the main thread. Uses the notification
 * access the launcher already has for its dots, so it needs no further permission.
 */
final class AxNowPlaying {

    private static final String TAG = "AxNowPlaying";
    /** A paused player leaves the row after this time. */
    private static final long PAUSED_MS = 5 * 60_000L;

    /** One state of the player. Never changes after it was made. */
    static final class State {
        @NonNull final MediaController controller;
        final boolean playing;
        @Nullable final Bitmap cover;
        @NonNull final String title;

        State(MediaController controller, boolean playing, Bitmap cover, String title) {
            this.controller = controller;
            this.playing = playing;
            this.cover = cover;
            this.title = title;
        }
    }

    private final Context mContext;
    private final MediaSessionManager mManager;
    private final Consumer<State> mCallback;
    private final int mCoverSize;
    private final Handler mHandler = new Handler(UI_HELPER_EXECUTOR.getLooper());

    /** Main thread. */
    private boolean mStarted;
    private volatile int mGeneration;

    /** From here on only the helper thread. */
    private final List<Session> mSessions = new ArrayList<>();
    private boolean mListening;
    private Session mShown;
    private String mCoverKey;
    private Bitmap mCover;
    private final Runnable mPublish = this::publish;
    private final MediaSessionManager.OnActiveSessionsChangedListener mSessionsListener =
            this::setSessions;

    /** [callback] gets null when nothing is to be shown. */
    AxNowPlaying(Context context, int coverSize, Consumer<State> callback) {
        mContext = context.getApplicationContext();
        mManager = mContext.getSystemService(MediaSessionManager.class);
        mCoverSize = Math.max(1, coverSize);
        mCallback = callback;
    }

    void start() {
        if (mStarted || mManager == null) return;
        mStarted = true;
        mGeneration++;
        mHandler.post(this::listen);
    }

    void stop() {
        if (!mStarted) return;
        mStarted = false;
        mGeneration++;
        mHandler.post(this::unlisten);
    }

    private void listen() {
        if (mListening) return;
        ComponentName access = new ComponentName(mContext, NotificationListener.class);
        try {
            mManager.addOnActiveSessionsChangedListener(mSessionsListener, access, mHandler);
            mListening = true;
            setSessions(mManager.getActiveSessions(access));
        } catch (SecurityException e) {
            // Notification access is off: the row is a search bar only.
            Log.w(TAG, "No access to the players");
            unlisten();
            send(null);
        }
    }

    private void unlisten() {
        mHandler.removeCallbacks(mPublish);
        if (mListening) mManager.removeOnActiveSessionsChangedListener(mSessionsListener);
        mListening = false;
        for (Session session : mSessions) session.controller.unregisterCallback(session);
        mSessions.clear();
        mShown = null;
    }

    private void setSessions(@Nullable List<MediaController> controllers) {
        if (!mListening) return;
        List<Session> old = new ArrayList<>(mSessions);
        mSessions.clear();
        if (controllers != null) {
            for (MediaController controller : controllers) {
                Session known = null;
                for (Session session : old) {
                    if (session.controller.getSessionToken().equals(controller.getSessionToken())) {
                        known = session;
                        break;
                    }
                }
                if (known != null) {
                    old.remove(known);
                } else {
                    known = new Session(controller);
                }
                mSessions.add(known);
            }
        }
        for (Session session : old) session.controller.unregisterCallback(session);
        publishSoon();
    }

    /** A new track sends several changes in a row; they become one. */
    private void publishSoon() {
        mHandler.removeCallbacks(mPublish);
        mHandler.postDelayed(mPublish, 40);
    }

    private void publish() {
        mHandler.removeCallbacks(mPublish);
        if (!mListening) return;
        Session best = null;
        for (Session session : mSessions) {
            if (session.score() > (best == null ? 0 : best.score())) best = session;
        }
        // Several apps may play at once: stay with the one that is shown.
        if (best != null && mShown != null && mSessions.contains(mShown)
                && mShown.isPlaying() == best.isPlaying() && mShown.score() > 0) {
            best = mShown;
        }
        mShown = best;
        if (best == null) {
            mCover = null;
            mCoverKey = null;
            send(null);
            return;
        }
        loadCover(best);
        send(new State(best.controller, best.isPlaying(), mCover, best.title()));
        if (!best.isPlaying()) mHandler.postDelayed(mPublish, best.pausedLeft() + 500);
    }

    private void send(@Nullable State state) {
        int generation = mGeneration;
        MAIN_EXECUTOR.execute(() -> {
            if (mStarted && generation == mGeneration) mCallback.accept(state);
        });
    }

    private void loadCover(Session session) {
        String key = session.controller.getPackageName() + "/" + session.coverVersion;
        if (key.equals(mCoverKey)) return;
        mCoverKey = key;
        Bitmap next = session.metadata == null ? null : scaled(session.metadata);
        // The same picture again, e.g. the next track of an album, is not a change.
        if (next != null && mCover != null && next.sameAs(mCover)) return;
        mCover = next;
    }

    @Nullable
    private Bitmap scaled(MediaMetadata metadata) {
        try {
            Bitmap source = metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (source == null) source = metadata.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (source == null) source = metadata.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            if (source == null) source = fromUri(metadata);
            if (source == null || source.getWidth() == 0 || source.getHeight() == 0) return null;
            if (source.getConfig() == Bitmap.Config.HARDWARE) {
                source = source.copy(Bitmap.Config.ARGB_8888, false);
            }
            int side = Math.min(source.getWidth(), source.getHeight());
            int left = (source.getWidth() - side) / 2;
            int top = (source.getHeight() - side) / 2;
            Bitmap out = Bitmap.createBitmap(mCoverSize, mCoverSize, Bitmap.Config.ARGB_8888);
            new Canvas(out).drawBitmap(source, new Rect(left, top, left + side, top + side),
                    new Rect(0, 0, mCoverSize, mCoverSize), new Paint(Paint.FILTER_BITMAP_FLAG));
            return out;
        } catch (RuntimeException e) {
            Log.w(TAG, "Cover can not be used", e);
            return null;
        }
    }

    @Nullable
    private Bitmap fromUri(MediaMetadata metadata) {
        String uri = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI);
        if (TextUtils.isEmpty(uri)) uri = metadata.getString(MediaMetadata.METADATA_KEY_ART_URI);
        if (TextUtils.isEmpty(uri)) {
            uri = metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI);
        }
        // Nothing is loaded from the network, and a player can not point at the launcher's files.
        if (uri == null || !uri.startsWith("content://")) return null;
        Uri parsed = Uri.parse(uri);
        String authority = parsed.getAuthority();
        if (authority == null || authority.contains(mContext.getPackageName())) return null;
        try {
            return ImageDecoder.decodeBitmap(
                    ImageDecoder.createSource(mContext.getContentResolver(), parsed),
                    (decoder, info, source) -> {
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                        int side = Math.min(info.getSize().getWidth(), info.getSize().getHeight());
                        decoder.setTargetSampleSize(Math.max(1, side / (mCoverSize * 2)));
                    });
        } catch (Exception e) {
            return null;
        }
    }

    /** A player. Keeps what it last said, because asking again copies the cover each time. */
    private final class Session extends MediaController.Callback {
        final MediaController controller;
        @Nullable PlaybackState playback;
        @Nullable MediaMetadata metadata;
        int coverVersion;

        Session(MediaController controller) {
            this.controller = controller;
            controller.registerCallback(this, mHandler);
            playback = controller.getPlaybackState();
            metadata = controller.getMetadata();
        }

        @Override
        public void onPlaybackStateChanged(@Nullable PlaybackState state) {
            int before = score();
            playback = state;
            // Players also report their position here, again and again.
            if (score() != before) publishSoon();
        }

        @Override
        public void onMetadataChanged(@Nullable MediaMetadata data) {
            metadata = data;
            coverVersion++;
            publishSoon();
        }

        @Override
        public void onSessionDestroyed() {
            controller.unregisterCallback(this);
            mSessions.remove(this);
            publishSoon();
        }

        boolean isPlaying() {
            if (playback == null) return false;
            switch (playback.getState()) {
                case PlaybackState.STATE_PLAYING:
                case PlaybackState.STATE_BUFFERING:
                case PlaybackState.STATE_CONNECTING:
                case PlaybackState.STATE_FAST_FORWARDING:
                case PlaybackState.STATE_REWINDING:
                case PlaybackState.STATE_SKIPPING_TO_NEXT:
                case PlaybackState.STATE_SKIPPING_TO_PREVIOUS:
                case PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM:
                    return true;
                default:
                    return false;
            }
        }

        long pausedLeft() {
            if (playback == null || playback.getState() != PlaybackState.STATE_PAUSED) return 0;
            long since = SystemClock.elapsedRealtime() - playback.getLastPositionUpdateTime();
            return Math.max(0, PAUSED_MS - since);
        }

        /** 2 plays, 1 paused a moment ago, 0 is not shown. */
        int score() {
            if (TextUtils.isEmpty(title())) return 0;
            return isPlaying() ? 2 : pausedLeft() > 0 ? 1 : 0;
        }

        String title() {
            if (metadata == null) return "";
            CharSequence title = metadata.getText(MediaMetadata.METADATA_KEY_TITLE);
            if (TextUtils.isEmpty(title)) {
                title = metadata.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
            }
            return title == null ? "" : title.toString();
        }
    }
}
