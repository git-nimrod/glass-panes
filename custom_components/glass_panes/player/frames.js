// How smoothly a pane runs (Dec 6, 2026: what moving widgets cost on the glass). Loaded by player.js only on the mirror (its page or a
// browser box the app opened) or with ?debug=1.
// 3 s after a pane appears, count frames for 10 s, then stop: nothing runs the rest of the time. A newer pane cancels an older count.
let run = 0, result = null;

/** The result for the heartbeat, once: "&fps=58&p95=20&worst=40&fps_pane=house" (empty when there is none). */
export function take() {
  const f = result;
  result = null;
  return f ? '&fps=' + f.fps + '&p95=' + f.p95 + '&worst=' + f.worst + '&fps_pane=' + encodeURIComponent(f.pane) : '';
}

/** Measure, then call done(text) once, e.g. "house: 58 fps, p95 20 ms, worst 40 ms": frames a second, the 95th-percentile and worst
 *  frame in ms. The numbers wait for take(). */
export function measure(pane, done) {
  const mine = ++run;
  setTimeout(() => {
    if (mine !== run) return;
    const iv = [];
    let last = performance.now();
    const end = last + 10000;
    const tick = (t) => {
      if (mine !== run) return;
      iv.push(t - last);
      last = t;
      if (t < end) { requestAnimationFrame(tick); return; }
      iv.sort((a, b) => a - b);
      result = { pane, fps: Math.round(iv.length / 10), p95: Math.round(iv[Math.floor(iv.length * 0.95)]), worst: Math.round(iv[iv.length - 1]) };
      done(pane + ': ' + result.fps + ' fps, p95 ' + result.p95 + ' ms, worst ' + result.worst + ' ms');
    };
    requestAnimationFrame(tick);
  }, 3000);
}

/** A browser box the mirror app opened for one widget (?island=) has no heartbeat: it sends its count to the app's /frames once (Android
 *  app 1.2.0 and later; an older app refuses it and nothing else changes). Only the app on the device itself listens there. */
export function send(appUrl, island) {
  const r = take();
  if (r) fetch(appUrl + '/frames?island=' + encodeURIComponent(island) + r, { mode: 'cors' }).catch(() => {});
}
