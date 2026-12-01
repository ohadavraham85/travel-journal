package io.github.ohadavraham85.traveljournal;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** The journal's side of TrackerService: start/stop, read the recorded points, places for naming stays, permissions. */
@CapacitorPlugin(
    name = "Tracker",
    permissions = {
        @Permission(alias = "location", strings = { Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION }),
        @Permission(alias = "activity", strings = { Manifest.permission.ACTIVITY_RECOGNITION })
    }
)
public class TrackerPlugin extends Plugin implements TrackerService.Listener {

    private SharedPreferences prefs() {
        return getContext().getSharedPreferences(TrackerService.PREFS, Context.MODE_PRIVATE);
    }

    @Override
    public void load() {
        TrackerService.listener = this;
    }

    @Override
    protected void handleOnDestroy() {
        if (TrackerService.listener == this) TrackerService.listener = null;
        super.handleOnDestroy();
    }

    // ---------- permissions ----------

    private JSObject permState() {
        JSObject r = new JSObject();
        r.put("granted", getPermissionState("location") == PermissionState.GRANTED);
        PowerManager pm = (PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
        r.put("battery", Build.VERSION.SDK_INT < 23 || pm.isIgnoringBatteryOptimizations(getContext().getPackageName()));
        return r;
    }

    @PluginMethod
    public void ensure(PluginCall call) {
        if (getPermissionState("location") == PermissionState.GRANTED) {
            call.resolve(permState());
            return;
        }
        requestPermissionForAlias("location", call, "locationCallback");
    }

    @PermissionCallback
    private void locationCallback(PluginCall call) {
        call.resolve(permState());
    }

    /** The motion-sensor permission ("Physical activity"), for turning GPS off the moment we stop. */
    @PluginMethod
    public void ensureActivity(PluginCall call) {
        if (Build.VERSION.SDK_INT < 29 || getPermissionState("activity") == PermissionState.GRANTED) {
            activityGranted(call);
            return;
        }
        requestPermissionForAlias("activity", call, "activityCallback");
    }

    @PermissionCallback
    private void activityCallback(PluginCall call) {
        activityGranted(call);
    }

    private void activityGranted(PluginCall call) {
        boolean ok = TrackerService.canRecognizeActivity(getContext());
        TrackerService svc = TrackerService.instance;
        if (ok && svc != null) svc.startActivityUpdates();
        JSObject r = new JSObject();
        r.put("granted", ok);
        call.resolve(r);
    }

    /** Current permission state, without asking. */
    @PluginMethod
    public void perms(PluginCall call) {
        call.resolve(permState());
    }

    /** Opens the system "let this app run in the background" dialog (no more battery restrictions). */
    @PluginMethod
    public void requestBattery(PluginCall call) {
        try {
            if (Build.VERSION.SDK_INT >= 23 && !permState().getBoolean("battery", true)) {
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getContext().getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(i);
            }
        } catch (Exception ignored) {}
        call.resolve(permState());
    }

    @PluginMethod
    public void openSettings(PluginCall call) {
        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getContext().getPackageName()));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getContext().startActivity(i);
        call.resolve();
    }

    // ---------- tracking ----------

    @PluginMethod
    public void start(PluginCall call) {
        if (getPermissionState("location") != PermissionState.GRANTED) {
            call.reject("No location permission", "NOT_AUTHORIZED");
            return;
        }
        String tripId = call.getString("tripId", "");
        SharedPreferences.Editor ed = prefs().edit().putBoolean("on", true).putString("tripId", tripId);
        // Continue from the journal's last point (so a restart doesn't add a jump), and start a fresh stay.
        Double lng = call.getDouble("lastLng"), lat = call.getDouble("lastLat");
        Long t = call.getLong("lastT");
        if (lng != null && lat != null && t != null) {
            ed.putLong("lastLng", Double.doubleToRawLongBits(lng)).putLong("lastLat", Double.doubleToRawLongBits(lat)).putLong("lastT", t);
        }
        ed.remove("anchorT").apply();
        try {
            TrackerService.start(getContext());
        } catch (Exception e) {
            call.reject("Could not start tracking: " + e.getMessage());
            return;
        }
        call.resolve(status());
    }

    @PluginMethod
    public void stop(PluginCall call) {
        TrackerService.stop(getContext());
        call.resolve(status());
    }

    private JSObject status() {
        SharedPreferences p = prefs();
        JSObject r = new JSObject();
        r.put("on", p.getBoolean("on", false));
        r.put("running", TrackerService.running);
        r.put("tripId", p.getString("tripId", ""));
        String today = TrackerService.day(System.currentTimeMillis() / 1000);
        r.put("kmToday", today.equals(p.getString("kmDay", "")) ? p.getFloat("kmToday", 0f) : 0f);
        r.put("power", p.getString("power", "balanced"));
        r.put("still", TrackerService.still);
        r.put("moveAlerts", p.getBoolean("moveAlerts", true));
        r.put("dwellMin", p.getInt("dwellMin", 5));
        return r;
    }

    @PluginMethod
    public void status(PluginCall call) {
        call.resolve(status());
    }

    /**
     * Returns the recorded points not yet acknowledged: [[lng,lat,t],…]. They stay on disk until ack(),
     * so nothing is lost if the app dies before saving them (the journal ignores repeats).
     */
    @PluginMethod
    public void take(PluginCall call) {
        File pending = TrackerService.pendingFile(getContext());
        File taking = new File(getContext().getFilesDir(), "track-taking.txt");
        JSArray pts = new JSArray();
        synchronized (TrackerService.class) {
            if (!taking.exists() && pending.exists()) pending.renameTo(taking);
        }
        if (taking.exists()) {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(taking), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    String[] f = line.split(",");
                    if (f.length < 3) continue;
                    try {
                        pts.put(new JSArray().put(Double.parseDouble(f[0])).put(Double.parseDouble(f[1])).put(Long.parseLong(f[2].trim())));
                    } catch (NumberFormatException ignored) {}
                }
            } catch (Exception e) {
                call.reject("Reading the track failed: " + e.getMessage());
                return;
            }
        }
        JSObject res = new JSObject();
        res.put("points", pts);
        call.resolve(res);
    }

    @PluginMethod
    public void ack(PluginCall call) {
        new File(getContext().getFilesDir(), "track-taking.txt").delete();
        call.resolve();
    }

    /** Battery mode: "precise" | "balanced" | "saver". Applies at once if tracking. */
    @PluginMethod
    public void setPower(PluginCall call) {
        String mode = call.getString("mode", "balanced");
        if (!mode.equals("precise") && !mode.equals("saver")) mode = "balanced";
        prefs().edit().putString("power", mode).apply();
        TrackerService svc = TrackerService.instance;
        if (svc != null) svc.applyPower();
        call.resolve(status());
    }

    /** Minutes in one place before "are you here?": {min: 3|5|10}. */
    @PluginMethod
    public void setDwell(PluginCall call) {
        int m = call.getInt("min", 5);
        prefs().edit().putInt("dwellMin", Math.max(2, Math.min(30, m))).apply();
        call.resolve(status());
    }

    /** Pop-up alerts when movement starts / stops: {on:boolean}. */
    @PluginMethod
    public void setMoveAlerts(PluginCall call) {
        prefs().edit().putBoolean("moveAlerts", call.getBoolean("on", true)).apply();
        call.resolve(status());
    }

    /** Named places for "are you at X?": [{kind:"plan"|"stop"|"city", name, lat, lng, type?, id?, date?, place?}]. */
    @PluginMethod
    public void setPlaces(PluginCall call) {
        JSArray places = call.getArray("places", new JSArray());
        prefs().edit().putString("places", places.toString()).apply();
        call.resolve();
    }

    /** The pending "are you here?" question, if any, and clears it. */
    @PluginMethod
    public void takeAsk(PluginCall call) {
        String s = prefs().getString("ask", null);
        prefs().edit().remove("ask").apply();
        JSObject r = new JSObject();
        try {
            if (s != null) r.put("ask", JSObject.fromJSONObject(new JSONObject(s)));
        } catch (Exception ignored) {}
        call.resolve(r);
    }

    // ---------- events from the service ----------

    @Override
    public void onPoint(double lng, double lat, long t) {
        JSObject d = new JSObject();
        d.put("lng", lng);
        d.put("lat", lat);
        d.put("t", t);
        notifyListeners("point", d);
    }

    @Override
    public void onAsk(JSONObject ask) {
        notifyListeners("ask", new JSObject());
    }

    @Override
    public void onState() {
        notifyListeners("state", status());
    }
}
