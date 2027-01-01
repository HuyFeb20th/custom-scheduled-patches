package app.custom.scheduled;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Unexported Dark Mode host Activity for Custom Scheduled Messages.
 * Runs in its own taskAffinity ("app.custom.scheduled") so it never disrupts Messenger's back stack
 * or collides with HushMessenger's SettingsActivity.
 */
public final class ScheduledActivity extends Activity implements ScheduledUi.Host {
    static volatile long lastActiveUptimeMs;

    ScheduledUi ui;
    private ScheduledMessagesRow row;
    private boolean launchedOnlyForSheet;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        lastActiveUptimeMs = SystemClock.uptimeMillis();
        ScheduledMessages.ensureInitialized(this);
        ui = new ScheduledUi(this);

        applyDarkSystemBars();

        Intent launch = getIntent();
        boolean multiMode = launch != null && launch.getBooleanExtra(ScheduledMessages.MULTI_EXTRA, false);
        String openThread = launch == null ? null : launch.getStringExtra(ScheduledMessages.OPEN_EXTRA);
        String openName = launch == null ? null : launch.getStringExtra(ScheduledMessages.NAME_EXTRA);
        launchedOnlyForSheet = !multiMode && openThread != null && !openThread.isEmpty();

        ScheduledMessagesRow[] rowHolder = new ScheduledMessagesRow[1];
        View root = buildScreenRoot(this, launch, state, this::finish, rowHolder);
        row = rowHolder[0];
        setContentView(root);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent == null) return;
        setIntent(intent);
        lastActiveUptimeMs = SystemClock.uptimeMillis();
        boolean multiMode = intent.getBooleanExtra(ScheduledMessages.MULTI_EXTRA, false);
        String openThread = intent.getStringExtra(ScheduledMessages.OPEN_EXTRA);
        launchedOnlyForSheet = !multiMode && openThread != null && !openThread.isEmpty();
        if (row != null) row.destroy();
        ScheduledMessagesRow[] rowHolder = new ScheduledMessagesRow[1];
        View root = buildScreenRoot(this, intent, null, this::finish, rowHolder);
        row = rowHolder[0];
        setContentView(root);
    }

    static View buildScreenRoot(
        ScheduledUi.Host host,
        Intent launch,
        Bundle state,
        Runnable onClose,
        ScheduledMessagesRow[] rowOut
    ) {
        Context ctx = host.context();
        ScheduledUi ui = host.ui();

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.bg);
        root.setFitsSystemWindows(true);

        // Top app bar
        LinearLayout topBar = new LinearLayout(ctx);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(ui.surface);
        int padH = ui.dp(16);
        int padV = ui.dp(14);
        topBar.setPadding(padH, padV, padH, padV);

        ImageButton back = new ImageButton(ctx);
        back.setImageResource(android.R.drawable.ic_menu_close_clear_cancel);
        back.setBackgroundColor(Color.TRANSPARENT);
        back.setColorFilter(ui.text);
        back.setContentDescription(ScheduledUi.str(ctx, "scheduled_messages_close"));
        back.setOnClickListener(v -> {
            if (onClose != null) onClose.run();
        });
        LinearLayout.LayoutParams backParams = new LinearLayout.LayoutParams(ui.dp(36), ui.dp(36));
        backParams.setMarginEnd(ui.dp(10));
        topBar.addView(back, backParams);

        TextView title = new TextView(ctx);
        title.setText(ScheduledUi.str(ctx, "scheduled_messages_page_title"));
        title.setTextColor(ui.text);
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        topBar.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

        root.addView(topBar, new LinearLayout.LayoutParams(-1, -2));

        // 1px hairline divider
        LinearLayout divider = new LinearLayout(ctx);
        divider.setBackgroundColor(ui.border);
        root.addView(divider, new LinearLayout.LayoutParams(-1, ui.dp(1)));

        ScrollView scroll = new ScrollView(ctx);
        scroll.setBackgroundColor(ui.bg);
        scroll.setFillViewport(true);

        LinearLayout content = ui.column();
        int outer = ui.dp(16);
        content.setPadding(outer, outer, outer, ui.dp(28));
        scroll.addView(content, new LinearLayout.LayoutParams(-1, -2));

        ScheduledMessagesRow builtRow = new ScheduledMessagesRow(host);
        boolean multiMode = launch != null && launch.getBooleanExtra(ScheduledMessages.MULTI_EXTRA, false);
        String openThread = launch == null ? null : launch.getStringExtra(ScheduledMessages.OPEN_EXTRA);
        String openName = launch == null ? null : launch.getStringExtra(ScheduledMessages.NAME_EXTRA);
        boolean onlySheet = !multiMode && openThread != null && !openThread.isEmpty();

        builtRow.setMultiMode(multiMode || !onlySheet);
        builtRow.addTo(content);

        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        if (state != null) {
            builtRow.restoreState(state);
        } else if (onlySheet) {
            String preferred = ChatLookup.resolvePreferredName(ctx, openThread, openName);
            builtRow.show(openThread, preferred, "", 0L);
        }
        if (rowOut != null && rowOut.length > 0) {
            rowOut[0] = builtRow;
        }
        return root;
    }

    private void applyDarkSystemBars() {
        Window window = getWindow();
        if (window == null) return;
        window.setStatusBarColor(ui.surface);
        window.setNavigationBarColor(ui.bg);
        if (Build.VERSION.SDK_INT >= 23) {
            window.getDecorView().setSystemUiVisibility(0);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        lastActiveUptimeMs = SystemClock.uptimeMillis();
        if (row != null) row.fill(null);
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (row != null) row.saveState(outState);
    }

    @Override protected void onDestroy() {
        if (row != null) row.destroy();
        super.onDestroy();
    }

    @Override public Context context() {
        return this;
    }

    @Override public ScheduledUi ui() {
        return ui;
    }

    @Override public void startIntent(Intent intent) {
        startActivity(intent);
    }

    @Override public String appPackageName() {
        return getPackageName();
    }

    @Override public void finishIfOnlyForASheet() {
        if (launchedOnlyForSheet && !isFinishing() && !isChangingConfigurations()) {
            finish();
        }
    }

    @Override public void feedback(String message, int duration) {
        if (message == null || message.isEmpty()) return;
        Toast.makeText(this, message, duration).show();
    }
}
