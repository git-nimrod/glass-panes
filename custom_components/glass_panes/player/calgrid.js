// Calendar grid views (calendar_agenda view: month / two_weeks / week). Loaded only when a pane uses one, so the player's
// start-up code stays small on the mirror.
import { clear, el, FULL_MONTHS, MONTHS } from './util.js';
import { ensureCss } from './css.js';
import { isoWeek } from './timebits.js';

// This feature's styles, put into the page (or the builder's preview) the first time it draws, so panes that do not use it
// never load them (they used to sit in player.css, which every pane loads).
const CSS = `.gp-cal{display:flex;flex-direction:column;overflow:hidden;line-height:1}
.gp-cal-head{flex:none;font-size:1.05em;line-height:1.2;height:1.26em;margin-bottom:.26em;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;letter-spacing:.03em}
.gp-cal-grid{flex:1 1 auto;min-height:0;display:grid;grid-template-columns:repeat(7,minmax(0,1fr));gap:.12em}
.gp-cal-wd{color:var(--gp-dim);font-size:.55em;line-height:1.3;height:1.3em;padding-bottom:.3em;letter-spacing:.1em;text-transform:uppercase;text-align:center;white-space:nowrap;overflow:hidden}
.gp-cal-day{min-width:0;min-height:0;overflow:hidden;text-align:center;padding-top:.12em;box-sizing:border-box}
.gp-cal-titles .gp-cal-day{text-align:left;border-top:1px solid var(--gp-line2)}
.gp-cal-titles .gp-cal-num{display:table;margin-bottom:.14em}
.gp-cal-num{font-size:.8em;line-height:1.5;height:1.5em;display:inline-block;min-width:1.5em;padding:0 .2em;box-sizing:border-box;text-align:center;border-radius:.75em;white-space:nowrap}
.gp-cal-today .gp-cal-num{background:var(--gp-fg);font-weight:600}
.gp-cal-past{opacity:.5}
.gp-cal-other{opacity:.3}
.gp-cal-dotrow{display:flex;justify-content:center;align-items:center;flex-wrap:nowrap;gap:.12em;height:.4em;margin-top:.05em;overflow:hidden}
.gp-cal-dot{flex:none;width:.26em;height:.26em;border-radius:50%;background:var(--gp-fg)}
.gp-cal-plus{flex:none;font-size:.4em;line-height:1;color:var(--gp-dim)}
.gp-cal-ev,.gp-cal-more{font-size:.52em;line-height:1.3;height:1.3em;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.gp-cal-allday{padding:0 .3em;border-radius:.25em;background:rgba(127,127,127,.22)}
.gp-cal-more{color:var(--gp-dim)}
.gp-cal-wrapnames .gp-cal-ev{white-space:normal;height:auto;overflow-wrap:anywhere;text-overflow:clip;margin:0 .08em .18em;padding:.1em .3em;border-radius:.28em;background:color-mix(in srgb,currentColor 16%,transparent)}
.gp-cal-wrapnames .gp-cal-ev.gp-cal-allday{background:color-mix(in srgb,currentColor 28%,transparent)}
.gp-cal-wrapnames .gp-cal-ev.gp-cal-clamp{display:-webkit-box;-webkit-box-orient:vertical;overflow:hidden}
.gp-cal-wrap{display:flex;align-items:flex-start;overflow:hidden}
.gp-cal-side-left{flex-direction:row}
.gp-cal-side-right{flex-direction:row-reverse}
.gp-cal-wrap>.gp-cal{flex:none}
.gp-cal-agenda{flex:none;overflow:hidden;line-height:1.4;box-sizing:border-box}
.gp-cal-ag-title{font-size:1.05em;line-height:1.2;height:1.2em;margin-bottom:.09em;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.gp-cal-ag-day{font-size:.7em;line-height:2;height:2em;color:var(--gp-dim);letter-spacing:.12em;text-transform:uppercase;white-space:nowrap}
.gp-cal-ag-space{height:1.4em}
.gp-cal-ag-ev{display:flex;gap:.5em;height:1.4em;line-height:1.4;white-space:nowrap;overflow:hidden}
.gp-cal-ag-ev.gp-cal-allday{background:none;padding:0}
.gp-cal-ag-t{flex:none;min-width:3.4em;color:var(--gp-dim);font-variant-numeric:tabular-nums}
.gp-cal-ag-s{flex:1 1 auto;min-width:0;overflow:hidden;text-overflow:ellipsis;padding-left:.45em;border-left:.14em solid var(--gp-cal-c,var(--gp-line))}
.gp-cal-done{opacity:.45}
.gp-cal-agenda .gp-cal-more{font-size:.8em;height:1.75em;line-height:1.75}
.gp-cal-poster .gp-cal-head{height:.52em;margin-bottom:.08em !important;margin:0;box-sizing:border-box;border-top:.06em solid var(--gp-fg);padding-top:.1em;font-size:1em;line-height:0;display:flex;justify-content:flex-end;align-items:flex-start;gap:.35em;white-space:nowrap;overflow:hidden}
.gp-cal-poster .gp-cal-head span{font-size:.3em;line-height:1.2;font-weight:400;letter-spacing:0;color:var(--gp-fg)}
.gp-cal-poster .gp-cal-grid{gap:0}
.gp-cal-poster .gp-cal-wd{font-size:1em;line-height:.92;height:.92em;padding:0 0 0 .06em;font-weight:700;letter-spacing:-.04em;text-transform:none;text-align:left;color:var(--gp-fg)}
.gp-cal-poster .gp-cal-day{position:relative;text-align:left;padding:.04em 0 0 .06em}
.gp-cal-poster.gp-cal-titles .gp-cal-day{border-top:none}
.gp-cal-poster .gp-cal-num{font-size:1em;line-height:.92;height:.92em;font-weight:700;letter-spacing:-.06em;padding:0 .04em 0 0;min-width:0;border-radius:0;text-align:left}
.gp-cal-poster .gp-cal-ev,.gp-cal-poster .gp-cal-more{font-size:.5em;line-height:1.2;height:1.2em}
.gp-cal-poster .gp-cal-allday{padding:0 .2em}
.gp-cal-poster .gp-cal-mark{position:absolute;top:.08em;right:.05em;width:.1em;height:.1em;border-radius:50%;background:var(--gp-fg)}
.gp-cal-poster .gp-cal-block{background:var(--gp-fg)}
.gp-cal-poster .gp-cal-today:not(.gp-cal-block) .gp-cal-num{background:var(--gp-fg)}
.gp-cal-poster .gp-cal-block .gp-cal-num{background:none}
.gp-cal-poster .gp-cal-block .gp-cal-mark{background:currentColor}
.gp-cal-poster .gp-cal-block .gp-cal-ev,.gp-cal-poster .gp-cal-block .gp-cal-more{color:inherit}
.gp-cal-poster .gp-cal-other{visibility:hidden}
.gp-cal-poster .gp-cal-past{opacity:.35}
.gp-cal-agenda.gp-cal-poster .gp-cal-ag-title{font-weight:700;letter-spacing:-.02em}
.gp-cal-lines .gp-cal-grid>:not(:nth-child(7n+1)){box-shadow:inset 1px 0 var(--gp-line)}
.gp-cal-lines:not(.gp-cal-poster) .gp-cal-day{box-shadow:inset 0 1px var(--gp-line2)}
.gp-cal-lines:not(.gp-cal-poster) .gp-cal-day:not(:nth-child(7n+1)){box-shadow:inset 1px 0 var(--gp-line2),inset 0 1px var(--gp-line2)}
.gp-cal-lines.gp-cal-poster .gp-cal-grid>*{padding-left:.1em}
.gp-cal-wk{font-size:.42em;line-height:1.6;color:var(--gp-dim);text-align:right;padding:.3em .4em 0 0;overflow:hidden;white-space:nowrap}
.gp-cal-poster .gp-cal-wk{font-size:.3em;font-weight:700;padding-top:.25em}
.gp-cal-lines.gp-cal-wn .gp-cal-grid>*{box-shadow:inset 1px 0 var(--gp-line)}
.gp-cal-lines.gp-cal-wn .gp-cal-grid>:nth-child(8n+1),.gp-cal-lines.gp-cal-wn .gp-cal-grid>:nth-child(8n+2){box-shadow:none}
.gp-cal-lines.gp-cal-wn:not(.gp-cal-poster) .gp-cal-day{box-shadow:inset 1px 0 var(--gp-line2),inset 0 1px var(--gp-line2)}`;


// Colours for color_mode per_calendar when the person has not picked one for that calendar (soft, readable on black).
const CAL_COLORS = ['#7fb3ff', '#ff9f7f', '#8fdc9a', '#d7a8ff', '#ffd27f', '#7fe0dc', '#ff8fb8', '#c8c8a0'];
const WD_INDEX = { Sunday: 0, Monday: 1, Tuesday: 2, Wednesday: 3, Thursday: 4, Friday: 5, Saturday: 6 };
const WD_LETTERS = ['S', 'M', 'T', 'W', 'T', 'F', 'S'];
const WD_THREE = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];

// The days a grid view covers, as midnights in the display's zone (one more than the cells, so the last cell has an end).
// month: whole weeks around this month. two_weeks / week: from the start of this week, or, with a rolling start
// (weekStart 'today', 'yesterday' or 'two_days_ago'), from that day, so the grid always looks ahead. Exported for the tests.
export const ROLLING_BACK = { today: 0, yesterday: 1, two_days_ago: 2 };
export function gridDays(time, view, weekStart, now = new Date()) {
  const p = time.parts(now), wd = WD_INDEX[p.wd] || 0, ws = weekStart === 'mon' ? 1 : 0;
  const intoWeek = (wd - ws + 7) % 7;
  const rolling = view !== 'month' && weekStart in ROLLING_BACK;
  let back = rolling ? ROLLING_BACK[weekStart] : intoWeek, cells = view === 'week' ? 7 : 14;
  if (view === 'month') {
    const firstWd = ((wd - (p.d - 1)) % 7 + 7) % 7, lead = (firstWd - ws + 7) % 7;
    const inMonth = new Date(Date.UTC(p.y, p.mo, 0)).getUTCDate();
    back = p.d - 1 + lead;
    cells = Math.ceil((lead + inMonth) / 7) * 7;
  }
  let m = time.midnight(now);
  for (let i = 0; i < back; i++) m = time.midnight(new Date(m.getTime() - 6 * 3600000));      // 6 h back always lands in the day before
  const out = [m];
  for (let i = 0; i < cells; i++) out.push(m = time.midnight(new Date(m.getTime() + 30 * 3600000)));
  return out;
}

// Which cells (indexes) an event covers. All-day events use their dates (end date is exclusive); timed ones their start and end.
export function eventCells(ev, days, time) {
  const pad = (v) => String(v).padStart(2, '0');
  const ymd = (d) => { const q = time.parts(new Date(d.getTime() + 3600000)); return q.y + '-' + pad(q.mo) + '-' + pad(q.d); };
  const out = [];
  if (ev.start && ev.start.date) {
    const s = ev.start.date, e = (ev.end && ev.end.date) || s;
    for (let i = 0; i < days.length - 1; i++) { const k = ymd(days[i]); if (k >= s && (k < e || k === s)) out.push(i); }
    return out;
  }
  const s = new Date(ev.start && ev.start.dateTime).getTime();
  if (!isFinite(s)) return out;
  let e = new Date(ev.end && ev.end.dateTime).getTime();
  if (!isFinite(e) || e <= s) e = s + 1;
  for (let i = 0; i < days.length - 1; i++) if (s < days[i + 1].getTime() && e > days[i].getTime()) out.push(i);
  return out;
}

// Week and two weeks: the names in a day wrap; keep the ones that fit whole under the date and say "+N" for the rest. A first
// name too long for the day on its own is shown on as many lines as there is room for. Needs the day laid out (in the page).
function fitNames(cell) {
  // start again from every name each time (a pass before the fonts arrived may have dropped names that fit now)
  if (!cell.gpNames) cell.gpNames = [...cell.querySelectorAll('.gp-cal-ev')];
  const evs = cell.gpNames;
  cell.querySelectorAll('.gp-cal-more').forEach((n) => n.remove());
  evs.forEach((n) => { n.classList.remove('gp-cal-clamp'); n.style.webkitLineClamp = ''; cell.appendChild(n); });
  const total = Number(cell.dataset.total) || evs.length;
  if (!evs.length || !cell.isConnected || !cell.clientHeight) return;
  const bottom = cell.getBoundingClientRect().bottom;                     // on screen, so the canvas's own scaling cancels out
  const fits = (n) => n.getBoundingClientRect().bottom <= bottom + 0.5;
  let kept = evs.length;
  while (kept > 0 && !fits(evs[kept - 1])) kept--;
  const more = () => el('div', 'gp-cal-more', '+' + (total - kept));
  if (kept < total) {
    evs.slice(kept).forEach((n) => n.remove());
    let m = more();
    cell.appendChild(m);
    while (kept > 1 && !fits(m)) { evs[--kept].remove(); m.remove(); m = more(); cell.appendChild(m); }
    if (kept === 0) {                                                       // not even one whole name: the first one, clamped
      m.remove();
      const first = evs[0];
      cell.appendChild(first);
      const scale = first.getBoundingClientRect().height / (first.offsetHeight || 1) || 1;   // canvas px to screen px
      const lh = (parseFloat(getComputedStyle(first).lineHeight) || 1) * scale;
      const room = Math.floor((bottom - first.getBoundingClientRect().top) / lh);
      if (room >= 1) { first.classList.add('gp-cal-clamp'); first.style.webkitLineClamp = String(room); kept = 1; } else first.remove();
    }
  }
}

// How a grid fits its box. Everything is worked out from the box, never from the content, so a busy month can never push the grid
// past its box and over the widgets around it: the text shrinks until the empty grid fits, then each day shows only what fits in it.
// Sizes are in em of the grid's text size and must match player.css (.gp-cal and .gp-cal-poster). Exported for the tests.
export const GRID_EM = { head: 1.6, wd: 0.95, gap: 0.12, num: 1.25, dots: 0.45, line: 0.68, pad: 0.12, minCell: 1.9 };
// poster: an original look in the spirit of 1960s Swiss wall calendars. The day numbers ARE the text size (1em) and fill the box:
// bold, tightly set, rows nearly touching, weekday letters as big as the numbers, the year and month small at the top right
// under a thin bar. A day with events gets a small mark beside its number (no dots row, which would break the rhythm).
export const POSTER_EM = { head: 0.6, wd: 0.92, gap: 0, num: 0.92, dots: 0, line: 0.6, pad: 0.04, minCell: 1.3 };
export function gridLayout(boxW, boxH, size, view, rows, titles, want = 2, E = GRID_EM, namesFrom = Infinity) {
  const top = (view === 'month' ? E.head : 0) + E.wd;
  const fit = (rowEm, minCell) => Math.max(6, Math.min(size,
    boxH / (top + rows * rowEm + rows * E.gap),
    (boxW - 6 * E.gap * size) / 7 / minCell));
  // names: the text may shrink to 60% of the chosen size to give every day room for `want` names (two, or cell_items when
  // smaller) and about six letters across; smaller than that is unreadable on a mirror, so the days show dots instead
  // (namesFrom: a text size that is big enough for names whatever the chosen size, see sideLayout)
  let font = fit(E.num + E.pad + E.dots, E.minCell), useTitles = false;
  if (titles) {
    const f = fit(E.num + E.pad + Math.max(1, want) * E.line, Math.max(3.2, E.minCell));
    if (f >= Math.min(0.6 * font, namesFrom)) { font = f; useTitles = true; }
  }
  const cellW = (boxW - 6 * E.gap * font) / 7;
  const rowH = (boxH - top * font - rows * E.gap * font) / rows;
  const lines = Math.floor((rowH - (E.num + E.pad) * font) / (E.line * font) + 0.01);
  useTitles = useTitles && lines >= 1;
  return {
    font, cellW, rowH, useTitles,
    lines: useTitles ? lines : 0,
    showTimes: cellW >= 9 * 0.52 * font,                      // room for "10:30 " and a few letters of the name
    maxDots: Math.max(1, Math.floor((cellW - 0.2 * font) / (0.4 * font))),
    longDays: cellW >= 2.6 * font,                            // "Dec 1" fits instead of "1"
    wdLong: E !== POSTER_EM && view !== 'month' && cellW >= 1.8 * font,   // "Mon" fits instead of "M" (poster: always letters)
  };
}

// The today column (agenda_side left/right): its width, the grid's width beside it, and how big its text is. The column's text
// is a little smaller than the grid's numbers and never so big that a line holds fewer than about 16 letters. Exported for the tests.
export const AGENDA_EM = { title: 1.35, day: 1.0, line: 1.4, gap: 0.5 };
export function agendaLayout(boxW, boxH, size, side, pct) {
  if (side !== 'left' && side !== 'right') return null;
  const share = Math.min(60, Math.max(25, pct || 38)) / 100;
  const gap = Math.round(Math.max(12, boxW * 0.03));
  const w = Math.round(boxW * share), gridW = boxW - w - gap;
  const font = Math.max(8, Math.min(size * 0.62, w / 14, boxH / 8));              // ~14 em across: "10:30 am" and a name
  return { w, gap, gridW, font, lines: Math.floor((boxH / font - AGENDA_EM.title - AGENDA_EM.gap) / AGENDA_EM.line) };
}

// The grid and the today column together: { A (agendaLayout or null), L (gridLayout), wk (the week-number column's width) }.
// The column takes its share, but gives width back (down to 25%) while the grid's text would be smaller than its own. When the
// days should show names and there is no room for them, it gives back more; at 25% names only need the size they may have in a new
// calendar (60% of 28 px). Still no room: dots, and the column keeps the width it had. Exported for the tests and the builder.
export const NAMES_FROM = 16.8;
export function sideLayout(o, boxW, boxH, styleSize, rows) {
  const view = o.view, poster = o.face === 'poster', E = poster ? POSTER_EM : GRID_EM, titles = o.cell === 'titles';
  const text = styleSize || 32, size = poster ? 4000 : text;            // a poster fills its box: the box decides the size
  // a rolling start (today / yesterday / two_days_ago) has no fixed first weekday, so a row is not one numbered week: no column
  const numbered = o.week_numbers && !(view !== 'month' && o.week_start in ROLLING_BACK);
  const at = (pct, namesFrom) => {
    const A = agendaLayout(boxW, boxH, text, o.agenda_side, pct), w = A ? A.gridW : boxW;
    const wk = numbered ? Math.round(w * 0.07) : 0;                     // the seven days share the rest
    return { A, L: gridLayout(w - wk, boxH, size, view, rows, titles, Math.min(2, o.cell_items || 3), E, namesFrom), wk };
  };
  let pct = o.agenda_width || 38, got = at(pct);
  while (got.A && got.L.font < got.A.font * 0.9 && pct > 25) got = at(pct -= 5);
  if (!got.A || !titles || got.L.useTitles) return got;
  while (pct > 25) { const more = at(pct -= 5); if (more.L.useTitles) return more; }
  if (poster) return got;                                               // big numbers are the point of a poster: never shrunk that far
  const last = at(25, NAMES_FROM);
  return last.L.useTitles ? last : got;
}

// Colours per calendar when the person picked none: soft ones for dark panes, deeper ones for light themes (Paper, Cream).
const CAL_COLORS_DARK_TEXT = ['#1f5fbf', '#b4441c', '#2c7a3c', '#7a3fb0', '#8a6200', '#137a75', '#b0306a', '#5c5c3a'];
const luminance = (css) => { const m = /(\d+)\D+(\d+)\D+(\d+)/.exec(css || ''); return m ? (0.2126 * m[1] + 0.7152 * m[2] + 0.0722 * m[3]) / 255 : 1; };
const WD_FULL = ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday'];

export function calendarGrid(ctx, cals) {
  ensureCss(ctx.root, 'gp-cal-css', CSS);
  const o = ctx.opts, view = o.view, t = ctx.time, poster = o.face === 'poster';
  const perCal = o.color_mode === 'per_calendar', mine = Array.isArray(o.calendar_colors) ? o.calendar_colors : [];
  const titles = o.cell === 'titles', cap = o.cell_items || 3;
  const stamp = (d) => (o.time_style === '24h' ? t.time24(d) : o.time_style === 'ampm' ? t.ampm(d) : t.shortTime(d));
  // a grid takes exactly its box (a month that grew would run over what sits below it), except a week or two weeks of names with
  // the widget's auto height on: those days grow down to show every name (up to cell_items), never shorter than the box
  const grow = !!ctx.auto && titles && (view === 'week' || view === 'two_weeks');
  if (grow) ctx.root.style.minHeight = ctx.h + 'px';
  else { ctx.root.style.height = ctx.h + 'px'; ctx.root.style.overflow = 'hidden'; }
  let failed = false, gaveUp = false, shownDay = '', drawnSig = '';
  const render = async () => {
    if (!cals.length) { clear(ctx.root); return; }
    const now = new Date(), today = t.parts(now);
    let days = gridDays(t, view, o.week_start, now);
    const rows = (days.length - 1) / 7;
    const { A, L, wk } = sideLayout(o, ctx.w, ctx.h, ctx.style.size, rows);
    // the today column also lists tomorrow, which may sit past the grid's last day (a Saturday in week view): fetch one more day
    const fetchTo = A ? t.midnight(new Date(Math.max(days[days.length - 1].getTime(), t.dayStart(2).getTime()) + 3600000)) : days[days.length - 1];
    shownDay = today.y + '-' + today.mo + '-' + today.d;
    failed = false; gaveUp = false;
    const lists = await Promise.all(cals.map((c) => ctx.data.calendar(c, days[0], fetchTo).catch((e) => {
      failed = true;
      if (e && (/^HTTP 4/.test(e.message) || e.message === '401')) gaveUp = true;
      return [];
    })));
    const lightText = luminance(getComputedStyle(ctx.root).color) > 0.5;          // dark pane (the mirror) or a light theme
    const palette = lightText ? CAL_COLORS : CAL_COLORS_DARK_TEXT;
    const colorOf = (i) => (perCal ? mine[i] || palette[i % palette.length] : '');
    // every event once, with the calendar it came from (the same event on two calendars counts once)
    const events = [], seen = new Set();
    lists.forEach((list, ci) => list.forEach((ev) => {
      const allDay = !!(ev.start && ev.start.date);
      if (allDay && o.show_all_day === false) return;
      const key = ev.summary + '|' + (allDay ? ev.start.date : ev.start.dateTime);
      if (seen.has(key)) return;
      seen.add(key);
      const at = allDay ? null : new Date(ev.start.dateTime);
      if (!allDay && !isFinite(at)) return;
      events.push({ ev, allDay, at, ms: allDay ? 0 : at.getTime(), s: String(ev.summary || '').trim() || 'Busy', c: colorOf(ci) });   // private events have no name
    }));
    const byDay = days.slice(1).map(() => []);
    events.forEach((e) => eventCells(e.ev, days, t).forEach((i) => byDay[i].push({
      ...e, t: e.allDay || !L.showTimes || !t.sameDay(e.at, days[i]) ? '' : stamp(e.at),   // a party that runs past midnight has no time on day two
    })));
    byDay.forEach((l) => l.sort((a, b) => a.ms - b.ms));

    // nothing changed since the last draw (same day, same events, same finished ones): keep the grid as it is instead of
    // rebuilding a few hundred elements every five minutes
    const sig = shownDay + '|' + (A ? A.w : 0) + '|' + JSON.stringify(byDay.map((l) => l.map((e) => e.s + e.t + e.c))) +
      '|' + events.filter((e) => !e.allDay && e.ev.end && new Date(e.ev.end.dateTime) < now).length;
    if (sig === drawnSig) return;
    drawnSig = sig;
    const fitCells = [];                                                     // days whose wrapped names fitNames trims
    clear(ctx.root);
    ctx.root.style.display = '';
    const outer = el('div', 'gp-cal-wrap' + (A ? ' gp-cal-side-' + o.agenda_side : ''));
    outer.style[grow ? 'minHeight' : 'height'] = ctx.h + 'px';
    if (A) outer.style.gap = A.gap + 'px';
    const wrap = el('div', 'gp-cal gp-cal-' + view + (L.useTitles ? ' gp-cal-titles' : ' gp-cal-dots') + (poster ? ' gp-cal-poster' : ''));
    wrap.style.fontSize = L.font.toFixed(2) + 'px';
    wrap.style[grow ? 'minHeight' : 'height'] = ctx.h + 'px';
    if (grow) wrap.classList.add('gp-cal-grow');
    wrap.style.width = (A ? A.gridW : ctx.w) + 'px';                         // the grid's own width (a flex item would shrink to its content)
    if (poster && !ctx.style.font) wrap.style.fontFamily = "'gp-arimo', 'Arimo', 'Helvetica Neue', Helvetica, Arial, sans-serif";
    if (view === 'month') {
      const head = el('div', 'gp-cal-head');
      if (poster) { head.appendChild(el('span', 'gp-cal-year', String(today.y))); head.appendChild(el('span', 'gp-cal-month', FULL_MONTHS[today.mo - 1])); }
      else { head.appendChild(el('span', 'gp-cal-month', FULL_MONTHS[today.mo - 1])); head.appendChild(el('span', 'gp-cal-year', ' ' + today.y)); }
      wrap.appendChild(head);
    }
    if (o.grid_lines) wrap.classList.add('gp-cal-lines');
    // week and two weeks: a name wraps onto more lines rather than being cut at the day's edge (fitNames, once laid out)
    const wrapNames = L.useTitles && view !== 'month';
    if (wrapNames) wrap.classList.add('gp-cal-wrapnames');
    const grid = el('div', 'gp-cal-grid');
    // poster with marks: rows packed tight (a printed wall calendar's rhythm), spare height left below; otherwise rows share the box
    grid.style.gridTemplateRows = (poster && !L.useTitles) || grow ? 'auto repeat(' + rows + ', auto)' : 'auto repeat(' + rows + ', minmax(0, 1fr))';
    if (poster && !L.useTitles) grid.style.alignContent = 'start';
    const ws = o.week_start === 'mon' ? 1 : 0;
    // a rolling start (o.week_start today / yesterday / two_days_ago) begins on any weekday: the headings follow the first day
    const firstWd = view !== 'month' && o.week_start in ROLLING_BACK ? WD_INDEX[t.parts(new Date(days[0].getTime() + 3600000)).wd] || 0 : ws;
    if (wk) { grid.style.gridTemplateColumns = wk + 'px repeat(7, minmax(0, 1fr))'; wrap.classList.add('gp-cal-wn'); grid.appendChild(el('div', 'gp-cal-wd gp-cal-wkh', '')); }
    for (let i = 0; i < 7; i++) grid.appendChild(el('div', 'gp-cal-wd', (L.wdLong ? WD_THREE : WD_LETTERS)[(i + firstWd) % 7]));
    const invert = lightText ? '#000' : '#fff';
    byDay.forEach((evs, i) => {
      if (wk && i % 7 === 0) {
        // the ISO week of the row's Monday (the first cell when weeks start Monday, the second when they start Sunday)
        const mon = t.parts(new Date(days[i + (ws ? 0 : 1)].getTime() + 3600000));
        grid.appendChild(el('div', 'gp-cal-wk', String(isoWeek(mon.y, mon.mo, mon.d))));
      }
      const p = t.parts(new Date(days[i].getTime() + 3600000));
      const isToday = p.y === today.y && p.mo === today.mo && p.d === today.d;
      const other = view === 'month' && p.mo !== today.mo;
      const past = !isToday && days[i + 1].getTime() <= now.getTime();
      const cell = el('div', 'gp-cal-day' + (isToday ? ' gp-cal-today' : '') + (other ? ' gp-cal-other' : past ? ' gp-cal-past' : ''));
      const num = el('div', 'gp-cal-num', view !== 'month' && p.d === 1 && L.longDays ? MONTHS[p.mo - 1] + ' 1' : String(p.d));
      // today: a circle round the number; poster month: the whole day as a solid block (in a week, just the number's block)
      const block = poster && view === 'month';
      if (isToday) { (block ? cell : num).style.color = invert; if (block) cell.classList.add('gp-cal-block'); }
      cell.appendChild(num);
      if (wrapNames) {
        // every name (up to cell_items), wrapped; fitNames keeps the ones that fit whole once the day has its real size
        evs.slice(0, cap).forEach((ev) => {
          const line = el('div', 'gp-cal-ev' + (ev.allDay ? ' gp-cal-allday' : ''), (ev.t ? ev.t + ' ' : '') + ev.s);
          if (ev.c && !(block && isToday)) line.style.color = ev.c;
          cell.appendChild(line);
        });
        cell.dataset.total = String(evs.length);
        if (!grow) fitCells.push(cell);                                     // growing days keep every name; only cell_items limits them
        else if (evs.length > cap) cell.appendChild(el('div', 'gp-cal-more', '+' + (evs.length - cap)));
      } else if (L.useTitles) {
        // as many names as fit in the day (and no more than cell_items); the last line becomes "+N" when some are left out
        // (with room for one line, that line is the first name: a lone "+5" says less than "Dentist")
        const room = Math.min(L.lines, cap);
        const fits = evs.length <= room ? evs.length : Math.max(1, room - 1);
        evs.slice(0, fits).forEach((ev) => {
          const line = el('div', 'gp-cal-ev' + (ev.allDay ? ' gp-cal-allday' : ''), (ev.t ? ev.t + ' ' : '') + ev.s);
          if (ev.c && !(block && isToday)) line.style.color = ev.c;
          cell.appendChild(line);
        });
        if (evs.length > fits) cell.appendChild(el('div', 'gp-cal-more', '+' + (evs.length - fits)));
      } else if (evs.length && poster) {
        // poster: one small mark beside the number (in the first event's calendar colour), nothing that breaks the rows
        const mark = el('span', 'gp-cal-mark');
        if (evs[0].c && !(block && isToday)) mark.style.background = evs[0].c;
        cell.appendChild(mark);
      } else if (evs.length) {
        // one row of dots, never wrapping (a wrapped row made busy weeks taller than quiet ones)
        const most = poster ? Math.min(4, L.maxDots) : L.maxDots;              // poster keeps days quiet: four dots at most
        const dots = el('div', 'gp-cal-dotrow'), fit = evs.length <= most ? evs.length : most - 1;
        evs.slice(0, fit).forEach((ev) => { const d = el('span', 'gp-cal-dot'); if (ev.c && !(block && isToday)) d.style.background = ev.c; dots.appendChild(d); });
        if (evs.length > fit) dots.appendChild(el('span', 'gp-cal-plus', '+'));
        cell.appendChild(dots);
      }
      grid.appendChild(cell);
    });
    wrap.appendChild(grid);
    if (A) outer.appendChild(agendaColumn(A, events, now, poster));
    outer.appendChild(wrap);
    ctx.root.appendChild(outer);
    // once the page has laid the grid out, and again when the fonts have arrived (a font changes how names wrap)
    if (fitCells.length) {
      const fit = () => fitCells.forEach(fitNames);
      requestAnimationFrame(fit);
      if (document.fonts && document.fonts.ready) document.fonts.ready.then(() => requestAnimationFrame(fit));
    }
  };

  // The today column: "Today" and its events (all-day first, then by time), then "Tomorrow" when there is room. It shows only
  // whole lines that fit; what is left over becomes "+N more".
  const agendaColumn = (A, events, now, poster) => {
    const col = el('div', 'gp-cal-agenda' + (poster ? ' gp-cal-poster' : ''));
    col.style.cssText = 'width:' + A.w + 'px;height:' + ctx.h + 'px;font-size:' + A.font.toFixed(2) + 'px';
    if (poster && !ctx.style.font) col.style.fontFamily = "'gp-arimo', 'Arimo', 'Helvetica Neue', Helvetica, Arial, sans-serif";
    const p = t.parts(now);
    col.appendChild(el('div', 'gp-cal-ag-title', WD_FULL[WD_INDEX[p.wd] || 0] + ' ' + p.d));
    let left = A.lines;
    const dayList = (n) => {
      const from = t.dayStart(n), to = t.dayStart(n + 1);
      return events.filter((e) => (e.allDay ? eventCells(e.ev, [from, to], t).length > 0 : e.at < to && e.at >= from) ||
        (!e.allDay && e.at < from && e.ev.end && new Date(e.ev.end.dateTime) > from))           // started yesterday, still going
        .sort((a, b) => a.ms - b.ms);
    };
    const section = (label, list, n) => {
      if (left < (label ? 3 : 2)) return false;                                   // a heading needs at least one line under it
      if (label) { col.appendChild(el('div', 'gp-cal-ag-day', label)); left--; }
      if (!list.length) { col.appendChild(el('div', 'gp-cal-ag-ev gp-dim', n === 0 ? 'Nothing on the calendar' : 'Nothing yet')); left--; return true; }
      const fits = list.length <= left ? list.length : Math.max(0, left - 1);
      list.slice(0, fits).forEach((e) => {
        const row = el('div', 'gp-cal-ag-ev' + (e.allDay ? ' gp-cal-allday' : ''));
        const from = n === 0 ? t.dayStart(0) : t.dayStart(n);
        const clock = (d) => (o.time_style === '24h' ? t.time24(d) : t.ampm(d));          // "8" alone could be morning or night
        const ends = e.ev.end && e.ev.end.dateTime ? new Date(e.ev.end.dateTime) : null;
        // an event that began before this day (a late party) shows when it ends instead of when it began
        row.appendChild(el('span', 'gp-cal-ag-t', e.allDay ? 'All day' : e.at < from ? (ends ? 'to ' + clock(ends) : '') : clock(e.at)));
        const name = el('span', 'gp-cal-ag-s', e.s);
        if (e.c) row.style.setProperty('--gp-cal-c', e.c);
        row.appendChild(name);
        col.appendChild(row);
      });
      left -= fits;
      if (list.length > fits) { col.appendChild(el('div', 'gp-cal-more', '+' + (list.length - fits) + ' more')); left--; return false; }
      return true;
    };
    // today's events that are over stay listed (dimmed): a mirror read at 8 pm still shows what the day held
    const todays = dayList(0);
    if (section('', todays, 0) && left > 2) { left--; col.appendChild(el('div', 'gp-cal-ag-space')); section('Tomorrow', dayList(1), 1); }
    col.querySelectorAll('.gp-cal-ag-ev').forEach((row, i) => { const e = todays[i]; if (e && !e.allDay && e.ev.end && new Date(e.ev.end.dateTime) < now) row.classList.add('gp-cal-done'); });
    return col;
  };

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
  // today moves at midnight: look once a minute (cheap: nothing is fetched unless the day changed)
  ctx.every(60000, () => { const p = t.parts(new Date()); if (shownDay && shownDay !== p.y + '-' + p.mo + '-' + p.d) { tries = 0; return run(); } });
  ctx.onDestroy(() => { gone = true; clearTimeout(retry); });
}
