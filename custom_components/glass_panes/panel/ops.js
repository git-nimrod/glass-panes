// The editing rules for the builder: moving, resizing, aligning, adding. Plain functions on plain data (no page needed), so they can
// be tested on their own.
//
// A "rect" is where a widget really is on the canvas (1080x1920, or 1920x1080 for a wide pane): {x, y, w, h}. It can differ from the saved numbers because widgets that
// flow or size themselves are placed by the engine. Whenever you move or resize a widget it is pinned to where it is shown plus your
// change, and nothing else on the pane is touched. Its `flow` goes away, except for a widget placed below another one: that link stays
// (see `placed`).

import { themeColors } from '../player/themes.js';
import { foldShowIf, withoutReferences } from '../player/conditions.js';
import { sideLayout } from '../player/calgrid.js';
import { cardName } from '../player/dashboard.js';                         // "Mushroom entity card": the player's own words for a card       // "show when" rules: pure helpers shared with the player

export const GRID = 40;
// The canvas of the pane being edited: 1080 x 1920 tall, or 1920 x 1080 wide (a mirror hung on its side). The builder calls setCanvas()
// whenever it opens a pane, and every rule below keeps widgets inside whichever it is. Live bindings: ops.CANVAS_W always reads the current one.
export let CANVAS_W = 1080;
export let CANVAS_H = 1920;
export const TALL = { width: 1080, height: 1920 };
export const WIDE = { width: 1920, height: 1080 };
/** Is this pane wide (1920 x 1080)? Anything else is the usual tall pane. */
export const isWide = (pane) => !!(pane && pane.canvas && pane.canvas.width === WIDE.width && pane.canvas.height === WIDE.height);
/** Edit `pane` from now on: the rules use its canvas. */
export function setCanvas(pane) {
  const c = isWide(pane) ? WIDE : TALL;
  CANVAS_W = c.width; CANVAS_H = c.height;
}
const MIN_W = 40;
const MIN_H = 40;

export const ZOOM_MAX = 4;                                       // the editor zooms from "fit" up to 4 times that
export const GRID_CHOICES = [10, 20, 40, 0];                 // the builder's snap settings; 0 = off (whole pixels)
/** Snap to a grid of `g` pixels; g of 0 (or less) means no grid, only whole pixels. */
export const snap = (v, g = GRID) => (g > 0 ? Math.round(v / g) * g : Math.round(v));
const clamp = (v, lo, hi) => Math.min(Math.max(v, lo), Math.max(lo, hi));
const copy = (o) => JSON.parse(JSON.stringify(o));

/**
 * A widget with new numbers. A widget that is placed by hand loses nothing but `flow`. A widget that is placed BELOW another one
 * (`flow.after`) KEEPS that link: dragging it up or down changes `flow.gap` (never below 0), and sideways changes `x`. Only the
 * Unlink button removes the link. `rect` is where the widget is shown now (needed to turn a vertical change into a gap change).
 * `anchorMoves` says the widget it follows is being moved in the same step, so the gap stays and the follower rides along.
 * `auto_height` goes when the height is set by hand.
 */
function placed(widget, box, { heightByHand = false, rect = null, anchorMoves = false } = {}) {
  const linked = !!(widget.flow && rect);
  const w = linked ? { ...widget } : { ...foldShowIf(widget) };         // an unlinked flow.show_if survives as an ordinary "has content" rule
  let y = box.y;
  if (linked) {
    const was = widget.flow.gap || 0;
    const gap = anchorMoves ? was : clamp(Math.round(was + box.y - rect.y), 0, MAX_GAP);
    w.flow = { ...widget.flow, gap };
    if (!anchorMoves) y = rect.y + (gap - was);                       // where it really lands: the anchor's bottom plus the new gap
  } else delete w.flow;
  w.x = Math.round(box.x); w.y = Math.round(y); w.w = Math.round(box.w);
  if (heightByHand || !widget.auto_height) { w.h = Math.round(box.h); if (heightByHand) delete w.auto_height; }
  return w;
}

const MAX_GAP = 400;                                                    // the same limit the "Place below" gap field has

/** Does this widget follow one of `ids` (so it already moves when they do)? Used so a follower dragged with its anchor keeps its gap. */
export function followsAny(widget, ids) {
  return !!(widget.flow && [].concat(widget.flow.after).some((a) => ids.includes(a)));
}

/** How far past its limits (above the widget it is placed below, or a gap over MAX_GAP) a drag must go to unlink a widget. */
export const UNLINK_PAST = 80;

/**
 * The widget after a drag ends: moved by (dx, dy) from where it is shown, snapped to whole grid cells, and kept on the canvas.
 * A widget placed below another stops at that widget and at the largest gap; dragged on more than UNLINK_PAST beyond either, it is
 * unlinked and goes where it was dragged (a user on the latest release, Dec 3: the box stayed under the widget above, then jumped,
 * and nothing said why). Undo puts the link back.
 */
export function moved(widget, rect, dx, dy, grid = GRID, anchorMoves = false) {
  const w = widget.w;
  const h = widget.auto_height ? Math.min(widget.h, rect.h) : widget.h;
  const x = clamp(snap(rect.x + dx, grid), 0, CANVAS_W - w);
  const y = clamp(snap(rect.y + dy, grid), 0, CANVAS_H - h);
  if (widget.flow && rect && !anchorMoves) {
    const gap = (widget.flow.gap || 0) + y - rect.y;
    if (gap < -UNLINK_PAST || gap > MAX_GAP + UNLINK_PAST) return placed(widget, { x, y, w, h: widget.h });
  }
  return placed(widget, { x, y, w, h: widget.h }, { rect, anchorMoves });
}

/**
 * Guide lines (owner, Dec 2: a pane an agent laid out has widgets BETWEEN the grid's lines, a margin of 24 px, say, and a drag
 * that snaps only to the grid can never put one back). So a drag also lands on these: the canvas' edges and middle, and the edges
 * and middles of the widgets that are not being dragged. `rects` are those widgets where they are shown.
 * x and y are lines an EDGE of the dragged widget may meet; cx and cy are lines its MIDDLE may meet.
 */
export function guideLines(rects = []) {
  const x = new Set([0, CANVAS_W]), y = new Set([0, CANVAS_H]), cx = new Set([CANVAS_W / 2]), cy = new Set([CANVAS_H / 2]);
  for (const r of rects) {
    if (!r) continue;
    x.add(r.x); x.add(r.x + r.w); cx.add(r.x + r.w / 2);
    y.add(r.y); y.add(r.y + r.h); cy.add(r.y + r.h / 2);
  }
  return { x: [...x], y: [...y], cx: [...cx], cy: [...cy] };
}

/** The nearest of `spots` to `raw` within `near`, or null. */
function magnet(raw, spots, near) {
  let best = null, dist = near;
  for (const s of spots) { const d = Math.abs(s - raw); if (d <= dist && (best === null || d < dist)) { best = s; dist = d; } }
  return best;
}

/**
 * How far a drag of (dx, dy) really moves the widget shown at `rect`: to where it BEGAN when the drag is back within `near` of it
 * (so a widget can always go home, on each axis by itself: dragged straight down, it keeps its place across), else to a guide
 * line within `near` (an edge or its middle), else to the grid. Kept on the canvas. Returns { dx, dy }; with several widgets
 * selected the one under the pointer decides and the rest move by the same amount, so they keep their places among themselves.
 * `origin` ({x, y}) is where the widget was when editing began: it stays a place to land on however often it has been dropped
 * since. `lines` null = the grid alone.
 */
export function snappedMove(rect, dx, dy, grid = GRID, lines = null, near = 0, origin = null) {
  const axis = (start, size, d, max, edges, mids, first) => {
    const raw = start + d;
    let pos = null;
    if (lines && near > 0) {
      // its own places first (where this drag began, and where it was when editing began: an agent's spot stays reachable after a
      // drop), and only then the guide lines: a neighbour a few pixels from home must not win the widget's own spot
      pos = magnet(raw, first != null ? [start, first] : [start], near);
      if (pos === null) {
        const spots = [];
        for (const g of edges) { spots.push(g); spots.push(g - size); }
        for (const g of mids) spots.push(g - size / 2);
        pos = magnet(raw, spots, near);
      }
    }
    if (pos === null) pos = snap(raw, grid);
    return clamp(Math.round(pos), 0, max - size) - start;
  };
  return {
    dx: axis(rect.x, rect.w, dx, CANVAS_W, lines ? lines.x : [], lines ? lines.cx : [], origin ? origin.x : null),
    dy: axis(rect.y, rect.h, dy, CANVAS_H, lines ? lines.y : [], lines ? lines.cy : [], origin ? origin.y : null),
  };
}

/**
 * Drag a handle ('nw','ne','sw','se','n','s','e','w') by (dx, dy): the dragged edges snap to the grid, the others stay put.
 * With `lines` (guideLines) a dragged edge first tries where it began and the guide lines within `near`, so a size that is not
 * on the grid can be got back.
 */
export function resized(widget, rect, handle, dx, dy, grid = GRID, lines = null, near = 0, origin = null) {
  let left = rect.x, top = rect.y, right = rect.x + rect.w, bottom = rect.y + rect.h;
  const edge = (start, d, guides, firsts) => {
    if (!(lines && near > 0)) return snap(start + d, grid);
    const own = magnet(start + d, [start, ...firsts], near);              // its own edges first, then the guide lines
    const pos = own === null ? magnet(start + d, guides, near) : own;
    return pos === null ? snap(start + d, grid) : pos;
  };
  // the edges it had when editing began (`origin`: {x, y, w, h}) stay places an edge can go back to
  const ox = origin ? [origin.x, origin.x + origin.w] : [], oy = origin ? [origin.y, origin.y + origin.h] : [];
  if (handle.includes('w')) left = edge(left, dx, lines ? lines.x : [], ox);
  if (handle.includes('e')) right = edge(right, dx, lines ? lines.x : [], ox);
  if (handle.includes('n')) top = edge(top, dy, lines ? lines.y : [], oy);
  if (handle.includes('s')) bottom = edge(bottom, dy, lines ? lines.y : [], oy);
  left = clamp(left, 0, right - MIN_W); right = clamp(right, left + MIN_W, CANVAS_W);
  top = clamp(top, 0, bottom - MIN_H); bottom = clamp(bottom, top + MIN_H, CANVAS_H);
  const heightByHand = /[ns]/.test(handle) && (top !== rect.y || bottom !== rect.y + rect.h);
  const next = { x: left, y: top, w: right - left, h: heightByHand ? bottom - top : widget.h };
  return placed(widget, next, { heightByHand, rect });
}

const bounds = (rects) => {
  const xs = rects.map((r) => r.x), ys = rects.map((r) => r.y);
  const x2 = rects.map((r) => r.x + r.w), y2 = rects.map((r) => r.y + r.h);
  return { left: Math.min(...xs), top: Math.min(...ys), right: Math.max(...x2), bottom: Math.max(...y2) };
};

/**
 * Line widgets up. mode: left | center | right | top | middle | bottom | distribute-h | distribute-v | same-width | same-height.
 * `ids` are the widgets to change and `rects` (id -> rect) say where they are. Returns a new widget list.
 */
export function aligned(widgets, ids, rects, mode) {
  const chosen = widgets.filter((w) => ids.includes(w.id) && rects[w.id]);
  if (chosen.length < 2) return widgets;
  const b = bounds(chosen.map((w) => rects[w.id]));
  const out = new Map();
  const put = (w, box, byHand) => out.set(w.id, placed(w, { ...rects[w.id], ...box }, { heightByHand: !!byHand, rect: rects[w.id], anchorMoves: followsAny(w, ids) }));
  if (mode === 'left') chosen.forEach((w) => put(w, { x: b.left }));
  else if (mode === 'right') chosen.forEach((w) => put(w, { x: b.right - rects[w.id].w }));
  else if (mode === 'center') chosen.forEach((w) => put(w, { x: (b.left + b.right) / 2 - rects[w.id].w / 2 }));
  else if (mode === 'top') chosen.forEach((w) => put(w, { y: b.top }));
  else if (mode === 'bottom') chosen.forEach((w) => put(w, { y: b.bottom - rects[w.id].h }));
  else if (mode === 'middle') chosen.forEach((w) => put(w, { y: (b.top + b.bottom) / 2 - rects[w.id].h / 2 }));
  else if (mode === 'same-width') chosen.forEach((w) => put(w, { w: rects[chosen[0].id].w }));
  else if (mode === 'same-height') chosen.forEach((w) => put(w, { h: rects[chosen[0].id].h }, true));
  else if (mode === 'distribute-h' || mode === 'distribute-v') {
    if (chosen.length < 3) return widgets;
    const horizontal = mode === 'distribute-h';
    const key = horizontal ? 'x' : 'y', size = horizontal ? 'w' : 'h';
    const sorted = [...chosen].sort((p, q) => rects[p.id][key] - rects[q.id][key]);
    const total = sorted.reduce((sum, w) => sum + rects[w.id][size], 0);
    const span = horizontal ? b.right - b.left : b.bottom - b.top;
    const gap = (span - total) / (sorted.length - 1);
    let at = horizontal ? b.left : b.top;
    sorted.forEach((w) => { put(w, { [key]: at }); at += rects[w.id][size] + gap; });
  } else return widgets;
  return widgets.map((w) => out.get(w.id) || w);
}

/** Keep every widget on the canvas after an alignment (rounding can leave one pixel over). */
export function keptOnCanvas(widgets) {
  return widgets.map((w) => ({ ...w, x: clamp(w.x, 0, CANVAS_W - w.w), y: clamp(w.y, 0, CANVAS_H - w.h) }));
}

// ---------------------------------------------------------------- adding

export function uniqueWidgetId(base, widgets) {
  const taken = new Set(widgets.map((w) => w.id));
  const slug = String(base).toLowerCase().replace(/[^a-z0-9]+/g, '_').replace(/^_+|_+$/g, '').slice(0, 40) || 'widget';
  let id = slug, n = 2;
  while (taken.has(id)) id = slug + '_' + n++;
  return id;
}

// the size and look a new widget starts with (x, y are chosen separately)
export const DEFAULTS = {
  clock: { w: 560, h: 120, style: { size: 110, weight: 200 } },
  date: { w: 560, h: 40, style: { size: 30, color: 'dim' } },
  text: { w: 560, h: 60, style: { size: 40 }, options: { text: 'Your text' } },
  image: { w: 400, h: 400, options: {} },
  slideshow: { w: 1000, h: 750, options: {} },
  video: { w: 1080, h: 1920, options: {} },
  table: { w: 760, h: 240, auto_height: true, style: { size: 30 }, options: { columns: [{ header: 'Name', source: 'name' }, { header: 'Value', source: 'state' }], max_rows: 8 } },
  icon: { w: 80, h: 80, style: { size: 64 }, options: {} },
  divider: { w: 400, h: 40, style: { color: 'faint' }, options: { thickness: 2 } },
  message: { w: 760, h: 44, style: { size: 32, italic: true, color: 'accent' }, options: { lines: ['Have a good day', 'Looking good'] } },
  entity_value: { w: 360, h: 120, style: { size: 64, weight: 200 }, options: {} },
  weather: { w: 560, h: 60, style: { size: 36 }, options: { layout: 'line' } },
  calendar_agenda: { w: 560, h: 200, auto_height: true, style: { size: 28 }, options: { max_items: 5, hide_when_empty: true } },
  todo_list: { w: 560, h: 160, auto_height: true, style: { size: 28 }, options: { max_items: 5, hide_when_empty: true } },
  now_playing: { w: 960, h: 200, auto_height: true, style: { size: 40 }, options: { show_art: true, style: 'card' } },
  people: { w: 560, h: 100, auto_height: true, style: { size: 32 }, options: { show_avatar: true, avatar_size: 60 } },
  lights_summary: { w: 560, h: 100, auto_height: true, style: { size: 56, weight: 200 }, options: { show_dots: true } },
  progress_ring: { w: 160, h: 160, style: { size: 39, weight: 300 }, options: {} },
  sports: { w: 960, h: 260, auto_height: true, style: { size: 28 }, options: { layout: 'rows', max_games: 3 } },
  news: { w: 760, h: 160, auto_height: true, style: { size: 26 }, options: { max_stories: 2 } },
  sparkles: { w: 240, h: 600, options: { count: 10 } },
  radar: { w: 560, h: 560, style: { size: 22 }, options: {} },
  ascii_art: { w: 480, h: 320, options: { art: 'coffee', look: 'green', scanlines: true } },
  countdown: { w: 400, h: 280, options: { target: '12-25', label: 'Christmas' } },
  petals: { w: 1000, h: 800, options: { count: 14 } },
  moon: { w: 360, h: 440, options: {} },
  flights: { w: 1000, h: 240, options: {} },
  art_pond: { w: 1000, h: 320, options: {} },
  weather_particles: { w: 1080, h: 1920, options: { effect: 'auto' } },
  rss: { w: 760, h: 200, auto_height: true, style: { size: 26 }, options: { max_stories: 3 } },
  ha_dashboard: { w: 1000, h: 1000, options: { hide_header: true, transparent: true, dark: true } },
  ha_card: { w: 520, h: 360, options: { fit: true, transparent: true, dark: true } },
  camera: { w: 640, h: 360, options: { look: 'rounded' } },
};

/** Where a new widget goes: the first free grid spot from the top, so it never lands exactly on another one. */
export function freeSpot(widgets, w, h, grid = GRID) {
  const step = grid > 0 ? grid : 10;            // with the grid off, search in 10 px steps
  const boxes = widgets.map((o) => ({ x: o.x, y: o.y, w: o.w, h: o.h }));
  for (let y = 80; y <= CANVAS_H - h; y += step) {
    for (let x = 40; x <= CANVAS_W - w; x += step) {
      if (!boxes.some((b) => x < b.x + b.w && x + w > b.x && y < b.y + b.h && y + h > b.y)) return { x, y };
    }
  }
  return { x: 40, y: 80 };
}

/**
 * A new widget of `type`, and the binding it starts with ({slot: value}) when an entity was chosen.
 * Returns { widget, binding } without changing `widgets`.
 */
export function newWidget(type, label, widgets, entityId = null, slotName = null, slotKind = null, grid = GRID) {
  let d = DEFAULTS[type];
  if (!d) throw new Error('no such widget type ' + type);
  if (d.w === TALL.width && d.h === TALL.height) d = { ...d, w: CANVAS_W, h: CANVAS_H };      // one that fills the pane fills a wide one too
  else if (d.w > CANVAS_W || d.h > CANVAS_H) d = { ...d, w: Math.min(d.w, CANVAS_W), h: Math.min(d.h, CANVAS_H) };
  // a widget filling the pane starts at the top left: no free spot fits it, and the fallback spot (40, 80) would push it off the edge
  const spot = d.w >= CANVAS_W && d.h >= CANVAS_H ? { x: 0, y: 0 } : freeSpot(widgets, d.w, d.h, grid);
  const widget = { id: uniqueWidgetId(label || type, widgets), name: label || type, type, x: spot.x, y: spot.y, w: d.w, h: d.h };
  if (d.auto_height) widget.auto_height = true;
  if (d.style) widget.style = copy(d.style);
  if (d.options) widget.options = copy(d.options);
  const binding = entityId && slotName ? { [slotName]: slotKind === 'entity' ? entityId : [entityId] } : {};
  return { widget, binding };
}

// ---------------------------------------------------------------- which widgets suit an entity

const SPORT_STATES = ['PRE', 'IN', 'POST', 'BYE', 'NOT_FOUND'];

/** Does this look like a Team Tracker sports sensor? (it is what the sports widget reads) */
export function looksLikeSports(state) {
  const a = (state && state.attributes) || {};
  return a.team_abbr !== undefined || (a.team_name !== undefined && a.opponent_name !== undefined && SPORT_STATES.includes(state.state));
}

const NUMERIC = /^[-+]?(\d+(\.\d*)?|\.\d+)([eE][-+]?\d+)?$/;
/** Is the state a plain number (not a date, a time or a version)? */
export function looksNumeric(state) {
  return !!state && NUMERIC.test(String(state.state).trim());
}
/** A percentage, for which a ring is the natural picture. */
export function looksPercent(state) {
  const a = (state && state.attributes) || {};
  return looksNumeric(state) && (a.unit_of_measurement === '%' || ['battery', 'humidity', 'moisture'].includes(a.device_class));
}
const MOON_PHASES = ['new_moon', 'waxing_crescent', 'first_quarter', 'waxing_gibbous', 'full_moon', 'waning_gibbous', 'last_quarter', 'waning_crescent'];
/** Is this a flight-tracking sensor (FlightRadar24's area sensor, or Flights Above's count or per-plane sensors)? */
export function looksLikeFlights(state) {
  const a = (state && state.attributes) || {};
  return (Array.isArray(a.flights) && a.bounds !== undefined) || Array.isArray(a.radar) || a.in_range !== undefined;
}
/** Is this a moon phase sensor (the Moon integration, Lunar Phase)? Only then is the moon widget offered for it. */
export function looksLikeMoon(state) {
  return !!state && MOON_PHASES.includes(String(state.state).toLowerCase().replace(/\s+/g, '_'));
}
/** Does this look like a Feedreader event entity (what the news widget reads)? */
export function looksLikeNews(state) {
  const a = (state && state.attributes) || {};
  return a.title !== undefined && a.link !== undefined;
}

/**
 * Widgets that can show this entity, best first: [{type, label, slot, kind}]. `registry` is widgets.json. A widget that needs a kind
 * of data Home Assistant has no built-in entity for (sports) is only offered for an entity that really looks like that data.
 */
export function candidatesFor(entityId, state, registry) {
  const domain = entityId.split('.')[0];
  const out = [];
  for (const [type, spec] of Object.entries(registry)) {
    const slots = Object.entries(spec.slots || {});
    if (slots.length !== 1 || !DEFAULTS[type]) continue;
    const [slot, def] = slots[0];
    if (def.kind !== 'entity' && def.kind !== 'entities' && def.kind !== 'feeds') continue;
    if (type === 'message' || type === 'icon' || type === 'table') continue;        // offered under Add > Widgets, not for every entity
    const generic = def.domains.length === 0;
    if (!generic && !def.domains.includes(domain)) continue;
    if (type === 'sports' && !looksLikeSports(state)) continue;
    if (type === 'news' && !looksLikeNews(state)) continue;
    if (type === 'moon' && !looksLikeMoon(state)) continue;
    if (type === 'flights' && !looksLikeFlights(state)) continue;
    if (type === 'progress_ring' && !looksNumeric(state)) continue;
    out.push({ type, label: spec.label, slot, kind: def.kind === 'feeds' ? 'entities' : def.kind, generic });
  }
  // a camera offers the live picture first, then its still (image);
  // an entity-specific widget first, the any-entity "value" last; a sports sensor prefers the sports widget over a plain progress ring.
  // The ring goes first only for something that really is a percentage (battery, humidity, a % unit); otherwise the plain value wins.
  const rank = (c) => (c.type === 'camera' ? -3 : c.type === 'image' ? -2 : c.type === 'sports' ? -1 : c.type === 'progress_ring' ? (looksPercent(state) ? 0 : 3) : c.generic ? 2 : 0);
  return out.sort((a, b) => rank(a) - rank(b));
}

/** Remove a widget. Whatever flowed after it now flows after what it followed, so the layout closes up instead of breaking. */
export function removeWidget(widgets, id) {
  const gone = widgets.find((w) => w.id === id);
  if (!gone) return widgets;
  const goneAfter = gone.flow ? [].concat(gone.flow.after) : [];
  return withoutReferences(widgets.filter((w) => w.id !== id), id).map((w) => {      // rules that looked at it stop looking
    if (!w.flow) return w;
    const flow = { ...w.flow };
    let after = [].concat(flow.after);
    if (after.includes(id)) after = [...new Set([...after.filter((a) => a !== id), ...goneAfter])];
    if (flow.show_if === id) delete flow.show_if;
    if (!after.length) { const next = { ...w }; delete next.flow; return next; }
    flow.after = after.length === 1 ? after[0] : after;
    return { ...w, flow };
  });
}

// ---------------------------------------------------------------- the safe zone
// Items may go all the way to the edge of the canvas. A mirror's frame or rounded corners can hide the outer strip, so anything that
// reaches into it gets a heads-up (the builder asks whether to keep it there or pull it in).

export const SAFE = 40;

/** Does this rect reach into the outer strip? A full-screen item (a video, say) is meant to; it is never flagged. */
export function outsideSafe(rect, margin = SAFE) {
  if (rect.w >= CANVAS_W && rect.h >= CANVAS_H) return false;
  return rect.x < margin || rect.y < margin || rect.x + rect.w > CANVAS_W - margin || rect.y + rect.h > CANVAS_H - margin;
}

/** The widget moved (and shrunk if it must) so it lies inside the safe zone. */
export function pulledInside(widget, rect, margin = SAFE) {
  const w = Math.min(widget.w, CANVAS_W - 2 * margin);
  const h = widget.auto_height ? widget.h : Math.min(widget.h, CANVAS_H - 2 * margin);
  const x = clamp(rect.x, margin, CANVAS_W - margin - w);
  const y = clamp(rect.y, margin, CANVAS_H - margin - Math.min(rect.h, h));
  return placed(widget, { x, y, w, h });
}

// ---------------------------------------------------------------- is the text readable?

// the named colours the player defines (player.css)
export const NAMED_COLORS = { fg: '#f2f2f2', dim: '#8a8a8a', faint: '#5f5f5f', accent: '#6fb4ff', warn: '#ffb347', good: '#5fd38d', bad: '#ff6b6b' };

/** [r, g, b] from #rgb, #rrggbb or rgb(...), or null when it cannot be worked out (names, gradients, images). */
export function parseColor(text) {
  if (typeof text !== 'string') return null;
  const s = text.trim().toLowerCase();
  let m = /^#([0-9a-f]{3})$/.exec(s);
  if (m) return [...m[1]].map((c) => parseInt(c + c, 16));
  m = /^#([0-9a-f]{6})$/.exec(s);
  if (m) return [0, 2, 4].map((i) => parseInt(m[1].slice(i, i + 2), 16));
  m = /^rgb\(\s*(\d+)[ ,]+(\d+)[ ,]+(\d+)\s*\)$/.exec(s);
  return m ? [1, 2, 3].map((i) => Math.min(255, parseInt(m[i], 10))) : null;
}

const luminance = ([r, g, b]) => {
  const f = (v) => { v /= 255; return v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4; };
  return 0.2126 * f(r) + 0.7152 * f(g) + 0.0722 * f(b);
};

/**
 * How readable text is on a background: { ratio, level } with level 'good', 'low' (fine for big text only), 'poor', or 'unknown'
 * (the colour or background could not be worked out, for example a photo). Uses the WCAG contrast ratio; big text (48px, or 36px
 * bold) only needs 3:1.
 */
export function readability(color, background, { opacity = 1, size = 32, weight = 400, theme, ownBackground = false } = {}) {
  // a pane theme brings its own background and its own values for the named colours (player/themes.js); without one nothing changes
  const t = themeColors(theme), named = t ? { ...NAMED_COLORS, ...t.named } : NAMED_COLORS;
  const fg = parseColor(named[color] || color || named.fg), bg = parseColor(t && !ownBackground ? t.bg : background || '#000000');   // with ownBackground the pane's own (black) background is behind the text, not the theme's
  if (!fg || !bg) return { ratio: null, level: 'unknown' };
  const mixed = fg.map((v, i) => v * opacity + bg[i] * (1 - opacity));
  const a = luminance(mixed), b = luminance(bg);
  const ratio = (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
  const big = size >= 48 || (size >= 36 && weight >= 700);
  const need = big ? 3 : 4.5;
  return { ratio: Math.round(ratio * 10) / 10, level: ratio >= need ? 'good' : ratio >= 3 ? 'low' : 'poor' };
}

// ---------------------------------------------------------------- why is a widget empty?

const DAY = 86400000;
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

/**
 * A plain-language reason a bound widget has nothing to show, for the builder to display. `states` maps entity id -> its state object.
 * Only sports has a specific story (it shows games that are live, ended since noon yesterday or in the last 18 hours, tonight, or within the next 7 days).
 */
// What each display is showing right now. A display's select entity says so when it has one and it is working (an automation may have
// changed it); otherwise the pane saved on the display is used. Returns [{ id, name, pane, paneName, known }], one per display, in order.
export function showingNow(displays, states, panes) {
  const names = new Map((panes || []).map((p) => [p.id, p.name]));
  return (displays || []).map((d) => {
    const live = d.entity_id && states && states[d.entity_id];
    const working = live && live.state && live.state !== 'unknown' && live.state !== 'unavailable';
    const pane = working ? live.state : d.pane;
    return { id: d.id, name: d.name, pane, paneName: names.get(pane) || pane || '', known: names.has(pane) };
  });
}

// The displays that are showing one pane (for the "Showing on ..." tag on its card).
export function showingOn(paneId, showing) {
  return (showing || []).filter((s) => s.pane === paneId);
}

// A short text that changes exactly when something visible about "who shows what" changes, so the screen is only redrawn then.
export function showingSignature(showing) {
  return (showing || []).map((s) => s.id + '=' + s.name + '=' + s.pane).join('|');
}

export function whyEmpty(type, entityIds, states, now = Date.now()) {
  if (type !== 'sports') return 'Nothing to show right now.';
  const notes = [];
  for (const id of entityIds.slice(0, 3)) {
    const s = states[id];
    if (!s) { notes.push(id + ' is not available'); continue; }
    const name = (s.attributes && (s.attributes.team_name || s.attributes.friendly_name)) || id;
    const t = Date.parse(s.attributes && s.attributes.date);
    if (['NOT_FOUND', 'BYE'].includes(s.state)) notes.push(name + ': no game scheduled');
    else if (s.state === 'PRE' && !isNaN(t) && t - now >= 7 * DAY) { const d = new Date(t); notes.push(name + ': next game ' + MONTHS[d.getUTCMonth()] + ' ' + d.getUTCDate() + ', shown once it is within a week'); }
    else if (s.state === 'POST' && !isNaN(t) && now - t >= 18 * 3600000) notes.push(name + ': last game is over (a final shows until noon the next day)');
    else notes.push(name + (s.state === 'PRE' ? ': waiting for the next game' : ': ' + s.state));
  }
  return (notes.join('. ') || 'No games right now') + '.';
}

/**
 * A name a person can read for a widget with no name of its own: its kind plus a hint of what it shows
 * (`Text: "SPORTS"`, `Message: "Welcome home"`, `Entity value: Living room`), instead of "text" eight times.
 */
export function widgetLabel(w, registry = {}, entityName = null) {
  if (w.name) return w.name;
  const base = (registry[w.type] && registry[w.type].label) || w.type;
  const o = w.options || {};
  const quoted = typeof o.text === 'string' ? o.text : Array.isArray(o.lines) && typeof o.lines[0] === 'string' ? o.lines[0] : '';
  let snip = (quoted || entityName || '').replace(/\s+/g, ' ').trim();
  if (!snip) return base;
  if (snip.length > 24) snip = snip.slice(0, 23) + '…';
  return base + ': ' + (quoted ? '“' + snip + '”' : snip);
}

/**
 * The names to show for widgets that do not fit. `bad` is the player's list ({widget: id, ...}). Each id becomes the name the user gave
 * the widget, else the readable label (`labelOf`), else the id as a last resort, so a tooltip never says `entity_value_5`.
 */
export function misfitNames(bad, widgets, labelOf = widgetLabel) {
  return bad.map((b) => {
    const w = widgets.find((x) => x.id === b.widget);
    return (w && (w.name || labelOf(w))) || b.widget;
  });
}

const overlapping = (a, b) => a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h;

/**
 * Bring forward ('up') or send back ('down') one widget among those it overlaps. Returns a new list.
 * Paint order is `z` first, then the list order (later draws on top), so the widget takes the highest (lowest) z of the
 * widgets it touches and moves to the end (start) of the list. z 0 is written as no z at all, which keeps pane files tidy.
 */
export function restacked(widgets, id, rects, dir) {
  const i = widgets.findIndex((w) => w.id === id);
  if (i < 0 || !rects.get(id)) return widgets;
  const me = rects.get(id);
  const zs = widgets.filter((w) => w.id !== id && rects.get(w.id) && overlapping(me, rects.get(w.id))).map((w) => w.z || 0);
  const w = { ...widgets[i] };
  const z = dir === 'up' ? (zs.length ? Math.max(...zs) : w.z || 0) : (zs.length ? Math.min(...zs) : w.z || 0);
  if (z > 0) w.z = Math.min(99, z); else delete w.z;
  const out = widgets.filter((x) => x.id !== id);
  if (dir === 'up') out.push(w); else out.unshift(w);
  return out;
}

/**
 * The inspector's "More options" form, read from the pane schema: one field per option of a widget type that is not already
 * edited by a hand-made control (`skip`). Kinds: bool (checkbox), enum (select; values keep their type), int / number
 * (number field with min/max), text, multi (an array of fixed choices: a checkbox each), list (an array of words: one per line).
 * Anything else (objects, odd arrays) is left out rather than guessed at.
 */
export function optionFields(def, skip = []) {
  const props = (def && def.properties) || {};
  const words = (k) => k.charAt(0).toUpperCase() + k.slice(1).replace(/_/g, ' ');
  const out = [];
  for (const [key, p] of Object.entries(props)) {
    if (skip.includes(key)) continue;
    const t = Array.isArray(p.type) ? p.type.filter((x) => x !== 'null')[0] : p.type;
    const f = { key, label: words(key), hint: p.description || '', dflt: p.default };
    if (Array.isArray(p.enum)) Object.assign(f, { kind: 'enum', values: p.enum });
    else if (t === 'boolean') f.kind = 'bool';
    else if (t === 'integer' || t === 'number') Object.assign(f, { kind: t === 'integer' ? 'int' : 'number', min: p.minimum, max: p.maximum });
    else if (t === 'string') Object.assign(f, { kind: 'text', max: p.maxLength, pattern: p.pattern });
    else if (t === 'array' && p.items && Array.isArray(p.items.enum)) Object.assign(f, { kind: 'multi', values: p.items.enum });
    else if (t === 'array' && p.items && p.items.type === 'string') Object.assign(f, { kind: 'list', max: p.maxItems });
    else continue;
    out.push(f);
  }
  return out;
}

/**
 * Turn what a person typed into the value to store, or undefined to remove the option (empty, or the same as the default, so
 * pane files stay tidy). Out-of-range numbers are pulled into range; a text that breaks the schema's pattern is refused (null).
 */
export function optionValue(f, raw) {
  let v;
  if (f.kind === 'bool') v = !!raw;
  else if (f.kind === 'enum') v = f.values[Number(raw)];
  else if (f.kind === 'int' || f.kind === 'number') {
    if (raw === '' || raw == null) return undefined;
    v = Number(raw);
    if (!isFinite(v)) return undefined;
    if (f.kind === 'int') v = Math.round(v);
    if (f.min != null) v = Math.max(f.min, v);
    if (f.max != null) v = Math.min(f.max, v);
  } else if (f.kind === 'text') {
    v = String(raw == null ? '' : raw);
    if (!v.trim()) return undefined;
    if (f.max) v = v.slice(0, f.max);
    if (f.pattern && !new RegExp(f.pattern).test(v)) return null;
  } else if (f.kind === 'multi') v = f.values.filter((x) => (raw || []).includes(x));
  else if (f.kind === 'list') {
    v = String(raw || '').split(/[\n,]/).map((s) => s.trim()).filter(Boolean);
    if (f.max) v = v.slice(0, f.max);
    if (!v.length) return undefined;
  }
  if (f.dflt !== undefined && JSON.stringify(v) === JSON.stringify(f.dflt)) return undefined;
  return v;
}

/**
 * Reasons an upload may be hard on a mirror (about 950 MB of memory, Android 6, its own video player), or [] when it looks fine.
 * `info`: kind ('image' | 'video'), type, name, size (bytes) and, when the browser could read them, width, height, duration (s).
 * Warnings only: the person can still upload. Pictures are shown at most 1080 x 1920, so anything far bigger only costs memory.
 */
export function mediaWarnings(info) {
  const out = [];
  const mb = (n) => Math.round(n / 1048576);
  const type = String(info.type || '').toLowerCase(), name = String(info.name || '').toLowerCase();
  if (info.kind === 'image') {
    const px = (info.width || 0) * (info.height || 0);
    if (px > 4e6) {
      out.push(`It is ${info.width} x ${info.height} (${Math.round(px / 1e5) / 10} megapixels). The mirror unpacks it to about ${mb(px * 4)} MB of memory but never shows more than 1080 x 1920. Shrinking it first keeps the mirror smooth.`);
    }
    if ((type === 'image/gif' || name.endsWith('.gif')) && info.size > 2 * 1048576) {
      out.push(`It is a ${mb(info.size) || 1} MB GIF. Big animated GIFs are slow to draw on the mirror; a short MP4 video loops more smoothly.`);
    }
  } else if (info.kind === 'video') {
    if (type === 'video/webm' || name.endsWith('.webm')) {
      out.push('It is a WebM video. The mirror\'s player handles MP4 (H.264) best; WebM (VP9) may stutter or not play.');
    }
    if ((info.width || 0) * (info.height || 0) > 1920 * 1080) {
      out.push(`It is ${info.width} x ${info.height}. Bigger than 1080p is more than the mirror needs and may stutter; 1080 x 1920 (portrait) is ideal.`);
    }
    if (info.duration > 0 && (info.size * 8) / info.duration > 12e6) {
      out.push(`It streams about ${Math.round((info.size * 8) / info.duration / 1e6)} Mbit/s. Over Wi-Fi, under 8 plays smoothly.`);
    }
  }
  return out;
}

/** Icon names for a search: names that start with a word of the search first, then names that contain it. Pure. */
export function searchIcons(list, query, limit = 60) {
  const q = String(query || '').trim().toLowerCase().replace(/\s+/g, '-');
  if (!q) return list.slice(0, limit);
  const starts = [], inside = [];
  for (const n of list) {
    if (n.startsWith(q)) starts.push(n);
    else if (n.includes(q)) inside.push(n);
    if (starts.length >= limit) break;
  }
  return starts.concat(inside).slice(0, limit);
}

const NO_PREVIEW = new Set(['video']);                      // played by the display app itself; a browser cannot show it (catalogue)

/**
 * The cards to draw, in alphabetical order. Pure. `defaults` is ops.DEFAULTS (the size and look a new widget starts with); a widget with
 * no defaults (status_summary, which has its own rule editor coming) is listed without a preview.
 */
/** Custom widgets (config/glass_panes/widgets/, custom_components/glass_panes/custom_widgets.py) bring their starting box in the registry's
 *  `defaults`; this puts them in DEFAULTS next to the built-ins (and drops ones that are gone), so adding one works the same way. */
export function addCustomDefaults(registry) {
  Object.keys(DEFAULTS).filter((t) => t.startsWith('custom:')).forEach((t) => { delete DEFAULTS[t]; });
  Object.entries(registry || {}).forEach(([t, spec]) => { if (t.startsWith('custom:') && spec && spec.defaults) DEFAULTS[t] = spec.defaults; });
}

export function catalogueEntries(registry, defaults = DEFAULTS) {
  return Object.entries(registry).map(([type, spec]) => {
    const d = defaults[type] || null;
    const slots = Object.entries(spec.slots || {}).map(([name, s]) => ({ name, label: s.label || name, required: s.required !== false }));
    const widget = d ? { id: 'demo', type, x: 0, y: 0, w: d.w, h: d.h, ...(d.auto_height ? { auto_height: true } : {}), ...(d.style ? { style: d.style } : {}), options: d.options || {} } : null;
    return {
      type, label: spec.label || type, description: spec.description || '', needs: spec.needs || '', slots, custom: !!spec.custom,
      pane: widget && !NO_PREVIEW.has(type) ? { id: 'catalogue_' + type, name: type, widgets: [widget] } : null,
      box: d ? { w: d.w, h: d.h, auto: !!d.auto_height } : null,
    };
  }).sort((a, b) => a.label.localeCompare(b.label));
}


/** Does a widget's catalogue card match what someone typed? Every word must appear in its name, description, what it needs or its type. */
export function widgetMatches(entry, query, extra = '') {
  const hay = [entry.label, entry.description, entry.needs, entry.type.replace(/_/g, ' '), extra].join(' ').toLowerCase();
  return String(query).toLowerCase().split(/\s+/).filter(Boolean).every((word) => hay.includes(word));
}

/**
 * "needs: ..." for a widget whose required slots have nothing bound yet, else ''. `bound` is that widget's bindings ({slot: entity | [..]}).
 * It uses the registry's plain-words `needs` (for example "a weather entity"), or the slot labels.
 */
export function missingBinding(widget, bound, registry) {
  const spec = registry[widget.type] || {};
  const slots = Object.entries(spec.slots || {}).filter(([, s]) => s.required === true);
  if (!slots.length) return '';
  const has = (v) => (Array.isArray(v) ? v.length > 0 : !!v);
  if (slots.every(([name]) => has((bound || {})[name]))) return '';
  return 'needs: ' + (spec.needs || slots.map(([, s]) => (s.label || '').toLowerCase()).join(', '));
}

// ---------------------------------------------------------------- reusable widget groups
// A group is a set of widgets saved by name (with what they are bound to) to drop into any pane. Both directions are pure.


// ---- sharing: what goes in a shared file. Uploaded pictures and an art pond's own cut-outs live on one Home Assistant, so they stay
// home (the same list as groups.HOME_ONLY_OPTIONS on the integration's side; a test compares them).
export const HOME_ONLY_OPTIONS = ['media', 'pieces'];

/** The widgets without what only makes sense on this Home Assistant. The originals are not changed. */
export function shareableWidgets(widgets) {
  return widgets.map((w) => {
    if (!w.options || !HOME_ONLY_OPTIONS.some((k) => k in w.options)) return w;
    const options = { ...w.options };
    HOME_ONLY_OPTIONS.forEach((k) => { delete options[k]; });
    return { ...w, options };
  });
}

/** A saved set as a file to share: its widgets and their looks, never what they are bound to. */
export function setFile(group) {
  return { glass_panes_set: 1, set: { name: group.name, description: group.description || '', widgets: shareableWidgets(group.widgets) } };
}

/** What a set file holds ({ name, widgets }), or { error } in plain words when it is not one. The integration checks the widgets. */
export function readSetFile(doc) {
  const s = doc && doc.glass_panes_set === 1 ? doc.set : null;
  if (!s || typeof s !== 'object') return { error: doc && doc.glass_panes_pane === 1 ? 'That is a whole pane. Import it from the pane list instead.' : 'That file is not a shared Lemon Glass Panes set.' };
  if (typeof s.name !== 'string' || !s.name.trim() || !Array.isArray(s.widgets) || !s.widgets.length) return { error: 'That set file has no name or no widgets.' };
  return { name: s.name.trim().slice(0, 80), widgets: shareableWidgets(s.widgets) };
}

/**
 * The widgets chosen by `ids`, ready to save as a group: positions made relative to the group's top-left corner, links to widgets outside
 * the group removed (a "place below" of something not in the group, a show-when rule that waits on it), and their bindings alongside.
 * Returns { widgets, bindings } or null when nothing is chosen.
 */
export function groupFrom(widgets, ids, bindings = {}) {
  const chosen = widgets.filter((w) => ids.includes(w.id)).map(copy);
  if (!chosen.length) return null;
  const inside = new Set(chosen.map((w) => w.id));
  const left = Math.min(...chosen.map((w) => w.x)), top = Math.min(...chosen.map((w) => w.y));
  const out = chosen.map((w) => {
    w.x -= left; w.y -= top;
    if (w.flow) {
      const after = [].concat(w.flow.after).filter((a) => inside.has(a));
      if (!after.length) delete w.flow;
      else { w.flow.after = after.length === 1 ? after[0] : after; if (w.flow.show_if && !inside.has(w.flow.show_if)) delete w.flow.show_if; }
    }
    if (w.show_when) {
      const conditions = w.show_when.conditions.filter((c) => !c.widget || inside.has(c.widget));
      if (conditions.length) w.show_when = { ...w.show_when, conditions }; else delete w.show_when;
    }
    return w;
  });
  const kept = {};
  out.forEach((w) => { if (bindings[w.id] && Object.keys(bindings[w.id]).length) kept[w.id] = copy(bindings[w.id]); });
  return { widgets: out, bindings: kept };
}

/**
 * A saved group placed into a pane: every widget gets a new id that is free in the pane (links between them are re-pointed), and the
 * whole group lands at the first free spot that fits it, so it never covers anything. Returns { widgets, bindings, ids }.
 */
export function groupDrop(group, existing, grid = GRID) {
  const taken = [...existing];
  const map = new Map();
  group.widgets.forEach((w) => {
    const id = uniqueWidgetId(w.id, taken);
    map.set(w.id, id);
    taken.push({ id });
  });
  const width = Math.min(CANVAS_W, Math.max(...group.widgets.map((w) => w.x + w.w)));
  const height = Math.min(CANVAS_H, Math.max(...group.widgets.map((w) => w.y + w.h)));
  const spot = freeSpot(existing, width, height, grid);
  const widgets = group.widgets.map((src) => {
    const w = copy(src);
    w.id = map.get(src.id);
    w.x = clamp(Math.round(w.x + spot.x), 0, CANVAS_W - w.w); w.y = clamp(Math.round(w.y + spot.y), 0, CANVAS_H - w.h);
    if (w.flow) {
      const after = [].concat(w.flow.after).map((a) => map.get(a) || a);
      w.flow.after = after.length === 1 ? after[0] : after;
      if (w.flow.show_if) w.flow.show_if = map.get(w.flow.show_if) || w.flow.show_if;
    }
    if (w.show_when) w.show_when.conditions = w.show_when.conditions.map((c) => (c.widget ? { ...c, widget: map.get(c.widget) || c.widget } : c));
    return w;
  });
  const bindings = {};
  Object.entries(group.bindings || {}).forEach(([id, slots]) => { if (map.has(id)) bindings[map.get(id)] = copy(slots); });
  return { widgets, bindings, ids: widgets.map((w) => w.id) };
}

// ---------------------------------------------------------------- art pond pieces (the person's own cut-outs)

export const POND_ROLES = ['base', 'accent', 'edge'];
/** The art pond's pieces with `media` moved on to its next role: not used -> base -> accent -> edge -> not used. Returns a new list. */
export function cyclePiece(pieces, media) {
  const list = (Array.isArray(pieces) ? pieces : []).filter((p) => p && p.media);
  const at = list.findIndex((p) => p.media === media);
  if (at < 0) return list.concat([{ media, role: 'base' }]);
  const next = POND_ROLES[POND_ROLES.indexOf(list[at].role || 'base') + 1];
  return next ? list.map((p, i) => (i === at ? { media, role: next } : p)) : list.filter((p, i) => i !== at);
}

// ---------------------------------------------------------------- looks: named presets from the widget registry (schema/widgets.json `looks`)
// A look sets a few options and style keys together (Digital, Thin, Clock face...). Nothing new is stored on the widget: picking a look just
// writes those options and style keys, so a pane stays plain schema and an agent can do the same with update_widget.

/** Every option and style key that some look of this type sets (so switching looks can clear the previous look's keys). */
function lookKeys(looks) {
  const opt = new Set(), sty = new Set();
  (looks || []).forEach((l) => { Object.keys(l.options || {}).forEach((k) => opt.add(k)); Object.keys(l.style || {}).forEach((k) => sty.add(k)); });
  return { opt, sty };
}

/**
 * The id of the look a widget is wearing, or null when its settings match none of them ("custom"). A look matches when every option and
 * style key it sets has that value (`defaults` maps option keys to their schema defaults); when several match, the one that sets the most wins
 * (a plain digital clock is Digital, one with Thin's weight and spacing is Thin).
 */
export function lookOf(widget, looks, defaults = {}) {
  const o = widget.options || {}, s = widget.style || {};
  const size = (l) => Object.keys(l.options || {}).length + Object.keys(l.style || {}).length;
  const hits = (looks || []).filter((l) => Object.entries(l.options || {}).every(([k, v]) => (o[k] !== undefined ? o[k] : defaults[k]) === v)
    && Object.entries(l.style || {}).every(([k, v]) => s[k] === v));
  hits.sort((x, y) => size(y) - size(x));
  return hits.length ? hits[0].id : null;
}

/**
 * A copy of the widget wearing look `id`: the look's options and style set, options equal to their default dropped, and a style value
 * another look put there removed (so Thin back to Digital loses Thin's weight; a weight the person chose by hand stays).
 */
export function withLook(widget, looks, id, defaults = {}) {
  const look = (looks || []).find((l) => l.id === id);
  if (!look) return widget;
  const { opt } = lookKeys(looks);
  const options = { ...(widget.options || {}) }, style = { ...(widget.style || {}) };
  opt.forEach((k) => {
    const v = (look.options || {})[k];
    if (v === undefined || v === defaults[k]) delete options[k]; else options[k] = v;
  });
  (looks || []).forEach((l) => Object.entries(l.style || {}).forEach(([k, v]) => { if (style[k] === v) delete style[k]; }));
  Object.assign(style, look.style || {});
  const out = { ...widget, options, style };
  if (!Object.keys(options).length) delete out.options;
  if (!Object.keys(style).length) delete out.style;
  return cardBox(calendarGridBox(out, widget));
}

// Flip cards fill their box, so picking a card look gives the box a card-like shape: at least this wide, and at least this tall for
// its width (only ever bigger, kept on the canvas, "grow to fit" off). A Date line is 40 px tall; a card stack in that would be tiny.
const CARD_MIN = { stack: { w: 320, ratio: 1.0 }, big: { w: 320, ratio: 0.9 }, row: { w: 520, ratio: 0.3 }, flip: { w: 440, ratio: 0.5 }, sticky: { w: 480, ratio: 0.5 } };
export function cardBox(widget) {
  const o = widget.options || {};
  let m = widget.type === 'date' ? CARD_MIN[o.cards] : widget.type === 'clock' && o.style === 'flip' ? CARD_MIN.flip
    : widget.type === 'todo_list' && o.look === 'sticky' ? CARD_MIN.sticky : null;      // sticky notes fill a fixed box too
  if (!m) return widget;
  const out = { ...widget };
  delete out.auto_height;
  out.w = Math.min(CANVAS_W, Math.max(out.w || 0, m.w));
  out.h = Math.min(CANVAS_H, Math.max(out.h || 0, Math.ceil(out.w * m.ratio / GRID) * GRID));
  out.x = Math.max(0, Math.min(out.x || 0, CANVAS_W - out.w));
  out.y = Math.max(0, Math.min(out.y || 0, CANVAS_H - out.h));
  return out;
}

// A calendar grid fills its box exactly (it never grows to fit), so picking a grid look gives the box room for one: "grow to fit" off,
// and at least this size (wider boxes keep their width; a box is only ever made bigger, and kept on the canvas).
const CAL_GRID_MIN = { month: { w: 480, ratio: 0.85 }, two_weeks: { w: 600, ratio: 0.5 }, week: { w: 600, ratio: 0.4 } };
export function calendarGridBox(widget, before) {
  if (widget.type !== 'calendar_agenda') return widget;
  const m = CAL_GRID_MIN[(widget.options || {}).view];
  // back from a grid to the list: the list grows to fit its events again, as a new calendar widget does
  if (!m) return before && CAL_GRID_MIN[(before.options || {}).view] ? { ...widget, auto_height: true } : widget;
  const out = { ...widget };
  delete out.auto_height;
  out.w = Math.min(CANVAS_W, Math.max(out.w || 0, m.w));
  out.h = Math.min(CANVAS_H, Math.max(out.h || 0, Math.ceil(out.w * m.ratio / GRID) * GRID));
  out.x = Math.max(0, Math.min(out.x || 0, CANVAS_W - out.w));
  out.y = Math.max(0, Math.min(out.y || 0, CANVAS_H - out.h));
  return out;
}

/** What to say when a calendar grid is set to event names but has no room for them, so its days show dots ('' when the names fit). */
export function calendarNamesNote(widget, now = new Date()) {
  const o = widget.options || {};
  if (widget.type !== 'calendar_agenda' || o.cell !== 'titles' || !CAL_GRID_MIN[o.view]) return '';
  const lead = (new Date(now.getFullYear(), now.getMonth(), 1).getDay() - (o.week_start === 'mon' ? 1 : 0) + 7) % 7;
  const month = Math.ceil((lead + new Date(now.getFullYear(), now.getMonth() + 1, 0).getDate()) / 7);
  const size = (widget.style || {}).size, rows = o.view === 'month' ? month : o.view === 'two_weeks' ? 2 : 1;
  const names = (opts, s = size) => sideLayout(opts, widget.w || 0, widget.h || 0, s, rows).L.useTitles;
  if (names(o)) return '';
  const side = o.agenda_side === 'left' || o.agenda_side === 'right';
  const also = side && names({ ...o, agenda_side: 'none' }) ? ', or turn off Today\u2019s events beside the grid'
    : o.face === 'poster' && names({ ...o, face: 'plain' }) ? ', or pick the Plain style'
      : o.face !== 'poster' && (size || 32) > 28 && names(o, 28) ? ', or make its text smaller' : '';
  return 'No room for event names, so the days show dots. Make the calendar bigger' + also + '.';
}

// ---------------------------------------------------------------- Home Assistant dashboards (New pane, From a dashboard; the dashboard widget)

/** The views of a dashboard's config (lovelace/config) as [{path, title}]: a view's own path, else its number, like Home Assistant's address. */
export function dashboardViews(config) {
  const views = (config && Array.isArray(config.views)) ? config.views : [];
  return views.map((v, i) => ({ path: (v && typeof v.path === 'string' && v.path) ? v.path : String(i), title: (v && v.title) || ('View ' + (i + 1)), subview: !!(v && v.subview) }));
}

/** A dashboard widget's address from a dashboard (its url_path, null or '' for the default one) and a view path. */
export function dashboardPath(urlPath, viewPath) {
  return (urlPath || 'lovelace') + (viewPath != null && viewPath !== '' ? '/' + viewPath : '');
}

// The cards the mirror app draws itself (Vitro's own lists, mirror-app/vitro compat/VitroSupport.kt: CORE_CARD_TYPES and HACS_CARD_TYPES).
// Anything else on a view is drawn by Home Assistant's frontend in a browser box on the mirror. A guide for the builder only: the app
// decides for itself, and some options of a listed card (an entities card's header, say) also need the browser.
const NATIVE_CARDS = new Set(['tile', 'entities', 'glance', 'button', 'heading', 'clock', 'sensor', 'history-graph', 'gauge', 'thermostat',
  'weather-forecast', 'markdown', 'picture', 'picture-entity', 'picture-glance', 'media-control', 'grid', 'horizontal-stack', 'vertical-stack',
  'conditional', 'entity-filter', 'entity', 'light', 'alarm-panel', 'todo-list', 'statistics-graph', 'area', 'picture-elements', 'humidifier',
  'calendar', 'logbook',
  'custom:mushroom-entity-card', 'custom:mushroom-light-card', 'custom:mushroom-title-card', 'custom:mushroom-chips-card',
  'custom:mushroom-template-card', 'custom:mushroom-climate-card', 'custom:mushroom-fan-card', 'custom:mushroom-cover-card',
  'custom:mushroom-person-card', 'custom:bubble-card', 'custom:mini-graph-card', 'custom:clock-weather-card', 'custom:modern-circular-gauge',
  'custom:bar-card', 'custom:mushroom-media-player-card', 'custom:mushroom-lock-card', 'custom:mushroom-alarm-control-panel-card',
  'custom:mushroom-vacuum-card', 'custom:mushroom-humidifier-card', 'custom:mushroom-number-card', 'custom:mushroom-select-card',
  'custom:mini-media-player', 'custom:auto-entities', 'custom:stack-in-card', 'custom:vertical-stack-in-card', 'custom:layout-card']);

/** The card types on a dashboard view the mirror app can't draw itself (each once, in order). A view made by a strategy has no saved
 *  cards: ['strategy']. */
export function browserCards(view) {
  if (!view) return [];
  if (view.strategy) return ['strategy'];
  const out = [];
  const walk = (card) => {
    if (!card || typeof card !== 'object') return;
    const type = typeof card.type === 'string' ? card.type : '';
    if (type && !NATIVE_CARDS.has(type) && !out.includes(type)) out.push(type);
    (Array.isArray(card.cards) ? card.cards : []).forEach(walk);
    if (card.card) walk(card.card);
  };
  (view.cards || []).forEach(walk);
  (view.sections || []).forEach((s) => ((s && s.cards) || []).forEach(walk));
  return out;
}

/**
 * Looks to offer for a widget: a look marked `dev` in widgets.json (a developer preview) shows only in developer mode, or when the
 * widget already wears it. Pure, for tests.
 */
export function shownLooks(looks, current, dev = false) {
  return (looks || []).filter((l) => !l.dev || dev || l.id === current);
}

// How much keeps moving on a pane, widget by widget: [weight, label] or null. Falling petals and sparkles redraw all the time; a
// seconds flip clock flips every second.
const MOTION = {
  clock: (o) => (o.style === 'flip' ? [o.show_seconds ? 2 : 1, 'flip clock'] : null),
  date: (o) => (o.cards && o.cards !== 'none' ? [1, 'flip date'] : null),
  sparkles: (o) => [o.whole_screen ? 3 : 2, 'sparkles'],
  petals: (o) => (o.motion === 'still' ? null : [2, 'petals']),
  art_pond: () => [1, 'pond'],
  weather_particles: () => [2, 'weather particles'],
  radar: (o) => (o.animate === 'off' ? null : [1, 'radar loop']),
  slideshow: (o) => (o.fade === false ? null : [1, 'slideshow']),
  now_playing: (o) => (o.style === 'vinyl' ? [1, 'spinning record'] : null),
};
export const MOTION_LIMIT = 5;

/**
 * The moving parts of a pane and their weight: { score, parts: ['sparkles x3', 'petals'], heavy }. heavy (score >= MOTION_LIMIT)
 * means the mirror will likely lag on it (Nov 29, 2026: a stress pane with many sparkles and petals and a seconds flip clock
 * stuttered). Pure, for tests and the builder's warning on the canvas.
 */
export function motionLoad(pane) {
  let score = 0;
  const counts = new Map();
  const add = (w, label) => { score += w; counts.set(label, (counts.get(label) || 0) + 1); };
  ((pane && pane.widgets) || []).forEach((w) => {
    const f = MOTION[w.type];
    const r = f && f(w.options || {});
    if (r) add(r[0], r[1]);
  });
  if (pane && pane.photo_background && pane.photo_background.folder) add(1, 'photo background');
  const parts = [...counts].map(([label, n]) => (n > 1 ? label + ' x' + n : label));
  return { score, parts, heavy: score >= MOTION_LIMIT };
}

/**
 * The mirror's diary as the Show log dialog lists it (issue #34): the kinds it holds (for the filter), the last `limit` lines of one kind
 * (or all), each with its time, and the same lines as plain text for Copy. `when(e)` formats an event's time; by default the clock time
 * when the mirror sent one (`ms`), else seconds since the app started (`t`).
 */
export function logView(events, kind = '', limit = 100, when = null) {
  const list = Array.isArray(events) ? events.filter((e) => e && typeof e === 'object') : [];
  const kinds = [...new Set(list.map((e) => String(e.kind || '')).filter(Boolean))].sort();
  const shown = (kind ? list.filter((e) => e.kind === kind) : list).slice(-Math.max(1, limit));
  const time = when || ((e) => (Number(e.ms) > 0 ? new Date(Number(e.ms)).toLocaleTimeString() : Number.isFinite(Number(e.t)) ? Number(e.t) + ' s after start' : ''));
  const rows = shown.map((e) => ({ when: time(e), kind: String(e.kind || ''), detail: String(e.detail || '') }));
  return { kinds, rows, total: list.length, text: rows.map((r) => [r.when, r.kind, r.detail].filter(Boolean).join('  ')).join('\n') };
}

// ---------------------------------------------------------------- ha_card: one card picked from a dashboard

/** The cards on a dashboard view a person can pick from (its own cards and those in its sections; a stack counts as one card). */
export function viewCards(view) {
  if (!view || typeof view !== 'object') return [];
  const out = [];
  (Array.isArray(view.cards) ? view.cards : []).forEach((c) => { if (c && typeof c.type === 'string') out.push(c); });
  (Array.isArray(view.sections) ? view.sections : []).forEach((s) => ((s && Array.isArray(s.cards)) ? s.cards : []).forEach((c) => {
    if (c && typeof c.type === 'string' && c.type !== 'heading') out.push(c);
  }));
  return out;
}

/** A card in a list: what it is and what it shows ("Mushroom entity card · sensor.outside"). */
export function cardLabel(card) {
  const kind = cardName(card);
  const what = card && (card.title || card.name || card.heading || card.entity || (Array.isArray(card.entities) && card.entities.length
    ? (typeof card.entities[0] === 'string' ? card.entities[0] : card.entities[0] && card.entities[0].entity) + (card.entities.length > 1 ? ' +' + (card.entities.length - 1) : '') : ''));
  return what ? kind + ' · ' + what : kind;
}

/**
 * The button-card and decluttering-card templates a card uses, taken from the dashboard it is on (those cards look their templates
 * up on their own dashboard, so a card picked from one needs them along). Follows a template that uses another template. Returns
 * { button_card_templates?, decluttering_templates? } with only what is used; {} when it uses none.
 */
export function usedTemplates(card, config) {
  const out = {};
  const want = (key, name) => {
    const all = config && config[key];
    if (typeof name !== 'string' || !all || typeof all[name] !== 'object' || (out[key] && out[key][name])) return;
    (out[key] = out[key] || {})[name] = all[name];
    if (key === 'button_card_templates') [].concat(all[name].template || []).forEach((n) => want(key, n));   // a template on a template
    walk(all[name]);                                                                                           // cards inside a template
  };
  const walk = (node) => {
    if (Array.isArray(node)) { node.forEach(walk); return; }
    if (!node || typeof node !== 'object') return;
    if (node.type === 'custom:button-card') [].concat(node.template || []).forEach((n) => want('button_card_templates', n));
    if (node.type === 'custom:decluttering-card') want('decluttering_templates', node.template);
    Object.values(node).forEach((v) => { if (v && typeof v === 'object') walk(v); });
  };
  walk(card);
  return out;
}

/**
 * The pane turned to the other shape (tall 1080 x 1920 <-> wide 1920 x 1080). Widgets keep their size, so text still fits its box, and
 * their centre moves to the same share of the new canvas, and one flush with an edge stays flush: a corner widget stays in its corner. A widget that filled the width
 * (or the height, or the whole pane: a background, a video, a dashboard) fills the new one; anything too big is cut to fit. Nothing
 * else changes, and the original pane is not touched. Widgets can overlap afterwards: the person tidies the layout.
 */
export function reshapePane(pane, wide, grid = GRID) {
  const out = copy(pane);
  const from = isWide(pane) ? WIDE : TALL, to = wide ? WIDE : TALL;
  out.canvas = { ...to };
  if (from === to) return out;
  const fits = (v, lo, hi) => Math.min(Math.max(v, lo), Math.max(lo, hi));
  (out.widgets || []).forEach((w) => {
    const cx = (w.x + w.w / 2) / from.width, cy = (w.y + w.h / 2) / from.height;
    const right = w.x > 0 && w.x + w.w >= from.width, bottom = w.y > 0 && w.y + w.h >= from.height;   // flush with that edge
    w.w = w.w >= from.width ? to.width : Math.min(w.w, to.width);
    w.h = w.h >= from.height ? to.height : Math.min(w.h, to.height);
    w.x = right ? to.width - w.w : w.x <= 0 ? 0 : fits(snap(cx * to.width - w.w / 2, grid), 0, to.width - w.w);
    w.y = bottom ? to.height - w.h : w.y <= 0 ? 0 : fits(snap(cy * to.height - w.h / 2, grid), 0, to.height - w.h);
  });
  return out;
}
