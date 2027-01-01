package app.custom.scheduled;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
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
 * folder key tag, label, and Intent extras so HushMessenger is never overwritten or hidden.
 */
public final class ScheduledMenuHook {
    /** Distinct from Hush's "HU" + 5 (0x48550005). "CS" + 1 (chat row) & "CS" + 2 (Menu tab row). */
    public static final int MENU_TAB_ROW_ID = 0x43530002;
    public static final String MENU_ROW_MARKER = "custom_scheduled_menu_row";
    public static final String HOST_SCREEN_EXTRA = "app.custom.scheduled.screen";
    public static final String HOST_SCREEN_VALUE = "custom_scheduled";
    public static final String SCREEN_HOST = "com.facebook.messaging.about.preference.NeueAboutPreferenceActivity";

    private static final Map<Object, Boolean> OUR_ROWS = Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile Application application;
    private static volatile boolean initialized;

    private ScheduledMenuHook() {}

    /** Called from Application.onCreate. Initializes prefs and re-arms alarms off the main thread. */
    public static void onApplicationCreated(Application app) {
        if (app == null) return;
        application = app;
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
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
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
            if (isOurMenuRow(existing)) return null;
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
                    if (isOurMenuRow(row)) return sections;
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

    /** Handles row tap when Messenger routes Menu tab / Drawer clicks centrally via SettingsFolderKey. */
    public static boolean handleMenuClickArgs(Object arg0, Object arg1) {
        return handleMenuClickSingle(arg0) || handleMenuClickSingle(arg1);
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

    private static boolean viewMatchesOurRow(View view, Context ctx) {
        if (view == null) return false;
        CharSequence cd = view.getContentDescription();
        if (cd != null && MENU_ROW_MARKER.contentEquals(cd)) return true;
        String label = ScheduledUi.menuRowLabel(ctx != null ? ctx : resolveContext());
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && label.equalsIgnoreCase(text.toString().trim())) {
                return true;
            }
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
        String name = type.getName();
        return name.contains("Function") || name.contains("Listener") || name.contains("Callback") || type.getDeclaredMethods().length == 1;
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
