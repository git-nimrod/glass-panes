// Glass Panes player: draws one pane (a canvas of positioned widgets) in any browser.
//
// Address options (all optional):
//   ?pane=house         which pane to show (default mirror)
//   ?follow=<entity>    follow an entity whose state is a pane id (the display's select) and switch panes with it
//   ?display=<id>       a display set up in Home Assistant: use its select entity, its timezone and its current pane
//   ?mock=1             invent data for every widget; no Home Assistant needed (for previews)
//   ?bindings=<url>     a bindings file (entities per widget); without one, widgets show their empty state
//   ?tz=America/Chicago timezone for times (default: this device's own zone)
//   ?ha=<origin>        Home Assistant address if the player is not served by Home Assistant itself
//   ?panes=<url/>       where pane files live (default ../panes/), ?assets=<url/> for images and video (default ../assets/)
//   ?kiosk=1            inside the Mirror Kiosk app: lets the page set backlight brightness and play video natively
//   #t=<token>          (address fragment, not a ?option) a kiosk app may hand over the token once this way; it is saved and removed
//   ?tokenkey=<name>    look for the saved access token under this name in this browser's own storage (default glass_panes_token).
//                       Lets a device that already has a token saved by an older page reuse it. Only the NAME goes in the address.
//   ?force=a:hide,b:show  preview only: switch those widgets off or on whatever their "show when" rules say
//   ?debug=1            show errors on screen (and the frame rate measured 3 s after each pane appears)
//
// Drawing is done by engine.js (shared with the sidebar builder); this file is the address options, the data client and the token.

import { PaneRenderer } from './engine.js';
import { HAClient } from './data.js';
import { displayZone, makeTime, okState } from './util.js';
import { updateNotice } from './empty.js';

const q = new URLSearchParams(location.search);
// Served by Home Assistant (the normal case), the player only ever talks to that same Home Assistant: an `ha=` in the address is ignored,
// so a crafted link can never make it send its login somewhere else.
const SERVED_BY_HA = location.pathname.startsWith('/glass_panes/');
const own = (v) => { try { return v && (!SERVED_BY_HA || new URL(v, location.href).origin == location.origin) ? v : null; } catch (e) { } };   // and so do panes=, assets=, bindings=
const cfg = {
  pane: q.get('pane') || 'mirror',
  follow: q.get('follow'),
  display: q.get('display'),
  mock: q.has('mock'),
  bindings: own(q.get('bindings')),
  kiosk: q.has('kiosk'),
  debug: q.has('debug'),
  ha: SERVED_BY_HA ? '' : (q.get('ha') || ''),
  paneBase: own(q.get('panes')) || '../panes/',
  assetBase: own(q.get('assets')) || '../assets/',
  schemaBase: '../schema/',
  appUrl: 'http://127.0.0.1:8099',
  island: /^[a-z0-9_]{1,64}$/.test(q.get('island') || '') ? q.get('island') : null,   // island.js
  force: Object.fromEntries((q.get('force') || '').split(',').map((p) => p.split(':')).filter((p) => /^[a-z0-9_]+$/.test(p[0]) && (p[1] === 'show' || p[1] === 'hide'))),
};

// the name the token is saved under in this browser's storage; only a plain name is accepted, and never one of Home Assistant's own
// (its frontend keeps the user's full login under "hassTokens" in this same storage)
const requestedKey = q.get('tokenkey');
const plainKey = requestedKey && /^[A-Za-z0-9_.-]{1,64}$/.test(requestedKey) && !/^hass/i.test(requestedKey) ? requestedKey : 'glass_panes_token';
// a player NOT served by Home Assistant keeps a separate login per Home Assistant address, so a token is only ever sent where it was saved
let haOrigin = '';
try { haOrigin = cfg.ha ? new URL(cfg.ha).origin : ''; } catch (e) { haOrigin = 'invalid'; }
const TOKEN_KEY = haOrigin ? plainKey + '@' + haOrigin : plainKey;
const getToken = () => { try { return localStorage.getItem(TOKEN_KEY); } catch (e) { return null; } };

// A kiosk app can hand over the access token once, in the address fragment (#t=<token>). A fragment is never sent to any server.
// Save it, then take it out of the address so it is not left in the page history.
(function takeTokenFromFragment() {
  const m = /^#t=([^&]+)$/.exec(location.hash);
  if (!m) return;
  try { localStorage.setItem(TOKEN_KEY, decodeURIComponent(m[1])); } catch (e) { /* storage may be unavailable */ }
  try { history.replaceState(null, '', location.pathname + location.search); } catch (e) { /* ignore */ }
})();

let time = makeTime(q.get('tz') || undefined);   // replaced by the display's timezone when ?display= has one and ?tz= was not given
const stage = document.getElementById('stage');
const errBox = document.getElementById('errors');
let registry = {}, client = null, renderer = null, bindingsFile = null, current = null;
let isl = null, islW = null;     // island.js and the island's widget, only for ?island=
let mock = null;                // mock.js, loaded only for ?mock=1 (a display that talks to Home Assistant never downloads it)

function logError(where, err) {
  console.error('[glass_panes]', where, err);
  if (!cfg.debug) return;
  errBox.style.display = 'block';
  errBox.textContent += where + ': ' + (err && err.message ? err.message : err) + '\n';
}

// ---------------------------------------------------------------- scaling
// Scale the pane's canvas (1080x1920, or 1920x1080 wide) to fit the window: 1:1 on the mirror, 2/3 in older apps' 720x1280 window.
function fit() {
  if (isl) return isl.islandFit(stage, islW);
  const size = (renderer && renderer.size) || { w: 1080, h: 1920 };
  const s = Math.min(window.innerWidth / size.w, window.innerHeight / size.h);
  stage.style.transform = 'translate(-50%, -50%) scale(' + s + ')';
}

// ---------------------------------------------------------------- overflow check (also window.glassPanesCheck())
window.glassPanesCheck = () => (renderer ? renderer.checkOverflow() : []);
if (cfg.debug) setInterval(() => {
  const bad = window.glassPanesCheck();
  if (bad.length) { errBox.style.display = 'block'; errBox.textContent = 'overflow: ' + bad.map((b) => b.widget + ' (' + b.content + ' in ' + b.box + ')').join(', '); }
}, 2000);

// ---------------------------------------------------------------- panes
async function loadPane(id) {
  if (client && !cfg.mock) {
    const saved = await client.pane(id);        // a pane saved from the builder, or the shipped one, from the integration
    if (saved) return saved;
  }
  const r = await fetch(cfg.paneBase + encodeURIComponent(id) + '.json', { cache: 'no-store' });
  if (!r.ok) throw new Error('pane "' + id + '" not found (' + r.status + ')');
  return r.json();
}

let turn = 0;               // counts what the select asked for, so a slow load that is no longer wanted is dropped
let wanted = null;          // the pane the display is supposed to show (the select entity's value, or ?pane=)
let beating = false;        // the heartbeat to the mirror app has started
function beat() {
  if (!cfg.kiosk) return;
  fetch(cfg.appUrl + '/alive?pane=' + encodeURIComponent(current || '') + '&want=' + encodeURIComponent(wanted || '') + (fm ? fm.take() : ''), { mode: 'cors' }).catch(() => {});
}

// Frame rate once per pane (frames.js)
let fm = null;
function measureFrames(id) {
  if (cfg.kiosk || cfg.debug || cfg.island) import('./frames.js').then((m) => { fm = m; m.measure(id, (t) => { if (cfg.debug) logError('frames', t); if (cfg.island && !cfg.kiosk) m.send(cfg.appUrl, cfg.island); else if (beating) beat(); }); }).catch(() => {});
}

async function showPane(id) {
  const mine = turn;
  let pane = await loadPane(id);
  if (isl) { pane = isl.islandPane(pane, cfg.island); islW = pane.widgets[0]; fit(); }
  // pick up bindings changed since the last pane (not for ?bindings=<file> or mock mode, which stay as they were)
  if (!cfg.mock && !cfg.bindings && current !== null) bindingsFile = (await client.bindings()) || bindingsFile;
  if (mine !== turn) return;
  current = pane.id;
  document.title = 'Lemon Glass Panes: ' + pane.name;
  const slotsFor = cfg.mock ? mock.mockBindings(registry, pane)
    : ((bindingsFile && bindingsFile.bindings && bindingsFile.bindings[pane.id]) || {});
  renderer.time = time;
  renderer.show(pane, slotsFor);
  fit();                           // the pane sets the stage's shape
  updateNotice(pane);              // a pane with no widgets at all says so for a few minutes, instead of looking broken
  if (cfg.force) renderer.setForce(cfg.force);          // ?force=: look at both layouts of a pane with rules
  // a pane with no video should never sit under a video the app is still playing (an older page may have started one)
  if (cfg.kiosk && !(pane.widgets || []).some((w) => w.type === 'video')) fetch(cfg.appUrl + '/video/stop', { mode: 'cors' }).catch(() => {});
  // kiosk only, for a new pane or level: a reload keeps the Brightness slider
  const lit = pane.id + ':' + pane.brightness; let was;
  try { was = localStorage['gp-lit']; localStorage['gp-lit'] = lit; } catch (e) { }
  if (cfg.kiosk && pane.brightness != null && lit != was) fetch(cfg.appUrl + '/brightness/' + pane.brightness, { mode: 'cors' }).catch(() => {});
  measureFrames(pane.id);
  if (beating) beat();            // a pane change reaches the mirror app now, not up to 30 s later
}

async function followEntity() {
  let shown = null;         // pane_revision on screen: a save of that pane or its bindings changes it
  const apply = async () => {
    const s = await client.state(cfg.follow);
    const at = (s && s.attributes) || {}, id = okState(s) ? String(s.state).toLowerCase() : '', rev = at.pane_revision, ov = at.camera_overlay;
    if (id) { wanted = id; turn++; }
    const mine = turn;
    if (id && (id !== current || rev && shown && rev !== shown)) {
      try { await showPane(id); } catch (e) {
        logError('follow', e);
        setTimeout(() => mine === turn && apply(), 15000);           // still the pane to show: try again
        return;
      }
      if (mine !== turn) return;
    }
    if (id && id === current) shown = rev;
    renderer.setPictures(at.picture_revisions);
    if (ov || renderer.overlay) (await import('./camera.js')).setOverlay(renderer, ov);
  };
  client.track([cfg.follow]);
  client.onChange((changed) => { if (changed === null || changed === cfg.follow) apply(); });
  await apply();
}

// ---------------------------------------------------------------- setup screen (developer data path)
function hideBoot() { const b = document.getElementById('boot'); if (b) b.style.display = 'none'; }

function showSetup(message) {
  hideBoot();
  const box = document.getElementById('setup');
  box.style.display = 'flex';
  document.getElementById('forwho').textContent = cfg.display ? 'for the display “' + cfg.display + '”' : '';
  document.getElementById('seterr').textContent = message || '';
  document.getElementById('save').onclick = () => {
    const v = document.getElementById('tok').value.trim();
    if (!v) return;
    try { localStorage.setItem(TOKEN_KEY, v); } catch (e) { /* ignore */ }
    location.reload();
  };
}

async function main() {
  const bootStarted = Date.now();
  if (cfg.kiosk) {                                // the kiosk's start-up screen; its logo follows /boot/screen
    document.getElementById('boot').style.display = 'flex';
    fetch(cfg.appUrl + '/boot/screen').then((r) => r.json()).then((b) => { if (b.logo === false) document.getElementById('bootlogo').className = 'off'; }).catch(() => {});
  }
  if (cfg.island) isl = await import('./island.js');
  fit();
  window.addEventListener('resize', fit);
  registry = (await (await fetch(cfg.schemaBase + 'widgets.json')).json()).widgets;
  if (cfg.mock) { mock = await import('./mock.js'); client = new mock.MockClient(time); window.glassPanesMock = client; }   // handle for testing
  else {
    if (!getToken()) { showSetup(); return; }
    client = new HAClient({
      base: cfg.ha, getToken,
      // only forget a token this player saved itself; a borrowed one (?tokenkey=) belongs to whatever saved it
      onAuthFail: () => { if (plainKey === 'glass_panes_token') { try { localStorage.removeItem(TOKEN_KEY); } catch (e) { /* ignore */ } } showSetup('Token rejected. Paste a new one.'); },
    });
    if (cfg.bindings) bindingsFile = await (await fetch(cfg.bindings, { cache: 'no-store' })).json();
    else bindingsFile = await client.bindings();
    if (!cfg.bindings && bindingsFile === null) throw new Error('could not read the bindings from Home Assistant yet');
  }
  renderer = new PaneRenderer({ stage, client, time, assetBase: cfg.assetBase, kiosk: cfg.kiosk, appUrl: cfg.appUrl, debug: cfg.debug, defer: true, onError: logError });
  // tell the widgets watching an entity when it changes (null = reconnected, so refresh everything)
  client.onChange((id) => renderer.notify(id));
  client.connect();
  if (cfg.mock && cfg.bindings) bindingsFile = null;
  if (cfg.display && !cfg.mock) {
    const display = await client.display(cfg.display);
    // no answer usually means Home Assistant is still starting: retry the start rather than show the wrong pane for days
    if (!display) throw new Error('could not look up display "' + cfg.display + '" yet');
    if (display) {
      if (!q.has('pane')) cfg.pane = display.pane;
      if (!q.has('follow') && display.entity_id && !isl) cfg.follow = display.entity_id;
      if (!q.has('tz') && displayZone(display)) time = makeTime(displayZone(display));    // its own zone, else Home Assistant's
      // presence rules and the update style follow this display's entities
      const ents = display.entities || {};
      renderer.presenceEntity = ents.someone_there || null;
      renderer.setUpdateStyle(display.update_style);
      if (ents.update_style) {
        const follow = () => Promise.resolve(client.state(ents.update_style)).then((st) => { if (st) renderer.setUpdateStyle(st.state); }).catch(() => {});
        client.track([ents.update_style]);
        client.onChange((id) => { if (id === ents.update_style || id === null) follow(); });
      }
      // fade in when the light comes on (fadein.js); not in an island, the app fades the whole pane
      if (ents.fade_in && !isl) import('./fadein.js').then((m) => m.startFadeIn(stage, client, ents, cfg.kiosk && cfg)).catch((e) => logError('fade in', e));
    } else logError('display', new Error('there is no display "' + cfg.display + '"'));
  }
  wanted = cfg.pane;
  try { await showPane(cfg.pane); } catch (e) { logError('pane', e); }
  setTimeout(hideBoot, Math.max(0, 2500 - (Date.now() - bootStarted)));         // at least a moment of the animation, then the pane
  if (cfg.follow) await followEntity();
}

// If starting fails (Home Assistant still booting after a power cut, Wi-Fi not up yet ...), load the page again after a calm, growing
// wait: 10 s, 20 s, 40 s ... up to 5 minutes. The count lives in this tab's session storage and resets once a start succeeds.
const START_KEY = 'glass_panes_start_failures';
main().then(() => {
  try { sessionStorage.removeItem(START_KEY); } catch (e) { /* ignore */ }
  // Heartbeat every 30 s: the kiosk reloads a page that froze, and knows from the panes shown and asked for when it is fully booted.
  if (cfg.kiosk) { beating = true; beat(); setInterval(beat, 30000); }
  // The microphone sign. The Android app draws its own and answers /sign with "not found", which ends this at once. A Linux kiosk
  // can't draw over the page, so the page asks it every second and shows the sign itself: a small dot while the mic listens for
  // the wake word, "Listening…" while what you say goes to Home Assistant, "Thinking…" while it answers.
  if (cfg.kiosk) import('./sign.js').then((m) => m.watchSign(cfg.appUrl)).catch((e) => logError('sign', e));
}).catch((e) => {
  hideBoot();
  logError('start', e);
  if (cfg.mock || (e && e.message === '401')) return;           // a refused login keeps the sign-in screen; retrying would only fail again
  let n = 0;
  try { n = +(sessionStorage.getItem(START_KEY) || 0); sessionStorage.setItem(START_KEY, String(n + 1)); } catch (err) { /* ignore */ }
  setTimeout(() => location.reload(), Math.min(300000, 10000 * Math.pow(2, n)));
});
