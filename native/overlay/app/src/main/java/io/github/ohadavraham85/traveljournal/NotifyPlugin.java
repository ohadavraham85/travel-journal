package io.github.ohadavraham85.traveljournal;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

/**
 * Notifications for the journal:
 * ensure()/status(): the notification permission (Android 13+). Without it the tracking notification,
 * and its icon in the status bar, stay hidden even though tracking runs.
 * show(): "looks like you're at X – add a moment?" while the screen is off; tapping opens the app.
 */
@CapacitorPlugin(
    name = "Notify",
    permissions = { @Permission(alias = "post", strings = { "android.permission.POST_NOTIFICATIONS" }) }
)
public class NotifyPlugin extends Plugin {

    private boolean granted() {
        return Build.VERSION.SDK_INT < 33 || getPermissionState("post") == PermissionState.GRANTED;
    }

    private void answer(PluginCall call) {
        JSObject r = new JSObject();
        r.put("granted", granted());
        call.resolve(r);
    }

    @PluginMethod
    public void status(PluginCall call) {
        answer(call);
    }

    @PluginMethod
    public void ensure(PluginCall call) {
        if (granted()) {
            answer(call);
            return;
        }
        requestPermissionForAlias("post", call, "permissionCallback");
    }

    @PermissionCallback
    private void permissionCallback(PluginCall call) {
        answer(call);
    }

    /** The installed APK's build number (versionCode = the CI run number), for live web updates. */
    @PluginMethod
    public void info(PluginCall call) {
        JSObject r = new JSObject();
        try {
            android.content.pm.PackageInfo pi = getContext().getPackageManager().getPackageInfo(getContext().getPackageName(), 0);
            r.put("build", Build.VERSION.SDK_INT >= 28 ? (int) pi.getLongVersionCode() : pi.versionCode);
            r.put("name", pi.versionName);
        } catch (Exception e) {
            r.put("build", 0);
        }
        call.resolve(r);
    }

    private static final String CHANNEL = "moments";

    @PluginMethod
    public void show(PluginCall call) {
        if (!granted()) {
            call.reject("No notification permission", "NOT_AUTHORIZED");
            return;
        }
        Context ctx = getContext();
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "רגעים בדרך", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("שאלה כשנראה שעצרת במקום: להוסיף רגע ליומן?");
            nm.createNotificationChannel(ch);
        }
        Intent open = ctx.getPackageManager().getLaunchIntentForPackage(ctx.getPackageName());
        if (open == null) open = new Intent();
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(ctx, 7, open, flags);
        int icon = ctx.getResources().getIdentifier("ic_tracking", "drawable", ctx.getPackageName());
        if (icon == 0) icon = ctx.getApplicationInfo().icon;
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(ctx, CHANNEL) : new Notification.Builder(ctx);
        b.setSmallIcon(icon)
            .setContentTitle(call.getString("title", "יומן מסעות"))
            .setContentText(call.getString("text", ""))
            .setStyle(new Notification.BigTextStyle().bigText(call.getString("text", "")))
            .setAutoCancel(true)
            .setContentIntent(pi);
        if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_HIGH);
        nm.notify(call.getInt("id", 4201), b.build());
        call.resolve();
    }

    @PluginMethod
    public void clear(PluginCall call) {
        NotificationManager nm = (NotificationManager) getContext().getSystemService(Context.NOTIFICATION_SERVICE);
        nm.cancel(call.getInt("id", 4201));
        call.resolve();
    }
}
