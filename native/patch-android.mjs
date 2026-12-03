// Adjusts the generated android/ project (it is created fresh by `cap add android` on every build).
import { readFile, writeFile } from "node:fs/promises";

const build = Number(process.argv[2] || 1);

const gradle = "android/app/build.gradle";
let g = await readFile(gradle, "utf8");
// Every build gets a higher version number, so Android installs it as an update.
// Fused location for TrackerService.
if (!g.includes("play-services-location")) g = g.replace(/dependencies\s*\{/, 'dependencies {\n    implementation "com.google.android.gms:play-services-location:21.3.0"');
// Google sign-in (GoogleAuthPlugin) for the trip's Drive folder.
if (!g.includes("play-services-auth")) g = g.replace(/dependencies\s*\{/, 'dependencies {\n    implementation "com.google.android.gms:play-services-auth:21.3.0"');
g = g.replace(/versionCode \d+/, `versionCode ${build}`).replace(/versionName "[^"]*"/, `versionName "1.${build}"`);
await writeFile(gradle, g);

const manifest = "android/app/src/main/AndroidManifest.xml";
let m = await readFile(manifest, "utf8");
const perms = [
  // Route tracking (TrackerService): GPS in a foreground service, its notification, resume after reboot.
  '<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" />',
  '<uses-permission android:name="android.permission.ACCESS_COARSE_LOCATION" />',
  '<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />',
  '<uses-permission android:name="android.permission.FOREGROUND_SERVICE_LOCATION" />',
  '<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />',
  '<uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />',
  '<uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />',
  // Motion sensor (ActivityReceiver): GPS off the moment we stand still.
  '<uses-permission android:name="android.permission.ACTIVITY_RECOGNITION" />',
  '<uses-permission android:name="com.google.android.gms.permission.ACTIVITY_RECOGNITION" />',
  '<uses-feature android:name="android.hardware.location.gps" android:required="false" />',
  // Gallery: find the trip's photos and their GPS position.
  '<uses-permission android:name="android.permission.READ_MEDIA_IMAGES" />',
  '<uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="32" />',
  '<uses-permission android:name="android.permission.ACCESS_MEDIA_LOCATION" />',
].filter(p => !m.includes(p.split('"')[1] + '"'));
m = m.replace("</manifest>", perms.map(p => "    " + p).join("\n") + "\n</manifest>");
const components = `
        <service android:name=".TrackerService" android:exported="false" android:foregroundServiceType="location" />
        <receiver android:name=".ActivityReceiver" android:exported="false" />
        <receiver android:name=".BootReceiver" android:exported="true">
            <intent-filter><action android:name="android.intent.action.BOOT_COMPLETED" /></intent-filter>
        </receiver>
`;
if (!m.includes(".TrackerService")) m = m.replace("</application>", components + "    </application>");
// "Share" from Google Maps (or any app) → the journal adds the place to the plan.
if (!m.includes("android.intent.action.SEND")) {
  const i = m.indexOf("android.intent.action.MAIN"), e = m.indexOf("</intent-filter>", i) + "</intent-filter>".length;
  m = m.slice(0, e) + `
            <intent-filter>
                <action android:name="android.intent.action.SEND" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="text/plain" />
            </intent-filter>` + m.slice(e);
}
await writeFile(manifest, m);
console.log("patched", gradle, manifest);
