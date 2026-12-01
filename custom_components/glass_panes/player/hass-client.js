// A data client for pages that run inside the Home Assistant frontend, such as the sidebar builder.
//
// It has the same methods as the player's clients (state, track, onChange, calendar, service, connect) but gets everything through
// the frontend's own logged-in connection (the `hass` object it hands to panels), so it needs no access token. States arrive
// already live: call setHass() with each new `hass` object and widgets watching a changed entity refresh.

import { blobPicture } from './util.js';

export class HassClient {
  constructor() {
    this.hass = null;
    this.tracked = new Set();
    this.listeners = [];
    this.live = true;
    this.sameOriginFrontend = true;   // a Home Assistant dashboard widget can load as the person using the builder (dashboard.js)
  }

  /** Give it the latest `hass` object. Entities it is tracking that changed are announced to the listeners. */
  setHass(hass) {
    const old = this.hass;
    this.hass = hass;
    if (!old) return;
    for (const id of this.tracked) {
      if (old.states[id] !== hass.states[id]) this.listeners.forEach((fn) => fn(id, hass.states[id] || null));
    }
  }

  onChange(fn) { this.listeners.push(fn); }

  track(ids) { (ids || []).forEach((id) => id && this.tracked.add(id)); }

  connect() { /* the frontend already holds the connection */ }

  // A live camera picture over WebRTC (camera.js), on the frontend's own connection. Same shape as HAClient.cameraLive.
  cameraLive(entity, offer, on) {
    const conn = this.hass && this.hass.connection;
    let session = null, closed = false, unsub = null;
    const early = [];
    const send = (c) => this.hass.callWS({ type: 'camera/webrtc/candidate', entity_id: entity, session_id: session, candidate: c }).catch(() => {});
    if (!conn) { setTimeout(() => on({ type: 'error', code: 'not_connected', message: 'not connected to Home Assistant' }), 0); return { candidate() {}, close() {} }; }
    conn.subscribeMessage((ev) => {
      if (closed) return;
      if (ev.type === 'session') { session = ev.session_id; early.splice(0).forEach(send); }
      on(ev);
    }, { type: 'camera/webrtc/offer', entity_id: entity, offer })
      .then((u) => { if (closed) u(); else unsub = u; })
      .catch((e) => { if (!closed) on({ type: 'error', code: (e && e.code) || 'failed', message: (e && e.message) || 'refused' }); });
    return {
      candidate: (c) => { if (closed) return; if (session) send(c); else early.push(c); },
      close: () => { if (closed) return; closed = true; if (unsub) { try { unsub(); } catch (e) { /* gone */ } } },
    };
  }

  async state(id) {
    if (!id) return null;
    this.tracked.add(id);
    return (this.hass && this.hass.states[id]) || null;
  }

  // The address of an uploaded picture or video (a signed link, so the preview needs no extra login).
  async mediaUrl(id) {
    if (!(this._media && Date.now() - this._media.at < 1800000 && this._media.map.has(id))) {
      try {
        const reply = await this.hass.callWS({ type: 'glass_panes/media/list' });
        this._media = { at: Date.now(), map: new Map(reply.media.map((m) => [m.id, m.url])) };
      } catch (e) { /* no library yet */ }
    }
    const url = this._media && this._media.map.get(id);
    return url ? (this.hass.hassUrl ? this.hass.hassUrl(url) : url) : null;
  }

  /** A news feed widget's stories. The builder sends the address too, so a feed not saved yet can be previewed (administrators only). */
  async feed(pane, widget, url) {
    try {
      return await this.hass.callWS(url ? { type: 'glass_panes/feed/get', pane: pane || '', widget: widget || '', url } : { type: 'glass_panes/feed/get', pane, widget });
    } catch (e) {
      return { items: [], hash: '', problem: 'unavailable' };
    }
  }

  /** The photos in a media folder as addresses of copies shrunk to w by h. */
  async slideshowItems(folder, w, h, name) {
    try {
      const reply = await this.hass.callWS(name ? { type: 'glass_panes/slideshow/list', folder, w, h, name } : { type: 'glass_panes/slideshow/list', folder, w, h });
      const abs = (u) => (this.hass.hassUrl ? this.hass.hassUrl(u) : u);
      return { items: (reply.items || []).map(abs), problem: reply.problem || null };
    } catch (e) {
      return { items: [], problem: 'unavailable' };
    }
  }

  /** The current picture of an image or camera entity (shrunk), as something an <img> can show. */
  async picture(entity, w, h) {
    return blobPicture(async () => {
      const reply = await this.hass.callWS({ type: 'glass_panes/picture/url', entity, w, h });
      return this.hass.hassUrl ? this.hass.hassUrl(reply.url) : reply.url;
    });
  }

  /** Forget the list of uploaded files (after one is added or removed). */
  forgetMedia() { this._media = null; }

  async calendar(id, start, end) {
    const q = '?start=' + encodeURIComponent(start.toISOString()) + '&end=' + encodeURIComponent(end.toISOString());
    const list = await this.hass.callApi('GET', 'calendars/' + id + q);
    return Array.isArray(list) ? list : [];
  }

  // Services that return data (weather forecasts, to-do items). A refused or unsupported call just gives null.
  async service(domain, name, data) {
    try {
      const reply = await this.hass.callWS({ type: 'call_service', domain, service: name, service_data: data, return_response: true });
      return { service_response: reply.response };
    } catch (e) {
      return null;
    }
  }
}
