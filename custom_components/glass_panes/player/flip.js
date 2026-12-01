// Flip cards: the date (Date widget, option `cards`) or the time (Clock, style `flip`) on bold cards with a seam across the middle,
// an original look in the spirit of 1960s Italian desk calendars and railway departure boards. Loaded only when a pane uses it.
// Cards always fill the widget's box (sizes come from the box, never from the text), and a card turns over once, about half a
// second, only when its value changes (the date at midnight, the minute on a clock); otherwise nothing moves.
import { clear, el, FULL_MONTHS, MONTHS, okState } from './util.js';
import { ensureCss } from './css.js';

// This feature's styles, put into the page (or the builder's preview) the first time it draws, so panes that do not use it
// never load them (they used to sit in player.css, which every pane loads).
const CSS = `.gp-flip{position:absolute;inset:0;perspective:900px;overflow:hidden}
.gp-flip-card,.gp-flip-label{position:absolute;box-sizing:border-box;display:flex;align-items:center;justify-content:center;overflow:hidden}
.gp-flip-card{border-radius:.08em;font-weight:700;letter-spacing:-.04em;line-height:1;overflow:visible;transform-style:preserve-3d}
.gp-flip-card::after{content:'';position:absolute;left:0;right:0;top:50%;height:max(2px,.025em);transform:translateY(-50%);background:rgba(0,0,0,.55);z-index:3}
.gp-flip-light{background:#f2f2f0;color:#111;box-shadow:inset 0 0 0 1px rgba(0,0,0,.12)}
.gp-flip-dark{background:#1c1c1c;color:#f2f2f2;box-shadow:inset 0 0 0 1px #333}
.gp-flip-dark::after{background:#000}
.gp-flip-half{position:absolute;left:0;right:0;height:50%;overflow:hidden;background:inherit;color:inherit;backface-visibility:hidden}
.gp-flip-top{top:0;border-radius:.08em .08em 0 0;transform-origin:50% 100%}
.gp-flip-bot{top:50%;border-radius:0 0 .08em .08em;transform-origin:50% 0}
.gp-flip-in{position:absolute;left:0;right:0;height:200%;display:flex;align-items:center;justify-content:center;white-space:nowrap}
.gp-flip-top>.gp-flip-in{top:0}
.gp-flip-bot>.gp-flip-in{top:-100%}
.gp-flip-flap{z-index:2;will-change:transform}
.gp-flip-shade{position:absolute;inset:0;background:#000;opacity:0;pointer-events:none}
.gp-flip-label{font-weight:700;letter-spacing:-.02em;line-height:1}
.gp-flip-face{white-space:nowrap}
.gp-flip-mer{position:absolute;left:.5em;bottom:.35em;font-size:.14em;letter-spacing:.05em;font-weight:700;z-index:4}`;


const WD = ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday'];
const WD_INDEX = { Sunday: 0, Monday: 1, Tuesday: 2, Wednesday: 3, Thursday: 4, Friday: 5, Saturday: 6 };
// bold Arimo is about this wide per character, in em (digits ~.56, capitals up to ~.72; WEDNESDAY is the widest word we show)
const CHAR_EM = 0.66, DIGIT_EM = 0.58;

// Where the cards go in a w x h box, and how big their text is. Pure, so the tests can check every card fits its box.
// date modes: stack (day / date / month, top to bottom), big (one date card, short day and month above it), row (day | date | month).
// clock: hour and minute cards side by side (and seconds when asked). Each card: { key, x, y, w, h, font, kind: 'word'|'num'|'label' }.
export function flipLayout(mode, w, h, opts = {}) {
  const gap = Math.max(4, Math.round(Math.min(w, h) * 0.035));
  const words = (cw, ch, letters) => Math.min(ch * 0.56, (cw * 0.86) / (letters * CHAR_EM));
  const nums = (cw, ch, digits) => Math.min(ch * 0.8, (cw * 0.84) / (digits * DIGIT_EM));
  if (mode === 'stack') {
    // the date card three times the height of the word cards
    const unit = (h - 2 * gap) / 5;
    return [
      { key: 'day', kind: 'word', x: 0, y: 0, w, h: unit, font: words(w, unit, 9) },
      { key: 'date', kind: 'num', x: 0, y: unit + gap, w, h: unit * 3, font: nums(w, unit * 3, 2) },
      { key: 'month', kind: 'word', x: 0, y: unit * 4 + 2 * gap, w, h: unit, font: words(w, unit, 9) },
    ];
  }
  if (mode === 'big') {
    // a line of short words (Tue ... Nov) above one card holding the date
    const top = Math.max(12, h * 0.16), font = Math.min(top * 0.8, w / 2 / (3 * CHAR_EM) * 0.9);
    return [
      { key: 'day3', kind: 'label', x: 0, y: 0, w: w / 2, h: top, font, align: 'left' },
      { key: 'month3', kind: 'label', x: w / 2, y: 0, w: w / 2, h: top, font, align: 'right' },
      { key: 'date', kind: 'num', x: 0, y: top + gap, w, h: h - top - gap, font: nums(w, h - top - gap, 2) },
    ];
  }
  if (mode === 'row') {
    // cards keep a card's shape: no taller than 1.4 times their width (a tall box centres them), no wider than 1.6 times their height
    let unit = (w - 2 * gap) / 3.25, ch = Math.min(h, unit * 1.4);
    unit = Math.min(unit, ch * 1.6);
    const ox = (w - (unit * 3.25 + 2 * gap)) / 2, oy = (h - ch) / 2;
    return shift(ox, oy, [
      { key: 'day3', kind: 'word', x: 0, y: 0, w: unit, h: ch, font: words(unit, ch, 3) },
      { key: 'date', kind: 'num', x: unit + gap, y: 0, w: unit * 1.25, h: ch, font: nums(unit * 1.25, ch, 2) },
      { key: 'month3', kind: 'word', x: unit * 2.25 + 2 * gap, y: 0, w: unit, h: ch, font: words(unit, ch, 3) },
    ]);
  }
  // clock: two or three equal cards; AM/PM sits small in the hour card's lower left
  const n = opts.seconds ? 3 : 2;
  let cw = (w - (n - 1) * gap) / n;
  const ch = Math.min(h, cw * 1.4);                    // same card shape rule as the row
  cw = Math.min(cw, ch * 1.6);
  const ox = (w - (n * cw + (n - 1) * gap)) / 2, oy = (h - ch) / 2;
  const keys = ['hh', 'mm', 'ss'].slice(0, n);
  return shift(ox, oy, keys.map((key, i) => ({ key, kind: 'num', x: i * (cw + gap), y: 0, w: cw, h: ch, font: nums(cw, ch, 2) })));
}

const shift = (dx, dy, cards) => cards.map((c) => ({ ...c, x: c.x + dx, y: c.y + dy }));

// The text on each card for a moment in time.
export function flipValues(p, o = {}) {
  const wd = WD[WD_INDEX[p.wd] || 0];
  const h12 = p.h % 12 || 12, two = (v) => (v < 10 ? '0' : '') + v;
  return {
    day: wd.toUpperCase(), day3: wd.slice(0, 3).toUpperCase(), date: String(p.d),
    month: FULL_MONTHS[p.mo - 1].toUpperCase(), month3: MONTHS[p.mo - 1].toUpperCase(),
    hh: o.format === '24h' ? two(p.h) : String(h12), mm: two(p.mi), ss: two(p.s), ampm: p.h < 12 ? 'AM' : 'PM',
  };
}

// card colours: mixed = the date/time light and the words dark; dark = every card dark; light = every card light
const shade = (scheme, kind) => (scheme === 'light' ? 'light' : scheme === 'dark' ? 'dark' : kind === 'num' ? 'light' : 'dark');

function buildCards(ctx, mode, scheme, extraOpts) {
  const root = ctx.root;
  ensureCss(root, 'gp-flip-css', CSS);
  clear(root);
  root.style.overflow = 'hidden';
  root.style.height = ctx.h + 'px';
  const wrap = el('div', 'gp-flip');
  if (!ctx.style.font) wrap.style.fontFamily = "'gp-arimo', 'Arimo', 'Helvetica Neue', Helvetica, Arial, sans-serif";
  root.appendChild(wrap);
  const cards = {};
  flipLayout(mode, ctx.w, ctx.h, extraOpts).forEach((c) => {
    const card = el('div', c.kind === 'label' ? 'gp-flip-label' : 'gp-flip-card gp-flip-' + shade(scheme, c.kind));
    card.style.cssText = 'left:' + c.x.toFixed(1) + 'px;top:' + c.y.toFixed(1) + 'px;width:' + c.w.toFixed(1) + 'px;height:' + c.h.toFixed(1) + 'px;font-size:' + c.font.toFixed(1) + 'px'
      + (c.align ? ';justify-content:' + (c.align === 'right' ? 'flex-end' : 'flex-start') : '');
    if (c.kind === 'label') {
      const face = el('span', 'gp-flip-face');
      card.appendChild(face);
      wrap.appendChild(card);
      cards[c.key] = { card, face, value: null, label: true };
      return;
    }
    // a split-flap card: a top half and a bottom half that meet at the seam; a change drops flaps over them (flipStep)
    const top = half(card, 'gp-flip-top'), bot = half(card, 'gp-flip-bot');
    wrap.appendChild(card);
    cards[c.key] = { card, top, bot, value: null, busy: null, queue: [] };
  });
  return cards;
}

// One half of a split-flap card (the top or the bottom), with the card's whole face inside, of which it shows its half.
function half(card, cls) {
  const h = el('div', 'gp-flip-half ' + cls), inner = el('span', 'gp-flip-in');
  h.appendChild(inner);
  card.appendChild(h);
  return inner;
}

// Turn a card over to `next`, as a split-flap does: the old top half falls forward on the hinge at the seam (showing the new top
// behind it), then the new bottom half drops into place. `ms` is the whole turn. Resolves when it has landed.
export function flipStep(c, next, ms) {
  const prev = c.cur != null ? c.cur : c.top.textContent;     // a card may keep its own value (c.cur) and draw it itself (c.put)
  const put = c.put || ((span, ch) => { span.textContent = ch; });
  if (c.cur != null) c.cur = next;
  const card = c.card, half1 = ms / 2;
  put(c.top, next);                                            // revealed behind the falling flap
  const flapTop = el('div', 'gp-flip-half gp-flip-top gp-flip-flap'), flapBot = el('div', 'gp-flip-half gp-flip-bot gp-flip-flap');
  const t1 = el('span', 'gp-flip-in'), b1 = el('span', 'gp-flip-in');
  const s1 = el('div', 'gp-flip-shade'), s2 = el('div', 'gp-flip-shade');
  flapTop.append(t1, s1); flapBot.append(b1, s2);
  put(t1, prev); put(b1, next);
  // Both flaps sit 1 px in front of the card. In the card's 3D space a flap lying flat on the card is level with the half under it,
  // and anything tipped past flat goes behind the card: the old bottom half then showed through the new one as it landed (it
  // looked as if the bottom of the card lagged). So the landing eases out without swinging past flat.
  const Z = 'translateZ(1px) ';
  flapTop.style.transform = Z + 'rotateX(0deg)';
  flapBot.style.transform = Z + 'rotateX(90deg)';
  card.append(flapTop, flapBot);
  const ease1 = 'cubic-bezier(.55,0,.9,.4)', ease2 = 'cubic-bezier(.2,.7,.35,1)';
  const a = flapTop.animate([{ transform: Z + 'rotateX(0deg)' }, { transform: Z + 'rotateX(-90deg)' }], { duration: half1, easing: ease1, fill: 'forwards' });
  s1.animate([{ opacity: 0 }, { opacity: 0.55 }], { duration: half1, easing: ease1, fill: 'forwards' });
  return a.finished.then(() => {
    flapTop.remove();
    const b = flapBot.animate([{ transform: Z + 'rotateX(90deg)' }, { transform: Z + 'rotateX(0deg)' }], { duration: half1, easing: ease2, fill: 'forwards' });
    s2.animate([{ opacity: 0.45 }, { opacity: 0 }], { duration: half1, easing: ease2, fill: 'forwards' });
    return b.finished;
  }).then(() => { put(c.bot, next); flapBot.remove(); }).catch(() => { put(c.bot, next); flapTop.remove(); flapBot.remove(); });
}

// Put a value on a card: the first time just shows it; later changes drop one flap (a change that comes while a flap is still
// falling waits for it, so the card always ends on the newest value).
function show(c, v, animate) {
  if (!c || c.value === v) return;
  const first = c.value === null;
  c.value = v;
  if (c.label) { c.face.textContent = v; return; }
  if (first || !animate || typeof c.card.animate !== 'function') { c.top.textContent = v; c.bot.textContent = v; return; }
  const run = () => flipStep(c, c.value, 360).then(() => { c.busy = null; if (c.bot.textContent !== c.value) c.busy = run(); });
  if (!c.busy) c.busy = run();
}


// Date widget with `cards` set: stack, big or row.
export function flipDate(ctx, time) {
  const o = ctx.opts, cards = buildCards(ctx, o.cards, o.card_colors);
  const tick = () => {
    const v = flipValues(time.parts(new Date(Date.now() + (o.day_offset || 0) * 86400000)));
    Object.keys(cards).forEach((k) => show(cards[k], v[k], true));
  };
  ctx.every(30000, tick);
}

// Clock style `flip`: hour and minute cards (and seconds), AM/PM small on the hour card unless hidden or 24-hour.
export function flipClock(ctx, time) {
  const o = ctx.opts, seconds = o.show_seconds === true, cards = buildCards(ctx, 'clock', o.card_colors, { seconds });
  let mer = null;
  if (o.format !== '24h' && o.hide_meridiem === false) { mer = el('span', 'gp-flip-mer'); cards.hh.card.appendChild(mer); }
  const tick = () => {
    const v = flipValues(time.parts(new Date()), o);
    ['hh', 'mm', 'ss'].forEach((k) => show(cards[k], v[k], true));
    if (mer) mer.textContent = v.ampm;
  };
  ctx.every(seconds ? 1000 : 5000, tick);
}
