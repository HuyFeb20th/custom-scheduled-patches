package app.custom.scheduled;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Layout;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import android.widget.TextView;
import android.widget.Toast;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Independent Menu tab, side navigation drawer, chat long-press row,
 * Settings launch guard, and Root Mount / Fullscreen Dialog fallback for cloned Messenger Hush APKs.
 * Aligned with original HushMessenger MenuRows.java, HostScreens.java & ScheduledMessages.java.
 */
public final class ScheduledMenuHook {
    /** Distinct from Hush's "HU" + 5 (0x48550005). "CS" + 1 (chat row) & "CS" + 2 (Menu tab row). */
    public static final int MENU_TAB_ROW_ID = 0x43530002;
    public static final String MENU_ROW_MARKER = "custom_scheduled_menu_row";
    public static final String HOST_SCREEN_EXTRA = "app.custom.scheduled.screen";
    public static final String HOST_SCREEN_VALUE = "custom_scheduled";
    public static final String SCREEN_HOST = "com.facebook.messaging.about.preference.NeueAboutPreferenceActivity";

    private static final IdentityWeakSet OUR_ROWS = new IdentityWeakSet();
    private static final Map<Window, Window.Callback> WRAPPED_PROXIES = Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * Tracks injected row instances strictly by reference identity (==) instead of .equals(),
     * preventing Kotlin data-class collisions with Messenger's real Settings row when both share SettingsFolderKey.
     */
    private static final class IdentityWeakSet {
        private final ArrayList<WeakReference<Object>> refs = new ArrayList<>();

        synchronized void add(Object obj) {
            if (obj == null) return;
            for (int i = refs.size() - 1; i >= 0; i--) {
                Object existing = refs.get(i).get();
                if (existing == null) refs.remove(i);
                else if (existing == obj) return;
            }
            refs.add(new WeakReference<>(obj));
        }

        synchronized boolean contains(Object obj) {
            if (obj == null) return false;
            boolean found = false;
            for (int i = refs.size() - 1; i >= 0; i--) {
                Object existing = refs.get(i).get();
                if (existing == null) refs.remove(i);
                else if (existing == obj) found = true;
            }
            return found;
        }
    }
    private static volatile Application application;
    private static volatile WeakReference<Activity> currentActivityRef = new WeakReference<>(null);
    private static volatile WeakReference<Dialog> activeFallbackDialogRef = new WeakReference<>(null);
    private static volatile boolean initialized;
    private static volatile boolean lifecycleHooked;
    private static volatile boolean menuRowInjected;
    private static volatile long lastOurMenuTapUptimeMs;
    private static volatile String lastLongPressedThreadKey;
    private static volatile String lastLongPressedThreadName;
    private static volatile long lastLongPressedUptimeMs;

    private ScheduledMenuHook() {}

    /** Called from Application.onCreate. Initializes prefs, window touch hook, and alarms in main process only. */
    public static void onApplicationCreated(Application app) {
        if (app == null) return;
        application = app;
        try {
            if (!app.getPackageName().equals(Application.getProcessName())) return;
            ensureLifecycleHooked(app);
            if (initialized) return;
            initialized = true;
            Context appContext = app.getApplicationContext() != null ? app.getApplicationContext() : app;
            ScheduledMessages.ensureInitialized(appContext);
            ScheduledMessages.armLater(appContext);
        } catch (Throwable error) {
            Log.e(ScheduledMessages.LOG_TAG, "Can't initialize custom scheduled messages", error);
        }
    }

    public static Application getApplication() {
        return application;
    }

    /**
     * Root Mount fallback: creates ScheduledActivity inside NeueAboutPreferenceActivity ONLY when
     * our unique extra ("app.custom.scheduled.screen" == "custom_scheduled") is set.
     * Leaves HushMessenger's extra ("app.hushmessenger.screen") completely untouched.
     */
    public static Activity activityForHost(String className, Intent intent) {
        if (intent == null || !SCREEN_HOST.equals(className)) return null;
        try {
            intent.setExtrasClassLoader(ScheduledMenuHook.class.getClassLoader());
            String target = intent.getStringExtra(HOST_SCREEN_EXTRA);
            if (!HOST_SCREEN_VALUE.equals(target)) return null;
            return new ScheduledActivity();
        } catch (RuntimeException error) {
            Log.e(ScheduledMessages.LOG_TAG, "Can't create hosted ScheduledActivity", error);
            return null;
        }
    }

    /** Returns an Intent opening ScheduledActivity directly, or inside SCREEN_HOST on Root Mount. */
    public static Intent createLaunchIntent(Context context, boolean multiMode) {
        Intent intent = new Intent().setClassName(context.getPackageName(), ScheduledActivity.class.getName());
        if (context.getPackageManager().resolveActivity(intent, 0) == null) {
            intent = new Intent()
                .setClassName(context.getPackageName(), SCREEN_HOST)
                .putExtra(HOST_SCREEN_EXTRA, HOST_SCREEN_VALUE);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        }
        intent.putExtra(ScheduledMessages.MULTI_EXTRA, multiMode);
        intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (!(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        return intent;
    }

    public static void openFromMenu(Context context) {
        openSchedulerScreen(context, true, null, null);
    }

    public static void openForSingleChat(Context context, String threadKey, String chatName) {
        if (threadKey == null || threadKey.isEmpty()) return;
        openSchedulerScreen(context, false, threadKey, chatName);
    }

    private static void openSchedulerScreen(Context context, boolean multiMode, String threadKey, String chatName) {
        try {
            Context ctx = context != null ? context : resolveContext();
            Activity hostActivity = resolveActivity(ctx);
            Context launchCtx = hostActivity != null ? hostActivity : ctx;
            if (launchCtx == null) return;
            ScheduledMessages.ensureInitialized(launchCtx);

            Intent directIntent = new Intent().setClassName(launchCtx.getPackageName(), ScheduledActivity.class.getName());
            boolean hasDirectManifest = launchCtx.getPackageManager().resolveActivity(directIntent, 0) != null;

            Intent launchIntent = createLaunchIntent(launchCtx, multiMode);
            if (!multiMode && threadKey != null && !threadKey.isEmpty()) {
                launchIntent.putExtra(ScheduledMessages.OPEN_EXTRA, threadKey);
                launchIntent.putExtra(ScheduledMessages.NAME_EXTRA, chatName == null ? "" : chatName);
            }

            if (hasDirectManifest) {
                try {
                    launchCtx.startActivity(launchIntent);
                    return;
                } catch (Throwable directErr) {
                    Log.w(ScheduledMessages.LOG_TAG, "Direct ScheduledActivity start failed, trying fallback", directErr);
                }
            }

            boolean hasScreenHost = launchCtx.getPackageManager().resolveActivity(launchIntent, 0) != null;
            if (hasScreenHost) {
                final long attemptAt = SystemClock.uptimeMillis();
                try {
                    launchCtx.startActivity(launchIntent);
                    if (hostActivity != null) {
                        new Handler(Looper.getMainLooper()).postDelayed(() -> {
                            // If AppComponentFactory didn't intercept SCREEN_HOST on a cloned APK, open fullscreen dialog directly.
                            if (ScheduledActivity.lastActiveUptimeMs < attemptAt - 50L) {
                                showFallbackSchedulerDialog(hostActivity, multiMode, threadKey, chatName);
                            }
                        }, 420L);
                    }
                    return;
                } catch (Throwable hostErr) {
                    Log.w(ScheduledMessages.LOG_TAG, "Host activity launch failed, using fullscreen dialog", hostErr);
                }
            }

            if (hostActivity != null) {
                showFallbackSchedulerDialog(hostActivity, multiMode, threadKey, chatName);
            }
        } catch (Throwable error) {
            Log.e(ScheduledMessages.LOG_TAG, "Can't open Scheduled messages screen", error);
        }
    }

    private static void showFallbackSchedulerDialog(
        Activity activity,
        boolean multiMode,
        String threadKey,
        String chatName
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        Runnable showTask = () -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            Dialog existing = activeFallbackDialogRef.get();
            if (existing != null && existing.isShowing()) return;

            ScheduledUi ui = new ScheduledUi(activity);
            Dialog dialog = new Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
            activeFallbackDialogRef = new WeakReference<>(dialog);

            Intent syntheticIntent = new Intent();
            syntheticIntent.putExtra(ScheduledMessages.MULTI_EXTRA, multiMode);
            if (!multiMode && threadKey != null && !threadKey.isEmpty()) {
                syntheticIntent.putExtra(ScheduledMessages.OPEN_EXTRA, threadKey);
                syntheticIntent.putExtra(ScheduledMessages.NAME_EXTRA, chatName == null ? "" : chatName);
            }
            boolean onlySheet = !multiMode && threadKey != null && !threadKey.isEmpty();

            ScheduledUi.Host host = new ScheduledUi.Host() {
                @Override public Context context() {
                    return activity;
                }
                @Override public ScheduledUi ui() {
                    return ui;
                }
                @Override public void startIntent(Intent intent) {
                    activity.startActivity(intent);
                }
                @Override public void feedback(String message, int duration) {
                    if (message != null && !message.isEmpty()) {
                        Toast.makeText(activity, message, duration).show();
                    }
                }
                @Override public void finishIfOnlyForASheet() {
                    if (onlySheet && dialog.isShowing()) {
                        dialog.dismiss();
                    }
                }
                @Override public String appPackageName() {
                    return activity.getPackageName();
                }
            };

            ScheduledMessagesRow[] rowHolder = new ScheduledMessagesRow[1];
            View root = ScheduledActivity.buildScreenRoot(host, syntheticIntent, null, dialog::dismiss, rowHolder);
            dialog.setContentView(root);
            Window win = dialog.getWindow();
            if (win != null) {
                win.setStatusBarColor(ui.surface);
                win.setNavigationBarColor(ui.bg);
            }
            dialog.setOnDismissListener(d -> {
                if (rowHolder[0] != null) rowHolder[0].destroy();
                Dialog cur = activeFallbackDialogRef.get();
                if (cur == d) activeFallbackDialogRef = new WeakReference<>(null);
            });
            dialog.show();
        };

        if (Looper.myLooper() == Looper.getMainLooper()) {
            showTask.run();
        } else {
            new Handler(Looper.getMainLooper()).post(showTask);
        }
    }

    /**
     * Inserts our own Menu tab row into a mutable List right next to Messenger's Settings row
     * (and HushMessenger's rows). Never removes or modifies Hush's rows.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void injectMenuTabRow(List rows) {
        try {
            if (rows == null || rows.isEmpty()) return;
            List updated = buildListWithMenuRow(rows);
            if (updated == null || updated == rows) return;
            try {
                rows.clear();
                rows.addAll(updated);
            } catch (UnsupportedOperationException immutable) {
                Log.w(ScheduledMessages.LOG_TAG, "Menu tab list is immutable in void hook");
            }
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't inject Menu tab row", error);
        }
    }

    /** Variant for Menu tab builders returning a List (handles both mutable and ImmutableList). */
    @SuppressWarnings("rawtypes")
    public static List injectMenuTabList(List rows) {
        try {
            if (rows == null || rows.isEmpty()) return rows;
            List updated = buildListWithMenuRow(rows);
            if (updated == null) return rows;
            if (rows.getClass().getName().contains("ImmutableList")) {
                return toImmutableList(updated);
            }
            return updated;
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't inject Menu tab list", error);
            return rows;
        }
    }

    /** Variant for Menu tab builders returning Guava ImmutableList directly (NEVER falls back to raw ArrayList). */
    @SuppressWarnings("rawtypes")
    public static List injectMenuTabImmutableList(List rows) {
        try {
            if (rows == null || rows.isEmpty()) return rows;
            List updated = buildListWithMenuRow(rows);
            if (updated == null || updated == rows) return rows;
            List immutable = toImmutableList(updated);
            return immutable != null ? immutable : rows;
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't inject Menu tab ImmutableList", error);
            return rows;
        }
    }

    /** Variant for Menu tab builders returning ArrayList directly. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static ArrayList injectMenuTabArrayList(List rows) {
        try {
            if (rows == null) return null;
            if (rows.isEmpty()) return rows instanceof ArrayList ? (ArrayList) rows : new ArrayList(rows);
            List updated = buildListWithMenuRow(rows);
            if (updated == null) return rows instanceof ArrayList ? (ArrayList) rows : new ArrayList(rows);
            return updated instanceof ArrayList ? (ArrayList) updated : new ArrayList(updated);
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't inject Menu tab ArrayList", error);
            return rows instanceof ArrayList ? (ArrayList) rows : null;
        }
    }

    /** Variant for Menu tab builders appending into com.google.common.collect.ImmutableList.Builder. */
    public static void injectMenuTabBuilder(Object builder) {
        try {
            if (builder == null) return;
            Context context = resolveContext();
            if (context == null) return;
            ScheduledMessages.ensureInitialized(context);

            Object[] elements = extractBuilderElements(builder);
            if (elements == null || elements.length == 0) return;

            ArrayList<Object> current = new ArrayList<>();
            for (Object el : elements) {
                if (el != null) current.add(el);
            }
            for (Object existing : current) {
                if (isOurMenuRow(existing)) return;
            }
            Object templateRow = findAnchorRow(current, context);
            if (templateRow == null) return;
            Object cloned = cloneMenuRow(context, templateRow, ScheduledUi.menuRowLabel(context));
            if (cloned == null) return;

            Method addMethod = builder.getClass().getMethod("add", Object.class);
            addMethod.invoke(builder, cloned);
            menuRowInjected = true;
            ensureLifecycleHooked(context);
            Log.i(ScheduledMessages.LOG_TAG, "Injected Menu tab row into ImmutableList.Builder");
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't inject Menu tab builder", error);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List buildListWithMenuRow(List rows) {
        if (rows == null || rows.isEmpty() || rows.size() > 40) return null;
        Context context = resolveContext();
        if (context == null) return null;
        ScheduledMessages.ensureInitialized(context);

        for (Object existing : rows) {
            if (isOurMenuRow(existing)) {
                menuRowInjected = true;
                ensureLifecycleHooked(context);
                return null;
            }
        }

        int insertIndex = -1;
        Object templateRow = null;
        for (int i = 0; i < rows.size(); i++) {
            Object row = rows.get(i);
            if (row == null) continue;
            if (isSettingsAnchorRow(row)) {
                templateRow = row;
                insertIndex = i + 1;
            }
        }
        if (templateRow == null) {
            templateRow = findAnchorRow(rows, context);
            if (templateRow == null) return null;
            insertIndex = rows.indexOf(templateRow) + 1;
        }

        String label = ScheduledUi.menuRowLabel(context);
        Object clonedRow = cloneMenuRow(context, templateRow, label);
        if (clonedRow == null) return null;

        ArrayList<Object> result = new ArrayList<>(rows);
        if (insertIndex < 0 || insertIndex > result.size()) insertIndex = result.size();
        result.add(insertIndex, clonedRow);
        menuRowInjected = true;
        ensureLifecycleHooked(context);
        Log.i(ScheduledMessages.LOG_TAG, "Injected Menu tab row at index " + insertIndex);
        return result;
    }

    /**
     * Mirrors MenuRows.drawer(List<?> sections): locates the section holding the Settings row,
     * inserts our custom row right beside it without mutating HushMessenger's filtered lists.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static List injectDrawerSections(List sections) {
        try {
            if (sections == null || sections.isEmpty()) return sections;
            Context context = resolveContext();
            if (context == null) return sections;
            ScheduledMessages.ensureInitialized(context);

            for (Object section : sections) {
                Field listField = findSingleListField(section);
                if (listField == null) continue;
                Object value = listField.get(section);
                if (!(value instanceof List)) continue;
                List sectionRows = (List) value;
                if (sectionRows.isEmpty()) continue;

                boolean hasSettingsAnchor = false;
                for (Object row : sectionRows) {
                    if (isOurMenuRow(row)) {
                        menuRowInjected = true;
                        ensureLifecycleHooked(context);
                        return sections;
                    }
                    if (isSettingsAnchorRow(row)) {
                        hasSettingsAnchor = true;
                    }
                }
                if (!hasSettingsAnchor) {
                    hasSettingsAnchor = findAnchorRow(sectionRows, context) != null;
                }
                if (!hasSettingsAnchor) continue;

                List updated = buildListWithMenuRow(sectionRows);
                if (updated != null) {
                    boolean fieldWantsImmutable = listField.getType().getName().contains("ImmutableList")
                        || value.getClass().getName().contains("ImmutableList");
                    Object finalValue = fieldWantsImmutable ? toImmutableList(updated) : updated;
                    if (finalValue != null && listField.getType().isInstance(finalValue)) {
                        listField.set(section, finalValue);
                        menuRowInjected = true;
                        ensureLifecycleHooked(context);
                    }
                    return sections;
                }
            }
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't inject side drawer row", error);
        }
        return sections;
    }

    @SuppressWarnings("rawtypes")
    public static List injectDrawerSectionsImmutable(List sections) {
        try {
            if (sections == null || sections.isEmpty()) return sections;
            List updated = injectDrawerSections(sections);
            if (updated == null) return sections;
            if (updated.getClass().getName().contains("ImmutableList")) return updated;
            List immutable = toImmutableList(updated);
            return immutable != null ? immutable : sections;
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't inject side drawer ImmutableList", error);
            return sections;
        }
    }

    /** Handles row tap when Messenger routes Menu tab / Drawer clicks via SettingsFolderKey handler. */
    public static boolean handleMenuClickArgs(Object arg0, Object arg1) {
        return handleMenuClickAll(null, arg0, arg1, null);
    }

    public static boolean handleMenuClickThisAndArgs(Object self, Object arg0, Object arg1) {
        return handleMenuClickAll(self, arg0, arg1, null);
    }

    /** Intercepts Menu / Drawer clicks across ALL captured object parameters BEFORE SettingsFolderKey dispatch. */
    public static boolean handleMenuClickAll(Object self, Object arg0, Object arg1, Object arg2) {
        if (handleMenuClickSingle(arg0)
            || handleMenuClickSingle(arg1)
            || handleMenuClickSingle(arg2)
            || handleMenuClickSingle(self)) {
            return true;
        }
        if (menuRowInjected && (SystemClock.uptimeMillis() - lastOurMenuTapUptimeMs) < 3000L) {
            if (isSettingsKeyOrRow(arg0) || isSettingsKeyOrRow(arg1) || isSettingsKeyOrRow(arg2) || isSettingsKeyOrRow(self)) {
                lastOurMenuTapUptimeMs = 0L;
                openFromMenu(resolveContext());
                return true;
            }
        }
        return false;
    }

    private static boolean handleMenuClickSingle(Object arg) {
        if (arg == null) return false;
        try {
            if (isOurMenuRow(arg)) {
                openFromMenu(resolveContext());
                return true;
            }
            if (arg instanceof View) {
                Context ctx = ((View) arg).getContext();
                if (viewMatchesOurRow((View) arg, ctx)) {
                    openFromMenu(ctx);
                    return true;
                }
            }
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Menu row click check failed", error);
        }
        return false;
    }

    private static boolean isSettingsKeyOrRow(Object obj) {
        if (obj == null) return false;
        String cls = obj.getClass().getName();
        if (cls.contains("SettingsFolderKey") || cls.contains("DrawerFolderKey")) return true;
        return findFolderKey(obj, 0) != null;
    }

    private static void ensureLifecycleHooked(Context context) {
        Application app = application;
        if (app == null && context != null) {
            Context appCtx = context.getApplicationContext();
            if (appCtx instanceof Application) {
                app = (Application) appCtx;
                application = app;
            }
        }
        if (app == null) {
            resolveContext();
            app = application;
        }
        if (app != null && !lifecycleHooked) {
            lifecycleHooked = true;
            try {
                app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                    @Override public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
                        if (guardSettingsRedirect(activity)) return;
                        currentActivityRef = new WeakReference<>(activity);
                        wrapActivityWindow(activity);
                    }
                    @Override public void onActivityStarted(Activity activity) {
                        if (guardSettingsRedirect(activity)) return;
                        currentActivityRef = new WeakReference<>(activity);
                        wrapActivityWindow(activity);
                    }
                    @Override public void onActivityResumed(Activity activity) {
                        if (guardSettingsRedirect(activity)) return;
                        currentActivityRef = new WeakReference<>(activity);
                        wrapActivityWindow(activity);
                    }
                    @Override public void onActivityPaused(Activity activity) {}
                    @Override public void onActivityStopped(Activity activity) {}
                    @Override public void onActivitySaveInstanceState(Activity activity, Bundle outState) {}
                    @Override public void onActivityDestroyed(Activity activity) {
                        if (activity != null && activity.getWindow() != null) {
                            WRAPPED_PROXIES.remove(activity.getWindow());
                        }
                        if (currentActivityRef.get() == activity) {
                            currentActivityRef = new WeakReference<>(null);
                        }
                    }
                });
            } catch (Throwable error) {
                Log.w(ScheduledMessages.LOG_TAG, "Can't register activity lifecycle callbacks", error);
            }
        }
        Runnable attachTask = ScheduledMenuHook::wrapActiveActivitiesNow;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            attachTask.run();
        } else {
            new Handler(Looper.getMainLooper()).post(attachTask);
        }
    }

    /** Prevents Messenger from landing on Settings when the user just tapped our Menu tab row. */
    private static boolean guardSettingsRedirect(Activity activity) {
        if (activity == null || activity instanceof ScheduledActivity) return false;
        long elapsed = SystemClock.uptimeMillis() - lastOurMenuTapUptimeMs;
        if (lastOurMenuTapUptimeMs <= 0L || elapsed > 3000L) return false;
        if (isOurHostedActivity(activity)) return false;
        if (!isMessengerSettingsActivity(activity)) return false;

        lastOurMenuTapUptimeMs = 0L;
        try {
            activity.finish();
            activity.overridePendingTransition(0, 0);
        } catch (Throwable ignored) {}
        new Handler(Looper.getMainLooper()).post(() -> openFromMenu(resolveActivity(null)));
        return true;
    }

    private static boolean isOurHostedActivity(Activity activity) {
        try {
            Intent intent = activity.getIntent();
            if (intent == null) return false;
            intent.setExtrasClassLoader(ScheduledMenuHook.class.getClassLoader());
            return HOST_SCREEN_VALUE.equals(intent.getStringExtra(HOST_SCREEN_EXTRA));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isMessengerSettingsActivity(Activity activity) {
        String cls = activity.getClass().getName();
        return cls.contains("NeuePreferenceActivity")
            || cls.contains("MessagingSettings")
            || cls.contains("SettingsActivity")
            || cls.contains("PreferenceActivity")
            || cls.contains("AppSettings")
            || cls.contains("SettingsV2")
            || SCREEN_HOST.equals(cls);
    }

    private static void wrapActiveActivitiesNow() {
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Object thread = atClass.getMethod("currentActivityThread").invoke(null);
            if (thread == null) return;
            Field activitiesField = atClass.getDeclaredField("mActivities");
            activitiesField.setAccessible(true);
            Object mapObj = activitiesField.get(thread);
            if (!(mapObj instanceof Map)) return;
            for (Object record : ((Map<?, ?>) mapObj).values()) {
                if (record == null) continue;
                Field actField = record.getClass().getDeclaredField("activity");
                actField.setAccessible(true);
                Object actObj = actField.get(record);
                if (actObj instanceof Activity) {
                    Activity act = (Activity) actObj;
                    currentActivityRef = new WeakReference<>(act);
                    wrapActivityWindow(act);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void wrapActivityWindow(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        if (activity instanceof ScheduledActivity) return;
        Window window = activity.getWindow();
        if (window == null) return;
        Window.Callback current = window.getCallback();
        if (current == null) return;
        Window.Callback existingProxy = WRAPPED_PROXIES.get(window);
        if (current == existingProxy) return;

        final Window.Callback original = current;
        final float[] touchState = new float[4]; // [downX, downY, downOnOurRow(0/1), movedTooFar(0/1)]
        final int touchSlopSq = ViewConfiguration.get(activity).getScaledTouchSlop()
            * ViewConfiguration.get(activity).getScaledTouchSlop();

        InvocationHandler handler = (proxy, method, args) -> {
            if ("dispatchTouchEvent".equals(method.getName())
                && args != null
                && args.length == 1
                && args[0] instanceof MotionEvent) {
                MotionEvent ev = (MotionEvent) args[0];
                int action = ev.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    touchState[0] = ev.getRawX();
                    touchState[1] = ev.getRawY();
                    touchState[3] = 0f;
                    touchState[2] = isPointOnOurMenuRow(activity, touchState[0], touchState[1]) ? 1f : 0f;
                    if (touchState[2] == 1f) {
                        lastOurMenuTapUptimeMs = SystemClock.uptimeMillis();
                    }
                } else if (action == MotionEvent.ACTION_MOVE) {
                    if (touchState[2] == 1f && touchState[3] == 0f) {
                        float dx = ev.getRawX() - touchState[0];
                        float dy = ev.getRawY() - touchState[1];
                        if ((dx * dx + dy * dy) > touchSlopSq) {
                            touchState[3] = 1f;
                            lastOurMenuTapUptimeMs = 0L;
                        }
                    }
                } else if (action == MotionEvent.ACTION_CANCEL) {
                    touchState[2] = 0f;
                    touchState[3] = 0f;
                } else if (action == MotionEvent.ACTION_UP) {
                    boolean shouldOpen = touchState[2] == 1f
                        && touchState[3] == 0f
                        && isPointOnOurMenuRow(activity, ev.getRawX(), ev.getRawY());
                    touchState[2] = 0f;
                    touchState[3] = 0f;
                    if (shouldOpen) {
                        lastOurMenuTapUptimeMs = SystemClock.uptimeMillis();
                        MotionEvent cancelEv = MotionEvent.obtain(ev);
                        cancelEv.setAction(MotionEvent.ACTION_CANCEL);
                        try {
                            invokeWindowCallback(original, method, new Object[]{cancelEv});
                        } finally {
                            cancelEv.recycle();
                        }
                        openFromMenu(activity);
                        return Boolean.TRUE;
                    }
                }
            }
            return invokeWindowCallback(original, method, args);
        };

        try {
            Window.Callback wrapper = (Window.Callback) Proxy.newProxyInstance(
                Window.Callback.class.getClassLoader(),
                new Class<?>[]{Window.Callback.class},
                handler
            );
            WRAPPED_PROXIES.put(window, wrapper);
            window.setCallback(wrapper);
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't wrap window callback", error);
        }
    }

    private static Object invokeWindowCallback(Window.Callback target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException ite) {
            if (ite.getCause() != null) throw ite.getCause();
            throw ite;
        }
    }

    private static boolean isPointOnOurMenuRow(Activity activity, float rawX, float rawY) {
        if (!menuRowInjected) return false;
        try {
            Window window = activity.getWindow();
            if (window == null) return false;
            View decor = window.getDecorView();
            if (decor == null || decor.getVisibility() != View.VISIBLE) return false;

            ArrayList<View> hitPath = new ArrayList<>();
            int[] tmpLoc = new int[2];
            collectHitPath(decor, rawX, rawY, tmpLoc, hitPath);
            if (hitPath.isEmpty()) return false;

            for (int i = hitPath.size() - 1; i >= 0; i--) {
                View hv = hitPath.get(i);
                if (MENU_ROW_MARKER.equals(hv.getTag())) return true;
            }

            float density = activity.getResources().getDisplayMetrics().density;
            int maxRowHeight = Math.round(136f * density);
            int minRowWidth = Math.round(120f * density);

            View rowCandidate = null;
            for (int i = hitPath.size() - 1; i >= 0; i--) {
                View v = hitPath.get(i);
                if (v == decor) break;
                int h = v.getHeight();
                int w = v.getWidth();
                if (h > 0 && h <= maxRowHeight) {
                    if (w >= minRowWidth || rowCandidate == null) {
                        rowCandidate = v;
                    }
                } else if (rowCandidate != null) {
                    break;
                }
            }
            if (rowCandidate == null) {
                rowCandidate = hitPath.get(hitPath.size() - 1);
            }

            ArrayList<String> texts = new ArrayList<>();
            collectRowTextsAtPoint(rowCandidate, rawX, rawY, tmpLoc, texts, 0);
            for (String s : texts) {
                if (matchesOurMenuText(s)) {
                    return true;
                }
            }

            // Fallback: check AccessibilityNodeInfo text search on hit candidate & parent
            View a11yRoot = rowCandidate.getParent() instanceof View ? (View) rowCandidate.getParent() : rowCandidate;
            if (matchesAccessibilityTextAtPoint(a11yRoot, rawX, rawY, 0)) {
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean matchesAccessibilityTextAtPoint(View root, float rawX, float rawY, int depth) {
        if (root == null || depth > 2) return false;
        try {
            AccessibilityNodeInfo node = root.createAccessibilityNodeInfo();
            if (node != null) {
                try {
                    if (scanA11yNodeForOurRow(node, rawX, rawY, 0)) return true;
                    String[] labels = new String[]{"Lên lịch tin nhắn", "Scheduled messages"};
                    Rect bounds = new Rect();
                    for (String label : labels) {
                        List<AccessibilityNodeInfo> found = node.findAccessibilityNodeInfosByText(label);
                        if (found == null) continue;
                        for (AccessibilityNodeInfo hit : found) {
                            if (hit == null) continue;
                            hit.getBoundsInScreen(bounds);
                            boolean inY = bounds.isEmpty() || (rawY >= bounds.top - 12f && rawY <= bounds.bottom + 12f);
                            boolean inX = bounds.isEmpty() || (rawX >= bounds.left - 48f && rawX <= bounds.right + 160f);
                            if (Build.VERSION.SDK_INT < 33) hit.recycle();
                            if (inY && inX) return true;
                        }
                    }
                } finally {
                    if (Build.VERSION.SDK_INT < 33) node.recycle();
                }
            }
        } catch (Throwable ignored) {}
        if (root.getParent() instanceof View) {
            return matchesAccessibilityTextAtPoint((View) root.getParent(), rawX, rawY, depth + 1);
        }
        return false;
    }

    private static boolean scanA11yNodeForOurRow(AccessibilityNodeInfo node, float rawX, float rawY, int depth) {
        if (node == null || depth > 6) return false;
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        boolean inRowY = bounds.isEmpty() || (rawY >= bounds.top - 6f && rawY <= bounds.bottom + 6f);
        if (inRowY) {
            CharSequence t = node.getText();
            CharSequence cd = node.getContentDescription();
            if ((t != null && matchesOurMenuText(t.toString()))
                || (cd != null && matchesOurMenuText(cd.toString()))) {
                return true;
            }
        }
        int count = Math.min(node.getChildCount(), 24);
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            boolean matched = scanA11yNodeForOurRow(child, rawX, rawY, depth + 1);
            if (Build.VERSION.SDK_INT < 33) child.recycle();
            if (matched) return true;
        }
        return false;
    }

    private static void collectHitPath(View view, float rawX, float rawY, int[] loc, List<View> out) {
        if (view == null || view.getVisibility() != View.VISIBLE) return;
        view.getLocationOnScreen(loc);
        int left = loc[0];
        int top = loc[1];
        int right = left + view.getWidth();
        int bottom = top + view.getHeight();
        if (rawX < left || rawX > right || rawY < top || rawY > bottom) return;

        out.add(view);
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = vg.getChildCount() - 1; i >= 0; i--) {
                int before = out.size();
                collectHitPath(vg.getChildAt(i), rawX, rawY, loc, out);
                if (out.size() > before) {
                    return;
                }
            }
        }
    }

    private static void collectRowTextsAtPoint(
        View view,
        float rawX,
        float rawY,
        int[] loc,
        List<String> out,
        int depth
    ) {
        if (view == null || view.getVisibility() != View.VISIBLE || depth > 8) return;
        view.getLocationOnScreen(loc);
        int top = loc[1];
        int bottom = top + view.getHeight();
        if (view.getHeight() <= 0 || rawY < top - 4f || rawY > bottom + 4f) return;

        CharSequence cd = view.getContentDescription();
        if (cd != null && cd.length() > 0) out.add(cd.toString());
        if (view instanceof TextView) {
            CharSequence tvText = ((TextView) view).getText();
            if (tvText != null && tvText.length() > 0) out.add(tvText.toString());
        }

        try {
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            if (node != null) {
                if (node.getText() != null) out.add(node.getText().toString());
                if (node.getContentDescription() != null) out.add(node.getContentDescription().toString());
                if (Build.VERSION.SDK_INT < 33) {
                    node.recycle();
                }
            }
        } catch (Throwable ignored) {}

        try {
            AccessibilityNodeProvider provider = view.getAccessibilityNodeProvider();
            if (provider != null) {
                AccessibilityNodeInfo hostNode = provider.createAccessibilityNodeInfo(-1);
                if (hostNode != null) {
                    if (hostNode.getText() != null) out.add(hostNode.getText().toString());
                    if (hostNode.getContentDescription() != null) out.add(hostNode.getContentDescription().toString());
                    int childCount = Math.min(hostNode.getChildCount(), 12);
                    Rect rect = new Rect();
                    for (int i = 0; i < childCount; i++) {
                        AccessibilityNodeInfo vChild = provider.createAccessibilityNodeInfo(i);
                        if (vChild != null) {
                            vChild.getBoundsInScreen(rect);
                            if (rect.isEmpty() || (rawY >= rect.top - 4f && rawY <= rect.bottom + 4f)) {
                                if (vChild.getText() != null) out.add(vChild.getText().toString());
                                if (vChild.getContentDescription() != null) out.add(vChild.getContentDescription().toString());
                            }
                            if (Build.VERSION.SDK_INT < 33) vChild.recycle();
                        }
                    }
                    if (Build.VERSION.SDK_INT < 33) hostNode.recycle();
                }
            }
        } catch (Throwable ignored) {}

        extractLithoViewTexts(view, top, rawY, out);

        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectRowTextsAtPoint(vg.getChildAt(i), rawX, rawY, loc, out, depth + 1);
            }
        }
    }

    private static void extractLithoViewTexts(View view, int viewScreenTop, float rawY, List<String> out) {
        try {
            String clsName = view.getClass().getName();
            if (!clsName.contains("Litho")) return;
            invokeTextMethodIfPresent(view, "getTextList", out);
            invokeTextMethodIfPresent(view, "getText", out);
        } catch (Throwable ignored) {}
    }

    private static void invokeTextMethodIfPresent(Object target, String name, List<String> out) {
        try {
            Method m = target.getClass().getMethod(name);
            Object res = m.invoke(target);
            if (res instanceof CharSequence) {
                out.add(res.toString());
            } else if (res instanceof Collection) {
                for (Object item : (Collection<?>) res) {
                    if (item instanceof CharSequence) out.add(item.toString());
                }
            }
        } catch (Throwable ignored) {}
    }

    private static boolean matchesOurMenuText(String raw) {
        if (raw == null) return false;
        String t = raw.trim();
        if (t.isEmpty()) return false;
        return MENU_ROW_MARKER.equals(t)
            || "Lên lịch tin nhắn".equalsIgnoreCase(t)
            || "Scheduled messages".equalsIgnoreCase(t);
    }

    private static boolean isSettingsText(String raw) {
        if (raw == null) return false;
        String lower = raw.trim().toLowerCase();
        return lower.equals("settings")
            || lower.equals("cài đặt")
            || lower.equals("settings & privacy")
            || lower.equals("cài đặt và quyền riêng tư");
    }

    private static boolean viewMatchesOurRow(View view, Context ctx) {
        if (view == null) return false;
        CharSequence cd = view.getContentDescription();
        if (cd != null && matchesOurMenuText(cd.toString())) return true;
        String label = ScheduledUi.menuRowLabel(ctx != null ? ctx : resolveContext());
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && (label.equalsIgnoreCase(text.toString().trim()) || matchesOurMenuText(text.toString()))) {
                return true;
            }
        }
        ArrayList<String> litho = new ArrayList<>();
        extractLithoViewTexts(view, 0, 0f, litho);
        for (String s : litho) {
            if (matchesOurMenuText(s) || label.equalsIgnoreCase(s.trim())) return true;
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (viewMatchesOurRow(vg.getChildAt(i), ctx)) return true;
            }
        }
        return false;
    }

    /**
     * Adds our single-chat "Schedule a message" row (ROW_ID 0x43530001) to the chat long-press menu.
     * Supports ArrayList, List, ImmutableList & Builder, plus cloning existing row items when Messenger changes builders.
     */
    public static void injectChatLongPressRow(Object target, ArrayList<Object> rows) {
        injectChatLongPressList(target, rows);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static boolean looksLikeChatActionRows(List rows) {
        if (rows == null || rows.isEmpty() || rows.size() > 35) return false;
        for (Object item : rows) {
            if (item == null) continue;
            String name = item.getClass().getName();
            if (name.contains("ThreadSummary")
                || name.contains("Participant")
                || name.contains("Contact")
                || name.contains("InboxItem")
                || name.contains("ThreadList")
                || name.contains("Story")
                || name.contains("User")
                || name.contains("Message")) {
                return false;
            }
        }
        return true;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static List injectChatLongPressList(Object target, List rows) {
        try {
            if (!looksLikeChatActionRows(rows)) return rows;
            Context context = resolveContext();
            if (context == null) return rows;
            ScheduledMessages.ensureInitialized(context);
            cacheLongPressedThread(context, target, rows);

            for (Object existing : rows) {
                if (isOurChatRow(existing)) return rows;
            }

            Object row = buildOrCloneChatRow(target, rows, context);
            if (row == null) return rows;

            int place = Math.min(rows.size(), 4);
            try {
                rows.add(place, row);
                return rows;
            } catch (UnsupportedOperationException immutable) {
                ArrayList<Object> copy = new ArrayList<>(rows);
                copy.add(place, row);
                if (rows.getClass().getName().contains("ImmutableList")) {
                    List imm = toImmutableList(copy);
                    return imm != null ? imm : rows;
                }
                return copy;
            }
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't add chat long-press Schedule row", error);
            return rows;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static ArrayList injectChatLongPressArrayList(Object target, List rows) {
        try {
            if (rows == null) return null;
            List updated = injectChatLongPressList(target, rows);
            if (updated instanceof ArrayList) return (ArrayList) updated;
            return updated != null ? new ArrayList(updated) : (rows instanceof ArrayList ? (ArrayList) rows : null);
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't add chat long-press ArrayList row", error);
            return rows instanceof ArrayList ? (ArrayList) rows : null;
        }
    }

    @SuppressWarnings("rawtypes")
    public static ArrayList injectChatLongPressArrayListOnly(List rows) {
        return injectChatLongPressArrayList(null, rows);
    }

    @SuppressWarnings("rawtypes")
    public static List injectChatLongPressListOnly(List rows) {
        return injectChatLongPressList(null, rows);
    }

    @SuppressWarnings("rawtypes")
    public static List injectChatLongPressImmutableListOnly(List rows) {
        return injectChatLongPressImmutableList(null, rows);
    }

    public static void injectChatLongPressBuilderOnly(Object builder) {
        injectChatLongPressBuilder(null, builder);
    }

    @SuppressWarnings("rawtypes")
    public static List injectChatLongPressImmutableList(Object target, List rows) {
        try {
            if (!looksLikeChatActionRows(rows)) return rows;
            List updated = injectChatLongPressList(target, rows);
            if (updated == null || updated == rows) return rows;
            if (updated.getClass().getName().contains("ImmutableList")) return updated;
            List imm = toImmutableList(updated);
            return imm != null ? imm : rows;
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't add chat long-press ImmutableList row", error);
            return rows;
        }
    }

    public static void injectChatLongPressBuilder(Object target, Object builder) {
        try {
            if (builder == null) return;
            Context context = resolveContext();
            if (context == null) return;
            ScheduledMessages.ensureInitialized(context);

            Object[] elements = extractBuilderElements(builder);
            ArrayList<Object> current = new ArrayList<>();
            if (elements != null) {
                for (Object el : elements) {
                    if (el != null) {
                        if (isOurChatRow(el)) return;
                        current.add(el);
                    }
                }
            }
            if (!looksLikeChatActionRows(current)) return;
            cacheLongPressedThread(context, target, current);
            Object row = buildOrCloneChatRow(target, current, context);
            if (row == null) return;
            Method addMethod = builder.getClass().getMethod("add", Object.class);
            addMethod.invoke(builder, row);
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't inject chat long-press builder row", error);
        }
    }

    @SuppressWarnings("rawtypes")
    private static Object buildOrCloneChatRow(Object target, List existingRows, Context context) {
        Object row = target != null ? buildChatActionRow(
            target,
            ScheduledMessages.ROW_ID,
            ScheduledMessages.ROW_NAME,
            ScheduledUi.str(context, "scheduled_messages_row"),
            "CALENDAR",
            "CLOCK"
        ) : null;
        if (row != null) {
            OUR_ROWS.add(row);
            return row;
        }
        if (existingRows != null && !existingRows.isEmpty()) {
            for (Object candidate : existingRows) {
                if (candidate == null) continue;
                Object cloned = cloneChatActionRow(context, target, candidate);
                if (cloned != null) {
                    OUR_ROWS.add(cloned);
                    return cloned;
                }
            }
        }
        return null;
    }

    @SuppressWarnings("rawtypes")
    private static void cacheLongPressedThread(Context context, Object target, List rows) {
        try {
            if (tryCacheThreadFrom(context, target)) return;
            if (rows != null) {
                for (Object item : rows) {
                    if (tryCacheThreadFrom(context, item)) return;
                }
            }
        } catch (Throwable ignored) {}
    }

    private static boolean tryCacheThreadFrom(Context context, Object source) {
        if (source == null) return false;
        Object summary = findSummaryObject(source, 0);
        if (summary != null) {
            String tk = extractThreadKey(summary);
            if (tk != null && !tk.isEmpty()) {
                lastLongPressedThreadKey = tk;
                lastLongPressedThreadName = ChatLookup.resolvePreferredName(context, tk, extractRawName(summary));
                lastLongPressedUptimeMs = SystemClock.uptimeMillis();
                return true;
            }
        }
        String directTk = extractThreadKey(source);
        if (directTk != null && !directTk.isEmpty()) {
            lastLongPressedThreadKey = directTk;
            lastLongPressedThreadName = ChatLookup.resolvePreferredName(context, directTk, extractRawName(source));
            lastLongPressedUptimeMs = SystemClock.uptimeMillis();
            return true;
        }
        return false;
    }

    private static boolean isOurChatRow(Object obj) {
        if (obj == null) return false;
        if (OUR_ROWS.contains(obj)) return true;
        if (hasIntFieldValue(obj, ScheduledMessages.ROW_ID)) return true;
        return menuMentionsRowName(obj, ScheduledMessages.ROW_NAME);
    }

    private static Object cloneChatActionRow(Context context, Object menuOwner, Object template) {
        Class<?> cls = template.getClass();
        Field[] fields = cls.getDeclaredFields();
        Constructor<?>[] ctors = cls.getDeclaredConstructors();
        String label = ScheduledUi.str(context, "scheduled_messages_row");
        for (Constructor<?> ctor : ctors) {
            try {
                Class<?>[] pTypes = ctor.getParameterTypes();
                // Skip Kotlin synthetic default-argument constructors directly (prefer real constructors)
                boolean hasDefaultMarker = false;
                for (Class<?> pt : pTypes) {
                    if (pt.getName().endsWith("DefaultConstructorMarker")) {
                        hasDefaultMarker = true;
                        break;
                    }
                }
                if (hasDefaultMarker) continue;

                ctor.setAccessible(true);
                Object[] args = new Object[pTypes.length];
                int titleIdx = findBestTitleParamIndex(pTypes, template, fields);
                int intIdReplaced = 0;

                for (int i = 0; i < pTypes.length; i++) {
                    Class<?> pt = pTypes[i];
                    Object sample = findFieldValueMatching(template, fields, pt, i);
                    if (pt == String.class) {
                        if (i == titleIdx) {
                            args[i] = label;
                        } else if (sample instanceof String && looksLikeSlugId((String) sample)) {
                            args[i] = ScheduledMessages.ROW_NAME;
                        } else {
                            args[i] = sample;
                        }
                    } else if ((pt == int.class || pt == Integer.class) && intIdReplaced == 0
                        && sample instanceof Integer && ((Integer) sample) > 0 && ((Integer) sample) < 10000) {
                        args[i] = ScheduledMessages.ROW_ID;
                        intIdReplaced++;
                    } else if (pt.isEnum()) {
                        Object iconEnum = lookupIconEnum(pt, "CALENDAR", "CLOCK");
                        args[i] = iconEnum != null ? iconEnum : sample;
                    } else if (isClickCallbackType(pt)) {
                        args[i] = createSingleChatClickProxy(pt, context, menuOwner);
                    } else {
                        args[i] = sample != null ? sample : defaultPrimitive(pt);
                    }
                }
                Object built = ctor.newInstance(args);
                for (Field f : fields) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    if (isClickCallbackType(f.getType())) {
                        f.set(built, createSingleChatClickProxy(f.getType(), context, menuOwner));
                    }
                }
                return built;
            } catch (Throwable error) {
                Log.w(ScheduledMessages.LOG_TAG, "cloneChatActionRow attempt failed for " + cls.getName(), error);
            }
        }
        return null;
    }

    private static Object createSingleChatClickProxy(Class<?> iface, Context context, Object menuOwner) {
        InvocationHandler handler = (proxy, method, args) -> {
            String mName = method.getName();
            if ("equals".equals(mName)) return proxy == (args != null && args.length > 0 ? args[0] : null);
            if ("hashCode".equals(mName)) return System.identityHashCode(proxy);
            if ("toString".equals(mName)) return ScheduledMessages.ROW_NAME;
            if (!handleChatLongPressTapArgs(menuOwner, args != null && args.length > 0 ? args[0] : null)) {
                if (lastLongPressedThreadKey != null && !lastLongPressedThreadKey.isEmpty()) {
                    openForSingleChat(context, lastLongPressedThreadKey, lastLongPressedThreadName);
                }
            }
            return defaultPrimitive(method.getReturnType());
        };
        return Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface}, handler);
    }

    /** Handles tap on our chat long-press row (0x43530001). Returns true when consumed. */
    public static boolean handleChatLongPressTap(Object menu) {
        return handleChatLongPressTapAny(menu, null, null);
    }

    public static boolean handleChatLongPressTapArgs(Object arg0, Object arg1) {
        return handleChatLongPressTapAny(arg0, arg1, null);
    }

    /** Handles Messenger 591.x integer-ID row switches (switch on ROW_ID == 0x43530001). */
    public static boolean handleChatLongPressTapIdOnly(int rowId) {
        return handleChatLongPressTapById(rowId, null);
    }

    public static boolean handleChatLongPressTapById(int rowId, Object owner) {
        if (rowId != ScheduledMessages.ROW_ID) return false;
        try {
            Context context = resolveContext();
            if (context == null) return false;
            String threadKey = null;
            String rawName = "";
            if (owner != null) {
                Object summary = findSummaryObject(owner, 0);
                if (summary != null) {
                    threadKey = extractThreadKey(summary);
                    rawName = extractRawName(summary);
                }
                if (threadKey == null || threadKey.isEmpty()) {
                    threadKey = extractThreadKey(owner);
                    if (rawName.isEmpty()) rawName = extractRawName(owner);
                }
            }
            if ((threadKey == null || threadKey.isEmpty())
                && (SystemClock.uptimeMillis() - lastLongPressedUptimeMs) < 15000L
                && lastLongPressedThreadKey != null
                && !lastLongPressedThreadKey.isEmpty()) {
                threadKey = lastLongPressedThreadKey;
                rawName = lastLongPressedThreadName == null ? "" : lastLongPressedThreadName;
            }
            if (threadKey == null || threadKey.isEmpty()) return false;
            String preferredName = ChatLookup.resolvePreferredName(context, threadKey, rawName);
            openForSingleChat(context, threadKey, preferredName);
            return true;
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't open single-chat scheduler by rowId", error);
            return false;
        }
    }

    public static boolean handleChatLongPressTapAny(Object arg0, Object arg1, Object arg2) {
        try {
            Context context = resolveContext();
            if (context == null) return false;
            boolean isOurTap = isOurChatRow(arg0) || isOurChatRow(arg1) || isOurChatRow(arg2);
            if (!isOurTap) return false;

            Object[] candidates = new Object[]{arg0, arg1, arg2};
            String threadKey = null;
            String rawName = "";
            for (Object c : candidates) {
                if (c == null) continue;
                Object summary = findSummaryObject(c, 0);
                if (summary != null) {
                    threadKey = extractThreadKey(summary);
                    rawName = extractRawName(summary);
                    if (threadKey != null && !threadKey.isEmpty()) break;
                }
                threadKey = extractThreadKey(c);
                if (rawName.isEmpty()) rawName = extractRawName(c);
                if (threadKey != null && !threadKey.isEmpty()) break;
            }
            if ((threadKey == null || threadKey.isEmpty())
                && (SystemClock.uptimeMillis() - lastLongPressedUptimeMs) < 15000L
                && lastLongPressedThreadKey != null
                && !lastLongPressedThreadKey.isEmpty()) {
                threadKey = lastLongPressedThreadKey;
                rawName = lastLongPressedThreadName == null ? "" : lastLongPressedThreadName;
            }
            if (threadKey == null || threadKey.isEmpty()) return false;

            String preferredName = ChatLookup.resolvePreferredName(context, threadKey, rawName);
            openForSingleChat(context, threadKey, preferredName);
            return true;
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't open single-chat scheduler", error);
            return false;
        }
    }

    private static Activity resolveActivity(Context ctx) {
        if (ctx instanceof Activity) return (Activity) ctx;
        Activity cached = currentActivityRef.get();
        if (cached != null && !cached.isFinishing() && !cached.isDestroyed()) return cached;
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Object thread = atClass.getMethod("currentActivityThread").invoke(null);
            if (thread == null) return null;
            Field activitiesField = atClass.getDeclaredField("mActivities");
            activitiesField.setAccessible(true);
            Object mapObj = activitiesField.get(thread);
            if (!(mapObj instanceof Map)) return null;
            for (Object record : ((Map<?, ?>) mapObj).values()) {
                if (record == null) continue;
                Field pausedField = record.getClass().getDeclaredField("paused");
                pausedField.setAccessible(true);
                boolean paused = pausedField.getBoolean(record);
                Field actField = record.getClass().getDeclaredField("activity");
                actField.setAccessible(true);
                Object actObj = actField.get(record);
                if (actObj instanceof Activity && !(actObj instanceof ScheduledActivity) && !paused) {
                    return (Activity) actObj;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Context resolveContext() {
        Activity act = currentActivityRef.get();
        if (act != null && !act.isFinishing()) return act;
        if (ScheduledMessages.appContext != null) return ScheduledMessages.appContext;
        if (application != null) return application.getApplicationContext();
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Application) {
                application = (Application) app;
                return application.getApplicationContext();
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean isOurMenuRow(Object row) {
        if (row == null) return false;
        if (OUR_ROWS.contains(row)) return true;
        String clsName = row.getClass().getName();
        if (clsName.startsWith("java.") || clsName.startsWith("android.")) return false;
        try {
            String singleTitle = extractSingleTitle(row);
            if (singleTitle != null && matchesOurMenuText(singleTitle)) return true;
            for (Field field : row.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                Class<?> ft = field.getType();
                if (ft != String.class && ft != int.class && ft != Integer.class && ft != long.class && ft != Long.class) continue;
                field.setAccessible(true);
                Object val = field.get(row);
                if (MENU_ROW_MARKER.equals(val)) return true;
                if (val instanceof Integer && ((Integer) val).intValue() == MENU_TAB_ROW_ID) return true;
                if (val instanceof Long && ((Long) val).longValue() == (long) MENU_TAB_ROW_ID) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean isSettingsAnchorRow(Object row) {
        Object folderKey = findFolderKey(row, 0);
        return folderKey != null && folderKey.getClass().getName().contains("SettingsFolderKey");
    }

    @SuppressWarnings("rawtypes")
    private static Object findAnchorRow(List rows, Context context) {
        if (rows == null || rows.isEmpty() || rows.size() > 40) return null;
        Object textFallback = null;
        Object multiStringSettingsFallback = null;
        String ourLabel = ScheduledUi.menuRowLabel(context).toLowerCase();
        for (Object row : rows) {
            if (row == null) continue;
            if (isSettingsAnchorRow(row)) return row;
            String singleTitle = extractSingleTitle(row);
            if (singleTitle != null) {
                String lower = singleTitle.trim().toLowerCase();
                if (!lower.equals(ourLabel) && isSettingsText(lower)) {
                    textFallback = row;
                }
            } else if (multiStringSettingsFallback == null) {
                for (String s : collectRowStrings(row)) {
                    String lower = s.trim().toLowerCase();
                    if (!lower.equals(ourLabel) && isSettingsText(lower)) {
                        multiStringSettingsFallback = row;
                        break;
                    }
                }
            }
        }
        return textFallback != null ? textFallback : multiStringSettingsFallback;
    }

    private static Object findFolderKey(Object row, int depth) {
        if (row == null || depth > 1) return null;
        try {
            // Exact match from original Hush MenuRows.java: field whose type ends with "DrawerFolderKey"
            for (Field field : row.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                String fieldType = field.getType().getName();
                if (fieldType.endsWith("DrawerFolderKey") || fieldType.endsWith("SettingsFolderKey")) {
                    field.setAccessible(true);
                    Object val = field.get(row);
                    if (val != null) return val;
                }
            }
            for (Field field : row.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                Object val = field.get(row);
                if (val == null) continue;
                String clsName = val.getClass().getName();
                if (clsName.contains("SettingsFolderKey") || clsName.contains("DrawerFolderKey")) {
                    return val;
                }
                if (depth == 0 && (clsName.startsWith("com.facebook.") || clsName.startsWith("X."))) {
                    Object nested = findFolderKey(val, 1);
                    if (nested != null) return nested;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /** Exact title extractor from original Hush MenuRows.java: single non-static String field per row. */
    private static String extractSingleTitle(Object row) {
        if (row == null) return null;
        try {
            String found = null;
            int titles = 0;
            for (Field field : row.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType() != String.class) continue;
                field.setAccessible(true);
                titles++;
                Object value = field.get(row);
                if (value instanceof String) found = (String) value;
            }
            if (titles != 1 || found == null) return null;
            String text = found.replace('\n', ' ').replace('\r', ' ').trim();
            return text.isEmpty() || text.length() > 60 ? null : text;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object lookupIconEnum(Class<?> enumType, String... names) {
        if (enumType == null || !enumType.isEnum() || names == null) return null;
        for (String name : names) {
            try {
                return Enum.valueOf((Class<? extends Enum>) enumType, name);
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static List<String> collectRowStrings(Object row) {
        ArrayList<String> out = new ArrayList<>();
        try {
            for (Field field : row.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                Object val = field.get(row);
                if (val instanceof CharSequence) {
                    out.add(val.toString());
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static Field findSingleListField(Object owner) {
        if (owner == null) return null;
        Field found = null;
        for (Field field : owner.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) continue;
            Class<?> t = field.getType();
            if (t == List.class || t.getName().contains("ImmutableList")) {
                if (found != null) return null;
                found = field;
            }
        }
        if (found != null) {
            try {
                found.setAccessible(true);
            } catch (RuntimeException closed) {
                return null;
            }
        }
        return found;
    }

    @SuppressWarnings("rawtypes")
    private static List toImmutableList(List source) {
        if (source == null) return null;
        for (Object item : source) {
            // Guava ImmutableList throws NPE on null elements; abort safely so callers keep original list.
            if (item == null) return null;
        }
        try {
            Class<?> cls = Class.forName("com.google.common.collect.ImmutableList");
            Method copyOf = cls.getMethod("copyOf", Collection.class);
            Object res = copyOf.invoke(null, source);
            if (res instanceof List && res.getClass().getName().contains("ImmutableList")) {
                return (List) res;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Object[] extractBuilderElements(Object builder) {
        for (Field f : builder.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            if (f.getType() == Object[].class) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(builder);
                    if (v instanceof Object[]) return (Object[]) v;
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    /**
     * Clones Messenger's Menu row shape using its own declared constructor, replacing:
     * - the display title String field -> our localized label ("Lên lịch tin nhắn" / "Scheduled messages")
     * - any key/id String field -> MENU_ROW_MARKER
     * - click callback / listener -> opens ScheduledActivity in multi-recipient Menu mode
     * - distinct int / long stable IDs -> MENU_TAB_ROW_ID (0x43530002)
     */
    private static Object cloneMenuRow(Context context, Object template, String title) {
        Class<?> cls = template.getClass();
        Field[] fields = cls.getDeclaredFields();
        Constructor<?>[] ctors = cls.getDeclaredConstructors();
        for (Constructor<?> ctor : ctors) {
            try {
                Class<?>[] pTypes = ctor.getParameterTypes();
                boolean hasDefaultMarker = false;
                for (Class<?> pt : pTypes) {
                    if (pt.getName().endsWith("DefaultConstructorMarker")) {
                        hasDefaultMarker = true;
                        break;
                    }
                }
                if (hasDefaultMarker) continue;

                ctor.setAccessible(true);
                Object[] args = new Object[pTypes.length];

                String singleTitle = extractSingleTitle(template);
                int titleParamIdx = findBestTitleParamIndex(pTypes, template, fields);
                int intIdReplaced = 0;
                int longIdReplaced = 0;

                for (int i = 0; i < pTypes.length; i++) {
                    Class<?> pt = pTypes[i];
                    Object sample = findFieldValueMatching(template, fields, pt, i);
                    if (pt == String.class) {
                        if (i == titleParamIdx || (singleTitle != null && singleTitle.equals(sample))) {
                            args[i] = title;
                        } else if (sample instanceof String && isSettingsText((String) sample)) {
                            args[i] = title;
                        } else if (sample instanceof String && looksLikeSlugId((String) sample)) {
                            args[i] = MENU_ROW_MARKER;
                        } else {
                            args[i] = sample;
                        }
                    } else if (pt.isEnum()) {
                        Object iconEnum = lookupIconEnum(pt, "CALENDAR", "CLOCK");
                        args[i] = iconEnum != null ? iconEnum : sample;
                    } else if (isClickCallbackType(pt)) {
                        args[i] = createClickProxy(pt, context);
                    } else {
                        // Preserve template's int/long resource IDs (NEVER overwrite with 0x43530002 -> avoids Resources$NotFoundException)
                        args[i] = sample != null ? sample : defaultPrimitive(pt);
                    }
                }
                Object built = ctor.newInstance(args);
                for (Field f : fields) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    if (isClickCallbackType(f.getType())) {
                        f.set(built, createClickProxy(f.getType(), context));
                    }
                }
                OUR_ROWS.add(built);
                return built;
            } catch (Throwable error) {
                Log.w(ScheduledMessages.LOG_TAG, "cloneMenuRow attempt failed for " + cls.getName(), error);
            }
        }
        return null;
    }

    private static int findBestTitleParamIndex(Class<?>[] pTypes, Object template, Field[] fields) {
        int firstString = -1;
        for (int i = 0; i < pTypes.length; i++) {
            if (pTypes[i] != String.class) continue;
            if (firstString == -1) firstString = i;
            Object sample = findFieldValueMatching(template, fields, String.class, i);
            if (sample instanceof String) {
                String s = ((String) sample).trim();
                String lower = s.toLowerCase();
                if (lower.contains("cài đặt") || lower.contains("settings") || lower.contains("hush")) {
                    return i;
                }
                if (!s.isEmpty() && !looksLikeSlugId(s)) {
                    return i;
                }
            }
        }
        return firstString;
    }

    private static boolean looksLikeSlugId(String value) {
        if (value == null || value.isEmpty()) return false;
        return value.matches("^[a-z0-9_.:-]+$");
    }

    private static Object findFieldValueMatching(Object instance, Field[] fields, Class<?> type, int hintIndex) {
        try {
            if (hintIndex < fields.length && !Modifier.isStatic(fields[hintIndex].getModifiers())
                && fields[hintIndex].getType() == type) {
                fields[hintIndex].setAccessible(true);
                return fields[hintIndex].get(instance);
            }
            for (Field f : fields) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (f.getType() == type) {
                    f.setAccessible(true);
                    return f.get(instance);
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean isClickCallbackType(Class<?> type) {
        if (!type.isInterface()) return false;
        if (type == View.OnClickListener.class || type == Runnable.class) return true;
        if (CharSequence.class.isAssignableFrom(type)
            || Collection.class.isAssignableFrom(type)
            || Iterable.class.isAssignableFrom(type)
            || Map.class.isAssignableFrom(type)
            || type == Comparable.class) {
            return false;
        }
        String name = type.getName();
        if (name.contains("Parcelable")
            || name.contains("Serializable")
            || name.contains("FolderKey")
            || name.contains("Icon")
            || name.contains("Badge")
            || name.contains("Style")
            || name.contains("Color")
            || name.contains("Drawable")
            || name.contains("Image")
            || name.contains("Provider")
            || name.contains("Supplier")
            || name.contains("Factory")
            || name.contains("Lazy")
            || name.contains("Comparator")
            || name.contains("Mapper")) {
            return false;
        }
        return name.contains("OnClick")
            || name.contains("ClickListener")
            || name.contains("ActionListener")
            || name.contains("Callback")
            || name.equals("kotlin.jvm.functions.Function0")
            || name.equals("kotlin.jvm.functions.Function1");
    }

    private static Object createClickProxy(Class<?> iface, Context context) {
        InvocationHandler handler = (proxy, method, args) -> {
            String mName = method.getName();
            if ("equals".equals(mName)) return proxy == (args != null && args.length > 0 ? args[0] : null);
            if ("hashCode".equals(mName)) return System.identityHashCode(proxy);
            if ("toString".equals(mName)) return MENU_ROW_MARKER;
            openFromMenu(context);
            return defaultPrimitive(method.getReturnType());
        };
        return Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface}, handler);
    }

    private static Object buildChatActionRow(Object target, int rowId, String rowName, String label, String iconA, String iconB) {
        try {
            for (Method m : target.getClass().getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 5 && p[0] == int.class && p[1] == String.class && p[2] == String.class && p[3] == String.class && p[4] == String.class) {
                    m.setAccessible(true);
                    return m.invoke(target, rowId, rowName, label, iconA, iconB);
                }
                if (p.length == 4 && p[0] == int.class && p[1] == String.class && p[2] == String.class && p[3] == String.class) {
                    m.setAccessible(true);
                    return m.invoke(target, rowId, rowName, label, iconA);
                }
            }
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't construct chat action row", error);
        }
        return null;
    }

    private static boolean hasIntFieldValue(Object obj, int expected) {
        if (obj == null) return false;
        for (Field f : obj.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType() != int.class) continue;
            try {
                f.setAccessible(true);
                if (f.getInt(obj) == expected) return true;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static boolean menuMentionsRowName(Object obj, String rowName) {
        for (Field f : obj.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType() != String.class) continue;
            try {
                f.setAccessible(true);
                if (rowName.equals(f.get(obj))) return true;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static Object findSummaryObject(Object menu, int depth) {
        if (menu == null || depth > 2) return null;
        for (Field f : menu.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            try {
                f.setAccessible(true);
                Object v = f.get(menu);
                if (v == null) continue;
                String typeName = f.getType().getName();
                String runtimeName = v.getClass().getName();
                if (typeName.contains("ThreadSummary") || typeName.contains("Summary")
                    || runtimeName.contains("ThreadSummary")) {
                    return v;
                }
                if (depth < 2 && (runtimeName.startsWith("com.facebook.") || runtimeName.startsWith("X."))) {
                    Object nested = findSummaryObject(v, depth + 1);
                    if (nested != null) return nested;
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static String extractThreadKey(Object summary) {
        for (Field f : summary.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            if (f.getType().getName().contains("ThreadKey")) {
                try {
                    f.setAccessible(true);
                    Object tk = f.get(summary);
                    if (tk != null) return tk.toString();
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static String extractRawName(Object summary) {
        String candidate = "";
        for (Field f : summary.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType() != String.class) continue;
            try {
                f.setAccessible(true);
                Object v = f.get(summary);
                if (v instanceof String) {
                    String s = ((String) v).trim();
                    if (!s.isEmpty() && s.length() < 80 && !s.contains("://")) {
                        if (candidate.isEmpty()) candidate = s;
                    }
                }
            } catch (Throwable ignored) {}
        }
        return candidate;
    }

    private static Object defaultPrimitive(Class<?> type) {
        if (type == boolean.class) return Boolean.FALSE;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        if (type == char.class) return (char) 0;
        if (type != null && "kotlin.Unit".equals(type.getName())) {
            try {
                return type.getField("INSTANCE").get(null);
            } catch (Throwable ignored) {}
        }
        return null;
    }
}
