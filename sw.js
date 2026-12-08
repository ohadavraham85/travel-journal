// Service worker: precaches the app shell, geo data and libraries so the app opens with no connection.
const VERSION = "tj-v5";
const RUNTIME = "tj-runtime-v1";
const SHELL = ["./", "./index.html", "./manifest.json", "./icon.svg", "./icon-192.png", "./icon-512.png",
  "./geo/countries-50m.json", "./geo/num2a2.json", "./geo/places.json"];
const LIBS = [
  "https://cdnjs.cloudflare.com/ajax/libs/d3/7.9.0/d3.min.js",
  "https://cdnjs.cloudflare.com/ajax/libs/topojson/3.0.2/topojson.min.js",
  "https://cdn.jsdelivr.net/npm/exifr@7.1.3/dist/lite.umd.js",
  "https://cdnjs.cloudflare.com/ajax/libs/jszip/3.10.1/jszip.min.js",
  "https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.9.4/leaflet.min.js",
  "https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.9.4/leaflet.min.css",
  "https://cdn.jsdelivr.net/npm/maplibre-gl@5.24.1/dist/maplibre-gl.js",
  "https://cdn.jsdelivr.net/npm/maplibre-gl@5.24.1/dist/maplibre-gl.css",
];
const RUNTIME_HOSTS = ["cdnjs.cloudflare.com", "cdn.jsdelivr.net", "unpkg.com", "fonts.googleapis.com", "fonts.gstatic.com", "basemaps.cartocdn.com", "server.arcgisonline.com"];

self.addEventListener("install", e => {
  e.waitUntil((async () => {
    await (await caches.open(VERSION)).addAll(SHELL);
    // Libraries are best-effort: a CDN hiccup shouldn't block installing the app.
    const rt = await caches.open(RUNTIME);
    await Promise.all(LIBS.map(u => rt.add(u).catch(() => {})));
    await self.skipWaiting();
  })());
});

self.addEventListener("activate", e => {
  e.waitUntil(caches.keys().then(keys => Promise.all(keys.filter(k => k !== VERSION && k !== RUNTIME).map(k => caches.delete(k)))).then(() => self.clients.claim()));
});

self.addEventListener("fetch", e => {
  const req = e.request;
  if (req.method !== "GET") return;
  const url = new URL(req.url);

  // A trip photo that is in Drive but not yet on this computer: fetch it now (it's on screen) and keep it.
  const m = url.origin === location.origin && url.pathname.match(/\/media\/([^/]+)$/);
  if (m) { e.respondWith(media(decodeURIComponent(m[1]))); return; }

  // App shell: network first (so updates arrive), cache fallback when offline.
  if (url.origin === location.origin) {
    e.respondWith(fetch(req).then(res => {
      if (res.ok) { const copy = res.clone(); caches.open(VERSION).then(c => c.put(req, copy)); }
      return res;
    }).catch(() => caches.match(req, { ignoreSearch: true }).then(r => r || caches.match("./index.html"))));
    return;
  }

  // Libraries, fonts, tiles: cache first, refresh in background.
  if (RUNTIME_HOSTS.some(h => url.hostname === h || url.hostname.endsWith("." + h))) {
    e.respondWith(caches.open(RUNTIME).then(async c => {
      const hit = await c.match(req);
      const net = fetch(req).then(res => { if (res.ok || res.type === "opaque") c.put(req, res.clone()); return res; }).catch(() => hit);
      return hit || net;
    }));
  }
  // Everything else (Google APIs, Drive) goes straight to the network.
});

// The journal's own database (the same one the page uses): photos in "blobs", the Drive file of each photo and the
// Google sign-in in "meta".
function idb() { return new Promise((res, rej) => { const r = indexedDB.open("travel-journal"); r.onsuccess = () => res(r.result); r.onerror = () => rej(r.error); }); }
function idbGet(db, store, key) { return new Promise((res, rej) => { const q = db.transaction(store).objectStore(store).get(key); q.onsuccess = () => res(q.result); q.onerror = () => rej(q.error); }); }
function idbPut(db, store, val) { return new Promise((res, rej) => { const tx = db.transaction(store, "readwrite"); tx.objectStore(store).put(val); tx.oncomplete = res; tx.onerror = () => rej(tx.error); }); }
async function media(id) {
  try {
    const db = await idb(), hit = await idbGet(db, "blobs", id);
    if (hit?.blob) return new Response(hit.blob, { headers: { "Content-Type": hit.type || hit.blob.type || "image/jpeg" } });
    const map = (await idbGet(db, "meta", "drvmap"))?.v || {}, tok = (await idbGet(db, "meta", "gtok"))?.v, fid = map[id];
    if (!fid || !tok?.t || tok.exp < Date.now()) return new Response("", { status: 404 });
    const r = await fetch(`https://www.googleapis.com/drive/v3/files/${encodeURIComponent(fid)}?alt=media`, { headers: { Authorization: "Bearer " + tok.t } });
    if (!r.ok) return new Response("", { status: r.status });
    const blob = await r.blob();
    await idbPut(db, "blobs", { id, blob, type: blob.type }).catch(() => {});
    return new Response(blob, { headers: { "Content-Type": blob.type || "image/jpeg" } });
  } catch (e) { return new Response("", { status: 504 }); }
}
