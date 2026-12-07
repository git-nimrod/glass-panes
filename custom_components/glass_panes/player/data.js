// Where the player gets Home Assistant data from. HAClient talks to a real Home Assistant (REST for reads, websocket for live changes).
// Its stand-in, MockClient (made-up data for previews), is in mock.js and has the same methods.
//
// Methods both have:  state(id), track(ids), onChange(fn), calendar(id, start, end), service(domain, name, data)
//
// HAClient signs in with the display's own access token (made in Home Assistant or by pairing).

import { blobPicture, slugDomain } from './util.js';

export class HAClient {
  constructor({ base = '', getToken, onAuthFail }) {
    this.base = base.replace(/\/$/, '');
    this.getToken = getToken;
    this.onAuthFail = onAuthFail || (() => {});
    this.cache = new Map();
    this.tracked = new Set();
    this.entSubs = new Set(); this.subbed = new Set();   // open subscribe_entities ids, and the entities they cover
    this.listeners = [];
    this.live = false;
    this.ws = null;
    this.tries = 0;
    this.pingTimer = null;
    this.pingId = 0;
    this.subs = new Map();        // websocket id -> fn(message) for a subscription of a widget (cameraLive's offer)
  }

  // A live camera over WebRTC (camera.js), asked the way Home Assistant's own camera card asks.
  // `on` gets { type: 'session' | 'answer' | 'candidate' | 'error', ... }. Returns { candidate(c), close() }; close ends the session.
  cameraLive(entity, offer, on) {
    const ws = this.ws;
    if (!ws || !this.live) { setTimeout(() => on({ type: 'error', code: 'not_connected', message: 'not connected to Home Assistant' }), 0); return { candidate() {}, close() {} }; }
    const id = this.nextId++;
    let session = null, closed = false;
    const early = [];
    const send = (c) => {
      try { ws.send(JSON.stringify({ id: this.nextId++, type: 'camera/webrtc/candidate', entity_id: entity, session_id: session, candidate: c })); } catch (e) { /* closed */ }
    };
    this.subs.set(id, (m) => {
      if (closed) return;
      if (m.type === 'result') { if (m.success === false) on({ type: 'error', code: (m.error && m.error.code) || 'failed', message: (m.error && m.error.message) || 'refused' }); return; }
      const ev = m.event || {};
      if (ev.type === 'session') { session = ev.session_id; early.splice(0).forEach(send); }
      on(ev);
    });
    try { ws.send(JSON.stringify({ id, type: 'camera/webrtc/offer', entity_id: entity, offer })); } catch (e) { /* closed: _down tells the widget */ }
    return {
      candidate: (c) => { if (closed) return; if (session) send(c); else early.push(c); },
      close: () => {
        if (closed) return;
        closed = true;
        this.subs.delete(id);
        try { if (this.ws === ws) ws.send(JSON.stringify({ id: this.nextId++, type: 'unsubscribe_events', subscription: id })); } catch (e) { /* closed */ }
      },
    };
  }

  _headers() {
    return { Authorization: 'Bearer ' + this.getToken(), 'Content-Type': 'application/json' };
  }

  // Once Home Assistant has refused the login (or there is none), stop asking: every refused request is logged as a failed login, and
  // with a ban threshold set Home Assistant would ban the mirror's address. The sign-in screen takes over until a new login is saved.
  _refused() {
    if (!this.rejected) { this.rejected = true; this.onAuthFail(); }
  }

  async _fetch(path, opts = {}) {
    if (this.rejected || !this.getToken()) throw new Error('401');
    const r = await fetch(this.base + path, { ...opts, headers: this._headers(), cache: 'no-store' });
    if (r.status === 401) { this._refused(); throw new Error('401'); }
    return r;
  }

  onChange(fn) { this.listeners.push(fn); }

  track(ids) {
    const before = this.tracked.size;
    ids.forEach((id) => id && this.tracked.add(id));
    if (this.tracked.size !== before) this._resubscribeSoon();
  }

  // only the shown entities (subscribe_entities), never the whole house; new ones get their own subscription (no resend of the rest)
  _resubscribeSoon() {
    if (!this.live || this.resubTimer) return;
    this.resubTimer = setTimeout(() => { this.resubTimer = null; this._subscribe(); }, 300);
  }

  _subscribe() {
    const ws = this.ws, ids = [...this.tracked].filter((id) => !this.subbed.has(id));
    if (!ws || !this.live || !ids.length) return;     // an empty list would mean "everything"
    const id = this.nextId++;
    this.entSubs.add(id);
    ids.forEach((e) => this.subbed.add(e));
    ws.send(JSON.stringify({ id, type: 'subscribe_entities', entity_ids: ids }));
  }

  // a: whole states, c: changes (+ set, - removed attributes), r: removed; s/a/c/lc/lu as in home-assistant-js-websocket
  _applyEntities(ev) {
    const changed = [];
    const iso = (t) => new Date(t * 1000).toISOString();
    for (const [id, c] of Object.entries(ev.a || {})) {
      const lc = c.lc ? iso(c.lc) : new Date().toISOString(), old = this.cache.get(id);
      this.cache.set(id, { entity_id: id, state: c.s, attributes: c.a || {}, context: typeof c.c === 'string' ? { id: c.c, parent_id: null, user_id: null } : (c.c || null),
        last_changed: lc, last_updated: c.lu ? iso(c.lu) : lc });
      if (!old || old.state !== c.s || old.last_changed !== lc || JSON.stringify(old.attributes) !== JSON.stringify(c.a || {})) changed.push(id);   // same again: no redraw
    }
    for (const [id, diff] of Object.entries(ev.c || {})) {
      const old = this.cache.get(id);
      if (!old) continue;
      const add = diff['+'] || {}, gone = diff['-'] || {};
      const next = { ...old, attributes: (add.a || gone.a) ? { ...old.attributes } : old.attributes };
      if (add.s !== undefined) next.state = add.s;
      if (add.c) next.context = typeof add.c === 'string' ? { ...(old.context || {}), id: add.c } : add.c;
      if (add.lc) next.last_updated = next.last_changed = iso(add.lc);
      else if (add.lu) next.last_updated = iso(add.lu);
      if (add.a) Object.assign(next.attributes, add.a);
      (gone.a || []).forEach((k) => { delete next.attributes[k]; });
      this.cache.set(id, next);
      changed.push(id);
    }
    (ev.r || []).forEach((id) => { this.cache.delete(id); changed.push(id); });
    changed.forEach((id) => { if (this.tracked.has(id)) this.listeners.forEach((fn) => fn(id, this.cache.get(id) || null)); });
  }

  async state(id) {
    if (!id) return null;
    this.tracked.add(id);
    if (this.live && this.cache.has(id)) return this.cache.get(id);
    try {
      const r = await this._fetch('/api/states/' + encodeURIComponent(id));
      if (r.status === 404) { this.cache.set(id, null); return null; }
      if (!r.ok) return null;
      const j = await r.json();
      this.cache.set(id, j);
      return j;
    } catch (e) {
      if (e.message === '401') throw e;
      return null;
    }
  }

  // The entity bindings (which entity feeds which widget). They live in the integration behind a login, so this uses the same
  // token as everything else. Returns null if the endpoint is not there (an older integration) or the request fails.
  // The address of an uploaded picture or video: a signed link that opens without a login, valid for days.
  // `fresh` skips the cache: a link stops working after a Home Assistant restart (its signing key changes) or after 7 days.
  async mediaUrl(id, fresh = false) {
    if (fresh || !(this._media && Date.now() - this._media.at < 1800000 && this._media.map.has(id))) {
      try {
        const r = await this._fetch('/api/glass_panes/media');
        if (r.ok) this._media = { at: Date.now(), map: new Map(((await r.json()).media || []).map((m) => [m.id, m.url])) };
      } catch (e) {
        if (e.message === '401') throw e;
      }
    }
    const url = this._media && this._media.map.get(id);
    return url ? this.base + url : null;
  }

  // The photos in a media folder, as addresses of copies the integration has already shrunk to w by h (a phone photo would be too big
  // for a small mirror). `fresh` is accepted for symmetry with mediaUrl; the integration signs new addresses on every call.
  // `name` (optional) asks for one photo only (a pane's single background photo).
  async slideshowItems(folder, w, h, name) {
    try {
      const r = await this._fetch('/api/glass_panes/slideshow?folder=' + encodeURIComponent(folder) + '&w=' + w + '&h=' + h + (name ? '&name=' + encodeURIComponent(name) : ''));
      if (r.ok) { const j = await r.json(); return { items: (j.items || []).map((u) => this.base + u), problem: j.problem || null }; }
    } catch (e) {
      if (e.message === '401') throw e;
    }
    return { items: [], problem: 'unavailable' };
  }

  // A news feed widget's stories. Home Assistant fetches the feed (the display never reaches the internet for it) and reads the address
  // from the saved pane, so `url` is not sent. Returns {title, items, hash, problem} or null.
  async feed(pane, widget) {
    try {
      const r = await this._fetch('/api/glass_panes/feed?pane=' + encodeURIComponent(pane) + '&widget=' + encodeURIComponent(widget));
      if (r.ok) return await r.json();
    } catch (e) {
      if (e.message === '401') throw e;
    }
    return null;
  }

  // The current picture of an image or camera entity, shrunk by the integration. Returns something an <img> can show, or null.
  async picture(entity, w, h) {
    this._pics = this._pics || new Map();
    const key = entity + '|' + w + 'x' + h;
    return blobPicture(async (fresh) => {
      const known = this._pics.get(key);
      if (!fresh && known && Date.now() - known.at < 45 * 60000) return known.url;     // the link itself lasts an hour (manager.py)
      const r = await this._fetch('/api/glass_panes/picture_url?entity=' + encodeURIComponent(entity) + '&w=' + w + '&h=' + h);
      if (!r.ok) return null;
      const url = this.base + (await r.json()).url;
      this._pics.set(key, { url, at: Date.now() });
      return url;
    });
  }

  async bindings() {
    try {
      const r = await this._fetch('/api/glass_panes/bindings');
      return r.ok ? await r.json() : null;
    } catch (e) {
      if (e.message === '401') throw e;
      return null;
    }
  }

  // A pane's layout from the integration: a pane saved from the builder wins over the shipped one of the same id.
  // Returns null if there is no such pane or the endpoint is missing, so the caller can fall back to the shipped files.
  async pane(id) {
    try {
      const r = await this._fetch('/api/glass_panes/panes/' + encodeURIComponent(id));
      return r.ok ? await r.json() : null;
    } catch (e) {
      if (e.message === '401') throw e;
      return null;
    }
  }

  // One display: its name, timezone, current pane and the select entity that switches it.
  async display(id) {
    try {
      const r = await this._fetch('/api/glass_panes/displays/' + encodeURIComponent(id));
      return r.ok ? await r.json() : null;
    } catch (e) {
      if (e.message === '401') throw e;
      return null;
    }
  }

  async calendar(id, start, end) {
    const q = '?start=' + encodeURIComponent(start.toISOString()) + '&end=' + encodeURIComponent(end.toISOString());
    const r = await this._fetch('/api/calendars/' + encodeURIComponent(id) + q);
    if (!r.ok) throw new Error('HTTP ' + r.status);
    const list = await r.json();
    return Array.isArray(list) ? list : [];
  }

  // Forecasts and to-dos over the websocket, like HA's own cards (a read-only login can); before it connects, the integration's
  // /forecast or /todo (a read-only login may not call a service: 401, a failed login to HA; issue #25)
  async service(domain, name, data) {
    const e = data.entity_id, w = (v) => v && { service_response: { [e]: v } };
    if (this.live && domain === 'weather') return w(await this._once({ type: 'weather/subscribe_forecast', entity_id: e, forecast_type: data.type }, (m) => m.event && { forecast: m.event.forecast || [] }));
    if (this.live && domain === 'todo') return w(await this._once({ type: 'todo/item/list', entity_id: e }, (m) => ({ items: ((m.result || {}).items || []).filter((i) => i.status === data.status) })));
    try {
      const r = await this._fetch('/api/glass_panes/' + (domain === 'todo' ? 'todo?status=' + data.status : 'forecast?type=' + data.type) + '&entity_id=' + encodeURIComponent(e));
      return r.ok ? await r.json() : null;
    } catch (err) {
      return null;
    }
  }

  // The first answer `get` finds; null if refused or after 15 s
  _once(msg, get) {
    const ws = this.ws, id = this.nextId++, sub = msg.type.includes('sub');
    return new Promise((done) => {
      const end = (v) => { clearTimeout(t); this.subs.delete(id); done(v); if (sub) try { ws.send(JSON.stringify({ id: this.nextId++, type: 'unsubscribe_events', subscription: id })); } catch (err) { /* closed */ } };
      const t = setTimeout(end, 15000, null);
      this.subs.set(id, (m) => { if (m.success === false || (m.event || {}).type === 'error') end(null); else if (!(sub && m.type === 'result')) end(get(m)); });
      try { ws.send(JSON.stringify({ id, ...msg })); } catch (err) { end(null); }
    });
  }

  connect() {
    if (this.ws || this.rejected || !this.getToken()) return;
    const origin = this.base || location.origin;
    const url = origin.replace(/^http/, 'ws') + '/api/websocket';
    let ws;
    try { ws = new WebSocket(url); } catch (e) { this._retry(); return; }
    this.ws = ws;
    // A connection can die without closing (the Home Assistant host freezes, a router reboots, Wi-Fi drops). Then nothing arrives and
    // entity widgets would freeze while the clock keeps ticking. So: login must finish within 15 s, every ping must be answered within
    // 10 s, and 75 s of silence counts as dead. Message ids always increase (Home Assistant ignores a reused id).
    this.lastMsg = Date.now();
    this.nextId = 2;
    this.pendingPing = null;
    const authTimer = setTimeout(() => { if (this.ws === ws && !this.live) this._down(); }, 15000);
    clearInterval(this.watchdog);
    this.watchdog = setInterval(() => {
      if (this.ws !== ws || !this.live) return;
      const late = this.pendingPing && Date.now() - this.pendingPing.at > 10000;
      if (late || Date.now() - this.lastMsg > 75000) this._down();
    }, 5000);
    ws.onmessage = (ev) => {
      let m;
      try { m = JSON.parse(ev.data); } catch (e) { return; }
      this.lastMsg = Date.now();
      if (m.type === 'pong' && this.pendingPing && m.id === this.pendingPing.id) { this.pendingPing = null; return; }
      if (m.type === 'result' && this.entSubs.has(m.id) && m.success === false) { this._down(); return; }   // a subscription was refused
      if (m.type === 'auth_required') ws.send(JSON.stringify({ type: 'auth', access_token: this.getToken() }));
      else if (m.type === 'auth_ok') {
        clearTimeout(authTimer);
        this.generation = (this.generation || 0) + 1;      // counts connections: a new one after a drop may mean Home Assistant restarted
        this.cache.clear();
        this.live = true;
        this.entSubs.clear(); this.subbed.clear();
        this._subscribe();
        this.tries = 0;
        clearInterval(this.pingTimer);
        this.pingTimer = setInterval(() => {
          const id = this.nextId++;
          this.pendingPing = { id, at: Date.now() };
          try { ws.send(JSON.stringify({ id, type: 'ping' })); } catch (e) { /* closed */ }
        }, 30000);
        this.listeners.forEach((fn) => fn(null, null));   // everything may have changed while we were away
      } else if (m.type === 'auth_invalid') {
        this.live = false;
        this._refused();
      } else if (m.type === 'event' && this.entSubs.has(m.id) && m.event) {
        this._applyEntities(m.event);
      } else if (this.subs.has(m.id) && (m.type === 'event' || m.type === 'result')) {
        this.subs.get(m.id)(m);
      }
    };
    ws.onclose = ws.onerror = () => this._down();
  }

  _down() {
    this.live = false;
    // a live camera's session died with the connection: tell it, so it can ask again once Home Assistant is back
    const subs = [...this.subs.values()];
    this.subs.clear();
    subs.forEach((fn) => { try { fn({ type: 'event', event: { type: 'error', code: 'disconnected', message: 'lost the connection to Home Assistant' } }); } catch (e) { /* the widget is gone */ } });
    this.entSubs.clear(); this.subbed.clear();
    clearTimeout(this.resubTimer); this.resubTimer = null;
    this.cache.clear();
    clearInterval(this.pingTimer);
    clearInterval(this.watchdog);
    this.pendingPing = null;
    if (this.ws) {
      try { this.ws.onclose = this.ws.onerror = null; this.ws.close(); } catch (e) { /* already closed */ }
      this.ws = null;
    }
    this._retry();
  }

  _retry() {
    if (this.rejected) return;                     // a refused login is not retried (see _refused)
    // 2 s, 4 s, 8 s ... up to 60 s, each with up to 20 % random jitter so many displays don't all reconnect in the same instant
    const base = Math.min(60000, 2000 * Math.pow(2, Math.min(this.tries, 5)));
    setTimeout(() => this.connect(), base * (0.8 + Math.random() * 0.4));
    this.tries++;
  }
}
