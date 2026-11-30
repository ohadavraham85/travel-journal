package io.github.ohadavraham85.traveljournal;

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
 * Asks for the notification permission (Android 13+). Without it the tracking notification, and
 * its icon in the status bar, stay hidden even though tracking runs.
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
}
