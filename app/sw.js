// Guarda la app para abrirla rápido y sin conexión. Las listas se piden siempre
// a la red; si no hay conexión se usa la última copia guardada.
// Cambiar VERSION (y el ?v= de index.html) en cada cambio de la app.
const VERSION = "v16";
const APP = ["./", "index.html", "styles.css", "app.js", "marcador.js", "manifest.webmanifest", "icon.svg", "icon-192.png", "icon-512.png"];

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
  if (url.hostname.endsWith("espn.com")) return; // marcadores en directo: siempre a la red, sin guardar
  const clave = url.origin + url.pathname; // sin ?t= ni ?v=
  // Red primero, saltándose la caché HTTP del navegador (GitHub Pages guarda 10 min),
  // para que una versión nueva se vea a la primera. Copia guardada si no hay red.
  const peticion = url.origin === location.origin ? fetch(req.url, { cache: "no-cache" }) : fetch(req);
  e.respondWith(peticion.then((r) => {
    if (r.ok) { const copia = r.clone(); caches.open(VERSION).then((c) => c.put(clave, copia)); }
    return r;
  }).catch(() => caches.match(clave).then((r) => r || caches.match(req))));
});
