package app.custom.scheduled;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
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
 * Independent Menu tab, side navigation drawer, chat long-press row, and Root Mount host hook.
 * Placed right beside HushMessenger's Settings/Controls row in the Menu tab using our own ROW_ID,
 * folder key tag, label, Window touch interceptor, and Intent extras so HushMessenger is never overwritten or hidden.
 */
public final class ScheduledMenuHook {
    /** Distinct from Hush's "HU" + 5 (0x48550005). "CS" + 1 (chat row) & "CS" + 2 (Menu tab row). */
    public static final int MENU_TAB_ROW_ID = 0x43530002;
    public static final String MENU_ROW_MARKER = "custom_scheduled_menu_row";
    public static final String HOST_SCREEN_EXTRA = "app.custom.scheduled.screen";
    public static final String HOST_SCREEN_VALUE = "custom_scheduled";
    public static final String SCREEN_HOST = "com.facebook.messaging.about.preference.NeueAboutPreferenceActivity";

    private static final Map<Object, Boolean> OUR_ROWS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Window, Boolean> WRAPPED_WINDOWS = Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile Application application;
    private static volatile boolean initialized;
    private static volatile boolean lifecycleHooked;
    private static volatile boolean menuRowInjected;
    private static volatile long lastOurMenuTapUptimeMs;

    private ScheduledMenuHook() {}

    /** Called from Application.onCreate. Initializes prefs, window touch hook, and re-arms alarms off the main thread. */
    public static void onApplicationCreated(Application app) {
        if (app == null) return;
        application = app;
        ensureLifecycleHooked(app);
        if (initialized) return;
        initialized = true;
        try {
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
        if (!(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        return intent;
    }

    public static void openFromMenu(Context context) {
        try {
            Context ctx = context != null ? context : resolveContext();
            if (ctx == null) return;
            ScheduledMessages.ensureInitialized(ctx);
            ctx.startActivity(createLaunchIntent(ctx, true));
        } catch (Throwable error) {
            Log.e(ScheduledMessages.LOG_TAG, "Can't open Scheduled messages from Menu", error);
        }
    }

    public static void openForSingleChat(Context context, String threadKey, String chatName) {
        try {
            if (context == null || threadKey == null || threadKey.isEmpty()) return;
            ScheduledMessages.ensureInitialized(context);
            Intent intent = createLaunchIntent(context, false)
                .putExtra(ScheduledMessages.OPEN_EXTRA, threadKey)
                .putExtra(ScheduledMessages.NAME_EXTRA, chatName == null ? "" : chatName);
            context.startActivity(intent);
        } catch (Throwable error) {
            Log.e(ScheduledMessages.LOG_TAG, "Can't open Scheduled messages for chat", error);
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

    /** Variant for Menu tab builders returning Guava ImmutableList directly. */
    @SuppressWarnings("rawtypes")
    public static List injectMenuTabImmutableList(List rows) {
        List updated = injectMenuTabList(rows);
        if (updated == null) return null;
        if (!updated.getClass().getName().contains("ImmutableList")) {
            return toImmutableList(updated);
        }
        return updated;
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
                    Object finalValue = listField.getType().getName().contains("ImmutableList")
                        || value.getClass().getName().contains("ImmutableList")
                        ? toImmutableList(updated)
                        : updated;
                    listField.set(section, finalValue);
                    menuRowInjected = true;
                    ensureLifecycleHooked(context);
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
        List updated = injectDrawerSections(sections);
        if (updated == null) return null;
        if (!updated.getClass().getName().contains("ImmutableList")) {
            return toImmutableList(updated);
        }
        return updated;
    }

    /** Handles row tap when Messenger routes Menu tab / Drawer clicks via SettingsFolderKey handler. */
    public static boolean handleMenuClickArgs(Object arg0, Object arg1) {
        return handleMenuClickThisAndArgs(null, arg0, arg1);
    }

    public static boolean handleMenuClickThisAndArgs(Object self, Object arg0, Object arg1) {
        if (handleMenuClickSingle(arg0) || handleMenuClickSingle(arg1) || handleMenuClickSingle(self)) {
            return true;
        }
        if (menuRowInjected && (SystemClock.uptimeMillis() - lastOurMenuTapUptimeMs) < 1200L) {
            if (isSettingsKeyOrRow(arg0) || isSettingsKeyOrRow(arg1) || isSettingsKeyOrRow(self)) {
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
                        wrapActivityWindow(activity);
                    }
                    @Override public void onActivityStarted(Activity activity) {
                        wrapActivityWindow(activity);
                    }
                    @Override public void onActivityResumed(Activity activity) {
                        wrapActivityWindow(activity);
                    }
                    @Override public void onActivityPaused(Activity activity) {}
                    @Override public void onActivityStopped(Activity activity) {}
                    @Override public void onActivitySaveInstanceState(Activity activity, Bundle outState) {}
                    @Override public void onActivityDestroyed(Activity activity) {
                        if (activity != null && activity.getWindow() != null) {
                            WRAPPED_WINDOWS.remove(activity.getWindow());
                        }
                    }
                });
            } catch (Throwable error) {
                Log.w(ScheduledMessages.LOG_TAG, "Can't register activity lifecycle callbacks", error);
            }
        }
        if (WRAPPED_WINDOWS.isEmpty()) {
            Runnable attachTask = ScheduledMenuHook::wrapActiveActivitiesNow;
            if (Looper.myLooper() == Looper.getMainLooper()) {
                attachTask.run();
            } else {
                new Handler(Looper.getMainLooper()).post(attachTask);
            }
        }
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
                    wrapActivityWindow((Activity) actObj);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void wrapActivityWindow(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        if (activity instanceof ScheduledActivity) return;
        Window window = activity.getWindow();
        if (window == null || Boolean.TRUE.equals(WRAPPED_WINDOWS.get(window))) return;
        Window.Callback original = window.getCallback();
        if (original == null) return;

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
                    touchState[2] = (menuRowInjected && isPointOnOurMenuRow(activity, touchState[0], touchState[1])) ? 1f : 0f;
                } else if (action == MotionEvent.ACTION_MOVE) {
                    if (touchState[2] == 1f && touchState[3] == 0f) {
                        float dx = ev.getRawX() - touchState[0];
                        float dy = ev.getRawY() - touchState[1];
                        if ((dx * dx + dy * dy) > touchSlopSq) {
                            touchState[3] = 1f;
                        }
                    }
                } else if (action == MotionEvent.ACTION_CANCEL) {
                    touchState[2] = 0f;
                    touchState[3] = 0f;
                } else if (action == MotionEvent.ACTION_UP) {
                    boolean shouldOpen = touchState[2] == 1f
                        && touchState[3] == 0f
                        && menuRowInjected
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
            window.setCallback(wrapper);
            WRAPPED_WINDOWS.put(window, Boolean.TRUE);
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
        try {
            Window window = activity.getWindow();
            if (window == null) return false;
            View decor = window.getDecorView();
            if (decor == null || decor.getVisibility() != View.VISIBLE) return false;

            ArrayList<View> hitPath = new ArrayList<>();
            int[] tmpLoc = new int[2];
            collectHitPath(decor, rawX, rawY, tmpLoc, hitPath);
            if (hitPath.isEmpty()) return false;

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
        } catch (Throwable ignored) {}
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
            invokeTextMethodIfPresent(view, "getTextList", out);
            invokeTextMethodIfPresent(view, "getText", out);

            Class<?> cls = view.getClass();
            for (int hop = 0; hop < 3 && cls != null && cls != ViewGroup.class && cls != View.class; hop++) {
                for (Field f : cls.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    String fn = f.getName();
                    if (!fn.contains("Mount") && !fn.contains("Drawable") && !fn.contains("Text") && !fn.contains("Content")) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        Object val = f.get(view);
                        extractTextFromMountHolder(val, viewScreenTop, rawY, out, 0);
                    } catch (Throwable ignored) {}
                }
                cls = cls.getSuperclass();
            }
        } catch (Throwable ignored) {}
    }

    private static void extractTextFromMountHolder(
        Object obj,
        int viewScreenTop,
        float rawY,
        List<String> out,
        int depth
    ) {
        if (obj == null || depth > 2) return;
        if (obj instanceof CharSequence) {
            out.add(obj.toString());
            return;
        }
        if (obj instanceof Layout) {
            CharSequence lt = ((Layout) obj).getText();
            if (lt != null) out.add(lt.toString());
            return;
        }
        if (obj instanceof Drawable) {
            Rect b = ((Drawable) obj).getBounds();
            if (!b.isEmpty()) {
                int absTop = viewScreenTop + b.top;
                int absBottom = viewScreenTop + b.bottom;
                if (rawY < absTop - 16f || rawY > absBottom + 16f) return;
            }
            invokeTextMethodIfPresent(obj, "getTextList", out);
            invokeTextMethodIfPresent(obj, "getText", out);
            for (Field f : obj.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                Class<?> ft = f.getType();
                if (CharSequence.class.isAssignableFrom(ft) || Layout.class.isAssignableFrom(ft)) {
                    try {
                        f.setAccessible(true);
                        extractTextFromMountHolder(f.get(obj), viewScreenTop, rawY, out, depth + 1);
                    } catch (Throwable ignored) {}
                }
            }
            return;
        }
        if (obj instanceof Object[]) {
            for (Object item : (Object[]) obj) {
                extractTextFromMountHolder(item, viewScreenTop, rawY, out, depth + 1);
            }
            return;
        }
        if (obj instanceof Collection) {
            for (Object item : (Collection<?>) obj) {
                extractTextFromMountHolder(item, viewScreenTop, rawY, out, depth + 1);
            }
            return;
        }
        // Handle SparseArray / SparseArrayCompat via size() + valueAt(int)
        try {
            Method sizeMethod = obj.getClass().getMethod("size");
            Method valueAtMethod = obj.getClass().getMethod("valueAt", int.class);
            Object sizeObj = sizeMethod.invoke(obj);
            if (sizeObj instanceof Integer) {
                int n = Math.min((Integer) sizeObj, 32);
                for (int i = 0; i < n; i++) {
                    extractTextFromMountHolder(valueAtMethod.invoke(obj, i), viewScreenTop, rawY, out, depth + 1);
                }
                return;
            }
        } catch (Throwable ignored) {}

        // Handle MountItem wrapping mContent / mDrawable / CharSequence
        String clsName = obj.getClass().getName();
        if (clsName.contains("MountItem") || clsName.startsWith("com.facebook.litho.")) {
            for (Field f : obj.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(obj);
                    if (v instanceof Drawable || v instanceof CharSequence || v instanceof Layout) {
                        extractTextFromMountHolder(v, viewScreenTop, rawY, out, depth + 1);
                    }
                } catch (Throwable ignored) {}
            }
        }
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
     * Uses reflection so this package has zero compile-time dependency on HushMessenger classes.
     */
    public static void injectChatLongPressRow(Object target, ArrayList<Object> rows) {
        try {
            if (target == null || rows == null) return;
            Context context = resolveContext();
            if (context == null || !ScheduledMessages.ready()) return;
            ScheduledMessages.ensureInitialized(context);

            for (Object existing : rows) {
                if (hasIntFieldValue(existing, ScheduledMessages.ROW_ID)) return;
            }

            Object row = buildChatActionRow(
                target,
                ScheduledMessages.ROW_ID,
                ScheduledMessages.ROW_NAME,
                ScheduledUi.str(context, "scheduled_messages_row"),
                "CALENDAR",
                "CLOCK"
            );
            if (row == null) return;
            int place = Math.min(rows.size(), 4);
            rows.add(place, row);
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't add chat long-press Schedule row", error);
        }
    }

    /** Handles tap on our chat long-press row (0x43530001). Returns true when consumed. */
    public static boolean handleChatLongPressTap(Object menu) {
        try {
            if (menu == null) return false;
            Context context = resolveContext();
            if (context == null) return false;
            if (!hasIntFieldValue(menu, ScheduledMessages.ROW_ID) && !menuMentionsRowName(menu, ScheduledMessages.ROW_NAME)) {
                return false;
            }
            Object summary = findSummaryObject(menu);
            if (summary == null) return false;
            String threadKey = extractThreadKey(summary);
            if (threadKey == null || threadKey.isEmpty()) return false;
            String preferredName = ChatLookup.resolvePreferredName(context, threadKey, extractRawName(summary));
            openForSingleChat(context, threadKey, preferredName);
            return true;
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't open single-chat scheduler", error);
            return false;
        }
    }

    private static Context resolveContext() {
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
        if (Boolean.TRUE.equals(OUR_ROWS.get(row))) return true;
        try {
            for (Field field : row.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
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
        Object hushFallback = null;
        Object textFallback = null;
        String ourLabel = ScheduledUi.menuRowLabel(context).toLowerCase();
        for (Object row : rows) {
            if (row == null) continue;
            if (isSettingsAnchorRow(row)) return row;
            for (String s : collectRowStrings(row)) {
                String lower = s.trim().toLowerCase();
                if (lower.equals(ourLabel)) continue;
                if (lower.contains("hush")) hushFallback = row;
                if (lower.equals("settings") || lower.equals("cài đặt") || lower.equals("settings & privacy")) {
                    textFallback = row;
                }
            }
        }
        return hushFallback != null ? hushFallback : textFallback;
    }

    private static Object findFolderKey(Object row, int depth) {
        if (row == null || depth > 1) return null;
        try {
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
        try {
            Class<?> cls = Class.forName("com.google.common.collect.ImmutableList");
            Method copyOf = cls.getMethod("copyOf", Collection.class);
            Object res = copyOf.invoke(null, source);
            if (res instanceof List) return (List) res;
        } catch (Throwable ignored) {}
        return source;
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
                ctor.setAccessible(true);
                Class<?>[] pTypes = ctor.getParameterTypes();
                Object[] args = new Object[pTypes.length];

                // Pre-scan String parameter samples so we replace the human-readable title, not an internal id.
                int titleParamIdx = findBestTitleParamIndex(pTypes, template, fields);
                boolean clickReplaced = false;
                int intIdReplaced = 0;
                int longIdReplaced = 0;

                for (int i = 0; i < pTypes.length; i++) {
                    Class<?> pt = pTypes[i];
                    Object sample = findFieldValueMatching(template, fields, pt, i);
                    if (pt == String.class) {
                        if (i == titleParamIdx) {
                            args[i] = title;
                        } else if (sample instanceof String && isSettingsText((String) sample)) {
                            args[i] = title;
                        } else if (sample instanceof String && looksLikeSlugId((String) sample)) {
                            args[i] = MENU_ROW_MARKER;
                        } else {
                            args[i] = sample;
                        }
                    } else if (pt == int.class && intIdReplaced == 0 && sample instanceof Integer && ((Integer) sample) > 0) {
                        args[i] = MENU_TAB_ROW_ID;
                        intIdReplaced++;
                    } else if (pt == long.class && longIdReplaced == 0 && sample instanceof Long && ((Long) sample) > 0L) {
                        args[i] = (long) MENU_TAB_ROW_ID;
                        longIdReplaced++;
                    } else if (isClickCallbackType(pt) && !clickReplaced) {
                        args[i] = createClickProxy(pt, context);
                        clickReplaced = true;
                    } else {
                        args[i] = sample != null ? sample : defaultPrimitive(pt);
                    }
                }
                Object built = ctor.newInstance(args);
                for (Field f : fields) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    if (f.getType() == int.class && intIdReplaced == 0) {
                        f.setInt(built, MENU_TAB_ROW_ID);
                        intIdReplaced++;
                    } else if (f.getType() == long.class && longIdReplaced == 0) {
                        f.setLong(built, (long) MENU_TAB_ROW_ID);
                        longIdReplaced++;
                    } else if (!clickReplaced && isClickCallbackType(f.getType())) {
                        f.set(built, createClickProxy(f.getType(), context));
                        clickReplaced = true;
                    } else if (f.getType() == Object.class && f.get(built) == null) {
                        f.set(built, MENU_ROW_MARKER);
                    }
                }
                OUR_ROWS.put(built, Boolean.TRUE);
                return built;
            } catch (Throwable ignored) {
                // Try next constructor overload.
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
            || name.contains("Image")) {
            return false;
        }
        return name.contains("Function")
            || name.contains("Listener")
            || name.contains("Callback")
            || name.contains("Click")
            || name.contains("Action")
            || type.getDeclaredMethods().length == 1;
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

    private static Object findSummaryObject(Object menu) {
        for (Field f : menu.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            String typeName = f.getType().getName();
            if (typeName.contains("ThreadSummary") || typeName.contains("Summary")) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(menu);
                    if (v != null) return v;
                } catch (Throwable ignored) {}
            }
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
        return null;
    }
}
