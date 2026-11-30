// Adjusts the generated android/ project (it is created fresh by `cap add android` on every build).
import { readFile, writeFile } from "node:fs/promises";

const build = Number(process.argv[2] || 1);

const gradle = "android/app/build.gradle";
let g = await readFile(gradle, "utf8");
// Every build gets a higher version number, so Android installs it as an update.
g = g.replace(/versionCode \d+/, `versionCode ${build}`).replace(/versionName "[^"]*"/, `versionName "1.${build}"`);
await writeFile(gradle, g);

const manifest = "android/app/src/main/AndroidManifest.xml";
let m = await readFile(manifest, "utf8");
const perms = [
  // Gallery: find the trip's photos and their GPS position.
  '<uses-permission android:name="android.permission.READ_MEDIA_IMAGES" />',
  '<uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="32" />',
  '<uses-permission android:name="android.permission.ACCESS_MEDIA_LOCATION" />',
].filter(p => !m.includes(p.split('"')[1]));
m = m.replace("</manifest>", perms.map(p => "    " + p).join("\n") + "\n</manifest>");
await writeFile(manifest, m);
console.log("patched", gradle, manifest);
