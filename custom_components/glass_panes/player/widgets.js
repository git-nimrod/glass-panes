// One renderer per widget type. Each is `function (ctx)`; it draws into ctx.root and asks the engine to call it
// again when data changes:
//   ctx.opts / ctx.style / ctx.slots   the widget's options, style, and bound entities
//   ctx.data                           the data client (HAClient or MockClient)
//   ctx.time                           time helpers for the display's timezone
//   ctx.refresh(fn, ids, ms)           run fn now, again whenever one of `ids` changes, and every `ms`
//   ctx.every(ms, fn)                  run fn now and every `ms`
//   ctx.onDestroy(fn)                  cleanup when the pane is replaced
// Nothing here knows any entity ID. Everything comes from ctx.slots.

import { checkInWindow, checkProblem, checkWindow, clockOf, pickStyleRule } from './conditions.js';
import { COND, clear, colorCss, dividerCss, tileCss, el, FULL_MONTHS, isBad, makeTime, MONTHS, num, okState, seeded, strictNumber, unitOf } from './util.js';
import { describe, tableCell } from './format.js';
import { chosenIcon, iconNode, loadIcon } from './icons.js';

const pad = (n) => (n < 10 ? '0' : '') + n;
const asList = (v) => (Array.isArray(v) ? v : v ? [v] : []);

function setText(node, text) {
  if (node.textContent !== text) node.textContent = text;
}

// ---------------------------------------------------------------- plain widgets

// ---- time zones: a clock or a date can show another place than the display's own zone (option `timezone`, an IANA name such as America/Chicago)
const zoneCache = new Map();

/** True for a name Intl knows as a time zone. (An empty or odd value is simply "not set": the display's own zone is used.) */
export function validZone(tz) {
  if (typeof tz !== 'string' || !tz.trim()) return false;
  try { new Intl.DateTimeFormat('en-US', { timeZone: tz.trim() }); return true; } catch (e) { return false; }
}

// the time helper a widget uses: its own zone when it names a good one, otherwise the display's
function zoneTime(ctx, tz) {
  if (!validZone(tz)) return ctx.time;
  const name = tz.trim();
  if (!zoneCache.has(name)) zoneCache.set(name, makeTime(name));
  return zoneCache.get(name);
}

/** Hand angles in degrees clockwise from 12 o'clock, for a time given as { h, mi, s }. The hour hand creeps with the minutes. */
export function clockAngles(p) {
  return { hour: ((p.h % 12) + p.mi / 60 + p.s / 3600) * 30, minute: (p.mi + p.s / 60) * 6, second: p.s * 6 };
}

// ---------------------------------------------------------------- clock

/** A digital time's pieces { h, m, s, ap } ('' when not shown). */
export function clockPieces(p, o) {
  const h = o.format === '24h' ? pad(p.h) : String(p.h % 12 || 12);
  return { h, m: pad(p.mi), s: o.show_seconds ? pad(p.s) : '', ap: o.format !== '24h' && o.hide_meridiem === false ? (p.h < 12 ? 'AM' : 'PM') : '' };
}
export const clockLine = (pc) => pc.h + ':' + pc.m + (pc.s ? ':' + pc.s : '') + (pc.ap ? ' ' + pc.ap : '');

// fun.js widgets load only when a pane uses one
let funModule = null;
const fun = (name) => (ctx) => ctx.refresh(() => (funModule = funModule || import('./fun.js')).then((m) => { if (ctx.root.parentNode) m[name](ctx, { zoneTime, clockPieces, clockLine, clockAngles }); }), [], 0);
const stackedClock = fun('stackedClock'), sidewaysClock = fun('sidewaysClock'), twoLineClock = fun('twoLineClock');
const roundClock = (ctx) => ctx.refresh(() => import('./clockface.js').then((m) => { if (ctx.root.parentNode) m.roundClock(ctx, { zoneTime, clockAngles }); }), [], 0);   // analog, alarm, bars
export const FUN = ['sparkles', 'radar', 'ascii_art', 'petals', 'art_pond', 'weather_particles'];   // widget types drawn by fun.js
export const LAZY = { moon: './sky.js', flights: './flights.js', countdown: './timebits.js', ha_dashboard: './dashboard.js', camera: './camera.js', todo_list: './notes.js' };   // widget types drawn by their own module, loaded when used
const lazyMods = {};

const timebits = () => import('./timebits.js');
function clock(ctx) {
  const o = ctx.opts, time = zoneTime(ctx, o.timezone);
  const tb = (f) => timebits().then((m) => { if (ctx.alive()) f(m); });
  if (o.second_timezone && !ctx.inner) return tb((m) => m.secondZone(ctx, clock));
  if (o.style === 'words') return tb((m) => m.wordClock(ctx, time));
  if (['analog', 'alarm', 'bars'].includes(o.style)) { roundClock(ctx); return; }   // fun.js
  if (o.style === 'flip') return tb(() => import('./flip.js').then((f) => f.flipClock(ctx, time)));
  if (o.orientation === 'stacked') { stackedClock(ctx); return; }
  if (o.orientation === 'sideways') { sidewaysClock(ctx); return; }
  if (o.plain_line) { twoLineClock(ctx); return; }
  ctx.root.style.whiteSpace = 'nowrap';   // a clock never wraps
  ctx.every(o.show_seconds ? 1000 : 5000, () => setText(ctx.root, clockLine(clockPieces(time.parts(new Date()), o))));
}


// one line, shrunk until it fits (Text fit: shrink, every Date)
const oneLine = (ctx) => () => {
  const r = ctx.root, st = r.style;
  let size = ctx.style.size || 32;
  st.whiteSpace = 'nowrap'; st.fontSize = size + 'px';
  while (r.scrollWidth > r.clientWidth + 1 && size > 8) st.fontSize = --size + 'px';
};

function date(ctx) {
  const o = ctx.opts, time = zoneTime(ctx, o.timezone);
  if (o.cards && o.cards !== 'none') { import('./flip.js').then((m) => { if (ctx.alive()) m.flipDate(ctx, time); }); return; }
  const tick = () => {
    const p = time.parts(new Date(Date.now() + (o.day_offset || 0) * 86400000));
    // the original format needs nothing more; any other format, or a week number, loads timebits.js first
    const t = (o.prefix || '') + (tb ? tb.dateText(p, o.format) + (o.show_week && o.show_week !== 'none' ? '  ·  ' + tb.weekText(p, o.show_week) : '') : p.wd + ', ' + MONTHS[p.mo - 1] + ' ' + p.d);
    if (t === shown) return;
    shown = t;
    setText(ctx.root, t);
    fit();
  };
  let shown = '', tb = null;
  const fit = oneLine(ctx);
  if (document.fonts && document.fonts.ready) document.fonts.ready.then(fit);
  if ((o.format && o.format !== 'weekday_month_day') || (o.show_week && o.show_week !== 'none')) return timebits().then((m) => { tb = m; if (ctx.alive()) ctx.every(30000, tick); });
  ctx.every(30000, tick);
}

function text(ctx) {
  setText(ctx.root, ctx.opts.text || '');
  if (ctx.opts.fit !== 'shrink') return;
  const fit = oneLine(ctx);
  fit();
  if (document.fonts && document.fonts.ready) document.fonts.ready.then(fit);
}

// A picture comes from the media library (options.media, an id) or, in older panes, from a file name in the assets folder.
function image(ctx) {
  const o = ctx.opts;
  if (!o.media && !o.asset && ctx.slots && ctx.slots.entity) { entityPicture(ctx); return; }
  if (!o.media && !o.asset) return;
  const img = el('img');
  img.alt = '';
  img.style.cssText = 'width:100%;height:100%;object-fit:' + (o.fit || 'contain');
  const show = (src) => { if (src && ctx.root.isConnected) { img.src = src; ctx.root.appendChild(img); } };
  if (!o.media) { img.onerror = () => { img.style.visibility = 'hidden'; }; show(ctx.assetBase + o.asset); return; }
  // An uploaded picture's signed link dies when Home Assistant restarts (new signing key) and after 7 days. Ask for a fresh one when
  // it fails (at most once a minute), when the connection to Home Assistant is re-made, and every 6 hours.
  const load = (fresh) => Promise.resolve(ctx.data.mediaUrl && ctx.data.mediaUrl(o.media, fresh)).then(show).catch(() => {});
  let lastTry = 0, gen = ctx.data.generation;
  img.onerror = () => {
    img.style.visibility = 'hidden';
    if (Date.now() - lastTry > 60000) { lastTry = Date.now(); load(true); }
  };
  img.onload = () => { img.style.visibility = ''; };
  load(false);
  ctx.every(30000, () => { if (ctx.data.generation !== gen) { gen = ctx.data.generation; load(true); } });
  ctx.every(6 * 3600000, () => load(true));
}

// The picture of an image or camera entity (a Local File camera that an automation points at different files, a doorbell snapshot, a
// weather radar image ...). The integration shrinks it to the widget's size first, so a large picture cannot overload the mirror.
// A camera is asked again every `refresh_s` seconds (default 10); an image entity whenever its state changes (and every 5 minutes).
function entityPicture(ctx) {
  const o = ctx.opts, entity = ctx.slots.entity;
  const w = Math.round(ctx.w || 1080), h = Math.round(ctx.h || 1080), isCamera = String(entity).startsWith('camera.');
  const img = el('img');
  img.alt = '';
  img.style.cssText = 'display:block;width:100%;height:100%;object-fit:' + (o.fit || 'contain');      // block: an inline picture leaves a few pixels under it
  let current = null;
  const forget = (u) => { if (u && u.startsWith('blob:')) URL.revokeObjectURL(u); };
  ctx.onDestroy(() => forget(current));
  const render = async () => {
    const src = await ctx.data.picture(entity, w, h);
    if (!src || !ctx.root.isConnected) return;
    const old = current;
    current = src;
    img.src = src;
    if (!img.isConnected) ctx.root.appendChild(img);
    forget(old);
  };
  const seconds = Number(o.refresh_s);
  const every = seconds > 0 ? Math.max(2, seconds) : isCamera ? 10 : 300;
  ctx.refresh(render, [entity], every * 1000);
}

// Which photos come next. Every photo once before any repeats (shuffled, or in file-name order), and a new round never starts with
// the photo that just finished the last one. `last` is the index shown last (-1 for none).
export function slideOrder(count, shuffle, last) {
  const order = Array.from({ length: count }, (_, i) => i);
  if (shuffle) for (let i = count - 1; i > 0; i--) { const j = Math.floor(Math.random() * (i + 1)); [order[i], order[j]] = [order[j], order[i]]; }
  if (count > 1 && order[0] === last) [order[0], order[1]] = [order[1], order[0]];
  return order;
}

// A photo slideshow from a Home Assistant media folder. The integration lists the folder and hands out copies already shrunk to this
// widget's size; the page keeps only two pictures in memory (the one showing and the one coming) however big the folder is.
function slideshow(ctx) {
  const o = ctx.opts;
  if (!o.folder) return;
  const fit = o.fit === 'cover' ? 'cover' : 'contain', fade = o.fade !== false;
  const seconds = Math.min(Math.max(Number(o.interval_s) || 60, 5), 86400);
  const w = Math.round(ctx.w || 1080), h = Math.round(ctx.h || 1920);
  ctx.root.style.overflow = 'hidden';
  const layers = [0, 1].map(() => {
    const i = el('img');
    i.alt = '';
    i.style.cssText = 'position:absolute;left:0;top:0;width:100%;height:100%;opacity:0;object-fit:' + fit + (fade ? ';transition:opacity 1.2s ease' : '');
    ctx.root.appendChild(i);
    return i;
  });
  const note = el('div', 'gp-dim');
  const say = (text) => { if (text) { note.textContent = text; if (!note.isConnected) ctx.root.appendChild(note); } else if (note.isConnected) note.remove(); };
  let items = [], order = [], pos = 0, front = -1, last = -1, busy = false, errors = 0, retry = null, gen = ctx.data.generation;
  ctx.onDestroy(() => clearTimeout(retry));

  const relist = async () => {
    const r = await ctx.data.slideshowItems(o.folder, w, h, o.photo || undefined);
    if (!ctx.root.isConnected) return;
    const changed = r.items.length !== items.length;
    items = r.items;
    if (changed || !order.length) { order = slideOrder(items.length, o.shuffle !== false, last); pos = 0; }
    say(r.problem === 'folder_not_found' ? 'Folder not found' : r.problem === 'photo_not_found' ? 'Photo not found' : r.problem ? 'Photos unavailable' : !items.length ? 'No photos in this folder' : '');
  };

  const next = (again) => {
    if (busy || !items.length || !ctx.root.isConnected) return;
    if (items.length === 1 && front >= 0 && again !== true) return;          // one photo: nothing to change to (it is not loaded twice)
    if (pos >= order.length) { order = slideOrder(items.length, o.shuffle !== false, last); pos = 0; }
    const idx = order[pos++], target = front < 0 ? 0 : 1 - front, layer = layers[target];
    busy = true;
    layer.onerror = () => {
      busy = false;
      if (++errors < 3) { next(true); return; }
      // three bad pictures in a row: the addresses may have expired (or Home Assistant restarted), so ask for new ones, slowly
      errors = 0;
      clearTimeout(retry);
      retry = setTimeout(() => relist().then(() => next(true)).catch(() => {}), 60000);
    };
    layer.onload = () => {
      layer.onload = layer.onerror = null;
      const old = front < 0 ? null : layers[front];
      layer.style.opacity = '1';
      if (old) {
        old.style.opacity = '0';
        setTimeout(() => { if (ctx.root.isConnected && old !== layers[front]) old.removeAttribute('src'); }, fade ? 1500 : 0);   // let go of the old picture
      }
      front = target; last = idx; busy = false; errors = 0;
    };
    layer.src = items[idx];
  };

  relist().then(() => next(true)).catch(() => {});
  ctx.every(seconds * 1000, () => next());
  ctx.every(30 * 60000, () => relist());
  ctx.every(30000, () => { if (ctx.data.generation !== gen) { gen = ctx.data.generation; relist().then(() => { if (front < 0) next(); }).catch(() => {}); } });
}

// An icon from the bundled library (icons.js). With no `icon` option it shows the bound entity's own icon. A style rule may swap the icon
// (and the size) while its condition holds.
function iconWidget(ctx) {
  const o = ctx.opts, entity = ctx.slots.entity;
  let ruleIcon = '', key = '';
  const render = async () => {
    const st = entity ? await ctx.data.state(entity) : null;
    const d = await loadIcon(chosenIcon(ruleIcon, o.icon || (entity ? 'auto' : ''), st));
    const size = parseFloat(ctx.root.style.fontSize) || ctx.style.size || 48;      // the root's size follows a style rule
    clear(ctx.root);
    if (d) ctx.root.appendChild(iconNode(d, size));
  };
  ctx.onStyle((style) => {
    const next = (style.icon || '') + '|' + (style.size || '');
    if (next === key) return;
    key = next; ruleIcon = style.icon || '';
    render();
  });
  ctx.refresh(render, [entity], 0);
}

// A table: each bound entity is a row; each column shows its name, its state, one attribute, or fixed text, formatted as you choose.
// A column's style rules (colour, weight, size, opacity, icon) look at the cell's own value, so one column can turn red when it is late.
function table(ctx) {
  const o = ctx.opts, ids = asList(ctx.slots.rows), cols = o.columns || [], S = ctx.style.size || 28;
  const render = async () => {
    const states = await Promise.all(ids.slice(0, o.max_rows || 8).map((id) => ctx.data.state(id)));
    // every cell once: its text, and the style rule (if any) that its value triggers
    const cells = states.map((st, r) => cols.map((c) => {
      const { text, raw } = tableCell(c, st, ids[r], { time: ctx.time });
      return { text, rule: pickStyleRule(c.style_rules, { state: raw === undefined ? '' : String(raw) }) };
    }));
    const wanted = new Set(cells.flat().map((x) => x.rule && x.rule.style.icon).filter(Boolean));
    const loaded = new Map(await Promise.all([...wanted].map(async (n) => [n, await loadIcon(n)])));
    clear(ctx.root);
    const grid = el('div', 'gp-table');
    grid.style.cssText = 'display:grid;grid-template-columns:' + cols.map(() => 'auto').join(' ') + ';column-gap:' + Math.round(S * 0.9) + 'px;row-gap:' + Math.round(S * 0.3) + 'px;align-items:baseline';
    const put = (text, c, extra) => {
      const cell = el('div', 'gp-ellip', text);
      cell.style.textAlign = c.align || 'left';
      if (extra) extra(cell);
      grid.appendChild(cell);
      return cell;
    };
    if (o.show_header !== false && cols.some((c) => c.header)) {
      cols.forEach((c) => put(c.header || '', c, (cell) => { cell.classList.add('gp-dim'); cell.style.fontSize = Math.round(S * 0.7) + 'px'; cell.style.textTransform = 'uppercase'; cell.style.letterSpacing = '1px'; }));
    }
    cells.forEach((row) => row.forEach(({ text, rule }, i) => {
      const c = cols[i];
      put(text, c, (cell) => {
        const s = rule ? rule.style : {};
        if (s.color) cell.style.color = COLORS_CSS[s.color] || s.color;
        if (s.weight) cell.style.fontWeight = s.weight;
        if (s.size) cell.style.fontSize = s.size + 'px';
        if (s.opacity != null) cell.style.opacity = s.opacity;
        const d = s.icon ? loaded.get(s.icon) : null;
        if (d) { const ic = iconNode(d, Math.round((s.size || S) * 0.8)); ic.style.marginRight = Math.round(S * 0.15) + 'px'; cell.insertBefore(ic, cell.firstChild); }
      });
    }));
    ctx.root.appendChild(grid);
  };
  ctx.refresh(render, ids, 0);
}

const COLORS_CSS = { fg: 'var(--gp-fg)', dim: 'var(--gp-dim)', faint: 'var(--gp-faint)', accent: 'var(--gp-accent)', warn: 'var(--gp-warn)', good: 'var(--gp-good)', bad: 'var(--gp-bad)' };

function divider(ctx) {
  const css = dividerCss(ctx.opts);
  if (css.fill) { const fill = el('div'); fill.style.cssText = css.fill; ctx.root.appendChild(fill); }      // a box's soft fill sits under its outline
  const line = el('div');
  line.style.cssText = css.line;
  ctx.root.appendChild(line);
}

// Looping video: a <video>, or inside a kiosk that lists `video` the kiosk plays it natively on top (the mirror's Firefox cannot decode it).
function video(ctx) {
  const o = ctx.opts;
  kioskCan(ctx, 'video').then((native) => {
    if (!ctx.alive()) return;
    if (!o.media) { playVideo(ctx, (o.sources || []).map((s) => new URL(ctx.assetBase + s, location.href).href), null, native); return; }
    // the uploaded video's signed link dies on a Home Assistant restart and after 7 days, so playVideo can ask for a fresh one
    const fresh = () => Promise.resolve(ctx.data.mediaUrl && ctx.data.mediaUrl(o.media, true)).then((url) => (url ? [new URL(url, location.href).href] : null));
    Promise.resolve(ctx.data.mediaUrl && ctx.data.mediaUrl(o.media))
      .then((url) => { if (url && ctx.root.isConnected) playVideo(ctx, [new URL(url, location.href).href], fresh, native); })
      .catch(() => {});
  });
}

// The kiosk's /status `capabilities` (kiosk API), read once, only when needed. No list = the older Android app (native video).
let kioskCaps = null;
// strict: an app that sends no list (older than any camera support) counts as not having it
export function kioskCan(ctx, what, strict) {
  if (!ctx.kiosk) return Promise.resolve(false);
  if (!kioskCaps) {
    kioskCaps = fetch(ctx.appUrl + '/status', { mode: 'cors' }).then((r) => r.json())
      .then((st) => (Array.isArray(st.capabilities) ? st.capabilities : null)).catch(() => null);
  }
  return kioskCaps.then((caps) => (caps ? caps.includes(what) : !strict));
}

// `fresh` (optional) fetches new addresses when the old ones stop working. Retries back off from 30 s to 10 min, so a dead link is
// never hammered (each failed try would count as a failed login in Home Assistant).
function playVideo(ctx, srcs, fresh, native) {
  if (!srcs.length) return;
  if (!native) {
    const v = el('video');
    v.muted = true; v.loop = true; v.autoplay = true; v.playsInline = true;
    v.style.cssText = 'width:100%;height:100%;object-fit:cover;background:#000';
    let i = 0, wait = 30000, nextTry = 0;
    v.onerror = () => {
      if (srcs.length > 1 && i < srcs.length - 1) { i++; v.src = srcs[i]; return; }
      if (Date.now() < nextTry) return;
      nextTry = Date.now() + wait; wait = Math.min(wait * 2, 600000);
      setTimeout(() => {
        if (!ctx.root.isConnected) return;
        Promise.resolve(fresh ? fresh() : null).then((list) => { if (list && list.length) srcs = list; i = 0; v.src = srcs[0]; v.play().catch(() => {}); }).catch(() => {});
      }, wait);
    };
    v.onplaying = () => { wait = 30000; };
    v.src = srcs[0];
    ctx.root.appendChild(v);
    v.play().catch(() => {});
    return;
  }
  const call = (path) => fetch(ctx.appUrl + path, { mode: 'cors' }).then((r) => r.json());
  let idx = 0, since = Date.now(), tries = 0, gen = ctx.data.generation;
  const start = () => { since = Date.now(); call('/video/start?url=' + encodeURIComponent(srcs[idx])).catch(() => {}); };
  const renew = () => Promise.resolve(fresh ? fresh() : null).then((list) => { if (list && list.length) { srcs = list; idx = 0; } start(); }).catch(() => {});
  start();
  ctx.every(2000, () => {
    // Home Assistant came back after a drop: its old links may be dead, so hand the app a fresh one
    if (fresh && ctx.data.generation !== gen && gen !== undefined) { gen = ctx.data.generation; renew(); return; }
    gen = ctx.data.generation;
    call('/status').then((st) => {
      const v = st.video;
      if (/^error/.test(v) && idx < srcs.length - 1) { idx++; start(); }
      else if (v === 'starting' && Date.now() - since > 12000) { idx = (idx + 1) % srcs.length; start(); }
      else if (v === 'stopped' || /^error/.test(v)) { if (++tries % 15 === 0) renew(); }      // every 30 s: try again with a fresh link
    }).catch(() => {});
  });
  ctx.onDestroy(() => { call('/video/stop').catch(() => {}); });
}

function message(ctx) {
  const o = ctx.opts, entity = ctx.slots.entity;
  let out = ctx.root;
  if (o.look === 'bubble' || o.look === 'thought') {     // its CSS loads only here
    import('./bubble.js').then((m) => m.ensureCss(ctx.root)).catch(() => {});
    out = el('div', 'gp-bubble ' + (o.look === 'bubble' ? 'gp-say' : 'gp-think') + ' gp-tail-' + (o.tail || 'left'));
    if (o.bubble_color) out.style.setProperty('--gp-bubble', o.bubble_color);
    ctx.root.appendChild(out);
  }
  const render = async () => {
    let t = '';
    if (entity) {
      const s = await ctx.data.state(entity);
      if (okState(s)) t = String(s.state);
    }
    if (!t && o.lines && o.lines.length) {
      const rnd = seeded(Math.floor(Date.now() / ((o.rotate_minutes || 30) * 60000)));
      rnd();
      t = o.lines[Math.floor(rnd() * o.lines.length)];
    }
    setText(out, t ? (o.prefix || '') + t + (o.suffix || '') : '');
  };
  ctx.refresh(render, entity ? [entity] : [], 30000);
}

// ---------------------------------------------------------------- entity widgets

function entityValue(ctx) {
  const o = ctx.opts, entity = ctx.slots.entity, S = ctx.style.size || 32;
  let ruleIcon = '', ruleColor = '';
  const look = o.look === 'tile' || o.look === 'chip' ? o.look : 'plain';
  // a camera or image entity is a picture: its state ("idle", a timestamp) means nothing on a mirror, so show what it shows instead.
  // Panes made before the Image widget took entities used this widget for cameras; they now show the picture without any change.
  if (/^(camera|image)\./.test(String(entity || ''))) { entityPicture(ctx); return; }
  const render = async () => {
    if (!entity) { clear(ctx.root); return; }
    const s = await ctx.data.state(entity);
    // an icon beside the value: a name, or "auto" for the entity's own. A tile or a chip shows the entity's own icon unless told not to.
    const wantIcon = look === 'plain' ? (o.icon || ruleIcon) : o.show_icon !== false;
    const iconD = wantIcon ? await loadIcon(chosenIcon(ruleIcon, o.icon || (look === 'plain' ? '' : 'auto'), s)) : null;
    clear(ctx.root);
    let v = '-', unit = '';
    if (okState(s)) {
      // the state, or one of its attributes (a thermostat's target temperature, a cover's position, the sun's next rising ...)
      const a = s.attributes || {}, raw = o.attribute ? a[o.attribute] : s.state;
      const shown = describe(raw, {
        domain: String(entity).split('.')[0], deviceClass: o.attribute ? null : a.device_class, format: o.format, decimals: o.decimals,
        thousands: o.thousands_separator, rawState: o.raw_state, durationUnit: o.duration_unit, time: ctx.time,
      });
      v = shown.text;
      // the entity's own unit belongs to its state, so an attribute only gets the unit you typed
      if (!isNaN(shown.n)) unit = o.unit != null ? o.unit : o.attribute ? '' : unitOf(s);
      else if (o.unit) unit = o.unit;
    }
    if (look !== 'plain') {
      // The icon takes the widget's colour (a style rule can turn it red); the words stay the theme's own text colours.
      const tint = colorCss(ruleColor || ctx.style.color || '', 'var(--gp-accent)');
      const css = tileCss(look, S, o.radius);
      const name = o.label || (s && s.attributes && s.attributes.friendly_name) || '';
      const layer = (text) => { const e = el('div'); e.style.cssText = text; return e; };
      const card = layer(css.box);
      card.appendChild(layer(css.fill));
      if (iconD) {
        const badge = layer(css.badge + ';color:' + tint);
        if (css.badgeFill) badge.appendChild(layer(css.badgeFill));
        const ic = iconNode(iconD, css.iconSize); ic.style.position = 'relative';
        badge.appendChild(ic); card.appendChild(badge);
      }
      const texts = layer(css.texts);
      const showName = look === 'tile' ? o.show_label !== false : o.show_label === true;
      if (showName && name) { const nm = el('div', 'gp-ellip', name); nm.style.cssText = css.name; texts.appendChild(nm); }
      const val = el('div', 'gp-ellip', v + (unit ? (/^[%°]/.test(unit) ? '' : ' ') + unit : '')); val.style.cssText = css.value;
      texts.appendChild(val);
      card.appendChild(texts);
      if (look === 'chip') { ctx.root.style.display = 'flex'; ctx.root.style.alignItems = 'center'; ctx.root.style.justifyContent = { center: 'center', right: 'flex-end' }[ctx.root.dataset.align] || 'flex-start'; }
      ctx.root.appendChild(card);
      return;
    }
    const line = el('div', 'gp-ellip', v);
    line.style.lineHeight = '1.05';
    if (iconD) { const ic = iconNode(iconD, Math.round(S * 0.8)); ic.style.marginRight = Math.round(S * 0.15) + 'px'; line.insertBefore(ic, line.firstChild); }
    if (unit) { const u = el('span', 'gp-unit', unit); u.style.fontSize = Math.round(S * 0.36) + 'px'; line.appendChild(u); }
    ctx.root.appendChild(line);
    if (o.show_label !== false) {
      const name = o.label || (s && s.attributes && s.attributes.friendly_name) || '';
      if (name) {
        const l = el('div', 'gp-label gp-ellip', name);
        l.style.fontSize = Math.max(11, Math.round(S * 0.3)) + 'px';
        ctx.root.appendChild(l);
      }
    }
  };
  ctx.onStyle((style) => {
    const icon = style.icon || '', color = look === 'plain' ? '' : (style.color || '');          // a tile's icon follows the colour a rule sets
    if (icon !== ruleIcon || color !== ruleColor) { ruleIcon = icon; ruleColor = color; render(); }
  });
  ctx.refresh(render, [entity], 0);
}

// Picks today's (or tomorrow's) high / low / condition out of a forecast list. Handles both forecast types Home Assistant has.
function pickForecast(list, offset, time) {
  const from = time.dayStart(offset), to = time.dayStart(offset + 1);
  const inDay = list.filter((f) => { const d = new Date(f.datetime); return d >= from && d < to; });
  const twice = list.some((f) => 'is_daytime' in f);
  if (twice) {
    let day = inDay.find((f) => f.is_daytime);
    const night = inDay.find((f) => !f.is_daytime);
    if (!day && offset === 0) day = list.find((f) => f.is_daytime);     // evening: the next daytime period, like the old page
    return { hi: day ? day.temperature : null, lo: night ? night.temperature : null, cond: day ? day.condition : night ? night.condition : null };
  }
  const f = inDay[0];
  return f ? { hi: f.temperature, lo: f.templow, cond: f.condition } : { hi: null, lo: null, cond: null };
}

function weather(ctx) {
  const o = ctx.opts, entity = ctx.slots.weather, S = ctx.style.size || 32, offset = o.day_offset || 0;
  const show = new Set(o.show || ['temperature', 'condition', 'high_low']);
  let fc = { hi: null, lo: null, cond: null };
  const loadForecast = async () => {
    if (!entity) return;
    for (const type of ['twice_daily', 'daily']) {
      const res = await ctx.data.service('weather', 'get_forecasts', { entity_id: entity, type });
      const list = res && res.service_response && res.service_response[entity] && res.service_response[entity].forecast;
      if (list && list.length) { fc = pickForecast(list, offset, ctx.time); break; }
    }
    render();
  };
  let last = null, gen = 0;
  const render = async () => {
    if (!entity) { clear(ctx.root); return; }
    const mine = ++gen;
    last = await ctx.data.state(entity);
    const cur = okState(last) ? last.state : null;
    const temp = last && last.attributes && last.attributes.temperature != null ? Math.round(last.attributes.temperature) + '°' : null;
    const cond = COND[offset ? fc.cond : cur] || (offset ? fc.cond : cur && !isBad(cur) ? cur : '') || '';
    // tomorrow with its high already shown: just add the low ("low 57°"); otherwise high/low
    const hiLo = offset && show.has('temperature') ? (fc.lo != null ? 'low ' + Math.round(fc.lo) + '°' : '')
      : fc.hi != null && fc.lo != null ? Math.round(fc.hi) + '/' + Math.round(fc.lo) : '';
    const big = offset ? (fc.hi != null ? Math.round(fc.hi) + '°' : null) : temp;
    clear(ctx.root);
    if (o.layout === 'stacked') {
      if (show.has('temperature') && (!offset || big)) { const t = el('div', 'gp-ellip', big || '--°'); t.style.lineHeight = '1'; ctx.root.appendChild(t); }
      const small = Math.max(12, Math.round(S * 0.27));
      [show.has('condition') ? cond : '', show.has('high_low') ? hiLo : ''].forEach((s) => {
        if (!s) return;
        const d = el('div', 'gp-label gp-ellip', s);
        d.style.fontSize = small + 'px';
        ctx.root.appendChild(d);
      });
      chibi(mine, offset ? fc.cond : cur);
      return;
    }
    const bits = [];
    if (show.has('temperature') && big) bits.push(big + (show.has('condition') && cond ? ' ' + cond : ''));
    else if (show.has('condition') && cond) bits.push(cond);
    if (show.has('high_low') && hiLo) bits.push(hiLo);
    setText(ctx.root, bits.join('  ·  '));
    ctx.root.classList.add('gp-ellip');
    chibi(mine, offset ? fc.cond : cur);
  };
  // icon: chibi puts a little drawn icon with a face in front (fun.js, loaded only for this)
  const chibi = (mine, c) => { if (o.icon === 'chibi') (funModule = funModule || import('./fun.js')).then((m) => { if (mine === gen) m.chibiWeather(ctx, c, S, o.layout === 'stacked'); }); };
  ctx.refresh(render, [entity], 0);
  ctx.every(30 * 60000, loadForecast);
}

function calendarAgenda(ctx) {
  if (ctx.opts.view && ctx.opts.view !== 'list') { import('./calgrid.js').then((m) => m.calendarGrid(ctx, asList(ctx.slots.calendars))); return; }
  const o = ctx.opts, cals = asList(ctx.slots.calendars), S = ctx.style.size || 32;
  const right = ctx.style.align === 'right';
  let failed = false, gaveUp = false;
  const stamp = (d) => (o.time_style === '24h' ? ctx.time.time24(d) : o.time_style === 'ampm' ? ctx.time.ampm(d) : ctx.time.shortTime(d));
  const render = async () => {
    if (!cals.length) { clear(ctx.root); return; }
    const from = ctx.time.dayStart(o.day_offset || 0), to = ctx.time.dayStart((o.day_offset || 0) + (o.days || 1));
    failed = false; gaveUp = false;
    const lists = await Promise.all(cals.map((c) => ctx.data.calendar(c, from, to).catch((e) => {
      failed = true;
      // 4xx (a deleted calendar, no access, a refused login) will not fix itself in seconds: wait for the next 5-minute refresh
      if (e && (/^HTTP 4/.test(e.message) || e.message === '401')) gaveUp = true;
      return [];
    })));
    const seen = new Set(), items = [];
    lists.forEach((list) => list.forEach((ev) => {
      const allDay = !!(ev.start && ev.start.date);
      if (allDay && o.show_all_day === false) return;
      const when = allDay ? null : new Date(ev.start.dateTime);
      const key = ev.summary + '|' + (allDay ? ev.start.date : ev.start.dateTime);
      if (seen.has(key)) return;
      seen.add(key);
      items.push({ ms: allDay ? 0 : when.getTime(), t: allDay ? '•' : stamp(when), s: ev.summary });
    }));
    items.sort((a, b) => a.ms - b.ms);
    clear(ctx.root);
    ctx.root.style.display = '';
    const shown = items.slice(o.skip || 0, (o.skip || 0) + (o.max_items || 6));
    if (!shown.length) {
      if (o.hide_when_empty) { ctx.root.style.display = 'none'; return; }
      const none = o.empty_text != null ? o.empty_text : 'Nothing on the calendar';
      if (none && !failed) ctx.root.appendChild(el('div', 'gp-row gp-dim', none));
      return;
    }
    shown.forEach((it) => {
      const row = el('div', 'gp-row');
      const t = el('span', 'gp-t', it.t);
      t.style.cssText = right ? 'margin-right:.6em' : 'min-width:' + (ctx.style.align === 'center' ? 0 : 3) + 'em;margin-right:' + (ctx.style.align === 'center' ? '.6em' : '0');
      row.appendChild(t);
      row.appendChild(document.createTextNode(it.s));
      ctx.root.appendChild(row);
    });
  };
  // A failed fetch retries sooner than the 5-minute refresh: 15 s, 30 s, 1 min, 2 min, then the refresh takes over.
  // `gone` stops a retry that was still waiting on the network when the widget was removed (it used to loop forever).
  let retry = null, tries = 0, gone = false;
  const run = async () => {
    clearTimeout(retry);
    await render();
    if (gone) return;
    if (!failed) { tries = 0; return; }
    if (gaveUp || tries >= 4) return;
    retry = setTimeout(run, 15000 * Math.pow(2, tries++));
  };
  ctx.every(300000, () => { tries = 0; return run(); });
  ctx.onDestroy(() => { gone = true; clearTimeout(retry); });
}

// An entity's picture, preferring `entity_picture_local` (served by Home Assistant, not the internet); "/" paths resolve against it.
function pictureOf(ctx, a) {
  const p = (a && (a.entity_picture_local || a.entity_picture)) || '';
  if (!p) return '';
  return p.charAt(0) === '/' && ctx.data && ctx.data.base ? ctx.data.base + p : p;
}
const cssUrl = (u) => 'url("' + String(u).replace(/["\\\n\r]/g, (c) => encodeURIComponent(c)) + '")';

// an unknown or missing style is the card look
export const NP_STYLES = ['card', 'vinyl', 'cd'];
export function npStyle(opts) {
  const s = opts && opts.style;
  return NP_STYLES.includes(s) ? s : 'card';
}

// Which player to show: the first one playing, otherwise the first one paused recently enough (paused_timeout_minutes).
export function pickPlayer(list, timeoutMinutes, now) {
  const recent = (s) => s && now - Date.parse(s.last_changed || s.last_updated || 0) < (timeoutMinutes || 10) * 60000;
  return list.find((s) => s && s.state === 'playing') || list.find((s) => s && s.state === 'paused' && recent(s)) || null;
}

function nowPlaying(ctx) {
  const o = ctx.opts, players = asList(ctx.slots.players), S = ctx.style.size || 32, look = npStyle(o), stack = o.layout === 'stacked';
  // stacked (#17): art on top, leaving ~4.6 lines for the words
  const fit = (wide) => Math.max(40, Math.round(Math.min((ctx.w || 1e4) / wide, ctx.h - S * 4.6))), gap = (stack ? 'margin-bottom:' : 'margin-right:') + Math.round(S * (stack ? .6 : 1.1)) + 'px';
  let view = null;          // vinyl / CD only: the drawn pieces, kept between updates so the tonearm can swing instead of being rebuilt

  // The cover at the size it is drawn (a full 1400 px one decodes to ~8 MB on the mirror); `glow` is a tiny copy for the light behind the
  // card. If Home Assistant can't shrink it, the full-size address is used. Blobs are let go when the cover changes.
  let covers = { src: '', big: '', glow: '', wantsGlow: false };
  const letGo = (u) => { if (u && u.startsWith('blob:')) URL.revokeObjectURL(u); };
  const dropCovers = () => { letGo(covers.big); letGo(covers.glow); covers = { src: '', big: '', glow: '', wantsGlow: false }; };
  ctx.onDestroy(dropCovers);
  const coverFor = async (p, a, wantsGlow) => {
    const src = o.show_art !== false ? pictureOf(ctx, a) : '';
    if (!src) { dropCovers(); return covers; }
    if (covers.src === src && (covers.glow || !wantsGlow)) return covers;
    const size = Math.max(128, Math.round(ctx.h || 480));
    const ask = (px) => (ctx.data.picture && p.entity_id ? ctx.data.picture(p.entity_id, px, px).catch(() => null) : null);
    const [big, glow] = await Promise.all([ask(size), wantsGlow ? ask(128) : null]);
    letGo(covers.big); letGo(covers.glow);
    covers = { src, big: big || src, glow: wantsGlow ? (glow || big || src) : '', wantsGlow };
    return covers;
  };

  // The record or CD in CSS only, sized from --d (the disc's width). Only the disc (spins) and tonearm (swings) move, by transform,
  // and only while a song plays (the "playing" class on the wrapper).
  const buildDisc = (p, cover) => {
    // side by side in a narrow box, the disc shrinks so the words keep 40% of the width
    const wide = look === 'vinyl' ? 1.3 : look === 'cd' && cover && o.cd_case !== false ? 1.4 : 1;
    const d = stack ? fit(wide) : Math.max(40, Math.min(ctx.h, Math.round(((ctx.w || 1e4) * 0.6 - S * 1.1) / wide)));
    const wrap = el('div', 'gp-np gp-np-' + look + (stack ? ' gp-np-stack' : '') + (o.burn_in_saver === true ? ' gp-drift' : ''));
    const stage = el('div', 'gp-np-disc');
    stage.style.cssText = '--d:' + d + 'px;' + gap;
    const spin = el('div', 'gp-spin gp-' + look);             // the part that rotates
    const label = el('div', 'gp-disc-label');                 // the album art (a plain coloured label when there is none)
    const art = cover;
    if (art) {
      const i = el('img'); i.alt = ''; i.src = art; label.appendChild(i);
      if (look === 'cd') spin.classList.add('gp-art');         // a printed CD: the art covers the whole disc, not only the ring round the hole
    }
    spin.append(el('div', 'gp-disc-sheen'), label, el('div', 'gp-disc-hole'));
    stage.appendChild(spin);
    if (look === 'cd' && art && o.cd_case !== false) {
      // the CD case: the cover, standing still, with the disc sliding out of its right side and spinning
      stage.classList.add('gp-with-case');
      const box = el('div', 'gp-case');
      const cover = el('img'); cover.alt = ''; cover.src = art;
      box.append(cover, el('div', 'gp-case-spine'), el('div', 'gp-case-gloss'));
      stage.appendChild(box);
    }
    if (look === 'vinyl') {
      const arm = el('div', 'gp-arm');                        // pivots at its top end; the bar and head hang from it
      arm.append(el('div', 'gp-arm-bar'), el('div', 'gp-arm-head'));
      stage.append(el('div', 'gp-arm-base'), arm);
    }
    wrap.appendChild(stage);
    wrap.appendChild(el('div', 'gp-np-info'));
    return { wrap, label };
  };

  let queue = Promise.resolve();                       // draws one after another, so two quick state changes cannot fetch the same cover twice
  const render = () => { queue = queue.then(draw, draw); return queue; };
  const draw = async () => {
    const list = await Promise.all(players.map((p) => ctx.data.state(p)));
    const p = pickPlayer(list, o.paused_timeout_minutes, Date.now());
    if (look !== 'card' && p) {
      const a = p.attributes || {};
      const pic = o.show_art !== false ? pictureOf(ctx, a) : '';
      const cover = (await coverFor(p, a, false)).big;
      // a new record only for new art; otherwise just the words and play/pause
      if (!view || !ctx.root.contains(view.wrap) || pic !== view.pic) {
        clear(ctx.root);
        view = buildDisc(p, cover);
        view.pic = pic;
        ctx.root.appendChild(view.wrap);
        // a frame later, so a new tonearm swings on
        view.fresh = true;
      }
      const old = view.wrap.querySelector('.gp-np-info');
      old.replaceWith(infoBlock(p, a, false));
      const apply = () => { if (view) view.wrap.classList.toggle('playing', p.state === 'playing'); };
      if (view.fresh) { view.fresh = false; requestAnimationFrame(() => requestAnimationFrame(apply)); } else apply();
      return;
    }
    view = null;
    clear(ctx.root);
    if (!p) {
      // nothing playing: show nothing at all (so an auto-height widget collapses and the sections below move up),
      // unless the pane asked for a message with idle_text
      if (o.idle_text) {
        const idle = el('div', 'gp-dim', o.idle_text);
        idle.style.fontSize = S + 'px';
        ctx.root.appendChild(idle);
      }
      return;
    }
    const a = p.attributes || {}, art = stack ? Math.round(fit(1) / 1.08) : ctx.h;   // stacked: room under it for the glow
    const cover = await coverFor(p, a, true);
    const wrap = el('div', 'gp-np' + (stack ? ' gp-np-stack' : '') + (o.burn_in_saver === true ? ' gp-drift' : ''));
    if (cover.big) {
      const box = el('div', 'gp-np-art');
      box.style.cssText = 'width:' + art + 'px;height:' + art + 'px;' + (stack ? 'margin-bottom:' + Math.round(S * .6 + art * .08) + 'px' : gap);
      [['gp-np-glow', cover.glow], ['gp-np-img', cover.big]].forEach(([c, src]) => { const i = el('img', c); i.alt = ''; i.src = src; box.appendChild(i); });
      wrap.appendChild(box);
    }
    wrap.appendChild(infoBlock(p, a, true));
    ctx.root.appendChild(wrap);
  };

  // the words, for every look (equaliser bars on the card look only)
  function infoBlock(p, a, withEq) {
    const info = el('div', 'gp-np-info');
    info.appendChild(el('div', 'gp-ellip', a.media_title || a.app_name || 'Playing'));
    const by = [a.media_artist, a.media_album_name].filter(Boolean);
    (stack ? by : [by.join('  ·  ')]).forEach((t) => { const sub = el('div', 'gp-ellip gp-dim', t); sub.style.fontSize = Math.round(S * 0.76) + 'px'; info.appendChild(sub); });
    const src = el('div', 'gp-np-src');
    src.style.fontSize = Math.max(11, Math.round(S * 0.55)) + 'px';
    if (withEq) {
      const eq = el('span', 'gp-eq' + (p.state === 'paused' ? ' paused' : ''));
      for (let i = 0; i < 4; i++) eq.appendChild(el('i'));
      src.appendChild(eq);
    }
    src.appendChild(document.createTextNode([a.friendly_name, a.app_name, p.state === 'paused' ? 'paused' : ''].filter(Boolean).join('  ·  ')));
    info.appendChild(src);
    return info;
  }
  ctx.refresh(render, players, 0);
}

function people(ctx) {
  const o = ctx.opts, ids = asList(ctx.slots.people), S = ctx.style.size || 32, A = o.avatar_size || 65;
  const render = async () => {
    const list = await Promise.all(ids.map((p) => ctx.data.state(p)));
    clear(ctx.root);
    const stack = el('div', 'gp-stack');
    ctx.root.appendChild(stack);
    list.forEach((s) => {
      if (!s) return;
      const a = s.attributes || {}, first = String(a.friendly_name || '').split(' ')[0], home = s.state === 'home';
      const row = el('div', 'gp-person');
      if (o.show_avatar !== false) {
        const av = el('div', 'gp-avatar' + (home ? ' home' : ''));
        av.style.cssText = 'width:' + A + 'px;height:' + A + 'px;font-size:' + Math.round(A * 0.5) + 'px;margin-right:' + Math.round(A * 0.4) + 'px';
        if (pictureOf(ctx, a)) av.style.backgroundImage = cssUrl(pictureOf(ctx, a)); else av.textContent = first.charAt(0);
        row.appendChild(av);
      }
      const txt = el('div');
      txt.style.minWidth = '0';
      txt.appendChild(el('div', 'gp-ellip', first));
      const place = el('div', 'gp-ellip gp-dim', isBad(s.state) ? '-' : s.state === 'home' ? 'Home' : s.state === 'not_home' ? 'Away' : s.state.charAt(0).toUpperCase() + s.state.slice(1));
      place.style.fontSize = Math.round(S * 0.78) + 'px';
      txt.appendChild(place);
      row.appendChild(txt);
      stack.appendChild(row);
    });
  };
  ctx.refresh(render, ids, 0);
}

function lightsSummary(ctx) {
  const o = ctx.opts, ids = asList(ctx.slots.lights), S = ctx.style.size || 32;
  const render = async () => {
    // a light group lists its members in attributes.entity_id; expand those
    let members = [];
    for (const id of ids) {
      const s = await ctx.data.state(id);
      const inner = s && s.attributes && s.attributes.entity_id;
      if (Array.isArray(inner)) members = members.concat(inner); else members.push(id);
    }
    const states = await Promise.all(members.map((m) => ctx.data.state(m)));
    const real = states.filter((m) => m && m.state !== 'unavailable'), on = real.filter((m) => m.state === 'on').length;
    clear(ctx.root);
    const top = el('div');
    top.style.lineHeight = '1';
    top.appendChild(document.createTextNode(String(on)));
    const u = el('span', 'gp-unit', 'of ' + real.length + ' on');
    u.style.fontSize = Math.round(S * 0.36) + 'px';
    top.appendChild(u);
    ctx.root.appendChild(top);
    if (o.show_dots !== false) {
      const dots = el('div', 'gp-dots');
      real.forEach((m) => dots.appendChild(el('i', m.state === 'on' ? 'on' : '')));
      ctx.root.appendChild(dots);
    }
  };
  ctx.refresh(render, ids, 0);
}

// "Only tell me when something is wrong." Each check is {entity, name, text?, bad?, ok?, below?, above?, from?, to?}; with
// from/to it only warns inside that window of the day (display timezone, through midnight when from is later than to).
// A check or a feed may be a plain entity id (as the builder and agents bind them) or a rule object.
const asRules = (list) => asList(list).map((k) => (typeof k === 'string' ? { entity: k } : k)).filter((k) => k && k.entity);

function statusSummary(ctx) {
  const o = ctx.opts, checks = asRules(ctx.slots.checks);
  const staleMs = (o.stale_days != null ? o.stale_days : 30) * 86400000 || Infinity;
  const render = async () => {
    if (!checks.length) { clear(ctx.root); return; }   // no "All good" about nothing
    const list = await Promise.all(checks.map((k) => ctx.data.state(k.entity)));
    const minutes = clockOf(ctx.time).minutes;
    const issues = [];
    list.forEach((s, i) => {
      const k = checks[i];
      if (!checkInWindow(k, minutes)) return;  // outside its time of day: this check is quiet
      let why = checkProblem(k, s);          // the same rules the warnings editor describes (conditions.js)
      // offline for a long time is deliberate, not a surprise: stop mentioning it
      if (why === 'offline' && s && s.last_changed && Date.now() - Date.parse(s.last_changed) > staleMs) why = null;
      if (why) issues.push((k.name || k.entity) + (k.text ? ' ' + k.text : ' ' + why));
    });
    clear(ctx.root);
    if (!issues.length) {
      if (o.hide_when_ok) return;
      const line = el('div', 'gp-ok');
      line.appendChild(el('span', 'gp-dot'));
      line.appendChild(document.createTextNode(o.ok_text || 'All good'));
      ctx.root.appendChild(line);
      return;
    }
    issues.slice(0, o.max_items || 6).forEach((t) => {
      const line = el('div', 'gp-issue');
      line.appendChild(el('span', 'gp-dot'));
      line.appendChild(document.createTextNode(t));
      ctx.root.appendChild(line);
    });
  };
  ctx.refresh(render, checks.map((k) => k.entity), 0);
  // a window opens and closes with the clock, not with the entity: look again every 30 s (only when some check has one)
  if (checks.some((k) => checkWindow(k))) ctx.every(30000, render);
}

function progressRing(ctx) {
  const o = ctx.opts, entity = ctx.slots.entity, S = ctx.style.size || 32;
  const render = async () => {
    const s = entity ? await ctx.data.state(entity) : null, v = num(s);
    const a = (s && s.attributes) || {}, unit = unitOf(s);
    // a number or input_number knows its own range; anything else is 0 to 100 unless the options say otherwise
    const ownMin = strictNumber(a.min), ownMax = strictNumber(a.max);
    const min = o.min != null ? o.min : !isNaN(ownMin) ? ownMin : 0, max = o.max != null ? o.max : !isNaN(ownMax) ? ownMax : 100;
    const pct = isNaN(v) ? 0 : Math.max(0, Math.min(100, ((v - min) / (max - min)) * 100));
    let color = 'var(--gp-accent)';
    if (!isNaN(v)) {
      if ((o.crit_below != null && v < o.crit_below) || (o.crit_above != null && v > o.crit_above)) color = 'var(--gp-bad)';
      else if ((o.warn_below != null && v < o.warn_below) || (o.warn_above != null && v > o.warn_above)) color = 'var(--gp-warn)';
      else if (o.warn_above != null || o.warn_below != null) color = 'var(--gp-good)';
    }
    const c = 2 * Math.PI * 44;
    clear(ctx.root);
    const wrap = el('div', 'gp-ring');
    // arc turned inside the svg, not the svg itself (a turned box sticks out)
    wrap.innerHTML = '<svg viewBox="0 0 100 100"><circle cx="50" cy="50" r="44" fill="none" stroke="#262626" stroke-width="7"/>' +
      '<circle cx="50" cy="50" r="44" transform="rotate(-90 50 50)" fill="none" stroke="' + color + '" stroke-width="7" stroke-linecap="round" stroke-dasharray="' +
      (c * pct / 100).toFixed(1) + ' ' + c.toFixed(1) + '"/></svg>';
    const mid = el('div', 'gp-ring-v');
    // "%" only when the value really is a percentage; otherwise the entity's own unit (21 °C stays 21 °C)
    const pctLike = unit === '%' || (!unit && min === 0 && max === 100);
    mid.appendChild(el('b', '', isNaN(v) ? '-' : Math.round(v) + (pctLike ? '%' : unit ? ' ' + unit : '')));
    // words scale with the ring
    const d = Math.min(ctx.w || 1e4, ctx.h || 1e4);
    if (o.label) { const l = el('span', '', o.label); l.style.fontSize = Math.min(Math.max(9, Math.round(S * 0.5)), Math.max(9, Math.round(d * 0.12))) + 'px'; mid.appendChild(l); }
    mid.firstChild.style.fontSize = Math.min(S, Math.round(d * 0.26)) + 'px';
    wrap.appendChild(mid);
    ctx.root.appendChild(wrap);
  };
  ctx.refresh(render, [entity], 0);
}

// ---------------------------------------------------------------- sports (Team Tracker style sensors)

function parseGame(s, time, dayOnly) {
  if (!s || !s.attributes || isBad(s.state)) return null;
  const a = s.attributes, t = Date.parse(a.date), now = Date.now(), h = 3600000;
  let kind = null;
  if (s.state === 'IN') kind = 'live';
  else if (s.state === 'POST' && now - t < 18 * h && (!dayOnly || time.sameDay(new Date(t), new Date()))) kind = 'final';   // dayOnly: a final only until midnight
  else if (s.state === 'PRE' && t - now < 18 * h && t > now - 3 * h && time.sameDay(new Date(t), new Date())) kind = 'tonight';
  else if (!dayOnly && s.state === 'PRE' && t - now < 7 * 24 * h && t > now) kind = 'next';                                   // dayOnly: never announce a later game
  if (!kind) return null;
  return {
    kind, name: a.team_name, opp: a.opponent_name, logo: a.team_logo, ologo: a.opponent_logo, ts: a.team_score, os: a.opponent_score, abbr: a.team_abbr, oabbr: a.opponent_abbr, ocolor: (a.opponent_colors || [])[0],
    win: a.team_winner, color: (a.team_colors || [])[0], tv: a.tv_network, t: new Date(t), clock: a.clock, period: a.quarter != null ? a.quarter : a.period, home: a.team_homeaway === 'home',
    series: typeof a.series_summary === 'string' ? a.series_summary.trim() : '',
  };
}

export { parseGame, todayWord, periodText, liveText, quick, cleanTitle };   // exported so the game-picking rules can be tested on their own

// "3rd", "OT", "Halftime"... from the period number if the sensor gives one, else out of the clock text. Never the running clock.
// A break comes first: Team Tracker keeps the period number through it ("End of 2nd", "Halftime"), public issue #26.
const BREAK = /^\s*(end of \w+|half ?time|(?:\d+(?:st|nd|rd|th) )?intermission)/i;
function periodText(g) {
  const b = BREAK.exec(g.clock || '');
  if (b) return b[1];
  const n = parseInt(g.period, 10);
  if (n > 0) { const s = ['th', 'st', 'nd', 'rd'], v = n % 100; return n + (s[(v - 20) % 10] || s[v] || s[0]); }
  const m = /(\d+(?:st|nd|rd|th)|OT|overtime|half(?:time)?|end of \w+|(?:top|bot(?:tom)?|mid) \d+\w*)/i.exec(g.clock || '');
  return m ? m[1] : '';
}
// A game later today reads "Today" before 5 pm and "Tonight" from 5 pm on (a noon game is not "tonight").
const todayWord = (T, d) => (T.parts(d).h >= 17 ? 'Tonight' : 'Today');
// A live game shows just its period or break ("3rd", "End of 2nd"); "Live" only when there is neither (#26).
const liveText = (g) => periodText(g) || 'Live';

function sports(ctx) {
  const o = ctx.opts, teams = asList(ctx.slots.teams), S = ctx.style.size || 32, T = ctx.time;
  const vs = (g) => (g.home ? 'vs' : '@');
  const showLogos = o.show_logos !== false;
  const series = (g) => (o.show_series !== false && g.series ? g.series : '');
  // no logo, or one that fails: a badge with the team's letters in its colour
  const badge = (ab, c) => 'data:image/svg+xml,' + encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 99 99"><circle cx="50" cy="50" r="48" fill="' +
    (/^#\w{3,6}$/.test(c) ? c : '#555') + '"/><text x="50" y="62" text-anchor="middle" font-family="sans-serif" font-weight="700" font-size="30" fill="#fff">' + String(ab || '?').replace(/\W/g, '').slice(0, 4) + '</text></svg>');
  const logo = (u, ab, c) => {
    if (!showLogos) return document.createDocumentFragment();           // logos switched off: draw nothing
    const im = el('img'); im.alt = '';
    im.src = u || badge(ab, c);
    im.onerror = () => { im.onerror = null; im.src = badge(ab, c); };
    return im;
  };
  const render = async () => {
    const list = await Promise.all(teams.map((t) => ctx.data.state(t)));
    // a team with no game or an odd sensor is skipped, never blanking the rest (#21)
    const games = list.map((s) => { try { return parseGame(s, T, o.game_day_only === true); } catch (e) { return null; } }).filter(Boolean);
    const order = { live: 0, final: 1, tonight: 2, next: 3 };
    games.sort((a, b) => order[a.kind] - order[b.kind] || a.t - b.t);
    const now = games.filter((g) => g.kind !== 'next');
    const nexts = games.filter((g) => g.kind === 'next');
    const max = o.max_games || 3;
    clear(ctx.root);

    if (o.layout === 'line') {
      // one game per line; a long line wraps rather than being cut off
      now.slice(0, max).forEach((g) => {
        const line = el('div', 'gp-gline');
        if (g.kind === 'final') {
          line.appendChild(document.createTextNode(g.name + ' '));
          line.appendChild(el('span', g.win ? 'gp-win' : 'gp-loss', g.win ? 'W ' : 'L '));
          line.appendChild(document.createTextNode(g.ts + '–' + g.os + ' ' + g.opp));
        } else if (g.kind === 'live') {
          line.appendChild(el('span', 'gp-live', '● '));
          line.appendChild(document.createTextNode(g.name + ' ' + g.ts + '–' + g.os + ' ' + g.opp + (periodText(g) ? '  ·  ' + periodText(g) : '')));
        } else line.appendChild(document.createTextNode(g.name + ' play at ' + T.shortTime(g.t)));
        if (series(g)) line.appendChild(el('span', 'gp-dim', '  ·  ' + series(g)));
        ctx.root.appendChild(line);
      });
      return;
    }

    if (o.layout === 'box') {
      // two rows per game so it fits a narrow column
      const soon = nexts.filter((g) => g.t.getTime() - Date.now() < 24 * 3600000);
      now.concat(soon).slice(0, max).forEach((g) => {
        const box = el('div', 'gp-box'), played = g.kind === 'final' || g.kind === 'live';
        if (!showLogos) box.style.gridTemplateColumns = '1fr auto';
        [[g.logo, g.name, g.ts, g.kind !== 'final' || g.win], [g.ologo, g.opp, g.os, g.kind !== 'final' || !g.win]].forEach((r, k) => {
          box.appendChild(logo(r[0], k ? g.oabbr : g.abbr, k ? g.ocolor : g.color));
          box.appendChild(el('span', r[3] ? '' : 'gp-dim', r[1]));
          box.appendChild(el('span', 'gp-score' + (r[3] ? '' : ' gp-dim'),
            played ? String(r[2]) : k === 0 ? (T.sameDay(g.t, new Date()) ? todayWord(T, g.t) : T.parts(g.t).wd.slice(0, 3)) : T.ampm(g.t)));
        });
        if (g.kind === 'live') box.appendChild(el('div', 'gp-boxlive', '● ' + liveText(g)));
        if (series(g)) box.appendChild(el('div', 'gp-boxseries gp-dim', series(g)));
        ctx.root.appendChild(box);
      });
      return;
    }

    // rows: logo / score / logo, with a headline beside them (in one block, so a centred list keeps its columns lined up)
    const stack = el('div', 'gp-stack');
    ctx.root.appendChild(stack);
    now.slice(0, max).forEach((g) => {
      const row = el('div', 'gp-game');
      row.style.borderLeftColor = g.color || 'var(--gp-line)';
      const mid = el('span', 'gp-mid');
      if (g.kind === 'tonight') mid.appendChild(el('span', 'gp-dash', vs(g)));
      else {
        mid.appendChild(el('span', 'gp-sc' + (g.kind === 'final' && !g.win ? ' gp-dim' : ''), String(g.ts)));
        mid.appendChild(el('span', 'gp-dash', '–'));
        mid.appendChild(el('span', 'gp-sc' + (g.kind === 'final' && g.win ? ' gp-dim' : ''), String(g.os)));
      }
      row.appendChild(logo(g.logo, g.abbr, g.color));
      row.appendChild(mid);
      row.appendChild(logo(g.ologo, g.oabbr, g.ocolor));
      const gi = el('div', 'gp-gi'), head = el('b');
      if (g.kind === 'live') head.appendChild(el('span', 'gp-live', '● '));
      if (o.head_top) head.className = 'gp-headtop';   // option head_top: the headline (Live, Final, Tonight ...) goes ABOVE the logos, for narrow columns
      // short by default: the scores already say who won (the loser's is dimmed), so just "Final" or the time; verbose_text brings the old wording back
      head.appendChild(document.createTextNode(o.verbose_text
        ? (g.kind === 'final' ? (g.win ? g.name + ' win' : g.name + ' lose') + ' · Final' : g.kind === 'live' ? liveText(g) : g.name + ' play at ' + T.shortTime(g.t))
        : (g.kind === 'final' ? 'Final' : g.kind === 'live' ? liveText(g) : todayWord(T, g.t) + ' · ' + T.ampm(g.t))));
      if (series(g)) head.appendChild(el('span', 'gp-series', ' · ' + series(g)));
      if (o.head_top) {
        const blk = el('div', 'gp-gtop');
        blk.appendChild(head);
        row.style.borderLeft = '0';
        row.style.paddingLeft = '0';
        blk.appendChild(row);
        stack.appendChild(blk);
        return;
      }
      gi.appendChild(head);
      row.appendChild(gi);
      stack.appendChild(row);
    });
    // only "vs" games (nothing scored yet): pull the two logos in close. With scores in the list the middle keeps its width so the columns line up.
    const tight = now.slice(0, max).every((g) => g.kind === 'tonight');
    if (stack.children.length && tight) stack.classList.add('gp-tight');
    // head_top rows pack right: every middle as wide as the widest, so "vs" rows line up with scores (#19)
    if (o.head_top && !tight) {
      const mids = [...stack.querySelectorAll('.gp-mid')];
      const widest = Math.max(0, ...mids.map((m) => m.offsetWidth));
      if (widest > 0) mids.forEach((m) => { m.style.minWidth = widest + 'px'; });
    }
    if (o.show_next !== false) {
      nexts.slice(0, 2).forEach((g) => {
        ctx.root.appendChild(el('div', 'gp-next gp-dim', 'Next: ' + g.name + ' ' + vs(g) + ' ' + g.opp + ' · ' + T.dayTime(g.t)));
      });
    }
  };
  ctx.refresh(render, teams, 0);
}

// ---------------------------------------------------------------- news

// Feedreader-style event entities only hold the newest story of each feed, so the player keeps a week's worth on the
// device as stories arrive and picks from that pile.
const htmlDoc = (h) => new DOMParser().parseFromString(h || '', 'text/html');
function storyFrom(s, srcName) {
  const a = s.attributes || {};
  if (!a.title || !a.link) return null;
  const dd = htmlDoc(a.description), plain = dd.body.textContent.replace(/\s+/g, ' ').trim();
  return { title: a.title.trim(), link: a.link, src: srcName || a.friendly_name || '', text: plain.slice(0, 320), t: Date.parse(s.state) || Date.now() };
}
const cleanTitle = (t) => String(t).replace(/^(WATCH LIVE|WATCH|LISTEN|LIVE UPDATES|LIVE|ANALYSIS|BREAKING)\s*:\s*/i, '').trim();
// Headlines have to read in a glance AND say something. A headline that only invites you into the article ("...Here's why",
// "The hidden cost of ...", "Why ...?") is dropped, and so are video, audio and photo items (the feed tags them WATCH:, LISTEN: ...).
const MEDIA_TAG = /^\s*(watch live|watch|listen|video|photos?|podcast|livestream|live stream|gallery)\s*[:|\u2013\u2014-]/i;
const MEDIA_WORD = /\b(full episode|podcast|livestream|live stream|watch live|in photos)\b/i;
// Starts like an explainer, a question or a "come and see" piece.
const TEASER_OPEN = /^(how|why|what|who|when|where|here's|here\u2019s|here is|opinion|podcast|photos|video|quiz|do you|does|did you|is it|are you|can you|should you|inside|behind|meet|a look|explaining|understanding)\b/i;
// A topic label dressed as a headline ("The hidden cost of ER care"). A number in it means it states a fact, so those stay.
const LABEL_OPEN = /^the (hidden|real|secret|untold|surprising|true|truth|cost|price|toll|state|future|rise|fall|problem|trouble|case|story|reason|debate|crisis|quiet|silent|growing)( \w+)? (of|for|with|behind|about|against|facing)\b/i;
// Ends by promising the answer inside ("ERs are losing money. Here's why").
const TEASER_TAIL = /(here['\u2019]s (why|what|how|the catch|the deal)|why (it|that|this) matters|what (it|this|that) means( for [^.:]*)?|what happens next|what comes next|what('s| is) next|what (we|to|you) (know|expect)|what you (need|should) (to )?know|(experts|analysts) weigh in|find out|you won['\u2019]t believe|may surprise you)\s*[.!:\u2026]*$/i;
const TEASER_PHRASE = /\b(signs of|what to know|things to know|tips for|explained|recipe|you need to know|everything to know)\b/i;
function quick(t, max) {
  if (MEDIA_TAG.test(t) || MEDIA_WORD.test(t)) return false;
  const c = cleanTitle(t);
  if (TEASER_OPEN.test(c) || TEASER_PHRASE.test(c) || TEASER_TAIL.test(c) || /\?|\u2026|\.\.\./.test(c)) return false;
  if (LABEL_OPEN.test(c) && !/\d/.test(c)) return false;
  return c.length <= max;
}

/** Where the shown group starts in a list of `count` stories, `per` at a time, moving on every `minutes` (0: always the first). */
export function newsPage(count, per, minutes, now) {
  return minutes ? (Math.floor(now / (minutes * 60000)) % Math.max(1, Math.ceil(count / per))) * per : 0;
}

function news(ctx) {
  const o = ctx.opts, feeds = asRules(ctx.slots.feeds), S = ctx.style.size || 32;
  const key = 'glass_panes_news_' + ctx.paneId + '_' + ctx.widgetId;
  let pile = [], cands = [], loaded = false;
  try { pile = JSON.parse(localStorage.getItem(key) || '[]') || []; } catch (e) { pile = []; }
  const kws = (o.keywords || []).map((w) => new RegExp('[^a-z]' + w.toLowerCase().replace(/[.*+?^${}()|[\]\\]/g, '\\$&') + '[^a-z]'));
  const counts = (n) => n.all || !kws.length || kws.some((re) => re.test((' ' + n.title + ' ' + n.text + ' ').toLowerCase()));
  const render = async () => {
    const list = await Promise.all(feeds.map((f) => ctx.data.state(f.entity)));
    list.forEach((s, i) => {
      const item = okState(s) ? storyFrom(s, feeds[i].name) : null;
      if (!item) return;
      item.all = feeds[i].filter !== 'keywords';
      if (!pile.some((n) => n.link === item.link || n.title === item.title)) pile.push(item);
    });
    const cut = Date.now() - 7 * 86400000;
    pile = pile.filter((n) => n.t > cut).sort((a, b) => b.t - a.t).slice(0, 40);
    try { localStorage.setItem(key, JSON.stringify(pile)); } catch (e) { /* storage may be unavailable */ }
    const big = pile.filter((n) => counts(n) && quick(n.title, o.max_headline_chars || 110));
    const fresh = big.filter((n) => Date.now() - n.t < (o.max_age_hours || 36) * 3600000);
    cands = fresh.concat(big.filter((n) => fresh.indexOf(n) < 0)).slice(0, 12);
    loaded = true;
    show();
  };
  // max_stories at a time; with rotate_minutes, the next group every that many minutes, round and round the list
  const show = () => {
    if (!loaded) return;
    const per = o.max_stories || 1;
    const at = newsPage(cands.length, per, o.rotate_minutes, Date.now()), pick = cands.slice(at, at + per);
    clear(ctx.root);
    pick.forEach((n, i) => {
      const d = el('div', 'gp-story');
      const h = el('div', 'gp-headline', cleanTitle(n.title));
      if (i > 0 && !o.same_size) h.style.fontSize = Math.round(S * 0.8) + 'px';
      d.appendChild(h);
      if (o.show_source && n.src) d.appendChild(el('div', 'gp-label', n.src));
      ctx.root.appendChild(d);
    });
    if (!pick.length) ctx.root.appendChild(el('div', 'gp-dim', 'Slow news day.'));
  };
  ctx.refresh(render, feeds.map((f) => f.entity), 0);
  if (o.rotate_minutes) ctx.every(o.rotate_minutes * 60000, show);
}

// rss: the code is in rss.js, downloaded only when a pane has one.
function rss(ctx) {
  import('./rss.js').then((m) => { if (ctx.alive()) m.rss(ctx); }).catch((e) => ctx.fail(e));
}

export const widgets = {
  clock, date, text, image, slideshow, video, divider, icon: iconWidget, table, message,
  entity_value: entityValue, weather, calendar_agenda: calendarAgenda, now_playing: nowPlaying,
  people, lights_summary: lightsSummary, status_summary: statusSummary, progress_ring: progressRing, sports, news, rss,
};
FUN.forEach((t) => { widgets[t] = fun(t); });
Object.entries(LAZY).forEach(([t, f]) => { widgets[t] = (ctx) => ctx.refresh(() => (lazyMods[f] = lazyMods[f] || import(f)).then((m) => { if (ctx.root.parentNode) m[t](ctx); }), [], 0); });
