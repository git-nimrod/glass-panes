// camera: a live picture from a Home Assistant camera, or nothing at all. No stills and no slideshow, so a camera costs nothing while
// it is not live (owner, Nov 27, 2026).
//
// Where the picture is drawn:
//  - inside the Mirror Kiosk Android app (capability `camera`): the app plays the camera's HLS stream natively on top of the page, in
//    this widget's box (/camera/start, like /video/start; the mirror's Firefox cannot open a video decoder for a <video>). A camera that
//    offers only WebRTC (a Wyze through wyzeapi) comes back as state "web", and the page then plays it itself as below.
//  - anywhere else (the builder's preview, a desktop browser, the Linux kiosk): WebRTC in the page, asked for the way Home Assistant's
//    own camera card asks (camera/webrtc/offer). Video only: a camera's sound never plays.
// Without a connection that can ask (made-up preview data), a quiet card says what would show there.
//
// Live means: the widget is on screen (its "show when" rule is on), and, with `live: presence` (the default), someone is at the mirror.
// A display with no presence sensor counts as someone being there. While not live, the widget draws nothing; a camera that is off
// (Wyze privacy, "Camera is off") or unreachable shows a small card unless `when_off: hide`.

import { kioskCan } from './widgets.js';

const RETRY_MS = [5000, 15000, 30000, 60000];
const webOnly = new Set();                          // cameras the Android app said it cannot play (WebRTC only)      // after a failure; a camera that is off is asked again every minute
const FIRST_FRAME_MS = 20000;                       // a session that gives no picture in this time counts as failed

/** What a refusal from Home Assistant means for the card: off (a privacy switch, "Camera is off"), offline, or another error. */
export function problemOf(err) {
  const code = String((err && err.code) || ''), msg = String((err && err.message) || '');
  if (/camera is off|turned off|privacy/i.test(msg)) return 'off';
  if (/unavailable|not.?found|offline|timed? ?out|not_connected|disconnected/i.test(code + ' ' + msg)) return 'offline';
  return 'error';
}

/** Should the picture be live now? */
export function wantLive(opts, shown, presenceKnown, someoneThere) {
  if (!shown) return false;
  if ((opts.live || 'presence') === 'always') return true;
  return !presenceKnown || someoneThere;
}

/** The widget's box in screen pixels, for the app (the page's CSS pixels times the device's pixel ratio). */
export function screenBox(r, ratio) {
  const k = ratio || 1;
  return { x: Math.round(r.left * k), y: Math.round(r.top * k), w: Math.round(r.width * k), h: Math.round(r.height * k) };
}

/** Same box, give or take a pixel or two (burn-in drift moves widgets a little; that is worth one message, not one per check). */
export function sameBox(a, b) {
  return !!a && !!b && ['x', 'y', 'w', 'h'].every((k) => Math.abs(a[k] - b[k]) <= 2);
}

const CORNER_ID = '_corner_camera';
let cornerUp = false;                               // a corner camera is up: the pane's own cameras wait

/** Where a corner camera (glass_panes.show_camera) sits on the pane's canvas (`stage`, 1080x1920 or wide): 16:9, 40 px from the edges. */
export const OVERLAY_WIDTH = { small: 360, medium: 480, large: 640 };
export function overlayBox(corner, size, stage = { w: 1080, h: 1920 }) {
  const w = OVERLAY_WIDTH[size] || OVERLAY_WIDTH.medium, h = Math.round(w * 9 / 16), m = 40;
  const c = String(corner || 'bottom_right');
  return { x: c.endsWith('left') ? m : stage.w - m - w, y: c.startsWith('top') ? m : stage.h - m - h, w, h };
}

/** The widget a corner camera is drawn with: an ordinary camera widget that is not one of the pane's widgets. */
export function overlaySpec(o, stage) {
  const b = overlayBox(o.corner, o.size, stage);
  return { id: CORNER_ID, type: 'camera', ...b, z: 9000, options: { live: 'always', look: 'rounded', when_off: 'show', fit: 'cover' } };
}

/** Show (or, with no `ov`, take away) a corner camera on a PaneRenderer. It is not one of the pane's widgets: nothing lays it out or
 *  checks it, and a pane change leaves it alone (the renderer's clear() only takes the pane's own widgets away). */
export function setOverlay(r, ov) {
  const key = ov ? JSON.stringify([ov, r.size && r.size.w]) : null, old = r.overlay;   // a tall <-> wide pane moves it
  if (old && old.key === key) return;
  if (old) {                                        // what clear() does for one widget
    const i = old.inst;
    i.alive = false;
    i.timers.forEach((t) => (typeof t === 'function' ? t() : clearInterval(t)));
    i.fns.forEach(([id, fn]) => { const set = r.watchers.get(id); if (set) set.delete(fn); });
    i.destroy.forEach((fn) => { try { fn(); } catch (e) { /* ignore */ } });
    i.root.remove();
  }
  r.overlay = null;
  cornerUp = !!ov;
  if (!ov) return;
  const inst = r._mount({ id: CORNER_ID }, overlaySpec(ov, r.size), { entity: ov.entity });
  delete inst.root.dataset.widget;
  inst.root.classList.add('gp-corner-camera');
  r.overlay = { key, inst };
}

export const LOOKS = {
  plain: { radius: 0, name: false },
  rounded: { radius: 18, name: true },
};

export function cardText(problem) {
  return problem === 'off' ? 'Camera off' : problem === 'offline' ? 'Offline' : problem === 'none' ? 'Choose a camera' : problem === 'preview' ? 'Live camera' : 'Not available';
}

function el(tag, css, text) {
  const e = document.createElement(tag);
  if (css) e.style.cssText = css;
  if (text != null) e.textContent = text;
  return e;
}

export function camera(ctx) {
  const o = ctx.opts || {};
  const look = LOOKS[o.look] || LOOKS.plain;
  const radius = o.radius != null ? Number(o.radius) || 0 : look.radius;
  const entity = ctx.slots && ctx.slots.entity;
  const root = ctx.root;
  const box = el('div', 'position:relative;width:100%;height:100%;overflow:hidden;border-radius:' + radius + 'px');
  root.appendChild(box);

  // the card is an outline, not a filled box: behind a mirror's glass any fill glows as a grey slab
  const card = el('div', 'position:absolute;inset:0;display:none;flex-direction:column;align-items:center;justify-content:center;gap:6px;' +
    'background:transparent;border:2px solid rgba(255,255,255,.18);border-radius:inherit;color:#c9cfd8;font-size:28px;text-align:center;padding:12px;box-sizing:border-box');
  const cardName = el('div', 'font-weight:500;color:#fff');
  const cardState = el('div', 'font-size:22px');
  card.append(cardName, cardState);
  box.appendChild(card);

  let name = o.label || '';
  const showCard = (problem) => {
    if (!problem || (o.when_off === 'hide' && problem !== 'none' && problem !== 'preview')) { card.style.display = 'none'; return; }
    cardName.textContent = name || 'Camera';
    cardState.textContent = cardText(problem);
    cardState.style.color = problem === 'offline' || problem === 'error' ? '#f09595' : '#9aa3b2';
    card.style.display = 'flex';
  };

  if (!entity) { showCard('none'); return; }
  const presenceId = ctx.presence && ctx.presence();
  let someone = false, presenceKnown = false, entityState = null;

  kioskCan(ctx, 'camera', true).then((native) => {
    if (!ctx.alive()) return;
    const page = typeof ctx.data.cameraLive === 'function' && typeof RTCPeerConnection === 'function';
    if (!native && !page) { showCard('preview'); return; }
    const inPage = () => pagePlayer(ctx, entity, box, o.fit || 'cover', look.name || !!o.label ? () => name : null, showCard);
    // the app says "web" for a camera with no HLS stream: from then on the page plays that camera itself (remembered for this page)
    const toPage = () => { webOnly.add(entity); player.stop(); player = page ? inPage() : { start() { showCard('error'); }, stop() {}, idle() {} }; check(); };
    let player = native && !webOnly.has(entity) ? nativePlayer(ctx, entity, () => ({ radius, fit: o.fit || 'cover', name: look.name || !!o.label ? name : '' }), showCard, toPage)
      : page ? inPage() : { start() { showCard('error'); }, stop() {}, idle() {} };
    const check = () => {
      if (!ctx.alive()) return;
      // while a corner camera is up, the pane's own cameras wait (the Android app plays one camera at a time)
      const shown = root.isConnected && !root.classList.contains('gp-hidden') && !(cornerUp && ctx.widgetId !== CORNER_ID);
      // a dark screen: nobody is looking, even while the sensor lags (`always` stays live: it is meant to be there at once)
      const dark = o.live !== 'always' && !!root.closest('.gp-resting');
      const live = !dark && wantLive(o, shown, presenceKnown, someone) && entityState !== 'unavailable';
      if (entityState === 'unavailable' && shown) { player.stop(); showCard('offline'); return; }
      if (live) player.start(); else { player.stop(); if (shown) player.idle(); }
    };
    ctx.refresh(async () => {
      const st = await ctx.data.state(entity);
      entityState = st ? st.state : null;
      if (!o.label) name = (st && st.attributes && st.attributes.friendly_name) || '';
      if (presenceId) {
        const p = await ctx.data.state(presenceId);
        presenceKnown = !!p && p.state !== 'unavailable' && p.state !== 'unknown';
        someone = !!p && p.state === 'on';
      }
      check();
    }, [entity, presenceId].filter(Boolean), 0);
    ctx.every(1000, check);                     // a "show when" rule turning the widget off stops the picture within a second
    ctx.onDestroy(() => player.stop());
  });
}

// ---------------------------------------------------------------- inside the Android app: the app draws it

function nativePlayer(ctx, entity, looks, showCard, onWeb) {
  const call = (path) => fetch(ctx.appUrl + path, { mode: 'cors' }).then((r) => r.json());
  let wanted = false, timer = null, problem = null;
  const send = () => {
    const b = screenBox(ctx.root.getBoundingClientRect(), window.devicePixelRatio);
    if (b.w < 2 || b.h < 2) return;
    const l = looks();
    const q = 'entity=' + encodeURIComponent(entity) + '&id=' + encodeURIComponent(ctx.widgetId || '') + '&x=' + b.x + '&y=' + b.y + '&w=' + b.w + '&h=' + b.h +
      '&radius=' + Math.round(l.radius * (window.devicePixelRatio || 1)) + '&fit=' + encodeURIComponent(l.fit) + (l.name ? '&label=' + encodeURIComponent(l.name) : '');
    call('/camera/start?' + q).catch(() => {});
  };
  // every 2 s: renew the start (the app stops a camera nobody renewed for 12 s, so a reloaded page never leaves one behind; the same
  // camera in the same box is only a renewal), then read how it is going
  const poll = () => {
    if (!wanted) return;
    send();
    call('/status').then((st) => {
      const c = st && st.camera;
      if (!wanted || !c) return;
      const s = String(c.state || '');
      if (s === 'web') { onWeb(); return; }
      problem = s === 'off' ? 'off' : s === 'offline' ? 'offline' : /^error/.test(s) ? 'error' : null;
      showCard(problem);
    }).catch(() => {});
  };
  return {
    start() { if (wanted) return; wanted = true; send(); timer = setInterval(poll, 2000); },
    stop() {
      if (!wanted) return;
      wanted = false; clearInterval(timer); timer = null;
      call('/camera/stop?entity=' + encodeURIComponent(entity)).catch(() => {});
    },
    idle() { showCard(null); },
  };
}

// ---------------------------------------------------------------- anywhere else: WebRTC in the page

function pagePlayer(ctx, entity, box, fit, nameOf, showCard) {
  const video = el('video', 'position:absolute;inset:0;width:100%;height:100%;object-fit:' + (fit === 'contain' ? 'contain' : 'cover') + ';background:transparent;display:none');
  video.muted = true; video.autoplay = true; video.playsInline = true;
  box.insertBefore(video, box.firstChild);
  const tag = nameOf ? el('div', 'position:absolute;left:14px;bottom:10px;font-size:24px;color:#fff;text-shadow:0 1px 3px #000;display:none') : null;
  const dot = nameOf ? el('div', 'position:absolute;right:14px;top:12px;font-size:20px;color:#fff;display:none;align-items:center;gap:6px;text-shadow:0 1px 3px #000') : null;
  if (dot) { const d = el('span', 'width:12px;height:12px;border-radius:50%;background:#e24b4a;display:inline-block'); dot.append(d, document.createTextNode('Live')); box.append(tag, dot); }

  let wanted = false, pc = null, sig = null, retry = null, fails = 0, firstFrame = null;
  const showPicture = (on) => {
    video.style.display = on ? 'block' : 'none';
    if (tag) { tag.style.display = on ? 'block' : 'none'; tag.textContent = nameOf(); }
    if (dot) dot.style.display = on ? 'flex' : 'none';
  };
  const teardown = () => {
    clearTimeout(firstFrame); firstFrame = null;
    if (sig) { sig.close(); sig = null; }
    if (pc) { try { pc.close(); } catch (e) { /* closed */ } pc = null; }
    video.srcObject = null;
    showPicture(false);
  };
  const fail = (problem) => {
    teardown();
    showCard(problem);
    if (!wanted) return;
    const wait = problem === 'off' ? 60000 : RETRY_MS[Math.min(fails++, RETRY_MS.length - 1)];
    retry = setTimeout(() => { retry = null; if (wanted) open(); }, wait);
  };
  const open = async () => {
    teardown();
    const mine = pc = new RTCPeerConnection({});
    mine.addTransceiver('video', { direction: 'recvonly' });
    mine.ontrack = (e) => { if (pc === mine && !video.srcObject) { video.srcObject = e.streams[0] || new MediaStream([e.track]); video.play().catch(() => {}); } };
    video.onplaying = () => { if (pc !== mine) return; clearTimeout(firstFrame); fails = 0; showCard(null); showPicture(true); };
    mine.onconnectionstatechange = () => { if (pc === mine && (mine.connectionState === 'failed' || mine.connectionState === 'disconnected')) fail('offline'); };
    mine.onicecandidate = (e) => { if (pc === mine && e.candidate && sig) sig.candidate({ candidate: e.candidate.candidate, sdp_m_line_index: e.candidate.sdpMLineIndex }); };
    let offer;
    try { offer = await mine.createOffer(); await mine.setLocalDescription(offer); } catch (e) { fail('error'); return; }
    if (pc !== mine) return;
    firstFrame = setTimeout(() => { if (pc === mine) fail('offline'); }, FIRST_FRAME_MS);
    sig = ctx.data.cameraLive(entity, offer.sdp, async (m) => {
      if (pc !== mine) return;
      if (m.type === 'answer') { try { await mine.setRemoteDescription({ type: 'answer', sdp: m.answer }); } catch (e) { fail('error'); } }
      else if (m.type === 'candidate' && m.candidate) {
        const c = m.candidate;
        try { await mine.addIceCandidate({ candidate: c.candidate, sdpMid: c.sdp_mid != null ? c.sdp_mid : undefined, sdpMLineIndex: c.sdp_m_line_index != null ? c.sdp_m_line_index : 0 }); } catch (e) { /* a candidate this browser cannot use */ }
      } else if (m.type === 'error') fail(problemOf(m));
    });
  };
  return {
    start() { if (wanted) return; wanted = true; fails = 0; open(); },
    stop() { wanted = false; clearTimeout(retry); retry = null; teardown(); },
    idle() { showCard(null); },
  };
}
