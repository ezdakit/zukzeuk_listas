// Guarda la app para abrirla rápido y sin conexión. Las listas se piden siempre
// a la red; si no hay conexión se usa la última copia guardada.
const VERSION = "v2";
const APP = ["./", "index.html", "styles.css", "app.js", "manifest.webmanifest", "icon.svg", "icon-192.png", "icon-512.png"];

self.addEventListener("install", (e) => {
  e.waitUntil(caches.open(VERSION).then((c) => c.addAll(APP)).then(() => self.skipWaiting()));
});
self.addEventListener("activate", (e) => {
  e.waitUntil(caches.keys()
    .then((ks) => Promise.all(ks.filter((k) => k !== VERSION).map((k) => caches.delete(k))))
    .then(() => self.clients.claim()));
});
self.addEventListener("fetch", (e) => {
  const req = e.request;
  if (req.method !== "GET") return;
  const url = new URL(req.url);
  const clave = url.origin + url.pathname; // sin el ?t= anti-caché
  // Red primero (app y listas), copia guardada si falla.
  e.respondWith(fetch(req).then((r) => {
    if (r.ok) { const copia = r.clone(); caches.open(VERSION).then((c) => c.put(clave, copia)); }
    return r;
  }).catch(() => caches.match(clave).then((r) => r || caches.match(req))));
});
