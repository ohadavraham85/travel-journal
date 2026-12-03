package io.github.ohadavraham85.traveljournal;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import android.Manifest;
import android.content.pm.PackageManager;

import com.google.android.gms.location.ActivityRecognition;
import com.google.android.gms.location.ActivityTransition;
import com.google.android.gms.location.ActivityTransitionRequest;
import com.google.android.gms.location.DetectedActivity;
import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationCallback;
import com.google.android.gms.location.LocationRequest;
import com.google.android.gms.location.LocationResult;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Route tracking that doesn't depend on the app's screen being alive.
 *
 * A foreground service (the ongoing "tracking" notification) receives GPS fixes, filters them, and appends
 * them to a file; the journal reads that file whenever it opens (TrackerPlugin.take). It keeps running when the
 * app is swiped away. It also notices a stay of 10+ minutes in one spot and asks "are you at X? add a moment?",
 * using the named places (plans, cities) the journal sent with TrackerPlugin.setPlaces.
 */
public class TrackerService extends Service {

    static final String ACTION_START = "start";
    static final String ACTION_STOP = "stop";
    static final String PREFS = "tracker";
    static final String CH_TRACK = "tracking";
    static final String CH_MOMENTS = "moments";
    static final int NOTIF_TRACK = 4100;
    static final int NOTIF_ASK = 4201;
    static final int NOTIF_RESUME = 4202;
    static final int NOTIF_MOVE = 4203;
    static final String CH_MOVE = "movement";

    static final float MAX_ACCURACY_M = 80f;
    static final double MIN_STEP_KM = 0.015;
    static final double DWELL_KM = 0.12;
    static final long DWELL_SEC = 10 * 60;

    /** Set by TrackerPlugin so live points and questions reach the open app. */
    interface Listener {
        void onPoint(double lng, double lat, long t);
        void onAsk(JSONObject ask);
        void onState();
    }

    static volatile Listener listener;
    static volatile boolean running;
    /** The running service, so a new battery setting applies at once. */
    static volatile TrackerService instance;
    /** True while standing still: GPS is off; the motion sensor (or, without it, a rare network check) wakes it. */
    static volatile boolean still;

    static final long STILL_AFTER_SEC = 5 * 60;
    /** Moving fast (a highway): fewer points — the line between them follows the road anyway. */
    static volatile boolean fast;
    /** Night (23:00-07:00) while still: hardly any checks. */
    static volatile boolean night;

    static boolean isNight() {
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return h >= 23 || h < 7;
    }

    private FusedLocationProviderClient fused;
    private LocationCallback callback;
    private Handler handler;
    private SharedPreferences prefs;
    private long lastNotifUpdate;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            long now = System.currentTimeMillis() / 1000;
            checkDwell(now);
            // No real movement for 5 minutes (still inside the stay radius): stop the GPS until we move again.
            if (!still && !"precise".equals(power()) && prefs.contains("anchorT") && now - prefs.getLong("anchorT", now) >= STILL_AFTER_SEC) {
                setStill(true);
            }
            if (still && night != isNight()) { night = isNight(); if (!canRecognizeActivity(TrackerService.this)) reRequest(); }
            handler.postDelayed(this, 60_000);
        }
    };

    static File pendingFile(Context ctx) {
        return new File(ctx.getFilesDir(), "track-pending.txt");
    }

    static void start(Context ctx) {
        Intent i = new Intent(ctx, TrackerService.class).setAction(ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
        else ctx.startService(i);
    }

    static void stop(Context ctx) {
        ctx.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("on", false).apply();
        ctx.stopService(new Intent(ctx, TrackerService.class));
        Listener l = listener;
        if (l != null) l.onState();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        handler = new Handler(Looper.getMainLooper());
        fused = LocationServices.getFusedLocationProviderClient(this);
        channels(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            stop(this);
            return START_NOT_STICKY;
        }
        if (!prefs.getBoolean("on", false)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            Notification n = buildTrackingNotification();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_TRACK, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            } else {
                startForeground(NOTIF_TRACK, n);
            }
        } catch (Exception e) {
            // Android refuses to start location tracking from the background (e.g. the system restarted us).
            // Leave "on" set and ask the user to open the app, which resumes it.
            postResume(this, "המעקב נעצר. לחץ כדי להמשיך לרשום את המסלול.");
            stopSelf();
            return START_NOT_STICKY;
        }
        instance = this;
        still = false;
        fast = false;
        requestUpdates();
        startActivityUpdates();
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, 60_000);
        running = true;
        Listener l = listener;
        if (l != null) l.onState();
        return START_STICKY;
    }

    String power() {
        return prefs.getString("power", "balanced");
    }

    /**
     * Battery modes. Moving: GPS (more often for "precise", batched for the others so the phone wakes less).
     * Standing still: "balanced" asks the network (cell/Wi-Fi, no GPS) every 3 minutes, "saver" every 10.
     */
    private LocationRequest request() {
        String p = power();
        if (still && canRecognizeActivity(this)) {
            // GPS fully off: only locations other apps already asked for (no battery). The motion sensor wakes us.
            return new LocationRequest.Builder(Priority.PRIORITY_PASSIVE, 600_000).setMinUpdateIntervalMillis(60_000).build();
        }
        if (still) {
            boolean saver = "saver".equals(p);
            if (night) {
                return new LocationRequest.Builder(Priority.PRIORITY_LOW_POWER, 1_200_000).setMinUpdateIntervalMillis(300_000).build();
            }
            return new LocationRequest.Builder(saver ? Priority.PRIORITY_LOW_POWER : Priority.PRIORITY_BALANCED_POWER_ACCURACY, saver ? 600_000 : 180_000)
                .setMinUpdateIntervalMillis(60_000)
                .build();
        }
        if (fast) {
            boolean precise = "precise".equals(p), saver = "saver".equals(p);
            return new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, precise ? 10_000 : saver ? 60_000 : 30_000)
                .setMinUpdateIntervalMillis(precise ? 5_000 : 15_000)
                .setMinUpdateDistanceMeters(precise ? 50f : saver ? 500f : 250f)
                .setMaxUpdateDelayMillis(precise ? 0 : saver ? 240_000 : 120_000)
                .build();
        }
        if ("precise".equals(p)) {
            return new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 10_000)
                .setMinUpdateIntervalMillis(5_000).setMinUpdateDistanceMeters(10f).build();
        }
        boolean saver = "saver".equals(p);
        return new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, saver ? 45_000 : 20_000)
            .setMinUpdateIntervalMillis(saver ? 20_000 : 10_000)
            .setMinUpdateDistanceMeters(saver ? 30f : 15f)
            .setMaxUpdateDelayMillis(saver ? 180_000 : 60_000)
            .build();
    }

    /** Re-ask for locations with the current settings (still / fast / night / battery mode). */
    void reRequest() {
        if (callback != null) {
            fused.removeLocationUpdates(callback);
            callback = null;
        }
        requestUpdates();
    }

    /** From the phone's motion sensor (ActivityReceiver): moving or standing still. */
    void onActivity(boolean moving) {
        if (moving && still) setStill(false);
        else if (!moving && !still && !"precise".equals(power())) setStill(true);
    }

    static boolean canRecognizeActivity(Context ctx) {
        return Build.VERSION.SDK_INT < 29 || ctx.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED;
    }

    private PendingIntent activityIntent() {
        int f = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
        return PendingIntent.getBroadcast(this, 11, new Intent(this, ActivityReceiver.class), f);
    }

    /** The motion sensor tells when we stop or start moving, so GPS goes off at once instead of after 5 minutes. */
    void startActivityUpdates() {
        if (!canRecognizeActivity(this)) return;
        List<ActivityTransition> t = new ArrayList<>();
        for (int type : new int[] { DetectedActivity.STILL, DetectedActivity.WALKING, DetectedActivity.RUNNING, DetectedActivity.ON_BICYCLE, DetectedActivity.IN_VEHICLE }) {
            t.add(new ActivityTransition.Builder().setActivityType(type).setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build());
        }
        t.add(new ActivityTransition.Builder().setActivityType(DetectedActivity.STILL).setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_EXIT).build());
        try {
            ActivityRecognition.getClient(this).requestActivityTransitionUpdates(new ActivityTransitionRequest(t), activityIntent());
        } catch (SecurityException ignored) {}
    }

    private void stopActivityUpdates() {
        try {
            ActivityRecognition.getClient(this).removeActivityTransitionUpdates(activityIntent());
        } catch (Exception ignored) {}
    }

    /** A short pop-up at the top when movement starts or stops (at most every 5 minutes, never at night). */
    private void moveAlert(boolean moving) {
        if (!prefs.getBoolean("moveAlerts", true) || isNight()) return;
        long now = System.currentTimeMillis();
        if (now - prefs.getLong("moveAlertAt", 0) < 5 * 60_000) return;
        prefs.edit().putLong("moveAlertAt", now).apply();
        String title = moving ? "התחלת לזוז" : "עצרת";
        String text = moving ? "המעקב רושם את המסלול" : "המעקב בהשהיה וחוסך סוללה – יתחדש כשתזוז";
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CH_MOVE) : new Notification.Builder(this);
        b.setSmallIcon(icon(this)).setContentTitle(title).setContentText(text).setColor(0xFFB8531A)
            .setAutoCancel(true).setOnlyAlertOnce(false).setContentIntent(openApp(this, 5));
        if (Build.VERSION.SDK_INT >= 26) b.setTimeoutAfter(10_000);
        else b.setPriority(Notification.PRIORITY_HIGH);
        try {
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTIF_MOVE, b.build());
        } catch (Exception ignored) {}
    }

    void setStill(boolean s) {
        if (still == s) return;
        still = s;
        fast = false;
        night = s && isNight();
        moveAlert(!s);
        if (callback != null) {
            fused.removeLocationUpdates(callback);
            callback = null;
        }
        requestUpdates();
        try {
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTIF_TRACK, buildTrackingNotification());
        } catch (Exception ignored) {}
        Listener l = listener;
        if (l != null) l.onState();
    }

    /** A new battery setting: rebuild the location request. */
    void applyPower() {
        if ("precise".equals(power()) && still) { setStill(false); return; }
        if (callback != null) {
            fused.removeLocationUpdates(callback);
            callback = null;
        }
        requestUpdates();
    }

    private void requestUpdates() {
        if (callback != null) return;
        LocationRequest req = request();
        callback = new LocationCallback() {
            @Override
            public void onLocationResult(LocationResult result) {
                for (Location l : result.getLocations()) onLocation(l);
            }
        };
        try {
            fused.requestLocationUpdates(req, callback, Looper.getMainLooper());
        } catch (SecurityException e) {
            postResume(this, "אין הרשאת מיקום, ולכן המעקב נעצר. פתח את האפליקציה כדי לאשר.");
            stop(this);
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        instance = null;
        still = false;
        fast = false;
        stopActivityUpdates();
        if (callback != null) fused.removeLocationUpdates(callback);
        callback = null;
        handler.removeCallbacks(tick);
        Listener l = listener;
        if (l != null) l.onState();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---------- fixes ----------

    static double km(double lng1, double lat1, double lng2, double lat2) {
        double r = Math.PI / 180, dLa = (lat2 - lat1) * r, dLo = (lng2 - lng1) * r;
        double x = Math.pow(Math.sin(dLa / 2), 2) + Math.cos(lat1 * r) * Math.cos(lat2 * r) * Math.pow(Math.sin(dLo / 2), 2);
        return 2 * 6371 * Math.asin(Math.sqrt(x));
    }

    static String day(long sec) {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(sec * 1000));
    }

    private void onLocation(Location loc) {
        // While still, a rough network fix only tells whether we've left: clearly outside the stay radius → GPS again.
        if (still) {
            if (prefs.contains("anchorT")) {
                double aLng = Double.longBitsToDouble(prefs.getLong("anchorLng", 0)), aLat = Double.longBitsToDouble(prefs.getLong("anchorLat", 0));
                double acc = loc.hasAccuracy() ? loc.getAccuracy() / 1000.0 : 0.2;
                if (km(aLng, aLat, loc.getLongitude(), loc.getLatitude()) > Math.max(0.25, acc * 2)) setStill(false);
            } else setStill(false);
            return;
        }
        // Highway speed (80+ km/h) → fewer points; back to normal under 50 km/h.
        if (loc.hasSpeed()) {
            float v = loc.getSpeed();
            if (!fast && v > 22f) { fast = true; reRequest(); }
            else if (fast && v < 14f) { fast = false; reRequest(); }
        }
        if (loc.hasAccuracy() && loc.getAccuracy() > MAX_ACCURACY_M) return;
        if (Build.VERSION.SDK_INT >= 31 ? loc.isMock() : loc.isFromMockProvider()) return;
        double lng = Math.round(loc.getLongitude() * 1e6) / 1e6, lat = Math.round(loc.getLatitude() * 1e6) / 1e6;
        long t = loc.getTime() / 1000;
        boolean has = prefs.contains("lastT");
        double pLng = Double.longBitsToDouble(prefs.getLong("lastLng", 0)), pLat = Double.longBitsToDouble(prefs.getLong("lastLat", 0));
        long pT = prefs.getLong("lastT", 0);
        double step = has ? km(pLng, pLat, lng, lat) : 0;
        if (has) {
            long dt = t - pT;
            if (dt <= 0 || step < MIN_STEP_KM) return;
            if (dt < 120 && step * 1000 / dt > 70) return; // >250 km/h within two minutes: a GPS jump
        }

        // Stay detection: the anchor is where the current stay began.
        SharedPreferences.Editor ed = prefs.edit();
        if (!prefs.contains("anchorT")) {
            putAnchor(ed, lng, lat, t);
        } else {
            double aLng = Double.longBitsToDouble(prefs.getLong("anchorLng", 0)), aLat = Double.longBitsToDouble(prefs.getLong("anchorLat", 0));
            if (km(aLng, aLat, lng, lat) > DWELL_KM) {
                ed.apply();
                checkDwell(t); // left a spot: maybe ask about it
                ed = prefs.edit();
                putAnchor(ed, lng, lat, t);
            }
        }

        // Today's distance, for the notification.
        String today = day(t);
        float kmToday = today.equals(prefs.getString("kmDay", "")) ? prefs.getFloat("kmToday", 0f) : 0f;
        if (has && t - pT <= 3 * 3600 && today.equals(day(pT))) kmToday += (float) step;
        ed.putString("kmDay", today).putFloat("kmToday", kmToday);
        ed.putLong("lastLng", Double.doubleToRawLongBits(lng)).putLong("lastLat", Double.doubleToRawLongBits(lat)).putLong("lastT", t);
        ed.apply();

        append(lng + "," + lat + "," + t + "\n");
        Listener l = listener;
        if (l != null) l.onPoint(lng, lat, t);

        long now = System.currentTimeMillis();
        if (now - lastNotifUpdate > 60_000) {
            lastNotifUpdate = now;
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            try {
                nm.notify(NOTIF_TRACK, buildTrackingNotification());
            } catch (Exception ignored) {}
        }
    }

    private static void putAnchor(SharedPreferences.Editor ed, double lng, double lat, long t) {
        ed.putLong("anchorLng", Double.doubleToRawLongBits(lng)).putLong("anchorLat", Double.doubleToRawLongBits(lat)).putLong("anchorT", t);
    }

    private void append(String line) {
        synchronized (TrackerService.class) {
            appendLocked(line);
        }
    }

    private void appendLocked(String line) {
        try (FileOutputStream out = new FileOutputStream(pendingFile(this), true)) {
            out.write(line.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {}
    }

    // ---------- "are you here?" ----------

    private void checkDwell(long nowSec) {
        if (!prefs.contains("anchorT")) return;
        long since = prefs.getLong("anchorT", 0);
        if (nowSec - since < prefs.getInt("dwellMin", 5) * 60L) return;
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(nowSec * 1000);
        int h = c.get(Calendar.HOUR_OF_DAY);
        if (h >= 23 || h < 6) return;
        double lng = Double.longBitsToDouble(prefs.getLong("anchorLng", 0)), lat = Double.longBitsToDouble(prefs.getLong("anchorLat", 0));
        String today = day(nowSec);
        try {
            // Already asked near here today?
            JSONArray asked = new JSONArray(prefs.getString("asked", "[]")), keep = new JSONArray();
            for (int i = 0; i < asked.length(); i++) {
                JSONArray a = asked.getJSONArray(i);
                if (!today.equals(day(a.getLong(2)))) continue;
                keep.put(a);
                if (km(a.getDouble(0), a.getDouble(1), lng, lat) < 0.3) return;
            }
            keep.put(new JSONArray().put(lng).put(lat).put(nowSec));
            prefs.edit().putString("asked", keep.toString()).apply();

            // Name it after the nearest planned place (≤300 m) or city (≤40 km); skip hotels and places already in today's journal.
            JSONArray places = new JSONArray(prefs.getString("places", "[]"));
            String title = "", place = "", planId = null;
            double bestPlan = 0.3, bestCity = 40;
            for (int i = 0; i < places.length(); i++) {
                JSONObject p = places.getJSONObject(i);
                double d = km(p.getDouble("lng"), p.getDouble("lat"), lng, lat);
                String kind = p.optString("kind");
                if ("stop".equals(kind)) {
                    if (today.equals(p.optString("date")) && d < 0.25) return;
                } else if ("plan".equals(kind)) {
                    if (d <= bestPlan) {
                        bestPlan = d;
                        title = p.optString("name");
                        planId = p.optString("id", null);
                        if (!p.optString("place").isEmpty()) place = p.optString("place");
                    }
                } else if ("city".equals(kind) && d < bestCity) {
                    bestCity = d;
                    if (planId == null) place = p.optString("name");
                }
            }
            final String cityName = place, planTitle = title, plan = planId;
            final long sinceF = since;
            // No planned place here: look up the nearest named spot (restaurant, sight, museum, hotel…) within 100 m.
            if (plan == null) {
                new Thread(() -> {
                    String poi = nearestPoi(lat, lng);
                    handler.post(() -> finishAsk(lng, lat, poi != null ? poi : cityName, cityName, null, sinceF));
                }).start();
            } else {
                finishAsk(lng, lat, planTitle, cityName, plan, sinceF);
            }
        } catch (Exception ignored) {}
    }

    private void finishAsk(double lng, double lat, String title, String place, String planId, long since) {
        try {
            Calendar s = Calendar.getInstance();
            s.setTimeInMillis(since * 1000);
            JSONObject ask = new JSONObject()
                .put("lng", lng).put("lat", lat).put("title", title).put("place", place)
                .put("date", day(since))
                .put("time", String.format(Locale.US, "%02d:%02d", s.get(Calendar.HOUR_OF_DAY), s.get(Calendar.MINUTE)))
                .put("at", System.currentTimeMillis() / 1000)
                .put("tripId", prefs.getString("tripId", ""));
            if (planId != null) ask.put("planId", planId);
            prefs.edit().putString("ask", ask.toString()).apply();

            Listener l = listener;
            if (l != null && MainActivity.visible) {
                l.onAsk(ask);
                return;
            }
            String head = title.isEmpty() ? "נראה שעצרת כאן" : "נראה שאתה " + at(title);
            notifyOpen(this, NOTIF_ASK, CH_MOMENTS, head, "להוסיף רגע ליומן? תמונה, כמה מילים – והמיקום כבר שמור.");
        } catch (Exception ignored) {}
    }

    /** The nearest named place within 100 m from OpenStreetMap (Overpass), or null. Runs off the main thread. */
    static String nearestPoi(double lat, double lng) {
        try {
            // The place you're inside of first (a mall, park, museum…), then named places within 100 m.
            String a = "(around:100," + lat + "," + lng + ")[\"name\"]";
            String am = "\"^(restaurant|cafe|bar|pub|fast_food|ice_cream|place_of_worship|theatre|cinema|museum|arts_centre|marketplace|university)$\"";
            String q = "[out:json][timeout:8];is_in(" + lat + "," + lng + ")->.a;(area.a[\"name\"][\"shop\"~\"^(mall|department_store|supermarket)$\"];area.a[\"name\"][\"tourism\"];area.a[\"name\"][\"historic\"];area.a[\"name\"][\"amenity\"~" + am
                + "];area.a[\"name\"][\"leisure\"~\"^(park|nature_reserve|garden|stadium|water_park)$\"];)->.enc;.enc out tags;(nwr" + a + "[\"tourism\"];nwr" + a + "[\"historic\"];nwr" + a
                + "[\"amenity\"~" + am + "];nwr" + a + "[\"leisure\"~\"^(park|nature_reserve|garden)$\"];nwr" + a + "[\"shop\"~\"^(mall|department_store)$\"];);out center 20;";
            HttpURLConnection c = (HttpURLConnection) new URL("https://overpass-api.de/api/interpreter").openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(9000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            try (OutputStream o = c.getOutputStream()) {
                o.write(("data=" + URLEncoder.encode(q, "UTF-8")).getBytes(StandardCharsets.UTF_8));
            }
            if (c.getResponseCode() != 200) return null;
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            }
            JSONArray el = new JSONObject(bo.toString("UTF-8")).optJSONArray("elements");
            if (el == null) return null;
            String best = null;
            double bestD = 1e9;
            for (int i = 0; i < el.length(); i++) {
                JSONObject e = el.getJSONObject(i), tags = e.optJSONObject("tags"), ctr = e.optJSONObject("center");
                if (tags == null) continue;
                if ("area".equals(e.optString("type"))) {                 // inside it: that's the answer
                    String n = tags.optString("name:he", tags.optString("name", ""));
                    if (!n.isEmpty()) return n;
                    continue;
                }
                double la = e.has("lat") ? e.getDouble("lat") : ctr != null ? ctr.getDouble("lat") : Double.NaN;
                double lo = e.has("lon") ? e.getDouble("lon") : ctr != null ? ctr.getDouble("lon") : Double.NaN;
                if (Double.isNaN(la)) continue;
                String name = tags.optString("name:he", tags.optString("name", ""));
                double d = km(lng, lat, lo, la);
                if (!name.isEmpty() && d < bestD) { bestD = d; best = name; }
            }
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    static String at(String name) {
        char c = name.charAt(0);
        return (c >= 0x0590 && c <= 0x05FF) ? "ב" + name : "ב-" + name;
    }

    // ---------- notifications ----------

    static void channels(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel t = new NotificationChannel(CH_TRACK, "מעקב מסלול", NotificationManager.IMPORTANCE_LOW);
        t.setDescription("מופיעה כל זמן שהמסלול נרשם");
        t.setShowBadge(false);
        nm.createNotificationChannel(t);
        NotificationChannel mv = new NotificationChannel(CH_MOVE, "התחלה ועצירה", NotificationManager.IMPORTANCE_HIGH);
        mv.setDescription("התראה קופצת כשמתחילים לזוז וכשעוצרים");
        mv.setShowBadge(false);
        nm.createNotificationChannel(mv);
        NotificationChannel m = new NotificationChannel(CH_MOMENTS, "רגעים בדרך", NotificationManager.IMPORTANCE_HIGH);
        m.setDescription("שאלה כשנראה שעצרת במקום: להוסיף רגע ליומן?");
        nm.createNotificationChannel(m);
    }

    static int icon(Context ctx) {
        int id = ctx.getResources().getIdentifier("ic_tracking", "drawable", ctx.getPackageName());
        return id != 0 ? id : ctx.getApplicationInfo().icon;
    }

    static PendingIntent openApp(Context ctx, int code) {
        Intent open = ctx.getPackageManager().getLaunchIntentForPackage(ctx.getPackageName());
        if (open == null) open = new Intent();
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(ctx, code, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification buildTrackingNotification() {
        float kmToday = day(System.currentTimeMillis() / 1000).equals(prefs.getString("kmDay", "")) ? prefs.getFloat("kmToday", 0f) : 0f;
        String text = still
            ? String.format(Locale.US, night ? "היום: %.1f ק״מ · מצב לילה – חוסך סוללה" : "היום: %.1f ק״מ · עומדים במקום – GPS כבוי", kmToday)
            : String.format(Locale.US, "היום: %.1f ק״מ · ממשיך גם כשהמסך כבוי", kmToday);
        PendingIntent stop = PendingIntent.getService(this, 3, new Intent(this, TrackerService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CH_TRACK) : new Notification.Builder(this);
        b.setSmallIcon(icon(this))
            .setContentTitle("יומן מסעות רושם את המסלול")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setColor(0xFFE0453A)
            .setContentIntent(openApp(this, 1))
            .addAction(new Notification.Action.Builder(null, "עצור מעקב", stop).build());
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return b.build();
    }

    static void notifyOpen(Context ctx, int id, String channel, String title, String text) {
        channels(ctx);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(ctx, channel) : new Notification.Builder(ctx);
        b.setSmallIcon(icon(ctx))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setColor(0xFFE0453A)
            .setAutoCancel(true)
            .setContentIntent(openApp(ctx, id));
        if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_HIGH);
        try {
            ((NotificationManager) ctx.getSystemService(NOTIFICATION_SERVICE)).notify(id, b.build());
        } catch (Exception ignored) {}
    }

    static void postResume(Context ctx, String text) {
        notifyOpen(ctx, NOTIF_RESUME, CH_MOMENTS, "יומן מסעות", text);
    }
}
