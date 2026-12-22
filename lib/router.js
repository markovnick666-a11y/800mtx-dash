/* Офлайн-маршруты: дорожный граф из карты OpenStreetMap лежит внутри приложения, маршрут считается на самом устройстве.
   Работает и в Worker (чтобы не подвешивать экран), и напрямую (для тестов). */
(function (root) {
  'use strict';
  const RAD = Math.PI / 180, R2 = 12742000;
  const dist = (a, b, c, d) => { const x = Math.sin((c - a) * RAD / 2) ** 2 + Math.cos(a * RAD) * Math.cos(c * RAD) * Math.sin((d - b) * RAD / 2) ** 2; return R2 * Math.asin(Math.sqrt(x)); };
  const brg = (a, b, c, d) => { const y = (d - b) * Math.cos((a + c) / 2 * RAD), x = c - a; return (Math.atan2(y, x) / RAD + 360) % 360; };
  const angd = (a, b) => ((b - a + 540) % 360) - 180;
  // Средняя скорость мотоцикла, км/ч, по классу дороги (острова: узко, деревни, светофоры)
  //            —  trunk prim sec tert uncl resid living service track path
  const SPEED = [0, 46, 43, 39, 35, 28, 22, 17, 14, 11, 7];
  const VMAX = 46;

  function decode(buf) {
    const dv = new DataView(buf), hl = dv.getUint32(0, true), hd = JSON.parse(new TextDecoder().decode(new Uint8Array(buf, 4, hl)));
    const b = new Uint8Array(buf, 4 + hl); let p = 0;
    const uv = () => { let r = 0, m = 1, x; do { x = b[p++]; r += (x & 127) * m; m *= 128; } while (x > 127); return r; };
    const sv = () => { const v = uv(); return v & 1 ? -(v + 1) / 2 : v / 2; };
    const n = hd.n, m = hd.e, lat = new Float64Array(n), lon = new Float64Array(n);
    let a = 0, o = 0; for (let i = 0; i < n; i++) { a += sv(); o += sv(); lat[i] = a / 1e5; lon[i] = o / 1e5; }
    const u = new Int32Array(m), v = new Int32Array(m), cls = new Uint8Array(m), ow = new Uint8Array(m), nm = new Int32Array(m), len = new Float32Array(m), gs = new Int32Array(m + 1), gx = [];
    let pu = 0;
    for (let i = 0; i < m; i++) {
      pu += uv(); u[i] = pu; v[i] = pu + sv(); const c = uv(); cls[i] = c >> 2; ow[i] = c & 3; nm[i] = uv(); len[i] = uv();
      const k = uv(); let y = Math.round(lat[u[i]] * 1e5), x = Math.round(lon[u[i]] * 1e5); gs[i] = gx.length / 2;
      for (let j = 0; j < k; j++) { y += sv(); x += sv(); gx.push(y, x); }
    }
    gs[m] = gx.length / 2;
    const G = { id:hd.id, bbox:hd.bbox, names:hd.names, n, m, lat, lon, u, v, cls, ow, nm, len, gs, gx:Int32Array.from(gx) };
    const cnt = new Int32Array(n + 1); for (let i = 0; i < m; i++) { cnt[u[i] + 1]++; cnt[v[i] + 1]++; }
    for (let i = 0; i < n; i++) cnt[i + 1] += cnt[i];
    const at = cnt.slice(), adj = new Int32Array(m * 2); for (let i = 0; i < m; i++) { adj[at[u[i]]++] = i; adj[at[v[i]]++] = i; }
    G.start = cnt; G.adj = adj;
    // извилистость ребра, градусов на км
    G.curv = new Float32Array(m);
    for (let i = 0; i < m; i++) { const g = geom(G, i); let s = 0, pb = null; for (let k = 1; k < g.length; k++) { const q = brg(g[k-1][0], g[k-1][1], g[k][0], g[k][1]); if (pb !== null) { const t = Math.abs(angd(pb, q)); if (t < 120) s += t; } pb = q; } G.curv[i] = s / Math.max(0.15, len[i] / 1000); }
    // сетка для привязки точки к дороге
    G.cell = 0.004; G.grid = new Map();
    for (let i = 0; i < m; i++) { const g = geom(G, i); let y0 = 1e9, y1 = -1e9, x0 = 1e9, x1 = -1e9; for (const q of g) { y0 = Math.min(y0, q[0]); y1 = Math.max(y1, q[0]); x0 = Math.min(x0, q[1]); x1 = Math.max(x1, q[1]); }
      for (let y = Math.floor(y0 / G.cell); y <= Math.floor(y1 / G.cell); y++) for (let x = Math.floor(x0 / G.cell); x <= Math.floor(x1 / G.cell); x++) { const k = y * 1e6 + x, l = G.grid.get(k); l ? l.push(i) : G.grid.set(k, [i]); } }
    comps(G);
    return G;
  }
  function comps(G) { const c = new Int32Array(G.n).fill(-1); let k = 0; for (let s = 0; s < G.n; s++) { if (c[s] >= 0) continue; const st = [s]; c[s] = k; while (st.length) { const a = st.pop(); for (let q = G.start[a]; q < G.start[a+1]; q++) { const e = G.adj[q], b = G.u[e] === a ? G.v[e] : G.u[e]; if (c[b] < 0) { c[b] = k; st.push(b); } } } k++; } G.comp = c; }
  function geom(G, e) { const o = [[G.lat[G.u[e]], G.lon[G.u[e]]]]; for (let k = G.gs[e]; k < G.gs[e+1]; k++) o.push([G.gx[2*k] / 1e5, G.gx[2*k+1] / 1e5]); o.push([G.lat[G.v[e]], G.lon[G.v[e]]]); return o; }
  // Ближайшие дороги к точке: проекция на отрезки, несколько вариантов
  function snap(G, lat, lon, max, want) {
    const cy = Math.floor(lat / G.cell), cx = Math.floor(lon / G.cell), K = Math.cos(lat * RAD), best = new Map();
    for (let r = 0; r <= Math.ceil((max || 2500) / 420); r++) {
      for (let y = -r; y <= r; y++) for (let x = -r; x <= r; x++) { if (Math.max(Math.abs(x), Math.abs(y)) !== r) continue;
        for (const e of G.grid.get((cy + y) * 1e6 + cx + x) || []) { if (best.has(e)) continue; const g = geom(G, e); let bd = 1e9, bi = 0, bt = 0, acc = 0, ba = 0;
          for (let i = 1; i < g.length; i++) { const ax = (g[i-1][1] - lon) * K, ay = g[i-1][0] - lat, dx = (g[i][1] - g[i-1][1]) * K, dy = g[i][0] - g[i-1][0], L = dx * dx + dy * dy, t = L ? Math.max(0, Math.min(1, -(ax * dx + ay * dy) / L)) : 0, d = Math.hypot(ax + dx * t, ay + dy * t) * 111320, s = Math.sqrt(L) * 111320; if (d < bd) { bd = d; bi = i; bt = t; ba = acc + s * t; } acc += s; }
          best.set(e, { e, d:bd, i:bi, t:bt, f:acc ? ba / acc : 0, g }); } }
      if (best.size && r >= 1 && [...best.values()].some(x => x.d < r * 420)) break;
    }
    return [...best.values()].filter(x => x.d <= (max || 2500) && (!want || G.comp[G.u[x.e]] === want.c)).sort((a, b) => (a.d + (G.cls[a.e] >= 9 ? 40 : 0)) - (b.d + (G.cls[b.e] >= 9 ? 40 : 0))).slice(0, 6);
  }
  function weights(G, type, off, bad) {
    const base = weights0(G, type, off); return bad && bad.size ? e => base(e) * (bad.has(e) ? 25 : 1) : base; }
  function weights0(G, type, off) {
    // «цена» одного метра дороги; у извилистого — штраф за прямые и трассы
    return e => { const c = G.cls[e]; let s = 3.6 / SPEED[c];
      if (c === 9) s *= off ? 1.1 : 3; if (c === 10) s *= off ? 2.5 : 8;
      if (type === 'short') return (c >= 9 ? s * SPEED[c] / 3.6 * (off ? 1 : 3) : c === 8 ? 1.25 : c === 7 ? 1.12 : 1) * 0.1;
      if (type === 'twisty') { const k = Math.min(1, G.curv[e] / 350); s *= (c <= 1 ? 2.4 : c === 2 ? 1.7 : c >= 7 ? 1.6 : 1) * (1.45 - 0.85 * k); }
      return s; };
  }
  class Heap { constructor() { this.k = []; this.v = []; } get size() { return this.k.length; }
    push(k, v) { const K = this.k, V = this.v; let i = K.length; K.push(k); V.push(v); while (i) { const p = (i - 1) >> 1; if (K[p] <= k) break; K[i] = K[p]; V[i] = V[p]; i = p; } K[i] = k; V[i] = v; }
    pop() { const K = this.k, V = this.v, r = V[0], k = K.pop(), v = V.pop(), n = K.length; if (n) { let i = 0; for (;;) { let c = 2 * i + 1; if (c >= n) break; if (c + 1 < n && K[c+1] < K[c]) c++; if (K[c] >= k) break; K[i] = K[c]; V[i] = V[c]; i = c; } K[i] = k; V[i] = v; } return r; } }
  function leg(G, A, B, o) {
    // объезд: дороги под этими точками делаем очень дорогими
    let bad = null; if (o.avoid && o.avoid.length) { bad = new Set(); for (const q of o.avoid) for (const x of snap(G, q[0], q[1], 30)) if (x.d < 12) bad.add(x.e); }
    const w = weights(G, o.type, o.off, bad), hs = o.type === 'short' ? 0.1 : o.type === 'twisty' ? 3.6 / VMAX * 0.6 : 3.6 / VMAX;
    const sa = snap(G, A.lat, A.lon, 2500); if (!sa.length) return null;
    // цель и старт должны быть в одной связной сети (например, оба на Бали)
    let pa = null, sb = []; for (const x of sa) { sb = snap(G, B.lat, B.lon, 2500, { c:G.comp[G.u[x.e]] }); if (sb.length) { pa = x; break; } } if (!pa) return null;
    const cid = G.comp[G.u[pa.e]], SA = sa.filter(x => G.comp[G.u[x.e]] === cid && x.d <= pa.d + 25), T = sb.filter(x => x.d <= sb[0].d + 15);
    const g = new Float64Array(G.n).fill(Infinity), from = new Int32Array(G.n).fill(-1), done = new Uint8Array(G.n), H = new Heap();
    const h = n => dist(G.lat[n], G.lon[n], B.lat, B.lon) * hs * 0.98, seed = new Map(); let best = Infinity, end = null;
    const put = (n, c, s) => { if (c < g[n]) { g[n] = c; from[n] = -2; seed.set(n, s); H.push(c + h(n), n); } };
    for (const s of SA) { const e = s.e, L = G.len[e] * w(e), pen = s.d * 0.6;
      const i = s.i, dirF = brg(s.g[i-1][0], s.g[i-1][1], s.g[i][0], s.g[i][1]);   // едем — не предлагаем разворот на месте
      const turn = f => o.hdg == null ? 0 : (Math.abs(angd(o.hdg, f ? dirF : (dirF + 180) % 360)) > 110 ? 90 * (o.type === 'short' ? 1.2 : 1) : 0);
      if (G.ow[e] !== 2) put(G.v[e], (1 - s.f) * L + pen + turn(true), { s, f:true }); if (G.ow[e] !== 1) put(G.u[e], s.f * L + pen + turn(false), { s, f:false });
      for (const t of T) if (t.e === e) { const f = t.f >= s.f; if (f ? G.ow[e] !== 2 : G.ow[e] !== 1) { const c = Math.abs(t.f - s.f) * L + pen + t.d * 0.6 + turn(f); if (c < best) { best = c; end = { same:true, s, t, f }; } } } }
    const tg = new Map(); for (const t of T) { const L = G.len[t.e] * w(t.e); if (G.ow[t.e] !== 2) (tg.get(G.u[t.e]) || tg.set(G.u[t.e], []).get(G.u[t.e])).push({ t, f:true, c:t.f * L + t.d * 0.6 }); if (G.ow[t.e] !== 1) (tg.get(G.v[t.e]) || tg.set(G.v[t.e], []).get(G.v[t.e])).push({ t, f:false, c:(1 - t.f) * L + t.d * 0.6 }); }
    const isShort = o.type === 'short'; let pops = 0;
    while (H.size) { const n = H.pop(); if (done[n]) continue; done[n] = 1; pops++; if (g[n] + h(n) >= best) break;
      const te = tg.get(n); if (te) for (const x of te) if (g[n] + x.c < best) { best = g[n] + x.c; end = { n, t:x.t, f:x.f }; }
      const pe = from[n], pc = pe >= 0 ? G.cls[pe] : 0;
      for (let q = G.start[n]; q < G.start[n+1]; q++) { const e = G.adj[q], fw = G.u[e] === n; if (e === pe) continue; if (fw ? G.ow[e] === 2 : G.ow[e] === 1) continue; const m = fw ? G.v[e] : G.u[e]; if (done[m]) continue;
        const c = g[n] + G.len[e] * w(e) + (isShort ? 0.6 : (pe >= 0 && G.nm[pe] !== G.nm[e] ? 4 : 0.7) + (pc && G.cls[e] < pc - 1 ? 3 : 0)); if (c < g[m]) { g[m] = c; from[m] = e; H.push(c + h(m), m); } } }
    if (!end) return null;
    const cut = (s, a, b) => { // часть ребра между долями a и b
      const P = s.g, c = [0]; for (let i = 1; i < P.length; i++) c.push(c[i-1] + dist(P[i-1][0], P[i-1][1], P[i][0], P[i][1])); const L = c[c.length-1], at = x => { const d = x * L; let i = 1; while (i < P.length - 1 && c[i] < d) i++; const k = c[i] > c[i-1] ? (d - c[i-1]) / (c[i] - c[i-1]) : 0; return [P[i-1][0] + (P[i][0] - P[i-1][0]) * k, P[i-1][1] + (P[i][1] - P[i-1][1]) * k]; };
      const lo = Math.min(a, b), hi = Math.max(a, b), r = [at(lo)]; P.forEach((q, i) => { if (c[i] > lo * L + 0.5 && c[i] < hi * L - 0.5) r.push(q); }); r.push(at(hi)); return a <= b ? r : r.reverse(); };
    const parts = [];
    if (end.same) parts.push({ e:end.s.e, g:cut(end.s, end.s.f, end.t.f), n:-1 });
    else { let n = end.n; const mid = []; while (from[n] >= 0) { const e = from[n], fw = G.v[e] === n && !(G.u[e] === n), p = fw ? G.u[e] : G.v[e]; const q = geom(G, e); mid.push({ e, g:fw ? q : q.reverse(), n:p }); n = p; }
      const sd = seed.get(n); parts.push({ e:sd.s.e, g:cut(sd.s, sd.s.f, sd.f ? 1 : 0), n:-1 }); mid.reverse().forEach(x => parts.push(x)); parts.push({ e:end.t.e, g:cut(end.t, end.f ? 0 : 1, end.t.f), n:end.n }); }
    return { parts, pops, off:[SA[0].d, T[0].d] };
  }
  const MOD = a => { const s = a < 0 ? 'left' : 'right', q = Math.abs(a); return q > 165 ? 'uturn' : q > 115 ? 'sharp ' + s : q > 42 ? s : q > 18 ? 'slight ' + s : 'straight'; };
  // направление по ~15–20 м дороги, а не по первому крошечному отрезку
  function dirOut(g) { let k = 1, s = 0; for (; k < g.length; k++) { s += dist(g[k-1][0], g[k-1][1], g[k][0], g[k][1]); if (s > 15) break; } k = Math.min(k, g.length - 1); return brg(g[0][0], g[0][1], g[k][0], g[k][1]); }
  function dirIn(g) { const r = g.slice().reverse(); return (dirOut(r) + 180) % 360; }
  function route(G, pts, o) {
    o = o || {}; const geo = [], steps = [], legs = []; let km = 0, sec = 0, pops = 0;
    for (let L = 1; L < pts.length; L++) {
      const r = leg(G, pts[L-1], pts[L], L === 1 ? o : Object.assign({}, o, { hdg:null })); if (!r) return null; pops += r.pops; let lk = 0, ls = 0, prev = null;
      for (const p of r.parts) { if (p.g.length < 2) continue; let m = 0; for (let i = 1; i < p.g.length; i++) m += dist(p.g[i-1][0], p.g[i-1][1], p.g[i][0], p.g[i][1]); if (m < 0.3) continue;
        if (prev && p.n >= 0) { const a = angd(dirIn(prev.g), dirOut(p.g)), n = p.n, sameName = G.nm[prev.e] === G.nm[p.e] && G.nm[p.e] !== 0;
          // чем ещё можно было уехать с перекрёстка
          let alt = 0, altStr = 999; for (let q = G.start[n]; q < G.start[n+1]; q++) { const e = G.adj[q]; if (e === prev.e || e === p.e) continue; const fw = G.u[e] === n; if (fw ? G.ow[e] === 2 : G.ow[e] === 1) continue; if (G.cls[e] >= 8 && G.cls[p.e] <= 6) continue; alt++; const gg = geom(G, e); if (!fw) gg.reverse(); altStr = Math.min(altStr, Math.abs(angd(dirIn(prev.g), dirOut(gg)))); }
          const A = Math.abs(a); let st = null;
          if (alt && A > 42) st = { type:'turn', mod:MOD(a) };
          else if (alt && A > 18 && (altStr < 35 || !sameName)) st = { type:altStr < 35 ? 'fork' : 'turn', mod:a < 0 ? 'slight left' : 'slight right' };
          else if (alt && altStr < A && !sameName) st = { type:'fork', mod:a < 0 ? 'slight left' : 'slight right' };
          else if (!alt && A > 75) st = { type:'turn', mod:MOD(a) };
          if (st) { ls += A > 42 ? 5 : 2; steps.push(Object.assign(st, { exit:0, name:G.names[G.nm[p.e]] || '', i:geo.length - 1, via:false })); } }
        const v = SPEED[G.cls[p.e]] * (1 - 0.25 * Math.min(1, G.curv[p.e] / 700)); lk += m / 1000; ls += m / (v / 3.6);
        for (const q of p.g) { const l = geo[geo.length-1]; if (!l || Math.abs(l[0] - q[0]) > 2e-6 || Math.abs(l[1] - q[1]) > 2e-6) geo.push([+q[0].toFixed(5), +q[1].toFixed(5)]); } prev = p; }
      steps.push({ type:'arrive', mod:'', exit:0, name:'', i:Math.max(0, geo.length - 1), via:L < pts.length - 1 }); legs.push({ km:lk, sec:ls }); km += lk; sec += ls;
    }
    // два манёвра в пределах 12 м — это один перекрёсток
    const out = []; for (const s of steps) { const l = out[out.length-1]; if (l && l.type !== 'arrive' && s.type !== 'arrive') { let d = 0; for (let i = l.i + 1; i <= s.i && d < 30; i++) d += dist(geo[i-1][0], geo[i-1][1], geo[i][0], geo[i][1]); if (d < 12) { s.name = s.name || l.name; if (/slight/.test(s.mod) && !/slight/.test(l.mod)) { l.name = s.name; continue; } out.pop(); } } out.push(s); }
    return geo.length > 1 ? { geom:geo, steps:out, legs, km, sec, toll:false, src:'offline', pops } : null;
  }
  async function gunzip(ab) { const b = new Uint8Array(ab); if (b[0] !== 0x1f || b[1] !== 0x8b) return ab; return new Response(new Blob([ab]).stream().pipeThrough(new DecompressionStream('gzip'))).arrayBuffer(); }
  // Поиск без сети: места, заправки и улицы из той же карты
  const norm = s => s.toLowerCase().normalize('NFD').replace(/[\u0300-\u036f]/g, '').replace(/ё/g, 'е').replace(/[^\p{L}\p{N}]+/gu, ' ').trim();
  // Русское произношение и индонезийское написание приводим к одному виду: «Чангу» = Canggu, «Улувату» = Uluwatu
  const CYR = { 'а':'a','б':'b','в':'w','г':'g','д':'d','е':'e','ж':'j','з':'s','и':'i','й':'i','к':'k','л':'l','м':'m','н':'n','о':'o','п':'p','р':'r','с':'s','т':'t','у':'u','ф':'p','х':'h','ц':'c','ч':'c','ш':'s','щ':'s','ъ':'','ы':'i','ь':'','э':'e','ю':'iu','я':'ia' };
  const isCyr = s => /[а-я]/i.test(s);
  function fold(s) { s = norm(s); if (isCyr(s)) s = s.replace(/дж/g, 'j').replace(/[а-я]/g, x => CYR[x]); else s = s.replace(/dj/g, 'j').replace(/tj/g, 'c').replace(/sy/g, 's').replace(/v/g, 'w').replace(/[fp]h?/g, 'p').replace(/z/g, 's').replace(/q/g, 'k').replace(/x/g, 'ks').replace(/y/g, 'i'); return s.replace(/([a-z])\1+/g, '$1'); }
  function find(P, G, q, near, lim) {
    const cy = isCyr(q); if (!P.nn) P.nn = P.items.map(x => norm(x[0])); if (!P.ff) P.ff = P.nn.map(fold); if (G && !G.ff) G.ff = G.names.map(fold);
    const run = (w, nn, gn) => { const out = [], full = w.join(' '); if (!w.length) return out;
      P.items.forEach((x, i) => { const n = nn[i]; let s = 0; for (const t of w) { const k = n.indexOf(t); if (k < 0) return; s += k === 0 || n[k-1] === ' ' ? 10 : 3; } const ex = n === full; if (ex) s += 40; const kind = P.kinds[x[1]]; if (kind === 'place') s += 12; const la = x[2] / 1e5, lo = x[3] / 1e5, km = near ? dist(near.lat, near.lon, la, lo) / 1000 : 0; out.push({ name:x[0], kind, lat:la, lon:lo, km, ex, s:s - Math.min(30, km / 5) }); });
      if (G) { const ids = new Set(); G.names.forEach((n, i) => { if (i && w.every(t => gn[i].includes(t))) ids.add(i); }); if (ids.size && ids.size < 400) { const b = new Map(); for (let e = 0; e < G.m; e++) if (ids.has(G.nm[e])) { const la = G.lat[G.u[e]], lo = G.lon[G.u[e]], km = near ? dist(near.lat, near.lon, la, lo) / 1000 : 0, k = b.get(G.nm[e]); if (!k || km < k.km) b.set(G.nm[e], { name:G.names[G.nm[e]], kind:'street', lat:la, lon:lo, km, ex:false, s:14 - Math.min(30, km / 5) }); } out.push(...b.values()); } }
      return out; };
    if (!G) G = null; if (G && !G.nn) G.nn = G.names.map(norm);
    let out = cy ? [] : run(norm(q).split(' ').filter(Boolean), P.nn, G && G.nn);
    if (!out.length) { const w = norm(q).split(' ').filter(Boolean); out = run(w.map(fold).filter(Boolean), P.ff, G && G.ff);
      // падежи: «до Убуда», «из Санура» — пробуем без окончания; точное совпадение без окончания важнее
      if (cy && !out.some(x => x.ex)) for (const f of [x => x.replace(/[уые]$/, 'а').replace(/[юи]$/, 'я'), x => x.replace(/[аеуыиюя]$/, '')]) { const o2 = run(w.map(x => fold(x.length >= 4 ? f(x) : x)), P.ff, G && G.ff); if (o2.some(x => x.ex)) { out = o2; break; } if (!out.length) out = o2; } }
    return out.sort((a, b) => b.s - a.s).slice(0, lim || 10); }
  // Ближайшие места нужного вида
  function near(P, kinds, at, km, lim) { const ks = new Set(kinds.map(k => P.kinds.indexOf(k))), r = []; P.items.forEach(x => { if (!ks.has(x[1])) return; const la = x[2] / 1e5, lo = x[3] / 1e5, d = dist(at.lat, at.lon, la, lo) / 1000; if (d <= km) r.push({ name:x[0], kind:P.kinds[x[1]], lat:la, lon:lo, d }); }); return r.sort((a, b) => a.d - b.d).slice(0, lim || 8); }
  // Где я: дорога под колёсами и ближайший населённый пункт
  function where(P, G, at) { const s = snap(G, at.lat, at.lon, 120).find(x => G.nm[x.e]); return { road:s ? G.names[G.nm[s.e]] : '', place:near(P, ['place'], at, 15, 1)[0] || null }; }
  function fuel(P, near, km) { const k = P.kinds.indexOf('fuel'), r = []; P.items.forEach(x => { if (x[1] !== k) return; const la = x[2] / 1e5, lo = x[3] / 1e5, d = near ? dist(near.lat, near.lon, la, lo) / 1000 : 0; if (d <= (km || 1e9) && !r.some(y => dist(y.lat, y.lon, la, lo) < 60)) r.push({ name:x[0], lat:la, lon:lo, d }); }); return r.sort((a, b) => a.d - b.d); }
  const API = { decode, route, snap, find, near, where, fold, fuel, gunzip, dist };
  root.OfflineRouter = API;
  if (typeof module !== 'undefined' && module.exports) module.exports = API;
  // --- Worker ---
  if (typeof WorkerGlobalScope !== 'undefined' && root instanceof WorkerGlobalScope) {
    const GR = {}, PO = {}, get = async (b, id, k) => { let r = null; try { r = await (await caches.open('pm-' + id)).match('https://pm.local/' + id + '/' + k); } catch (e) {} if (!r) r = await fetch(b + id + '.' + k); if (!r.ok) throw new Error('нет дорожного графа ' + id); return gunzip(await r.arrayBuffer()); };
    const g = (b, id) => GR[id] || (GR[id] = get(b, id, 'graph').then(decode).catch(e => { delete GR[id]; throw e; }));
    const p = (b, id) => PO[id] || (PO[id] = get(b, id, 'poi').then(a => JSON.parse(new TextDecoder().decode(a))).catch(e => { delete PO[id]; throw e; }));
    root.onmessage = async ev => { const m = ev.data; try { let r = null;
      if (m.op === 'load') { await g(m.base, m.id); r = true; } else if (m.op === 'route') r = route(await g(m.base, m.id), m.pts, m.o);
      else if (m.op === 'find') r = find(await p(m.base, m.id), await g(m.base, m.id).catch(() => null), m.q, m.near, m.lim); else if (m.op === 'near') r = near(await p(m.base, m.id), m.kinds, m.at, m.km, m.lim); else if (m.op === 'where') r = where(await p(m.base, m.id), await g(m.base, m.id), m.at); else if (m.op === 'fuel') r = fuel(await p(m.base, m.id), m.near, m.km);
      root.postMessage({ n:m.n, r }); } catch (e) { root.postMessage({ n:m.n, err:String(e && e.message || e) }); } };
  }
})(typeof self !== 'undefined' ? self : globalThis);
