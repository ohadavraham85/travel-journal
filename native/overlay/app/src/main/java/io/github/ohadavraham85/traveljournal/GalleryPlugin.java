package io.github.ohadavraham85.traveljournal;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Base64;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.regex.Pattern;

/**
 * Reads the phone's camera photos so the journal can attach them to stops on its own.
 * list(): photos taken in a time window, with GPS from EXIF when the photo has it.
 * read(): one photo, scaled down and rotated upright, as base64 JPEG.
 */
@CapacitorPlugin(
    name = "Gallery",
    permissions = {
        @Permission(alias = "photos", strings = { Manifest.permission.READ_MEDIA_IMAGES }),
        @Permission(alias = "photosLegacy", strings = { Manifest.permission.READ_EXTERNAL_STORAGE }),
        @Permission(alias = "mediaLocation", strings = { Manifest.permission.ACCESS_MEDIA_LOCATION })
    }
)
public class GalleryPlugin extends Plugin {

    // Folders that aren't the user's own camera photos.
    private static final Pattern SKIP = Pattern.compile("(?i).*(screenshot|whatsapp|telegram|download|facebook|instagram|messenger|snapchat|tiktok).*");

    private String readAlias() {
        return Build.VERSION.SDK_INT >= 33 ? "photos" : "photosLegacy";
    }

    private boolean canRead() {
        return getPermissionState(readAlias()) == PermissionState.GRANTED;
    }

    private boolean canLocate() {
        return Build.VERSION.SDK_INT < 29 || getPermissionState("mediaLocation") == PermissionState.GRANTED;
    }

    private JSObject state() {
        JSObject r = new JSObject();
        r.put("granted", canRead());
        r.put("location", canLocate());
        return r;
    }

    @PluginMethod
    public void status(PluginCall call) {
        call.resolve(state());
    }

    @PluginMethod
    public void ensure(PluginCall call) {
        if (canRead() && canLocate()) {
            call.resolve(state());
            return;
        }
        String[] aliases = Build.VERSION.SDK_INT >= 29
            ? new String[] { readAlias(), "mediaLocation" }
            : new String[] { readAlias() };
        requestPermissionForAliases(aliases, call, "permissionCallback");
    }

    @PermissionCallback
    private void permissionCallback(PluginCall call) {
        call.resolve(state());
    }

    @PluginMethod
    public void list(PluginCall call) {
        if (!canRead()) {
            call.reject("No permission to read photos", "NOT_AUTHORIZED");
            return;
        }
        long since = call.getLong("since", 0L);
        long until = call.getLong("until", Long.MAX_VALUE);
        int limit = call.getInt("limit", 400);
        boolean locate = canLocate();

        Uri coll = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        String[] proj = {
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME
        };
        // DATE_ADDED is in seconds; allow a day of slack (photos copied in later), then filter on DATE_TAKEN.
        String sel = MediaStore.Images.Media.DATE_ADDED + " >= ?";
        String[] args = { String.valueOf(Math.max(0, since / 1000 - 86400)) };
        ContentResolver cr = getContext().getContentResolver();
        JSArray out = new JSArray();

        try (Cursor c = cr.query(coll, proj, sel, args, MediaStore.Images.Media.DATE_ADDED + " ASC")) {
            if (c == null) {
                call.reject("Gallery unavailable");
                return;
            }
            int iId = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID);
            int iTaken = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN);
            int iAdded = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED);
            int iName = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME);
            int iBucket = c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME);
            while (c.moveToNext() && out.length() < limit) {
                String bucket = c.getString(iBucket);
                if (bucket != null && SKIP.matcher(bucket).matches()) continue;
                long id = c.getLong(iId);
                // DATE_TAKEN is the capture time; without it, only DATE_ADDED (when the file reached the phone —
                // e.g. a photo someone sent, or one downloaded from the cloud), which must not count as "taken".
                boolean hasTaken = !c.isNull(iTaken) && c.getLong(iTaken) > 0;
                long taken = hasTaken ? c.getLong(iTaken) : c.getLong(iAdded) * 1000L;

                JSObject p = new JSObject();
                p.put("id", String.valueOf(id));
                p.put("taken", taken);
                p.put("hasTaken", hasTaken);
                p.put("name", c.getString(iName));
                Uri uri = ContentUris.withAppendedId(coll, id);
                if (locate && Build.VERSION.SDK_INT >= 29) uri = MediaStore.setRequireOriginal(uri);
                try (InputStream in = cr.openInputStream(uri)) {
                    if (in != null) {
                        ExifInterface ex = new ExifInterface(in);
                        // The camera's own capture time (local, "yyyy:MM:dd HH:mm:ss"): the most reliable date.
                        String dto = ex.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
                        if (dto != null) p.put("exif", dto);
                        float[] ll = new float[2];
                        if (locate && ex.getLatLong(ll) && !(ll[0] == 0f && ll[1] == 0f)) {
                            p.put("lat", (double) ll[0]);
                            p.put("lng", (double) ll[1]);
                        }
                    }
                } catch (Exception ignored) {
                    // No metadata for this one; the journal can still place it from the GPS track.
                }
                // The window is checked in the journal against the real capture time; keep anything added since.
                if (taken > until && !p.has("exif")) continue;
                out.put(p);
            }
        } catch (Exception e) {
            call.reject("Reading the gallery failed: " + e.getMessage());
            return;
        }
        JSObject r = new JSObject();
        r.put("photos", out);
        call.resolve(r);
    }

    @PluginMethod
    public void read(PluginCall call) {
        String sid = call.getString("id");
        int max = call.getInt("max", 2000);
        if (sid == null) {
            call.reject("id required");
            return;
        }
        Uri uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, Long.parseLong(sid));
        ContentResolver cr = getContext().getContentResolver();
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = cr.openInputStream(uri)) {
                BitmapFactory.decodeStream(in, null, bounds);
            }
            int sample = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= max) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap bmp;
            try (InputStream in = cr.openInputStream(uri)) {
                bmp = BitmapFactory.decodeStream(in, null, opts);
            }
            if (bmp == null) {
                call.reject("Could not decode photo");
                return;
            }
            int rot = 0;
            try (InputStream in = cr.openInputStream(uri)) {
                if (in != null) {
                    int o = new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                    rot = o == ExifInterface.ORIENTATION_ROTATE_90 ? 90 : o == ExifInterface.ORIENTATION_ROTATE_180 ? 180 : o == ExifInterface.ORIENTATION_ROTATE_270 ? 270 : 0;
                }
            } catch (Exception ignored) {}
            float k = Math.min(1f, (float) max / Math.max(bmp.getWidth(), bmp.getHeight()));
            Matrix m = new Matrix();
            if (k < 1f) m.postScale(k, k);
            if (rot != 0) m.postRotate(rot);
            if (!m.isIdentity()) {
                Bitmap scaled = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                if (scaled != bmp) bmp.recycle();
                bmp = scaled;
            }
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 86, bo);
            bmp.recycle();
            JSObject r = new JSObject();
            r.put("data", Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP));
            r.put("type", "image/jpeg");
            call.resolve(r);
        } catch (Exception e) {
            call.reject("Reading the photo failed: " + e.getMessage());
        }
    }
}
