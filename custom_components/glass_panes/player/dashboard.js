// ha_dashboard and ha_card: a Home Assistant (Lovelace) dashboard view, or one card from it, shown inside a pane next to Glass Panes widgets.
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
const MAIN_CSS_CLEAR = 'partial-panel-resolver::before{background:none!important}';   // HA 2026.12 paints the page here too
// HA 2026.10's ha-drawer: a fixed 256 px .sidebar-shell and an .app-content padded to make room for it (checked on 2026.10.4)
const DRAWER_CSS = '.sidebar-shell{display:none!important}.app-content{padding-left:0!important;margin-left:0!important}';
// See-through takes the page's background off where it is painted. It leaves --primary-background-color alone: gauges draw the part that
// isn't filled in with it (Home Assistant's own and modern-circular-gauge), so clearing it made that part vanish.
const DOC_CSS_CLEAR = 'html,body{background:transparent!important}html{--lovelace-background:transparent!important}';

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
  const main = deepFind(doc, 'home-assistant-main');
  if (main && main.shadowRoot) addStyle(main.shadowRoot, 'gp-main', (bare ? MAIN_CSS : '') + (clear ? MAIN_CSS_CLEAR : ''));
  if (bare) {
    if (main && main.shadowRoot) {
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

/** ha_card's panel view in the frame and the one card in it ({view, card}), or null before they are there. */
function panelCard(frame) {
  let doc;
  try { doc = frame.contentDocument; } catch (e) { return null; }
  const view = doc && deepFind(doc, 'hui-panel-view');
  const card = view && [...(view.shadowRoot ? view.shadowRoot.children : []), ...view.children].find((k) => k.localName !== 'style');
  return card ? { view, card } : null;
}

/**
 * How tall the dashboard view in the frame wants to be, in the frame's CSS pixels (-1 before it is there). For ha_card (`one`) the
 * card itself: its panel view is at least as tall as the frame, so only the card says whether it is cut off.
 */
function viewHeight(frame, one) {
  if (one) { const pc = panelCard(frame); return pc ? pc.card.getBoundingClientRect().height : -1; }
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
  if (canFrame(ctx, o, 'Home Assistant dashboard', path)) showView(ctx, path, o);
}

// ---------------------------------------------------------------- ha_card: one card from the person's own dashboards

export const CARDS_DASHBOARD = 'glass-panes-cards';

/** The card's view in the cards dashboard: the same as cards_dashboard.view_path in the integration (a test keeps them equal). */
export function cardView(paneId, widgetId) {
  return (String(paneId) + '--' + String(widgetId)).toLowerCase().replace(/[^a-z0-9_-]+/g, '-').replace(/^-+|-+$/g, '');
}

/** A card's name for people: "Mushroom entity card" for custom:mushroom-entity-card, "Entities" for entities. */
export function cardName(card) {
  const t = String((card && card.type) || '').replace(/^custom:/, '').replace(/[-_]+/g, ' ').trim();
  return t ? t.charAt(0).toUpperCase() + t.slice(1) + (/\bcard\b/i.test(t) || !/^custom:/.test(card.type) ? '' : ' card') : 'Card';
}

/**
 * ha_card. On a display: the card's own view in the cards dashboard (the integration writes one panel view per card there, see
 * cards_dashboard.py), shown like a dashboard widget, so Home Assistant draws it with the person's HACS resources, theme and
 * card-mod. In the builder (inside Home Assistant's frontend): the card drawn straight in the preview with the frontend's own
 * card helpers, so a change shows before the pane is saved (button-card templates only apply on the display).
 */
export function ha_card(ctx) {
  const o = { hide_header: true, ...(ctx.opts || {}), fit: (ctx.opts || {}).fit !== false };
  const card = o.card && typeof o.card === 'object' ? o.card : null;
  ctx.root.classList.add('gp-dash');
  if (!card || !card.type) { note(ctx, 'Home Assistant card: pick a card from a dashboard, or paste one.'); return; }
  const data = ctx.data || {};
  if (data.sameOriginFrontend && data.hass && typeof window.loadCardHelpers === 'function') { drawCard(ctx, card, data); return; }
  if (canFrame(ctx, o, 'Home Assistant card', cardName(card))) showView(ctx, CARDS_DASHBOARD + '/' + cardView(ctx.paneId, ctx.widgetId), o, true);
}

function drawCard(ctx, card, data) {
  let el = null;
  window.loadCardHelpers().then((helpers) => {
    if (!ctx.alive()) return;
    el = helpers.createCardElement(card);             // an unknown custom card comes back as Home Assistant's own error card
    el.hass = data.hass;
    el.style.cssText = 'display:block;width:100%';
    ctx.root.appendChild(el);
  }).catch((e) => note(ctx, 'Home Assistant card: could not draw it here (' + ((e && e.message) || e) + ').'));
  ctx.every(1000, () => { if (el && data.hass && el.hass !== data.hass) el.hass = data.hass; });   // the builder hands in a new hass on every change
}

/** Whether this player can show a Home Assistant view in a frame; when not, says why on the widget. */
function canFrame(ctx, o, what, name) {
  const data = ctx.data || {};
  if (!data.sameOriginFrontend && typeof data.getToken === 'function') {   // the player on a display
    const r = displayLogin(data, o.dark !== false);
    if (r === 'other_origin') { note(ctx, what + ': only works when the player is opened from Home Assistant itself.'); return false; }
    if (r === 'no_login') { note(ctx, what + ': this display has no login yet.'); return false; }
    return true;
  }
  if (!data.sameOriginFrontend) {                                    // demo data (the builder's demo mode, the test harness)
    note(ctx, what + ': ' + name + ' (shows live in the builder with live data, and on the mirror)');
    return false;
  }
  return true;
}

// `one`: ha_card's single card. A card that keeps its shape (a square button-card) is as tall in the box at any zoom, so when even the
// smallest zoom cuts it off, the card is made narrower instead (centred), until it fits or is a third of the box wide.
const reloadedOnce = new Set();      // views reloaded for coming up light (below), once per page load of the player, not per pane show

function showView(ctx, path, o, one = false) {
  const fit = o.fit === true;
  let zoom = Math.min(Math.max(Number(o.zoom) || (fit ? 2 : 1), 0.5), 2);
  const maxZoom = zoom;
  const w = Math.round(ctx.w || 1080), h = Math.round(ctx.h || 1920);
  const frame = document.createElement('iframe');
  frame.className = 'gp-dash-frame';
  frame.setAttribute('allowtransparency', 'true');
  frame.setAttribute('referrerpolicy', 'same-origin');
  frame.title = 'Home Assistant ' + path;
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
  let shown = false, shownAt = 0, dressedRoot = null;
  const tick = () => {
    if (!ctx.alive()) return;
    // Home Assistant marks its page dark or light (meta color-scheme); a frame whose scheme differs from ours is drawn on an opaque
    // backdrop (a dark grey band under the cards), so the frame takes the page's own scheme
    // A brand-new display login's first page load can come up following the system instead of dark (seen on HA 2026.10 with several
    // frames starting at once: the frontend settles its theme settings with Home Assistant after it has drawn); a reload, once, has it.
    let scheme = '';
    try { const m = frame.contentDocument.querySelector('meta[name="color-scheme"]'); scheme = (m && m.content) || ''; } catch (e) { /* not there yet */ }
    if (scheme && frame.style.colorScheme !== scheme) frame.style.colorScheme = scheme;
    if (shown && o.dark !== false && !o.theme && scheme && scheme !== 'dark' && Date.now() - shownAt > 4000 && !reloadedOnce.has(path)) {
      reloadedOnce.add(path);
      shown = false; dressedRoot = null; frame.style.transition = 'opacity .6s'; frame.style.opacity = '0';   // fade in again once dressed
      try { frame.contentWindow.location.reload(); } catch (e) { /* gone */ }
      return;
    }
    if (dressedRoot && dressedRoot.isConnected && dressedRoot.shadowRoot && dressedRoot.shadowRoot.getElementById('gp-root')) return;
    const ready = dress(frame, o);
    if (ready && (o.hide_header !== false || o.transparent !== false)) { try { dressedRoot = deepFind(frame.contentDocument, 'hui-root'); } catch (e) { dressedRoot = null; } }
    if (ready && !shown) {
      shown = true; shownAt = Date.now(); frame.style.opacity = '1';
      // once faded in, no transition is left on the frame: a browser may keep an animated element as a picture at its old scale
      setTimeout(() => { frame.style.transition = 'none'; }, 700);
    }
  };
  frame.addEventListener('load', () => {
    // Home Assistant answers a dashboard address it doesn't have with a bare "404: Not Found" page: say why in words instead
    let missing = false;
    try { const d = frame.contentDocument; missing = !!d && !d.querySelector('home-assistant') && /^\s*404/.test(d.body ? d.body.textContent : ''); } catch (e) { /* not ours */ }
    if (missing) {
      frame.remove();
      note(ctx, one ? 'Home Assistant card: the cards dashboard is not set up. In the builder, select this widget and press Set up cards.'
        : 'Home Assistant dashboard: Home Assistant has no dashboard at ' + path.split('/')[0] + '.');
      return;
    }
    tick();
  });
  ctx.every(1000, tick);

  // fit: once the cards are there, find the largest zoom at which the whole view fits the box; again when it has grown or shrunk, looked at every 10 minutes
  if (fit) {
    let search = null, settledAt = 0, settledH = 0, startAt = Date.now() + 2500, narrow = 1, narrowFrom = 0, gaveUp = false, narrowView = null, narrowAt = 1;
    const narrowTo = (pc, f) => {
      // with a width: auto margins alone let the flex row round it shrink a card with no width of its own (a round gauge) to nothing
      Object.assign(pc.view.style, f < 1 ? { width: '100%', maxWidth: (f * 100).toFixed(1) + '%', margin: '0 auto' } : { width: '', maxWidth: '', margin: '' });
      narrowView = pc.view; narrowAt = f;
    };
    ctx.every(1000, () => {
      if (!ctx.alive() || !shown) return;
      const now = Date.now();
      const pc = one && panelCard(frame);
      if (pc && (pc.view !== narrowView || narrowAt !== narrow)) narrowTo(pc, narrow);   // a rebuilt view starts at full width
      if (!search) {
        if (now < startAt || (settledAt && settledH && now - settledAt < 600000)) return;
        if (settledAt) {
          // as tall as when it settled: nothing to fit again (trying a bigger zoom to be sure was a blink every 10 minutes)
          const tall = viewHeight(frame, one) * zoom, was = settledH;
          if (tall <= 0) return;
          settledH = tall;
          if (!was || Math.abs(tall - was) <= 2) { if (was) settledAt = now; return; }
          narrowFrom = 0; gaveUp = false;                      // it may narrow further (kept narrow: no cut-off flash)
        }
        search = new FitSearch(maxZoom, h);
      }
      const hCss = viewHeight(frame, one);
      if (hCss <= 0) return;
      const next = search.next(zoom, hCss * zoom);
      if (search.done && pc && !gaveUp) {
        const tall = hCss * zoom, again = () => { search = null; settledAt = 0; startAt = now + 1000; };
        if (narrowFrom && tall >= narrowFrom - 1) { gaveUp = true; narrow = 1; narrowTo(pc, 1); again(); return; }   // narrower made it no shorter (words wrap)
        if (narrow > 0.34 && next <= search.minZoom + 0.005 && tall > h + 1) {
          narrowFrom = tall; narrow = Math.max(0.33, narrow * h / tall * 0.98); narrowTo(pc, narrow); again(); return;
        }
      }
      if (search.done) {
        // even at the smallest zoom the view is taller than the box: say so (the builder shows a hint on the widget)
        const short = next <= search.minZoom + 0.005 && hCss * zoom > h + 1;
        if ((ctx.root.dataset.fit === 'short') !== short) {
          if (short) ctx.root.dataset.fit = 'short'; else delete ctx.root.dataset.fit;
          ctx.root.dispatchEvent(new CustomEvent('gp-fit', { bubbles: true, composed: true }));
        }
      }
      if (Math.abs(next - zoom) > 0.005) { zoom = next; size(zoom); }
      if (search.done) { search = null; settledAt = now; settledH = 0; }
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
