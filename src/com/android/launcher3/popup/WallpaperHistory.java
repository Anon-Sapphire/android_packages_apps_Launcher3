/*
 * Copyright (C) 2027 The AxionAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.popup;

import static android.app.WallpaperManager.FLAG_LOCK;
import static android.app.WallpaperManager.FLAG_SYSTEM;

import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;
import static com.android.launcher3.util.Executors.THREAD_POOL_EXECUTOR;

import android.app.WallpaperManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.os.ParcelFileDescriptor;
import android.os.UserManager;
import android.util.AtomicFile;
import android.util.Log;
import android.util.SparseArray;

import androidx.annotation.Nullable;

import com.android.launcher3.LauncherPrefsExt;
import com.android.launcher3.util.ApiWrapper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.function.Consumer;

/**
 * The last few pictures that were set as the home wallpaper, for {@link WallpaperCarouselView}.
 * Keeps the original file with its crops, and a small preview. Live wallpapers are not kept.
 */
public final class WallpaperHistory {

    private static final String TAG = "WallpaperHistory";
    private static final int MAX_ENTRIES = 4;
    private static final int PREVIEW_MIN_SIZE = 400;

    /** Guards the files, which can take a while. Never take it on the main thread. */
    private static final Object FILE_LOCK = new Object();
    private static final Object LOAD_LOCK = new Object();
    @Nullable private static volatile State sState;

    private WallpaperHistory() { }

    /** One picture. */
    public static final class Entry {
        private final String mKey;
        private final String mCrops;

        private Entry(String key, String crops) {
            mKey = key;
            mCrops = crops;
        }
    }

    /** What the index file holds. Entries are sorted by last use. */
    public static final class State {
        private static final State EMPTY = new State(Collections.emptyList(), 0, false);

        public final List<Entry> entries;
        /** Whether the first entry is the wallpaper that shows now. */
        public final boolean firstIsCurrent;
        private final int mWallpaperId;

        private State(List<Entry> entries, int wallpaperId, boolean firstIsCurrent) {
            this.entries = entries;
            this.firstIsCurrent = firstIsCurrent;
            mWallpaperId = wallpaperId;
        }
    }

    /** Saves the wallpaper that shows now, if the carousel is on and it was not saved yet. */
    public static void recordAsync(Context context) {
        Context app = context.getApplicationContext();
        THREAD_POOL_EXECUTOR.execute(() -> {
            if (!LauncherPrefsExt.WALLPAPER_CAROUSEL.get(app)) {
                return;
            }
            synchronized (FILE_LOCK) {
                try {
                    record(app);
                } catch (Exception e) {
                    Log.e(TAG, "Unable to save the wallpaper", e);
                }
            }
        });
    }

    /** Only reads the small index file, and that only once. */
    public static State getState(Context context) {
        State state = sState;
        if (state != null) {
            return state;
        }
        synchronized (LOAD_LOCK) {
            if (sState == null) {
                if (!isUnlocked(context)) {
                    return State.EMPTY;
                }
                sState = readIndex(context);
            }
            return sState;
        }
    }

    /** Sets the picture as wallpaper, and tells on the main thread if that worked. */
    public static void applyAsync(Context context, Entry entry, Consumer<Boolean> callback) {
        Context app = context.getApplicationContext();
        THREAD_POOL_EXECUTOR.execute(() -> {
            boolean success = false;
            synchronized (FILE_LOCK) {
                try {
                    success = apply(app, entry);
                } catch (Exception e) {
                    Log.e(TAG, "Unable to set the wallpaper", e);
                }
            }
            boolean result = success;
            MAIN_EXECUTOR.execute(() -> callback.accept(result));
        });
    }

    /** Takes a moment, call it in the background. */
    @Nullable
    public static Bitmap loadPreview(Context context, Entry entry) {
        return BitmapFactory.decodeFile(previewFile(context, entry.mKey).getPath());
    }

    private static boolean apply(Context context, Entry entry) throws IOException, JSONException {
        int which = LauncherPrefsExt.WALLPAPER_CAROUSEL_LOCKSCREEN.get(context)
                ? FLAG_SYSTEM | FLAG_LOCK : FLAG_SYSTEM;
        int id;
        try (InputStream in = new FileInputStream(sourceFile(context, entry.mKey))) {
            id = ApiWrapper.INSTANCE.get(context).setWallpaperWithCrops(
                    WallpaperManager.getInstance(context), in, decodeCrops(entry.mCrops), which);
        }
        if (id == 0) {
            return false;
        }
        save(context, withFirst(getState(context).entries, entry), id, true);
        return true;
    }

    private static void record(Context context)
            throws IOException, JSONException, NoSuchAlgorithmException {
        if (!isUnlocked(context)) {
            return;
        }
        State state = getState(context);
        WallpaperManager manager = WallpaperManager.getInstance(context);
        if (manager.getWallpaperInfo() != null) {
            clearCurrent(context, state);
            return;
        }
        int id = manager.getWallpaperId(FLAG_SYSTEM);
        if (id == state.mWallpaperId && state.firstIsCurrent) {
            return;
        }

        ApiWrapper api = ApiWrapper.INSTANCE.get(context);
        File dir = directory(context);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("No folder for the wallpapers");
        }
        MessageDigest digest = MessageDigest.getInstance("MD5");
        String crops = encodeCrops(api.getWallpaperCropHints(manager));
        digest.update(crops.getBytes(StandardCharsets.UTF_8));
        File copy = new File(dir, "copy.tmp");
        try {
            Bitmap preview;
            try (ParcelFileDescriptor source = api.getWallpaperSource(manager);
                    ParcelFileDescriptor cropped = manager.getWallpaperFile(FLAG_SYSTEM)) {
                if (source == null || cropped == null) {
                    // The wallpaper that comes with the system.
                    clearCurrent(context, state);
                    return;
                }
                copyFile(source.getFileDescriptor(), copy, digest);
                preview = decodePreview(cropped.getFileDescriptor());
            }
            if (preview == null || manager.getWallpaperId(FLAG_SYSTEM) != id) {
                // It changed meanwhile, that change gets its own call.
                return;
            }

            String key = toHex(digest.digest());
            Entry entry = null;
            for (Entry saved : state.entries) {
                if (saved.mKey.equals(key)) {
                    entry = saved;
                }
            }
            if (entry == null) {
                try (OutputStream out = new FileOutputStream(previewFile(context, key))) {
                    preview.compress(Bitmap.CompressFormat.JPEG, 88, out);
                }
                if (!copy.renameTo(sourceFile(context, key))) {
                    throw new IOException("Unable to keep the wallpaper");
                }
                entry = new Entry(key, crops);
            }
            save(context, withFirst(state.entries, entry), id, true);
        } finally {
            copy.delete();
        }
    }

    private static void clearCurrent(Context context, State state)
            throws IOException, JSONException {
        if (state.firstIsCurrent) {
            save(context, state.entries, 0, false);
        }
    }

    private static List<Entry> withFirst(List<Entry> entries, Entry first) {
        List<Entry> result = new ArrayList<>(entries.size() + 1);
        result.add(first);
        for (Entry entry : entries) {
            if (!entry.mKey.equals(first.mKey)) {
                result.add(entry);
            }
        }
        return result;
    }

    private static void save(Context context, List<Entry> entries, int wallpaperId,
            boolean firstIsCurrent) throws IOException, JSONException {
        List<Entry> kept = new ArrayList<>(
                entries.subList(0, Math.min(MAX_ENTRIES, entries.size())));
        JSONArray items = new JSONArray();
        for (Entry entry : kept) {
            items.put(new JSONObject().put("key", entry.mKey).put("crops", entry.mCrops));
        }
        JSONObject index = new JSONObject()
                .put("id", wallpaperId)
                .put("current", firstIsCurrent)
                .put("items", items);

        AtomicFile file = indexFile(context);
        FileOutputStream out = file.startWrite();
        try {
            out.write(index.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(out);
        } catch (IOException e) {
            file.failWrite(out);
            throw e;
        }
        sState = new State(Collections.unmodifiableList(kept), wallpaperId, firstIsCurrent);

        for (Entry entry : entries.subList(kept.size(), entries.size())) {
            sourceFile(context, entry.mKey).delete();
            previewFile(context, entry.mKey).delete();
        }
    }

    private static State readIndex(Context context) {
        AtomicFile file = indexFile(context);
        if (!file.getBaseFile().exists()) {
            return State.EMPTY;
        }
        try {
            JSONObject index = new JSONObject(
                    new String(file.readFully(), StandardCharsets.UTF_8));
            JSONArray items = index.getJSONArray("items");
            List<Entry> entries = new ArrayList<>();
            boolean firstExists = false;
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                String key = item.getString("key");
                if (sourceFile(context, key).exists() && previewFile(context, key).exists()) {
                    entries.add(new Entry(key, item.getString("crops")));
                    firstExists |= i == 0;
                }
            }
            return new State(Collections.unmodifiableList(entries), index.getInt("id"),
                    firstExists && index.getBoolean("current"));
        } catch (IOException | JSONException e) {
            Log.e(TAG, "Unable to read the wallpapers", e);
            return State.EMPTY;
        }
    }

    private static void copyFile(FileDescriptor source, File target, MessageDigest digest)
            throws IOException {
        try (InputStream in = new FileInputStream(source);
                OutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = in.read(buffer)) > 0) {
                digest.update(buffer, 0, count);
                out.write(buffer, 0, count);
            }
        }
    }

    @Nullable
    private static Bitmap decodePreview(FileDescriptor file) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFileDescriptor(file, null, options);
        int size = Math.min(options.outWidth, options.outHeight);
        int sample = 1;
        while (size / (sample * 2) >= PREVIEW_MIN_SIZE) {
            sample *= 2;
        }
        options.inJustDecodeBounds = false;
        options.inSampleSize = sample;
        return BitmapFactory.decodeFileDescriptor(file, null, options);
    }

    private static String encodeCrops(SparseArray<Rect> crops) throws JSONException {
        JSONObject json = new JSONObject();
        for (int i = 0; i < crops.size(); i++) {
            json.put(Integer.toString(crops.keyAt(i)), crops.valueAt(i).flattenToString());
        }
        return json.toString();
    }

    private static SparseArray<Rect> decodeCrops(String value) throws JSONException {
        SparseArray<Rect> crops = new SparseArray<>();
        JSONObject json = new JSONObject(value);
        for (Iterator<String> keys = json.keys(); keys.hasNext(); ) {
            String key = keys.next();
            Rect crop = Rect.unflattenFromString(json.getString(key));
            if (crop != null && !crop.isEmpty()) {
                crops.put(Integer.parseInt(key), crop);
            }
        }
        return crops;
    }

    private static String toHex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            result.append(Character.forDigit((b >> 4) & 0xF, 16));
            result.append(Character.forDigit(b & 0xF, 16));
        }
        return result.toString();
    }

    private static boolean isUnlocked(Context context) {
        return context.getSystemService(UserManager.class).isUserUnlocked();
    }

    private static File directory(Context context) {
        return new File(context.getFilesDir(), "wallpapers");
    }

    private static AtomicFile indexFile(Context context) {
        return new AtomicFile(new File(directory(context), "index.json"));
    }

    private static File sourceFile(Context context, String key) {
        return new File(directory(context), key);
    }

    private static File previewFile(Context context, String key) {
        return new File(directory(context), key + ".jpg");
    }
}
