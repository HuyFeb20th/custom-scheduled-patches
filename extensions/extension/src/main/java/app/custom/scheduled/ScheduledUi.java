package app.custom.scheduled;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.InputFilter;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;

/**
 * Self-contained Dark Mode UI toolkit + localized strings (Vietnamese & English).
 * Uses zero Android res/ XML IDs so it can NEVER trigger a resource conflict with HushMessenger.
 */
final class ScheduledUi {
    interface Host {
        Context context();
        ScheduledUi ui();
        void startIntent(Intent intent);
        void feedback(String message, int duration);
        void finishIfOnlyForASheet();
        String appPackageName();
    }

    final Context context;
    final boolean largeText;

    // Unified Dark Mode Palette
    final int bg = Color.parseColor("#0E1116");
    final int surface = Color.parseColor("#171B22");
    final int surfaceAlt = Color.parseColor("#1E242E");
    final int border = Color.parseColor("#2A313C");
    final int text = Color.parseColor("#F1F5F9");
    final int muted = Color.parseColor("#94A3B8");
    final int accent = Color.parseColor("#3B82F6");
    final int accentPressed = Color.parseColor("#2563EB");
    final int warning = Color.parseColor("#F59E0B");
    final int danger = Color.parseColor("#F87171");

    private static final int[] AVATAR_COLORS = new int[]{
        Color.parseColor("#1D4ED8"),
        Color.parseColor("#0F766E"),
        Color.parseColor("#6D28D9"),
        Color.parseColor("#B45309"),
        Color.parseColor("#0369A1"),
        Color.parseColor("#BE185D")
    };

    ScheduledUi(Context context) {
        this.context = context;
        this.largeText = context.getResources().getConfiguration().fontScale >= 1.25f;
    }

    int dp(float value) {
        return Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.getResources().getDisplayMetrics()
        ));
    }

    LinearLayout column() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    LinearLayout cardColumn() {
        LinearLayout layout = column();
        GradientDrawable bgDrawable = new GradientDrawable();
        bgDrawable.setColor(surface);
        bgDrawable.setCornerRadius(dp(12));
        bgDrawable.setStroke(dp(1), border);
        layout.setBackground(bgDrawable);
        int pad = dp(14);
        layout.setPadding(pad, pad, pad, pad);
        return layout;
    }

    LinearLayout pickerRow() {
        LinearLayout layout = row();
        GradientDrawable bgDrawable = new GradientDrawable();
        bgDrawable.setColor(surfaceAlt);
        bgDrawable.setCornerRadius(dp(10));
        bgDrawable.setStroke(dp(1), border);
        layout.setBackground(bgDrawable);
        layout.setPadding(dp(10), dp(8), dp(10), dp(8));
        layout.setClickable(true);
        layout.setFocusable(true);
        return layout;
    }

    LinearLayout recipientChipBox() {
        LinearLayout layout = row();
        GradientDrawable bgDrawable = new GradientDrawable();
        bgDrawable.setColor(bg);
        bgDrawable.setCornerRadius(dp(10));
        bgDrawable.setStroke(dp(1), border);
        layout.setBackground(bgDrawable);
        layout.setPadding(dp(8), dp(6), dp(8), dp(6));
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    /** Forces Material dark dialog + UI_MODE_NIGHT_YES so DatePickerDialog/TimePickerDialog never turn white. */
    static Context darkDialogContext(Context base) {
        Configuration nightCfg = new Configuration(base.getResources().getConfiguration());
        nightCfg.uiMode = (nightCfg.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | Configuration.UI_MODE_NIGHT_YES;
        Context nightCtx = base.createConfigurationContext(nightCfg);
        return new ContextThemeWrapper(nightCtx, android.R.style.Theme_Material_Dialog_Alert);
    }

    LinearLayout row() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        return layout;
    }

    void add(LinearLayout parent, View child, int topMarginDp) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        if (topMarginDp > 0) params.topMargin = dp(topMarginDp);
        parent.addView(child, params);
    }

    TextView text(String value, float sizeSp, int color, boolean bold) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    TextView notice(String value, boolean warn) {
        TextView view = text(value, 13, warn ? warning : muted, false);
        GradientDrawable box = new GradientDrawable();
        box.setColor(warn ? Color.parseColor("#2A2112") : surfaceAlt);
        box.setCornerRadius(dp(10));
        box.setStroke(dp(1), warn ? Color.parseColor("#78521A") : border);
        view.setBackground(box);
        view.setPadding(dp(12), dp(10), dp(12), dp(10));
        return view;
    }

    Button button(String label) {
        Button btn = new Button(context);
        btn.setAllCaps(false);
        btn.setText(label);
        btn.setTextSize(13);
        btn.setTextColor(text);
        btn.setMinHeight(dp(38));
        btn.setMinimumHeight(dp(38));
        btn.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable bgDrawable = new GradientDrawable();
        bgDrawable.setColor(surfaceAlt);
        bgDrawable.setCornerRadius(dp(8));
        bgDrawable.setStroke(dp(1), border);
        btn.setBackground(bgDrawable);
        return btn;
    }

    Button destructiveButton(String label) {
        Button btn = button(label);
        btn.setTextColor(danger);
        return btn;
    }

    Button primaryButton(String label) {
        Button btn = button(label);
        btn.setTextColor(Color.WHITE);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable bgDrawable = new GradientDrawable();
        bgDrawable.setColor(accent);
        bgDrawable.setCornerRadius(dp(8));
        btn.setBackground(bgDrawable);
        return btn;
    }

    EditText field(String hint, int maxLength, boolean singleLine) {
        EditText edit = new EditText(context);
        edit.setHint(hint);
        edit.setHintTextColor(muted);
        edit.setTextColor(text);
        edit.setTextSize(14);
        edit.setSingleLine(singleLine);
        if (maxLength > 0) {
            edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxLength)});
        }
        GradientDrawable bgDrawable = new GradientDrawable();
        bgDrawable.setColor(bg);
        bgDrawable.setCornerRadius(dp(10));
        bgDrawable.setStroke(dp(1), border);
        edit.setBackground(bgDrawable);
        edit.setPadding(dp(12), dp(10), dp(12), dp(10));
        return edit;
    }

    CheckBox checkBox(boolean checked) {
        CheckBox cb = new CheckBox(context);
        cb.setChecked(checked);
        cb.setButtonTintList(new ColorStateList(
            new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
            new int[]{accent, muted}
        ));
        return cb;
    }

    ImageView avatarView(int sizeDp) {
        ImageView view = new ImageView(context);
        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
        view.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v, android.graphics.Outline outline) {
                outline.setOval(0, 0, v.getWidth(), v.getHeight());
            }
        });
        view.setClipToOutline(true);
        view.setLayoutParams(new ViewGroup.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return view;
    }

    Drawable defaultAvatarDrawable(String label, int sizeDp) {
        String initials = extractInitials(label);
        int bgColor = AVATAR_COLORS[Math.abs((label == null ? "" : label).hashCode()) % AVATAR_COLORS.length];
        int sizePx = dp(sizeDp);
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Rect bounds = new Rect();

            @Override public void draw(Canvas canvas) {
                Rect r = getBounds();
                float cx = r.exactCenterX();
                float cy = r.exactCenterY();
                float radius = Math.min(r.width(), r.height()) / 2f;
                paint.setColor(bgColor);
                canvas.drawCircle(cx, cy, radius, paint);

                paint.setColor(Color.WHITE);
                paint.setTypeface(Typeface.DEFAULT_BOLD);
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setTextSize(radius * 0.78f);
                paint.getTextBounds(initials, 0, initials.length(), bounds);
                canvas.drawText(initials, cx, cy + bounds.height() / 2f - bounds.bottom, paint);
            }

            @Override public int getIntrinsicWidth() { return sizePx; }
            @Override public int getIntrinsicHeight() { return sizePx; }
            @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
            @Override public void setColorFilter(android.graphics.ColorFilter colorFilter) { paint.setColorFilter(colorFilter); }
            @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        };
    }

    private static String extractInitials(String name) {
        if (name == null) return "?";
        String trimmed = name.trim();
        if (trimmed.isEmpty()) return "?";
        String[] parts = trimmed.split("\\s+");
        if (parts.length == 1) {
            return parts[0].substring(0, Math.min(2, parts[0].length())).toUpperCase(Locale.ROOT);
        }
        return (parts[0].substring(0, 1) + parts[parts.length - 1].substring(0, 1)).toUpperCase(Locale.ROOT);
    }

    /** Dark Mode replacement for HushMessenger's SettingsDialog with identical body/action contract. */
    static final class DarkDialog {
        final Dialog dialog;
        final LinearLayout body;
        private final LinearLayout actions;
        private final ScheduledUi ui;

        DarkDialog(Context context, ScheduledUi ui, String title, String subtitle) {
            this.ui = ui;
            dialog = new Dialog(context, android.R.style.Theme_Material_Dialog_NoActionBar);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

            LinearLayout container = ui.column();
            GradientDrawable sheetBg = new GradientDrawable();
            sheetBg.setColor(ui.surface);
            sheetBg.setCornerRadius(ui.dp(16));
            sheetBg.setStroke(ui.dp(1), ui.border);
            container.setBackground(sheetBg);
            container.setPadding(ui.dp(18), ui.dp(18), ui.dp(18), ui.dp(14));

            container.addView(ui.text(title, 17, ui.text, true));
            if (subtitle != null && !subtitle.isEmpty()) {
                TextView sub = ui.text(subtitle, 13, ui.muted, false);
                ui.add(container, sub, 4);
            }

            body = ui.column();
            ui.add(container, body, 14);

            actions = ui.row();
            actions.setGravity(Gravity.END);
            ui.add(container, actions, 16);

            dialog.setContentView(container);
            Window window = dialog.getWindow();
            if (window != null) {
                window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                window.setLayout((int) (context.getResources().getDisplayMetrics().widthPixels * 0.92f), -2);
                window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            }
        }

        void action(Button button) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
            if (actions.getChildCount() > 0) params.setMarginStart(ui.dp(8));
            actions.addView(button, params);
        }

        void show() {
            dialog.show();
        }
    }

    /** Creates the circular Dark Mode Clock overlay button anchored in Messenger's top-right corner. */
    static FrameLayout createClockOverlayButton(Context context, View.OnClickListener onClick) {
        ScheduledUi ui = new ScheduledUi(context);
        FrameLayout wrapper = new FrameLayout(context);
        wrapper.setClickable(true);
        wrapper.setFocusable(true);
        wrapper.setElevation(ui.dp(12));
        wrapper.setContentDescription(menuRowLabel(context));
        wrapper.setOnClickListener(onClick);

        int circlePx = ui.dp(38);
        View circle = new View(context) {
            private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

            {
                fillPaint.setStyle(Paint.Style.FILL);
                fillPaint.setColor(ui.surface);
                ringPaint.setStyle(Paint.Style.STROKE);
                ringPaint.setStrokeWidth(ui.dp(1.4f));
                ringPaint.setColor(ui.accent);
                iconPaint.setStyle(Paint.Style.STROKE);
                iconPaint.setStrokeCap(Paint.Cap.ROUND);
                iconPaint.setStrokeWidth(ui.dp(1.8f));
                iconPaint.setColor(ui.text);
            }

            @Override protected void onDraw(Canvas canvas) {
                float cx = getWidth() / 2f;
                float cy = getHeight() / 2f;
                float r = Math.min(cx, cy) - ui.dp(1.5f);
                canvas.drawCircle(cx, cy, r, fillPaint);
                canvas.drawCircle(cx, cy, r, ringPaint);

                float dialR = r * 0.56f;
                canvas.drawCircle(cx, cy, dialR, iconPaint);
                // 10:10-like / 12 -> 3 clock hands for instant recognition
                canvas.drawLine(cx, cy, cx, cy - dialR * 0.55f, iconPaint);
                canvas.drawLine(cx, cy, cx + dialR * 0.45f, cy + dialR * 0.2f, iconPaint);
            }
        };
        FrameLayout.LayoutParams circleParams = new FrameLayout.LayoutParams(circlePx, circlePx);
        circleParams.gravity = Gravity.CENTER;
        wrapper.addView(circle, circleParams);

        TextView badge = new TextView(context);
        badge.setTag("custom_scheduled_clock_badge");
        badge.setTextColor(Color.WHITE);
        badge.setTextSize(9.5f);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setGravity(Gravity.CENTER);
        badge.setPadding(ui.dp(4), ui.dp(1), ui.dp(4), ui.dp(1));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(ui.accentPressed);
        badgeBg.setCornerRadius(ui.dp(8));
        badge.setBackground(badgeBg);
        badge.setVisibility(View.GONE);
        FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(-2, -2);
        badgeParams.gravity = Gravity.TOP | Gravity.END;
        wrapper.addView(badge, badgeParams);

        return wrapper;
    }

    static void updateClockOverlayBadge(FrameLayout overlay, int count) {
        if (overlay == null) return;
        View badgeView = overlay.findViewWithTag("custom_scheduled_clock_badge");
        if (!(badgeView instanceof TextView)) return;
        TextView badge = (TextView) badgeView;
        if (count <= 0) {
            badge.setVisibility(View.GONE);
        } else {
            badge.setText(count > 99 ? "99+" : String.valueOf(count));
            badge.setVisibility(View.VISIBLE);
        }
    }

    static String menuRowLabel(Context context) {
        return isVietnamese(context) ? "Lên lịch tin nhắn" : "Scheduled messages";
    }

    private static boolean isVietnamese(Context context) {
        try {
            Locale locale = context.getResources().getConfiguration().getLocales().get(0);
            return locale != null && "vi".equalsIgnoreCase(locale.getLanguage());
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** Offline Vietnamese/English strings with zero res/ XML collision. */
    static String str(Context context, String key, Object... args) {
        boolean vi = isVietnamese(context);
        String template;
        switch (key) {
            case "scheduled_messages_page_title":
                template = vi ? "Tin nhắn đã lên lịch" : "Scheduled messages";
                break;
            case "scheduled_messages_row":
                template = vi ? "Lên lịch tin nhắn" : "Schedule a message";
                break;
            case "scheduled_messages_to":
                template = vi ? "Gửi đến: %s" : "To: %s";
                break;
            case "scheduled_messages_multi_to":
                template = vi ? "Gửi đến %d cuộc trò chuyện đã chọn" : "To %d selected conversations";
                break;
            case "scheduled_messages_hint":
                template = vi ? "Nhập nội dung tin nhắn..." : "Write a message...";
                break;
            case "scheduled_messages_count":
                template = vi ? "Đang chờ: %d / %d" : "Waiting: %d / %d";
                break;
            case "scheduled_messages_new_multi":
                template = vi ? "Tạo mới" : "New";
                break;
            case "scheduled_messages_none":
                template = vi ? "Chưa có tin nhắn nào đang chờ gửi." : "No scheduled messages waiting.";
                break;
            case "scheduled_messages_at":
                template = vi ? "Gửi lúc %s" : "Sends %s";
                break;
            case "scheduled_messages_missed":
                template = vi ? "Bị lỡ — %s" : "Missed — %s";
                break;
            case "scheduled_messages_edit":
                template = vi ? "Sửa" : "Edit";
                break;
            case "scheduled_messages_edit_title":
                template = vi ? "Sửa tin nhắn đã lên lịch" : "Edit scheduled message";
                break;
            case "scheduled_messages_save_edit":
                template = vi ? "Lưu thay đổi" : "Save changes";
                break;
            case "scheduled_messages_cancel":
                template = vi ? "Hủy" : "Cancel";
                break;
            case "scheduled_messages_remove":
                template = vi ? "Xóa" : "Remove";
                break;
            case "scheduled_messages_close":
                template = vi ? "Đóng" : "Close";
                break;
            case "scheduled_messages_schedule":
                template = vi ? "Lên lịch" : "Schedule";
                break;
            case "scheduled_messages_schedule_multi":
                template = vi ? "Lên lịch (%d)" : "Schedule (%d)";
                break;
            case "scheduled_messages_exact_help":
                template = vi ? "Android đang giới hạn báo thức chính xác. Hãy bật quyền để tin nhắn gửi đúng phút." : "Android is holding alarms back. Allow exact timing so messages send on the minute.";
                break;
            case "scheduled_messages_exact":
                template = vi ? "Allow exact timing" : "Allow exact timing";
                break;
            case "scheduled_messages_exact_missing":
                template = vi ? "Không mở được trang cài đặt báo thức." : "Can't open Alarms and reminders.";
                break;
            case "scheduled_messages_saved":
                template = vi ? "Đã lên lịch lúc %s" : "Scheduled for %s";
                break;
            case "scheduled_messages_batch_saved":
                template = vi ? "Đã lên lịch %d tin nhắn lúc %s" : "Scheduled %d messages for %s";
                break;
            case "scheduled_messages_batch_partial":
                template = vi ? "Đã thêm %d tin, bỏ qua %d tin do đạt giới hạn 500." : "Added %d, skipped %d (limit 500).";
                break;
            case "scheduled_messages_updated":
                template = vi ? "Đã cập nhật lịch gửi lúc %s" : "Updated for %s";
                break;
            case "scheduled_messages_canceled":
                template = vi ? "Đã hủy tin nhắn chờ." : "Message canceled.";
                break;
            case "scheduled_messages_removed":
                template = vi ? "Đã xóa tin nhắn bị lỡ." : "Missed message removed.";
                break;
            case "scheduled_messages_cancel_failed":
                template = vi ? "Không thể hủy tin nhắn này." : "Couldn't cancel message.";
                break;
            case "scheduled_messages_no_text":
                template = vi ? "Vui lòng nhập nội dung tin nhắn." : "Enter a message first.";
                break;
            case "scheduled_messages_too_soon":
                template = vi ? "Thời gian gửi phải cách hiện tại ít nhất 1 phút." : "Pick a time at least 1 minute from now.";
                break;
            case "scheduled_messages_full":
                template = vi ? "Đã đạt giới hạn 500 tin nhắn chờ." : "Maximum of 500 waiting messages reached.";
                break;
            case "scheduled_messages_edit_missing":
                template = vi ? "Không tìm thấy tin nhắn cần sửa." : "Scheduled message not found.";
                break;
            case "scheduled_messages_failed":
                template = vi ? "Không lưu được tin nhắn." : "Couldn't save message.";
                break;
            case "scheduled_messages_pick_title":
                template = vi ? "Chọn người nhận / nhóm" : "Select recipients";
                break;
            case "scheduled_messages_pick_subtitle":
                template = vi ? "Ưu tiên hiển thị biệt danh cục bộ, gửi cùng 1 nội dung" : "Shows local nicknames first, sends the same message to all";
                break;
            case "scheduled_messages_pick_search":
                template = vi ? "Tìm theo biệt danh hoặc tên..." : "Search by nickname or name...";
                break;
            case "scheduled_messages_selected":
                template = vi ? "Đã chọn: %d" : "Selected: %d";
                break;
            case "scheduled_messages_select_all":
                template = vi ? "Chọn hết" : "Select all";
                break;
            case "scheduled_messages_clear_all":
                template = vi ? "Bỏ chọn" : "Clear all";
                break;
            case "scheduled_messages_loading_chats":
                template = vi ? "Đang đọc danh sách chat cục bộ..." : "Reading local chats...";
                break;
            case "scheduled_messages_pick_empty":
                template = vi ? "Không tìm thấy cuộc trò chuyện nào trong cache cục bộ." : "No matching chats found in local cache.";
                break;
            case "scheduled_messages_continue":
                template = vi ? "Tiếp tục" : "Continue";
                break;
            case "scheduled_messages_no_target":
                template = vi ? "Hãy chọn ít nhất 1 người hoặc nhóm." : "Select at least one chat.";
                break;
            case "scheduled_messages_nickname_hint":
                template = vi ? "Tên gốc: %s" : "Original: %s";
                break;
            case "scheduled_messages_group_label":
                template = vi ? "Nhóm trò chuyện" : "Group chat";
                break;
            case "scheduled_messages_direct_label":
                template = vi ? "Trò chuyện trực tiếp" : "Direct chat";
                break;
            case "scheduled_messages_selected_recipients":
                template = vi ? "Người nhận đã chọn (%d)" : "Selected recipients (%d)";
                break;
            case "scheduled_messages_change_recipients":
                template = vi ? "Đổi người nhận" : "Change";
                break;
            case "scheduled_messages_too_soon_hint":
                template = vi ? "Giờ đang chọn đã qua hoặc dưới 1 phút tới. Hãy chọn ngày/giờ mới." : "Selected time is in the past or under 1 minute from now.";
                break;
            case "hidden_chats_unnamed":
                template = vi ? "Cuộc trò chuyện" : "Unnamed chat";
                break;
            default:
                template = key;
                break;
        }
        return args == null || args.length == 0 ? template : String.format(Locale.getDefault(), template, args);
    }
}
