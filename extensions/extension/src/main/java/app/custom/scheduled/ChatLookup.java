package app.custom.scheduled;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;
import android.widget.ImageView;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 100% Offline local cache & SQLite reader for Messenger conversations:
 * - Always prefers custom nickname (custom_name / nickname) over original contact/thread name.
 * - Loads local avatar bitmaps from Messenger's disk cache or SQLite blobs into a bounded LruCache.
 * - Never performs any network request.
 */
final class ChatLookup {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int AVATAR_CACHE_KB = 4 * 1024;

    private static final LruCache<String, Bitmap> AVATAR_CACHE = new LruCache<String, Bitmap>(AVATAR_CACHE_KB) {
        @Override protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount() / 1024;
        }
    };

    private static final Map<String, String> NICKNAME_CACHE = new HashMap<>();

    static final class ChatTarget {
        final String thread;
        final String originalName;
        final String nickname;
        final boolean isGroup;

        ChatTarget(String thread, String originalName, String nickname, boolean isGroup) {
            this.thread = thread == null ? "" : thread;
            this.originalName = originalName == null ? "" : originalName.trim();
            this.nickname = nickname == null ? "" : nickname.trim();
            this.isGroup = isGroup;
        }

        String displayName() {
            if (!nickname.isEmpty()) return nickname;
            if (!originalName.isEmpty()) return originalName;
            return thread;
        }

        boolean hasNicknameOverride() {
            return !nickname.isEmpty() && !originalName.isEmpty() && !nickname.equals(originalName);
        }
    }

    private ChatLookup() {}

    /** Resolves nickname first from local cache / DB, falling back to fallbackName. */
    static String resolvePreferredName(Context context, String threadKey, String fallbackName) {
        if (threadKey == null || threadKey.isEmpty()) return fallbackName == null ? "" : fallbackName;
        synchronized (NICKNAME_CACHE) {
            String cached = NICKNAME_CACHE.get(threadKey);
            if (cached != null && !cached.isEmpty()) return cached;
        }
        String localNickname = queryNicknameOffline(context, threadKey);
        if (localNickname != null && !localNickname.trim().isEmpty()) {
            synchronized (NICKNAME_CACHE) {
                NICKNAME_CACHE.put(threadKey, localNickname.trim());
            }
            return localNickname.trim();
        }
        return fallbackName == null ? "" : fallbackName;
    }

    /** Loads all local threads/contacts off the main thread for the Menu tab multi-select picker. */
    static void loadLocalChatsAsync(Context context, Consumer<List<ChatTarget>> onLoaded) {
        ScheduledMessages.ioExecutor.execute(() -> {
            List<ChatTarget> targets = loadLocalChatsOffline(context);
            if (onLoaded != null) MAIN.post(() -> onLoaded.accept(targets));
        });
    }

    /** Asynchronously decodes a local cached avatar bitmap and applies it if the ImageView matches tag. */
    static void loadAvatarAsync(Context context, String avatarKey, String displayName, ImageView targetView, int sizeDp) {
        if (targetView == null || avatarKey == null || avatarKey.isEmpty()) return;
        final String viewTag = avatarKey + ":" + sizeDp;
        targetView.setTag(android.R.id.icon, viewTag);

        Bitmap cached = AVATAR_CACHE.get(avatarKey);
        if (cached != null && !cached.isRecycled()) {
            targetView.setImageBitmap(cached);
            return;
        }

        ScheduledMessages.ioExecutor.execute(() -> {
            Bitmap loaded = findLocalAvatarBitmap(context, avatarKey);
            if (loaded != null) {
                AVATAR_CACHE.put(avatarKey, loaded);
                MAIN.post(() -> {
                    Object current = targetView.getTag(android.R.id.icon);
                    if (viewTag.equals(current)) {
                        targetView.setImageBitmap(loaded);
                    }
                });
            }
        });
    }

    private static List<ChatTarget> loadLocalChatsOffline(Context context) {
        Map<String, ChatTarget> unique = new LinkedHashMap<>();
        try {
            File dbDir = context.getDatabasePath(ScheduledMessages.KEY).getParentFile();
            if (dbDir == null || !dbDir.isDirectory()) return new ArrayList<>();
            File[] files = dbDir.listFiles();
            if (files == null) return new ArrayList<>();

            for (File file : files) {
                String n = file.getName();
                if (n.endsWith("-wal") || n.endsWith("-shm") || n.endsWith("-journal")) continue;
                if (n.startsWith("threads_db")) {
                    readThreadsDb(file, unique);
                } else if (n.startsWith("msys_database_")) {
                    readMsysDb(file, unique);
                }
            }
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Offline chat list read failed", error);
        }
        synchronized (NICKNAME_CACHE) {
            for (ChatTarget t : unique.values()) {
                if (!t.nickname.isEmpty()) NICKNAME_CACHE.put(t.thread, t.nickname);
            }
        }
        return new ArrayList<>(unique.values());
    }

    private static void readThreadsDb(File dbFile, Map<String, ChatTarget> out) {
        SQLiteDatabase db = null;
        Cursor cursor = null;
        try {
            db = SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
            cursor = db.rawQuery(
                "SELECT thread_key, name, custom_name FROM threads WHERE thread_key IS NOT NULL LIMIT 300",
                null
            );
            while (cursor.moveToNext()) {
                String threadKey = cursor.getString(0);
                String name = cursor.getString(1);
                String customName = cursor.getString(2);
                if (threadKey == null || threadKey.trim().isEmpty()) continue;
                boolean isGroup = threadKey.startsWith("GROUP:") || threadKey.startsWith("ADVANCED_CRYPTO_GROUP:");
                out.put(threadKey, new ChatTarget(threadKey, name, customName, isGroup));
            }
        } catch (Throwable ignored) {
            // Schema varies across Messenger builds; safely skip mismatched tables.
        } finally {
            closeQuietly(cursor);
            closeQuietly(db);
        }
    }

    private static void readMsysDb(File dbFile, Map<String, ChatTarget> out) {
        SQLiteDatabase db = null;
        Cursor cursor = null;
        try {
            db = SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
            // MSYS threads table stores thread_key, thread_name, and optional nickname/custom_name columns.
            cursor = db.rawQuery(
                "SELECT thread_key, thread_name, thread_type FROM threads WHERE thread_key IS NOT NULL LIMIT 300",
                null
            );
            while (cursor.moveToNext()) {
                String threadKey = cursor.getString(0);
                String threadName = cursor.getString(1);
                int threadType = cursor.getInt(2);
                if (threadKey == null || threadKey.trim().isEmpty()) continue;
                boolean isGroup = threadType == 2 || threadKey.startsWith("GROUP:");
                String nick = readMsysNickname(db, threadKey);
                ChatTarget existing = out.get(threadKey);
                if (existing == null || (!nick.isEmpty() && existing.nickname.isEmpty())) {
                    out.put(threadKey, new ChatTarget(threadKey, threadName, nick, isGroup));
                }
            }
        } catch (Throwable ignored) {
        } finally {
            closeQuietly(cursor);
            closeQuietly(db);
        }
    }

    private static String readMsysNickname(SQLiteDatabase db, String threadKey) {
        Cursor c = null;
        try {
            c = db.rawQuery(
                "SELECT nickname FROM participants WHERE thread_key = ? AND nickname IS NOT NULL AND nickname != '' LIMIT 1",
                new String[]{threadKey}
            );
            if (c.moveToFirst()) {
                String v = c.getString(0);
                return v == null ? "" : v.trim();
            }
        } catch (Throwable ignored) {
        } finally {
            closeQuietly(c);
        }
        return "";
    }

    private static String queryNicknameOffline(Context context, String threadKey) {
        try {
            File dbDir = context.getDatabasePath(ScheduledMessages.KEY).getParentFile();
            if (dbDir == null || !dbDir.isDirectory()) return null;
            File[] files = dbDir.listFiles();
            if (files == null) return null;
            for (File file : files) {
                String n = file.getName();
                if (n.endsWith("-wal") || n.endsWith("-shm") || n.endsWith("-journal")) continue;
                if (!n.startsWith("threads_db") && !n.startsWith("msys_database_")) continue;
                SQLiteDatabase db = null;
                Cursor c = null;
                try {
                    db = SQLiteDatabase.openDatabase(file.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
                    String sql = n.startsWith("threads_db")
                        ? "SELECT custom_name FROM threads WHERE thread_key = ? LIMIT 1"
                        : "SELECT nickname FROM participants WHERE thread_key = ? AND nickname IS NOT NULL LIMIT 1";
                    c = db.rawQuery(sql, new String[]{threadKey});
                    if (c.moveToFirst()) {
                        String val = c.getString(0);
                        if (val != null && !val.trim().isEmpty()) return val.trim();
                    }
                } catch (Throwable ignored) {
                } finally {
                    closeQuietly(c);
                    closeQuietly(db);
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /** Looks for a cached local avatar image file matching threadKey or its numeric FBID. */
    private static Bitmap findLocalAvatarBitmap(Context context, String threadKey) {
        String numericId = extractNumericId(threadKey);
        File[] searchRoots = new File[]{
            new File(context.getCacheDir(), "image_cache"),
            new File(context.getCacheDir(), "avatar_cache"),
            new File(context.getFilesDir(), "avatars"),
            context.getCacheDir()
        };
        for (File root : searchRoots) {
            if (root == null || !root.isDirectory()) continue;
            File hit = findMatchingImageFile(root, numericId, 0);
            if (hit != null) {
                Bitmap decoded = decodeBounded(hit, 128);
                if (decoded != null) return decoded;
            }
        }
        return null;
    }

    private static File findMatchingImageFile(File dir, String key, int depth) {
        if (depth > 2 || key.isEmpty()) return null;
        File[] children = dir.listFiles();
        if (children == null) return null;
        for (File f : children) {
            if (f.isDirectory()) {
                File nested = findMatchingImageFile(f, key, depth + 1);
                if (nested != null) return nested;
            } else if (f.length() > 256 && f.getName().contains(key)) {
                return f;
            }
        }
        return null;
    }

    private static Bitmap decodeBounded(File file, int maxPx) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int sample = 1;
            while (bounds.outWidth / sample > maxPx * 2 || bounds.outHeight / sample > maxPx * 2) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String extractNumericId(String threadKey) {
        if (threadKey == null) return "";
        int colon = threadKey.lastIndexOf(':');
        String tail = colon >= 0 ? threadKey.substring(colon + 1) : threadKey;
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < tail.length(); i++) {
            char c = tail.charAt(i);
            if (c >= '0' && c <= '9') digits.append(c);
        }
        return digits.toString();
    }

    private static void closeQuietly(Cursor c) {
        if (c != null) {
            try { c.close(); } catch (Throwable ignored) {}
        }
    }

    private static void closeQuietly(SQLiteDatabase db) {
        if (db != null) {
            try { db.close(); } catch (Throwable ignored) {}
        }
    }
}
