// ha_dashboard: a Home Assistant (Lovelace) dashboard view shown inside a pane, next to Glass Panes widgets or filling the whole pane.
//
// How it works: the view is Home Assistant's own frontend in an <iframe> from the same address the player came from, so every
// Lovelace card (built-in and HACS) draws exactly as it does in a browser. It is NOT a copy of the cards.
//
// Signing in: the frontend reads its login from this browser's storage ("hassTokens", see home-assistant/frontend
// src/common/auth/token_storage.ts and home-assistant-js-websocket lib/auth.ts: a stored login is used as long as its hassUrl matches,
// with no refresh). On the mirror the player saves the display's own long-lived login there, in the same shape the library's
// createLongLivedTokenAuth uses (empty refresh_token, far-off expiry), marked `gp_display` so it is only ever replaced by us.
// A browser where a person is already signed in to Home Assistant is never touched: the view then shows as that person.
// In the builder the frontend around it is already signed in, so nothing is written there either.
//
// Cost: the whole Home Assistant frontend loads inside the mirror's browser engine. Expect tens of MB more per dashboard widget;
// check /status before and after. Switching to a pane with a dashboard takes a few seconds while the frontend starts.

const PATH = /^[a-z0-9][a-z0-9_-]*(\/[A-Za-z0-9_-]+)?$/;

// CSS put into the frontend's own shadow roots. These are Home Assistant internals (hui-root's .header, home-assistant-main's sidebar)
// and may change between Home Assistant versions; when they do, the header simply shows again.
const ROOT_CSS = '.header{display:none!important}#view,hui-view-container{padding-top:0!important;min-height:100vh!important}';
const VIEW_BG_CSS = 'hui-view-background{display:none!important}';
const MAIN_CSS = 'ha-sidebar{display:none!important}';
// HA 2026.10's ha-drawer: a fixed 256 px .sidebar-shell and an .app-content padded to make room for it (checked on 2026.10.4)
const DRAWER_CSS = '.sidebar-shell{display:none!important}.app-content{padding-left:0!important;margin-left:0!important}';
const DOC_CSS_CLEAR = 'html,body{background:transparent!important}' +
  'html{--primary-background-color:transparent!important;--lovelace-background:transparent!important;--secondary-background-color:transparent!important}';

function deepFind(root, tag, depth = 0) {
  if (!root || depth > 8) return null;
  const hit = root.querySelector(tag);
  if (hit) return hit;
  for (const n of root.querySelectorAll('*')) {
    if (n.shadowRoot) { const f = deepFind(n.shadowRoot, tag, depth + 1); if (f) return f; }
  }
  return null;
}

function addStyle(root, id, css) {
  if (!root || root.getElementById && root.getElementById(id) || root.querySelector && root.querySelector('#' + id)) return false;
  const s = root.ownerDocument ? root.ownerDocument.createElement('style') : document.createElement('style');
  s.id = id;
  s.textContent = css;
  (root.head || root).appendChild(s);
  return true;
}

/** Put the look in place inside the frontend (header off, sidebar off, see-through). Safe to call again and again. */
export function dress(frame, o) {
  let doc;
  try { doc = frame.contentDocument; } catch (e) { return false; }            // another address: nothing we may touch
  if (!doc || !doc.documentElement) return false;
  const clear = o.transparent !== false, bare = o.hide_header !== false;
  if (clear) addStyle(doc, 'gp-clear', DOC_CSS_CLEAR);
  if (!clear && !bare) return true;
  if (bare) {
    const main = deepFind(doc, 'home-assistant-main');
    if (main && main.shadowRoot) {
      addStyle(main.shadowRoot, 'gp-main', MAIN_CSS);
      main.style.setProperty('--mdc-drawer-width', '0px');
    }
    const drawer = deepFind(doc, 'ha-drawer');
    if (drawer && drawer.shadowRoot) addStyle(drawer.shadowRoot, 'gp-drawer', DRAWER_CSS);
  }
  const root = deepFind(doc, 'hui-root');
  if (root && root.shadowRoot) {
    if (bare) root.style.setProperty('--header-height', '0px');
    // a theme's picture behind the cards (hui-view-background, checked on HA 2026.10.4 with a Frosted Glass theme) goes with "see-through"
    addStyle(root.shadowRoot, 'gp-root', (bare ? ROOT_CSS : '') + (clear ? VIEW_BG_CSS : ''));
    return true;
  }
  return false;
}

/** The player on a display (its HAClient: getToken + base): make sure the frontend inside the frame can sign in as this display.
 *  Saves the display's login where the frontend looks for one ("hassTokens"), in the shape home-assistant-js-websocket's
 *  createLongLivedTokenAuth uses, but only when there is none or the saved one is ours (`gp_display`): a person's own login in
 *  this browser is never replaced. Returns 'ok', 'no_login' or 'other_origin' (the frame would be refused: Home Assistant only
 *  lets its own pages frame it). Kept here, not in data.js, so it loads only with a dashboard widget. */
export function displayLogin(data, dark) {
  let origin = location.origin;
  try { if (data.base) origin = new URL(data.base, location.href).origin; } catch (e) { return 'other_origin'; }
  if (origin !== location.origin) return 'other_origin';
  const token = data.getToken();
  if (!token) return 'no_login';
  try {
    let cur = null;
    try { cur = JSON.parse(localStorage.getItem('hassTokens') || 'null'); } catch (e) { cur = null; }
    if (cur && !cur.gp_display) return 'ok';                       // a person is signed in here: leave their login and settings alone
    if (!cur || cur.access_token !== token) {
      localStorage.setItem('hassTokens', JSON.stringify({ hassUrl: location.protocol + '//' + location.host, clientId: null,
        expires: Date.now() + 1e11, refresh_token: '', access_token: token, expires_in: 1e8, token_type: 'Bearer', gp_display: true }));
    }
    // the frontend's own per-browser settings (src/util/ha-pref-storage.ts): no sidebar, and dark or follow-the-system cards
    localStorage.setItem('dockedSidebar', JSON.stringify('always_hidden'));
    localStorage.setItem('selectedTheme', JSON.stringify(dark ? { theme: '', dark: true } : { theme: '' }));
  } catch (e) { /* storage may be unavailable: the frame then shows Home Assistant's sign-in page */ }
  return 'ok';
}

export const MIN_FIT = 0.75;

/**
 * Fitting a dashboard to its box (option `fit`): the largest zoom, up to the widget's own `zoom` (or 2), at which the whole view fits
 * without being cut off at the bottom, never below MIN_FIT. The same search as the Android app's (PaneDashboard.FitSearch): feed it
 * each try's measured height (in the box's pixels), it gives the next zoom to try, and `done` once it has settled.
 */
export class FitSearch {
  constructor(maxZoom, boxH, minZoom = MIN_FIT, maxTries = 6) {
    Object.assign(this, { maxZoom, boxH, minZoom, maxTries, lo: -1, hi: -1, tries: 0, done: false });
  }

  next(zoom, height) {
    this.tries++;
    if (height <= this.boxH) this.lo = Math.max(this.lo, zoom);
    else this.hi = this.hi < 0 ? zoom : Math.min(this.hi, zoom);
    const { lo, hi, maxZoom, minZoom, boxH } = this;
    const clamp = (v, a, b) => Math.min(Math.max(v, a), b);
    let guess;
    if (lo >= maxZoom - 0.01) guess = null;                                            // fits at the biggest
    else if (hi > 0 && hi <= minZoom + 0.01) guess = null;                             // too tall even at the smallest
    else if (lo > 0 && hi > 0) guess = hi - lo < 0.05 ? null : (lo + hi) / 2;          // between a fit and a miss
    else if (hi > 0) guess = clamp(zoom * boxH / height * 0.98, minZoom, hi - 0.01);   // only misses so far
    else guess = clamp(zoom * Math.min(1.3, boxH / height), lo + 0.01, maxZoom);       // only fits so far: grow
    if (guess === null || this.tries >= this.maxTries) { this.done = true; return lo > 0 ? lo : minZoom; }
    return Math.round(guess * 100) / 100;
  }
}

/** How tall the dashboard view in the frame wants to be, in the frame's CSS pixels (-1 before it is there). */
function viewHeight(frame) {
  let doc;
  try { doc = frame.contentDocument; } catch (e) { return -1; }
  const root = doc && deepFind(doc, 'hui-root');
  const view = root && root.shadowRoot && (root.shadowRoot.querySelector('#view') || root.shadowRoot.querySelector('hui-view-container'));
  if (!view) return -1;
  const inner = view.firstElementChild || view;
  return Math.max(inner.scrollHeight || 0, inner.getBoundingClientRect().height || 0);
}

function note(ctx, words) {
  const d = document.createElement('div');
  d.className = 'gp-dash-note';
  d.textContent = words;
  ctx.root.appendChild(d);
}

/**
 * In a browser box the mirror app opened (?island=), send errors from the dashboard's own frontend to the app's diary (/frames, app
 * 1.2.1; issue #34): they used to reach only adb logcat. At most 5 per page load, each once, cut to 200 characters. The frame is
 * same-origin, so its window can be listened to. An older app ignores the extra field.
 */
export function reportErrors(frame, appUrl, island, send = (u) => fetch(u, { mode: 'cors' }).catch(() => {})) {
  const seen = new Set();
  const report = (text) => {
    const t = String(text || '').replace(/\s+/g, ' ').trim().slice(0, 200);
    if (!t || seen.has(t) || seen.size >= 5) return;
    seen.add(t);
    send(appUrl + '/frames?island=' + encodeURIComponent(island) + '&error=' + encodeURIComponent(t));
  };
  try {
    const win = frame.contentWindow;
    win.addEventListener('error', (e) => report((e.message || 'error') + (e.filename ? ' at ' + e.filename.split('/').pop() + ':' + (e.lineno || 0) : '')));
    win.addEventListener('unhandledrejection', (e) => report('unhandled: ' + ((e.reason && (e.reason.message || e.reason)) || 'rejection')));
  } catch (e) { /* not same-origin after all: nothing to listen to */ }
  return report;
}

export function ha_dashboard(ctx) {
  const o = ctx.opts || {};
  const path = typeof o.path === 'string' ? o.path.replace(/^\/+|\/+$/g, '') : '';
  ctx.root.classList.add('gp-dash');
  if (!path) { note(ctx, 'Home Assistant dashboard: pick a dashboard view for this widget.'); return; }
  if (!PATH.test(path)) { note(ctx, 'Home Assistant dashboard: "' + path + '" is not a dashboard address (like lovelace/0 or dashboard-mirror/kitchen).'); return; }

  const data = ctx.data || {};
  if (!data.sameOriginFrontend && typeof data.getToken === 'function') {   // the player on a display
    const r = displayLogin(data, o.dark !== false);
    if (r === 'other_origin') { note(ctx, 'Home Assistant dashboard: only works when the player is opened from Home Assistant itself.'); return; }
    if (r === 'no_login') { note(ctx, 'Home Assistant dashboard: this display has no login yet.'); return; }
  } else if (!data.sameOriginFrontend) {                             // demo data (the builder's demo mode, the test harness)
    note(ctx, 'Home Assistant dashboard: ' + path + ' (shows live in the builder with live data, and on the mirror)');
    return;
  }

  const fit = o.fit === true;
  let zoom = Math.min(Math.max(Number(o.zoom) || (fit ? 2 : 1), 0.5), 2);
  const maxZoom = zoom;
  const w = Math.round(ctx.w || 1080), h = Math.round(ctx.h || 1920);
  const frame = document.createElement('iframe');
  frame.className = 'gp-dash-frame';
  frame.setAttribute('allowtransparency', 'true');
  frame.setAttribute('referrerpolicy', 'same-origin');
  frame.title = 'Home Assistant dashboard ' + path;
  // the frontend lays itself out for the frame's own size; zoom draws it bigger or smaller inside the same box
  frame.style.cssText = 'border:0;background:transparent;position:absolute;left:0;top:0;transform-origin:0 0;opacity:0;transition:opacity .6s';
  const size = (z) => {
    frame.style.width = Math.round(w / z) + 'px';
    frame.style.height = Math.round(h / z) + 'px';
    frame.style.transform = 'scale(' + z + ')';
  };
  size(zoom);
  frame.src = '/' + path;
  ctx.root.appendChild(frame);
  const island = new URLSearchParams(location.search).get('island');
  if (island && ctx.appUrl) frame.addEventListener('load', () => reportErrors(frame, ctx.appUrl, island));

  // the frontend builds itself over a few seconds after "load" and rebuilds parts when the view changes, so keep dressing it
  // (a full search of the frontend's shadow roots is not free on the mirror, so once dressed only a quick look at the same element)
  let shown = false, dressedRoot = null;
  const tick = () => {
    if (!ctx.alive()) return;
    if (dressedRoot && dressedRoot.isConnected && dressedRoot.shadowRoot && dressedRoot.shadowRoot.getElementById('gp-root')) return;
    const ready = dress(frame, o);
    if (ready && (o.hide_header !== false || o.transparent !== false)) { try { dressedRoot = deepFind(frame.contentDocument, 'hui-root'); } catch (e) { dressedRoot = null; } }
    if (ready && !shown) {
      shown = true; frame.style.opacity = '1';
      // once faded in, no transition is left on the frame: a browser may keep an animated element as a picture at its old scale
      setTimeout(() => { frame.style.transition = 'none'; }, 700);
    }
  };
  frame.addEventListener('load', tick);
  ctx.every(1000, tick);

  // fit: once the cards are there, find the largest zoom at which the whole view fits the box; again every 10 minutes (cards grow)
  if (fit) {
    let search = null, settledAt = 0, startAt = Date.now() + 2500;
    ctx.every(1000, () => {
      if (!ctx.alive() || !shown) return;
      const now = Date.now();
      if (!search) {
        if (now < startAt || (settledAt && now - settledAt < 600000)) return;
        search = new FitSearch(maxZoom, h);
      }
      const hCss = viewHeight(frame);
      if (hCss <= 0) return;
      const next = search.next(zoom, hCss * zoom);
      if (search.done) {
        // even at the smallest zoom the view is taller than the box: say so (the builder shows a hint on the widget)
        const short = next <= search.minZoom + 0.005 && hCss * zoom > h + 1;
        if ((ctx.root.dataset.fit === 'short') !== short) {
          if (short) ctx.root.dataset.fit = 'short'; else delete ctx.root.dataset.fit;
          ctx.root.dispatchEvent(new CustomEvent('gp-fit', { bubbles: true, composed: true }));
        }
      }
      if (Math.abs(next - zoom) > 0.005) { zoom = next; size(zoom); }
      if (search.done) { search = null; settledAt = now; }
    });
  }
  setTimeout(() => { if (!shown && ctx.alive()) { shown = true; frame.style.opacity = '1'; } }, 15000);   // never stay invisible
  ctx.onDestroy(() => {
    try { frame.src = 'about:blank'; } catch (e) { /* gone */ }
    frame.remove();
    // The frontend's memory is only given back when the engine collects it, which a quiet page rarely does (measured on the mirror:
    // ~60 MB stayed for minutes). On the mirror app, ask it to free what it can once the next pane has drawn. Older apps answer 404.
    if (ctx.kiosk && ctx.appUrl) setTimeout(() => { fetch(ctx.appUrl + '/engine/minimize', { cache: 'no-store' }).catch(() => {}); }, 3000);
  });
}
