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
        classDef.type.startsWith("Lcom/facebook/messaging/") &&
            method.parameterTypes.any { it == "Ljava/util/ArrayList;" }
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
        classDef.type.startsWith("Lcom/facebook/messaging/")
    }
)

/**
 * Matches Messenger's Menu tab row list builder (same DrawerFolderKey shape used by Hush's MenuRows).
 */
internal object MenuTabRowsFingerprint : Fingerprint(
    returnType = "V",
    parameters = listOf("Ljava/util/List;"),
    custom = { method, classDef ->
        classDef.type.startsWith("Lcom/facebook/messaging/") &&
            method.implementation?.instructions?.any { insn ->
                insn.opcode == Opcode.CONST_STRING &&
                    (insn as? ReferenceInstruction)?.reference?.toString()?.contains("SettingsFolderKey") == true
            } == true
    }
)

/**
 * Matches Messenger's side navigation drawer section list builder (accounts with drawer instead of Menu tab).
 */
internal object SideDrawerSectionsFingerprint : Fingerprint(
    returnType = "Ljava/util/List;",
    parameters = listOf("Ljava/util/List;"),
    custom = { method, classDef ->
        classDef.type.startsWith("Lcom/facebook/messaging/") &&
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
            (classDef.superclass == "Landroid/app/Application;" || classDef.type.endsWith("Application;"))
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

@Suppress("unused")
val customScheduledMessagesPatch = bytecodePatch(
    name = "Custom Scheduled Messages",
    description = "Independent offline scheduled messages (max 500, dark mode, edit, avatars/nicknames, multi-select from Menu tab, circular clock) running cleanly alongside HushMessenger."
) {
    compatibleWith("com.facebook.orca")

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

        // 2. Inject independent Menu tab entry right next to HushMessenger's Settings/Controls row
        // Runs before RETURN_VOID so Messenger's SettingsFolderKey row has already been added to rows.
        MenuTabRowsFingerprint.methodOrNull?.let { method ->
            val isStatic = (method.accessFlags and 0x8) != 0
            val listIndex = method.parameterTypes.indexOfFirst { it == "Ljava/util/List;" }
            if (listIndex >= 0) {
                val listReg = "p${listIndex + if (isStatic) 0 else 1}"
                val insns = method.implementation?.instructions.orEmpty()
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

        // 3. Inject into side navigation drawer sections for accounts using drawer layout
        SideDrawerSectionsFingerprint.methodOrNull?.let { method ->
            val insns = method.implementation?.instructions.orEmpty()
            for (idx in insns.indices.reversed()) {
                val retInsn = insns[idx]
                if (retInsn.opcode == Opcode.RETURN_OBJECT && retInsn is OneRegisterInstruction) {
                    val reg = retInsn.registerA
                    method.addInstructions(
                        idx,
                        """
                            invoke-static {v$reg}, $EXT_PKG/ScheduledMenuHook;->injectDrawerSections(Ljava/util/List;)Ljava/util/List;
                            move-result-object v$reg
                        """.trimIndent()
                    )
                }
            }
        }

        // 4. Inject single-chat Schedule row into chat long-press menu (keeps exact original single-chat behavior)
        ChatContextMenuBuildFingerprint.methodOrNull?.let { method ->
            val isStatic = (method.accessFlags and 0x8) != 0
            val listIndex = method.parameterTypes.indexOfFirst { it == "Ljava/util/ArrayList;" }
            if (!isStatic && listIndex >= 0) {
                val paramReg = "p${listIndex + 1}"
                val insns = method.implementation?.instructions.orEmpty()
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

        // 5. Intercept taps on OUR row id (0x43530001) without affecting Hush's row id (0x48550005)
        ChatContextMenuTapFingerprint.methodOrNull?.let { method ->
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
