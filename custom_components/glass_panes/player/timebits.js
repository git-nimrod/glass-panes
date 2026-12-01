// Small time pieces, loaded only by panes that use them: the word clock (Clock style `words`), a second time zone under any clock
// (Clock `second_timezone`), week numbers (Date `show_week`; the calendar grids use isoWeek too) and the Countdown widget.
import { clear, el, FULL_MONTHS, makeTime, MONTHS } from './util.js';
import { ensureCss } from './css.js';

// This feature's styles, put into the page (or the builder's preview) the first time it draws, so panes that do not use it
// never load them (they used to sit in player.css, which every pane loads).
const CSS = `.gp-words{width:100%;line-height:1.08;overflow-wrap:normal;word-break:keep-all;text-wrap:balance}
.gp-words-its{color:var(--gp-dim)}
.gp-zone2{color:var(--gp-dim);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;letter-spacing:.02em}
.gp-cd-big{display:block;font-weight:700;line-height:1;letter-spacing:-.03em;white-space:nowrap;overflow:hidden}
.gp-cd-small{color:var(--gp-dim);line-height:1.15;overflow:hidden}
.gp-cd-line{line-height:1.1}`;


// ---------------------------------------------------------------- date formats (Date widget `format`)
// The original (weekday_month_day) is drawn by widgets.js itself; every format is here too, so the tests see them all.
// Pattern letters: W Tuesday, w Tue, M November, m Nov, d 24, D 03, N 09 (month), Y 2026, y 26.
export const DATE_FORMATS = {
  weekday_month_day: 'W, m d', weekday_full_month_day: 'W, M d', weekday_month_day_year: 'W, M d, Y', weekday_day_month: 'W d M',
  weekday_day_month_year: 'W d M Y', short_weekday_month_day: 'w, m d', short_weekday_day_month: 'w d m', month_day: 'm d', day_month: 'd m',
  month_day_year: 'M d, Y', day_month_year: 'd M Y', weekday: 'W', mdy: 'N/D/y', mdy_long: 'N/D/Y', dmy: 'D/N/y', dmy_long: 'D/N/Y',
  dmy_dots: 'D.N.Y', dmy_dashes: 'D-N-Y', iso: 'Y-N-D',
};
const pad2 = (v) => String(v).padStart(2, '0');
export const dateText = (p, format) => (DATE_FORMATS[format] || DATE_FORMATS.weekday_month_day).replace(/[WwMmdDNYy]/g, (c) => ({
  W: p.wd, w: p.wd.slice(0, 3), M: FULL_MONTHS[p.mo - 1], m: MONTHS[p.mo - 1], d: p.d, D: pad2(p.d), N: pad2(p.mo), Y: p.y, y: pad2(p.y % 100),
})[c]);


// ---------------------------------------------------------------- word clock
const HOURS = ['twelve', 'one', 'two', 'three', 'four', 'five', 'six', 'seven', 'eight', 'nine', 'ten', 'eleven'];
const PAST = { 5: 'five past', 10: 'ten past', 15: 'quarter past', 20: 'twenty past', 25: 'twenty-five past', 30: 'half past',
  35: 'twenty-five to', 40: 'twenty to', 45: 'quarter to', 50: 'ten to', 55: 'five to' };

// The time in words, to the nearest five minutes: "It's ten o'clock", "It's twenty past ten", "It's quarter to eleven",
// "It's noon", "It's midnight". Pure (tested).
export function timeInWords(h, mi) {
  let m = Math.round(mi / 5) * 5, hour = h;
  if (m === 60) { m = 0; hour = (hour + 1) % 24; }
  if (m > 30) hour = (hour + 1) % 24;                 // "twenty to eleven" names the coming hour
  if (m === 0 && hour === 0) return "It's midnight";
  if (m === 0 && hour === 12) return "It's noon";
  const name = HOURS[hour % 12];
  return m === 0 ? "It's " + name + " o'clock" : "It's " + PAST[m] + ' ' + name;
}

// Set text as big as fits the box (it may wrap onto several lines, words never split). Binary search on the size.
function fillBox(node, w, h, max) {
  let lo = 6, hi = Math.max(8, max);
  node.style.fontSize = hi + 'px';
  if (node.scrollWidth <= w + 1 && node.scrollHeight <= h + 1) return;
  while (hi - lo > 0.5) {
    const mid = (lo + hi) / 2;
    node.style.fontSize = mid + 'px';
    if (node.scrollWidth <= w + 1 && node.scrollHeight <= h + 1) lo = mid; else hi = mid;
  }
  node.style.fontSize = lo + 'px';
}

export function wordClock(ctx, time) {
  ensureCss(ctx.root, 'gp-time-css', CSS);
  const r = ctx.root;
  r.style.overflow = 'hidden';
  const box = el('div', 'gp-words');
  clear(r); r.appendChild(box);
  let shown = '';
  const draw = () => {
    const p = time.parts(new Date()), t = timeInWords(p.h, p.mi);
    if (t === shown) return;
    shown = t;
    // "It's" is quieter than the time itself
    clear(box);
    box.appendChild(el('span', 'gp-words-its', "It's "));
    box.appendChild(document.createTextNode(t.slice(5)));
    fillBox(box, ctx.w, ctx.h, ctx.style.size || 96);
  };
  ctx.every(15000, draw);
  if (document.fonts && document.fonts.ready) document.fonts.ready.then(() => { shown = ''; if (ctx.alive()) draw(); });
}

// ---------------------------------------------------------------- second time zone
// "Tokyo" from "Asia/Tokyo", "New York" from "America/New_York".
export const zoneName = (tz) => String(tz || '').split('/').pop().replace(/_/g, ' ');

// The second zone's line: its name, its time, and the weekday when it is already tomorrow (or still yesterday) there.
export function secondLine(here, there, o, label) {
  const h = there.h, mi = there.mi < 10 ? '0' + there.mi : there.mi;
  const t = o.format === '24h' ? (h < 10 ? '0' : '') + h + ':' + mi : (h % 12 || 12) + ':' + mi + (h < 12 ? ' AM' : ' PM');
  const otherDay = there.d !== here.d ? ' ' + there.wd.slice(0, 3) : '';
  return label + '  ' + t + otherDay;
}

// The clock draws in the top of the box; the second zone's line takes the bottom fifth (never under 14 px tall).
export function secondZone(ctx, drawClock) {
  ensureCss(ctx.root, 'gp-time-css', CSS);
  const o = ctx.opts, lineH = Math.max(14, Math.round(ctx.h * 0.2)), mainH = ctx.h - lineH;
  let there;
  try { there = makeTime(o.second_timezone); new Intl.DateTimeFormat('en-US', { timeZone: o.second_timezone }); } catch (e) { there = null; }
  clear(ctx.root);
  ctx.root.style.overflow = 'hidden';
  const main = el('div', 'gp-zone-main'), line = el('div', 'gp-zone2');
  main.style.cssText = 'position:absolute;left:0;top:0;width:100%;height:' + mainH + 'px';
  line.style.cssText = 'position:absolute;left:0;bottom:0;width:100%;height:' + lineH + 'px;line-height:' + lineH + 'px;font-size:' + Math.round(lineH * 0.62) + 'px';
  const round = ['analog', 'alarm', 'bars', 'words'].includes(o.style);
  if (round || o.style === 'flip') line.style.textAlign = 'center';
  ctx.root.appendChild(main); ctx.root.appendChild(line);
  drawClock({ ...ctx, root: main, h: mainH, inner: true });
  if (!there) { line.textContent = ''; return; }
  const label = o.second_label || zoneName(o.second_timezone);
  const full = Math.round(lineH * 0.62);
  let last = '';
  ctx.every(15000, () => {
    const text = secondLine(ctx.time.parts(new Date()), there.parts(new Date()), o, label);
    if (text === last) return;                         // nothing to do until the minute changes
    last = text;
    line.textContent = text;
    // shrink (not cut off) when the box is narrow
    let f = full;
    line.style.fontSize = f + 'px';
    while (line.scrollWidth > line.clientWidth + 1 && f > 8) line.style.fontSize = --f + 'px';
  });
}

// ---------------------------------------------------------------- week numbers
// ISO 8601 week (weeks start Monday; week 1 holds the year's first Thursday), used in most of Europe. Pure (tested).
export function isoWeek(y, mo, d) {
  const t = new Date(Date.UTC(y, mo - 1, d)), day = t.getUTCDay() || 7;
  t.setUTCDate(t.getUTCDate() + 4 - day);
  const start = new Date(Date.UTC(t.getUTCFullYear(), 0, 1));
  return Math.ceil(((t - start) / 86400000 + 1) / 7);
}
// US week (weeks start Sunday; week 1 holds January 1st). Pure (tested).
export function usWeek(y, mo, d) {
  const t = Date.UTC(y, mo - 1, d), jan1 = new Date(Date.UTC(y, 0, 1));
  return Math.floor(((t - jan1) / 86400000 + jan1.getUTCDay()) / 7) + 1;
}
export const weekText = (p, kind) => 'Week ' + (kind === 'us' ? usWeek(p.y, p.mo, p.d) : isoWeek(p.y, p.mo, p.d));

// ---------------------------------------------------------------- countdown
// Whole days from today to a target, both counted at midnight in the display's zone. Pure (tested).
export function daysBetween(today, target) {
  return Math.round((Date.UTC(target.y, target.mo - 1, target.d) - Date.UTC(today.y, today.mo - 1, today.d)) / 86400000);
}
// The next date for a target "YYYY-MM-DD" (once) or "MM-DD" (every year: this year's, or next year's once it has passed).
export function nextTarget(target, today) {
  const m = /^(?:(\d{4})-)?(\d{2})-(\d{2})$/.exec(String(target || ''));
  if (!m) return null;
  const mo = +m[2], d = +m[3];
  if (m[1]) return { y: +m[1], mo, d };
  const thisYear = { y: today.y, mo, d };
  return daysBetween(today, thisYear) >= 0 ? thisYear : { y: today.y + 1, mo, d };
}
// The words: "12 days until Christmas", "1 day until Christmas", "Christmas is today". Pure (tested).
export function countdownWords(days, label) {
  if (days === 0) return { big: 'Today', small: label || '' };
  return { big: String(days), small: (days === 1 ? 'day' : 'days') + (label ? ' until ' + label : '') };
}

export function countdown(ctx) {
  ensureCss(ctx.root, 'gp-time-css', CSS);
  const o = ctx.opts, t = ctx.time, cal = ctx.slots && ctx.slots.calendar, r = ctx.root;
  r.style.overflow = 'hidden';
  let shownKey = '';
  const draw = (days, label) => {
    const key = days + '|' + label + '|' + o.style;
    if (key === shownKey) return;
    shownKey = key;
    clear(r);
    if (days == null || days < 0) { r.style.display = o.hide_when_done === false ? '' : 'none'; if (o.done_text) { r.style.display = ''; r.appendChild(el('div', 'gp-cd-line', o.done_text)); } return; }
    r.style.display = '';
    const words = countdownWords(days, label);
    if (o.style === 'line') {
      const line = el('div', 'gp-cd-line', days === 0 ? (label ? label + ' is today' : 'Today') : words.big + ' ' + words.small);
      r.appendChild(line);
      fillBox(line, ctx.w, ctx.h, ctx.style.size || 48);
      return;
    }
    // big: the number fills most of the box, the words under it
    const bigH = ctx.h * 0.72, smallH = ctx.h - bigH;
    const big = el('div', 'gp-cd-big', words.big), small = el('div', 'gp-cd-small', words.small);
    big.style.height = bigH + 'px'; small.style.height = smallH + 'px';
    r.appendChild(big); r.appendChild(small);
    fillBox(big, ctx.w, bigH, bigH * 1.1);
    fillBox(small, ctx.w, smallH, smallH * 0.7);
  };
  const run = async () => {
    const today = t.parts(new Date());
    if (cal) {
      // the next event on the calendar (whose name holds `match`, when set) within a year
      // ask for the next month first; only when nothing in it matches, the rest of the year (recurring events make a year's
      // answer long, and this runs every half hour)
      const from = t.dayStart(0), want = String(o.match || '').trim().toLowerCase();
      const ask = async (days) => { try { return (await ctx.data.calendar(cal, from, new Date(from.getTime() + days * 86400000))) || []; } catch (e) { return null; } };
      const fits = (l) => l.some((e) => !want || String(e.summary || '').toLowerCase().includes(want));
      let list = await ask(32);
      if (list === null) return;
      if (!fits(list)) list = (await ask(366)) || [];
      const ev = list.filter((e) => !want || String(e.summary || '').toLowerCase().includes(want))
        .map((e) => ({ e, at: e.start && e.start.date ? e.start.date : t.parts(new Date(e.start.dateTime)) }))
        .map((x) => ({ ...x, p: typeof x.at === 'string' ? { y: +x.at.slice(0, 4), mo: +x.at.slice(5, 7), d: +x.at.slice(8, 10) } : x.at }))
        .filter((x) => daysBetween(today, x.p) >= 0)
        .sort((a, b) => daysBetween(today, a.p) - daysBetween(today, b.p))[0];
      if (!ev) { draw(null); return; }
      // the event's own name: a label set for a fixed date ("New Year") would name the wrong event; with `match`, label names the matches
      const name = String(ev.e.summary || '').trim();
      draw(daysBetween(today, ev.p), (o.match && o.label) || name || o.label || '');
      return;
    }
    const target = nextTarget(o.target, today);
    draw(target ? daysBetween(today, target) : null, o.label || '');
  };
  ctx.every(cal ? 30 * 60000 : 60000, run);
}
