/* Расчёты приборки без экрана: одинаково работают в приложении и в автотестах (tests/) */
(function (root) {
  'use strict';
  const RAD = Math.PI / 180;
  const hav = (a, b, c, d) => { const x = Math.sin((c - a) * RAD / 2) ** 2 + Math.cos(a * RAD) * Math.cos(c * RAD) * Math.sin((d - b) * RAD / 2) ** 2; return 12742 * Math.asin(Math.sqrt(x)); };

  /* ---- Наклон ----
     Гироскоп закреплён на мотоцикле и наклоняется вместе с ним: он видит не всю скорость поворота, а её часть cos(наклона).
     Поэтому v·w/g = sin(наклона), и угол — арксинус. Раньше был арктангенс: 40° показывались как 33°. */
  function leanDeg(v, wDeg) { const s = Math.max(-0.95, Math.min(0.95, v * wDeg * RAD / 9.81)); return Math.asin(s) / RAD; }
  // Дрейф нуля гироскопа: на стоянке он должен показывать 0, остаток запоминаем и вычитаем
  function gyroBias() { let b = 0, n = 0; return { still(w) { if (Math.abs(w - b) > 3) return; n++; b += (w - b) * (n < 60 ? 1 / n : 0.01); }, get v() { return n >= 20 ? b : 0; } }; }
  // Калибровка без вопросов: на ровной прямой среднее ускорение направлено строго «вверх» мотоцикла,
  // поэтому ось находится сама на ходу, как бы ни стояло крепление и чем бы ни была подножка
  function upTracker() { let u = null, n = 0; return { get ready() { return n >= 150; }, reset() { u = null; n = 0; },
    feed(a, kmh, w, g) { if (kmh < 25 || Math.abs(w) > 2.5 || Math.abs(g) > 0.06) return null; const m = Math.hypot(a[0], a[1], a[2]); if (m < 7 || m > 13) return null; const q = a.map(x => x / m); n++; const k = Math.max(1 / n, 0.004); u = u ? u.map((x, i) => x + (q[i] - x) * k) : q; if (n < 150) return null; const L = Math.hypot(u[0], u[1], u[2]); return u.map(x => x / L); } }; }
  // Максимум засчитываем, только если угол держался 0,4 с: одиночный рывок от ямы — не наклон
  function peakHold(ms) { let t0 = 0, m = 0; return { feed(a, t, cur) { if (a <= cur) { t0 = 0; m = 0; return cur; } if (!t0) { t0 = t; m = a; return cur; } m = Math.min(m, a); return t - t0 >= ms ? Math.max(cur, m) : cur; } }; }

  /* ---- Топливо ----
     Остаток зависит только от реально проеханного после заправки, а не от значения одометра.
     Одометр могут сдвинуть сверка с T-Box, ввод вручную и облако, и раньше такой сдвиг «сжигал» весь бак. */
  function ridesKm(S, t0, t1) { let s = 0; const add = (a, b, km) => { if (b <= t0 || a >= t1 || !(km > 0)) return; const L = Math.max(1, b - a); s += km * Math.min(1, Math.max(0, (Math.min(b, t1) - Math.max(a, t0)) / L)); };
    (S.rides || []).forEach(r => add(r.start, r.end || r.start + 1, r.km)); if (S.ride) add(S.ride.start, Math.max(S.ride.lastMove || 0, S.ride.start + 1), S.ride.km); return s; }
  function kmSince(S, f, now) {
    const gps = f.gk != null && f.dv === S.dev ? Math.max(0, S.odoKm - f.gk) : ridesKm(S, f.t, now);
    // T-Box считает и то, что проехано с закрытым приложением: разница двух его показаний из одного источника
    const L = S.tbLog || [], b = L[L.length - 1]; let a = null; for (const x of L) if (b && x.src === b.src && x.t <= f.t) a = x;
    if (a && b && b.t > f.t && f.gk != null && f.dv === S.dev) { const tb = (b.v - a.v) + Math.max(0, S.odoKm - b.gk) - Math.max(0, f.gk - a.gk); if (tb >= gps * 0.85 && tb - gps < 1500) return Math.max(gps, tb); }
    return gps;
  }
  function ownAvg(S, f) { const I = f.map((x, i) => x.od && x.l > 0 ? i : -1).filter(i => i >= 0); if (I.length < 2) return null; const b = I[I.length - 1];
    for (const a of I) { if (a >= b) break; const d = f[b].odo - f[a].odo; let l = 0; for (let i = a + 1; i <= b; i++) l += f[i].l || 0; const c = d > 0 ? l / d * 100 : 0; if (d >= 100 && d < 20000 && c >= 2 && c <= 15 && !f.slice(a + 1, b + 1).some(x => x.set != null)) return c; } return null; }
  function fuelState(S, now) {
    now = now || Date.now(); const f = (S.fuel || []).filter(x => x && !x.est && (x.l > 0 || x.set != null)).sort((a, b) => a.t - b.t);
    const cap = Math.max((S.set.tank || 0) + (S.set.aux || 0), ...f.map(x => x.l || x.set || 0), 1), own = ownAvg(S, f), avg = own || S.set.avgDef || 5;
    const since = f.map(x => kmSince(S, x, now)); let tank = null, left = null;
    f.forEach((x, i) => { if (x.set != null) { tank = Math.min(cap, x.set); left = tank; return; } const drove = i ? Math.max(0, since[i-1] - since[i]) : 0, was = tank === null ? 0 : Math.max(0, tank - avg * drove / 100); tank = Math.min(cap, was + x.l); left = Math.max(0, tank - x.l); });
    const n = f.length, last = n ? f[n-1] : null, km = last ? since[n-1] : null, rem = tank === null ? null : Math.max(0, Math.min(cap, tank - avg * km / 100));
    return { avg, own, since:km, rem, cap, range:rem === null ? null : rem / avg * 100, frac:rem === null ? null : rem / cap, count:n, add:last && last.set == null ? last.l : null, left };
  }
  // Показание T-Box: принимаем только свой источник и только вперёд; смена источника (ODO ↔ «всего поездок») — это другая шкала
  function tboxPick(P, src) { const num = s => { const v = parseFloat(String(s || '').replace(/[^\d.]/g, '')); return v > 0 && v < 1e6 ? v : null; }; const o = num(P['Пробег (ODO)']), t = num(P['Всего по T-Box']); if (src === 'odo') return o === null ? null : { v:o, src }; if (src === 'tb') return t === null ? null : { v:t, src }; return o !== null ? { v:o, src:'odo' } : t !== null ? { v:t, src:'tb' } : null; }

  /* ---- Облако: удалённое не возвращается со второго устройства ---- */
  const KEYS = { rides:x => x.id, fuel:x => x.t, marks:x => x.id != null ? x.id : x.t };
  function drop(S, kind, items, now) { S.del = S.del || {}; const d = S.del[kind] = S.del[kind] || {}; items.forEach(x => { d[KEYS[kind](x)] = now || Date.now(); }); }
  function mergeDel(a, b) { const o = {}; for (const k of Object.keys(KEYS)) { o[k] = Object.assign({}, (a || {})[k]); for (const [i, t] of Object.entries((b || {})[k] || {})) o[k][i] = Math.max(o[k][i] || 0, t); } return o; }
  function mergeList(kind, L, R, del) { const m = new Map(), d = (del || {})[kind] || {}, K = KEYS[kind]; for (const x of [...(L || []), ...(R || [])]) { if (!x) continue; const k = K(x); if (k == null || d[k]) continue; const e = m.get(k); if (!e) m.set(k, x); else if (kind === 'rides' && ((x.km || 0) > (e.km || 0) || (x.end || 0) > (e.end || 0))) m.set(k, Object.assign({}, x, e.trk && !x.trk ? { trk:true } : {})); } const s = kind === 'rides' ? x => x.start || x.id || 0 : x => x.t || 0; return [...m.values()].sort((a, b) => s(a) - s(b)); }
  const noKeys = set => { const s = Object.assign({}, set); delete s.aiKey; return s; };

  /* ---- ТО по узлам ----
     m:true — интервал из руководства CFMOTO 800MT-X; остальное — стартовое значение, меняется вручную */
  const SVC = [
    { id:'oil', n:'Масло и фильтр', km:5000, mo:12 }, { id:'chain', n:'Цепь: смазка и натяжение', km:1000, m:true, note:'провис около 30 мм, не больше 50' },
    { id:'pads', n:'Колодки: проверить', km:5000, note:'минимум 1,3 мм' }, { id:'tires', n:'Шины: проверить', km:5000, note:'давление 240 кПа спереди и сзади' },
    { id:'air', n:'Воздушный фильтр', km:30000, m:true, note:'в пыли раньше' }, { id:'plug', n:'Свечи', km:30000, m:true }, { id:'valve', n:'Зазоры клапанов', km:30000, m:true },
    { id:'brake', n:'Тормозная жидкость', km:0, mo:24 }, { id:'cool', n:'Антифриз', km:0, mo:48 }, { id:'cset', n:'Цепь и звёзды: замена', km:20000 } ];
  const DAY = 864e5;
  function svcList(S, odo, now) { now = now || Date.now(); return SVC.map(d => { const x = (S.svc || {})[d.id] || {}, km = x.km != null ? x.km : d.km, mo = x.mo != null ? x.mo : d.mo || 0, set = x.at != null || x.t != null;
    const lk = km && x.at != null ? x.at + km - odo : null, ld = mo && x.t ? Math.round((x.t + mo * 30.44 * DAY - now) / DAY) : null; let fr = 0; if (lk !== null) fr = Math.max(fr, 1 - lk / km); if (ld !== null) fr = Math.max(fr, 1 - ld / (mo * 30.44));
    const bad = (lk !== null && lk < 0) || (ld !== null && ld < 0), warn = bad || (lk !== null && lk <= Math.min(500, km * 0.2)) || (ld !== null && ld <= 30); return Object.assign({}, d, { km, mo, at:x.at, t:x.t, set, lk, ld, fr, bad, warn }); }); }
  const svcTop = L => { const a = L.filter(x => x.set && (x.lk !== null || x.ld !== null)); return a.length ? a.reduce((p, c) => (c.bad !== p.bad ? c.bad : c.fr > p.fr) ? c : p) : null; };
  function svcMerge(a, b) { const o = Object.assign({}, a); for (const [k, v] of Object.entries(b || {})) if (!o[k] || (v.u || 0) > (o[k].u || 0)) o[k] = v; return o; }

  /* ---- Маршрут: ближайшее место НА ЛИНИИ, а не ближайшая вершина ---- */
  function onRoute(g, cum, lat, lon, pi) {
    const K = Math.cos(lat * RAD), scan = (a, b) => { let r = { d:1e9, i:a, along:cum[a] || 0 }; for (let i = Math.max(1, a); i <= b; i++) { const ax = (g[i-1][1] - lon) * K, ay = g[i-1][0] - lat, dx = (g[i][1] - g[i-1][1]) * K, dy = g[i][0] - g[i-1][0], L = dx * dx + dy * dy, t = L ? Math.max(0, Math.min(1, -(ax * dx + ay * dy) / L)) : 0, d = Math.hypot(ax + dx * t, ay + dy * t) * 111.32; if (d < r.d - 1e-6) r = { d, i:i - 1, along:cum[i-1] + (cum[i] - cum[i-1]) * t }; } return r; };
    const N = g.length - 1; let r = scan(1, N);
    if (pi > 0 && r.along - cum[pi] > 1.5) { let e = pi; while (e < N && cum[e] - cum[pi] < 1.5) e++; const q = scan(Math.max(1, pi - 2), e); if (q.d < 0.12) r = q; }   // дорога рядом сама с собой: не перепрыгиваем вперёд
    if (pi > 0 && cum[pi] - r.along > 0.15) { let e = pi; while (e < N && cum[e] - cum[pi] < 1.5) e++; const q = scan(Math.max(1, pi - 2), e); if (q.d < Math.max(0.05, r.d * 1.5)) r = q; }
    return r;
  }

  /* ---- Дождь по маршруту ---- */
  function rainPoints(g, cum, from, minLeft) { const T = cum[cum.length-1], left = T - from; if (!(left > 3)) return []; const n = Math.min(10, Math.max(2, Math.ceil(left / 12))), o = []; let i = 0; for (let k = 1; k <= n; k++) { const a = from + left * k / n; while (i < cum.length - 1 && cum[i] < a) i++; o.push({ km:left * k / n, min:minLeft * k / n, lat:g[i][0], lon:g[i][1] }); } return o; }
  function rainAt(d, ms) { if (!d || !d.hourly) return null; const iso = new Date(ms + (d.utc_offset_seconds || 0) * 1000).toISOString().slice(0, 13) + ':00', i = d.hourly.time.indexOf(iso); if (i < 0) return null; return { p:d.hourly.precipitation_probability[i], mm:d.hourly.precipitation ? d.hourly.precipitation[i] : 0 }; }
  function rainPlan(P, D, now, shift) { return P.map((x, i) => { const t = now + (shift || 0) * 36e5 + x.min * 6e4, r = rainAt(D[i], t); return Object.assign({ t }, x, r || { p:null, mm:0 }); }); }
  const rainMax = L => L.reduce((m, x) => x.p != null && (!m || x.p > m.p) ? x : m, null);
  function rainBest(P, D, now) { const m0 = rainMax(rainPlan(P, D, now, 0)); if (!m0) return null; let b = { h:0, p:m0.p }; for (const h of [1, 2, 3, 4, 5, 6]) { const m = rainMax(rainPlan(P, D, now, h)); if (m && m.p < b.p - 9) b = { h, p:m.p }; } return b.h && m0.p - b.p >= 25 ? b : null; }

  /* ---- Падение: удар → быстрая остановка → лежит неподвижно ---- */
  function crashDetector(o) {
    o = Object.assign({ hit:4.5, hard:8, vmin:20, stop:12000, still:8000, tilt:55 }, o); let hit = null, stillT = 0, vmax = [], lastA = null;
    return { reset() { hit = null; stillT = 0; }, get armed() { return !!hit; },
      feed(t, g, kmh, tilt) { vmax.push([t, kmh]); while (vmax.length && t - vmax[0][0] > 6000) vmax.shift(); const v0 = Math.max(...vmax.map(x => x[1]));
        if (g >= o.hit && v0 >= o.vmin && (!hit || g > hit.g)) { hit = { t, g, v:v0 }; stillT = 0; }
        const shake = lastA === null ? 0 : Math.abs(g - lastA); lastA = g; if (!hit) return null;
        if (kmh > 8) { stillT = 0; if (t - hit.t > o.stop) hit = null; return null; }
        if (shake > 0.35) stillT = 0; else if (!stillT) stillT = t;
        if (stillT && t - stillT >= o.still) { const h = hit; hit = null; if (stillT - h.t > o.stop + 8000) return null; if (tilt >= o.tilt || h.g >= o.hard) return { g:h.g, v:h.v, tilt }; return null; }
        if (t - hit.t > 45000) hit = null; return null; } };
  }

  /* ---- Голос: команды приборки выполняются сами, остальное уходит Claude ----
     Каталог показывается в меню «Голосовые команды»; по id команду можно выключить */
  const VC = [
    { g:'Маршрут', id:'route', n:'Маршрут до места', ex:['Маршрут до Кинтамани', 'Поехали в Чангу'] },
    { g:'Маршрут', id:'via', n:'Заехать по пути', ex:['Заедем в Тегаллаланг', 'Заедем в кафе'] },
    { g:'Маршрут', id:'home', n:'Ехать домой', ex:['Домой', 'Поехали домой'] },
    { g:'Маршрут', id:'homeSet', n:'Запомнить дом', ex:['Запомни дом'] },
    { g:'Маршрут', id:'go', n:'Начать ведение', ex:['В путь'] },
    { g:'Маршрут', id:'next', n:'Следующий поворот', ex:['Что дальше?', 'Куда поворачивать?'] },
    { g:'Маршрут', id:'eta', n:'Сколько ехать', ex:['Сколько осталось?', 'Когда приедем?'] },
    { g:'Маршрут', id:'over', n:'Весь маршрут', ex:['Покажи весь маршрут'] },
    { g:'Маршрут', id:'detour', n:'Объезд участка впереди', ex:['Объезд'] },
    { g:'Маршрут', id:'rtype', n:'Вид маршрута', ex:['Извилистая дорога', 'Быстрая дорога', 'Короткая дорога'] },
    { g:'Маршрут', id:'tolls', n:'Платные дороги', ex:['Без платных', 'Можно платные'] },
    { g:'Маршрут', id:'routeOff', n:'Отменить маршрут', ex:['Отмени маршрут'] },
    { g:'Места', id:'fuel', n:'Заправка', ex:['Заправка', 'Заправка по пути'] },
    { g:'Места', id:'find', n:'Найти рядом', ex:['Найди кафе', 'Найди отель', 'Найди больницу'] },
    { g:'Места', id:'where', n:'Где я', ex:['Где я?'] },
    { g:'Места', id:'mark', n:'Поставить метку', ex:['Поставь метку', 'Запомни место'] },
    { g:'Мотоцикл', id:'range', n:'Запас топлива', ex:['Сколько топлива?', 'Запас хода'] },
    { g:'Мотоцикл', id:'fuelAdd', n:'Записать заправку', ex:['Залил 12 литров', 'Залил 15 с половиной'] },
    { g:'Мотоцикл', id:'svcAsk', n:'Когда ТО', ex:['Когда ТО?', 'Когда менять масло?'] },
    { g:'Мотоцикл', id:'svcDone', n:'Отметить ТО', ex:['Смазал цепь', 'Поменял масло', 'Проверил колодки'] },
    { g:'Поездка', id:'rideStart', n:'Начать поездку', ex:['Начни поездку'] },
    { g:'Поездка', id:'rideStop', n:'Закончить поездку', ex:['Закончи поездку'] },
    { g:'Поездка', id:'dist', n:'Сколько проехал', ex:['Сколько проехал?'] },
    { g:'Поездка', id:'alt', n:'Высота', ex:['Какая высота?'] },
    { g:'Поездка', id:'lean', n:'Максимальный наклон', ex:['Максимальный наклон'] },
    { g:'Поездка', id:'trip0', n:'Сбросить Trip A', ex:['Сбрось трип'] },
    { g:'Погода', id:'rain', n:'Дождь', ex:['Будет дождь?', 'Какая погода?'] },
    { g:'Погода', id:'sun', n:'Закат', ex:['Когда закат?', 'Когда стемнеет?'] },
    { g:'Экран и карта', id:'zoom', n:'Масштаб карты', ex:['Ближе', 'Отдали карту'] },
    { g:'Экран и карта', id:'layer', n:'Слой карты', ex:['Спутник', 'Обычная карта', 'Рельеф'] },
    { g:'Экран и карта', id:'view', n:'Вид приборки', ex:['Круглый вид', 'Классический вид'] },
    { g:'Экран и карта', id:'mode', n:'Офроуд и асфальт', ex:['Офроуд', 'Асфальт'] },
    { g:'Экран и карта', id:'lock', n:'Заблокировать экран', ex:['Заблокируй экран'] },
    { g:'Звук', id:'mus', n:'Музыка', ex:['Включи музыку', 'Пауза', 'Следующая', 'Предыдущая'] },
    { g:'Звук', id:'vol', n:'Громкость голоса приборки', ex:['Громче', 'Тише'] },
    { g:'Звук', id:'repeat', n:'Повторить', ex:['Повтори'] },
    { g:'Безопасность', id:'sos', n:'Отправить SOS', ex:['Отправь SOS'] },
    { g:'Claude', id:'claude', n:'Вопрос Claude', ex:['Клод, что посмотреть рядом?'] } ];
  // Что искать рядом: слова → виды мест на карте
  const PLK = [ [/кафе|кофе|кофейн/, ['cafe'], 'кафе'], [/ресторан|поесть|покушать|еду |еда |варунг/, ['restaurant', 'fast_food', 'cafe'], 'где поесть'], [/отел|гостиниц|ночлег|переночев|гестхаус/, ['hotel', 'guest_house', 'hostel'], 'отель'],
    [/больниц|госпитал|клиник|врач/, ['hospital', 'clinic'], 'больница'], [/аптек/, ['pharmacy'], 'аптека'], [/банкомат|атм|atm/, ['atm', 'bank'], 'банкомат'], [/магазин|супермаркет|минимаркет/, ['supermarket', 'convenience'], 'магазин'],
    [/пляж/, ['beach'], 'пляж'], [/смотров|видов/, ['viewpoint'], 'смотровая'], [/мастерск|ремонт|мотосервис|автосервис|шиномонтаж/, ['motorcycle', 'car_repair'], 'мастерская'], [/полици/, ['police'], 'полиция'], [/достопримечат/, ['attraction', 'viewpoint'], 'достопримечательность'] ];
  const plKind = t => { const x = PLK.find(p => p[0].test(t + ' ')); return x ? { kinds:x[1], name:x[2] } : null; };
  const SVW = [ [/звезд|(замен|поменял|новая|новую).* цеп/, 'cset'], [/цеп/, 'chain'], [/масл/, 'oil'], [/колодк/, 'pads'], [/шин|резин|давлени/, 'tires'], [/воздушн|фильтр/, 'air'], [/свеч/, 'plug'], [/клапан/, 'valve'], [/тормозн/, 'brake'], [/антифриз|охлажда/, 'cool'] ];
  const NUM = { 'один':1, 'два':2, 'три':3, 'четыре':4, 'пять':5, 'шесть':6, 'семь':7, 'восемь':8, 'девять':9, 'десять':10, 'одиннадцать':11, 'двенадцать':12, 'тринадцать':13, 'четырнадцать':14, 'пятнадцать':15, 'шестнадцать':16, 'семнадцать':17, 'восемнадцать':18, 'девятнадцать':19, 'двадцать':20, 'тридцать':30 };
  function litres(t) {   // «12», «12,5», «15 с половиной», «двадцать два», «полтора»
    if (/ полтора /.test(t)) return 1.5; const half = / с половиной/.test(t) ? 0.5 : 0; const m = t.match(/ (\d+)(?:[.,](\d+))? /);
    if (m) { const m2 = t.match(/ (\d+) (\d) /); return parseFloat(m[1] + '.' + (m[2] || (m2 && !half ? m2[2] : '0'))) + (m[2] ? 0 : half); }
    let s = 0; t.trim().split(' ').forEach(w => { s += NUM[w] || 0; }); return s ? s + half : null;
  }
  function voiceCmd(s) {
    const t = ' ' + String(s || '').toLowerCase().replace(/ё/g, 'е').replace(/(\d)[.,](\d)/g, '$1~$2').replace(/[.,!?«»"]/g, ' ').replace(/~/g, '.').replace(/\s+/g, ' ').trim() + ' ', has = r => r.test(t); let m, k;
    if (has(/^ (клод|клауд|claude|спроси|скажи клод)/)) return { c:'claude', q:t.replace(/^ (клод|клауд|claude|спроси( у)? клода?|спроси|скажи клоду?)\s*/, '').trim() };
    if (has(/ (sos|сос|эс о эс|помогите|на помощь) /) && !has(/ не /)) return { c:'sos' };
    if (has(/ (залил|заправил|заправился|залито|долил) /)) { const l = litres(t); if (l) return { c:'fuelAdd', l }; }
    // ТО раньше остального: «поменял масло», «когда менять масло»
    k = SVW.find(x => x[0].test(t));
    if (k && has(/ (смазал|поменял|заменил|проверил|сделал|подтянул|натянул|почистил|долил)\S* /)) return { c:'svcDone', id:k[1] };
    if (has(/когда.* (то|техобслуживани\S*|менять|смаз\S*|сервис) /)) return { c:'svcAsk', id:k ? k[1] : null };
    if (has(/ (отмени|убери|сбрось|закончи|останови) (маршрут|навигаци)/)) return { c:'routeOff' };
    if (has(/ (сбрось|обнули|сброс) (trip|трип|пробег|счетчик)/)) return { c:'trip0' };
    if (has(/ (запомни|сохрани) (это )?(место )?(как |что здесь |здесь )?дом/)) return { c:'homeSet' };
    if (has(/^ (поехали |едем |вези |маршрут |веди )?(меня )?домой /)) return { c:'home' };
    if (has(/ (весь маршрут|обзор маршрута|маршрут целиком)/)) return { c:'over' };
    if (has(/ (объезд|объедь|объехать|объедем|в объезд)/)) return { c:'detour' };
    if (has(/(без платн|избегай платн)/)) return { c:'tolls', v:'avoid' };
    if (has(/(можно|разреши|включи) платн/)) return { c:'tolls', v:'auto' };
    if ((m = t.match(/ (извилист|быстр|коротк)\S* (дорог|маршрут|путь)/))) return { c:'rtype', v:{ 'извилист':'twisty', 'быстр':'fast', 'коротк':'short' }[m[1]] };
    if (has(/(что|куда) дальше|куда (поворачивать|поворачиваем|ехать|едем)|следующий поворот|сколько до поворота/)) return { c:'next' };
    if (has(/ где (я|мы) /)) return { c:'where' };
    if (has(/ (заправк|азс|бензоколонк|заправиться)/) && !has(/сколько/)) return { c:'fuel', via:has(/по пути|по дороге|заедем|добав/) };
    if (has(/ (метк|запомни место|отметь место|mark )/)) return { c:'mark' };
    if (has(/сколько.*(проехал|накатал|намотал)/)) return { c:'dist' };
    if (has(/сколько.*(топлив|бензин|проед|хвати|запас)|запас хода|на сколько хватит/)) return { c:'range' };
    if (has(/(когда|во сколько).*(приед|прибуд|будем)|сколько (осталось|еще|ехать)/)) return { c:'eta' };
    if (has(/ высот/)) return { c:'alt' };
    if (has(/ наклон/)) return { c:'lean' };
    if (has(/дожд|погод/)) return { c:'rain' };
    if (has(/закат|стемнеет/)) return { c:'sun' };
    if (has(/ (пауза|останови музык|выключи музык|стоп музык)/)) return { c:'mus', k:'pause' };
    if (has(/ (кругл\S+|другой|классическ\S+) (вид|карт\S*|режим)|(переключи|смени) (вид|режим)/)) return { c:'view', to:has(/кругл/) ? 'oem' : has(/классич/) ? 'classic' : null };
    if (has(/ (офроуд|оффроуд|off-?road|бездорожье|грунтовк\S*) /)) return { c:'mode', v:'off' };
    if (has(/ (асфальт|онроуд|on-?road) /)) return { c:'mode', v:'on' };
    if (has(/(заблокируй|блокировк)/)) return { c:'lock' };
    if (has(/ (спутник|со спутника)/)) return { c:'layer', v:'sat' };
    if (has(/ рельеф/)) return { c:'layer', v:'topo' };
    if (has(/(обычн\S*|простая|темн\S*) карт|^ (схема|карта) $/)) return { c:'layer', v:'map' };
    if (has(/ (отдали|подальше|уменьши карту|мельче)/)) return { c:'zoom', d:-1 };
    if (has(/ (ближе|поближе|приблизь|увеличь карту|крупнее)/)) return { c:'zoom', d:1 };
    if (has(/ (следующ|дальше|переключи (песн|трек|музык))/)) return { c:'mus', k:'next' };
    if (has(/ (предыдущ|верни (песн|трек))/)) return { c:'mus', k:'prev' };
    if (has(/ (включи|продолжи) музык/)) return { c:'mus', k:'play' };
    if (has(/ (громче|погромче)/)) return { c:'vol', d:1 };
    if (has(/ (тише|потише)/)) return { c:'vol', d:-1 };
    if (has(/ (повтори|что ты сказал|еще раз)/)) return { c:'repeat' };
    if (has(/ (заверши|закончи|останови) поездку/)) return { c:'rideStop' };
    if (has(/ (начни|начать|старт) поездк/)) return { c:'rideStart' };
    if (has(/^ (в путь|поехали|погнали|начни маршрут|стартуем) $/)) return { c:'go' };
    if ((m = t.match(/ (?:заедем|заехать|заскочим|добавь точку|добавь остановку|через)(?: по пути)?(?: до| в| во| на| к)? (.{2,}?)(?: по пути)? $/))) return { c:'via', q:m[1].trim(), kind:plKind(m[1]) };
    if ((m = t.match(/^ (?:найди|найти|поищи|покажи|где)(?: мне)?(?: ближайш\S+| рядом)? (.{3,}?)(?: рядом| поблизости)? $/))) { const kd = plKind(m[1]); if (kd) return { c:'find', q:m[1].trim(), kind:kd }; if (has(/^ (найди|найти|поищи)/)) return { c:'find', q:m[1].trim(), kind:null }; }
    if ((m = t.match(/^ (?:поехали|едем|маршрут|проложи маршрут|построй маршрут|веди|вези|навигация|навигатор)(?: меня)?(?: до| в| во| на| к)? (.{2,}) $/))) return { c:'route', q:m[1].trim(), kind:plKind(m[1]) };
    return null;
  }
  const isCancel = s => / (отмена|отмени|отменить|отбой|стоп|не надо|нет|все хорошо|я в порядке|cancel) /.test(' ' + String(s || '').toLowerCase().replace(/ё/g, 'е').replace(/[.,!?]/g, ' ').replace(/\s+/g, ' ') + ' ');
  root.Core = { hav, leanDeg, upTracker, gyroBias, peakHold, ridesKm, kmSince, fuelState, tboxPick, drop, mergeDel, mergeList, noKeys, SVC, svcList, svcTop, svcMerge, onRoute, rainPoints, rainAt, rainPlan, rainMax, rainBest, crashDetector, voiceCmd, VC, isCancel };
  if (typeof module !== 'undefined' && module.exports) module.exports = root.Core;
})(typeof self !== 'undefined' ? self : globalThis);
