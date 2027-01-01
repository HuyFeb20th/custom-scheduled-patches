package app.custom.scheduled.patches

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import com.android.tools.smali.dexlib2.Opcode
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
 * from the reply Intent and dispatches a text message through MSYS/encrypted pipeline.
 */
internal object NotificationReplySendFingerprint : Fingerprint(
    strings = listOf(THREAD_EXTRA),
    custom = { method, _ ->
        method.parameterTypes.contains("Landroid/content/Intent;") &&
            method.parameterTypes.contains("Ljava/lang/String;")
    }
)

internal object NotificationReplyIntentOnlyFingerprint : Fingerprint(
    strings = listOf(THREAD_EXTRA),
    custom = { method, _ ->
        method.parameterTypes.contains("Landroid/content/Intent;")
    }
)

internal object NotificationReplyDirectActionFingerprint : Fingerprint(
    strings = listOf("direct_reply"),
    custom = { method, _ ->
        method.parameterTypes.contains("Landroid/content/Intent;")
    }
)

internal object NotificationReplyRemoteInputFingerprint : Fingerprint(
    custom = { method, classDef ->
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
 */
internal object ChatContextMenuBuildFingerprint : Fingerprint(
    strings = listOf("CALENDAR", "CLOCK"),
    returnType = "V",
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            method.parameterTypes.any { it == "Ljava/util/ArrayList;" }
    }
)

/**
 * Fallback chat long-press menu builder matching List / ArrayList / ImmutableList across Messenger & Hush clones.
 */
internal object ChatContextMenuListFingerprint : Fingerprint(
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            method.name != "<init>" &&
            (method.returnType == "Ljava/util/List;" ||
                method.returnType == "Ljava/util/ArrayList;" ||
                method.returnType == "Lcom/google/common/collect/ImmutableList;" ||
                (method.returnType == "V" &&
                    method.parameterTypes.any { it == "Ljava/util/List;" || it == "Ljava/util/ArrayList;" })) &&
            method.implementation?.instructions?.any { insn ->
                if (insn.opcode != Opcode.CONST_STRING) return@any false
                val ref = (insn as? ReferenceInstruction)?.reference?.toString()?.trim('"') ?: return@any false
                ref == "CALENDAR" || ref == "CLOCK" || ref == "archive_thread" || ref == "mute_thread" || ref == "mark_as_unread"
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
            method.parameterTypes.any { it == "Lcom/google/common/collect/ImmutableList\$Builder;" } &&
            method.implementation?.instructions?.any { insn ->
                if (insn.opcode != Opcode.CONST_STRING) return@any false
                val ref = (insn as? ReferenceInstruction)?.reference?.toString()?.trim('"') ?: return@any false
                ref == "CALENDAR" || ref == "CLOCK" || ref == "mute_thread" || ref == "thread_key"
            } == true
    }
)

/**
 * Matches Messenger's chat long-press menu click handler receiving the menu model.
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
 * Fallback chat long-press click handler accepting 1..3 parameters in LX/ or messaging packages.
 */
internal object ChatContextMenuTapAltFingerprint : Fingerprint(
    returnType = "V",
    strings = listOf("thread_key"),
    custom = { method, classDef ->
        (classDef.type.startsWith("Lcom/facebook/messaging/") || classDef.type.startsWith("LX/")) &&
            method.name != "<init>" &&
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
    description = "Independent offline scheduled messages (max 500, dark mode, edit, avatars/nicknames, Menu tab, top clock button, circular clock) supporting com.facebook.orca & cloned HushMessenger APKs."
) {
    // Universal patch: omitted package restriction so cloned Messenger Hush APKs also patch cleanly.
    dependsOn(customScheduledResourcesPatch)
    extendWith("extensions/custom-scheduled.rve")

    execute {
        // 1. Wire Messenger's own notification reply sender into ScheduledMessages.nativeSendText
        val replyMethod = NotificationReplySendFingerprint.methodOrNull
            ?: NotificationReplyIntentOnlyFingerprint.methodOrNull
            ?: NotificationReplyDirectActionFingerprint.methodOrNull
            ?: NotificationReplyRemoteInputFingerprint.methodOrNull

        val nativeReady = NativeSendsReadyFingerprint.method
        nativeReady.addInstructions(
            0,
            """
                const/4 v0, 0x1
                return v0
            """.trimIndent()
        )

        if (replyMethod != null) {
            val replyOwner = replyMethod.definingClass
            val replyName = replyMethod.name
            val replyParams = replyMethod.parameterTypes.joinToString("")
            val replyRet = replyMethod.returnType
            val isStaticReply = (replyMethod.accessFlags and 0x8) != 0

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

        // 2. Inject independent Menu tab entry right next to Messenger's Settings / HushMessenger row.
        val patchedMenuMethods = mutableSetOf<String>()

        MenuTabRowsVoidFingerprint.methodOrNull?.let { method ->
            val key = "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})${method.returnType}"
            patchedMenuMethods.add(key)
            val isStatic = (method.accessFlags and 0x8) != 0
            val listIndex = method.parameterTypes.indexOfFirst { it == "Ljava/util/List;" || it == "Ljava/util/ArrayList;" }
            if (listIndex >= 0) {
                var regOffset = if (isStatic) 0 else 1
                for (i in 0 until listIndex) {
                    val t = method.parameterTypes[i]
                    regOffset += if (t == "J" || t == "D") 2 else 1
                }
                val listReg = "p$regOffset"
                val insns = method.implementation?.instructions?.toList().orEmpty()
                for (idx in insns.indices.reversed()) {
                    if (insns[idx].opcode == Opcode.RETURN_VOID) {
                        method.addInstruction(
                            idx,
                            "invoke-static {$listReg}, $EXT_PKG/ScheduledMenuHook;->injectMenuTabRow(Ljava/util/List;)V"
                        )
                    }
                }
            }
        }

        MenuTabRowsReturnListFingerprint.methodOrNull?.let { method ->
            val key = "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})${method.returnType}"
            if (patchedMenuMethods.add(key)) {
                val isImmutable = method.returnType == "Lcom/google/common/collect/ImmutableList;"
                val insns = method.implementation?.instructions?.toList().orEmpty()
                for (idx in insns.indices.reversed()) {
                    val retInsn = insns[idx]
                    if (retInsn.opcode == Opcode.RETURN_OBJECT && retInsn is OneRegisterInstruction) {
                        val reg = retInsn.registerA
                        val hookBody = if (isImmutable) {
                            """
                                invoke-static {v$reg}, $EXT_PKG/ScheduledMenuHook;->injectMenuTabImmutableList(Ljava/util/List;)Ljava/util/List;
                                move-result-object v$reg
                                check-cast v$reg, Lcom/google/common/collect/ImmutableList;
                            """.trimIndent()
                        } else {
                            """
                                invoke-static {v$reg}, $EXT_PKG/ScheduledMenuHook;->injectMenuTabList(Ljava/util/List;)Ljava/util/List;
                                move-result-object v$reg
                            """.trimIndent()
                        }
                        method.addInstructions(idx, hookBody)
                    }
                }
            }
        }

        MenuTabRowsBuilderFingerprint.methodOrNull?.let { method ->
            val key = "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})${method.returnType}"
            if (patchedMenuMethods.add(key)) {
                val isStatic = (method.accessFlags and 0x8) != 0
                val builderIndex = method.parameterTypes.indexOfFirst { it == "Lcom/google/common/collect/ImmutableList\$Builder;" }
                if (builderIndex >= 0) {
                    var regOffset = if (isStatic) 0 else 1
                    for (i in 0 until builderIndex) {
                        val t = method.parameterTypes[i]
                        regOffset += if (t == "J" || t == "D") 2 else 1
                    }
                    val builderReg = "p$regOffset"
                    val insns = method.implementation?.instructions?.toList().orEmpty()
                    for (idx in insns.indices.reversed()) {
                        if (insns[idx].opcode == Opcode.RETURN_VOID) {
                            method.addInstruction(
                                idx,
                                "invoke-static {$builderReg}, $EXT_PKG/ScheduledMenuHook;->injectMenuTabBuilder(Ljava/lang/Object;)V"
                            )
                        }
                    }
                }
            }
        }

        if (patchedMenuMethods.isEmpty()) {
            MenuTabSettingsStringFallbackFingerprint.methodOrNull?.let { method ->
                val insns = method.implementation?.instructions?.toList().orEmpty()
                if (method.returnType == "V") {
                    val isStatic = (method.accessFlags and 0x8) != 0
                    val listIndex = method.parameterTypes.indexOfFirst { it == "Ljava/util/List;" || it == "Ljava/util/ArrayList;" }
                    if (listIndex >= 0) {
                        var regOffset = if (isStatic) 0 else 1
                        for (i in 0 until listIndex) {
                            val t = method.parameterTypes[i]
                            regOffset += if (t == "J" || t == "D") 2 else 1
                        }
                        val listReg = "p$regOffset"
                        for (idx in insns.indices.reversed()) {
                            if (insns[idx].opcode == Opcode.RETURN_VOID) {
                                method.addInstruction(
                                    idx,
                                    "invoke-static {$listReg}, $EXT_PKG/ScheduledMenuHook;->injectMenuTabRow(Ljava/util/List;)V"
                                )
                            }
                        }
                    }
                } else {
                    val isImmutable = method.returnType == "Lcom/google/common/collect/ImmutableList;"
                    for (idx in insns.indices.reversed()) {
                        val retInsn = insns[idx]
                        if (retInsn.opcode == Opcode.RETURN_OBJECT && retInsn is OneRegisterInstruction) {
                            val reg = retInsn.registerA
                            val hookBody = if (isImmutable) {
                                """
                                    invoke-static {v$reg}, $EXT_PKG/ScheduledMenuHook;->injectMenuTabImmutableList(Ljava/util/List;)Ljava/util/List;
                                    move-result-object v$reg
                                    check-cast v$reg, Lcom/google/common/collect/ImmutableList;
                                """.trimIndent()
                            } else {
                                """
                                    invoke-static {v$reg}, $EXT_PKG/ScheduledMenuHook;->injectMenuTabList(Ljava/util/List;)Ljava/util/List;
                                    move-result-object v$reg
                                """.trimIndent()
                            }
                            method.addInstructions(idx, hookBody)
                        }
                    }
                }
            }
        }

        // 2b. Intercept row tap if Messenger dispatches Menu tab clicks via SettingsFolderKey handler
        val patchedClickMethods = mutableSetOf<String>()

        listOf(
            MenuRowClickFingerprint.methodOrNull,
            MenuRowClickZeroArgFingerprint.methodOrNull,
            MenuRowClickDrawerKeyFingerprint.methodOrNull
        ).forEach { method ->
            if (method == null) return@forEach
            val key = "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})${method.returnType}"
            if (!patchedClickMethods.add(key)) return@forEach
            val regs = method.implementation?.registerCount ?: 0
            val pCount = paramRegCount(method)
            if (regs >= pCount + 1) {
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
                if (selfReg != null && firstArgReg != null && secondArgReg != null) {
                    method.addInstructions(
                        0,
                        """
                            invoke-static {$selfReg, $firstArgReg, $secondArgReg}, $EXT_PKG/ScheduledMenuHook;->handleMenuClickThisAndArgs(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Z
                            move-result v0
                            if-eqz v0, :custom_sched_menu_click_continue
                            return-void
                            :custom_sched_menu_click_continue
                        """.trimIndent()
                    )
                }
            }
        }

        listOf(
            MenuRowClickObjectFingerprint.methodOrNull,
            MenuRowClickDrawerObjectFingerprint.methodOrNull
        ).forEach { method ->
            if (method == null) return@forEach
            val key = "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})${method.returnType}"
            if (patchedClickMethods.add(key)) {
                val regs = method.implementation?.registerCount ?: 0
                val pCount = paramRegCount(method)
                if (regs >= pCount + 1) {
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
                    if (selfReg != null && firstArgReg != null && secondArgReg != null) {
                        method.addInstructions(
                            0,
                            """
                                invoke-static {$selfReg, $firstArgReg, $secondArgReg}, $EXT_PKG/ScheduledMenuHook;->handleMenuClickThisAndArgs(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Z
                                move-result v0
                                if-eqz v0, :custom_sched_menu_obj_continue
                                const/4 v0, 0x0
                                return-object v0
                                :custom_sched_menu_obj_continue
                            """.trimIndent()
                        )
                    }
                }
            }
        }

        MenuRowClickBooleanFingerprint.methodOrNull?.let { method ->
            val key = "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})${method.returnType}"
            if (patchedClickMethods.add(key)) {
                val regs = method.implementation?.registerCount ?: 0
                val pCount = paramRegCount(method)
                if (regs >= pCount + 1) {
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
                    if (selfReg != null && firstArgReg != null && secondArgReg != null) {
                        method.addInstructions(
                            0,
                            """
                                invoke-static {$selfReg, $firstArgReg, $secondArgReg}, $EXT_PKG/ScheduledMenuHook;->handleMenuClickThisAndArgs(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Z
                                move-result v0
                                if-eqz v0, :custom_sched_menu_bool_continue
                                const/4 v0, 0x1
                                return v0
                                :custom_sched_menu_bool_continue
                            """.trimIndent()
                        )
                    }
                }
            }
        }

        // 3. Inject into side navigation drawer sections for accounts using drawer layout
        SideDrawerSectionsFingerprint.methodOrNull?.let { method ->
            val key = "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})${method.returnType}"
            if (patchedMenuMethods.add(key)) {
                val isImmutable = method.returnType == "Lcom/google/common/collect/ImmutableList;"
                val insns = method.implementation?.instructions?.toList().orEmpty()
                for (idx in insns.indices.reversed()) {
                    val retInsn = insns[idx]
                    if (retInsn.opcode == Opcode.RETURN_OBJECT && retInsn is OneRegisterInstruction) {
                        val reg = retInsn.registerA
                        val hookBody = if (isImmutable) {
                            """
                                invoke-static {v$reg}, $EXT_PKG/ScheduledMenuHook;->injectDrawerSectionsImmutable(Ljava/util/List;)Ljava/util/List;
                                move-result-object v$reg
                                check-cast v$reg, Lcom/google/common/collect/ImmutableList;
                            """.trimIndent()
                        } else {
                            """
                                invoke-static {v$reg}, $EXT_PKG/ScheduledMenuHook;->injectDrawerSections(Ljava/util/List;)Ljava/util/List;
                                move-result-object v$reg
                            """.trimIndent()
                        }
                        method.addInstructions(idx, hookBody)
                    }
                }
            }
        }

        // 4. Inject single-chat Schedule row into chat long-press menu (supports ArrayList, List, ImmutableList & Builder)
        val patchedChatMenus = mutableSetOf<String>()

        ChatContextMenuBuildFingerprint.methodOrNull?.let { method ->
            val key = "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})${method.returnType}"
            val isStatic = (method.accessFlags and 0x8) != 0
            val listIndex = method.parameterTypes.indexOfFirst { it == "Ljava/util/ArrayList;" }
            if (!isStatic && listIndex >= 0 && patchedChatMenus.add(key)) {
                var regOffset = 1
                for (i in 0 until listIndex) {
                    val t = method.parameterTypes[i]
                    regOffset += if (t == "J" || t == "D") 2 else 1
                }
                val paramReg = "p$regOffset"
                val insns = method.implementation?.instructions?.toList().orEmpty()
                for (idx in insns.indices.reversed()) {
                    if (insns[idx].opcode == Opcode.RETURN_VOID) {
                        method.addInstruction(
                            idx,
                            "invoke-static {p0, $paramReg}, $EXT_PKG/ScheduledMenuHook;->injectChatLongPressRow(Ljava/lang/Object;Ljava/util/ArrayList;)V"
                        )
                    }
                }
            }
        }

        ChatContextMenuListFingerprint.methodOrNull?.let { method ->
            val key = "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})${method.returnType}"
            if (patchedChatMenus.add(key)) {
                val isStatic = (method.accessFlags and 0x8) != 0
                val insns = method.implementation?.instructions?.toList().orEmpty()
                if (method.returnType == "V") {
                    val listIndex = method.parameterTypes.indexOfFirst { it == "Ljava/util/List;" || it == "Ljava/util/ArrayList;" }
                    if (listIndex >= 0) {
                        var regOffset = if (isStatic) 0 else 1
                        for (i in 0 until listIndex) {
                            val t = method.parameterTypes[i]
                            regOffset += if (t == "J" || t == "D") 2 else 1
                        }
                        val listReg = "p$regOffset"
                        val selfReg = if (isStatic) listReg else "p0"
                        for (idx in insns.indices.reversed()) {
                            if (insns[idx].opcode == Opcode.RETURN_VOID) {
                                method.addInstruction(
                                    idx,
                                    "invoke-static {$selfReg, $listReg}, $EXT_PKG/ScheduledMenuHook;->injectChatLongPressList(Ljava/lang/Object;Ljava/util/List;)Ljava/util/List;"
                                )
                            }
                        }
                    }
                } else {
                    val isImmutable = method.returnType == "Lcom/google/common/collect/ImmutableList;"
                    val selfReg = if (isStatic) null else "p0"
                    for (idx in insns.indices.reversed()) {
                        val retInsn = insns[idx]
                        if (retInsn.opcode == Opcode.RETURN_OBJECT && retInsn is OneRegisterInstruction) {
                            val reg = retInsn.registerA
                            val ownerArg = selfReg ?: "v$reg"
                            val hookBody = if (isImmutable) {
                                """
                                    invoke-static {$ownerArg, v$reg}, $EXT_PKG/ScheduledMenuHook;->injectChatLongPressImmutableList(Ljava/lang/Object;Ljava/util/List;)Ljava/util/List;
                                    move-result-object v$reg
                                    check-cast v$reg, Lcom/google/common/collect/ImmutableList;
                                """.trimIndent()
                            } else {
                                """
                                    invoke-static {$ownerArg, v$reg}, $EXT_PKG/ScheduledMenuHook;->injectChatLongPressList(Ljava/lang/Object;Ljava/util/List;)Ljava/util/List;
                                    move-result-object v$reg
                                """.trimIndent()
                            }
                            method.addInstructions(idx, hookBody)
                        }
                    }
                }
            }
        }

        ChatContextMenuBuilderFingerprint.methodOrNull?.let { method ->
            val key = "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})${method.returnType}"
            if (patchedChatMenus.add(key)) {
                val isStatic = (method.accessFlags and 0x8) != 0
                val builderIndex = method.parameterTypes.indexOfFirst { it == "Lcom/google/common/collect/ImmutableList\$Builder;" }
                if (builderIndex >= 0) {
                    var regOffset = if (isStatic) 0 else 1
                    for (i in 0 until builderIndex) {
                        val t = method.parameterTypes[i]
                        regOffset += if (t == "J" || t == "D") 2 else 1
                    }
                    val builderReg = "p$regOffset"
                    val selfReg = if (isStatic) builderReg else "p0"
                    val insns = method.implementation?.instructions?.toList().orEmpty()
                    for (idx in insns.indices.reversed()) {
                        if (insns[idx].opcode == Opcode.RETURN_VOID) {
                            method.addInstruction(
                                idx,
                                "invoke-static {$selfReg, $builderReg}, $EXT_PKG/ScheduledMenuHook;->injectChatLongPressBuilder(Ljava/lang/Object;Ljava/lang/Object;)V"
                            )
                        }
                    }
                }
            }
        }

        // 5. Intercept taps on OUR row id (0x43530001) without affecting Hush's row id (0x48550005)
        val patchedChatTaps = mutableSetOf<String>()
        ChatContextMenuTapFingerprint.methodOrNull?.let { method ->
            val key = "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})${method.returnType}"
            if (patchedChatTaps.add(key)) {
                method.addInstructions(
                    0,
                    """
                        invoke-static {p0}, $EXT_PKG/ScheduledMenuHook;->handleChatLongPressTap(Ljava/lang/Object;)Z
                        move-result v0
                        if-eqz v0, :custom_sched_continue
                        return-void
                        :custom_sched_continue
                    """.trimIndent()
                )
            }
        }

        ChatContextMenuTapAltFingerprint.methodOrNull?.let { method ->
            val key = "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})${method.returnType}"
            if (patchedChatTaps.add(key)) {
                val regs = method.implementation?.registerCount ?: 0
                val pCount = paramRegCount(method)
                if (regs >= pCount + 1) {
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
                    if (selfReg != null && firstArgReg != null) {
                        method.addInstructions(
                            0,
                            """
                                invoke-static {$selfReg, $firstArgReg}, $EXT_PKG/ScheduledMenuHook;->handleChatLongPressTapArgs(Ljava/lang/Object;Ljava/lang/Object;)Z
                                move-result v0
                                if-eqz v0, :custom_sched_alt_continue
                                return-void
                                :custom_sched_alt_continue
                            """.trimIndent()
                        )
                    }
                }
            }
        }

        // 6. Initialize storage & re-arm alarm off the main thread on Messenger Application.onCreate
        MessengerApplicationCreateFingerprint.methodOrNull?.let { method ->
            method.addInstruction(
                0,
                "invoke-static {p0}, $EXT_PKG/ScheduledMenuHook;->onApplicationCreated(Landroid/app/Application;)V"
            )
        }

        // 7. Root Mount fallback: allow starting ScheduledActivity via NeueAboutPreferenceActivity
        // using OUR distinct extra "app.custom.scheduled.screen" = "custom_scheduled"
        ComponentFactoryActivityFingerprint.methodOrNull?.let { method ->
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
