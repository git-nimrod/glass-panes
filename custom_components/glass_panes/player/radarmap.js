// The radar widget's live map (source `live_map`): NOAA's radar over a dark street map, centred on home, the way the Weather Radar
// Card draws it in a Home Assistant dashboard, but made for the glass (no buttons, a quiet frame, the radar's own time).
// Loaded only when a pane uses it.
//
// Where the pieces come from (all public, no key, nothing about the house leaves except the map area being looked at):
//   map:   Esri's Canvas basemaps (World Dark/Light Gray Base, and its Reference layer for the place names drawn above the radar),
//          tiles from server.arcgisonline.com. Credit: Esri, HERE, Garmin, (c) OpenStreetMap contributors.
//   radar: NOAA/NWS MRMS base reflectivity (the radar.weather.gov mosaic) from NCEP's GeoServer at opengeo.ncep.noaa.gov, one WMS
//          picture for exactly the area shown. US only (the lower 48, Alaska, Hawaii, Puerto Rico and the Caribbean, Guam).
//          The newest scan's time comes from the layer's own GetCapabilities (its time dimension's default).
//   home:  Home Assistant's zone.home (its latitude and longitude), read like any other entity.
import { el } from './util.js';

export const TILE = 256;
const R = 6378137;                                                         // the Web Mercator sphere, in metres
const ESRI = 'https://server.arcgisonline.com/ArcGIS/rest/services/Canvas/';
export const BASEMAPS = {
  dark: { base: 'World_Dark_Gray_Base', labels: 'World_Dark_Gray_Reference' },
  light: { base: 'World_Light_Gray_Base', labels: 'World_Light_Gray_Reference' },
};
const OPENGEO = 'https://opengeo.ncep.noaa.gov/geoserver/';
// NOAA's regional radar mosaics and roughly where each covers (south, west, north, east); the lower 48 last, as the fallback
export const REGIONS = [
  { id: 'alaska', box: [51, -180, 72, -129] },
  { id: 'hawaii', box: [18, -161, 23, -154] },
  { id: 'carib', box: [17, -68, 19.5, -64] },
  { id: 'guam', box: [13, 144, 14, 146] },
  { id: 'conus', box: [20, -130, 55, -60] },
];
// the radar.weather.gov reflectivity colours, light rain (left) to hail (right), as the Weather Radar Card's NWS colour bar
export const SCALE = 'linear-gradient(90deg,#8d817f 0%,#9e9b61 6%,#c2c39c 12%,#b9beb4 19%,#939bb5 25%,#5c71a6 31%,#5186b7 38%,#55cdac 44%,' +
  '#0ed514 50%,#0b7f0e 56%,#84a005 62%,#efbd24 69%,#ffb101 75%,#a60c0d 81%,#f1bafe 88%,#f775fe 94%,#5b00d3 100%)';

/** The NOAA mosaic that covers a place, or null outside NOAA's radar (the map still shows, without radar). */
export function regionFor(lat, lon) {
  const r = REGIONS.find(({ box: [s, w, n, e] }) => lat >= s && lat <= n && lon >= w && lon <= e);
  return r ? r.id : null;
}

/** A place in world pixels at zoom z (Web Mercator, 256 px tiles, the top-left corner of the world is 0,0). */
export function worldPx(lat, lon, z) {
  const size = TILE * 2 ** z, s = Math.sin((Math.max(-85.05, Math.min(85.05, lat)) * Math.PI) / 180);
  return { x: ((lon + 180) / 360) * size, y: (0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * size };
}

/**
 * Everything a w x h view centred on lat/lon at zoom z needs: its top-left corner in world pixels, the tiles that cover it (with where
 * each goes in the view) and the view's box in Web Mercator metres (EPSG:3857) for the radar request. Pure, for the tests.
 */
export function view(lat, lon, z, w, h) {
  const c = worldPx(lat, lon, z), left = c.x - w / 2, top = c.y - h / 2, n = 2 ** z, size = TILE * n;
  const tiles = [];
  for (let ty = Math.floor(top / TILE); ty <= Math.floor((top + h - 1) / TILE); ty++) {
    if (ty < 0 || ty >= n) continue;
    for (let tx = Math.floor(left / TILE); tx <= Math.floor((left + w - 1) / TILE); tx++) {
      tiles.push({ z, x: ((tx % n) + n) % n, y: ty, left: tx * TILE - left, top: ty * TILE - top });
    }
  }
  const m = (px) => (px / size) * 2 * Math.PI * R - Math.PI * R;           // world pixels to metres (y is flipped)
  return { left, top, tiles, home: { x: c.x - left, y: c.y - top }, bbox: [m(left), -m(top + h), m(left + w), -m(top)] };
}

/** The credit Esri's Canvas basemaps ask for (OpenStreetMap's licence needs its line on the map itself). */
export const CREDIT = 'Esri, HERE, Garmin, © OpenStreetMap contributors';
/** The credit's text size in px: tiny, about 1.3% of the map's short side, never under 7. */
export const creditSize = (w, h) => Math.max(7, Math.round(Math.min(w, h) * 0.013));
/** Where the credit sits: bottom left in a square or rounded frame (the time label is bottom right); in a circle, centred low, above the time. */
export const creditSpot = (frame, fs) => frame === 'circle'
  ? 'left:50%;bottom:16%;transform:translateX(-50%)'
  : 'left:' + Math.round(fs * 0.8) + 'px;bottom:' + Math.round(fs * 0.6) + 'px';
export const tileUrl =(layer, t) => ESRI + layer + '/MapServer/tile/' + t.z + '/' + t.y + '/' + t.x;

/** The NOAA radar picture for a view's box, w x h pixels, transparent where there is no rain. */
export function radarUrl(region, bbox, w, h) {
  return OPENGEO + 'ows?service=WMS&version=1.1.1&request=GetMap&layers=' + region + ':' + region + '_bref_qcd&styles=&srs=EPSG:3857&bbox=' +
    bbox.map((v) => v.toFixed(1)).join(',') + '&width=' + Math.round(w) + '&height=' + Math.round(h) + '&format=image/png&transparent=true';
}

export const capabilitiesUrl = (region) => OPENGEO + region + '/' + region + '_bref_qcd/ows?service=WMS&version=1.3.0&request=GetCapabilities';

/** The newest radar scan's time from a GetCapabilities answer (its time dimension's default), as epoch ms, or null. */
export function latestScan(xml) {
  const m = /<Dimension[^>]*name="time"[^>]*default="([^"]+)"/.exec(String(xml || ''));
  const t = m ? Date.parse(m[1]) : NaN;
  return isFinite(t) ? t : null;
}

/** Every scan time a GetCapabilities answer lists (the time dimension's values), oldest first, as epoch ms. */
export function scanTimes(xml) {
  const m = /<Dimension[^>]*name="time"[^>]*>([^<]*)</.exec(String(xml || ''));
  return m ? m[1].split(',').map((v) => Date.parse(v.trim())).filter((t) => isFinite(t)).sort((a, b) => a - b) : [];
}

export const LOOP_MINUTES = 60, LOOP_STEP = 10;
/**
 * The scans a loop plays: the newest, then one about every LOOP_STEP minutes back to LOOP_MINUTES before it (each the real scan nearest
 * that moment, never the same one twice), oldest first. Old scans never change, so a loop that moves on only needs its newest frame.
 */
export function loopScans(times, minutes = LOOP_MINUTES, step = LOOP_STEP) {
  if (!times.length) return [];
  const newest = times[times.length - 1], out = [];
  for (let back = minutes; back >= 0; back -= step) {
    const want = newest - back * 60000;
    let best = null;
    for (const t of times) if (t >= want - (step * 60000) / 2 && (best === null || Math.abs(t - want) < Math.abs(best - want))) best = t;
    if (best !== null && !out.includes(best)) out.push(best);
  }
  return out;
}

/** Whether the loop plays now: animate off never, on always (while the pane is shown), presence only while someone is at the mirror. */
export function shouldPlay(animate, someoneThere) {
  return animate === 'on' || (animate !== 'off' && someoneThere === true);
}

/**
 * Draw the live map into the radar widget's frame (`box`). `stamp(ms)` shows the time label, `filter` is the widget's dim/grayscale
 * for the map and radar (the place names stay clear). Refreshes the radar every `every` seconds; the map tiles load once.
 */
export function liveMap(ctx, box, stamp, filter, every) {
  const o = ctx.opts, w = Math.round(ctx.w || 600), h = Math.round(ctx.h || 600);
  const z = Math.max(3, Math.min(10, Math.round(o.zoom == null ? 7 : o.zoom)));
  const style = BASEMAPS[o.map] || BASEMAPS.dark;
  const note = (text) => {
    const d = el('div', 'gp-dim', text);
    d.style.cssText = 'position:absolute;inset:0;display:flex;align-items:center;justify-content:center;text-align:center;padding:1em;font-size:' + Math.max(12, Math.round((ctx.style.size || 22) * 0.8)) + 'px';
    box.appendChild(d);
  };
  ctx.data.state('zone.home').then((home) => {
    const a = (home && home.attributes) || {};
    const lat = Number(a.latitude), lon = Number(a.longitude);
    if (!ctx.root.isConnected) return;
    if (!isFinite(lat) || !isFinite(lon) || (lat === 0 && lon === 0)) { note('Radar: Home Assistant has no home location set'); return; }
    const v = view(lat, lon, z, w, h), region = regionFor(lat, lon);
    // bottom to top: map, radar, place names, home, colour scale
    const base = el('div'), radar = el('img'), names = el('div');
    base.style.cssText = names.style.cssText = 'position:absolute;inset:0;overflow:hidden;pointer-events:none';
    radar.alt = '';
    radar.style.cssText = 'position:absolute;inset:0;width:100%;height:100%;image-rendering:auto';
    if (filter) { base.style.filter = filter; radar.style.filter = filter; }
    const tiles = (into, name) => v.tiles.forEach((t) => {
      const i = el('img');
      i.alt = '';
      i.loading = 'eager';
      i.style.cssText = 'position:absolute;width:' + TILE + 'px;height:' + TILE + 'px;left:' + t.left.toFixed(1) + 'px;top:' + t.top.toFixed(1) + 'px';
      i.src = tileUrl(name, t);
      into.appendChild(i);
    });
    if (style) { tiles(base, style.base); tiles(names, style.labels); }   // credit for the map: see the top of this file
    const first = box.firstChild;
    [base, radar, names].forEach((n) => box.insertBefore(n, first));
    if (o.show_home !== false) {
      const dot = el('div');
      const s = Math.max(10, Math.round(Math.min(w, h) * 0.022));
      dot.style.cssText = 'position:absolute;left:' + (v.home.x - s / 2).toFixed(1) + 'px;top:' + (v.home.y - s / 2).toFixed(1) + 'px;width:' + s + 'px;height:' + s +
        'px;border-radius:50%;background:#fff;box-shadow:0 0 0 ' + Math.max(2, Math.round(s / 4)) + 'px rgba(0,0,0,.55);pointer-events:none';
      box.insertBefore(dot, first);
    }
    if (o.show_scale !== false && region) {
      const bar = el('div');
      bar.style.cssText = 'position:absolute;left:0;right:0;top:0;height:' + Math.max(4, Math.round(h * 0.012)) + 'px;background:' + SCALE + ';opacity:.85;pointer-events:none';
      box.insertBefore(bar, first);
    }
    if (style) {   // the street map's credit, as small and faint as it can be and still be there
      const c = el('div', '', CREDIT), fs = creditSize(w, h), sp = creditSpot(ctx.opts.frame || 'rounded', fs);
      c.style.cssText = 'position:absolute;' + sp + ';z-index:1;font-size:' + fs + 'px;line-height:1;white-space:nowrap;pointer-events:none;color:' +
        (o.map === 'light' ? 'rgba(0,0,0,.45)' : 'rgba(255,255,255,.4)');
      box.insertBefore(c, first);
    }
    if (!region) { note('NOAA radar covers the United States only'); return; }
    // the loop: one picture per scan (kept while it stays in the loop; old scans never change, so a refresh fetches only the newest),
    // stacked, one shown at a time. Animate (default presence) decides when it plays; otherwise the newest scan simply stays up.
    const animate = o.animate || 'presence';
    const frames = new Map();                                                // scan time -> its <img>, in the frame
    let loop = [], at = 0, timer = null;
    const someoneThere = async () => {
      const id = ctx.presence && ctx.presence();
      if (!id) return undefined;
      const st = await ctx.data.state(id).catch(() => null);
      return st ? st.state === 'on' : undefined;
    };
    const show = (t, newest) => {
      frames.forEach((img, k) => { img.style.visibility = k === t ? 'visible' : 'hidden'; });
      stamp(t, !newest);                                                     // an older frame shows just its time
    };
    const ready = () => loop.filter((t) => frames.has(t) && frames.get(t).dataset.ok === '1');
    const tick = async () => {
      timer = null;
      if (!ctx.root.isConnected) return;
      const have = ready();
      if (!have.length) return;
      const play = shouldPlay(animate, await someoneThere()) && !ctx.root.closest('.gp-resting');   // a dark screen: hold still (fadein.js)
      if (play && have.length < loop.length && !loading) fill();           // someone walked up: fetch the rest of the loop now
      if (!play || have.length < 2) { show(have[have.length - 1], true); at = have.length - 1; timer = setTimeout(tick, 3000); return; }
      at = (at + 1) % have.length;
      show(have[at], at === have.length - 1);
      timer = setTimeout(tick, at === have.length - 1 ? 2000 : 500);  // hold the newest a little longer, as a TV radar loop does
    };
    ctx.onDestroy(() => clearTimeout(timer));
    const fetchFrame = (t) => new Promise((done) => {
      const img = el('img');
      img.alt = '';
      img.style.cssText = radar.style.cssText + ';visibility:hidden';
      img.onload = () => { img.dataset.ok = '1'; done(); };
      img.onerror = () => done();
      img.src = radarUrl(region, v.bbox, w, h) + '&time=' + new Date(t).toISOString();
      radar.parentNode.insertBefore(img, radar);
      frames.set(t, img);
    });
    // fetch what the loop lacks: everything when it plays, else just the newest scan (nobody there, or animate off: no extra calls)
    let loading = false;
    const fill = async (all) => {
      loading = true;
      try {
        const need = (all ? loop : loop.slice(-1)).filter((t) => !frames.has(t));
        for (const t of need.reverse()) await fetchFrame(t);                // newest first, so the still picture is never late
      } finally { loading = false; }
    };
    const load = async () => {
      let times = [];
      try { times = scanTimes(await (await fetch(capabilitiesUrl(region), { cache: 'no-store' })).text()); } catch (e) { /* keep what we have */ }
      const want = animate === 'off' ? times.slice(-1) : loopScans(times);
      if (!want.length) {                                                    // no listing: the latest picture, timed by when we got it
        if (!frames.size) { radar.onload = () => stamp(Date.now()); radar.src = radarUrl(region, v.bbox, w, h) + '&_gp=' + Math.floor(Date.now() / 60000); }
        return;
      }
      frames.forEach((img, t) => { if (!want.includes(t)) { img.remove(); frames.delete(t); } });
      loop = want;
      await fill(shouldPlay(animate, await someoneThere()));
      radar.style.display = 'none';                                         // the frames take over (it stays as their place in the stack)
      if (!timer) tick();
    };
    ctx.every(every * 1000, load);
  });
}
