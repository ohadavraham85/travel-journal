package io.github.ohadavraham85.traveljournal;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * After the phone restarts, Android doesn't let an app start GPS tracking on its own. If tracking was on,
 * remind the user with one tap to continue (opening the app resumes it).
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        if (!ctx.getSharedPreferences(TrackerService.PREFS, Context.MODE_PRIVATE).getBoolean("on", false)) return;
        TrackerService.postResume(ctx, "הטלפון הופעל מחדש והמעקב נעצר. לחץ כדי להמשיך לרשום את המסלול.");
    }
}
