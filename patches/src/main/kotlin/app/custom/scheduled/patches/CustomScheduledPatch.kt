package app.custom.scheduled.patches

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import org.w3c.dom.Element

private const val EXT_PKG = "Lapp/custom/scheduled"
private const val ACTIVITY_CLASS = "app.custom.scheduled.ScheduledActivity"
private const val RECEIVER_CLASS = "app.custom.scheduled.ScheduledSendReceiver"
private const val ACTION_SEND = "app.custom.scheduled.ACTION_SEND"
private const val THREAD_EXTRA = "thread_key_string"
private const val SCREEN_HOST = "com.facebook.messaging.about.preference.NeueAboutPreferenceActivity"
private const val HOST_EXTRA = "app.custom.scheduled.screen"

/**
 * Matches Messenger's notification reply sender that reads "thread_key_string"
 * from the reply Intent and dispatches a text message through MSYS/encrypted pipeline
 * (preferring Future/ListenableFuture return types like HushMessenger's settled() contract).
 */
internal object NotificationReplyFutureFingerprint : Fingerprint(
    strings = listOf(THREAD_EXTRA),
    custom = { method, _ ->
        method.name != "<init>" && method.name != "<clinit>" &&
            method.parameterTypes.contains("Landroid/content/Intent;") &&
            method.parameterTypes.contains("Ljava/lang/String;") &&
            (method.returnType.contains("Future;") || method.returnType.contains("ListenableFuture;"))
    }
)

internal object NotificationReplySendFingerprint : Fingerprint(
    strings = listOf(THREAD_EXTRA),
    custom = { method, _ ->
        method.name != "<init>" && method.name != "<clinit>" &&
            method.parameterTypes.contains("Landroid/content/Intent;") &&
            method.parameterTypes.contains("Ljava/lang/String;")
    }
)

internal object NotificationReplyIntentOnlyFingerprint : Fingerprint(
    strings = listOf(THREAD_EXTRA),
    custom = { method, _ ->
        method.name != "<init>" && method.name != "<clinit>" &&
            method.parameterTypes.contains("Landroid/content/Intent;")
    }
)

internal object NotificationReplyDirectActionFingerprint : Fingerprint(
    strings = listOf("direct_reply"),
    custom = { method, _ ->
        method.name != "<init>" && method.name != "<clinit>" &&
            method.parameterTypes.contains("Landroid/content/Intent;")
    }
)

internal object NotificationReplyRemoteInputFingerprint : Fingerprint(
    custom = { method, classDef ->
        method.name != "<init>" && method.name != "<clinit>" &&
            classDef.type.startsWith("Lcom/facebook/") &&
            method.parameterTypes.contains("Landroid/content/Intent;") &&
            method.parameterTypes.contains("Ljava/lang/String;") &&
            method.implementation?.instructions?.any { insn ->
                val ref = (insn as? ReferenceInstruction)?.reference?.toString() ?: return@any false
                ref.contains("RemoteInput") || ref.contains("getStringExtra")
            } == true
    }
)

/**
 * Matches Messenger's chat long-press context menu builder where menu rows
 * (ArrayList<Object>) are assembled before presenting the bottom sheet.
 * Note: on Messenger 591.x, CALENDAR / CLOCK are enum references (NOT necessarily CONST_STRING).
 */
internal object ChatContextMenuBuildFingerprint : Fingerprint(
    returnType = "V",
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            method.name != "<init>" && method.name != "<clinit>" &&
            !classDef.type.contains("Inbox") &&
            !classDef.type.contains("ThreadList") &&
            !classDef.type.contains("Contacts") &&
            !classDef.type.contains("Search") &&
            method.parameterTypes.any { it == "Ljava/util/ArrayList;" } &&
            method.implementation?.instructions?.any { insn ->
                val ref = (insn as? ReferenceInstruction)?.reference?.toString() ?: return@any false
                val cleaned = ref.trim('"')
                cleaned == "CALENDAR" || cleaned == "CLOCK" ||
                    cleaned == "archive_thread" || cleaned == "mute_thread" || cleaned == "mark_as_unread" ||
                    ref.contains("->CALENDAR:") || ref.contains("->CLOCK:")
            } == true
    }
)

/**
 * Fallback chat long-press menu builder matching List / ArrayList / ImmutableList across Messenger 591.x & Hush clones.
 * Requires explicit chat-menu action icons/slugs so inbox/thread lists are NEVER hooked.
 */
internal object ChatContextMenuListFingerprint : Fingerprint(
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            method.name != "<init>" && method.name != "<clinit>" &&
            !classDef.type.contains("Inbox") &&
            !classDef.type.contains("ThreadList") &&
            !classDef.type.contains("Contacts") &&
            !classDef.type.contains("Search") &&
            (method.returnType == "Ljava/util/List;" ||
                method.returnType == "Ljava/util/ArrayList;" ||
                method.returnType == "Lcom/google/common/collect/ImmutableList;" ||
                (method.returnType == "V" &&
                    method.parameterTypes.any { it == "Ljava/util/List;" || it == "Ljava/util/ArrayList;" })) &&
            method.implementation?.instructions?.any { insn ->
                val ref = (insn as? ReferenceInstruction)?.reference?.toString() ?: return@any false
                val cleaned = ref.trim('"')
                cleaned == "archive_thread" || cleaned == "mute_thread" || cleaned == "mark_as_unread" ||
                    ref.contains("->CALENDAR:") || ref.contains("->CLOCK:")
            } == true
    }
)

/**
 * Fallback chat long-press menu builder using Guava ImmutableList.Builder.
 */
internal object ChatContextMenuBuilderFingerprint : Fingerprint(
    returnType = "V",
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            method.name != "<init>" && method.name != "<clinit>" &&
            !classDef.type.contains("Inbox") &&
            !classDef.type.contains("ThreadList") &&
            method.parameterTypes.any { it == "Lcom/google/common/collect/ImmutableList\$Builder;" } &&
            method.implementation?.instructions?.any { insn ->
                val ref = (insn as? ReferenceInstruction)?.reference?.toString() ?: return@any false
                val cleaned = ref.trim('"')
                cleaned == "archive_thread" || cleaned == "mute_thread" || cleaned == "mark_as_unread" ||
                    ref.contains("->CALENDAR:") || ref.contains("->CLOCK:")
            } == true
    }
)

/**
 * Matches Messenger's chat long-press menu click handler receiving the menu model or View.
 */
internal object ChatContextMenuTapFingerprint : Fingerprint(
    returnType = "V",
    parameters = listOf("Landroid/view/View;"),
    strings = listOf("thread_key"),
    custom = { _, classDef ->
        classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")
    }
)

/**
 * Matches Messenger 591.x integer-ID chat long-press action dispatchers (switch on menu item id).
 * Requires explicit chat-action strings or CALENDAR/CLOCK enum references to avoid unrelated switch methods.
 */
internal object ChatContextMenuTapIdFingerprint : Fingerprint(
    returnType = "V",
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            method.name != "<init>" && method.name != "<clinit>" &&
            !classDef.type.contains("Inbox") &&
            !classDef.type.contains("ThreadList") &&
            method.parameterTypes.contains("I") &&
            method.implementation?.instructions?.any { insn ->
                insn.opcode == Opcode.PACKED_SWITCH || insn.opcode == Opcode.SPARSE_SWITCH
            } == true &&
            method.implementation?.instructions?.any { insn ->
                val ref = (insn as? ReferenceInstruction)?.reference?.toString() ?: return@any false
                val cleaned = ref.trim('"')
                cleaned == "archive_thread" || cleaned == "mute_thread" || cleaned == "mark_as_unread" ||
                    ref.contains("->CALENDAR:") || ref.contains("->CLOCK:")
            } == true
    }
)

/**
 * Fallback chat long-press click handler accepting 1..3 parameters in LX/ or messaging packages.
 */
internal object ChatContextMenuTapAltFingerprint : Fingerprint(
    returnType = "V",
    strings = listOf("thread_key"),
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            method.name != "<init>" && method.name != "<clinit>" &&
            !classDef.type.contains("Inbox") &&
            !classDef.type.contains("ThreadList") &&
            method.parameterTypes.size in 1..3 &&
            method.parameterTypes.none {
                it == "Ljava/util/List;" ||
                    it == "Ljava/util/ArrayList;" ||
                    it == "Lcom/google/common/collect/ImmutableList;" ||
                    it == "Lcom/google/common/collect/ImmutableList\$Builder;"
            }
    }
)

/**
 * Matches Messenger's Menu tab row list builder taking a mutable List/ArrayList (void return).
 * Note: SettingsFolderKey is referenced as a class/field/method descriptor (NOT Opcode.CONST_STRING).
 */
internal object MenuTabRowsVoidFingerprint : Fingerprint(
    returnType = "V",
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            method.parameterTypes.any { it == "Ljava/util/List;" || it == "Ljava/util/ArrayList;" } &&
            method.implementation?.instructions?.any { insn ->
                (insn as? ReferenceInstruction)?.reference?.toString()?.contains("SettingsFolderKey") == true
            } == true
    }
)

/**
 * Matches Messenger's Menu tab row list builder returning a List or Guava ImmutableList.
 */
internal object MenuTabRowsReturnListFingerprint : Fingerprint(
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            (method.returnType == "Ljava/util/List;" ||
                method.returnType == "Ljava/util/ArrayList;" ||
                method.returnType == "Lcom/google/common/collect/ImmutableList;") &&
            method.implementation?.instructions?.any { insn ->
                (insn as? ReferenceInstruction)?.reference?.toString()?.contains("SettingsFolderKey") == true
            } == true
    }
)

/**
 * Matches Messenger's Menu tab row builder populating an ImmutableList.Builder.
 */
internal object MenuTabRowsBuilderFingerprint : Fingerprint(
    returnType = "V",
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            method.parameterTypes.any { it == "Lcom/google/common/collect/ImmutableList\$Builder;" } &&
            method.implementation?.instructions?.any { insn ->
                (insn as? ReferenceInstruction)?.reference?.toString()?.contains("SettingsFolderKey") == true
            } == true
    }
)

/**
 * Fallback Menu tab matcher if SettingsFolderKey was renamed: matches DrawerFolderKey + Settings label.
 */
internal object MenuTabSettingsStringFallbackFingerprint : Fingerprint(
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            (method.returnType == "Ljava/util/List;" ||
                method.returnType == "Lcom/google/common/collect/ImmutableList;" ||
                method.parameterTypes.any { it == "Ljava/util/List;" || it == "Ljava/util/ArrayList;" }) &&
            method.implementation?.instructions?.any { insn ->
                (insn as? ReferenceInstruction)?.reference?.toString()?.contains("DrawerFolderKey") == true
            } == true &&
            method.implementation?.instructions?.any { insn ->
                val ref = (insn as? ReferenceInstruction)?.reference?.toString() ?: return@any false
                insn.opcode == Opcode.CONST_STRING &&
                    ref.trim('"').equals("Settings", ignoreCase = true)
            } == true
    }
)

/**
 * Matches Messenger's Menu tab / Drawer row click handler switching on SettingsFolderKey (void return).
 */
internal object MenuRowClickFingerprint : Fingerprint(
    returnType = "V",
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            method.name != "<init>" &&
            method.parameterTypes.size in 1..4 &&
            method.parameterTypes.none {
                it == "Ljava/util/List;" ||
                    it == "Ljava/util/ArrayList;" ||
                    it == "Lcom/google/common/collect/ImmutableList;" ||
                    it == "Lcom/google/common/collect/ImmutableList\$Builder;"
            } &&
            method.implementation?.instructions?.any { insn ->
                (insn as? ReferenceInstruction)?.reference?.toString()?.contains("SettingsFolderKey") == true
            } == true &&
            method.implementation?.instructions?.any { insn ->
                insn.opcode == Opcode.INSTANCE_OF ||
                    insn.opcode == Opcode.CHECK_CAST ||
                    (insn as? ReferenceInstruction)?.reference?.toString()?.contains("equals") == true
            } == true
    }
)

/**
 * Matches Kotlin Function / Litho @OnEvent Menu click handlers returning Object (Unit) and switching on SettingsFolderKey.
 */
internal object MenuRowClickObjectFingerprint : Fingerprint(
    returnType = "Ljava/lang/Object;",
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            method.name != "<init>" &&
            method.parameterTypes.size in 0..4 &&
            method.parameterTypes.none {
                it == "Ljava/util/List;" ||
                    it == "Ljava/util/ArrayList;" ||
                    it == "Lcom/google/common/collect/ImmutableList;" ||
                    it == "Lcom/google/common/collect/ImmutableList\$Builder;"
            } &&
            method.implementation?.instructions?.any { insn ->
                (insn as? ReferenceInstruction)?.reference?.toString()?.contains("SettingsFolderKey") == true
            } == true &&
            method.implementation?.instructions?.any { insn ->
                insn.opcode == Opcode.INSTANCE_OF ||
                    insn.opcode == Opcode.CHECK_CAST ||
                    (insn as? ReferenceInstruction)?.reference?.toString()?.contains("equals") == true
            } == true
    }
)

/**
 * Matches 0-arg click lambdas (Runnable / Function0) referencing SettingsFolderKey on instance state.
 */
internal object MenuRowClickZeroArgFingerprint : Fingerprint(
    returnType = "V",
    parameters = listOf(),
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            (method.accessFlags and 0x8) == 0 &&
            method.name != "<init>" &&
            method.implementation?.instructions?.any { insn ->
                (insn as? ReferenceInstruction)?.reference?.toString()?.contains("SettingsFolderKey") == true
            } == true
    }
)

/**
 * Matches boolean-returning Menu click handlers switching on SettingsFolderKey.
 */
internal object MenuRowClickBooleanFingerprint : Fingerprint(
    returnType = "Z",
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            method.name != "<init>" &&
            method.parameterTypes.size in 0..4 &&
            method.implementation?.instructions?.any { insn ->
                (insn as? ReferenceInstruction)?.reference?.toString()?.contains("SettingsFolderKey") == true
            } == true &&
            method.implementation?.instructions?.any { insn ->
                insn.opcode == Opcode.INSTANCE_OF ||
                    insn.opcode == Opcode.CHECK_CAST ||
                    (insn as? ReferenceInstruction)?.reference?.toString()?.contains("equals") == true
            } == true
    }
)

/**
 * Matches DrawerFolderKey click handlers (used on newer Menu tab / Side Drawer layouts).
 */
internal object MenuRowClickDrawerKeyFingerprint : Fingerprint(
    returnType = "V",
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            method.name != "<init>" &&
            method.parameterTypes.size in 1..4 &&
            method.parameterTypes.none {
                it == "Ljava/util/List;" ||
                    it == "Ljava/util/ArrayList;" ||
                    it == "Lcom/google/common/collect/ImmutableList;" ||
                    it == "Lcom/google/common/collect/ImmutableList\$Builder;"
            } &&
            method.implementation?.instructions?.any { insn ->
                (insn as? ReferenceInstruction)?.reference?.toString()?.contains("DrawerFolderKey") == true
            } == true &&
            method.implementation?.instructions?.any { insn ->
                insn.opcode == Opcode.INSTANCE_OF ||
                    insn.opcode == Opcode.CHECK_CAST ||
                    (insn as? ReferenceInstruction)?.reference?.toString()?.contains("equals") == true
            } == true
    }
)

internal object MenuRowClickDrawerObjectFingerprint : Fingerprint(
    returnType = "Ljava/lang/Object;",
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            method.name != "<init>" &&
            method.parameterTypes.size in 0..4 &&
            method.parameterTypes.none {
                it == "Ljava/util/List;" ||
                    it == "Ljava/util/ArrayList;" ||
                    it == "Lcom/google/common/collect/ImmutableList;" ||
                    it == "Lcom/google/common/collect/ImmutableList\$Builder;"
            } &&
            method.implementation?.instructions?.any { insn ->
                (insn as? ReferenceInstruction)?.reference?.toString()?.contains("DrawerFolderKey") == true
            } == true &&
            method.implementation?.instructions?.any { insn ->
                insn.opcode == Opcode.INSTANCE_OF ||
                    insn.opcode == Opcode.CHECK_CAST ||
                    (insn as? ReferenceInstruction)?.reference?.toString()?.contains("equals") == true
            } == true
    }
)

/**
 * Matches Messenger's side navigation drawer section list builder (accounts with drawer instead of Menu tab).
 */
internal object SideDrawerSectionsFingerprint : Fingerprint(
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            (method.returnType == "Ljava/util/List;" || method.returnType == "Lcom/google/common/collect/ImmutableList;") &&
            method.parameterTypes.any { it == "Ljava/util/List;" || it == "Lcom/google/common/collect/ImmutableList;" } &&
            method.implementation?.instructions?.any { insn ->
                val ref = (insn as? ReferenceInstruction)?.reference?.toString() ?: return@any false
                ref.contains("DrawerFolderKey")
            } == true
    }
)

/**
 * Matches Messenger's Application.onCreate so alarms are re-armed off the main thread
 * and Activity lifecycle tracking works on Root Mount installs too.
 */
internal object MessengerApplicationCreateFingerprint : Fingerprint(
    returnType = "V",
    parameters = listOf(),
    custom = { method, classDef ->
        method.name == "onCreate" &&
            (classDef.superclass == "Landroid/app/Application;" ||
                classDef.type.endsWith("Application;") ||
                classDef.type.contains("MessengerApplication"))
    }
)

/**
 * Matches Android AppComponentFactory.instantiateActivity for Root Mount fallback.
 * Uses a distinct extra ("app.custom.scheduled.screen") so HushMessenger's HostScreens is untouched.
 */
internal object ComponentFactoryActivityFingerprint : Fingerprint(
    returnType = "Landroid/app/Activity;",
    parameters = listOf("Ljava/lang/ClassLoader;", "Ljava/lang/String;", "Landroid/content/Intent;"),
    custom = { method, classDef ->
        method.name == "instantiateActivity" &&
            (classDef.superclass == "Landroid/app/AppComponentFactory;" ||
                classDef.type.contains("AppComponentFactory"))
    }
)

internal object NativeSendsReadyFingerprint : Fingerprint(
    returnType = "Z",
    parameters = listOf(),
    custom = { method, classDef ->
        classDef.type == "$EXT_PKG/ScheduledMessages;" && method.name == "nativeSendsReady"
    }
)

internal object NativeSendTextFingerprint : Fingerprint(
    returnType = "Ljava/lang/Object;",
    parameters = listOf("Landroid/content/Context;", "Landroid/content/Intent;", "Ljava/lang/String;"),
    custom = { method, classDef ->
        classDef.type == "$EXT_PKG/ScheduledMessages;" && method.name == "nativeSendText"
    }
)

internal object ReplyRouteSpecFingerprint : Fingerprint(
    returnType = "Ljava/lang/String;",
    parameters = listOf(),
    custom = { method, classDef ->
        classDef.type == "$EXT_PKG/ScheduledMessages;" && method.name == "replyRouteSpec"
    }
)

private val customScheduledResourcesPatch = resourcePatch(
    name = "Custom Scheduled Messages Resources"
) {
    execute {
        document("AndroidManifest.xml").use { doc ->
            val application = doc.getElementsByTagName("application").item(0) as? Element
                ?: throw PatchException("AndroidManifest.xml is missing <application>")

            val manifestRoot = doc.documentElement
            ensurePermission(doc, manifestRoot, "android.permission.SCHEDULE_EXACT_ALARM")
            ensurePermission(doc, manifestRoot, "android.permission.RECEIVE_BOOT_COMPLETED")
            ensurePermission(doc, manifestRoot, "android.permission.WAKE_LOCK")

            // Remove any stale copy of OUR components only (never touches HushMessenger entries).
            removeComponentByName(application, "receiver", RECEIVER_CLASS)
            removeComponentByName(application, "activity", ACTIVITY_CLASS)

            // 1. Unexported BroadcastReceiver for ACTION_SEND, BOOT_COMPLETED, MY_PACKAGE_REPLACED
            val receiver = doc.createElement("receiver").apply {
                setAttribute("android:name", RECEIVER_CLASS)
                setAttribute("android:enabled", "true")
                setAttribute("android:exported", "false")

                val filter = doc.createElement("intent-filter").apply {
                    listOf(
                        ACTION_SEND,
                        "android.intent.action.BOOT_COMPLETED",
                        "android.intent.action.MY_PACKAGE_REPLACED"
                    ).forEach { actionName ->
                        val action = doc.createElement("action")
                        action.setAttribute("android:name", actionName)
                        appendChild(action)
                    }
                }
                appendChild(filter)
            }
            application.appendChild(receiver)

            // 2. Unexported Dark Mode Activity with isolated taskAffinity and no history clutter
            val activity = doc.createElement("activity").apply {
                setAttribute("android:name", ACTIVITY_CLASS)
                setAttribute("android:enabled", "true")
                setAttribute("android:exported", "false")
                setAttribute("android:theme", "@android:style/Theme.Material.NoActionBar")
                setAttribute("android:taskAffinity", "app.custom.scheduled")
                setAttribute("android:excludeFromRecents", "true")
                setAttribute("android:configChanges", "orientation|screenSize|keyboardHidden|uiMode")
                setAttribute("android:windowSoftInputMode", "adjustResize")
            }
            application.appendChild(activity)
        }
    }
}

private fun ensurePermission(doc: org.w3c.dom.Document, root: Element, name: String) {
    val existing = root.getElementsByTagName("uses-permission")
    for (i in 0 until existing.length) {
        val node = existing.item(i) as? Element ?: continue
        if (node.getAttribute("android:name") == name) return
    }
    val perm = doc.createElement("uses-permission")
    perm.setAttribute("android:name", name)
    root.insertBefore(perm, root.firstChild)
}

private fun removeComponentByName(parent: Element, tagName: String, fqcn: String) {
    val nodes = parent.getElementsByTagName(tagName)
    val toRemove = mutableListOf<Element>()
    for (i in 0 until nodes.length) {
        val el = nodes.item(i) as? Element ?: continue
        if (el.getAttribute("android:name") == fqcn) toRemove.add(el)
    }
    toRemove.forEach { parent.removeChild(it) }
}

private fun paramRegCount(method: com.android.tools.smali.dexlib2.iface.Method): Int {
    val isStatic = (method.accessFlags and 0x8) != 0
    var count = if (isStatic) 0 else 1
    for (t in method.parameterTypes) {
        val ts = t.toString()
        count += if (ts == "J" || ts == "D") 2 else 1
    }
    return count
}

@Suppress("unused")
val customScheduledMessagesPatch = bytecodePatch(
    name = "Custom Scheduled Messages",
    description = "Independent offline scheduled messages (max 500, dark mode, edit, avatars/nicknames, Menu tab, chat long-press) supporting com.facebook.orca & cloned HushMessenger APKs."
) {
    compatibleWith("com.facebook.orca")
    dependsOn(customScheduledResourcesPatch)
    extendWith("extensions/custom-scheduled.rve")

    execute {
        // 1. Wire Messenger's own notification reply sender into ScheduledMessages.nativeSendText
        // Prefer Future/ListenableFuture return types (exact parity with Hush's settled() wait)
        val replyMethod = NotificationReplyFutureFingerprint.methodOrNull
            ?: NotificationReplySendFingerprint.methodOrNull
            ?: NotificationReplyIntentOnlyFingerprint.methodOrNull
            ?: NotificationReplyDirectActionFingerprint.methodOrNull
            ?: NotificationReplyRemoteInputFingerprint.methodOrNull

        if (replyMethod != null) {
            val nativeReady = NativeSendsReadyFingerprint.method
            nativeReady.addInstructions(
                0,
                """
                    const/4 v0, 0x1
                    return v0
                """.trimIndent()
            )

            val replyOwner = replyMethod.definingClass
            val replyName = replyMethod.name
            val replyParams = replyMethod.parameterTypes.joinToString("")
            val replyRet = replyMethod.returnType
            val isStaticReply = (replyMethod.accessFlags and 0x8) != 0

            // For non-static Messenger 591.x DI handlers, capture the live instance on init AND on call
            if (!isStaticReply) {
                val replyRegs = replyMethod.implementation?.registerCount ?: 0
                val replyPBase = replyRegs - paramRegCount(replyMethod)
                if (replyPBase >= 0) {
                    val capOp = if (replyPBase > 15) "invoke-static/range {p0 .. p0}" else "invoke-static {p0}"
                    replyMethod.addInstruction(
                        0,
                        "$capOp, $EXT_PKG/ScheduledMessages;->captureReplyTarget(Ljava/lang/Object;)V"
                    )
                }
                val ownerClass = mutableClassDefBy(replyOwner)
                for (ctor in ownerClass.methods) {
                    if (ctor.name != "<init>") continue
                    val ctorRegs = ctor.implementation?.registerCount ?: 0
                    val ctorPBase = ctorRegs - paramRegCount(ctor)
                    if (ctorPBase < 0) continue
                    val capOp = if (ctorPBase > 15) "invoke-static/range {p0 .. p0}" else "invoke-static {p0}"
                    val ctorInsns = ctor.implementation?.instructions?.toList().orEmpty()
                    for (idx in ctorInsns.indices.reversed()) {
                        if (ctorInsns[idx].opcode == Opcode.RETURN_VOID) {
                            ctor.addInstruction(
                                idx,
                                "$capOp, $EXT_PKG/ScheduledMessages;->captureReplyTarget(Ljava/lang/Object;)V"
                            )
                        }
                    }
                }
            }

            val nativeSend = NativeSendTextFingerprint.method
            val hasExpectedReplyParams =
                replyMethod.parameterTypes == listOf("Landroid/content/Intent;", "Ljava/lang/String;")
            nativeSend.addInstructions(
                0,
                if (isStaticReply && hasExpectedReplyParams) {
                    """
                        invoke-static {p1, p2}, $replyOwner->$replyName($replyParams)$replyRet
                        ${if (replyRet == "V") "sget-object v0, Ljava/lang/Boolean;->TRUE:Ljava/lang/Boolean;" else "move-result-object v0"}
                        return-object v0
                    """.trimIndent()
                } else {
                    """
                        invoke-static {p0, p1, p2}, $EXT_PKG/ScheduledMessages;->dispatchViaReplyService(Landroid/content/Context;Landroid/content/Intent;Ljava/lang/String;)Ljava/lang/Object;
                        move-result-object v0
                        return-object v0
                    """.trimIndent()
                }
            )

            // Store the exact method signature so dispatchViaReplyService works cleanly even if non-static or extra params.
            val routeMethod = ReplyRouteSpecFingerprint.method
            routeMethod.addInstructions(
                0,
                """
                    const-string v0, "$replyOwner|$replyName|$replyParams|$replyRet"
                    return-object v0
                """.trimIndent()
            )
        }

        // Helper to compute unique method signature key for deduplication
        fun methodKey(method: Method): String =
            "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})${method.returnType}"

        fun hasRefContaining(method: Method, needle: String): Boolean =
            method.implementation?.instructions?.any { insn ->
                (insn as? ReferenceInstruction)?.reference?.toString()?.contains(needle) == true
            } == true

        fun hasConstStringIn(method: Method, values: Set<String>): Boolean =
            method.implementation?.instructions?.any { insn ->
                if (insn.opcode != Opcode.CONST_STRING) return@any false
                val ref = (insn as? ReferenceInstruction)?.reference?.toString()?.trim('"') ?: return@any false
                ref in values
            } == true

        fun hasTypeSwitchInsn(method: Method): Boolean =
            method.implementation?.instructions?.any { insn ->
                insn.opcode == Opcode.INSTANCE_OF ||
                    insn.opcode == Opcode.CHECK_CAST ||
                    (insn as? ReferenceInstruction)?.reference?.toString()?.contains("equals") == true
            } == true

        fun isMessagingOrObfClass(classDef: ClassDef): Boolean =
            (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
                !classDef.type.contains("Inbox") &&
                !classDef.type.contains("ThreadList") &&
                !classDef.type.contains("Contacts") &&
                !classDef.type.contains("Search") &&
                !classDef.type.contains("ActiveNow") &&
                !classDef.type.contains("Story")

        val chatMenuActionSlugs = setOf(
            "archive_thread", "mute_thread", "mark_as_unread", "mark_unread",
            "delete_thread", "pin_thread", "ignore_messages", "block_user"
        )
        val chatMenuKeywords = setOf(
            "CALENDAR", "CLOCK", "archive_thread", "mute_thread",
            "mark_as_unread", "mark_unread", "delete_thread", "pin_thread"
        )

        fun hasChatMenuSignature(method: Method): Boolean {
            if (hasConstStringIn(method, chatMenuActionSlugs)) return true
            val hasCalendarOrClockEnum = hasRefContaining(method, "->CALENDAR:") || hasRefContaining(method, "->CLOCK:")
            val hasActionEnum = hasCalendarOrClockEnum ||
                hasRefContaining(method, "->BELL_OFF:") ||
                hasRefContaining(method, "->ARCHIVE:") ||
                hasRefContaining(method, "->TRASH:")
            if (!hasActionEnum) return false
            if (hasCalendarOrClockEnum && hasConstStringIn(method, setOf("thread_key", "CALENDAR", "CLOCK"))) {
                return true
            }
            return hasRefContaining(method, "ThreadKey") || hasRefContaining(method, "ThreadSummary")
        }

        // Collect strictly matching candidate class types (NEVER hook generic ThreadSummary/List methods)
        val menuVoidClasses = mutableSetOf<String>()
        val menuReturnListClasses = mutableSetOf<String>()
        val menuBuilderClasses = mutableSetOf<String>()
        val menuFallbackClasses = mutableSetOf<String>()
        val menuClickVoidClasses = mutableSetOf<String>()
        val menuClickObjectClasses = mutableSetOf<String>()
        val menuClickBoolClasses = mutableSetOf<String>()
        val drawerSectionClasses = mutableSetOf<String>()
        val chatMenuListClasses = mutableSetOf<String>()
        val chatMenuBuilderClasses = mutableSetOf<String>()
        val chatMenuTapClasses = mutableSetOf<String>()
        val chatMenuTapIdClasses = mutableSetOf<String>()

        classDefForEach { classDef ->
            if (!isMessagingOrObfClass(classDef)) return@classDefForEach
            for (method in classDef.methods) {
                if (method.name == "<init>" || method.name == "<clinit>") continue
                if (method.name == "equals" || method.name == "hashCode" || method.name == "toString" ||
                    method.name == "compareTo" || method.name == "describeContents" || method.name == "writeToParcel"
                ) continue
                val params = method.parameterTypes.map { it.toString() }
                val ret = method.returnType
                val hasSettingsKey = hasRefContaining(method, "SettingsFolderKey")
                val hasDrawerKey = hasRefContaining(method, "DrawerFolderKey")
                val hasListParam = params.any { it == "Ljava/util/List;" || it == "Ljava/util/ArrayList;" }
                val hasBuilderParam = params.any { it == "Lcom/google/common/collect/ImmutableList\$Builder;" }
                val returnsList = ret == "Ljava/util/List;" || ret == "Ljava/util/ArrayList;" ||
                    ret == "Lcom/google/common/collect/ImmutableList;"

                // Menu tab & Side Drawer builders (per original Hush MenuRows.java)
                if (hasSettingsKey) {
                    if (ret == "V" && hasListParam) menuVoidClasses.add(classDef.type)
                    if (returnsList) menuReturnListClasses.add(classDef.type)
                    if (ret == "V" && hasBuilderParam) menuBuilderClasses.add(classDef.type)
                }
                if (hasDrawerKey) {
                    if (returnsList && params.any { it == "Ljava/util/List;" || it == "Lcom/google/common/collect/ImmutableList;" }) {
                        drawerSectionClasses.add(classDef.type)
                    }
                    if ((returnsList || hasListParam) && method.implementation?.instructions?.any { insn ->
                            insn.opcode == Opcode.CONST_STRING &&
                                (insn as? ReferenceInstruction)?.reference?.toString()?.trim('"')
                                    ?.equals("Settings", ignoreCase = true) == true
                        } == true
                    ) {
                        menuFallbackClasses.add(classDef.type)
                    }
                }

                // Menu / Drawer click handlers: strictly require SettingsFolderKey to avoid hooking unrelated DrawerFolderKey code
                if (hasSettingsKey && !hasListParam && !hasBuilderParam && params.size <= 4) {
                    val isZeroArgInstance = params.isEmpty() && (method.accessFlags and 0x8) == 0
                    val isSwitchHandler = hasTypeSwitchInsn(method)
                    if (isZeroArgInstance || isSwitchHandler) {
                        when (ret) {
                            "V" -> menuClickVoidClasses.add(classDef.type)
                            "Ljava/lang/Object;" -> menuClickObjectClasses.add(classDef.type)
                            "Z" -> menuClickBoolClasses.add(classDef.type)
                        }
                    }
                }

                // Chat long-press menu builders: strictly require chat action slugs or CALENDAR/CLOCK enum + thread context
                if (hasChatMenuSignature(method)) {
                    if (returnsList || (ret == "V" && hasListParam)) chatMenuListClasses.add(classDef.type)
                    if (ret == "V" && hasBuilderParam) chatMenuBuilderClasses.add(classDef.type)
                }
                // Chat long-press tap handlers: strictly require explicit chat action slug or thread_key constant
                if (ret == "V" && !hasListParam && !hasBuilderParam && params.size in 1..4) {
                    if (hasConstStringIn(method, setOf("thread_key")) && hasConstStringIn(method, chatMenuActionSlugs)) {
                        chatMenuTapClasses.add(classDef.type)
                    }
                    if (params.contains("I") &&
                        hasChatMenuSignature(method) &&
                        method.implementation?.instructions?.any { insn ->
                            insn.opcode == Opcode.PACKED_SWITCH || insn.opcode == Opcode.SPARSE_SWITCH
                        } == true
                    ) {
                        chatMenuTapIdClasses.add(classDef.type)
                    }
                }
            }
        }

        // 2. Inject independent Menu tab entry right next to Messenger's Settings / HushMessenger row.
        val patchedMenuMethods = mutableSetOf<String>()

        fun hookMenuVoid(method: MutableMethod) {
            if (!patchedMenuMethods.add(methodKey(method))) return
            val regs = method.implementation?.registerCount ?: 0
            val pBase = regs - paramRegCount(method)
            if (pBase < 0) return
            val isStatic = (method.accessFlags and 0x8) != 0
            val listIndex = method.parameterTypes.indexOfFirst { it == "Ljava/util/List;" || it == "Ljava/util/ArrayList;" }
            if (listIndex < 0) return
            var regOffset = if (isStatic) 0 else 1
            for (i in 0 until listIndex) {
                val t = method.parameterTypes[i]
                regOffset += if (t == "J" || t == "D") 2 else 1
            }
            val listReg = "p$regOffset"
            val invokeOp = if (pBase + regOffset > 15) "invoke-static/range {$listReg .. $listReg}" else "invoke-static {$listReg}"
            val insns = method.implementation?.instructions?.toList().orEmpty()
            for (idx in insns.indices.reversed()) {
                if (insns[idx].opcode == Opcode.RETURN_VOID) {
                    method.addInstruction(
                        idx,
                        "$invokeOp, $EXT_PKG/ScheduledMenuHook;->injectMenuTabRow(Ljava/util/List;)V"
                    )
                }
            }
        }

        fun hookMenuReturnList(method: MutableMethod, hookName: String, immHookName: String) {
            if (!patchedMenuMethods.add(methodKey(method))) return
            val isImmutable = method.returnType == "Lcom/google/common/collect/ImmutableList;"
            val isArrayList = method.returnType == "Ljava/util/ArrayList;"
            if (!isImmutable && !isArrayList && method.returnType != "Ljava/util/List;") return
            val insns = method.implementation?.instructions?.toList().orEmpty()
            for (idx in insns.indices.reversed()) {
                val retInsn = insns[idx]
                if (retInsn.opcode == Opcode.RETURN_OBJECT && retInsn is OneRegisterInstruction) {
                    val reg = retInsn.registerA
                    if (reg > 255) continue
                    val invokeOp = if (reg > 15) "invoke-static/range {v$reg .. v$reg}" else "invoke-static {v$reg}"
                    val hookBody = when {
                        isImmutable -> """
                            $invokeOp, $EXT_PKG/ScheduledMenuHook;->$immHookName(Ljava/util/List;)Ljava/util/List;
                            move-result-object v$reg
                            check-cast v$reg, Lcom/google/common/collect/ImmutableList;
                        """.trimIndent()
                        isArrayList -> """
                            $invokeOp, $EXT_PKG/ScheduledMenuHook;->injectMenuTabArrayList(Ljava/util/List;)Ljava/util/ArrayList;
                            move-result-object v$reg
                            check-cast v$reg, Ljava/util/ArrayList;
                        """.trimIndent()
                        else -> """
                            $invokeOp, $EXT_PKG/ScheduledMenuHook;->$hookName(Ljava/util/List;)Ljava/util/List;
                            move-result-object v$reg
                        """.trimIndent()
                    }
                    method.addInstructions(idx, hookBody)
                }
            }
        }

        fun hookMenuBuilder(method: MutableMethod) {
            if (!patchedMenuMethods.add(methodKey(method))) return
            val regs = method.implementation?.registerCount ?: 0
            val pBase = regs - paramRegCount(method)
            if (pBase < 0) return
            val isStatic = (method.accessFlags and 0x8) != 0
            val builderIndex = method.parameterTypes.indexOfFirst { it == "Lcom/google/common/collect/ImmutableList\$Builder;" }
            if (builderIndex < 0) return
            var regOffset = if (isStatic) 0 else 1
            for (i in 0 until builderIndex) {
                val t = method.parameterTypes[i]
                regOffset += if (t == "J" || t == "D") 2 else 1
            }
            val builderReg = "p$regOffset"
            val invokeOp = if (pBase + regOffset > 15) "invoke-static/range {$builderReg .. $builderReg}" else "invoke-static {$builderReg}"
            val insns = method.implementation?.instructions?.toList().orEmpty()
            for (idx in insns.indices.reversed()) {
                if (insns[idx].opcode == Opcode.RETURN_VOID) {
                    method.addInstruction(
                        idx,
                        "$invokeOp, $EXT_PKG/ScheduledMenuHook;->injectMenuTabBuilder(Ljava/lang/Object;)V"
                    )
                }
            }
        }

        MenuTabRowsVoidFingerprint.methodOrNull?.let { hookMenuVoid(it) }
        MenuTabRowsReturnListFingerprint.methodOrNull?.let {
            hookMenuReturnList(it, "injectMenuTabList", "injectMenuTabImmutableList")
        }
        MenuTabRowsBuilderFingerprint.methodOrNull?.let { hookMenuBuilder(it) }

        for (type in menuVoidClasses) {
            for (m in mutableClassDefBy(type).methods) {
                if (m.name != "<init>" && m.returnType == "V" &&
                    m.parameterTypes.any { it == "Ljava/util/List;" || it == "Ljava/util/ArrayList;" } &&
                    hasRefContaining(m, "SettingsFolderKey")
                ) {
                    hookMenuVoid(m)
                }
            }
        }
        for (type in menuReturnListClasses) {
            for (m in mutableClassDefBy(type).methods) {
                if (m.name != "<init>" &&
                    (m.returnType == "Ljava/util/List;" || m.returnType == "Ljava/util/ArrayList;" ||
                        m.returnType == "Lcom/google/common/collect/ImmutableList;") &&
                    hasRefContaining(m, "SettingsFolderKey")
                ) {
                    hookMenuReturnList(m, "injectMenuTabList", "injectMenuTabImmutableList")
                }
            }
        }
        for (type in menuBuilderClasses) {
            for (m in mutableClassDefBy(type).methods) {
                if (m.name != "<init>" && m.returnType == "V" &&
                    m.parameterTypes.any { it == "Lcom/google/common/collect/ImmutableList\$Builder;" } &&
                    hasRefContaining(m, "SettingsFolderKey")
                ) {
                    hookMenuBuilder(m)
                }
            }
        }

        if (patchedMenuMethods.isEmpty()) {
            MenuTabSettingsStringFallbackFingerprint.methodOrNull?.let { method ->
                if (method.returnType == "V") hookMenuVoid(method)
                else hookMenuReturnList(method, "injectMenuTabList", "injectMenuTabImmutableList")
            }
            for (type in menuFallbackClasses) {
                for (m in mutableClassDefBy(type).methods) {
                    if (m.name == "<init>" || !hasRefContaining(m, "DrawerFolderKey")) continue
                    if (m.returnType == "V" && m.parameterTypes.any { it == "Ljava/util/List;" || it == "Ljava/util/ArrayList;" }) {
                        hookMenuVoid(m)
                    } else if (m.returnType == "Ljava/util/List;" || m.returnType == "Lcom/google/common/collect/ImmutableList;") {
                        hookMenuReturnList(m, "injectMenuTabList", "injectMenuTabImmutableList")
                    }
                }
            }
        }

        // 2b. Intercept ALL Menu / Drawer click handlers referencing SettingsFolderKey or DrawerFolderKey
        val patchedClickMethods = mutableSetOf<String>()

        fun hookMenuClick(method: MutableMethod, retMode: String) {
            if (!patchedClickMethods.add(methodKey(method))) return
            val regs = method.implementation?.registerCount ?: 0
            val pCount = paramRegCount(method)
            if (regs < pCount + 1) return
            val isStatic = (method.accessFlags and 0x8) != 0
            val objRegs = mutableListOf<String>()
            var regOffset = if (isStatic) 0 else 1
            for (t in method.parameterTypes) {
                val ts = t.toString()
                if (ts.startsWith("L") || ts.startsWith("[")) {
                    objRegs.add("p$regOffset")
                }
                regOffset += if (ts == "J" || ts == "D") 2 else 1
            }
            val selfReg = if (isStatic) objRegs.firstOrNull() else "p0"
            val a0Reg = objRegs.getOrElse(0) { selfReg }
            val a1Reg = objRegs.getOrElse(1) { a0Reg }
            val a2Reg = objRegs.getOrElse(2) { a1Reg }
            if (selfReg == null || a0Reg == null || a1Reg == null || a2Reg == null) return
            val pBase = regs - pCount
            fun pAbs(reg: String): Int = pBase + reg.removePrefix("p").toInt()
            if (pAbs(selfReg) > 15 || pAbs(a0Reg) > 15 || pAbs(a1Reg) > 15 || pAbs(a2Reg) > 15) return
            val label = when (retMode) {
                "Z" -> ":custom_sched_menu_bool_continue"
                "Ljava/lang/Object;" -> ":custom_sched_menu_obj_continue"
                else -> ":custom_sched_menu_click_continue"
            }
            val returnBlock = when (retMode) {
                "Z" -> """
                    const/4 v0, 0x1
                    return v0
                """.trimIndent()
                "Ljava/lang/Object;" -> """
                    const/4 v0, 0x0
                    return-object v0
                """.trimIndent()
                else -> "return-void"
            }
            method.addInstructions(
                0,
                """
                    invoke-static {$selfReg, $a0Reg, $a1Reg, $a2Reg}, $EXT_PKG/ScheduledMenuHook;->handleMenuClickAll(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Z
                    move-result v0
                    if-eqz v0, $label
                    $returnBlock
                    $label
                """.trimIndent()
            )
        }

        listOf(
            MenuRowClickFingerprint.methodOrNull,
            MenuRowClickZeroArgFingerprint.methodOrNull
        ).filterNotNull().forEach { hookMenuClick(it, "V") }
        MenuRowClickObjectFingerprint.methodOrNull?.let { hookMenuClick(it, "Ljava/lang/Object;") }
        MenuRowClickBooleanFingerprint.methodOrNull?.let { hookMenuClick(it, "Z") }

        for (type in menuClickVoidClasses) {
            for (m in mutableClassDefBy(type).methods) {
                if (m.name != "<init>" && m.name != "<clinit>" && m.returnType == "V" && m.parameterTypes.size <= 4 &&
                    m.parameterTypes.none { it == "Ljava/util/List;" || it == "Ljava/util/ArrayList;" || it == "Lcom/google/common/collect/ImmutableList\$Builder;" } &&
                    hasRefContaining(m, "SettingsFolderKey") &&
                    (hasTypeSwitchInsn(m) || (m.parameterTypes.isEmpty() && (m.accessFlags and 0x8) == 0))
                ) {
                    hookMenuClick(m, "V")
                }
            }
        }
        for (type in menuClickObjectClasses) {
            for (m in mutableClassDefBy(type).methods) {
                if (m.name != "<init>" && m.name != "<clinit>" && m.returnType == "Ljava/lang/Object;" && m.parameterTypes.size <= 4 &&
                    m.parameterTypes.none { it == "Ljava/util/List;" || it == "Ljava/util/ArrayList;" || it == "Lcom/google/common/collect/ImmutableList\$Builder;" } &&
                    hasRefContaining(m, "SettingsFolderKey") &&
                    hasTypeSwitchInsn(m)
                ) {
                    hookMenuClick(m, "Ljava/lang/Object;")
                }
            }
        }
        for (type in menuClickBoolClasses) {
            for (m in mutableClassDefBy(type).methods) {
                if (m.name != "<init>" && m.name != "<clinit>" && m.returnType == "Z" && m.parameterTypes.size <= 4 &&
                    hasRefContaining(m, "SettingsFolderKey") &&
                    hasTypeSwitchInsn(m)
                ) {
                    hookMenuClick(m, "Z")
                }
            }
        }

        // 3. Inject into ALL side navigation drawer section builders (MenuRows.drawer parity)
        SideDrawerSectionsFingerprint.methodOrNull?.let {
            hookMenuReturnList(it, "injectDrawerSections", "injectDrawerSectionsImmutable")
        }
        for (type in drawerSectionClasses) {
            for (m in mutableClassDefBy(type).methods) {
                if (m.name != "<init>" &&
                    (m.returnType == "Ljava/util/List;" || m.returnType == "Lcom/google/common/collect/ImmutableList;") &&
                    m.parameterTypes.any { it == "Ljava/util/List;" || it == "Lcom/google/common/collect/ImmutableList;" } &&
                    hasRefContaining(m, "DrawerFolderKey")
                ) {
                    hookMenuReturnList(m, "injectDrawerSections", "injectDrawerSectionsImmutable")
                }
            }
        }

        // 4. Inject single-chat Schedule row into ALL matching chat long-press menus
        val patchedChatMenus = mutableSetOf<String>()

        fun hookChatMenuList(method: MutableMethod) {
            if (!patchedChatMenus.add(methodKey(method))) return
            val regs = method.implementation?.registerCount ?: 0
            val pBase = regs - paramRegCount(method)
            if (pBase < 0) return
            val isStatic = (method.accessFlags and 0x8) != 0
            val insns = method.implementation?.instructions?.toList().orEmpty()
            if (method.returnType == "V") {
                val listIndex = method.parameterTypes.indexOfFirst { it == "Ljava/util/List;" || it == "Ljava/util/ArrayList;" }
                if (listIndex < 0) return
                var regOffset = if (isStatic) 0 else 1
                for (i in 0 until listIndex) {
                    val t = method.parameterTypes[i]
                    regOffset += if (t == "J" || t == "D") 2 else 1
                }
                val listAbs = pBase + regOffset
                val selfAbs = if (isStatic) listAbs else pBase
                val listReg = "p$regOffset"
                val selfReg = if (isStatic) listReg else "p0"
                val invokeLine = if (selfAbs <= 15 && listAbs <= 15) {
                    "invoke-static {$selfReg, $listReg}, $EXT_PKG/ScheduledMenuHook;->injectChatLongPressList(Ljava/lang/Object;Ljava/util/List;)Ljava/util/List;"
                } else {
                    "invoke-static/range {$listReg .. $listReg}, $EXT_PKG/ScheduledMenuHook;->injectChatLongPressListOnly(Ljava/util/List;)Ljava/util/List;"
                }
                for (idx in insns.indices.reversed()) {
                    if (insns[idx].opcode == Opcode.RETURN_VOID) {
                        method.addInstruction(idx, invokeLine)
                    }
                }
            } else {
                val isImmutable = method.returnType == "Lcom/google/common/collect/ImmutableList;"
                val isArrayList = method.returnType == "Ljava/util/ArrayList;"
                if (!isImmutable && !isArrayList && method.returnType != "Ljava/util/List;") return
                val selfReg = if (isStatic) null else "p0"
                for (idx in insns.indices.reversed()) {
                    val retInsn = insns[idx]
                    if (retInsn.opcode == Opcode.RETURN_OBJECT && retInsn is OneRegisterInstruction) {
                        val reg = retInsn.registerA
                        if (reg > 255) continue
                        val ownerAbs = if (isStatic) reg else pBase
                        val hookBody = if (reg <= 15 && ownerAbs <= 15) {
                            val ownerArg = selfReg ?: "v$reg"
                            when {
                                isImmutable -> """
                                    invoke-static {$ownerArg, v$reg}, $EXT_PKG/ScheduledMenuHook;->injectChatLongPressImmutableList(Ljava/lang/Object;Ljava/util/List;)Ljava/util/List;
                                    move-result-object v$reg
                                    check-cast v$reg, Lcom/google/common/collect/ImmutableList;
                                """.trimIndent()
                                isArrayList -> """
                                    invoke-static {$ownerArg, v$reg}, $EXT_PKG/ScheduledMenuHook;->injectChatLongPressArrayList(Ljava/lang/Object;Ljava/util/List;)Ljava/util/ArrayList;
                                    move-result-object v$reg
                                    check-cast v$reg, Ljava/util/ArrayList;
                                """.trimIndent()
                                else -> """
                                    invoke-static {$ownerArg, v$reg}, $EXT_PKG/ScheduledMenuHook;->injectChatLongPressList(Ljava/lang/Object;Ljava/util/List;)Ljava/util/List;
                                    move-result-object v$reg
                                """.trimIndent()
                            }
                        } else {
                            val listOnlyOp = if (reg > 15) "invoke-static/range {v$reg .. v$reg}" else "invoke-static {v$reg}"
                            when {
                                isImmutable -> """
                                    $listOnlyOp, $EXT_PKG/ScheduledMenuHook;->injectChatLongPressImmutableListOnly(Ljava/util/List;)Ljava/util/List;
                                    move-result-object v$reg
                                    check-cast v$reg, Lcom/google/common/collect/ImmutableList;
                                """.trimIndent()
                                isArrayList -> """
                                    $listOnlyOp, $EXT_PKG/ScheduledMenuHook;->injectChatLongPressArrayListOnly(Ljava/util/List;)Ljava/util/ArrayList;
                                    move-result-object v$reg
                                    check-cast v$reg, Ljava/util/ArrayList;
                                """.trimIndent()
                                else -> """
                                    $listOnlyOp, $EXT_PKG/ScheduledMenuHook;->injectChatLongPressListOnly(Ljava/util/List;)Ljava/util/List;
                                    move-result-object v$reg
                                """.trimIndent()
                            }
                        }
                        method.addInstructions(idx, hookBody)
                    }
                }
            }
        }

        fun hookChatMenuBuilder(method: MutableMethod) {
            if (!patchedChatMenus.add(methodKey(method))) return
            val regs = method.implementation?.registerCount ?: 0
            val pBase = regs - paramRegCount(method)
            if (pBase < 0) return
            val isStatic = (method.accessFlags and 0x8) != 0
            val builderIndex = method.parameterTypes.indexOfFirst { it == "Lcom/google/common/collect/ImmutableList\$Builder;" }
            if (builderIndex < 0) return
            var regOffset = if (isStatic) 0 else 1
            for (i in 0 until builderIndex) {
                val t = method.parameterTypes[i]
                regOffset += if (t == "J" || t == "D") 2 else 1
            }
            val builderAbs = pBase + regOffset
            val selfAbs = if (isStatic) builderAbs else pBase
            val builderReg = "p$regOffset"
            val selfReg = if (isStatic) builderReg else "p0"
            val invokeLine = if (selfAbs <= 15 && builderAbs <= 15) {
                "invoke-static {$selfReg, $builderReg}, $EXT_PKG/ScheduledMenuHook;->injectChatLongPressBuilder(Ljava/lang/Object;Ljava/lang/Object;)V"
            } else {
                "invoke-static/range {$builderReg .. $builderReg}, $EXT_PKG/ScheduledMenuHook;->injectChatLongPressBuilderOnly(Ljava/lang/Object;)V"
            }
            val insns = method.implementation?.instructions?.toList().orEmpty()
            for (idx in insns.indices.reversed()) {
                if (insns[idx].opcode == Opcode.RETURN_VOID) {
                    method.addInstruction(idx, invokeLine)
                }
            }
        }

        ChatContextMenuBuildFingerprint.methodOrNull?.let { hookChatMenuList(it) }
        ChatContextMenuListFingerprint.methodOrNull?.let { hookChatMenuList(it) }
        ChatContextMenuBuilderFingerprint.methodOrNull?.let { hookChatMenuBuilder(it) }

        for (type in chatMenuListClasses) {
            for (m in mutableClassDefBy(type).methods) {
                if (m.name == "<init>" || m.name == "<clinit>") continue
                val returnsList = m.returnType == "Ljava/util/List;" || m.returnType == "Ljava/util/ArrayList;" ||
                    m.returnType == "Lcom/google/common/collect/ImmutableList;"
                val takesList = m.parameterTypes.any { it == "Ljava/util/List;" || it == "Ljava/util/ArrayList;" }
                if (hasChatMenuSignature(m) && (returnsList || (m.returnType == "V" && takesList))) {
                    hookChatMenuList(m)
                }
            }
        }
        for (type in chatMenuBuilderClasses) {
            for (m in mutableClassDefBy(type).methods) {
                if (m.name == "<init>" || m.name == "<clinit>" || m.returnType != "V") continue
                val takesBuilder = m.parameterTypes.any { it == "Lcom/google/common/collect/ImmutableList\$Builder;" }
                if (hasChatMenuSignature(m) && takesBuilder) {
                    hookChatMenuBuilder(m)
                }
            }
        }

        // 5. Intercept taps on OUR row id (0x43530001) — both object rows AND integer rowId switches
        val patchedChatTaps = mutableSetOf<String>()

        fun hookChatMenuTap(method: MutableMethod) {
            if (!patchedChatTaps.add(methodKey(method))) return
            val regs = method.implementation?.registerCount ?: 0
            val pCount = paramRegCount(method)
            if (regs < pCount + 1) return
            val isStatic = (method.accessFlags and 0x8) != 0
            val objRegs = mutableListOf<String>()
            var regOffset = if (isStatic) 0 else 1
            for (t in method.parameterTypes) {
                val ts = t.toString()
                if (ts.startsWith("L") || ts.startsWith("[")) {
                    objRegs.add("p$regOffset")
                }
                regOffset += if (ts == "J" || ts == "D") 2 else 1
            }
            val selfReg = if (isStatic) objRegs.firstOrNull() else "p0"
            val firstArgReg = objRegs.getOrElse(0) { selfReg }
            val secondArgReg = objRegs.getOrElse(1) { firstArgReg }
            if (selfReg == null || firstArgReg == null || secondArgReg == null) return
            val pBase = regs - pCount
            fun pAbs(reg: String): Int = pBase + reg.removePrefix("p").toInt()
            if (pAbs(selfReg) > 15 || pAbs(firstArgReg) > 15 || pAbs(secondArgReg) > 15) return
            method.addInstructions(
                0,
                """
                    invoke-static {$selfReg, $firstArgReg, $secondArgReg}, $EXT_PKG/ScheduledMenuHook;->handleChatLongPressTapAny(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Z
                    move-result v0
                    if-eqz v0, :custom_sched_tap_continue
                    return-void
                    :custom_sched_tap_continue
                """.trimIndent()
            )
        }

        fun hookChatMenuTapById(method: MutableMethod) {
            if (!patchedChatTaps.add(methodKey(method))) return
            val regs = method.implementation?.registerCount ?: 0
            val pCount = paramRegCount(method)
            if (regs < pCount + 1) return
            val isStatic = (method.accessFlags and 0x8) != 0
            var intReg: String? = null
            var regOffset = if (isStatic) 0 else 1
            for (t in method.parameterTypes) {
                val ts = t.toString()
                if (ts == "I" && intReg == null) {
                    intReg = "p$regOffset"
                }
                regOffset += if (ts == "J" || ts == "D") 2 else 1
            }
            val selfReg = if (isStatic) null else "p0"
            val pBase = regs - pCount
            fun pAbs(reg: String): Int = pBase + reg.removePrefix("p").toInt()
            if (intReg == null || pAbs(intReg) > 15) return
            if (selfReg != null && pAbs(selfReg) <= 15) {
                method.addInstructions(
                    0,
                    """
                        invoke-static {$intReg, $selfReg}, $EXT_PKG/ScheduledMenuHook;->handleChatLongPressTapById(ILjava/lang/Object;)Z
                        move-result v0
                        if-eqz v0, :custom_sched_tap_id_continue
                        return-void
                        :custom_sched_tap_id_continue
                    """.trimIndent()
                )
            } else {
                method.addInstructions(
                    0,
                    """
                        invoke-static {$intReg}, $EXT_PKG/ScheduledMenuHook;->handleChatLongPressTapIdOnly(I)Z
                        move-result v0
                        if-eqz v0, :custom_sched_tap_id_only_continue
                        return-void
                        :custom_sched_tap_id_only_continue
                    """.trimIndent()
                )
            }
        }

        ChatContextMenuTapFingerprint.methodOrNull?.let { hookChatMenuTap(it) }
        ChatContextMenuTapIdFingerprint.methodOrNull?.let { hookChatMenuTapById(it) }
        ChatContextMenuTapAltFingerprint.methodOrNull?.let { hookChatMenuTap(it) }
        for (type in chatMenuTapIdClasses) {
            for (m in mutableClassDefBy(type).methods) {
                if (m.name != "<init>" && m.name != "<clinit>" && m.returnType == "V" &&
                    m.parameterTypes.contains("I") &&
                    hasChatMenuSignature(m) &&
                    m.implementation?.instructions?.any { insn ->
                        insn.opcode == Opcode.PACKED_SWITCH || insn.opcode == Opcode.SPARSE_SWITCH
                    } == true
                ) {
                    hookChatMenuTapById(m)
                }
            }
        }
        for (type in chatMenuTapClasses) {
            for (m in mutableClassDefBy(type).methods) {
                if (m.name != "<init>" && m.name != "<clinit>" && m.returnType == "V" && m.parameterTypes.size in 1..4 &&
                    m.parameterTypes.none {
                        it == "Ljava/util/List;" || it == "Ljava/util/ArrayList;" ||
                            it == "Lcom/google/common/collect/ImmutableList;" ||
                            it == "Lcom/google/common/collect/ImmutableList\$Builder;"
                    } &&
                    hasConstStringIn(m, setOf("thread_key")) &&
                    hasConstStringIn(m, chatMenuActionSlugs)
                ) {
                    hookChatMenuTap(m)
                }
            }
        }

        // 6. Initialize storage & re-arm alarm off the main thread on Messenger Application.onCreate
        MessengerApplicationCreateFingerprint.methodOrNull?.let { method ->
            val regs = method.implementation?.registerCount ?: 0
            val pBase = regs - paramRegCount(method)
            if (pBase >= 0) {
                val invokeOp = if (pBase > 15) "invoke-static/range {p0 .. p0}" else "invoke-static {p0}"
                method.addInstruction(
                    0,
                    "$invokeOp, $EXT_PKG/ScheduledMenuHook;->onApplicationCreated(Landroid/app/Application;)V"
                )
            }
        }

        // 7. Root Mount fallback: allow starting ScheduledActivity via NeueAboutPreferenceActivity
        // using OUR distinct extra "app.custom.scheduled.screen" = "custom_scheduled"
        ComponentFactoryActivityFingerprint.methodOrNull?.let { method ->
            val regs = method.implementation?.registerCount ?: 0
            val pCount = paramRegCount(method)
            val pBase = regs - pCount
            if (regs >= pCount + 1 && pBase + 3 <= 15) {
                method.addInstructions(
                    0,
                    """
                        invoke-static {p2, p3}, $EXT_PKG/ScheduledMenuHook;->activityForHost(Ljava/lang/String;Landroid/content/Intent;)Landroid/app/Activity;
                        move-result-object v0
                        if-eqz v0, :custom_sched_stock_act
                        return-object v0
                        :custom_sched_stock_act
                    """.trimIndent()
                )
            }
        }
    }
}
