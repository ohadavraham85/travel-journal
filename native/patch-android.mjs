// Adjusts the generated android/ project (it is created fresh by `cap add android` on every build).
import { readFile, writeFile } from "node:fs/promises";

const build = Number(process.argv[2] || 1);
const preview = process.argv[3] === "preview";

const gradle = "android/app/build.gradle";
let g = await readFile(gradle, "utf8");
// Every build gets a higher version number, so Android installs it as an update.
// Fused location for TrackerService.
if (!g.includes("play-services-location")) g = g.replace(/dependencies\s*\{/, 'dependencies {\n    implementation "com.google.android.gms:play-services-location:21.3.0"');
g = g.replace(/versionCode \d+/, `versionCode ${build}`).replace(/versionName "[^"]*"/, `versionName "1.${build}"`);
// The test app installs beside the real one: its own package id and name, its own data.
if (preview && !g.includes("applicationIdSuffix")) g = g.replace(/defaultConfig\s*\{/, 'defaultConfig {\n        applicationIdSuffix ".preview"');
await writeFile(gradle, g);
if (preview) {
  const sp = "android/app/src/main/res/values/strings.xml";
  let st = await readFile(sp, "utf8");
  st = st.replace(/(<string name="app_name">)[^<]*(<\/string>)/, "$1יומן מסעות · בדיקה$2").replace(/(<string name="title_activity_main">)[^<]*(<\/string>)/, "$1יומן מסעות · בדיקה$2");
  await writeFile(sp, st);
}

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
  '<uses-feature android:name="android.hardware.location.gps" android:required="false" />',
  // Gallery: find the trip's photos and their GPS position.
  '<uses-permission android:name="android.permission.READ_MEDIA_IMAGES" />',
  '<uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="32" />',
  '<uses-permission android:name="android.permission.ACCESS_MEDIA_LOCATION" />',
].filter(p => !m.includes(p.split('"')[1] + '"'));
m = m.replace("</manifest>", perms.map(p => "    " + p).join("\n") + "\n</manifest>");
const components = `
        <service android:name=".TrackerService" android:exported="false" android:foregroundServiceType="location" />
        <receiver android:name=".BootReceiver" android:exported="true">
            <intent-filter><action android:name="android.intent.action.BOOT_COMPLETED" /></intent-filter>
        </receiver>
`;
if (!m.includes(".TrackerService")) m = m.replace("</application>", components + "    </application>");
await writeFile(manifest, m);
console.log("patched", gradle, manifest);
