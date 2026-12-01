// The round clock faces (Clock style analog, alarm and bars), in a file of their own so a pane with a round clock loads only
// this (about 5 KB) and not fun.js with all the decorations. Loaded only when a pane uses one.
import { clear } from './util.js';


const SVG_NS = 'http://www.w3.org/2000/svg';
function svg(tag, attrs, parent) {
  const n = document.createElementNS(SVG_NS, tag);
  for (const k of Object.keys(attrs)) n.setAttribute(k, attrs[k]);
  if (parent) parent.appendChild(n);
  return n;
}

// A round clock face drawn centred on (cx, cy) with radius R: the face, 60 ticks (the hours bolder), the numerals, and the hands.
// Returns the hands so the clock can turn them. Plain SVG; only `transform` changes after this, once a second at most.
function drawFace(parent, cx, cy, R, dark, allNumerals, seconds) {
  const ink = dark ? '#ececec' : '#1c1c1c', faceFill = dark ? '#151515' : '#f7f7f3', k = R / 88;
  svg('circle', { cx, cy, r: R, fill: faceFill }, parent);
  const at = (r, deg) => [cx + r * Math.sin(deg * Math.PI / 180), cy - r * Math.cos(deg * Math.PI / 180)];
  for (let i = 0; i < 60; i++) {
    const major = i % 5 === 0, a = at(R - (major ? 13 : 7) * k, i * 6), b = at(R - 3 * k, i * 6);
    svg('line', { x1: a[0].toFixed(2), y1: a[1].toFixed(2), x2: b[0].toFixed(2), y2: b[1].toFixed(2), stroke: ink, 'stroke-width': (major ? 3 : 1.1) * k, 'stroke-linecap': 'round' }, parent);
  }
  for (let n = 1; n <= 12; n++) {
    if (!allNumerals && n % 3 !== 0) continue;
    const pt = at(R * 0.73, n * 30);
    const t = svg('text', { x: pt[0].toFixed(2), y: pt[1].toFixed(2), 'text-anchor': 'middle', 'dominant-baseline': 'central', 'font-size': (allNumerals ? 21 : 24) * k, 'font-weight': 500, fill: ink,
      'font-family': 'Helvetica Neue, Helvetica, Arial, system-ui, sans-serif' }, parent);
    t.textContent = String(n);
  }
  const bar = (len, tail, width) => svg('rect', { x: cx - width / 2, y: cy - len, width, height: len + tail, rx: width / 2, fill: ink }, parent);
  const hour = bar(50 * k, 12 * k, 7 * k), minute = bar(74 * k, 12 * k, 5 * k);
  let second = null;
  if (seconds) {
    second = svg('g', {}, parent);
    svg('line', { x1: cx, y1: cy + 18 * k, x2: cx, y2: cy - 78 * k, stroke: '#d9382c', 'stroke-width': 2 * k, 'stroke-linecap': 'round' }, second);
    svg('circle', { cx, cy, r: 5.5 * k, fill: faceFill, stroke: '#d9382c', 'stroke-width': 2.2 * k }, second);
  } else {
    svg('circle', { cx, cy, r: 4.5 * k, fill: ink }, parent);
  }
  return { hour, minute, second, cx, cy };
}

// The "bars" face: no dial, no numbers, nothing but twelve bold bars (the quarters longer and heavier) and square-ended block hands,
// drawn in the widget's text colour straight on the glass. Made to sit beside the poster calendar. The second hand (Show seconds) is a
// thin line in the dim colour, never red. Returns the hands, like drawFace.
export function drawBars(parent, cx, cy, R, seconds) {
  const ink = { style: 'fill: currentColor' }, k = R / 88;
  for (let i = 0; i < 12; i++) {
    const quarter = i % 3 === 0, w = (quarter ? 8 : 5) * k, len = (quarter ? 26 : 15) * k;
    svg('rect', { x: cx - w / 2, y: cy - R, width: w, height: len, transform: 'rotate(' + i * 30 + ' ' + cx + ' ' + cy + ')', ...ink }, parent);
  }
  const block = (len, tail, w) => svg('rect', { x: cx - w / 2, y: cy - len, width: w, height: len + tail, ...ink }, parent);
  const hour = block(52 * k, 12 * k, 10 * k), minute = block(80 * k, 12 * k, 7 * k);
  let second = null;
  if (seconds) {
    second = svg('g', {}, parent);
    svg('rect', { x: cx - 1 * k, y: cy - 82 * k, width: 2 * k, height: 100 * k, style: 'fill: var(--gp-dim, #8a8a8a)' }, second);
  }
  // the centre: a small solid square on top of the hands
  const pin = svg('rect', { x: cx - 6 * k, y: cy - 6 * k, width: 12 * k, height: 12 * k, ...ink }, parent);
  return { hour, minute, second, pin, cx, cy };
}

// The two round looks. "analog" is a traditional face (numerals 1 to 12, the minute marks, a red second hand when Show seconds is on).
// "alarm" is a bedside alarm clock: two bells and a striker on top, feet, a coloured case (the widget's text colour when it is a #rrggbb, else red)
// and a small gold alarm hand. Both follow the time zone option and the light/dark face option.
export function roundClock(ctx, { zoneTime, clockAngles }) {
  const o = ctx.opts, time = zoneTime(ctx, o.timezone), alarm = o.style === 'alarm', dark = o.face === 'dark', seconds = o.show_seconds === true;
  const place = { left: 'xMinYMid', right: 'xMaxYMid' }[ctx.style.align] || 'xMidYMid';
  const root = svg('svg', { viewBox: alarm ? '0 0 200 234' : '0 0 200 200', preserveAspectRatio: place + ' meet', width: '100%', height: '100%', role: 'img', 'aria-label': 'Clock' });
  root.setAttribute('class', 'gp-clock-svg');
  root.style.display = 'block';
  let hands;
  if (o.style === 'bars') {
    hands = drawBars(root, 100, 100, 92, seconds);
    root.appendChild(hands.pin);                                           // the pin stays above the hands
  } else if (!alarm) {
    svg('circle', { cx: 100, cy: 100, r: 98, fill: '#2b2b2b' }, root);
    hands = drawFace(root, 100, 100, 89, dark, true, seconds);
  } else {
    const body = /^#[0-9a-f]{6}$/i.test(ctx.style.color || '') ? ctx.style.color : '#d9453d', metal = dark ? '#9a9a9a' : '#7d7d7d';
    for (const sign of [-1, 1]) {
      svg('line', { x1: 100 + sign * 50, y1: 196, x2: 100 + sign * 62, y2: 224, stroke: body, 'stroke-width': 10, 'stroke-linecap': 'round' }, root);          // feet
      svg('path', { d: 'M-34 0 A34 34 0 0 1 34 0 Z', transform: 'translate(' + (100 + sign * 52) + ' 48) rotate(' + (sign * 34) + ')', fill: body }, root);        // bells
    }
    svg('rect', { x: 72, y: 12, width: 56, height: 6, rx: 3, fill: metal }, root);                                                                              // striker
    svg('line', { x1: 100, y1: 18, x2: 100, y2: 40, stroke: metal, 'stroke-width': 5, 'stroke-linecap': 'round' }, root);
    svg('circle', { cx: 100, cy: 128, r: 86, fill: body }, root);                                                                                                // the case
    hands = drawFace(root, 100, 128, 72, dark, false, seconds);
    // the small alarm hand is decoration (about 8 o'clock); the real hands go back on top of it
    const k = 72 / 88, a = 245 * Math.PI / 180;
    svg('line', { x1: 100, y1: 128, x2: (100 + 38 * k * Math.sin(a)).toFixed(2), y2: (128 - 38 * k * Math.cos(a)).toFixed(2), stroke: '#e0a73a', 'stroke-width': 3 * k, 'stroke-linecap': 'round' }, root);
    root.appendChild(hands.hour); root.appendChild(hands.minute); if (hands.second) root.appendChild(hands.second);
  }
  clear(ctx.root);
  ctx.root.appendChild(root);
  const turn = (node, deg) => { if (node) node.setAttribute('transform', 'rotate(' + deg.toFixed(2) + ' ' + hands.cx + ' ' + hands.cy + ')'); };
  const tick = () => {
    const a = clockAngles(time.parts(new Date()));
    turn(hands.hour, a.hour); turn(hands.minute, a.minute); turn(hands.second, a.second);
  };
  ctx.every(seconds ? 1000 : 5000, tick);
}

