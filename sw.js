// Офлайн-режим. Свои файлы: сначала сеть, без сети — кэш.
// Куски карты (OpenStreetMap) и библиотека карты: сначала кэш — меньше трафика и батареи, знакомые места видны без связи.
const CACHE = 'dash-1796968000';   // меняется с каждой версией приложения
const TILES = 'tiles-v1';
const MAX_TILES = 1500;
const FILES = ['./', './index.html', './intro2.mp4', './intro2.jpg', './moto.mp4', './bike_rear.webp', './bike_side.webp', './start_bg.webp', './manifest.webmanifest', './apple-touch-icon.png', './icon-192.png', './icon-512.png',
  './fonts/oswald-latin-wght-normal.woff2', './fonts/oswald-latin-ext-wght-normal.woff2', './fonts/oswald-cyrillic-wght-normal.woff2',
  './fonts/inter-latin-wght-normal.woff2', './fonts/inter-latin-ext-wght-normal.woff2', './fonts/inter-cyrillic-wght-normal.woff2', './fonts/plus-jakarta-sans-latin-wght-normal.woff2', './fonts/plus-jakarta-sans-latin-ext-wght-normal.woff2',
  './lib/maplibre-gl.js', './lib/maplibre-gl.css', './lib/pmtiles.js', './lib/basemaps.js',
  './assets/sprites/v4/dark.json', './assets/sprites/v4/dark.png', './assets/sprites/v4/dark@2x.json', './assets/sprites/v4/dark@2x.png',
  './assets/sprites/v4/light.json', './assets/sprites/v4/light.png', './assets/sprites/v4/light@2x.json', './assets/sprites/v4/light@2x.png',
  ...['Noto Sans Regular','Noto Sans Medium','Noto Sans Italic'].flatMap(f => ['0-255','256-511','768-1023','8192-8447'].map(r => `./assets/fonts/${encodeURIComponent(f)}/${r}.pbf`))];
self.addEventListener('install', e => { e.waitUntil(caches.open(CACHE).then(c => c.addAll(FILES.map(f => new Request(f, { cache:'reload' }))))); self.skipWaiting(); });
self.addEventListener('activate', e => {
  e.waitUntil(caches.keys().then(ks => Promise.all(ks.filter(k => k.startsWith('dash-') && k !== CACHE).map(k => caches.delete(k)))).then(() => self.clients.claim()));
});
let putCount = 0;
async function trimTiles() {
  const c = await caches.open(TILES); const keys = await c.keys();
  if (keys.length > MAX_TILES) for (const k of keys.slice(0, keys.length - MAX_TILES)) await c.delete(k);
}
self.addEventListener('fetch', e => {
  const u = new URL(e.request.url);
  if (e.request.method !== 'GET') return;
  const isTile = u.hostname === 'tile.openstreetmap.org';
  const isLib = u.hostname === 'unpkg.com' && u.pathname.includes('/leaflet@');
  if (isTile || isLib) {
    e.respondWith(caches.open(TILES).then(async c => {
      const hit = (await caches.match(e.request.url)) || (await c.match(e.request));
      if (hit) return hit;
      const r = await fetch(e.request);
      if (r && (r.ok || r.type === 'opaque')) { c.put(e.request, r.clone()); if (++putCount % 50 === 0) trimTiles(); }
      return r;
    }));
    return;
  }
  if (u.origin === location.origin && /\/(intro2|moto)\.mp4$/.test(u.pathname)) { e.respondWith(introVideo(e.request, './' + u.pathname.split('/').pop())); return; }
  if (u.origin !== location.origin) return;           // погода, поиск, маршруты — всегда из сети
  e.respondWith(
    // no-cache: браузер всегда спрашивает сервер, есть ли новая версия, а не берёт старую копию из своего кэша
    fetch(new Request(e.request.url, { cache:'no-cache', credentials:'same-origin' })).then(r => { if (!r.ok) return r; const copy = r.clone(); caches.open(CACHE).then(c => c.put(e.request, copy)); return r; })
      .catch(() => caches.match(e.request).then(r => r || caches.match('./index.html')))
  );
});

// Заставка: из кэша; Safari просит видео кусками (Range) — отдаём 206 из сохранённого файла
async function introVideo(req, name) {
  name = name || './intro.mp4';
  let full = await (await caches.open(CACHE)).match(name);   // только из текущей версии, без старых копий
  if (!full) { try { const r = await fetch(name); if (r.ok) { (await caches.open(CACHE)).put(name, r.clone()); full = r; } else return r; } catch (e) { return new Response('', { status: 404 }); } }
  const buf = await full.arrayBuffer(), size = buf.byteLength;
  const m = /bytes=(\d*)-(\d*)/.exec(req.headers.get('range') || '');
  if (!m) return new Response(buf, { status: 200, headers: { 'Content-Type': 'video/mp4', 'Content-Length': size, 'Accept-Ranges': 'bytes' } });
  let a = m[1] === '' ? size - (+m[2]) : +m[1], b = m[1] !== '' && m[2] !== '' ? +m[2] : size - 1;
  a = Math.max(0, a); b = Math.min(size - 1, b);
  return new Response(buf.slice(a, b + 1), { status: 206, headers: { 'Content-Type': 'video/mp4', 'Content-Length': b - a + 1, 'Content-Range': `bytes ${a}-${b}/${size}`, 'Accept-Ranges': 'bytes' } });
}
