// Fog for weather_particles (effect fog): a faint, still veil with long ribbons of mist drifting across it at different heights and speeds.
// Loaded only while there is fog (fun.js drawMist).
//
// Everything is drawn once, when the fog starts, from smooth noise. The ribbons are thin and long, streaked along their length,
// feathered and tapered, so the fog reads as layers passing by; the lower ones are nearer (longer, a little stronger, faster). The fog
// fades out just before the bottom of its box, so a box over part of the screen has no hard edge. Each picture is worked out small,
// then stretched to full size with a fine dither (fogStretch), as a faint haze on black otherwise shows bands.
// Looks tried and dropped (owner, Dec 13 2026): curling, finely detailed mist with lit edges looked like smoke, and a thick bank across
// the box looked like a white blob.
// What costs on the mirror (GeckoView on an Adreno 306, which composites in software) is the area that moves: a WebGL shader redrawing
// the fog every frame ran at 4-5 frames a second, and whole-screen layers sliding past each other dropped the page from 60 to 2. Here
// the veil stays still and only the ribbons move, and the page holds 60. The Still update style and reduced motion stop them.

const G = 64;                                            // random values per side of the noise grid

function grid(seed) {
  const g = new Float32Array(G * G);
  for (let i = 0, x = seed | 0 || 1; i < g.length; i++) { x ^= x << 13; x ^= x >>> 17; x ^= x << 5; g[i] = (x >>> 0) / 4294967296; }
  return g;
}

// smooth value noise that repeats every `period` cells sideways
function noiseFn(g, period) {
  const at = (i, j) => g[(((j % G) + G) % G) * G + (((i % period) + period) % period) % G];
  return (x, y) => {
    const i = Math.floor(x), j = Math.floor(y), fx = x - i, fy = y - j, ux = fx * fx * (3 - 2 * fx), uy = fy * fy * (3 - 2 * fy);
    const a = at(i, j) + (at(i + 1, j) - at(i, j)) * ux, b = at(i, j + 1) + (at(i + 1, j + 1) - at(i, j + 1)) * ux;
    return a + (b - a) * uy;
  };
}

// `oct` octaves, each twice as fine and `rough` times as strong; every octave still repeats within `cells` sideways. Returns 0..1.
function fbmFn(g, cells, oct = 4, rough = 0.5) {
  const n = Array.from({ length: oct }, (_, k) => noiseFn(g, cells << k));
  let total = 0;
  for (let k = 0, a = 1; k < oct; k++, a *= rough) total += a;
  return (x, y) => {
    let v = 0, amp = 1;
    for (let k = 0; k < oct; k++) { v += amp * n[k](x, y); x = x * 2; y = y * 2 + 3; amp *= rough; }
    return v / total;
  };
}

// how far up from the bottom of the box the fog fades out, in px
export const fogFade = (boxH) => Math.min(boxH * 0.45, 200);

const smooth = (a, b, x) => { const t = Math.min(1, Math.max(0, (x - a) / (b - a))); return t * t * (3 - 2 * t); };

const SCALE = 5;                                         // the veil is worked out at a fifth of its size

// A ribbon: a long, thin band of mist with fine streaks along it, feathered top and bottom and tapering at both ends. RGBA, w x h,
// worked out small and stretched later (fogStretch). Exported for tests.
export function fogRibbon(seed, w, h, o) {
  const fbm = fbmFn(grid(seed), 64, 3, 0.55), lump = fbmFn(grid(seed ^ 0x2c1b3c6d), 64, 2, 0.5);
  const c = /^#[0-9a-fA-F]{6}$/.test(o.color || '') ? o.color : '#dde5f0';
  const rgb = [1, 3, 5].map((i) => parseInt(c.slice(i, i + 2), 16));
  const px = new Uint8ClampedArray(w * h * 4);
  for (let y = 0; y < h; y++) {
    const v = (y + 0.5) / h * 2 - 1, across = Math.exp(-v * v * 3.2);              // soft across its height
    for (let x = 0; x < w; x++) {
      const u = (x + 0.5) / w, taper = smooth(0, 0.22, u) * smooth(1, 0.78, u);    // tapers away at both ends
      // streaks: the noise changes slowly along the ribbon and quickly across it; a slower lumpiness so it is never even
      const streak = fbm(u * 9, (y + 0.5) / h * 3.2), body = lump(u * 3, 0.5 + v * 0.4);
      const dens = across * taper * (0.25 + 0.75 * smooth(0.28, 0.78, streak)) * (0.45 + 0.55 * smooth(0.3, 0.7, body));
      if (dens <= 0.003) continue;
      const k = (y * w + x) * 4;
      px[k] = rgb[0]; px[k + 1] = rgb[1]; px[k + 2] = rgb[2]; px[k + 3] = dens * 255;
    }
  }
  return px;
}

// Stretches a small fog picture to w2 x h2 (smoothly, as the GPU would) and dithers its alpha: a faint haze on black has only some 30-40
// levels to go through, and stretched by the GPU each level became a wide flat band (owner, Dec 13 2026). A random step of up to one
// level either way, different for every pixel, breaks the bands up into a grain too fine to see. `fade` (0..1) is baked in, not left to
// CSS opacity, so the dither is not scaled away. The colour is the same everywhere in a fog picture, so only alpha is worked out.
export function fogStretch(px, w, h, w2, h2, rgb, fade = 1, rand = Math.random) {
  const out = new Uint8ClampedArray(w2 * h2 * 4), fx = (w - 1) / Math.max(1, w2 - 1), fy = (h - 1) / Math.max(1, h2 - 1);
  for (let y = 0; y < h2; y++) {
    const sy = y * fy, y0 = Math.floor(sy), y1 = Math.min(h - 1, y0 + 1), ty = sy - y0;
    for (let x = 0; x < w2; x++) {
      const sx = x * fx, x0 = Math.floor(sx), x1 = Math.min(w - 1, x0 + 1), tx = sx - x0;
      const a00 = px[(y0 * w + x0) * 4 + 3], a10 = px[(y0 * w + x1) * 4 + 3], a01 = px[(y1 * w + x0) * 4 + 3], a11 = px[(y1 * w + x1) * 4 + 3];
      const a = ((a00 + (a10 - a00) * tx) * (1 - ty) + (a01 + (a11 - a01) * tx) * ty) * fade;
      if (a <= 0) continue;
      const k = (y * w2 + x) * 4;
      out[k] = rgb[0]; out[k + 1] = rgb[1]; out[k + 2] = rgb[2];
      out[k + 3] = Math.floor(a + rand() + rand() - 0.5);                // triangular dither, about one level
    }
  }
  return out;
}

// Draws the fog into `parent` (a W x H box). Returns a stop function.
export function drawFog(parent, W, H, o, opts) {
  const speed = { slow: 0.6, medium: 1, fast: 1.7 }[o.speed] || 1, amount = { light: 0.65, medium: 1, heavy: 1.45 }[o.amount] || 1;
  const timers = [], r = rngFrom(opts.seed || 0.5);
  const c = /^#[0-9a-fA-F]{6}$/.test(o.color || '') ? o.color : '#dde5f0', rgb = [1, 3, 5].map((i) => parseInt(c.slice(i, i + 2), 16));
  let stopped = false;
  const canvas = (w, h, px, css) => {
    const cv = document.createElement('canvas');
    cv.width = w; cv.height = h;
    const c2 = cv.getContext('2d');
    if (!c2) return null;
    c2.putImageData(new ImageData(px, w, h), 0, 0);
    cv.style.cssText = 'position:absolute;' + css;
    return cv;
  };
  // the veil: a faint, even haze, slightly patchy, fading out towards the bottom of the box. Still, and drawn once.
  timers.push(setTimeout(() => {
    if (stopped) return;
    const w = Math.round(W / SCALE), h = Math.round(H / SCALE), px = new Uint8ClampedArray(w * h * 4);
    const patch = fbmFn(grid(0x2545f491), 2, 2, 0.5), fade = fogFade(H);
    for (let y = 0; y < h; y++) {
      const edge = smooth(0, fade, (h - 1 - y) / (h - 1) * H);
      for (let x = 0; x < w; x++) px[(y * w + x) * 4 + 3] = 255 * 0.10 * amount * edge * (0.6 + 0.4 * patch(x / w * 2, y / h * H / 400));
    }
    const veil = canvas(W, H, fogStretch(px, w, h, W, H, rgb), 'left:0;top:0;width:' + W + 'px;height:' + H + 'px;opacity:0;transition:opacity 4s');
    if (!veil) return;
    parent.appendChild(veil);
    requestAnimationFrame(() => requestAnimationFrame(() => { veil.style.opacity = '1'; }));
  }, 50));
  // the ribbons: spread down the box (never two in the same place), the lower ones nearer: longer, a little stronger and faster
  const n = Math.max(4, Math.round(7 * amount)), usable = Math.max(1, H - fogFade(H) * 0.6);
  for (let i = 0; i < n; i++) {
    timers.push(setTimeout(() => {
      if (stopped) return;
      const depth = (i + 0.5) / n, rh = Math.round(Math.min(H * 0.5, 50 + 70 * depth + r() * 30));
      const y = Math.min(usable - rh * 0.3, (depth * 0.85 + 0.05 + (r() - 0.5) * 0.08) * usable);
      const rw = Math.round(W * (0.7 + 0.5 * depth + r() * 0.2)), pace = (10 + 16 * depth) * (0.85 + r() * 0.3) * speed, secs = (W + rw) / pace;
      const sw = Math.max(32, Math.round(rw / 4)), sh = Math.max(8, Math.round(rh / 4)), seedR = (Math.floor(r() * 0x7fffffff)) | 1;
      const ribbon = canvas(rw, rh, fogStretch(fogRibbon(seedR, sw, sh, o), sw, sh, rw, rh, rgb, Math.min(1, (0.55 + 0.35 * depth) * amount)),
        'left:' + -rw + 'px;top:' + Math.round(y - rh / 2) + 'px;width:' + rw + 'px;height:' + rh + 'px;--mx:' + (W + rw) + 'px;' +
        'animation:gp-mist ' + secs.toFixed(0) + 's linear ' + -(((i * 0.618 + r() * 0.1) % 1) * secs).toFixed(1) + 's infinite;will-change:transform');
      if (ribbon) parent.appendChild(ribbon);
    }, 120 + i * 60));
  }
  return () => { stopped = true; timers.forEach(clearTimeout); };
}

function rngFrom(seed) {
  let x = Math.floor(seed * 2147483646) + 1;
  return () => { x = (x * 48271) % 2147483647; return (x - 1) / 2147483646; };
}
