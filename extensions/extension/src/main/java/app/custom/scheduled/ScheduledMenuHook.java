package app.custom.scheduled;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import android.view.View;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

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
            if (context == null) return;
            ScheduledMessages.ensureInitialized(context);
            context.startActivity(createLaunchIntent(context, true));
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
     * Inserts our own Menu tab row right next to Messenger's Settings row (and HushMessenger's rows).
     * Never removes or modifies Hush's rows. Guards against duplicate insertion on list re-binds.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void injectMenuTabRow(List rows) {
        try {
            if (rows == null || rows.isEmpty()) return;
            Context context = resolveContext();
            if (context == null) return;
            ScheduledMessages.ensureInitialized(context);

            // Skip if our row is already present in this list instance.
            for (Object existing : rows) {
                if (isOurMenuRow(existing)) return;
            }

            // Locate Messenger's SettingsFolderKey row (the exact anchor HushMessenger places next to).
            int insertIndex = rows.size();
            Object templateRow = null;
            for (int i = 0; i < rows.size(); i++) {
                Object row = rows.get(i);
                if (row == null) continue;
                Object folderKey = findFolderKey(row);
                if (folderKey != null && folderKey.getClass().getName().endsWith("SettingsFolderKey")) {
                    templateRow = row;
                    insertIndex = i + 1;
                }
            }
            if (templateRow == null) return;

            String label = ScheduledUi.menuRowLabel(context);
            Object clonedRow = cloneMenuRow(context, templateRow, label);
            if (clonedRow == null) return;

            if (insertIndex > rows.size()) insertIndex = rows.size();
            rows.add(insertIndex, clonedRow);
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't inject Menu tab row", error);
        }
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
                    Object key = findFolderKey(row);
                    if (key != null && key.getClass().getName().endsWith("SettingsFolderKey")) {
                        hasSettingsAnchor = true;
                    }
                }
                if (!hasSettingsAnchor) continue;

                ArrayList<Object> copy = new ArrayList<>(sectionRows);
                injectMenuTabRow(copy);
                if (copy.size() != sectionRows.size()) {
                    listField.set(section, copy);
                    return sections;
                }
            }
        } catch (Throwable error) {
            Log.w(ScheduledMessages.LOG_TAG, "Can't inject side drawer row", error);
        }
        return sections;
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
        return application != null ? application.getApplicationContext() : null;
    }

    private static boolean isOurMenuRow(Object row) {
        if (row == null) return false;
        try {
            for (Field field : row.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                Object val = field.get(row);
                if (MENU_ROW_MARKER.equals(val)) return true;
                if (val instanceof Integer && ((Integer) val).intValue() == MENU_TAB_ROW_ID) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static Object findFolderKey(Object row) {
        if (row == null) return null;
        try {
            for (Field field : row.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                if (field.getType().getName().endsWith("DrawerFolderKey")) {
                    field.setAccessible(true);
                    return field.get(row);
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Field findSingleListField(Object owner) {
        if (owner == null) return null;
        Field found = null;
        for (Field field : owner.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || field.getType() != List.class) continue;
            if (found != null) return null;
            found = field;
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

    /**
     * Clones Messenger's Menu row shape using its own declared constructor, replacing only:
     * - the single String title field -> our localized label
     * - click callback / listener -> opens ScheduledActivity in multi-recipient Menu mode
     * - distinct numeric id / marker tag -> MENU_TAB_ROW_ID (0x43530002)
     */
    private static Object cloneMenuRow(Context context, Object template, String title) {
        Class<?> cls = template.getClass();
        Field[] fields = cls.getDeclaredFields();
        for (Constructor<?> ctor : cls.getDeclaredConstructors()) {
            try {
                ctor.setAccessible(true);
                Class<?>[] pTypes = ctor.getParameterTypes();
                Object[] args = new Object[pTypes.length];
                boolean titleReplaced = false;
                boolean clickReplaced = false;
                int idReplaced = 0;

                for (int i = 0; i < pTypes.length; i++) {
                    Class<?> pt = pTypes[i];
                    Object sample = findFieldValueMatching(template, fields, pt, i);
                    if (pt == String.class && !titleReplaced) {
                        args[i] = title;
                        titleReplaced = true;
                    } else if (pt == int.class && idReplaced == 0 && sample instanceof Integer && ((Integer) sample) > 0) {
                        args[i] = MENU_TAB_ROW_ID;
                        idReplaced++;
                    } else if (isClickCallbackType(pt) && !clickReplaced) {
                        args[i] = createClickProxy(pt, context);
                        clickReplaced = true;
                    } else {
                        args[i] = sample != null ? sample : defaultPrimitive(pt);
                    }
                }
                Object built = ctor.newInstance(args);
                // Tag the String content description or auxiliary String field if present without replacing title.
                for (Field f : fields) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    if (f.getType() == int.class && idReplaced == 0) {
                        f.setInt(built, MENU_TAB_ROW_ID);
                        idReplaced++;
                    } else if (f.getType() == Object.class && f.get(built) == null) {
                        f.set(built, MENU_ROW_MARKER);
                    }
                }
                return built;
            } catch (Throwable ignored) {
                // Try next constructor overload.
            }
        }
        return null;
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
