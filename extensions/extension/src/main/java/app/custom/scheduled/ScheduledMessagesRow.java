package app.custom.scheduled;

import android.app.DatePickerDialog;
import android.app.Dialog;
import android.app.TimePickerDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.TimePicker;
import android.widget.Toast;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Scheduled messages UI — ported 100% from sysadmindoc/hushmessenger ScheduledMessagesRow.java.
 *
 * Preserved original structure & behavior:
 * - Waiting list (chat name, time, text maxLines(3), Cancel / Remove button, Allow exact timing notice + button)
 * - Compose SettingsDialog with EditText MAX_LENGTH = 2000, firstPick() (+1h rounded to 5 min)
 * - saveState() / restoreState() across screen rotations
 *
 * Requested additions:
 * 1. Dark Mode across waiting list, SettingsDialog, recipient picker, DatePickerDialog & TimePickerDialog
 * 2. Edit button ("Sửa") beside Cancel / Remove opening SettingsDialog pre-filled to update & re-arm
 * 3. Circular local Avatar (with default initials drawable) + Nickname priority on waiting list & picker
 * 4. Multi-recipient picker ONLY when opened from the Tab Menu button (single-chat from long-press stays intact)
 * 5. TimePickerDialog forced into circular clock mode, with Date & Time buttons side-by-side on 1 row
 * 6. Async background read/write so lists up to MAX_WAITING = 500 render smoothly
 */
final class ScheduledMessagesRow {
    static final String STATE = "custom_scheduled_messages_draft";
    /** How far ahead a new message starts, so the first time shown is one that can be scheduled as it is. */
    static final long FIRST_PICK_MS = 60L * 60_000L;

    private final ScheduledUi.Host page;
    private LinearLayout list;
    private LinearLayout recipientsBox;
    private TextView recipientsHeader;
    private TextView timeWarning;
    private ScheduledUi.DarkDialog open;
    private ScheduledUi.DarkDialog pickerOpen;
    private EditText field;
    private Button day, time, scheduleBtn;
    private String thread, name, editingId;
    private List<ChatLookup.ChatTarget> batchTargets;
    private long at;
    private boolean multiMode;
    private boolean saving;
    private boolean switchingDialog;

    ScheduledMessagesRow(ScheduledActivity page) {
        this((ScheduledUi.Host) page);
    }

    ScheduledMessagesRow(ScheduledUi.Host page) {
        this.page = page;
    }

    void setMultiMode(boolean multiMode) {
        this.multiMode = multiMode;
    }

    void addTo(LinearLayout content) {
        list = page.ui().column();
        list.setTag("scheduled_messages_list");
        page.ui().add(content, list, 0);
        fill(null);
    }

    /** Filled asynchronously from background storage so up to 500 items never block the main thread. */
    void fill(String focusTag) {
        if (list == null) return;
        ScheduledMessages.listAsync(page.context(), waiting -> renderList(waiting, focusTag));
    }

    private void renderList(List<ScheduledMessages.Waiting> waiting, String focusTag) {
        if (list == null) return;
        list.removeAllViews();
        ScheduledUi ui = page.ui();
        Context ctx = page.context();

        // Header bar with count (out of 500) + New multi-recipient button when opened from Menu tab
        LinearLayout headerRow = ui.row();
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView count = ui.text(
            ScheduledUi.str(ctx, "scheduled_messages_count", waiting.size(), ScheduledMessages.MAX_WAITING),
            13,
            ui.muted,
            false
        );
        count.setTag("scheduled_messages_count");
        LinearLayout.LayoutParams countParams = new LinearLayout.LayoutParams(0, -2, 1f);
        headerRow.addView(count, countParams);

        if (multiMode) {
            Button create = ui.primaryButton(ScheduledUi.str(ctx, "scheduled_messages_new_multi"));
            create.setTag("scheduled_messages_new_multi");
            create.setOnClickListener(view -> openMultiRecipientPicker());
            LinearLayout.LayoutParams btnParams = new LinearLayout.LayoutParams(-2, -2);
            headerRow.addView(create, btnParams);
        }
        ui.add(list, headerRow, 4);

        if (!ScheduledMessages.ready()) {
            TextView notWired = ui.notice(ScheduledUi.str(ctx, "scheduled_messages_reply_unavailable"), true);
            notWired.setTag("scheduled_messages_reply_unavailable");
            ui.add(list, notWired, 10);
        }

        if (!ScheduledMessages.exactAlarms(ctx)) {
            TextView late = ui.notice(ScheduledUi.str(ctx, "scheduled_messages_exact_help"), true);
            late.setTag("scheduled_messages_exact_help");
            ui.add(list, late, 10);
            Button allow = ui.button(ScheduledUi.str(ctx, "scheduled_messages_exact"));
            allow.setTag("scheduled_messages_exact");
            allow.setOnClickListener(view -> allowExact());
            ui.add(list, allow, 8);
        }

        if (waiting.isEmpty()) {
            TextView none = ui.text(ScheduledUi.str(ctx, "scheduled_messages_none"), 13, ui.muted, false);
            none.setTag("scheduled_messages_none");
            ui.add(list, none, 16);
        }

        for (ScheduledMessages.Waiting message : waiting) {
            addMessage(message);
        }

        if (focusTag == null) return;
        View used = list.findViewWithTag(focusTag);
        if (used != null && used.isEnabled()) {
            used.post(() -> used.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null));
        }
    }

    private void addMessage(ScheduledMessages.Waiting message) {
        ScheduledUi ui = page.ui();
        Context ctx = page.context();
        String resolvedChat = message.name.isEmpty() ? ScheduledUi.str(ctx, "hidden_chats_unnamed") : message.name;

        LinearLayout block = ui.cardColumn();
        block.setTag("scheduled_messages_item_" + message.id);

        // Top row: Circular Avatar (local cache or default initials) + Nickname/Name + Scheduled Time
        LinearLayout topRow = ui.row();
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        ImageView avatar = ui.avatarView(40);
        avatar.setTag("scheduled_messages_avatar_" + message.id);
        avatar.setImageDrawable(ui.defaultAvatarDrawable(resolvedChat, 40));
        ChatLookup.loadAvatarAsync(ctx, message.avatarKey, resolvedChat, avatar, 40);
        LinearLayout.LayoutParams avatarParams = new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40));
        avatarParams.setMarginEnd(ui.dp(12));
        topRow.addView(avatar, avatarParams);

        LinearLayout meta = ui.column();
        TextView titleView = ui.text(resolvedChat, 15, ui.text, true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        meta.addView(titleView);

        TextView when = ui.text(
            ScheduledUi.str(ctx, message.missed ? "scheduled_messages_missed" : "scheduled_messages_at", when(message.at)),
            12,
            message.missed ? ui.warning : ui.muted,
            false
        );
        when.setTag("scheduled_messages_when_" + message.id);
        LinearLayout.LayoutParams whenParams = new LinearLayout.LayoutParams(-1, -2);
        whenParams.topMargin = ui.dp(2);
        meta.addView(when, whenParams);

        topRow.addView(meta, new LinearLayout.LayoutParams(0, -2, 1f));
        ui.add(block, topRow, 0);

        // Message preview — exact maxLines(3) + END ellipsis from original
        TextView words = ui.text(message.text, 13, ui.text, false);
        words.setMaxLines(3);
        words.setEllipsize(TextUtils.TruncateAt.END);
        words.setTag("scheduled_messages_text_" + message.id);
        ui.add(block, words, 8);

        // Action row: Edit ("Sửa") beside Cancel / Remove
        LinearLayout buttons = ui.row();
        buttons.setGravity(Gravity.END);

        String editLabel = ScheduledUi.str(ctx, "scheduled_messages_edit");
        Button edit = ui.button(editLabel);
        edit.setTag("scheduled_messages_edit_" + message.id);
        edit.setContentDescription(editLabel + ", " + resolvedChat);
        edit.setOnClickListener(view -> showEdit(message));

        String cancelLabel = ScheduledUi.str(ctx, message.missed ? "scheduled_messages_remove" : "scheduled_messages_cancel");
        Button cancel = ui.destructiveButton(cancelLabel);
        cancel.setTag("scheduled_messages_cancel_" + message.id);
        cancel.setContentDescription(cancelLabel + ", " + resolvedChat);
        cancel.setOnClickListener(view -> {
            cancel.setEnabled(false);
            ScheduledMessages.cancelAsync(ctx, message.id, done -> {
                fill(null);
                page.feedback(
                    ScheduledUi.str(
                        ctx,
                        !done ? "scheduled_messages_cancel_failed"
                            : message.missed ? "scheduled_messages_removed"
                            : "scheduled_messages_canceled"
                    ),
                    Toast.LENGTH_SHORT
                );
            });
        });

        LinearLayout.LayoutParams editParams = new LinearLayout.LayoutParams(ui.largeText ? 0 : -2, -2, ui.largeText ? 1f : 0f);
        editParams.setMarginEnd(ui.dp(8));
        buttons.addView(edit, editParams);

        LinearLayout.LayoutParams cancelParams = new LinearLayout.LayoutParams(ui.largeText ? 0 : -2, -2, ui.largeText ? 1f : 0f);
        buttons.addView(cancel, cancelParams);

        ui.add(block, buttons, 10);
        ui.add(list, block, 10);
    }

    /** Multi-recipient picker (Menu tab ONLY) with search, checkboxes, circular avatars & nickname priority. */
    void openMultiRecipientPicker() {
        openMultiRecipientPicker(null, "", firstPick(ScheduledMessages.clock.getAsLong()));
    }

    void openMultiRecipientPicker(List<ChatLookup.ChatTarget> preselected, String preserveDraft, long preserveAt) {
        if (pickerOpen != null) pickerOpen.dialog.dismiss();
        ScheduledUi ui = page.ui();
        Context ctx = page.context();
        ScheduledUi.DarkDialog picker = new ScheduledUi.DarkDialog(
            ctx,
            ui,
            ScheduledUi.str(ctx, "scheduled_messages_pick_title"),
            ScheduledUi.str(ctx, "scheduled_messages_pick_subtitle")
        );
        pickerOpen = picker;

        EditText search = ui.field(ScheduledUi.str(ctx, "scheduled_messages_pick_search"), 80, true);
        search.setTag("scheduled_messages_pick_search");
        ui.add(picker.body, search, 0);

        LinearLayout toolbar = ui.row();
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        TextView selectedCount = ui.text(ScheduledUi.str(ctx, "scheduled_messages_selected", 0), 12, ui.muted, false);
        toolbar.addView(selectedCount, new LinearLayout.LayoutParams(0, -2, 1f));
        Button toggleAll = ui.button(ScheduledUi.str(ctx, "scheduled_messages_select_all"));
        toolbar.addView(toggleAll, new LinearLayout.LayoutParams(-2, -2));
        ui.add(picker.body, toolbar, 8);

        ScrollView scroll = new ScrollView(ctx);
        scroll.setFillViewport(true);
        LinearLayout rowsContainer = ui.column();
        scroll.addView(rowsContainer, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(-1, ui.dp(280));
        scrollParams.topMargin = ui.dp(8);
        picker.body.addView(scroll, scrollParams);

        TextView loading = ui.text(ScheduledUi.str(ctx, "scheduled_messages_loading_chats"), 13, ui.muted, false);
        rowsContainer.addView(loading);

        final List<ChatLookup.ChatTarget> allTargets = new ArrayList<>();
        final Map<String, ChatLookup.ChatTarget> selected = new LinkedHashMap<>();
        if (preselected != null) {
            for (ChatLookup.ChatTarget target : preselected) {
                if (target != null && !target.thread.isEmpty()) {
                    selected.put(target.thread, target);
                }
            }
        }

        final Runnable updateCountAndLabel = () -> {
            selectedCount.setText(ScheduledUi.str(ctx, "scheduled_messages_selected", selected.size()));
            boolean allSelected = !allTargets.isEmpty() && selected.size() == allTargets.size();
            toggleAll.setText(ScheduledUi.str(ctx, allSelected ? "scheduled_messages_clear_all" : "scheduled_messages_select_all"));
        };

        final Runnable renderChoices = () -> {
            rowsContainer.removeAllViews();
            String query = search.getText() == null ? "" : search.getText().toString().trim().toLowerCase(Locale.ROOT);
            int shown = 0;
            for (ChatLookup.ChatTarget target : allTargets) {
                String label = target.displayName();
                if (!query.isEmpty() && !label.toLowerCase(Locale.ROOT).contains(query)
                    && !target.originalName.toLowerCase(Locale.ROOT).contains(query)) {
                    continue;
                }
                shown++;
                LinearLayout row = ui.pickerRow();
                row.setGravity(Gravity.CENTER_VERTICAL);

                ImageView avatar = ui.avatarView(38);
                avatar.setImageDrawable(ui.defaultAvatarDrawable(label, 38));
                ChatLookup.loadAvatarAsync(ctx, target.thread, label, avatar, 38);
                LinearLayout.LayoutParams avParams = new LinearLayout.LayoutParams(ui.dp(38), ui.dp(38));
                avParams.setMarginEnd(ui.dp(10));
                row.addView(avatar, avParams);

                LinearLayout info = ui.column();
                TextView primary = ui.text(label, 14, ui.text, true);
                primary.setSingleLine(true);
                primary.setEllipsize(TextUtils.TruncateAt.END);
                info.addView(primary);

                // Quiet subtitle showing type (group vs direct) or original name when nickname differs
                String sub = target.hasNicknameOverride()
                    ? ScheduledUi.str(ctx, "scheduled_messages_nickname_hint", target.originalName)
                    : target.isGroup
                        ? ScheduledUi.str(ctx, "scheduled_messages_group_label")
                        : ScheduledUi.str(ctx, "scheduled_messages_direct_label");
                TextView secondary = ui.text(sub, 11, ui.muted, false);
                secondary.setSingleLine(true);
                secondary.setEllipsize(TextUtils.TruncateAt.END);
                info.addView(secondary);

                row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

                CheckBox check = ui.checkBox(selected.containsKey(target.thread));
                check.setOnCheckedChangeListener((buttonView, isChecked) -> {
                    if (isChecked) selected.put(target.thread, target);
                    else selected.remove(target.thread);
                    updateCountAndLabel.run();
                });
                row.setOnClickListener(v -> check.setChecked(!check.isChecked()));
                row.addView(check, new LinearLayout.LayoutParams(-2, -2));

                ui.add(rowsContainer, row, 4);
            }
            if (shown == 0) {
                rowsContainer.addView(ui.text(ScheduledUi.str(ctx, "scheduled_messages_pick_empty"), 13, ui.muted, false));
            }
        };

        toggleAll.setOnClickListener(v -> {
            boolean allSelected = !allTargets.isEmpty() && selected.size() == allTargets.size();
            selected.clear();
            if (!allSelected) {
                for (ChatLookup.ChatTarget t : allTargets) selected.put(t.thread, t);
            }
            updateCountAndLabel.run();
            renderChoices.run();
        });

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                renderChoices.run();
            }
        });

        ChatLookup.loadLocalChatsAsync(ctx, loaded -> {
            allTargets.clear();
            allTargets.addAll(loaded);
            updateCountAndLabel.run();
            renderChoices.run();
        });

        Button close = ui.button(ScheduledUi.str(ctx, "scheduled_messages_close"));
        close.setOnClickListener(v -> picker.dialog.dismiss());
        picker.action(close);

        Button next = ui.primaryButton(ScheduledUi.str(ctx, "scheduled_messages_continue"));
        next.setOnClickListener(v -> {
            if (selected.isEmpty()) {
                page.feedback(ScheduledUi.str(ctx, "scheduled_messages_no_target"), Toast.LENGTH_SHORT);
                return;
            }
            List<ChatLookup.ChatTarget> chosen = new ArrayList<>(selected.values());
            picker.dialog.dismiss();
            showMulti(chosen, preserveDraft == null ? "" : preserveDraft, preserveAt);
        });
        picker.action(next);

        picker.dialog.setOnDismissListener(d -> {
            if (pickerOpen != null && pickerOpen.dialog == d) pickerOpen = null;
        });
        picker.show();
    }

    /** Android's Alarms and reminders page for Messenger, where exact timing is allowed. */
    private void allowExact() {
        if (Build.VERSION.SDK_INT < 31) return;
        try {
            page.startIntent(new Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                Uri.parse("package:" + page.appPackageName())));
        } catch (ActivityNotFoundException | SecurityException missing) {
            page.feedback(ScheduledUi.str(page.context(), "scheduled_messages_exact_missing"), Toast.LENGTH_SHORT);
        }
    }

    String when(long timestamp) {
        return DateUtils.formatDateTime(page.context(), timestamp, DateUtils.FORMAT_SHOW_WEEKDAY | DateUtils.FORMAT_SHOW_DATE
            | DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_ABBREV_WEEKDAY | DateUtils.FORMAT_ABBREV_MONTH);
    }

    /** The first time offered: an hour from now, on the next five minutes. */
    static long firstPick(long now) {
        Calendar pick = Calendar.getInstance();
        pick.setTimeInMillis(now + FIRST_PICK_MS);
        pick.set(Calendar.SECOND, 0);
        pick.set(Calendar.MILLISECOND, 0);
        int minute = pick.get(Calendar.MINUTE);
        if (minute % 5 != 0) pick.add(Calendar.MINUTE, 5 - minute % 5);
        return pick.getTimeInMillis();
    }

    /** Single-chat compose sheet from a chat long-press menu (keeps exact original behavior). */
    void show(String chatThread, String chatName, String draft, long pickedAt) {
        showInternal(chatThread, chatName, draft, pickedAt, null, null);
    }

    /** Edit sheet opened from an existing waiting or missed item's "Sửa" button. */
    void showEdit(ScheduledMessages.Waiting message) {
        if (message == null) return;
        showInternal(message.thread, message.name, message.text, message.at, message.id, null);
    }

    /** Multi-recipient compose sheet opened from the Menu tab picker. */
    void showMulti(List<ChatLookup.ChatTarget> targets, String draft, long pickedAt) {
        if (targets == null || targets.isEmpty()) return;
        if (targets.size() == 1) {
            ChatLookup.ChatTarget single = targets.get(0);
            showInternal(single.thread, single.displayName(), draft, pickedAt, null, new ArrayList<>(targets));
            return;
        }
        String summary = ScheduledUi.str(page.context(), "scheduled_messages_multi_to", targets.size());
        showInternal(targets.get(0).thread, summary, draft, pickedAt, null, new ArrayList<>(targets));
    }

    private void showInternal(
        String chatThread,
        String chatName,
        String draft,
        long pickedAt,
        String existingEditId,
        List<ChatLookup.ChatTarget> multiTargets
    ) {
        if (chatThread == null || chatThread.isEmpty()) {
            page.finishIfOnlyForASheet();
            return;
        }
        if (open != null) {
            switchingDialog = true;
            open.dialog.dismiss();
            switchingDialog = false;
        }

        thread = chatThread;
        name = chatName == null ? "" : chatName;
        editingId = existingEditId;
        batchTargets = multiTargets;
        saving = false;
        at = pickedAt > 0 ? pickedAt : firstPick(ScheduledMessages.clock.getAsLong());

        ScheduledUi ui = page.ui();
        Context ctx = page.context();
        String chat = name.isEmpty() ? ScheduledUi.str(ctx, "hidden_chats_unnamed") : name;
        List<ChatLookup.ChatTarget> activeTargets = resolveActiveTargets(chatThread, chat);

        String heading = editingId != null
            ? ScheduledUi.str(ctx, "scheduled_messages_edit_title")
            : ScheduledUi.str(ctx, "scheduled_messages_row");
        String subtitle = activeTargets.size() > 1
            ? ScheduledUi.str(ctx, "scheduled_messages_multi_to", activeTargets.size())
            : ScheduledUi.str(ctx, "scheduled_messages_to", activeTargets.get(0).displayName());

        ScheduledUi.DarkDialog sheet = new ScheduledUi.DarkDialog(ctx, ui, heading, subtitle);
        open = sheet;

        // Visible selected-recipients block while composing/editing
        LinearLayout recHeaderRow = ui.row();
        recHeaderRow.setGravity(Gravity.CENTER_VERTICAL);
        recipientsHeader = ui.text(
            ScheduledUi.str(ctx, "scheduled_messages_selected_recipients", activeTargets.size()),
            12,
            ui.muted,
            true
        );
        recHeaderRow.addView(recipientsHeader, new LinearLayout.LayoutParams(0, -2, 1f));
        if (multiMode && editingId == null) {
            Button changeBtn = ui.button(ScheduledUi.str(ctx, "scheduled_messages_change_recipients"));
            changeBtn.setTag("scheduled_messages_change_recipients");
            changeBtn.setTextSize(11);
            changeBtn.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
            changeBtn.setMinHeight(ui.dp(28));
            changeBtn.setMinimumHeight(ui.dp(28));
            changeBtn.setOnClickListener(v -> {
                String currentDraft = field == null ? "" : field.getText().toString();
                long currentAt = at;
                List<ChatLookup.ChatTarget> currentTargets = resolveActiveTargets(thread, name);
                switchingDialog = true;
                sheet.dialog.dismiss();
                switchingDialog = false;
                openMultiRecipientPicker(currentTargets, currentDraft, currentAt);
            });
            recHeaderRow.addView(changeBtn, new LinearLayout.LayoutParams(-2, -2));
        }
        ui.add(sheet.body, recHeaderRow, 0);

        ScrollView recScroll = new ScrollView(ctx);
        recScroll.setFillViewport(true);
        recipientsBox = ui.column();
        recScroll.addView(recipientsBox, new LinearLayout.LayoutParams(-1, -2));
        int recHeight = activeTargets.size() > 2 ? ui.dp(116) : -2;
        LinearLayout.LayoutParams recScrollParams = new LinearLayout.LayoutParams(-1, recHeight);
        recScrollParams.topMargin = ui.dp(6);
        sheet.body.addView(recScroll, recScrollParams);

        field = ui.field(ScheduledUi.str(ctx, "scheduled_messages_hint"), ScheduledMessages.MAX_LENGTH, false);
        field.setTag("scheduled_messages_field");
        field.setMinLines(4);
        field.setGravity(Gravity.TOP | Gravity.START);
        if (draft != null) field.setText(draft);
        ui.add(sheet.body, field, 10);

        // Live character counter out of MAX_LENGTH = 2000
        TextView counter = ui.text((draft == null ? 0 : draft.length()) + " / " + ScheduledMessages.MAX_LENGTH, 11, ui.muted, false);
        counter.setGravity(Gravity.END);
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                counter.setText((s == null ? 0 : s.length()) + " / " + ScheduledMessages.MAX_LENGTH);
            }
        });
        ui.add(sheet.body, counter, 4);

        // Date and Time buttons placed neatly side-by-side on the SAME horizontal row
        LinearLayout dateTimeRow = ui.row();
        dateTimeRow.setGravity(Gravity.CENTER_VERTICAL);

        day = ui.button("");
        day.setTag("scheduled_messages_day");
        day.setSingleLine(true);
        day.setEllipsize(TextUtils.TruncateAt.END);
        day.setOnClickListener(view -> pickDay());
        LinearLayout.LayoutParams dayParams = new LinearLayout.LayoutParams(0, -2, 1f);
        dayParams.setMarginEnd(ui.dp(8));
        dateTimeRow.addView(day, dayParams);

        time = ui.button("");
        time.setTag("scheduled_messages_time");
        time.setSingleLine(true);
        time.setEllipsize(TextUtils.TruncateAt.END);
        time.setOnClickListener(view -> pickTime());
        LinearLayout.LayoutParams timeParams = new LinearLayout.LayoutParams(0, -2, 1f);
        dateTimeRow.addView(time, timeParams);

        ui.add(sheet.body, dateTimeRow, 10);

        timeWarning = ui.notice(ScheduledUi.str(ctx, "scheduled_messages_too_soon_hint"), true);
        timeWarning.setTextSize(11);
        ui.add(sheet.body, timeWarning, 8);

        Button cancel = ui.button(ScheduledUi.str(ctx, "scheduled_messages_close"));
        cancel.setTag("scheduled_messages_close");
        cancel.setOnClickListener(view -> sheet.dialog.dismiss());
        sheet.action(cancel);

        scheduleBtn = ui.primaryButton("");
        scheduleBtn.setTag("scheduled_messages_schedule");
        scheduleBtn.setOnClickListener(view -> schedule());
        sheet.action(scheduleBtn);

        renderSelectedRecipients(ui);
        showPick();

        sheet.dialog.setOnDismissListener(dismissed -> {
            if (open != null && open.dialog == dismissed) {
                forget();
                if (!switchingDialog) {
                    page.finishIfOnlyForASheet();
                }
            }
        });
        sheet.show();
        field.requestFocus();
    }

    private List<ChatLookup.ChatTarget> resolveActiveTargets(String fallbackThread, String fallbackName) {
        if (batchTargets != null && !batchTargets.isEmpty()) return batchTargets;
        List<ChatLookup.ChatTarget> single = new ArrayList<>(1);
        single.add(new ChatLookup.ChatTarget(fallbackThread, fallbackName, "", false));
        return single;
    }

    private void renderSelectedRecipients(ScheduledUi ui) {
        if (recipientsBox == null) return;
        Context ctx = page.context();
        recipientsBox.removeAllViews();
        List<ChatLookup.ChatTarget> active = resolveActiveTargets(thread, name);
        if (recipientsHeader != null) {
            recipientsHeader.setText(ScheduledUi.str(ctx, "scheduled_messages_selected_recipients", active.size()));
        }
        if (scheduleBtn != null) {
            String saveLabel = editingId != null
                ? ScheduledUi.str(ctx, "scheduled_messages_save_edit")
                : active.size() > 1
                    ? ScheduledUi.str(ctx, "scheduled_messages_schedule_multi", active.size())
                    : ScheduledUi.str(ctx, "scheduled_messages_schedule");
            scheduleBtn.setText(saveLabel);
        }
        for (int i = 0; i < active.size(); i++) {
            final ChatLookup.ChatTarget target = active.get(i);
            String label = target.displayName();
            LinearLayout chip = ui.recipientChipBox();
            ImageView avatar = ui.avatarView(28);
            avatar.setImageDrawable(ui.defaultAvatarDrawable(label, 28));
            ChatLookup.loadAvatarAsync(ctx, target.thread, label, avatar, 28);
            LinearLayout.LayoutParams avParams = new LinearLayout.LayoutParams(ui.dp(28), ui.dp(28));
            avParams.setMarginEnd(ui.dp(8));
            chip.addView(avatar, avParams);

            TextView tv = ui.text(label, 13, ui.text, true);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            chip.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));

            if (multiMode && editingId == null && active.size() > 1) {
                Button remove = ui.destructiveButton("×");
                remove.setPadding(ui.dp(8), ui.dp(2), ui.dp(8), ui.dp(2));
                remove.setMinHeight(ui.dp(26));
                remove.setMinimumHeight(ui.dp(26));
                remove.setOnClickListener(v -> {
                    if (batchTargets != null && batchTargets.size() > 1) {
                        batchTargets.remove(target);
                        thread = batchTargets.get(0).thread;
                        name = batchTargets.get(0).displayName();
                        renderSelectedRecipients(ui);
                    }
                });
                LinearLayout.LayoutParams rmParams = new LinearLayout.LayoutParams(-2, -2);
                rmParams.setMarginStart(ui.dp(6));
                chip.addView(remove, rmParams);
            }
            ui.add(recipientsBox, chip, i == 0 ? 0 : 6);
        }
    }

    private void forget() {
        open = null;
        recipientsBox = null;
        recipientsHeader = null;
        timeWarning = null;
        field = null;
        day = null;
        time = null;
        scheduleBtn = null;
        thread = null;
        name = null;
        editingId = null;
        batchTargets = null;
        at = 0;
        saving = false;
    }

    private void showPick() {
        if (day == null || time == null) return;
        Context ctx = page.context();
        day.setText(DateUtils.formatDateTime(ctx, at,
            DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH | DateUtils.FORMAT_SHOW_WEEKDAY | DateUtils.FORMAT_ABBREV_WEEKDAY));
        time.setText(DateUtils.formatDateTime(ctx, at, DateUtils.FORMAT_SHOW_TIME));
        if (timeWarning != null) {
            boolean tooSoon = at < ScheduledMessages.clock.getAsLong() + ScheduledMessages.SOONEST_MS;
            timeWarning.setVisibility(tooSoon ? View.VISIBLE : View.GONE);
        }
    }

    private static long dayStartOf(long timestamp) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(timestamp);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    /** Forced dark-themed system calendar picker, always allowing today or later without minDate clamping bugs. */
    private void pickDay() {
        long nowMs = ScheduledMessages.clock.getAsLong();
        long minDay = dayStartOf(nowMs);
        long initialMs = dayStartOf(at) < minDay ? nowMs : at;
        Calendar initial = Calendar.getInstance();
        initial.setTimeInMillis(initialMs);

        Context darkCtx = ScheduledUi.darkDialogContext(page.context());
        DatePickerDialog picker = new DatePickerDialog(darkCtx, (view, year, month, date) -> {
            Calendar pick = Calendar.getInstance();
            pick.setTimeInMillis(at);
            pick.set(Calendar.YEAR, year);
            pick.set(Calendar.MONTH, month);
            pick.set(Calendar.DAY_OF_MONTH, date);
            at = pick.getTimeInMillis();
            showPick();
        }, initial.get(Calendar.YEAR), initial.get(Calendar.MONTH), initial.get(Calendar.DAY_OF_MONTH));
        picker.getDatePicker().setMinDate(minDay);
        picker.show();
    }

    /**
     * Forced dark-themed TimePickerDialog explicitly using circular clock mode (radial dial).
     */
    private void pickTime() {
        Calendar now = Calendar.getInstance();
        now.setTimeInMillis(at);
        Context ctx = page.context();
        Context clockTheme = ScheduledUi.darkDialogContext(ctx);
        TimePickerDialog picker = new TimePickerDialog(clockTheme, (view, hour, minute) -> {
            Calendar pick = Calendar.getInstance();
            pick.setTimeInMillis(at);
            pick.set(Calendar.HOUR_OF_DAY, hour);
            pick.set(Calendar.MINUTE, minute);
            pick.set(Calendar.SECOND, 0);
            pick.set(Calendar.MILLISECOND, 0);
            at = pick.getTimeInMillis();
            showPick();
        }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), DateFormat.is24HourFormat(ctx));
        enforceClockMode(picker);
        picker.show();
    }

    /** Ensures vendor ROMs stay on the circular clock dial rather than falling back to spinner mode. */
    private static void enforceClockMode(TimePickerDialog dialog) {
        try {
            Field pickerField = TimePickerDialog.class.getDeclaredField("mTimePicker");
            pickerField.setAccessible(true);
            Object raw = pickerField.get(dialog);
            if (!(raw instanceof TimePicker)) return;
            TimePicker tp = (TimePicker) raw;
            Field modeField = TimePicker.class.getDeclaredField("mMode");
            modeField.setAccessible(true);
            // 2 = MODE_CLOCK in Android SDK TimePicker
            modeField.setInt(tp, 2);
        } catch (Throwable ignored) {
            // Standard Material dialog alert theme already renders circular clock mode on API 21+.
        }
    }

    private void schedule() {
        if (open == null || field == null || saving) return;
        Context ctx = page.context();
        String words = field.getText().toString();
        long targetAt = at;
        saving = true;
        if (scheduleBtn != null) scheduleBtn.setEnabled(false);

        if (editingId != null) {
            final String id = editingId;
            final String chatThread = thread;
            final String chatName = name;
            ScheduledMessages.updateAsync(ctx, id, chatThread, chatName, words, targetAt, problem -> {
                saving = false;
                if (problem != null) {
                    if (scheduleBtn != null) scheduleBtn.setEnabled(true);
                    page.feedback(ScheduledUi.str(ctx, problem), Toast.LENGTH_SHORT);
                    return;
                }
                fill(null);
                page.feedback(ScheduledUi.str(ctx, "scheduled_messages_updated", when(targetAt)), Toast.LENGTH_SHORT);
                if (open != null) open.dialog.dismiss();
            });
            return;
        }

        if (batchTargets != null && batchTargets.size() > 1) {
            final List<ChatLookup.ChatTarget> recipients = new ArrayList<>(batchTargets);
            ScheduledMessages.addBatchAsync(ctx, recipients, words, targetAt, result -> {
                saving = false;
                if (result.errorKey != null) {
                    if (scheduleBtn != null) scheduleBtn.setEnabled(true);
                    page.feedback(ScheduledUi.str(ctx, result.errorKey), Toast.LENGTH_SHORT);
                    return;
                }
                fill(null);
                if (result.skippedCount > 0) {
                    page.feedback(ScheduledUi.str(ctx, "scheduled_messages_batch_partial", result.addedCount, result.skippedCount), Toast.LENGTH_LONG);
                } else {
                    page.feedback(ScheduledUi.str(ctx, "scheduled_messages_batch_saved", result.addedCount, when(targetAt)), Toast.LENGTH_SHORT);
                }
                if (open != null) open.dialog.dismiss();
            });
            return;
        }

        String singleThread = (batchTargets != null && !batchTargets.isEmpty()) ? batchTargets.get(0).thread : thread;
        String singleName = (batchTargets != null && !batchTargets.isEmpty()) ? batchTargets.get(0).displayName() : name;
        ScheduledMessages.addAsync(ctx, singleThread, singleName, words, targetAt, problem -> {
            saving = false;
            if (problem != null) {
                if (scheduleBtn != null) scheduleBtn.setEnabled(true);
                page.feedback(ScheduledUi.str(ctx, problem), Toast.LENGTH_SHORT);
                return;
            }
            fill(null);
            page.feedback(ScheduledUi.str(ctx, "scheduled_messages_saved", when(targetAt)), Toast.LENGTH_SHORT);
            if (open != null) open.dialog.dismiss();
        });
    }

    void saveState(Bundle state) {
        if (open == null || !open.dialog.isShowing()) return;
        Bundle draft = new Bundle();
        draft.putString("thread", thread);
        draft.putString("name", name);
        draft.putString("text", field == null ? "" : field.getText().toString());
        draft.putLong("at", at);
        if (editingId != null) draft.putString("editId", editingId);
        if (batchTargets != null && !batchTargets.isEmpty()) {
            ArrayList<String> keys = new ArrayList<>();
            ArrayList<String> labels = new ArrayList<>();
            for (ChatLookup.ChatTarget t : batchTargets) {
                keys.add(t.thread);
                labels.add(t.displayName());
            }
            draft.putStringArrayList("batchKeys", keys);
            draft.putStringArrayList("batchLabels", labels);
        }
        state.putBundle(STATE, draft);
    }

    /** Restores compose, edit, or multi-recipient sheet after a screen rotation. */
    void restoreState(Bundle state) {
        Bundle draft = state.getBundle(STATE);
        if (draft == null) return;
        String editId = draft.getString("editId");
        ArrayList<String> keys = draft.getStringArrayList("batchKeys");
        ArrayList<String> labels = draft.getStringArrayList("batchLabels");
        List<ChatLookup.ChatTarget> restoredBatch = null;
        if (keys != null && labels != null && keys.size() == labels.size() && keys.size() > 1) {
            restoredBatch = new ArrayList<>();
            for (int i = 0; i < keys.size(); i++) {
                restoredBatch.add(new ChatLookup.ChatTarget(keys.get(i), labels.get(i), "", false));
            }
        }
        showInternal(
            draft.getString("thread"),
            draft.getString("name"),
            draft.getString("text"),
            draft.getLong("at"),
            editId,
            restoredBatch
        );
    }

    void destroy() {
        if (pickerOpen != null) pickerOpen.dialog.dismiss();
        if (open != null) open.dialog.dismiss();
    }

    /** For tests: the sheet that's open, or null. */
    Dialog openSheet() {
        return open == null ? null : open.dialog;
    }
}
