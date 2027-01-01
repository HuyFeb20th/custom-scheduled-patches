package app.custom.scheduled;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Custom Scheduled Messages — ported 100% from sysadmindoc/hushmessenger ScheduledMessages.java.
 *
 * Kept intact:
 * - SOONEST_MS = 60_000L, LATE_MS = 60 * 60_000L, WAIT_NS = 8s, MAX_LENGTH = 2000
 * - THREAD_EXTRA = "thread_key_string", BOOT_COMPLETED, MY_PACKAGE_REPLACED, armInProcess fallback
 * - Account separation via currentUser(Context)
 * - ZERO sent history: due messages are removed & committed BEFORE sending; only waiting or missed remain
 *
 * Requested changes & optimizations:
 * 1. MAX_WAITING increased from 50 to 500
 * 2. Isolated package, SharedPreferences file, SAVED key, ROW_ID, ACTION, ADDRESS URI (no Hush conflict)
 * 3. Background Executor (ioExecutor) for JSON read()/write() + lightweight memory snapshot cache
 * 4. update() method for editing waiting or missed messages and re-arming the alarm
 * 5. addBatch() for multi-recipient scheduling from the Tab Menu button
 * 6. Offline nickname priority & local avatar path metadata attached to Waiting items
 */
public final class ScheduledMessages {
    static final String LOG_TAG = "CustomScheduled";
    static final String KEY = "custom_scheduled_messages";
    static final String PREFS_NAME = "custom_scheduled_prefs";
    /** "CS" and a 1 — distinct from HushMessenger's "HU" + 5 (0x48550005). */
    static final int ROW_ID = 0x43530001;
    static final String ROW_NAME = "custom_schedule_message";
    /** Every waiting message, every account's, as one JSON list (separate from Hush's key). */
    static final String SAVED = "custom_scheduled_messages_waiting";
    /**
     * A message this late isn't sent: the phone was off, or Messenger was force stopped and its alarm went with it.
     * It stays on the list as missed, so nothing goes out hours after it made sense.
     */
    static final long LATE_MS = 60L * 60_000L;
    /** The soonest a new message can be due, so one can't come due while its sheet is still closing. */
    static final long SOONEST_MS = 60_000L;
    static final int MAX_LENGTH = 2000;
    /** Waiting messages per account (raised from 50 to 500). */
    static final int MAX_WAITING = 500;
    /** The extra the reply reads the chat from, a thread key's text. The patch checks the reply reads this one. */
    static final String THREAD_EXTRA = "thread_key_string";
    /** The reply reads its intent's address before anything else, so the intent carries one that names nothing. */
    static final Uri ADDRESS = Uri.parse("customscheduled://scheduled");
    static final String ACTION = "app.custom.scheduled.ACTION_SEND";
    /** Distinct Intent extras so Hush's SettingsActivity never intercepts our sheet. */
    static final String OPEN_EXTRA = "custom_schedule_thread";
    static final String NAME_EXTRA = "custom_schedule_name";
    static final String MULTI_EXTRA = "custom_schedule_multi";
    static final String EDIT_EXTRA = "custom_schedule_edit_id";
    /** How long the sends of one alarm wait on Messenger, inside the 10 seconds Android gives a broadcast. */
    static final long WAIT_NS = TimeUnit.SECONDS.toNanos(8);
    private static final int REQUEST = ROW_ID;
    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    interface Sender {
        Object send(Context context, Intent reply, String text);
    }

    static volatile Context appContext;
    static volatile SharedPreferences preferences;
    static volatile Sender sender = ScheduledMessages::nativeSendText;
    static volatile BooleanSupplier ready = ScheduledMessages::nativeSendsReady;
    static volatile LongSupplier clock = System::currentTimeMillis;

    /** One send at a time, off the main thread: the reply builds the message and reads Messenger's database. */
    static volatile Executor worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "CustomScheduledSend");
        thread.setDaemon(true);
        return thread;
    });

    /** Dedicated background thread for JSON read()/write() so 500 waiting messages never stall the UI thread. */
    static volatile Executor ioExecutor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "CustomScheduledIO");
        thread.setDaemon(true);
        return thread;
    });

    /** Live Messenger notification reply handler instance captured at runtime (avoids broken DI no-arg constructors). */
    private static volatile java.lang.ref.WeakReference<Object> liveReplyTarget =
        new java.lang.ref.WeakReference<>(null);

    /** In-memory snapshot to eliminate repeated JSON parsing on UI thread redraws. */
    private static List<Waiting> memoryCache;
    /** The alarm that lives only as long as Messenger's process, for an install without the receiver. */
    private static AlarmManager.OnAlarmListener inProcess;

    private ScheduledMessages() {}

    static void ensureInitialized(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        appContext = app;
        if (preferences == null) {
            synchronized (LOCK) {
                if (preferences == null) {
                    preferences = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                }
            }
        }
    }

    static void resetForTests() {
        synchronized (LOCK) {
            inProcess = null;
            memoryCache = null;
            liveReplyTarget = new java.lang.ref.WeakReference<>(null);
        }
    }

    /** Called by the bytecode hook inside Messenger's non-static notification reply handler to keep a live instance. */
    public static void captureReplyTarget(Object instance) {
        if (instance == null) return;
        liveReplyTarget = new java.lang.ref.WeakReference<>(instance);
    }

    /** Rewritten at patch time by CustomScheduledPatch.kt to return true once wired. */
    static boolean nativeSendsReady() {
        return false;
    }

    /** Rewritten at patch time by CustomScheduledPatch.kt to call Messenger's reply sender. */
    static Object nativeSendText(Context context, Intent reply, String text) {
        return dispatchViaReplyService(context, reply, text);
    }

    /** Rewritten at patch time by CustomScheduledPatch.kt with "Lowner;|name|params|ret". */
    static String replyRouteSpec() {
        return "";
    }

    /**
     * Dispatches scheduled reply text through Messenger's notification reply sender (direct static call
     * or live captured instance for DI-injected Messenger 591.x classes), populating RemoteInput extras.
     */
    static Object dispatchViaReplyService(Context context, Intent reply, String text) {
        try {
            if (reply != null && text != null) {
                reply.putExtra(Intent.EXTRA_TEXT, text);
                reply.putExtra("reply_text", text);
                reply.putExtra("direct_reply", text);
                try {
                    android.os.Bundle remoteBundle = new android.os.Bundle();
                    remoteBundle.putCharSequence("direct_reply", text);
                    remoteBundle.putCharSequence("voice_reply", text);
                    remoteBundle.putCharSequence("reply_text", text);
                    remoteBundle.putCharSequence(Intent.EXTRA_TEXT, text);
                    android.app.RemoteInput[] inputs = new android.app.RemoteInput[]{
                        new android.app.RemoteInput.Builder("direct_reply").build(),
                        new android.app.RemoteInput.Builder("voice_reply").build(),
                        new android.app.RemoteInput.Builder("reply_text").build()
                    };
                    android.app.RemoteInput.addResultsToIntent(inputs, reply, remoteBundle);
                } catch (Throwable ignored) {}
            }
            String spec = replyRouteSpec();
            if (spec == null || spec.isEmpty()) return null;
            String[] parts = spec.split("\\|");
            if (parts.length < 4) return null;
            String className = parts[0].substring(1, parts[0].length() - 1).replace('/', '.');
            String methodName = parts[1];
            String paramDesc = parts[2];
            ClassLoader cl = context.getClassLoader();
            Class<?> owner = Class.forName(className, true, cl);
            List<String> descriptors = parseParamDescriptors(paramDesc);
            Class<?>[] paramTypes = new Class<?>[descriptors.size()];
            Object[] args = new Object[descriptors.size()];
            for (int i = 0; i < descriptors.size(); i++) {
                String d = descriptors.get(i);
                paramTypes[i] = resolveDescriptorClass(d, cl);
                if ("Landroid/content/Context;".equals(d)) args[i] = context;
                else if ("Landroid/content/Intent;".equals(d)) args[i] = reply;
                else if ("Ljava/lang/String;".equals(d) || "Ljava/lang/CharSequence;".equals(d)) args[i] = text;
                else args[i] = defaultArgForDescriptor(d);
            }
            Method target = owner.getDeclaredMethod(methodName, paramTypes);
            target.setAccessible(true);
            Object instance = null;
            if (!java.lang.reflect.Modifier.isStatic(target.getModifiers())) {
                Object captured = liveReplyTarget.get();
                if (captured != null && owner.isInstance(captured)) {
                    instance = captured;
                } else {
                    instance = tryNewReplyInstance(owner, context);
                }
                if (instance == null) {
                    Log.w(LOG_TAG, "No live instance available for reply target " + owner.getName());
                    return null;
                }
            }
            Object result = target.invoke(instance, args);
            return result != null ? result : Boolean.TRUE;
        } catch (Throwable error) {
            Log.e(LOG_TAG, "dispatchViaReplyService failed", error);
            return null;
        }
    }

    private static List<String> parseParamDescriptors(String desc) {
        List<String> list = new ArrayList<>();
        if (desc == null) return list;
        int i = 0;
        while (i < desc.length()) {
            int start = i;
            while (i < desc.length() && desc.charAt(i) == '[') i++;
            if (i >= desc.length()) break;
            if (desc.charAt(i) == 'L') {
                int semi = desc.indexOf(';', i);
                if (semi < 0) break;
                i = semi + 1;
            } else {
                i++;
            }
            list.add(desc.substring(start, i));
        }
        return list;
    }

    private static Class<?> resolveDescriptorClass(String d, ClassLoader cl) throws ClassNotFoundException {
        if ("Z".equals(d)) return boolean.class;
        if ("B".equals(d)) return byte.class;
        if ("S".equals(d)) return short.class;
        if ("C".equals(d)) return char.class;
        if ("I".equals(d)) return int.class;
        if ("J".equals(d)) return long.class;
        if ("F".equals(d)) return float.class;
        if ("D".equals(d)) return double.class;
        if (d.startsWith("L") && d.endsWith(";")) {
            return Class.forName(d.substring(1, d.length() - 1).replace('/', '.'), false, cl);
        }
        return Class.forName(d.replace('/', '.'), false, cl);
    }

    private static Object defaultArgForDescriptor(String d) {
        if ("Z".equals(d)) return Boolean.FALSE;
        if ("B".equals(d)) return (byte) 0;
        if ("S".equals(d)) return (short) 0;
        if ("C".equals(d)) return (char) 0;
        if ("I".equals(d)) return 0;
        if ("J".equals(d)) return 0L;
        if ("F".equals(d)) return 0f;
        if ("D".equals(d)) return 0d;
        return null;
    }

    private static Object tryNewReplyInstance(Class<?> owner, Context context) {
        try {
            java.lang.reflect.Constructor<?> ctor = owner.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object obj = ctor.newInstance();
            if (obj instanceof android.app.Service) {
                Method attach = android.content.ContextWrapper.class.getDeclaredMethod("attachBaseContext", Context.class);
                attach.setAccessible(true);
                attach.invoke(obj, context.getApplicationContext() != null ? context.getApplicationContext() : context);
            }
            return obj;
        } catch (Throwable error) {
            Log.w(LOG_TAG, "Cannot instantiate reply target " + owner.getName(), error);
            return null;
        }
    }

    /** One waiting message. Missed means its time came and it couldn't go out, so Edit or Remove is left. */
    static final class Waiting {
        final String id, user, thread, name, text, avatarKey;
        final long at;
        final boolean missed;

        Waiting(String id, String user, String thread, String name, String text, long at, boolean missed) {
            this(id, user, thread, name, text, at, missed, thread);
        }

        Waiting(String id, String user, String thread, String name, String text, long at, boolean missed, String avatarKey) {
            this.id = id;
            this.user = user;
            this.thread = thread;
            this.name = name;
            this.text = text;
            this.at = at;
            this.missed = missed;
            this.avatarKey = avatarKey == null ? thread : avatarKey;
        }

        Waiting missed() {
            return new Waiting(id, user, thread, name, text, at, true, avatarKey);
        }

        Waiting edited(String newThread, String newName, String newText, long newAt) {
            return new Waiting(id, user, newThread, newName, newText, newAt, false, newThread);
        }

        JSONObject json() throws JSONException {
            return new JSONObject()
                .put("id", id)
                .put("user", user)
                .put("thread", thread)
                .put("name", name)
                .put("text", text)
                .put("at", at)
                .put("missed", missed)
                .put("avatar", avatarKey);
        }

        static Waiting of(JSONObject saved) {
            String id = saved.optString("id"), user = saved.optString("user"), thread = saved.optString("thread");
            String text = saved.optString("text");
            long at = saved.optLong("at", 0);
            if (id.isEmpty() || user.isEmpty() || thread.isEmpty() || text.trim().isEmpty() || at <= 0) return null;
            String avatar = saved.optString("avatar", thread);
            return new Waiting(id, user, thread, saved.optString("name"), text, at, saved.optBoolean("missed"), avatar);
        }
    }

    /** Result of a multi-recipient batch save from the Tab Menu. */
    static final class BatchResult {
        final int addedCount;
        final int skippedCount;
        final String errorKey;

        BatchResult(int addedCount, int skippedCount, String errorKey) {
            this.addedCount = addedCount;
            this.skippedCount = skippedCount;
            this.errorKey = errorKey;
        }
    }

    /** Whether this build's patch filled in the send. */
    static boolean ready() {
        try {
            return ready.getAsBoolean();
        } catch (RuntimeException | LinkageError error) {
            return false;
        }
    }

    /**
     * Resolves the currently signed-in Messenger user ID strictly offline from local DB filenames
     * (matching LocalSearchStore.currentUser convention without depending on HushMessenger classes).
     */
    static String currentUser(Context context) {
        if (context == null) return null;
        ensureInitialized(context);
        try {
            File dbDir = context.getDatabasePath(KEY).getParentFile();
            if (dbDir != null && dbDir.isDirectory()) {
                File[] files = dbDir.listFiles();
                String latestUser = null;
                long latestMod = -1L;
                if (files != null) {
                    for (File file : files) {
                        String n = file.getName();
                        // Messenger MSYS databases embed the active numeric UID, e.g. msys_database_1000123456789
                        if (n.startsWith("msys_database_") && !n.endsWith("-wal") && !n.endsWith("-shm") && !n.endsWith("-journal")) {
                            String candidate = n.substring("msys_database_".length());
                            int dot = candidate.indexOf('.');
                            if (dot > 0) candidate = candidate.substring(0, dot);
                            if (isDigits(candidate) && file.lastModified() >= latestMod) {
                                latestMod = file.lastModified();
                                latestUser = candidate;
                            }
                        }
                    }
                }
                if (latestUser != null) return latestUser;
            }
            // Fallback: check Messenger's logged-in auth SharedPreferences if readable locally.
            SharedPreferences auth = context.getSharedPreferences("logged_in_user_prefs", Context.MODE_PRIVATE);
            String uid = auth.getString("user_id", null);
            if (uid != null && !uid.trim().isEmpty()) return uid.trim();
        } catch (Throwable error) {
            Log.w(LOG_TAG, "currentUser lookup fallback", error);
        }
        return "default_local_user";
    }

    private static boolean isDigits(String value) {
        if (value == null || value.isEmpty()) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    /**
     * Saves a message for [thread] at [at] and arms the alarm.
     * Returns null when saved, or the text key of why not.
     */
    static String add(Context context, String thread, String name, String text, long at) {
        ensureInitialized(context);
        if (text == null || text.trim().isEmpty()) return "scheduled_messages_no_text";
        if (at < clock.getAsLong() + SOONEST_MS) return "scheduled_messages_too_soon";
        String user = currentUser(context);
        if (user == null || thread == null || thread.isEmpty() || preferences == null) return "scheduled_messages_failed";
        String resolvedName = ChatLookup.resolvePreferredName(context, thread, name);
        synchronized (LOCK) {
            List<Waiting> all = readLocked();
            int mine = 0;
            for (Waiting waiting : all) if (waiting.user.equals(user)) mine++;
            if (mine >= MAX_WAITING) return "scheduled_messages_full";
            String clipped = text.length() > MAX_LENGTH ? text.substring(0, MAX_LENGTH) : text;
            all.add(new Waiting(UUID.randomUUID().toString(), user, thread, resolvedName, clipped, at, false, thread));
            if (!writeLocked(all)) return "scheduled_messages_failed";
        }
        arm(context);
        return null;
    }

    /** Background wrapper for add() so the UI thread never blocks on JSON commit(). */
    static void addAsync(Context context, String thread, String name, String text, long at, Consumer<String> onDone) {
        ioExecutor.execute(() -> {
            String err = add(context, thread, name, text, at);
            if (onDone != null) MAIN.post(() -> onDone.accept(err));
        });
    }

    /**
     * Multi-recipient batch save (used ONLY when opening from Tab Menu).
     * Creates one individual Waiting record per selected chat/group and arms the alarm once.
     */
    static BatchResult addBatch(Context context, List<ChatLookup.ChatTarget> targets, String text, long at) {
        ensureInitialized(context);
        if (text == null || text.trim().isEmpty()) return new BatchResult(0, 0, "scheduled_messages_no_text");
        if (at < clock.getAsLong() + SOONEST_MS) return new BatchResult(0, 0, "scheduled_messages_too_soon");
        if (targets == null || targets.isEmpty()) return new BatchResult(0, 0, "scheduled_messages_no_target");
        String user = currentUser(context);
        if (user == null || preferences == null) return new BatchResult(0, 0, "scheduled_messages_failed");

        String clipped = text.length() > MAX_LENGTH ? text.substring(0, MAX_LENGTH) : text;
        int added = 0;
        int skipped = 0;
        synchronized (LOCK) {
            List<Waiting> all = readLocked();
            int mine = 0;
            for (Waiting waiting : all) if (waiting.user.equals(user)) mine++;
            for (ChatLookup.ChatTarget target : targets) {
                if (target == null || target.thread == null || target.thread.isEmpty()) {
                    skipped++;
                    continue;
                }
                if (mine >= MAX_WAITING) {
                    skipped++;
                    continue;
                }
                String displayName = ChatLookup.resolvePreferredName(context, target.thread, target.displayName());
                all.add(new Waiting(UUID.randomUUID().toString(), user, target.thread, displayName, clipped, at, false, target.thread));
                mine++;
                added++;
            }
            if (added == 0) {
                return new BatchResult(0, skipped, "scheduled_messages_full");
            }
            if (!writeLocked(all)) {
                return new BatchResult(0, skipped, "scheduled_messages_failed");
            }
        }
        arm(context);
        return new BatchResult(added, skipped, null);
    }

    static void addBatchAsync(Context context, List<ChatLookup.ChatTarget> targets, String text, long at, Consumer<BatchResult> onDone) {
        ioExecutor.execute(() -> {
            BatchResult result = addBatch(context, targets, text, at);
            if (onDone != null) MAIN.post(() -> onDone.accept(result));
        });
    }

    /**
     * Updates an existing waiting (or missed) message in place, clears missed state,
     * commits to storage, and re-arms the alarm.
     */
    static String update(Context context, String id, String thread, String name, String text, long at) {
        ensureInitialized(context);
        if (id == null || id.isEmpty()) return "scheduled_messages_failed";
        if (text == null || text.trim().isEmpty()) return "scheduled_messages_no_text";
        if (at < clock.getAsLong() + SOONEST_MS) return "scheduled_messages_too_soon";
        String user = currentUser(context);
        if (user == null || thread == null || thread.isEmpty() || preferences == null) return "scheduled_messages_failed";
        String resolvedName = ChatLookup.resolvePreferredName(context, thread, name);
        String clipped = text.length() > MAX_LENGTH ? text.substring(0, MAX_LENGTH) : text;
        synchronized (LOCK) {
            List<Waiting> all = readLocked();
            boolean found = false;
            for (int i = 0; i < all.size(); i++) {
                Waiting existing = all.get(i);
                if (existing.id.equals(id) && existing.user.equals(user)) {
                    all.set(i, existing.edited(thread, resolvedName, clipped, at));
                    found = true;
                    break;
                }
            }
            if (!found) return "scheduled_messages_edit_missing";
            if (!writeLocked(all)) return "scheduled_messages_failed";
        }
        arm(context);
        return null;
    }

    static void updateAsync(Context context, String id, String thread, String name, String text, long at, Consumer<String> onDone) {
        ioExecutor.execute(() -> {
            String err = update(context, id, thread, name, text, at);
            if (onDone != null) MAIN.post(() -> onDone.accept(err));
        });
    }

    /** This account's waiting messages, soonest first. */
    static List<Waiting> list(Context context) {
        ensureInitialized(context);
        String user = currentUser(context);
        List<Waiting> mine = new ArrayList<>();
        if (user == null) return mine;
        synchronized (LOCK) {
            for (Waiting waiting : readLocked()) {
                if (waiting.user.equals(user)) mine.add(waiting);
            }
        }
        mine.sort(Comparator.comparingLong(waiting -> waiting.at));
        return mine;
    }

    /** Smooth async loader for ScheduledMessagesRow: reads JSON off main thread, refreshes nicknames offline. */
    static void listAsync(Context context, Consumer<List<Waiting>> onLoaded) {
        ioExecutor.execute(() -> {
            List<Waiting> raw = list(context);
            List<Waiting> enriched = new ArrayList<>(raw.size());
            for (Waiting item : raw) {
                String preferred = ChatLookup.resolvePreferredName(context, item.thread, item.name);
                if (!preferred.equals(item.name)) {
                    enriched.add(new Waiting(item.id, item.user, item.thread, preferred, item.text, item.at, item.missed, item.avatarKey));
                } else {
                    enriched.add(item);
                }
            }
            if (onLoaded != null) MAIN.post(() -> onLoaded.accept(enriched));
        });
    }

    /** Settings' Cancel and Remove. */
    static boolean cancel(Context context, String id) {
        ensureInitialized(context);
        boolean removed;
        synchronized (LOCK) {
            List<Waiting> all = readLocked();
            removed = all.removeIf(waiting -> waiting.id.equals(id)) && writeLocked(all);
        }
        if (removed) arm(context);
        return removed;
    }

    static void cancelAsync(Context context, String id, Consumer<Boolean> onDone) {
        ioExecutor.execute(() -> {
            boolean done = cancel(context, id);
            if (onDone != null) MAIN.post(() -> onDone.accept(done));
        });
    }

    /** Reads waiting list with memory cache to avoid blocking UI when holding up to 500 entries. */
    private static List<Waiting> readLocked() {
        if (memoryCache != null) return new ArrayList<>(memoryCache);
        List<Waiting> all = new ArrayList<>();
        SharedPreferences prefs = preferences;
        if (prefs == null) return all;
        try {
            JSONArray saved = new JSONArray(prefs.getString(SAVED, "[]"));
            for (int i = 0; i < saved.length(); i++) {
                JSONObject entry = saved.optJSONObject(i);
                Waiting waiting = entry == null ? null : Waiting.of(entry);
                if (waiting != null) all.add(waiting);
            }
        } catch (JSONException broken) {
            Log.w(LOG_TAG, "custom_scheduled_messages: the waiting list couldn't be read", broken);
        }
        memoryCache = new ArrayList<>(all);
        return all;
    }

    private static boolean writeLocked(List<Waiting> all) {
        SharedPreferences prefs = preferences;
        if (prefs == null) return false;
        try {
            JSONArray saved = new JSONArray();
            for (Waiting waiting : all) saved.put(waiting.json());
            // commit, so a message isn't sent twice when Messenger is killed right after a send.
            boolean ok = all.isEmpty()
                ? prefs.edit().remove(SAVED).commit()
                : prefs.edit().putString(SAVED, saved.toString()).commit();
            if (ok) {
                memoryCache = Collections.unmodifiableList(new ArrayList<>(all));
            }
            return ok;
        } catch (JSONException broken) {
            Log.w(LOG_TAG, "custom_scheduled_messages: failed to serialize waiting list", broken);
            return false;
        }
    }

    /** The intent the reply reads: our address, and the chat's thread key text. */
    static Intent replyIntent(String thread) {
        return new Intent().setData(ADDRESS).putExtra(THREAD_EXTRA, thread);
    }

    /** Whether Android lets this app's alarms go off on the exact minute. */
    static boolean exactAlarms(Context context) {
        if (Build.VERSION.SDK_INT < 31) return true;
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        return alarms != null && alarms.canScheduleExactAlarms();
    }

    /** Off the main thread, for Messenger's start. */
    static void armLater(Context context) {
        try {
            ioExecutor.execute(() -> arm(context));
        } catch (RuntimeException rejected) {
            Log.w(LOG_TAG, "Can't arm the custom scheduled message alarm", rejected);
        }
    }

    /**
     * Sets the alarm for the soonest message still waiting, any account's, or takes it down when none is.
     */
    static void arm(Context context) {
        ensureInitialized(context);
        try {
            AlarmManager alarms = context.getSystemService(AlarmManager.class);
            if (alarms == null) return;
            long next = Long.MAX_VALUE;
            synchronized (LOCK) {
                for (Waiting waiting : readLocked()) if (!waiting.missed) next = Math.min(next, waiting.at);
            }
            PendingIntent pending = broadcast(context);
            if (pending == null) {
                armInProcess(context, alarms, next);
                return;
            }
            if (next == Long.MAX_VALUE) alarms.cancel(pending);
            else if (exactAlarms(context)) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending);
            // Without Alarms and reminders, Android can hold it back a few minutes.
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending);
        } catch (RuntimeException error) {
            Log.w(LOG_TAG, "Can't arm the custom scheduled message alarm", error);
        }
    }

    /** The receiver's alarm, or null when this install doesn't declare it, as a Root Mount install keeps the stock manifest. */
    static PendingIntent broadcast(Context context) {
        ComponentName receiver = new ComponentName(context, ScheduledSendReceiver.class);
        try {
            context.getPackageManager().getReceiverInfo(receiver, 0);
        } catch (PackageManager.NameNotFoundException absent) {
            return null;
        }
        Intent intent = new Intent(ACTION).setComponent(receiver);
        return PendingIntent.getBroadcast(context, REQUEST, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static void armInProcess(Context context, AlarmManager alarms, long next) {
        synchronized (LOCK) {
            if (inProcess != null) alarms.cancel(inProcess);
            inProcess = null;
            if (next == Long.MAX_VALUE) return;
            AlarmManager.OnAlarmListener listener = () -> sendLater(context, null);
            inProcess = listener;
            if (exactAlarms(context)) alarms.setExact(AlarmManager.RTC_WAKEUP, next, "CustomScheduledSend", listener, MAIN);
            else alarms.set(AlarmManager.RTC_WAKEUP, next, "CustomScheduledSend", listener, MAIN);
        }
    }

    /** The receiver's broadcast: the alarm sends what's due, and a reboot or an update only arms it again. */
    static void received(Context context, String action, Runnable done) {
        ensureInitialized(context);
        if (ACTION.equals(action)) {
            sendLater(context, done);
            return;
        }
        try {
            armLater(context);
        } finally {
            if (done != null) done.run();
        }
    }

    private static void sendLater(Context context, Runnable done) {
        try {
            worker.execute(() -> {
                try {
                    sendDue(context);
                } finally {
                    if (done != null) done.run();
                }
            });
        } catch (RuntimeException rejected) {
            Log.e(LOG_TAG, "Can't send the custom scheduled message", rejected);
            if (done != null) done.run();
        }
    }

    /**
     * Sends each message whose time came. One that's too late, from another account, or due while unable to send
     * stays on the list as missed. Each is taken off the list BEFORE its send, so a send Messenger dies in the
     * middle of is never sent twice. Sent messages are deleted permanently (no history stored).
     */
    static int sendDue(Context context) {
        ensureInitialized(context);
        List<Waiting> due = new ArrayList<>();
        List<Waiting> missed = new ArrayList<>();
        long now = clock.getAsLong();
        String user = currentUser(context);
        boolean on = ready();
        synchronized (LOCK) {
            List<Waiting> kept = new ArrayList<>();
            for (Waiting waiting : readLocked()) {
                if (waiting.missed || waiting.at > now) kept.add(waiting);
                else if (!on || now - waiting.at > LATE_MS || !waiting.user.equals(user)) kept.add(waiting.missed());
                else due.add(waiting);
            }
            if (!writeLocked(kept)) due.clear();
        }
        int sent = 0;
        long deadline = System.nanoTime() + WAIT_NS;
        for (Waiting waiting : due) {
            boolean out = false;
            try {
                out = settled(sender.send(context, replyIntent(waiting.thread), waiting.text), deadline);
            } catch (Throwable error) {
                Log.e(LOG_TAG, "Can't send the custom scheduled message", error);
            }
            if (out) sent++;
            else missed.add(waiting.missed());
        }
        if (!missed.isEmpty()) {
            synchronized (LOCK) {
                List<Waiting> all = readLocked();
                all.addAll(missed);
                writeLocked(all);
            }
        }
        arm(context);
        return sent;
    }

    /**
     * Whether the reply took the message: its future, waited on until [deadline] so the alarm's broadcast keeps Messenger
     * running while the send goes out. One still going at the deadline counts as sent, since Messenger's own queue
     * finishes it; one that failed counts as missed.
     */
    static boolean settled(Object future, long deadline) throws InterruptedException {
        if (future == null) return false;
        if (!(future instanceof Future)) return true;
        try {
            ((Future<?>) future).get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            return true;
        } catch (TimeoutException running) {
            return true;
        } catch (ExecutionException | CancellationException failed) {
            Log.e(LOG_TAG, "The custom scheduled message didn't send", failed);
            return false;
        }
    }
}
