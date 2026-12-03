package io.github.ohadavraham85.traveljournal;

import android.content.Intent;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A place shared to the app from Google Maps ("Share" → Travel Journal).
 * take(): the shared text waiting for the journal (then cleared).
 * resolve(): follows a short maps.app.goo.gl link to where it leads, and finds the place's coordinates.
 */
@CapacitorPlugin(name = "SharedIn")
public class SharePlugin extends Plugin {
    static volatile String pending;

    static void fromIntent(Intent i) {
        if (i == null || !Intent.ACTION_SEND.equals(i.getAction())) return;
        // Some apps put the text as a CharSequence (getStringExtra would give null), some only in the clip.
        CharSequence ct = i.getCharSequenceExtra(Intent.EXTRA_TEXT), cs = i.getCharSequenceExtra(Intent.EXTRA_SUBJECT);
        if (ct == null && i.getClipData() != null && i.getClipData().getItemCount() > 0) ct = i.getClipData().getItemAt(0).getText();
        if (ct == null) return;
        String t = ct.toString(), s = cs == null ? null : cs.toString();
        pending = (s != null && !t.contains(s) ? s + "\n" : "") + t;
    }

    @PluginMethod
    public void take(PluginCall call) {
        JSObject r = new JSObject();
        String p = pending;
        pending = null;
        r.put("text", p);
        call.resolve(r);
    }

    private static final Pattern[] COORDS = {
        Pattern.compile("!3d(-?\\d+\\.\\d+)!4d(-?\\d+\\.\\d+)"),
        Pattern.compile("@(-?\\d+\\.\\d+),(-?\\d+\\.\\d+)"),
        Pattern.compile("[?&](?:q|query|ll|center)=(-?\\d+\\.\\d+)(?:,|%2C)\\s*(-?\\d+\\.\\d+)"),
        Pattern.compile("center=(-?\\d+\\.\\d+)%2C(-?\\d+\\.\\d+)"),
    };

    static double[] coords(String s) {
        if (s == null) return null;
        for (Pattern p : COORDS) {
            Matcher m = p.matcher(s);
            if (m.find()) return new double[] { Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2)) };
        }
        return null;
    }

    private static HttpURLConnection open(String u) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(7000);
        c.setReadTimeout(7000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124 Mobile Safari/537.36");
        c.setRequestProperty("Cookie", "SOCS=CAI; CONSENT=YES+");
        c.setRequestProperty("Accept-Language", "he,en");
        return c;
    }

    @PluginMethod
    public void resolve(PluginCall call) {
        String start = call.getString("url");
        if (start == null) { call.reject("no url"); return; }
        new Thread(() -> {
            JSArray urls = new JSArray();
            JSObject r = new JSObject();
            String u = start;
            double[] ll = null;
            try {
                for (int i = 0; i < 6 && u != null; i++) {
                    urls.put(u);
                    if ((ll = coords(u)) != null) break;
                    if (u.contains("consent.google")) {
                        Matcher m = Pattern.compile("[?&]continue=([^&]+)").matcher(u);
                        if (m.find()) { u = URLDecoder.decode(m.group(1), "UTF-8"); continue; }
                    }
                    HttpURLConnection c = open(u);
                    int code = c.getResponseCode();
                    String loc = c.getHeaderField("Location");
                    if (code >= 300 && code < 400 && loc != null) {
                        u = new URL(new URL(u), loc).toString();
                        c.disconnect();
                        continue;
                    }
                    // The page itself: Google puts the map's center in it.
                    StringBuilder b = new StringBuilder();
                    try (BufferedReader in = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"))) {
                        String line;
                        while ((line = in.readLine()) != null && b.length() < 600_000) b.append(line).append('\n');
                    }
                    c.disconnect();
                    ll = coords(b.toString());
                    Matcher t = Pattern.compile("<meta content=\"([^\"]{2,200})\" itemprop=\"name\"").matcher(b);
                    if (t.find()) r.put("title", t.group(1));
                    break;
                }
            } catch (Exception e) {
                r.put("error", String.valueOf(e.getMessage()));
            }
            r.put("urls", urls);
            if (ll != null) { r.put("lat", ll[0]); r.put("lng", ll[1]); }
            call.resolve(r);
        }).start();
    }
}
