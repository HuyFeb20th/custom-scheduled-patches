package app.custom.scheduled;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Custom scheduled messages' alarm receiver, plus reboot and Messenger update broadcasts
 * that clear Android alarms and require re-arming.
 *
 * Declared in AndroidManifest.xml with android:exported="false" and isolated action
 * "app.custom.scheduled.ACTION_SEND" so it never collides with HushMessenger.
 */
public final class ScheduledSendReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        try {
            Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
            ScheduledMessages.ensureInitialized(app);
            // Null when called directly rather than delivered by AlarmManager, as in tests.
            PendingResult pending = goAsync();
            ScheduledMessages.received(app, intent.getAction(), pending == null ? null : pending::finish);
        } catch (Throwable error) {
            Log.e(ScheduledMessages.LOG_TAG, "Can't handle the custom scheduled message alarm", error);
        }
    }
}
