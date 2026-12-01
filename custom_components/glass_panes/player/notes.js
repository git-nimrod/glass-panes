// Sticky notes: the To-do list widget's look `sticky`. Each open item of a Home Assistant to-do list is a paper note, all notes the same
// size (from the widget's box and max_items, never from what is written or how many there are), in one colour or a mix. An empty list
// shows nothing at all. Loaded only by a pane that uses the look.
import { clear, el, MONTHS } from './util.js';
import { ensureCss } from './css.js';

export const NOTE_COLORS = { yellow: '#fff59d', pink: '#f8bbd0', blue: '#b3e5fc', green: '#c8e6c9', orange: '#ffe0b2' };
const MIX = Object.keys(NOTE_COLORS);
const TILT = [-2, 1.5, -1, 2, -1.5, 1];

const CSS = `.gp-notes{position:absolute;inset:0;display:flex;flex-wrap:wrap;align-content:flex-start}
.gp-note{position:relative;box-sizing:border-box;overflow:hidden;color:#1d1d1b;border-radius:.06em;box-shadow:0 .12em .3em rgba(0,0,0,.5);line-height:1.12}
.gp-note-t{display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:3;overflow:hidden;overflow-wrap:anywhere}
.gp-note-d{font-family:system-ui,sans-serif;font-size:.5em;opacity:.7;margin-top:.3em;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.gp-note-due{position:absolute;right:.35em;bottom:.3em;font:600 .42em system-ui,sans-serif;padding:.1em .5em;border-radius:1em;background:rgba(0,0,0,.12)}
.gp-note-late{background:#c62828;color:#fff}`;

// The grid that gives the biggest square notes with room for `max` of them in a w x h box: { cols, side, gap }. Pure, for tests.
export function notesLayout(w, h, max) {
  let best = { cols: 1, side: 0, gap: 0 };
  for (let cols = 1; cols <= max; cols++) {
    const rows = Math.ceil(max / cols), side = Math.min(w / (cols + 0.12 * (cols - 1)), h / (rows + 0.12 * (rows - 1)));
    if (side > best.side + 0.01) best = { cols, side, gap: side * 0.12 };
  }
  return best;
}

// Due date first (soonest first), then the rest in the list's own order.
export function notesOrder(items) {
  const key = (it) => (it.due ? String(it.due) : '￿');
  return items.map((it, i) => [it, i]).sort((a, b) => (key(a[0]) < key(b[0]) ? -1 : key(a[0]) > key(b[0]) ? 1 : a[1] - b[1])).map((x) => x[0]);
}

// The chip on a note: Late, Today, Tomorrow, a weekday within the week, else "Dec 1". `today` is { y, mo, d } in the display's zone;
// `due` is a date (2026-12-01) or a date and time, of which only the day counts.
export function dueLabel(due, today) {
  const m = /^(\d{4})-(\d{2})-(\d{2})/.exec(String(due || ''));
  if (!m) return null;
  const days = Math.round((Date.UTC(+m[1], m[2] - 1, +m[3]) - Date.UTC(today.y, today.mo - 1, today.d)) / 86400000);
  if (days < 0) return 'Late';
  if (days === 0) return 'Today';
  if (days === 1) return 'Tomorrow';
  if (days < 7) return ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'][new Date(Date.UTC(+m[1], m[2] - 1, +m[3])).getUTCDay()];
  return MONTHS[m[2] - 1] + ' ' + +m[3];
}

// The To-do list widget (moved here from widgets.js on Nov 29, 2026, so the player's start-up code does not carry it): the plain list,
// or the sticky notes.
export function todo_list(ctx) {
  if (ctx.opts.look === 'sticky') { stickyNotes(ctx); return; }
  const o = ctx.opts, entity = ctx.slots.list;
  const render = async () => {
    if (!entity) { clear(ctx.root); return; }
    const res = await ctx.data.service('todo', 'get_items', { entity_id: entity, status: 'needs_action' });
    const items = (res && res.service_response && res.service_response[entity] && res.service_response[entity].items) || [];
    clear(ctx.root);
    // the list could not be read (unavailable, or Home Assistant refused the call): say so; an empty list stays as it was
    if (!res || !res.service_response || !res.service_response[entity]) { ctx.root.style.display = ''; ctx.root.appendChild(el('div', 'gp-row gp-dim', 'To-do list unavailable')); return; }
    ctx.root.style.display = items.length || !o.hide_when_empty ? '' : 'none';
    items.slice(0, o.max_items || 3).forEach((it) => {
      const row = el('div', 'gp-row');
      row.textContent = (o.bullets === false ? '' : '•  ') + it.summary;
      ctx.root.appendChild(row);
    });
  };
  ctx.refresh(render, [entity], 300000);
}

export function stickyNotes(ctx) {
  const o = ctx.opts, entity = ctx.slots.list, max = o.max_items || 3;
  ensureCss(ctx.root, 'gp-notes-css', CSS);
  ctx.root.style.height = ctx.h + 'px';
  const L = notesLayout(ctx.w, ctx.h, max);
  const render = async () => {
    // no list, an unavailable list or an empty one: nothing on the glass (the builder names the problem; a refused call is logged)
    const s = entity ? await ctx.data.state(entity) : null;
    const res = s && !/^(unavailable|unknown)$/.test(s.state) ? await ctx.data.service('todo', 'get_items', { entity_id: entity, status: 'needs_action' }) : null;
    const items = (res && res.service_response && res.service_response[entity] && res.service_response[entity].items) || [];
    clear(ctx.root);
    // a bound list that could not be read: one plain line with the reason, not an empty space (an unbound widget still shows nothing)
    if (entity && (!res || !res.service_response || !res.service_response[entity])) { ctx.root.style.display = ''; ctx.root.appendChild(el('div', 'gp-row gp-dim', 'To-do list unavailable')); return; }
    ctx.root.style.display = items.length ? '' : 'none';
    if (!items.length) return;                              // nothing to do: no note at all, not even an empty one
    const box = el('div', 'gp-notes');
    box.style.gap = L.gap + 'px';
    box.style.justifyContent = ctx.style.align === 'right' ? 'flex-end' : ctx.style.align === 'center' ? 'center' : 'flex-start';
    box.style.fontSize = (ctx.style.size || Math.round(L.side * 0.17)) + 'px';
    if (!ctx.style.font) box.style.fontFamily = "'gp-grape-nuts', 'Grape Nuts', cursive";
    const today = ctx.time.parts(new Date());
    notesOrder(items).slice(0, max).forEach((it, i) => {
      const n = el('div', 'gp-note');
      const color = NOTE_COLORS[o.note_color] || NOTE_COLORS[MIX[i % MIX.length]];
      n.style.cssText = 'width:' + L.side + 'px;height:' + L.side + 'px;padding:' + (L.side * 0.09) + 'px;background:' + color + ';transform:rotate(' + TILT[i % TILT.length] + 'deg)';
      n.appendChild(el('div', 'gp-note-t', it.summary || ''));
      if (it.description) n.appendChild(el('div', 'gp-note-d', it.description));
      const due = dueLabel(it.due, today);
      if (due) n.appendChild(el('span', 'gp-note-due' + (due === 'Late' ? ' gp-note-late' : ''), due));
      box.appendChild(n);
    });
    ctx.root.appendChild(box);
  };
  ctx.refresh(render, entity ? [entity] : [], 300000);
}
