// Builds native/www from the web app at the repo root, for the Android build.
// The libraries the page loads from CDNs are copied from node_modules (same versions)
// into www/vendor and the page is pointed at them, so the installed app opens with no connection at all (there is no
// service worker inside the Android app to cache them).
import { cp, mkdir, readFile, rm, writeFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const root = join(here, "..");
const www = join(here, "www");

const COPY = ["index.html", "manifest.json", "icon.svg", "icon-192.png", "icon-512.png", "geo"];
// [CDN url used by index.html, file in node_modules]
const LIBS = [
  ["https://cdnjs.cloudflare.com/ajax/libs/d3/7.9.0/d3.min.js", "d3/dist/d3.min.js"],
  ["https://cdnjs.cloudflare.com/ajax/libs/topojson/3.0.2/topojson.min.js", "topojson/dist/topojson.min.js"],
  ["https://cdn.jsdelivr.net/npm/exifr@7.1.3/dist/lite.umd.js", "exifr/dist/lite.umd.js"],
  ["https://cdnjs.cloudflare.com/ajax/libs/jszip/3.10.1/jszip.min.js", "jszip/dist/jszip.min.js"],
  ["https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.9.4/leaflet.min.js", "leaflet/dist/leaflet.js"],
  ["https://cdn.jsdelivr.net/npm/html2canvas@1.4.1/dist/html2canvas.min.js", "html2canvas/dist/html2canvas.min.js"],
  ["https://cdn.jsdelivr.net/npm/jspdf@2.5.2/dist/jspdf.umd.min.js", "jspdf/dist/jspdf.umd.min.js"],
  ["https://cdn.jsdelivr.net/npm/maplibre-gl@5.24.1/dist/maplibre-gl.js", "maplibre-gl/dist/maplibre-gl.js"],
  ["https://cdn.jsdelivr.net/npm/maplibre-gl@5.24.1/dist/maplibre-gl.css", "maplibre-gl/dist/maplibre-gl.css"],
  ["https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.9.4/leaflet.min.css", "leaflet/dist/leaflet.css"],
  ["https://cdnjs.cloudflare.com/ajax/libs/pdf.js/3.11.174/pdf.min.js", "pdfjs-dist/build/pdf.min.js"],
  ["https://cdnjs.cloudflare.com/ajax/libs/pdf.js/3.11.174/pdf.worker.min.js", "pdfjs-dist/build/pdf.worker.min.js"],
];

await rm(www, { recursive: true, force: true });
await mkdir(join(www, "vendor"), { recursive: true });
for (const f of COPY) await cp(join(root, f), join(www, f), { recursive: true });

let html = await readFile(join(www, "index.html"), "utf8");
for (const [url, mod] of LIBS) {
  const name = mod.split("/").pop();
  await cp(join(here, "node_modules", mod), join(www, "vendor", name));
  if (!html.includes(url)) throw new Error(`index.html no longer references ${url}`);
  html = html.split(url).join(`vendor/${name}`);
}
// The build number lets the app tell whether a newer web bundle exists (live updates).
const build = Number(process.argv[2] || 0);
const channel = process.argv[3] === "preview" ? "preview" : "latest";
html = html.replace("<script ", `<script>window.WEB_BUILD=${build};window.CHANNEL="${channel}";</script>\n<script `);
await writeFile(join(www, "index.html"), html);
console.log("www ready:", COPY.join(", "), "+ vendor/");
