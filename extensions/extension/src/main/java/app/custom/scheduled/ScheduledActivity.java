package app.custom.scheduled;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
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
public final class ScheduledActivity extends Activity {
    ScheduledUi ui;
    private ScheduledMessagesRow row;
    private boolean launchedOnlyForSheet;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ScheduledMessages.ensureInitialized(this);
        ui = new ScheduledUi(this);

        applyDarkSystemBars();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.bg);
        root.setFitsSystemWindows(true);

        // Top app bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(ui.surface);
        int padH = ui.dp(16);
        int padV = ui.dp(14);
        topBar.setPadding(padH, padV, padH, padV);

        ImageButton back = new ImageButton(this);
        back.setImageResource(android.R.drawable.ic_menu_close_clear_cancel);
        back.setBackgroundColor(Color.TRANSPARENT);
        back.setColorFilter(ui.text);
        back.setContentDescription(ScheduledUi.str(this, "scheduled_messages_close"));
        back.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams backParams = new LinearLayout.LayoutParams(ui.dp(36), ui.dp(36));
        backParams.setMarginEnd(ui.dp(10));
        topBar.addView(back, backParams);

        TextView title = new TextView(this);
        title.setText(ScheduledUi.str(this, "scheduled_messages_page_title"));
        title.setTextColor(ui.text);
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        topBar.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

        root.addView(topBar, new LinearLayout.LayoutParams(-1, -2));

        // 1px hairline divider
        LinearLayout divider = new LinearLayout(this);
        divider.setBackgroundColor(ui.border);
        root.addView(divider, new LinearLayout.LayoutParams(-1, ui.dp(1)));

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(ui.bg);
        scroll.setFillViewport(true);

        LinearLayout content = ui.column();
        int outer = ui.dp(16);
        content.setPadding(outer, outer, outer, ui.dp(28));
        scroll.addView(content, new LinearLayout.LayoutParams(-1, -2));

        row = new ScheduledMessagesRow(this);
        Intent launch = getIntent();
        boolean multiMode = launch != null && launch.getBooleanExtra(ScheduledMessages.MULTI_EXTRA, false);
        String openThread = launch == null ? null : launch.getStringExtra(ScheduledMessages.OPEN_EXTRA);
        String openName = launch == null ? null : launch.getStringExtra(ScheduledMessages.NAME_EXTRA);
        launchedOnlyForSheet = !multiMode && openThread != null && !openThread.isEmpty();

        row.setMultiMode(multiMode || !launchedOnlyForSheet);
        row.addTo(content);

        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);

        if (state != null) {
            row.restoreState(state);
        } else if (launchedOnlyForSheet) {
            String preferred = ChatLookup.resolvePreferredName(this, openThread, openName);
            row.show(openThread, preferred, "", 0L);
        }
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

    void finishIfOnlyForASheet() {
        if (launchedOnlyForSheet && !isFinishing() && !isChangingConfigurations()) {
            finish();
        }
    }

    void feedback(String message, int duration) {
        if (message == null || message.isEmpty()) return;
        Toast.makeText(this, message, duration).show();
    }
}
