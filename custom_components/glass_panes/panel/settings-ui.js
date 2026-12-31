// The mirror's Settings page in the builder (the gear on a mirror's chip in the header), and Add mirror: one card per part of the
// mirror (what it shows, screen, presence, gestures, speaker, connection, diagnostics), the pairing form, and the mirror commands
// they use. Nothing here reaches the mirror except through Home Assistant.
//
// Kept in its own file so the big panel file stays about the canvas. These are the panel's own methods, moved here as they were:
// addSettingsPage() puts them back on the panel class, so `this` is the panel (its state, ws(), toast(), _render...) as before.

import { validZone } from '../player/widgets.js';
import * as ops from './ops.js';
import { h, icon } from './dom.js';

const PLAYER = '/glass_panes/player/index.html';
const LINUX_NEEDS = 'the Linux kiosk';   // the banner's word for a setting a Linux kiosk (Mirror 1.1) does not have yet
/** Put the Settings page's methods on the panel class. */
export function addSettingsPage(Panel) {
  for (const name of Object.getOwnPropertyNames(SettingsPage.prototype)) {
    if (name !== 'constructor') Object.defineProperty(Panel.prototype, name, Object.getOwnPropertyDescriptor(SettingsPage.prototype, name));
  }
}

/** Why a mirror couldn't use this Home Assistant address, or '' when it looks fine. */
function haAddressWarning(value) {
  const v = String(value || '').trim();
  const host = (v.split('://')[1] || '').split(/[:/]/)[0].toLowerCase();
  if (/^https:/i.test(v)) return 'Older mirror apps can’t use https. Type your local http address with Home Assistant’s IP, like http://192.168.x.x:8123.';
  if (host.endsWith('.local')) return 'The Android mirror can’t look up .local names, so it would stay on its loading screen. Use Home Assistant’s IP address instead, like http://192.168.x.x:8123.';
  return '';
}

class SettingsPage {
  /** True on a mirror that runs without Home Assistant: the mirror itself serves this builder (mirror-linux/hub), and what only
   *  Home Assistant can do (pairing, automations, the speaker and voice entities) is left out or worded for the mirror alone. */
  get _solo() { return !!(this._hass && this._hass.glassPanesHub); }

  /** The inside of Add mirror: the pairing form, or (the fallback for an app too old to show a code) a name and a sign-in link. */
  _addDisplayBody(mode) {
    const cancel = this.state.displays.length
      ? h('button', { class: 'btn', type: 'button', text: 'Cancel', onClick: () => { this.state.newDisplay = false; this.state.addForm = null; this._renderRail(true); } })
      : null;
    const switchTo = (kind, text) => h('button', { class: 'btn ghost sm', type: 'button', 'data-add': kind, style: 'margin-top:8px;padding-left:0;height:auto;white-space:normal;text-align:left',
      onClick: () => { this.state.newDisplay = kind; this._renderRail(true); } }, text);
    if (mode === 'link') {
      const name = h('input', { class: 'field', placeholder: 'Name, e.g. Hall mirror', maxlength: 80, required: true });
      const tz = h('input', { class: 'field', placeholder: 'Time zone (optional: empty follows Home Assistant' + (this._hass.config && this._hass.config.time_zone ? ', ' + this._hass.config.time_zone : '') + ')' });
      setTimeout(() => name.focus(), 0);
      return h('form', { 'data-add-form': 'link', onSubmit: (e) => { e.preventDefault(); this._addDisplay(name.value, tz.value, true); } },
        h('div', { class: 'hint', style: 'margin-bottom:8px', text: 'For a mirror app older than 0.12. You get a one-time link to send to the mirror with adb.' }),
        name, h('div', { style: 'height:8px' }), tz, h('div', { style: 'height:10px' }),
        h('div', { class: 'row' }, h('button', { class: 'btn primary', type: 'submit', text: 'Add and make the link' }), cancel),
        switchTo('code', '← Back to pairing with a code'));
    }
    // mode === 'code': make the display and pair it in one go. What was typed is kept in state.addForm, so a wrong code can be tried again.
    const f = this.state.addForm || (this.state.addForm = { code: '', mirror: '', name: this._freeDisplayName('Mirror'), base: (this._hass.config || {}).internal_url || location.origin });
    const keep = (k) => (ev) => { f[k] = ev.target.value; };
    const code = h('input', { class: 'field', 'data-field': 'add-code', type: 'text', inputmode: 'numeric', maxlength: 7, placeholder: '482 913', autocomplete: 'off', value: f.code, onInput: keep('code') });
    const mirror = h('input', { class: 'field', 'data-field': 'add-mirror', type: 'text', maxlength: 100, placeholder: 'As shown, e.g. mirror.local', autocomplete: 'off', spellcheck: 'false', value: f.mirror, onInput: keep('mirror') });
    const name = h('input', { class: 'field', 'data-field': 'add-name', type: 'text', maxlength: 80, value: f.name, disabled: !!f.created, onInput: keep('name') });
    const go = h('button', { class: 'btn primary', type: 'submit', 'data-field': 'add-pair-go', text: f.created ? 'Pair' : 'Add and pair' });
    setTimeout(() => { if (!f.code) code.focus(); }, 0);
    return h('form', { 'data-add-form': 'code', onSubmit: async (e) => { e.preventDefault(); go.disabled = true; await this._addAndPair(f); go.disabled = false; } },
      h('label', { class: 'lbl', text: 'The code on the mirror' }), code,
      h('label', { class: 'lbl', text: 'The address under the code' }), mirror,
      h('label', { class: 'lbl', text: 'Name' }), name,
      this._haAddressField(f.base, keep('base'), 'add-base'),
      h('div', { class: 'row', style: 'margin-top:10px' }, go, cancel),
      h('div', { class: 'hint', style: 'margin-top:6px', text: 'Home Assistant sends the mirror its login over your home network. You never see it.' }),
      f.created ? null : switchTo('link', 'No code on the mirror? (app older than 0.12)'));
  }

  /** "Home Assistant address, as the display reaches it": folded under Advanced unless it needs a look (an https or .local address, or none).
   *  An https or .local address that was only filled in for you is swapped for Home Assistant's own http address with its IP (network/url),
   *  because the Android mirror app (Android 6) can't look up .local names and older apps can't use https: the mirror would sit on its loading screen. */
  _haAddressField(value, onInput, field) {
    const warn = h('div', { class: 'warnbox poor', 'data-field': field + '-warn', hidden: true });
    const note = h('div', { class: 'hint', 'data-field': field + '-note', hidden: true, text: 'Filled in with Home Assistant’s IP address, which every mirror can reach.' });
    const check = (v) => { const why = haAddressWarning(v); warn.textContent = why; warn.hidden = !why; return !!why; };
    const input = h('input', { class: 'field', 'data-field': field, type: 'text', maxlength: 200, value: value || '', autocomplete: 'off', spellcheck: 'false',
      onInput: (ev) => { note.hidden = true; check(ev.target.value); onInput(ev); } });
    const fold = h('details', { class: 'fold', open: check(value) || !value },
      h('summary', { text: 'Advanced: Home Assistant’s address' }),
      h('label', { class: 'lbl', text: 'Home Assistant address, as the mirror reaches it' }), input, warn, note);
    if (haAddressWarning(value)) {
      Promise.resolve().then(() => this.ws({ type: 'network/url' })).then((urls) => {
        const ip = String((urls && urls.internal) || '').replace(/\/+$/, '');
        if (!ip || haAddressWarning(ip) || input.value !== (value || '')) return;   // nothing better, or already edited by hand
        input.value = ip; onInput({ target: input }); check(ip); note.hidden = false;
      }).catch(() => {});
    }
    return fold;
  }

  _freeDisplayName(base) {
    const taken = new Set(this.state.displays.map((d) => d.name.toLowerCase()));
    if (!taken.has(base.toLowerCase())) return base;
    for (let n = 2; ; n++) if (!taken.has((base + ' ' + n).toLowerCase())) return base + ' ' + n;
  }

  /** Add display > It shows a code: make the display (once, even if the code has to be tried again), then pair it. */
  async _addAndPair(f) {
    try {
      if (!f.created) {
        const r = await this.ws({ type: 'glass_panes/displays/save', display: { name: (f.name || '').trim() || this._freeDisplayName('Mirror') } });
        f.created = r.display.id;
        this.state.settingsDisplay = f.created;
      }
      await this.ws({ type: 'glass_panes/mirror/pair', display_id: f.created, endpoint: f.mirror.trim(), code: f.code.trim(), base_url: (f.base || '').trim() });
      const id = f.created;
      this.state.newDisplay = false;
      this.state.addForm = null;
      this.toast('Paired. Waiting for it to load its page…');
      await this._reload();
      this._watchPairing(id);
    } catch (e) {
      this.fail(e);
      if (f.created) { this.state.newDisplay = 'code'; await this._reload(); }     // the display exists now; the form stays to try again
    }
  }

  /** After pairing: ask the display (through Home Assistant) for up to a minute whether its page loaded, and say so on its card. */
  async _watchPairing(id) {
    const notes = this.state.pairNote || (this.state.pairNote = {});
    const say = (text) => { notes[id] = text; this._renderSettings(); };
    say('Waiting for it to load its page…');
    for (let i = 0; i < 12; i++) {
      await new Promise((r) => setTimeout(r, 5000));
      if (!this.state.displays.some((d) => d.id === id)) return;
      try {
        const r = await this.ws({ type: 'glass_panes/mirror/status', display_id: id });
        if (r && r.ok && r.page_ok) { say('It loaded its page and is showing its pane.'); setTimeout(() => { delete notes[id]; }, 60000); return; }
      } catch (e) { /* not answering yet: keep waiting */ }
    }
    say('It has its login but has not loaded its page yet. Check that it can reach Home Assistant’s address (Advanced), then press Pair again.');
  }

  // ---------------------------------------------------------------- Display settings (a display that has a mirror app behind it)
  // Home Assistant talks to the mirror for us (glass_panes/mirror/... commands, administrators only). This page never calls the mirror
  // itself and never sees its key: the key is typed once into the form and sent to Home Assistant, which only ever says "a key is saved".
  // Everything shown here was read from the mirror; nothing is estimated.

  _mirrorSt(id) {
    return (this.mirrorState[id] = this.mirrorState[id] || { status: null, error: '', busy: false, draft: null, connecting: false, result: null, measuring: false, requested: false });
  }

  _timeText(iso) { const t = new Date(iso); return isNaN(t) ? '' : t.toLocaleTimeString(); }

  /** Calls one mirror command. A mirror that cannot be reached comes back as ok:false with a reason, which is shown on the card. */
  async _mirrorCall(d, msg, { quiet = false } = {}) {
    const st = this._mirrorSt(d.id);
    st.busy = true;
    try {
      const r = await this.ws({ display_id: d.id, ...msg });
      if (r && r.ok === false) { st.error = r.error || 'The mirror did not accept that.'; if (!quiet) this.toast(st.error, true); } else st.error = '';
      return r;
    } catch (e) {
      st.error = (e && (e.message || e.error)) || String(e);
      this.toast(st.error, true);
      return null;
    } finally { st.busy = false; }
  }

  async _mirrorRefresh(d) {
    const st = this._mirrorSt(d.id);
    const r = await this._mirrorCall(d, { type: 'glass_panes/mirror/status' }, { quiet: true });
    if (r && r.ok) { st.status = r; st.draft = null; }
    this._renderRail(true);
  }

  async _mirrorAct(d, msg, doneText) {
    const r = await this._mirrorCall(d, msg);
    if (r && r.ok !== false && doneText) this.toast(doneText);
    await this._mirrorRefresh(d);
  }

  async _mirrorConnect(d, endpoint, key, clearKey) {
    const st = this._mirrorSt(d.id);
    const msg = { type: 'glass_panes/mirror/connect', display_id: d.id, endpoint: endpoint.trim() };
    if (key) msg.key = key;
    if (clearKey) msg.clear_key = true;
    try {
      await this.ws(msg);
      Object.assign(st, { connecting: false, requested: false, status: null, error: '', result: null, draft: null });
      this.toast(endpoint.trim() ? 'Mirror saved' : 'Mirror removed');
      await this._reload();
    } catch (e) { this.fail(e); }
  }

  _mirrorForm(d, st) {
    const known = st.status && st.status.endpoint ? st.status.endpoint : '';
    const endpoint = h('input', { class: 'field', placeholder: 'Mirror address, e.g. mirror.local:8099', value: known, autocomplete: 'off', 'data-mirror': 'endpoint' });
    const key = h('input', { class: 'field', type: 'password', placeholder: d.key_set ? 'A key is saved. Type a new one to replace it' : 'Key (only if you set one on the mirror)', autocomplete: 'off', 'data-mirror': 'key' });
    const clear = h('input', { type: 'checkbox' });
    return h('form', { class: 'mirrorform', onSubmit: (e) => { e.preventDefault(); this._mirrorConnect(d, endpoint.value, key.value, clear.checked); } },
      endpoint, h('div', { style: 'height:8px' }), key,
      d.key_set ? h('label', { class: 'hint', style: 'display:block;margin-top:6px' }, clear, ' Remove the saved key') : null,
      h('div', { class: 'hint', style: 'margin:6px 0 10px', text: 'The mirror app’s host and port (8099 if left out). The key is saved and never shown again.' }),
      h('div', { class: 'row' }, h('button', { class: 'btn primary', type: 'submit', text: 'Save' }),
        d.has_mirror ? h('button', { class: 'btn', type: 'button', text: 'Cancel', onClick: () => { st.connecting = false; this._renderRail(true); } }) : null,
        d.has_mirror ? h('button', { class: 'btn danger', type: 'button', text: 'Disconnect', onClick: () => { if (confirm('Forget the mirror address and key for "' + d.name + '"?')) this._mirrorConnect(d, '', '', true); } }) : null));
  }

  /** Inside Diagnostics: the raw presence numbers, memory and what presence costs, all read from the mirror. */
  _mirrorSection(d) {
    const st = this._mirrorSt(d.id);
    const box = h('div', { class: 'mirrorbox', 'data-display': d.id });
    if (!st.requested) { st.requested = true; this._mirrorRefresh(d); }
    const s = st.status;
    if (st.error) box.append(h('div', { class: 'warnbox poor', 'data-mirror': 'error', text: st.error }));
    if (!s) {
      box.append(h('div', { class: 'row', style: 'margin-top:6px' }, h('div', { class: 'hint grow', text: st.busy ? 'Asking the mirror…' : 'No reading yet.' }),
        h('button', { class: 'btn sm', disabled: st.busy, onClick: () => this._mirrorRefresh(d) }, 'Try again')));
      return box;
    }
    const settings = s.presence.settings;
    const on = settings.enabled;
    box.append(h('div', { class: 'row', style: 'flex-wrap:wrap;gap:6px;margin-top:10px' },
      s.presence.present != null ? h('span', { class: 'pill', text: s.presence.present ? 'Someone there' : 'Nobody there' }) : null,
      h('button', { class: 'btn sm ghost', onClick: () => this._mirrorRefresh(d) }, 'Read again')),
      h('div', { class: 'hint', text: (this._solo ? '' : 'Last report to Home Assistant: ' + (s.presence.last_report || 'none') + '. ') + 'Read at ' + this._timeText(s.measured_at) + '.' }));
    // the raw presence numbers (the named steps above set these too)
    const draft = st.draft = st.draft || { scans: settings.scans_per_min, hold: settings.hold_s, thr: settings.threshold, report: settings.report_interval_s, vscans: settings.video_scans_per_min, fps: settings.preview_fps };
    const field = (key, label, lo, hi, help) => {
      const input = h('input', { class: 'field', type: 'number', min: lo, max: hi, step: 1, value: draft[key] == null ? '' : draft[key], 'data-mirror': key, 'aria-label': label, onInput: () => { draft[key] = input.value === '' ? null : Number(input.value); } });
      return h('div', {}, h('label', { class: 'lbl', text: label + ' (' + lo + ' to ' + hi + ')' }), input, help ? h('div', { class: 'hint', text: help }) : null);
    };
    box.append(h('div', { class: 'name', style: 'margin-top:10px', text: 'Presence numbers' }),
      h('div', { class: 'mirrorsettings' },
        field('scans', 'Looks per minute', 1, 240, 'More looks notice you sooner but use more of the mirror.'),
        field('hold', 'Seconds to stay present', 5, 600),
        field('thr', 'Movement threshold', 2, 60, 'Lower notices smaller movement.'),
        field('report', 'Seconds between reports', 10, 3600),
        field('vscans', 'Looks per minute while a video plays', 1, 240),
        field('fps', 'Camera frame rate', 0, 30, '0 is the slowest the camera offers.')),
      h('div', { style: 'margin-top:8px' }, h('button', { class: 'btn sm', 'data-mirror': 'apply', disabled: st.busy,
        onClick: () => { const v = {}; for (const [k, x] of Object.entries(draft)) if (x != null) v[k] = x; this._mirrorAct(d, { type: 'glass_panes/mirror/tune', ...v }, 'Presence numbers saved'); } }, 'Save numbers')));
    // memory: only what the mirror measured
    const mem = s.memory;
    const mb = (v) => (v == null ? 'not reported' : v + ' MB');
    box.append(h('div', { class: 'name', style: 'margin-top:10px', text: 'Memory, measured at ' + this._timeText(s.measured_at) }),
      h('div', { class: 'memtable' },
        ...[['Total', mb(mem.total_mb)], ['Available to apps', mb(mem.available_mb)], ['Used by the mirror app', mb(mem.app_total_pss_mb)],
          ['Android calls it low below', mb(mem.threshold_mb)], ['Android says low on memory', mem.low_memory == null ? 'not reported' : (mem.low_memory ? 'yes' : 'no')]]
          .map(([k, v]) => h('div', { class: 'row' }, h('div', { class: 'grow', text: k }), h('div', { text: v })))),
      h('div', { class: 'warnbox' + (s.verdict.level === 'low' ? ' poor' : ''), 'data-mirror': 'verdict', text: s.verdict.text }));
    if (this._solo) return box;                  // measuring what presence costs is done by Home Assistant (it switches presence off and on)
    box.append(h('div', { class: 'name', style: 'margin-top:10px', text: 'What presence costs' }));
    if (st.result) {
      box.append(h('div', { class: 'warnbox', 'data-mirror': 'cost', text: st.result.difference.text }),
        h('div', { class: 'hint', text: 'Presence on, read at ' + this._timeText(st.result.before.measured_at) + '. Presence off, read at ' + this._timeText(st.result.after.measured_at) + '.' }));
    } else box.append(h('div', { class: 'hint', text: 'Not measured yet.' }));
    box.append(h('div', { style: 'margin-top:8px' }, h('button', { class: 'btn sm', 'data-mirror': 'measure', disabled: st.busy || st.measuring || !on, onClick: () => this._mirrorMeasureDialog(d) },
      st.measuring ? 'Measuring… (about half a minute)' : 'Measure what presence costs…'),
      on ? null : h('div', { class: 'hint', text: 'Turn on Notice people first.' })));
    return box;
  }

  /** Connection: pair again and the time zone; the rarer ways in (address and key, a sign-in link) and Remove wait in Fine-tune. */
  _connectionCard(d) {
    const st = this._mirrorSt(d.id);
    const card = h('div', { class: 'card', 'data-settings': 'connection' }, h('h3', { text: 'Connection' }));
    card.append(this._pairBox(d), this._displayZoneField(d));
    const keyForm = st.connecting ? this._mirrorForm(d, st)
      : h('div', { class: 'row', style: 'gap:8px;flex-wrap:wrap' },
        h('button', { class: 'btn sm', onClick: () => { st.connecting = true; this._renderSettings(); } }, d.has_mirror ? 'Change address and key…' : 'Connect by address and key…'),
        h('span', { class: 'hint', text: d.key_set ? 'A key is saved (never shown).' : 'No key saved.' }));
    const login = d.has_login
      ? h('div', { class: 'row', style: 'gap:6px;flex-wrap:wrap' }, h('span', { class: 'pill good' }, h('span', { class: 'dot' }), 'Sign-in link set up'),
        h('button', { class: 'btn sm', onClick: () => this._makeLogin(d, true) }, 'Replace…'),
        h('button', { class: 'btn sm danger', onClick: () => this._revokeLogin(d) }, 'Revoke'))
      : h('div', {}, h('button', { class: 'btn sm', onClick: () => this._makeLogin(d, false) }, 'Make a sign-in link…'),
        h('div', { class: 'hint', style: 'margin-top:6px', text: 'Only for a mirror app older than 0.12, which shows no code.' }));
    const fine = this._fold('connection',
      h('div', { class: 'name', style: 'margin-top:8px', text: 'Address and key' }), keyForm,
      h('div', { class: 'name', style: 'margin-top:12px', text: 'Sign-in link' }), login,
      h('div', { class: 'row', style: 'margin-top:12px;gap:8px;flex-wrap:wrap' },
        h('a', { class: 'btn sm ghost', href: PLAYER + '?display=' + encodeURIComponent(d.id), target: '_blank', rel: 'noopener', text: 'Open this mirror’s page in a tab' }),
        h('button', { class: 'btn sm', 'data-settings': 'rename', onClick: () => this._renameDisplay(d) }, 'Rename…'),
        h('button', { class: 'btn sm danger', onClick: () => this._removeDisplay(d) }, icon('trash'), 'Remove this mirror')));
    if (st.connecting || !d.has_mirror) fine.open = true;
    card.append(fine);
    return card;
  }

  /**
   * "This mirror", on a mirror that runs without Home Assistant: its name and time zone, and the phones and computers signed in to
   * it. It stands where Connection and Speaker and voice are with Home Assistant: there is nothing to pair, no address and no key.
   */
  /** Without Home Assistant: the weather's place and the calendars, which the mirror reads by itself (hub_sources.py). */
  /** Redraw the Settings page after something the person did (a button, or Enter in a field). The plain _renderSettings leaves the page
   *  alone while a field has the focus, so that nothing is rebuilt under someone's typing; here the typing is over. */
  _redrawSettings() {
    const focused = this.shadowRoot.activeElement;
    if (focused && focused.blur) focused.blur();
    this._renderSettings();
  }

  _sourcesCard(d) {
    const st = this._mirrorSt(d.id);
    const src = st.src || (st.src = { data: null, error: '', loading: false, query: '', places: null, finding: false, findError: '', changing: false, name: '', url: '', busy: false, waits: 0 });
    const card = h('div', { class: 'card', 'data-settings': 'sources' }, h('h3', { text: 'Weather and calendars' }));
    const why = (e) => (e && (e.message || e.error)) || String(e);
    const add = (...nodes) => card.append(...nodes.filter(Boolean));          // append() would write the word "null" for a part left out
    const took = (r) => {
      src.data = r; src.error = '';
      // a place or calendar just added is read in the background: look again a few times until it shows
      const waiting = (r.weather && !r.weather.read && !r.weather.problem) || (r.calendars || []).some((c) => !c.read && !c.problem) || (r.news || []).some((n) => !n.read && !n.problem);
      if (waiting && src.waits < 6) { src.waits += 1; clearTimeout(src.timer); src.timer = setTimeout(load, 2000); } else if (!waiting) src.waits = 0;
    };
    const load = () => { src.loading = true; return this.ws({ type: 'glass_panes/sources/get' }).then(took, (e) => { src.error = why(e); }).finally(() => { src.loading = false; this._renderSettings(); }); };
    const send = async (msg, done) => {
      src.busy = true; this._redrawSettings();
      try { src.waits = 0; took(await this.ws(msg)); if (done) done(); } catch (e) { this.fail(e); }
      src.busy = false; this._redrawSettings();
    };
    if (!src.data) {
      if (src.error) add(h('div', { class: 'warnbox poor', 'data-sources': 'error', text: 'Could not read this from the mirror: ' + src.error }),
        h('div', { style: 'margin-top:8px' }, h('button', { class: 'btn sm', onClick: () => { src.error = ''; load(); } }, 'Try again')));
      else { add(h('div', { class: 'hint', text: 'Reading…' })); if (!src.loading) load(); }
      return card;
    }
    const w = src.data.weather;

    // ---- weather
    add(h('div', { class: 'name', text: 'Weather' }));
    if (w && !src.changing) {
      const units = h('select', { class: 'field', style: 'width:auto', 'data-sources': 'units', 'aria-label': 'Units', disabled: src.busy,
        onChange: () => send({ type: 'glass_panes/sources/weather', place: { name: w.name, latitude: w.latitude, longitude: w.longitude, units: units.value } }) },
        h('option', { value: 'metric', text: '°C, km/h' }), h('option', { value: 'imperial', text: '°F, mph' }));
      units.value = w.units;
      const state = w.problem ? null : !w.read ? 'Being read…' : w.minutes_ago < 1 ? 'Read just now.' : 'Read ' + w.minutes_ago + ' min ago.';
      add(this._row(w.name, units, state),
        w.problem ? h('div', { class: 'warnbox poor', 'data-sources': 'weather-problem', text: w.problem }) : null,
        h('div', { class: 'row', style: 'margin-top:8px;gap:8px;flex-wrap:wrap' },
          h('button', { class: 'btn sm', 'data-sources': 'change-place', disabled: src.busy, onClick: () => { src.changing = true; src.places = null; src.query = ''; this._redrawSettings(); } }, 'Change place…'),
          h('button', { class: 'btn sm danger', 'data-sources': 'remove-place', disabled: src.busy, onClick: () => { if (confirm('Stop showing weather? Weather widgets go empty until you pick a place again.')) send({ type: 'glass_panes/sources/weather', place: null }); } }, 'Remove')),
        h('div', { class: 'hint', style: 'margin-top:8px', text: 'In a pane, pick “' + w.name + '” as the weather widget’s entity.' }));
    } else {
      const query = h('input', { class: 'field grow', 'data-sources': 'place', type: 'search', maxlength: 80, placeholder: 'Town or city', 'aria-label': 'Town or city', autocomplete: 'off', value: src.query, onInput: () => { src.query = query.value; } });
      const find = async (e) => {
        e.preventDefault();
        if (src.query.trim().length < 2) { src.findError = 'Type at least two letters.'; src.places = null; this._redrawSettings(); return; }
        src.finding = true; src.findError = ''; this._redrawSettings();
        try { src.places = (await this.ws({ type: 'glass_panes/sources/places', name: src.query.trim() })).places || []; } catch (err) { src.places = null; src.findError = why(err); }
        src.finding = false; this._redrawSettings();
      };
      add(w ? null : h('div', { class: 'hint', style: 'margin-bottom:8px', text: 'No place chosen yet, so weather widgets are empty.' }),
        h('form', { class: 'row', style: 'gap:8px', 'data-sources': 'find', onSubmit: find }, query,
          h('button', { class: 'btn primary', type: 'submit', disabled: src.finding, text: src.finding ? 'Looking…' : 'Find' }),
          w ? h('button', { class: 'btn', type: 'button', text: 'Cancel', onClick: () => { src.changing = false; src.places = null; src.findError = ''; this._redrawSettings(); } }) : null));
      if (src.findError) add(h('div', { class: 'warnbox poor', 'data-sources': 'find-error', style: 'margin-top:8px', text: src.findError }));
      else if (src.places && !src.places.length) add(h('div', { class: 'hint', 'data-sources': 'no-places', style: 'margin-top:8px', text: 'Nothing found by that name. Try the nearest larger town.' }));
      else if (src.places) add(h('div', { 'data-sources': 'places', style: 'margin-top:8px;display:grid;gap:6px' }, ...src.places.map((pl) =>
        h('button', { class: 'btn', type: 'button', disabled: src.busy, style: 'justify-content:flex-start;height:auto;min-height:44px;white-space:normal;text-align:left',
          onClick: () => send({ type: 'glass_panes/sources/weather', place: { name: pl.name, latitude: pl.latitude, longitude: pl.longitude, units: (w && w.units) || (/^en-US/i.test(navigator.language || '') ? 'imperial' : 'metric') } },
            () => { src.changing = false; src.places = null; this.toast('Weather is for ' + pl.name); }) },
          h('span', {}, h('b', { text: pl.name }), pl.where ? ' · ' + pl.where : '')))));
    }
    add(h('div', { class: 'hint', style: 'margin-top:8px' },
      h('a', { href: 'https://open-meteo.com/', target: '_blank', rel: 'noopener', text: src.data.attribution || 'Weather data by Open-Meteo.com' }),
      '. The mirror asks for the forecast near the place, every 15 minutes.'));

    // ---- calendars
    const cals = src.data.calendars || [];
    add(h('div', { class: 'name', style: 'margin-top:16px', text: 'Calendars' }));
    if (!cals.length) add(h('div', { class: 'hint', 'data-sources': 'no-calendars', text: 'None yet, so calendar widgets are empty.' }));
    cals.forEach((c) => add(this._row(c.name,
      h('button', { class: 'btn sm danger', 'data-calendar': c.id, disabled: src.busy, 'aria-label': 'Remove ' + c.name, onClick: () => {
        if (confirm('Remove the calendar "' + c.name + '"? Widgets that show it go empty.')) send({ type: 'glass_panes/sources/calendar_remove', calendar_id: c.id }, () => this.toast('Removed'));
      } }, 'Remove'),
      c.problem ? null : (c.site ? 'From ' + c.site + '. ' : '') + (c.read ? (c.events === 1 ? '1 event.' : c.events + ' events.') : 'Being read…')),
      c.problem ? h('div', { class: 'warnbox poor', 'data-calendar-problem': c.id, text: c.problem }) : null));
    if (cals.length >= (src.data.max_calendars || 10)) add(h('div', { class: 'hint', style: 'margin-top:8px', text: 'That is the most calendars one mirror reads. Remove one to add another.' }));
    else {
      const name = h('input', { class: 'field', 'data-sources': 'calendar-name', maxlength: 60, placeholder: 'Family', autocomplete: 'off', value: src.name, required: true, onInput: () => { src.name = name.value; } });
      const url = h('input', { class: 'field', 'data-sources': 'calendar-url', type: 'url', maxlength: 2000, placeholder: 'https://… or webcal://…', autocomplete: 'off', spellcheck: 'false', value: src.url, required: true, onInput: () => { src.url = url.value; } });
      add(h('form', { 'data-sources': 'add-calendar', style: 'margin-top:8px', onSubmit: (e) => { e.preventDefault(); send({ type: 'glass_panes/sources/calendar_add', name: src.name.trim(), url: src.url.trim() }, () => { src.name = ''; src.url = ''; this.toast('Calendar added'); }); } },
        h('label', { class: 'lbl', text: 'Name' }), name,
        h('label', { class: 'lbl', text: 'Calendar link (iCal / .ics)' }), url,
        h('div', { style: 'margin-top:10px' }, h('button', { class: 'btn primary', type: 'submit', disabled: src.busy, text: 'Add calendar' })),
        h('div', { class: 'hint', style: 'margin-top:8px', text: 'Google Calendar: Settings, your calendar, “Secret address in iCal format”. iCloud: share the calendar as a public calendar and copy its link. The mirror keeps the link to itself and never shows it again, and reads the calendar every 15 minutes.' })));
    }

    // ---- news feeds (for the News headlines widget)
    const feeds = src.data.news || [];
    add(h('div', { class: 'name', style: 'margin-top:16px', text: 'News feeds' }));
    if (!feeds.length) add(h('div', { class: 'hint', 'data-sources': 'no-news', text: 'None yet. The News headlines widget picks its stories from these.' }));
    feeds.forEach((n) => add(this._row(n.name,
      h('button', { class: 'btn sm danger', 'data-news': n.id, disabled: src.busy, 'aria-label': 'Remove ' + n.name, onClick: () => {
        if (confirm('Remove the news feed "' + n.name + '"?')) send({ type: 'glass_panes/sources/news_remove', news_id: n.id }, () => this.toast('Removed'));
      } }, 'Remove'),
      n.problem ? null : (n.site ? 'From ' + n.site + '. ' : '') + (n.read ? (n.stories === 1 ? '1 story.' : n.stories + ' stories.') : 'Being read…')),
      n.problem ? h('div', { class: 'warnbox poor', 'data-news-problem': n.id, text: n.problem.charAt(0).toUpperCase() + n.problem.slice(1) + '.' }) : null));
    if (feeds.length >= (src.data.max_news || 8)) add(h('div', { class: 'hint', style: 'margin-top:8px', text: 'That is the most news feeds one mirror reads. Remove one to add another.' }));
    else {
      const name = h('input', { class: 'field', 'data-sources': 'news-name', maxlength: 60, placeholder: 'Local news', autocomplete: 'off', value: src.newsName || '', required: true, onInput: () => { src.newsName = name.value; } });
      const url = h('input', { class: 'field', 'data-sources': 'news-url', type: 'url', maxlength: 2000, placeholder: 'https://… (an RSS or Atom feed)', autocomplete: 'off', spellcheck: 'false', value: src.newsUrl || '', required: true, onInput: () => { src.newsUrl = url.value; } });
      add(h('form', { 'data-sources': 'add-news', style: 'margin-top:8px', onSubmit: (e) => { e.preventDefault(); send({ type: 'glass_panes/sources/news_add', name: (src.newsName || '').trim(), url: (src.newsUrl || '').trim() }, () => { src.newsName = ''; src.newsUrl = ''; this.toast('News feed added'); }); } },
        h('label', { class: 'lbl', text: 'Name' }), name,
        h('label', { class: 'lbl', text: 'Feed address' }), url,
        h('div', { style: 'margin-top:10px' }, h('button', { class: 'btn primary', type: 'submit', disabled: src.busy, text: 'Add news feed' }))));
    }
    return card;
  }

  /** Sports teams a mirror without Home Assistant follows: each becomes a sensor the Sports widget reads. */
  _sportsCard(d) {
    const st = this._mirrorSt(d.id);
    const P = st.sports || (st.sports = { data: null, error: '', loading: false, busy: false, league: '', teams: null, teamsError: '', team: '' });
    const card = h('div', { class: 'card', 'data-settings': 'sports' }, h('h3', { text: 'Sports teams' }));
    const add = (...nodes) => card.append(...nodes.filter(Boolean));
    const why = (e) => (e && (e.message || e.error)) || String(e);
    const load = () => { P.loading = true; return this.ws({ type: 'glass_panes/sports/get' }).then((r) => { P.data = r; P.error = ''; }, (e) => { P.error = why(e); }).finally(() => { P.loading = false; this._renderSettings(); }); };
    const send = async (msg, done) => {
      P.busy = true; this._redrawSettings();
      try { P.data = await this.ws(msg); if (done) done(); } catch (e) { this.fail(e); }
      P.busy = false; this._redrawSettings();
    };
    if (!P.data) {
      if (P.error) add(h('div', { class: 'warnbox poor', 'data-sports': 'error', text: 'Could not read the teams from the mirror: ' + P.error }),
        h('div', { style: 'margin-top:8px' }, h('button', { class: 'btn sm', onClick: () => { P.error = ''; load(); } }, 'Try again')));
      else { add(h('div', { class: 'hint', text: 'Reading…' })); if (!P.loading) load(); }
      return card;
    }
    const teams = P.data.teams || [];
    if (!teams.length) add(h('div', { class: 'hint', 'data-sports': 'none', text: 'No teams yet. Follow one, then pick it as a Sports widget’s team in a pane.' }));
    teams.forEach((t) => add(h('div', { class: 'row', 'data-team': t.id, style: 'gap:8px;margin-top:8px' },
      h('div', { class: 'grow' }, h('div', { class: 'name', text: t.name }), h('div', { class: 'hint', text: t.league })),
      h('button', { class: 'btn sm danger', disabled: P.busy, 'aria-label': 'Stop following ' + t.name, onClick: () => {
        if (confirm('Stop following ' + t.name + '?')) send({ type: 'glass_panes/sports/remove', id: t.id }, () => this.toast('Removed'));
      } }, 'Remove')),
      t.problem ? h('div', { class: 'warnbox poor', 'data-team-problem': t.id, text: t.problem }) : null));
    if (teams.length >= (P.data.max_teams || 8)) add(h('div', { class: 'hint', style: 'margin-top:12px', text: 'That is the most teams one mirror follows. Remove one to add another.' }));
    else {
      const pickLeague = async (league) => {
        P.league = league; P.teams = null; P.teamsError = ''; P.team = '';
        if (!league) { this._redrawSettings(); return; }
        P.finding = true; this._redrawSettings();
        try { const r = await this.ws({ type: 'glass_panes/sports/teams', league }); if (P.league === league) P.teams = r.teams || []; } catch (e) { if (P.league === league) P.teamsError = why(e); }
        P.finding = false; this._redrawSettings();
      };
      const league = h('select', { class: 'field', 'data-sports': 'league', 'aria-label': 'League', disabled: P.busy || P.finding, onChange: () => pickLeague(league.value) },
        h('option', { value: '', selected: !P.league, text: 'Pick a league…' }),
        (P.data.leagues || []).map((l) => h('option', { value: l.id, selected: P.league === l.id, text: l.name })));
      add(h('div', { style: 'margin-top:14px' }, league));
      if (P.finding) add(h('div', { class: 'hint', 'data-sports': 'finding', style: 'margin-top:8px', text: 'Reading the teams…' }));
      if (P.teamsError) add(h('div', { class: 'warnbox poor', 'data-sports': 'teams-error', style: 'margin-top:8px', text: P.teamsError }),
        h('div', { style: 'margin-top:8px' }, h('button', { class: 'btn sm', onClick: () => pickLeague(P.league) }, 'Try again')));
      if (P.teams) {
        const followed = new Set(teams.map((t) => t.name));
        const team = h('select', { class: 'field', 'data-sports': 'team', 'aria-label': 'Team', disabled: P.busy, onChange: () => { P.team = team.value; this._redrawSettings(); } },
          h('option', { value: '', selected: !P.team, text: 'Pick a team…' }),
          P.teams.map((t) => h('option', { value: t.team_id, selected: P.team === t.team_id, disabled: followed.has(t.name), text: t.name })));
        add(h('div', { style: 'margin-top:8px' }, team),
          h('div', { style: 'margin-top:10px' }, h('button', { class: 'btn primary', 'data-sports': 'follow', disabled: P.busy || !P.team, text: 'Follow team',
            onClick: () => send({ type: 'glass_panes/sports/add', league: P.league, team_id: P.team }, () => { P.team = ''; this.toast('Team added'); }) })));
      }
    }
    add(h('div', { class: 'hint', 'data-sports': 'source', style: 'margin-top:12px', text: 'Scores come from ESPN’s public scoreboard. It is not an official service, so it can stop working without notice.' }));
    return card;
  }

  /** Without Home Assistant: the to-do lists the mirror keeps itself (hub_lists.py). Each is a to-do entity a To-do widget can show. */
  _listsCard(d) {
    const st = this._mirrorSt(d.id);
    const L = st.lists || (st.lists = { data: null, error: '', loading: false, busy: false, name: '', drafts: {} });
    const card = h('div', { class: 'card', 'data-settings': 'lists' }, h('h3', { text: 'To-do lists' }));
    const add = (...nodes) => card.append(...nodes.filter(Boolean));
    const why = (e) => (e && (e.message || e.error)) || String(e);
    const load = () => { L.loading = true; return this.ws({ type: 'glass_panes/lists/get' }).then((r) => { L.data = r; L.error = ''; }, (e) => { L.error = why(e); }).finally(() => { L.loading = false; this._renderSettings(); }); };
    const send = async (msg, done) => {
      L.busy = true;
      try { L.data = await this.ws(msg); if (done) done(); } catch (e) { this.fail(e); }
      L.busy = false; this._redrawSettings();
    };
    if (!L.data) {
      if (L.error) add(h('div', { class: 'warnbox poor', 'data-lists': 'error', text: 'Could not read the lists from the mirror: ' + L.error }),
        h('div', { style: 'margin-top:8px' }, h('button', { class: 'btn sm', onClick: () => { L.error = ''; load(); } }, 'Try again')));
      else { add(h('div', { class: 'hint', text: 'Reading…' })); if (!L.loading) load(); }
      return card;
    }
    const lists = L.data.lists || [];
    if (!lists.length) add(h('div', { class: 'hint', 'data-lists': 'none', text: 'No lists yet. Make one, then pick it as a To-do widget’s list in a pane.' }));
    lists.forEach((x) => {
      const done = x.items.filter((i) => i.status === 'completed').length;
      const box = h('div', { 'data-list': x.id, style: 'margin-top:12px' },
        h('div', { class: 'row', style: 'gap:8px' }, h('div', { class: 'name grow', text: x.name }),
          done ? h('button', { class: 'btn sm', 'data-lists': 'clear', disabled: L.busy, onClick: () => send({ type: 'glass_panes/lists/clear_done', list_id: x.id }) }, 'Clear ' + done + ' done') : null,
          h('button', { class: 'btn sm danger', 'data-lists': 'remove-list', disabled: L.busy, 'aria-label': 'Remove the list ' + x.name, onClick: () => { if (confirm('Remove the list "' + x.name + '" and everything on it?')) send({ type: 'glass_panes/lists/remove', list_id: x.id }, () => this.toast('Removed')); } }, 'Remove')));
      if (!x.items.length) box.append(h('div', { class: 'hint', text: 'Nothing on it.' }));
      x.items.forEach((i) => {
        const tick = h('input', { type: 'checkbox', checked: i.status === 'completed', disabled: L.busy, style: 'width:22px;height:22px;flex:none', 'aria-label': 'Done: ' + i.summary,
          onChange: () => send({ type: 'glass_panes/lists/item_set', list_id: x.id, uid: i.uid, done: tick.checked }) });
        box.append(h('label', { class: 'row', 'data-item': i.uid, style: 'gap:10px;min-height:44px;align-items:center;cursor:pointer' }, tick,
          h('span', { class: 'grow', style: 'overflow-wrap:anywhere' + (i.status === 'completed' ? ';text-decoration:line-through;opacity:.6' : ''), text: i.summary }),
          h('button', { class: 'btn sm ghost', type: 'button', disabled: L.busy, 'aria-label': 'Remove ' + i.summary, onClick: (e) => { e.preventDefault(); send({ type: 'glass_panes/lists/item_remove', list_id: x.id, uid: i.uid }); } }, icon('x'))));
      });
      const input = h('input', { class: 'field grow', 'data-lists': 'new-item', maxlength: 200, placeholder: 'Add to ' + x.name, 'aria-label': 'Add to ' + x.name, autocomplete: 'off', value: L.drafts[x.id] || '', onInput: () => { L.drafts[x.id] = input.value; } });
      box.append(h('form', { class: 'row', style: 'gap:8px;margin-top:6px', onSubmit: (e) => { e.preventDefault(); const text = (L.drafts[x.id] || '').trim(); if (!text) return; L.focus = x.id; send({ type: 'glass_panes/lists/item_add', list_id: x.id, summary: text }, () => { L.drafts[x.id] = ''; }); } },
        input, h('button', { class: 'btn', type: 'submit', disabled: L.busy, text: 'Add' })));
      if (L.focus === x.id) { L.focus = null; setTimeout(() => input.focus()); }           // keep typing: one item after another
      add(box);
    });
    if (lists.length >= (L.data.max_lists || 8)) add(h('div', { class: 'hint', style: 'margin-top:12px', text: 'That is the most lists one mirror keeps.' }));
    else {
      const name = h('input', { class: 'field grow', 'data-lists': 'new-list', maxlength: 60, placeholder: 'New list, e.g. Shopping', 'aria-label': 'New list name', autocomplete: 'off', value: L.name, onInput: () => { L.name = name.value; } });
      add(h('form', { class: 'row', style: 'gap:8px;margin-top:14px', 'data-lists': 'add-list', onSubmit: (e) => { e.preventDefault(); if (!L.name.trim()) return; send({ type: 'glass_panes/lists/add', name: L.name.trim() }, () => { L.name = ''; this.toast('List added'); }); } },
        name, h('button', { class: 'btn primary', type: 'submit', disabled: L.busy, text: 'Add list' })));
    }
    return card;
  }

  _soloCard(d) {
    const st = this._mirrorSt(d.id);
    const card = h('div', { class: 'card', 'data-settings': 'this-mirror' }, h('h3', { text: 'This mirror' }));
    card.append(this._displayZoneField(d));
    card.append(h('div', { class: 'row', style: 'margin-top:12px;gap:8px;flex-wrap:wrap' },
      h('button', { class: 'btn sm', 'data-settings': 'rename', onClick: () => this._renameDisplay(d) }, 'Rename…'),
      h('a', { class: 'btn sm ghost', href: PLAYER + '?display=' + encodeURIComponent(d.id), target: '_blank', rel: 'noopener', text: 'Open this mirror’s page in a tab' })));
    const box = h('div', { 'data-settings': 'signed-in', style: 'margin-top:14px' }, h('div', { class: 'name', text: 'Signed in' }));
    const load = () => this.ws({ type: 'glass_panes/logins/list' }).then((r) => { st.logins = r.logins || []; st.loginsError = ''; },
      (e) => { st.logins = []; st.loginsError = (e && (e.message || e.error)) || String(e); }).finally(() => this._renderSettings());
    if (!st.logins) {
      box.append(h('div', { class: 'hint', text: 'Reading…' }));
      if (!st.loginsLoading) { st.loginsLoading = true; load().finally(() => { st.loginsLoading = false; }); }
    } else if (st.loginsError) {
      box.append(h('div', { class: 'hint', 'data-settings': 'signed-in-error', text: 'Could not read who is signed in: ' + st.loginsError }));
    } else if (!st.logins.length) {
      box.append(h('div', { class: 'hint', text: 'Nobody yet.' }));
    } else {
      const when = (iso) => { const t = new Date(iso); return isNaN(t) || t.getFullYear() < 2000 ? '' : t.toLocaleDateString(); };
      st.logins.forEach((l) => box.append(this._row(l.name || 'A phone or computer',
        h('button', { class: 'btn sm danger', 'data-login': l.id, 'aria-label': 'Sign out ' + (l.name || 'this phone or computer'), onClick: async () => {
          if (!confirm('Sign out ' + (l.name || 'this phone or computer') + '? If it is the one you are using, you will need a new code from the mirror.')) return;
          try { st.logins = (await this.ws({ type: 'glass_panes/logins/remove', login_id: l.id })).logins || []; this.toast('Signed out'); } catch (e) { this.fail(e); }
          this._renderSettings();
        } }, 'Sign out'),
        [when(l.made) ? 'Since ' + when(l.made) : '', when(l.used) ? 'last used ' + when(l.used) : ''].filter(Boolean).join(', ') || null)));
    }
    box.append(h('div', { class: 'hint', style: 'margin-top:8px', text: 'To sign in another phone or computer, open this page on it and choose “Show a code on the mirror”. Up to 12 can be signed in.' }));
    card.append(box);
    return card;
  }

  // ---------------------------------------------------------------- the mirror page (the gear on a mirror's chip in the header)
  // A page of its own, one card per part of the mirror: the speaker, then everything Display settings used to show inside the
  // Displays tab (presence, brightness, memory, the address), then what is planned but not built yet. It uses the same mirror
  // commands as before; nothing here reaches the mirror except through Home Assistant.

  _openSettings(displayId) {
    this.state.view = 'settings';
    if (displayId) this.state.settingsDisplay = displayId;
    if (!this.state.displays.length) this.state.newDisplay = this.state.newDisplay || 'code';
    Object.values(this.mirrorState || {}).forEach((m) => { m.logins = null; m.lists = null; m.sports = null; if (m.src) { clearTimeout(m.src.timer); m.src = null; } });     // who is signed in is read again each time the page opens
    this.classList.add('insettings');
    this._renderStrip(true);
    this._renderSettings();
    const page = this.$('settingspage');
    if (page) page.scrollTop = 0;
  }

  _closeSettings() {
    this.state.view = 'main';
    this.state.newDisplay = false;
    this.classList.remove('insettings');
    this._renderStrip(true);
  }

  /** The bottom button (a Mirror 1.1 on the Linux kiosk): what a tap, a double press and a hold do, through the three Button selects
   *  of the device page (HA parity). Every press also fires the Gesture event. Gen 1 has no button Lemon Glass Panes can use: no card. */
  _buttonCard(d) {
    if (!this._linuxKiosk) return null;
    if (this._solo && !this._ent(d, 'button_tap')) return null;      // no bottom button on this mirror
    const card = h('div', { class: 'card', 'data-settings': 'button' }, h('h3', { text: 'Bottom button' }));
    const words = { none: 'Nothing', next: 'Next pane', back: 'Previous pane', screen: 'Screen on or off', reload: 'Reload the page' };
    for (const [name, label] of [['button_tap', 'Tap'], ['button_double', 'Double press'], ['button_hold', 'Hold (2 s)']]) {
      const e = this._ent(d, name);
      if (!e || !e.st || e.st.state === 'unavailable') { card.append(this._needApp(label)); continue; }
      const sel = h('select', { class: 'field', style: 'width:auto', 'data-settings': name, 'aria-label': 'Button ' + label.toLowerCase(),
        onChange: () => this._svc('select', 'select_option', { entity_id: e.id, option: sel.value }) },
        Object.keys(words).map((o) => h('option', { value: o, selected: e.st.state === o, text: words[o] })));
      card.append(this._row(label, sel));
    }
    card.append(h('div', { class: 'hint', style: 'margin-top:8px', text: 'Next and previous step through the Pane order. ' + (this._solo ? '' : 'Every press also fires the mirror’s Gesture event (button_tap, button_double, button_hold) for automations. ') + 'Holding it 5 seconds turns the mirror off.' }));
    return card;
  }

  /** Speaker and voice: the speaker is the mirror's Speaker media player (the same entity Music Assistant and automations use). */
  _speakerCard(d) {
    const card = h('div', { class: 'card', 'data-settings': 'speaker' }, h('h3', { text: 'Speaker and voice' }));
    const sp = this._ent(d, 'speaker');
    if (!sp) {
      card.append(h('div', { class: 'hint', text: 'Pair the mirror first. Its speaker then shows here and in Home Assistant.' }));
    } else {
      const s = sp.st;
      const a = (s && s.attributes) || {};
      const off = !s || s.state === 'unavailable';
      const word = off ? 'Unavailable' : ({ idle: 'Idle', playing: 'Playing', paused: 'Paused', off: 'Off', on: 'Idle' }[s.state] || s.state);
      card.append(h('div', { class: 'row', style: 'flex-wrap:wrap;gap:6px' },
        h('span', { class: 'pill ' + (s && s.state === 'playing' ? 'on' : off ? 'bad' : ''), 'data-settings': 'speaker-state', text: word }),
        a.media_title || a.media_artist ? h('span', { class: 'hint grow', text: [a.media_title, a.media_artist].filter(Boolean).join(' · ') }) : null));
      const level = typeof a.volume_level === 'number' ? Math.round(a.volume_level * 100) : 50;
      const out = h('span', { class: 'hint volout', 'data-settings': 'volume-out', text: level + '%' });
      const slider = h('input', { type: 'range', class: 'vol', min: 0, max: 100, step: 1, value: level, 'data-settings': 'volume', disabled: off, 'aria-label': 'Speaker volume',
        onInput: () => { out.textContent = slider.value + '%'; },
        onChange: () => this._svc('media_player', 'volume_set', { entity_id: sp.id, volume_level: Number(slider.value) / 100 }) });
      card.append(this._row('Volume', h('div', { class: 'row', style: 'gap:6px' }, slider, out)));
      const playing = s && s.state === 'playing', paused = s && s.state === 'paused';
      if (playing || paused) {
        card.append(h('div', { class: 'row', style: 'margin-top:8px;gap:6px' },
          playing ? h('button', { class: 'btn sm', 'data-settings': 'pause', onClick: () => this._svc('media_player', 'media_pause', { entity_id: sp.id }) }, 'Pause') : null,
          paused ? h('button', { class: 'btn sm', 'data-settings': 'resume', onClick: () => this._svc('media_player', 'media_play', { entity_id: sp.id }) }, 'Resume') : null,
          h('button', { class: 'btn sm', 'data-settings': 'stop', onClick: () => this._svc('media_player', 'media_stop', { entity_id: sp.id }) }, 'Stop')));
      }
      const mu = this._ent(d, 'music_player');
      const direct = mu && mu.st && mu.st.state !== 'unavailable';
      card.append(h('div', { class: 'hint', style: 'margin-top:8px', text: 'Play music to ' + (a.friendly_name || 'the mirror’s Speaker') + '. '
        + (direct ? 'For Music Assistant, use the Music Assistant player below.' : 'For Music Assistant, turn on its Home Assistant players option.') }));
    }
    card.append(this._musicRow(d));
    card.append(this._fold('speaker',
      this._toggle(this._ent(d, 'voice'), 'Voice assistant', 'Uses the mirror’s microphone. A sign shows on the mirror whenever it listens.'),
      this._toggle(this._ent(d, 'wake_word'), 'Wake word', 'Listens for the wake word on the mirror itself. Needs Voice assistant.'),
      this._chimeRow(d),
      this._customWake(d),
      this._toggle(this._ent(d, 'bluetooth_proxy'), 'Bluetooth proxy', 'Lets Home Assistant reach Bluetooth devices near the mirror.')));
    return card;
  }

  /** The Music Assistant player (Sendspin): Music Assistant plays to the mirror directly, in step with its other speakers. The switch
   *  is the music_player switch entity (HA parity); its state attribute says where pairing stands, in words here. The pairing code is
   *  not an attribute (every user could read it): it comes from glass_panes/mirror/status, which is for administrators only. */
  _musicRow(d) {
    const e = this._ent(d, 'music_player');
    if (!e) return null;
    if (!e.st || e.st.state === 'unavailable') return this._needApp('Music Assistant player', 'Mirror app 1.3.0');
    const a = e.st.attributes || {};
    const server = a.server || 'Music Assistant';
    // the Android app pairs by itself through Home Assistant's ESPHome integration; a Linux kiosk shows a code to type into Music Assistant
    const linux = this._linuxKiosk;
    const state = e.st.state === 'on' ? (a.state || 'starting') : 'off';
    const codes = this._musicCodes || (this._musicCodes = {});
    const asks = linux && state === 'waiting_for_pairing';
    if (!asks) delete codes[d.id];
    const pair = asks ? (codes[d.id] || (codes[d.id] = { code: '', error: '', at: 0, req: null })) : null;
    const words = {
      off: 'Music Assistant plays to the mirror as one of its own speakers, in step with your other speakers. ' + (linux
        ? 'Needs Music Assistant 2.10.7 or newer. The first time, Music Assistant asks for a code; it shows here.'
        : 'Needs Home Assistant 2026.11 or newer, with the mirror added in its ESPHome integration.'),
      starting: 'Starting…',
      connecting: 'Connecting to ' + server + '…',
      looking_for_music_assistant: 'Looking for Music Assistant on your network. It needs to run on this network, and its Sendspin port (8927) open.',
      waiting_for_pairing: pair
        ? (pair.code ? 'Music Assistant asks for a pairing code: enter ' + pair.code + '.'
          : pair.error ? 'Music Assistant asks for a pairing code, but it couldn’t be read from the mirror: ' + pair.error
            : pair.at ? 'Pick this mirror as a player in Music Assistant to pair it.' : 'Reading the pairing code from the mirror…')
        : 'Waiting for ' + server + ' to pair. This happens by itself once the mirror is added in Home Assistant’s ESPHome integration (Settings > Devices & services).',
      ready: 'Paired with ' + server + '. Pick this mirror as a player in Music Assistant.',
      ready_guest: 'Connected to ' + server + ' without pairing.',
      playing: 'Playing from ' + server + '.',
      failed: 'The player didn’t start' + (a.status ? ' (' + a.status + ')' : '') + '. Turn it off and on again, or restart the mirror.',
    };
    const row = this._toggle(e, 'Music Assistant player', words[state] || a.status || '');
    row.setAttribute('data-settings', 'music');
    if (pair) this._watchMusicCode(d, row, pair);
    return row;
  }

  /** While the mirror waits to be paired: read its code now, then every 10 seconds for as long as this row is on the page. */
  async _watchMusicCode(d, row, pair) {
    const shown = pair.code + '|' + pair.error + '|' + !!pair.at;
    for (;;) {
      const wait = pair.at + 10000 - Date.now();
      if (wait > 0) await new Promise((done) => setTimeout(done, wait));
      else await (pair.req || (pair.req = this.ws({ type: 'glass_panes/mirror/status', display_id: d.id }).then((r) => {
        pair.code = (r && r.ok && r.music && r.music.pairing_code) || '';
        pair.error = r && r.ok ? '' : (r && r.error) || 'The mirror didn’t answer.';
      }, (e) => { pair.code = ''; pair.error = (e && e.message) || String(e); }).then(() => { pair.at = Date.now(); pair.req = null; })));
      if (!row.isConnected) return;
      if (shown !== pair.code + '|' + pair.error + '|' + !!pair.at) { const next = this._musicRow(d); if (next) row.replaceWith(next); return; }
    }
  }

  /**
   * The mirror page: everything about one mirror on one page (what it shows, screen, presence, gestures, speaker, connection,
   * diagnostics), opened from the mirror's chip in the header. Each group shows its basics; the rest waits in one "Fine-tune" fold.
   */
  _renderSettings() {
    const page = this.$('settingspage');
    if (!page || this.state.view !== 'settings') return;
    const focused = this.shadowRoot.activeElement;
    // do not rebuild under the user's typing (a clicked switch or slider keeps focus too, but nothing is being typed there)
    if (focused && page.contains(focused) && /^(INPUT|TEXTAREA)$/.test(focused.tagName) && !['range', 'checkbox'].includes(focused.type)) return;
    const scroll = page.scrollTop;
    page.textContent = '';
    this._needs = new Set();                   // what this mirror's app is too old for, for the one banner at the top
    const displays = this.state.displays;
    const d = displays.find((x) => x.id === this.state.settingsDisplay) || displays.find((x) => x.has_mirror) || displays[0];
    if (d) this.state.settingsDisplay = d.id;
    this._linuxKiosk = !!(d && this._isLinux(d));   // a Linux kiosk has its own versions: never tell it to get "Mirror app 1.2.0"
    const pick = displays.length > 1 ? h('select', { class: 'field', style: 'width:auto', 'data-settings': 'display', 'aria-label': 'Mirror',
      onChange: () => { this.state.settingsDisplay = pick.value; this._renderSettings(); } },
      displays.map((x) => h('option', { value: x.id, selected: d && x.id === d.id, text: x.name }))) : null;
    const inner = h('div', { class: 'settingsinner' },
      h('div', { class: 'row settingshead' },
        h('button', { class: 'btn sm', 'data-settings': 'close', onClick: () => this._closeSettings() }, '← Panes'),
        h('h2', { class: 'grow', text: d ? d.name : 'Add your mirror' }), pick,
        d && !this.state.newDisplay && !this._solo ? h('button', { class: 'btn sm', 'data-add': 'open', onClick: () => { this.state.newDisplay = 'code'; this._renderSettings(); } }, icon('plus'), 'Add mirror') : null));
    if ((this.state.newDisplay || !d) && !this._solo) {
      inner.append(h('div', { class: 'card', id: 'adddisplay' }, h('h3', { text: d ? 'Add a mirror' : 'Add your mirror' }), this._addDisplayBody(this.state.newDisplay || 'code')));
    }
    if (!d) { page.append(inner); return; }
    const banner = h('div', { 'data-settings': 'needs' });
    inner.append(banner, this._statusCard(d));
    if (this._solo && (!d.entities || !d.entities.brightness)) inner.append(this._sourcesCard(d), this._listsCard(d), this._sportsCard(d), this._soloCard(d));
    else if (!d.has_mirror || !d.entities || !d.entities.screen) inner.append(this._connectionCard(d));
    // the bottom button card is null on a Gen 1 (no button): append() would write the word "null" on the page
    else inner.append(...[this._showsCard(d), this._screenCard(d), this._presenceCard(d), this._gesturesCard(d), this._paneOrderCard(d), this._buttonCard(d), ...(this._solo ? [this._sourcesCard(d), this._listsCard(d), this._sportsCard(d), this._soloCard(d)] : [this._speakerCard(d), this._connectionCard(d)]), this._diagnosticsCard(d)].filter(Boolean));
    if (this._needs.size && !this._solo) {
      // name only the newest version needed: installing it brings everything older too
      const num = (v) => (v.match(/\d+/g) || []).map(Number);
      const newer = (a, b) => { const x = num(a), y = num(b); for (let i = 0; i < 3; i++) if ((x[i] || 0) !== (y[i] || 0)) return (x[i] || 0) > (y[i] || 0); return false; };
      const apps = [...this._needs].filter((v) => v.startsWith('Mirror app'));
      const top = apps.reduce((a, b) => (newer(b, a) ? b : a), apps[0]);
      const need = [top, ...[...this._needs].filter((v) => !v.startsWith('Mirror app') && v !== LINUX_NEEDS)].filter(Boolean);
      banner.append(this._needs.has(LINUX_NEEDS)
        ? h('div', { class: 'warnbox', role: 'note' }, h('b', { text: 'Some settings aren’t in this mirror’s Linux kiosk yet. ' }),
          'They are switched off below. Newer kiosk versions add them; check for one under Diagnostics.')
        : h('div', { class: 'warnbox', role: 'note' }, h('b', { text: 'Some settings need ' + need.join(' and ') + ' or newer. ' }),
          'They are switched off below. Update the app under Diagnostics.'));
    }
    page.append(inner);
    page.scrollTop = scroll;
  }

  /** One "Fine-tune" fold per group: open or closed stays as you left it. */
  _fold(key, ...children) {
    const folds = this.state.folds || (this.state.folds = {});
    return h('details', { class: 'fold', 'data-fold': key, open: !!folds[key], onToggle: (ev) => { folds[key] = ev.target.open; } },
      h('summary', { text: 'Fine-tune', onClick: (ev) => { folds[key] = !ev.currentTarget.parentElement.open; } }), ...children.filter(Boolean));   // noted at the click: the toggle event comes a moment later, and a redraw in between closed it again
  }

  /** Is this mirror the Linux kiosk (Mirror 1.1)? Known once its status has been read; until then it counts as the Android app. */
  _isLinux(d) {
    const st = this._mirrorSt(d.id).status;
    return !!(st && st.kiosk && st.kiosk.platform === 'linux');
  }

  /** What a missing setting needs, for the banner: the Android app version, or "the Linux kiosk" (its versions are its own). */
  _need(version) {
    const what = this._linuxKiosk ? LINUX_NEEDS : version;
    this._needs.add(what);
    return what;
  }

  /**
   * Your own wake word (the mirror's custom_wake_word capability): a microWakeWord model, such as one trained for "Mirror mirror",
   * chosen here as its .tflite file and the .json the trainer writes next to it (phrase, cutoff, window). Home Assistant sends it to
   * the mirror, which checks it runs and lists it in the mirror's Wake word select next to Okay Nabu and the others.
   */
  _customWake(d) {
    const mst = this._mirrorSt(d.id);
    const caps = mst.status && mst.status.kiosk && mst.status.kiosk.capabilities;
    if (!Array.isArray(caps)) return null;                       // not read yet (or no mirror): the row comes with the status
    if (!caps.includes('custom_wake_word')) return this._needApp('Your own wake word', 'Mirror app 1.3.0');
    if (mst.customWake === undefined && !mst.customWakeAsked) {
      mst.customWakeAsked = true;
      this._mirrorCall(d, { type: 'glass_panes/mirror/custom_wake_word', action: 'status' }, { quiet: true })
        .then((r) => { mst.customWake = r && r.ok !== false ? r.custom : null; this._renderSettings(); });
    }
    const cur = mst.customWake;
    const picker = h('input', { type: 'file', accept: '.tflite,.json', multiple: true, hidden: true, 'data-settings': 'custom-wake-file',
      onChange: () => { const files = [...picker.files]; picker.value = ''; this._sendCustomWake(d, files); } });
    const choose = h('button', { class: 'btn sm', 'data-settings': 'custom-wake-add', disabled: mst.busy, onClick: () => picker.click() }, cur ? 'Replace…' : 'Add…');
    const remove = cur ? h('button', { class: 'btn sm ghost danger', 'data-settings': 'custom-wake-remove', disabled: mst.busy, onClick: async () => {
      if (!confirm('Remove “' + cur.phrase + '”? A mirror listening for it goes back to Okay Nabu.')) return;
      const r = await this._mirrorCall(d, { type: 'glass_panes/mirror/custom_wake_word', action: 'forget' });
      if (r && r.ok !== false) { mst.customWake = null; this.toast('Removed'); this._renderSettings(); }
    } }, 'Remove') : null;
    return this._row('Your own wake word', h('span', { class: 'row', style: 'gap:6px' }, picker, choose, remove),
      cur ? '“' + cur.phrase + '” is on the mirror. Choose it in the mirror’s Wake word select in Home Assistant.'
        : 'A microWakeWord model you trained, such as “Mirror mirror”: choose its .tflite and .json files together.');
  }

  /** Read the trainer's .json (ESPHome's micro_wake_word format) and send the .tflite with its phrase, cutoff and window. */
  async _sendCustomWake(d, files) {
    const model = files.find((f) => /\.tflite$/i.test(f.name)), manifest = files.find((f) => /\.json$/i.test(f.name));
    if (!model || !manifest) { this.toast('Choose both files: the model (.tflite) and its .json', true); return; }
    let info;
    try { info = JSON.parse(await manifest.text()); } catch (e) { this.toast(manifest.name + ' is not a JSON file', true); return; }
    const micro = (info && info.micro) || {};
    const phrase = typeof info.wake_word === 'string' ? info.wake_word.trim() : '';
    const cutoff = micro.probability_cutoff, window = micro.sliding_window_size;
    if (info.type && info.type !== 'micro') { this.toast('That .json is for a ' + info.type + ' model; the mirror runs microWakeWord models', true); return; }
    if (!phrase || typeof cutoff !== 'number' || !Number.isInteger(window)) { this.toast(manifest.name + ' has no wake_word, probability_cutoff or sliding_window_size', true); return; }
    if (info.model && info.model !== model.name && !confirm(manifest.name + ' is for ' + info.model + ', not ' + model.name + '. Send them anyway?')) return;
    const language = Array.isArray(info.trained_languages) && typeof info.trained_languages[0] === 'string' ? info.trained_languages[0] : undefined;
    const mst = this._mirrorSt(d.id);
    try {
      if (!this._hass.fetchWithAuth) throw new Error('This version of Home Assistant cannot upload from here');
      this.toast('Sending “' + phrase + '” to the mirror…');
      const form = new FormData();
      form.append('file', model);
      const response = await this._hass.fetchWithAuth('/api/file_upload', { method: 'POST', body: form });
      if (!response.ok) throw new Error('The upload failed (' + response.status + ')');
      const { file_id: fileId } = await response.json();
      const r = await this._mirrorCall(d, { type: 'glass_panes/mirror/custom_wake_word', action: 'upload', file_id: fileId, phrase, cutoff, window, ...(language ? { language } : {}) });
      if (r && r.ok !== false) {
        mst.customWake = r.custom;
        this.toast('“' + phrase + '” is on the mirror. Choose it in its Wake word select.');
        this._renderSettings();
      }
    } catch (e) { this.fail(e); }
  }

  /** A row this mirror's app is too old for: a pill instead of the control, and the version goes into the banner. */
  _needApp(label, version) {
    if (this._solo) return document.createTextNode('');     // without Home Assistant a row the mirror can't do is simply left out
    const what = this._need(version);
    return this._row(label, h('span', { class: 'pill', 'data-needs': what, text: this._linuxKiosk ? 'Not on this kiosk yet' : 'Needs a newer app' }));
  }

  // ---------------------------------------------------------------- Settings: the mirror's own entities
  // Every control here reads and writes the same Home Assistant entity the device page shows (HA parity), so the two never disagree.

  _settingsSig() {
    const d = this.state.displays.find((x) => x.id === this.state.settingsDisplay);
    const states = (this._hass && this._hass.states) || {};
    return d && d.entities ? Object.values(d.entities).map((id) => (states[id] || {}).state).join('|') : '';
  }

  _ent(d, name) {
    const id = d.entities && d.entities[name];
    return id ? { id, st: (this._hass && this._hass.states[id]) || null } : null;
  }

  async _svc(domain, service, data) {
    try { await this._hass.callService(domain, service, data); }
    catch (e) { this.toast((e && (e.message || e.error)) || String(e), true); }
  }

  _row(label, control, hint) {
    return h('div', { class: 'setrow' }, h('div', { class: 'grow' }, h('div', { class: 'name', text: label }), hint ? h('div', { class: 'hint', text: hint }) : null), control);
  }

  /** The wake chime switch (Linux kiosk 0.1.4): shown only where the kiosk has one, so an Android mirror shows no dead row. */
  _chimeRow(d) {
    const e = this._ent(d, 'wake_chime');
    return e && e.st && e.st.state !== 'unavailable' ? this._toggle(e, 'Wake chime', 'A short sound when the mirror hears the wake word.') : null;
  }

  _toggle(e, label, hint) {
    if (!e) return null;
    const on = e.st && e.st.state === 'on';
    const box = h('input', { type: 'checkbox', class: 'switch', checked: on, disabled: !e.st || e.st.state === 'unavailable', 'aria-label': label,
      onChange: () => this._svc('switch', box.checked ? 'turn_on' : 'turn_off', { entity_id: e.id }) });
    return this._row(label, box, hint);
  }

  /** A select entity as a slider with a word under each stop (the user's "slide it" ask); the entity keeps the exact choice. */
  _slider(e, label, words, hint) {
    if (!e) return null;
    const opts = (e.st && e.st.attributes.options) || Object.keys(words);
    const at = Math.max(0, opts.indexOf(e.st ? e.st.state : ''));
    const out = h('span', { class: 'pill on', text: words[opts[at]] || opts[at] || '' });
    const range = h('input', { type: 'range', class: 'stepslider', min: 0, max: opts.length - 1, step: 1, value: at, 'aria-label': label,
      disabled: !e.st || e.st.state === 'unavailable',
      onInput: () => { out.textContent = words[opts[range.value]] || opts[range.value]; },
      onChange: () => this._svc('select', 'select_option', { entity_id: e.id, option: opts[range.value] }) });
    const ends = h('div', { class: 'stepends' }, h('span', { text: words[opts[0]] }), h('span', { text: words[opts[opts.length - 1]] }));
    return h('div', { class: 'setblock' }, h('div', { class: 'row' }, h('div', { class: 'name grow', text: label }), out), range, ends, hint ? h('div', { class: 'hint', text: hint }) : null);
  }

  _statusCard(d) {
    const st = (n) => { const e = this._ent(d, n); return e && e.st ? e.st.state : null; };
    if (!d.has_mirror) {
      return h('div', { class: 'card', 'data-settings': 'status' },
        h('div', { class: 'row' }, h('span', { class: 'pill warn', 'data-status': d.has_login ? 'link' : 'none' }, h('span', { class: 'dot' }), d.has_login ? 'Signed in with a link' : 'Not connected yet')),
        h('div', { class: 'hint', style: 'margin-top:4px', text: d.has_login ? 'It shows panes but has no settings. Pair it with a code to get them.' : 'Pair it with the code on its screen, under Connection.' }));
    }
    const loaded = st('page_loaded'), here = st('someone_there'), mem = st('memory_available'), ver = st('app_version');
    const healthy = loaded === 'on';
    const bits = [here === 'on' ? 'Someone there' : here === 'off' ? 'Nobody there' : null,
      ver && ver !== 'unknown' && ver !== 'unavailable' ? (this._linuxKiosk ? 'Linux kiosk ' : 'App ') + ver : null,
      mem && !isNaN(Number(mem)) ? Math.round(Number(mem)) + ' MB free' : null].filter(Boolean);
    const note = (this.state.pairNote || {})[d.id];
    return h('div', { class: 'card', 'data-settings': 'status' },
      h('div', { class: 'row', style: 'flex-wrap:wrap;gap:6px' },
        h('span', { class: 'pill ' + (healthy ? 'good' : loaded === 'off' ? 'bad' : ''), 'data-status': 'mirror' }, h('span', { class: 'dot' }), healthy ? 'Connected' : loaded === 'off' ? 'Page not loaded' : 'Reading…'),
        h('span', { class: 'hint grow', text: bits.join(' · ') })),
      note ? h('div', { class: 'hint', 'data-pair-note': d.id, style: 'margin-top:6px', text: note }) : null);
  }

  /** What it shows: the pane now (changed in the header), the pane when someone walks up, and when it goes back. */
  _showsCard(d) {
    const card = h('div', { class: 'card', 'data-settings': 'shows' }, h('h3', { text: 'What it shows' }));
    const name = (id) => (this.state.panes.find((p) => p.id === id) || { name: id }).name;
    const live = d.entity_id && this._hass && this._hass.states[d.entity_id];
    const now = live && live.state && !['unknown', 'unavailable'].includes(live.state) ? live.state : d.pane;
    card.append(this._row('Showing now', h('div', { class: 'row', style: 'gap:6px' }, h('b', { 'data-settings': 'showing', text: name(now) }),
      h('button', { class: 'btn sm ghost', title: 'Pick a pane in the header', onClick: () => {
        const sel = this.shadowRoot.querySelector('.chip[data-display="' + String(d.id).replace(/"/g, '') + '"] select');
        if (sel) { sel.focus(); if (sel.showPicker) try { sel.showPicker(); } catch (e) { /* not allowed here */ } }
      } }, 'Change'))));
    const up = this._ent(d, 'walk_up_pane'), after = this._ent(d, 'walk_up_after');
    const old = this._solo ? null : this._oldWalkUp(d);
    if (old) card.append(old);
    if (!up || !up.st) {
      card.append(this._row('Pane when someone walks up', h('span', { class: 'hint', text: up ? 'Reading…' : 'Turned off on the device page' })));
      return card;
    }
    const opts = up.st.attributes.options || [];
    const stay = opts[0];
    const sel = h('select', { class: 'field', style: 'width:auto;max-width:240px', 'data-settings': 'walk-up', 'aria-label': 'Pane when someone walks up',
      onChange: () => this._svc('select', 'select_option', { entity_id: up.id, option: sel.value }) },
      opts.map((o) => h('option', { value: o, selected: up.st.state === o, text: o === stay ? 'None: stay on the same pane' : name(o) })));
    card.append(this._row('Pane when someone walks up', sel));
    if (up.st.state !== stay && after) {
      const words = { m1: '1 minute', m2: '2 minutes', m5: '5 minutes', m10: '10 minutes' };
      const back = h('select', { class: 'field', style: 'width:auto', 'data-settings': 'walk-up-after', 'aria-label': 'Go back after',
        onChange: () => this._svc('select', 'select_option', { entity_id: after.id, option: back.value }) },
        ((after.st && after.st.attributes.options) || Object.keys(words)).map((o) => h('option', { value: o, selected: after.st && after.st.state === o, text: words[o] || o })));
      card.append(this._row('Go back after nobody is there for', back, 'It goes back to what it showed before, unless someone picked another pane meanwhile.'));
    }
    return card;
  }

  // Before Dec 2026 the page wrote a Home Assistant automation for walk-up. If one is still there, offer to move it into the two
  // settings above (and remove it), so two walk-ups never run at once.
  _glanceId(d) { return 'glass_panes_walk_up_' + d.id; }

  _oldWalkUp(d) {
    const st = this._mirrorSt(d.id);
    if (!st.glanceLoaded) {
      if (!st.glanceLoading) {
        st.glanceLoading = true;
        this._hass.callApi('GET', 'config/automation/config/' + this._glanceId(d))
          .then((c) => { st.glance = c; }, () => { st.glance = null; })
          .finally(() => { st.glanceLoaded = true; st.glanceLoading = false; if (st.glance) this._renderSettings(); });
      }
      return null;
    }
    if (!st.glance) return null;
    const v = st.glance.variables || {};
    const move = async () => {
      const up = this._ent(d, 'walk_up_pane'), after = this._ent(d, 'walk_up_after');
      try {
        if (up && v.glass_panes_walk_up) await this._hass.callService('select', 'select_option', { entity_id: up.id, option: v.glass_panes_walk_up });
        const m = { 1: 'm1', 2: 'm2', 5: 'm5', 10: 'm10' }[v.glass_panes_after_min];
        if (after && m) await this._hass.callService('select', 'select_option', { entity_id: after.id, option: m });
        await this._hass.callApi('DELETE', 'config/automation/config/' + this._glanceId(d));
        st.glance = null;
        this.toast('Walk-up moved here. The old automation is removed.');
      } catch (e) { this.toast('Could not move it: ' + ((e && (e.message || (e.body && e.body.message))) || e), true); }
      this._renderSettings();
    };
    return h('div', { class: 'warnbox', 'data-settings': 'old-walk-up' },
      h('div', { text: 'An older walk-up automation still runs for this mirror. Move it into these settings so only one runs.' }),
      h('button', { class: 'btn sm primary', style: 'margin-top:6px', onClick: move }, 'Move it here'));
  }

  /**
   * Screen: one picker for how the screen is run. It writes two entities (Screen mode and Lights up when someone walks up), so the
   * combinations that contradict each other can't be picked. Brightness lives only here.
   */
  _screenCard(d) {
    const card = h('div', { class: 'card', 'data-settings': 'screen' }, h('h3', { text: 'Screen' }));
    const mode = this._ent(d, 'screen_mode'), follows = this._ent(d, 'screen_follows_presence');
    const followsOk = !!(follows && follows.st && follows.st.state !== 'unavailable');
    const m = mode && mode.st ? mode.st.state : 'manual';
    const choice = m === 'on' ? 'on' : m === 'off' ? 'off' : m === 'auto' ? 'quiet' : followsOk && follows.st.state === 'on' ? 'walkup' : 'manual';
    if (!followsOk && follows) this._need('Mirror app 1.0.0');
    const choices = [['on', 'Always on'], ['quiet', 'Off in quiet hours'],
      ['walkup', 'Lights up when someone walks up' + (followsOk ? '' : this._linuxKiosk ? ' (not on this kiosk yet)' : ' (needs a newer app)')],
      ['off', 'Always off'], ['manual', this._solo ? 'I switch it myself' : 'You or your automations decide']];
    const sel = h('select', { class: 'field', style: 'width:auto;max-width:280px', 'data-settings': 'screen-choice', 'aria-label': 'When the screen is on',
      onChange: () => this._setScreenChoice(d, sel.value) },
      choices.map(([v, t]) => h('option', { value: v, selected: v === choice, disabled: v === 'walkup' && !followsOk, text: t })));
    card.append(this._row('When it’s on', sel));
    if (choice === 'quiet') {
      const qs = this._ent(d, 'quiet_start'), qe = this._ent(d, 'quiet_end');
      if (qs && qe) {
        const t = (e, label) => h('input', { type: 'time', class: 'field', style: 'width:auto', 'aria-label': label, value: e.st ? String(e.st.state).slice(0, 5) : '',
          onChange: (ev) => { if (ev.target.value) this._svc('time', 'set_value', { entity_id: e.id, time: ev.target.value + ':00' }); } });
        const a = qs.st ? String(qs.st.state).slice(0, 5) : '', b = qe.st ? String(qe.st.state).slice(0, 5) : '';
        card.append(this._row('Quiet hours', h('div', { class: 'row', style: 'gap:6px' }, t(qs, 'Quiet hours start'), h('span', { class: 'hint', text: 'to' }), t(qe, 'Quiet hours end')),
          a && b && a !== b ? 'Turns off at ' + a + ', on at ' + b + '.' : null));
        if (a && a === b) card.append(h('div', { class: 'warnbox poor', 'data-settings': 'quiet-same', text: 'Start and end are the same, so the screen never turns off. Pick two different times.' }));
      }
    } else if (choice === 'walkup') {
      card.append(this._slider(this._ent(d, 'presence_hold'), 'Stays lit after you leave',
        { s30: '30 seconds', s60: '1 minute', s120: '2 minutes', s300: '5 minutes', s600: '10 minutes' },
        this._solo ? null : 'If an automation already brightens this mirror when someone is there, turn it off.'));
    } else if (choice === 'off') {
      card.append(h('div', { class: 'hint', text: 'Walking up won’t light it.' }));
    } else if (choice === 'manual') {
      card.append(this._toggle(this._ent(d, 'screen'), 'Screen on', this._solo ? null : 'Automations can use the Screen switch on the mirror’s device page.'));
    }
    const b = this._ent(d, 'brightness');
    if (b) {
      const v = b.st && !isNaN(Number(b.st.state)) ? Number(b.st.state) : 50;
      const word = (x) => (Number(x) === 0 ? 'Dimmest' : Math.round(x) + '%');
      const out = h('span', { class: 'hint volout', text: word(v) });
      const r = h('input', { type: 'range', class: 'vol', min: 0, max: 100, step: 1, value: v, 'aria-label': 'Brightness', disabled: !b.st || b.st.state === 'unavailable',
        onInput: () => { out.textContent = word(r.value); }, onChange: () => this._svc('number', 'set_value', { entity_id: b.id, value: Number(r.value) }) });
      const now = this._ent(d, 'brightness_now');
      const n = now && now.st && !isNaN(Number(now.st.state)) ? Math.round(Number(now.st.state)) : null;
      const own = this.state.panes.filter((p) => { const f = this.state.full[p.id]; return f && f.brightness != null; });
      const hint = [n != null && n !== Math.round(v) ? 'Showing ' + n + '% now.' : null,
        own.length ? (own.length === 1 ? own[0].name + ' sets' : own.length + ' panes set') + ' a brightness of ' + (own.length === 1 ? 'its' : 'their') + ' own. The last one set wins: showing that pane, or moving this slider.' : null].filter(Boolean).join(' ');
      card.append(this._row('Brightness', h('div', { class: 'row', style: 'gap:6px' }, r, out), hint || null));
    }
    const turn = this._orientation(d);
    if (turn) card.append(turn);
    card.append(this._fold('screen',
      this._slider(this._ent(d, 'fade_in'), 'Screen fade-in', { off: 'Off', half: '0.5 s', s1: '1 s', s2: '2 s', s3: '3 s' },
        choice === 'walkup' ? 'How long the screen takes to brighten.' : 'The pane fades in as the screen lights up.'),
      this._slider(this._ent(d, 'update_style'), 'Update style', { live: 'Live', calm: 'Calm', still: 'Still' },
        'Live redraws as things change. Calm redraws at most every 10 seconds. Still redraws once a minute and stops animations.'),
      choice === 'walkup' ? this._percent(this._ent(d, 'away_brightness'), 'Brightness while nobody is there', '0 is as dark as the screen goes.') : null,
      this._startupLogo(d)));
    return card;
  }

  /** Orientation (select, capability `rotation`): which way up the picture is, for a mirror mounted on its side or upside down. */
  _orientation(d) {
    const e = this._ent(d, 'orientation');
    if (!e) return null;
    const ok = !!(e.st && e.st.state !== 'unavailable');
    const words = { auto: 'Automatic', portrait: 'Portrait', portrait_reverse: 'Portrait, upside down', landscape: 'Landscape',
      landscape_reverse: 'Landscape, upside down' };
    const opts = (e.st && e.st.attributes.options) || Object.keys(words);
    const now = e.st ? e.st.state : '';
    const known = opts.includes(now);
    const sel = h('select', { class: 'field', style: 'width:auto;max-width:240px', 'data-settings': 'orientation', 'aria-label': 'Orientation',
      disabled: !ok, onChange: () => this._svc('select', 'select_option', { entity_id: e.id, option: sel.value }) },
      known ? null : h('option', { value: '', selected: true, disabled: true, text: ok ? 'Not reported' : 'Not available' }),
      opts.map((o) => h('option', { value: o, selected: o === now, text: words[o] || o })));
    const wide = now === 'landscape' || now === 'landscape_reverse';
    return this._row('Orientation', sel, !ok ? 'This mirror’s app can’t turn its picture.'
      : wide ? 'Wide panes fill it; a tall pane shows as a strip down the middle. New panes start wide, and a pane’s Shape turns it.'
        : 'For a mirror hung on its side or upside down. It turns at once and stays after a restart.');
  }

  /** Start-up logo (switch, Mirror app 1.2.0): the logo above the loading bar while the mirror starts. */
  _startupLogo(d) {
    const e = this._ent(d, 'startup_logo');
    if (!e) return null;
    const ok = !!(e.st && e.st.state !== 'unavailable');
    if (!ok) this._need('Mirror app 1.2.0');
    return this._toggle(e, 'Logo while starting', ok ? 'Off shows only the loading bar. Words show only when a step is slow.'
      : this._linuxKiosk ? 'Needs a newer Linux kiosk.' : 'Needs Mirror app 1.2.0.');
  }

  /** The Screen picker writes Screen mode and "Lights up when someone walks up" together (see the table in the UX report). */
  async _setScreenChoice(d, choice) {
    const mode = this._ent(d, 'screen_mode'), follows = this._ent(d, 'screen_follows_presence');
    const want = { on: ['on', false], quiet: ['auto', false], walkup: ['manual', true], off: ['off', false], manual: ['manual', false] }[choice];
    if (!want) return;
    try {
      if (follows && follows.st && follows.st.state !== 'unavailable' && (follows.st.state === 'on') !== want[1]) {
        await this._hass.callService('switch', want[1] ? 'turn_on' : 'turn_off', { entity_id: follows.id });
      }
      if (mode && (!mode.st || mode.st.state !== want[0])) await this._hass.callService('select', 'select_option', { entity_id: mode.id, option: want[0] });
    } catch (e) { this.fail(e); }
  }

  /** Is "Light up when someone walks up" (the mirror's own presence_screen) on? */
  _follows(d) {
    const e = this._ent(d, 'screen_follows_presence');
    return !!(e && e.st && e.st.state === 'on');
  }

  /** A 0-100 % number entity as a slider row. */
  _percent(e, label, hint) {
    if (!e) return null;
    const v = e.st && !isNaN(Number(e.st.state)) ? Number(e.st.state) : 0;
    const out = h('span', { class: 'hint volout', text: Math.round(v) + '%' });
    const r = h('input', { type: 'range', class: 'vol', min: 0, max: 100, step: 1, value: v, 'aria-label': label,
      disabled: !e.st || e.st.state === 'unavailable',
      onInput: () => { out.textContent = r.value + '%'; }, onChange: () => this._svc('number', 'set_value', { entity_id: e.id, value: Number(r.value) }) });
    return this._row(label, h('div', { class: 'row', style: 'gap:6px' }, r, out), hint);
  }

  _presenceCard(d) {
    const card = h('div', { class: 'card', 'data-settings': 'presence' }, h('h3', { text: 'Presence' }),
      h('div', { class: 'hint', 'data-settings': 'privacy', text: 'The camera reads movement only. No pictures are kept or sent.' }));
    card.append(this._toggle(this._ent(d, 'presence'), 'Notice people'));
    const fine = this._fold('presence',
      this._slider(this._ent(d, 'presence_sensitivity'), 'Presence range',
        { up_close: 'Up close only', near: 'Near', normal: 'Normal', wide: 'Across the room', anything: 'Anything it sees' },
        '“Up close only” needs someone at the glass. “Anything it sees” also notices small movement across the room.'),
      this._otherSensor(d));
    this._presenceZone(d, fine);
    card.append(fine);
    return card;
  }

  _presenceZone(d, card) {
    const m = this._mirrorSt(d.id);
    const st = m.status;
    const caps = st && st.kiosk && st.kiosk.capabilities;
    if (!st) { if (!m.requested) { m.requested = true; this._mirrorRefresh(d); } return; }
    if (Array.isArray(caps) && !caps.includes('presence_zone')) {
      card.append(this._needApp('Ignore edges', 'Mirror app 1.1.0'));
      return;
    }
    const s = (st.presence && st.presence.settings) || {};
    const tune = (v, done) => this._mirrorAct(d, { type: 'glass_panes/mirror/tune', ...v }, done);
    const words = { 0: 'None', 10: 'A tenth', 15: '15 %', 25: 'A quarter', 35: 'A third', 45: 'Nearly half' };
    const picks = h('div', { style: 'display:flex;gap:8px;flex-wrap:wrap;justify-content:flex-end' },
      [['zone_floor', 'Floor'], ['zone_top', 'Top'], ['zone_left', 'Left'], ['zone_right', 'Right']].map(([key, label]) => {
        const now = typeof s[key] === 'number' ? s[key] : 0;
        const el = h('select', { class: 'field', style: 'width:auto', 'aria-label': 'Ignore the ' + label.toLowerCase(), 'data-zone': key, disabled: m.busy,
          onChange: () => tune({ [key]: Number(el.value) }, label + ': ' + words[el.value].toLowerCase() + ' ignored') },
          Object.entries(words).map(([v, w]) => h('option', { value: v, selected: Number(v) === Object.keys(words).map(Number).reduce((a, b) => (Math.abs(b - now) < Math.abs(a - now) ? b : a)), text: w })));
        return h('label', { style: 'display:flex;gap:6px;align-items:center' }, h('span', { class: 'hint', text: label }), el);
      }));
    card.append(this._row('Ignore edges', picks,
      'Edges the camera ignores: the floor for a pet, a side or the top for a TV, curtain or doorway.'));
    const measured = typeof s.head_line === 'number' && s.head_line > 0;
    const tall = h('input', { type: 'checkbox', class: 'switch', checked: !!s.tall_only, disabled: m.busy || !measured, 'aria-label': 'Only notice someone tall', 'data-zone': 'tall',
      onChange: () => tune({ tall: tall.checked ? 1 : 0 }, 'Only notice someone tall ' + (tall.checked ? 'on' : 'off')) });
    card.append(this._row('Only notice someone tall', tall, measured
      ? 'Only movement at head height wakes the mirror, so pets don’t. It can miss a small child.'
        + (s.low_ignored ? ' Turned away so far: ' + s.low_ignored + '.' : '')
      : 'Run Set up gestures first to measure head height.'));
  }

  _otherSensor(d) {
    if (this._solo) return null;                   // the other sensor is a Home Assistant entity
    const st = this._mirrorSt(d.id).status;
    const caps = st && st.kiosk && st.kiosk.capabilities;
    const states = (this._hass && this._hass.states) || {};
    const own = d.entities && d.entities.someone_there;
    const sensors = Object.keys(states).filter((id) => id.startsWith('binary_sensor.') && id !== own
      && ['occupancy', 'presence', 'motion'].includes((states[id].attributes || {}).device_class)).sort();
    const cur = d.presence_sensor || '';
    if (cur && !sensors.includes(cur)) sensors.unshift(cur);
    const label = (id) => ((states[id] && states[id].attributes.friendly_name) || id) + (states[id] ? ' (' + states[id].state + ')' : '');
    const hint = 'For a room too dark for the camera. This sensor also counts as someone at the mirror.';
    if (Array.isArray(caps) && !caps.includes('presence_external')) return this._needApp('Also use a sensor', 'Mirror app 1.0.0');
    const pick = h('select', { class: 'field', style: 'width:auto;max-width:260px', 'aria-label': 'Also use a sensor', 'data-settings': 'presence-sensor',
      onChange: () => this._setPresenceSensor(d, pick.value) },
      h('option', { value: '', selected: !cur, text: 'None (the camera alone)' }),
      sensors.map((id) => h('option', { value: id, selected: id === cur, text: label(id) })));
    return this._row('Also use a sensor', pick, sensors.length ? hint : hint + ' Home Assistant has no occupancy, presence or motion sensor yet.');
  }

  async _setPresenceSensor(d, value) {
    try {
      await this.ws({ type: 'glass_panes/displays/save', display: { id: d.id, presence_sensor: value } });
      this.toast(value ? 'The mirror also uses ' + (((this._hass.states[value] || {}).attributes || {}).friendly_name || value) : 'The camera alone again');
    } catch (e) { this.fail(e); }
    await this._reload();
  }

  _gesturesCard(d) {
    const e = this._ent(d, 'swipe_between_panes');
    if (!e) return null;
    const card = h('div', { class: 'card', 'data-settings': 'gestures' }, h('h3', { text: 'Gestures' }));
    if (!e.st || e.st.state === 'unavailable') {
      card.append(this._needApp('Swipe between panes', 'Mirror app 1.0.0'));
      return card;
    }
    card.append(this._toggle(e, 'Swipe between panes',
      'Stand still a moment, then sweep a hand across your chest: to your left for the next pane, to your right for the one before. Works best with the room light on.'));
    card.append(this._gestureSetup(d));
    if (e.st.state !== 'on') return card;
    card.append(this._fold('gestures', this._swipeTuning(d)));
    return card;
  }

  /** Pane order: the panes that next and previous step through, wherever the step comes from (a swipe, the Gen 2 bottom button, the
   *  Next pane and Previous pane buttons of the device page, glass_panes.step_pane). Kept on the mirror as its swipe panes, so it is
   *  here whether or not swipes are on (Discord, Dec 16, 2026: a Mirror 1.1 owner wanted the button to cycle chosen panes with
   *  gestures off). Shown for any mirror that keeps the list (both generations). */
  _paneOrderCard(d) {
    const e = this._ent(d, 'swipe_between_panes');
    if (!e || !e.st || e.st.state === 'unavailable') return null;
    const card = h('div', { class: 'card', 'data-settings': 'pane-order' }, h('h3', { text: 'Pane order' }));
    const st = this._mirrorSt(d.id).status;
    const kept = st && st.presence && st.presence.settings && st.presence.settings.swipe_panes;
    const chosen = Array.isArray(kept) ? kept.slice() : (Array.isArray(e.st.attributes && e.st.attributes.panes) ? e.st.attributes.panes.slice() : []);
    const others = this._solo ? 'the bottom button' : (this._linuxKiosk ? 'the bottom button and ' : '') + 'the mirror’s Next pane and Previous pane buttons in Home Assistant';
    card.append(h('div', { class: 'hint', 'data-settings': 'pane-order-hint', text: e.st.state === 'on'
      ? 'Next and previous step through these panes: swipes, ' + others + '.'
      : 'Swipes are off (Gestures). Next and previous still step through these panes: ' + others + '.' }));
    card.append(this._paneList(d, null, 'swipe-panes', chosen, 'Empty means every pane, in the order of your pane list.',
      (list) => this._mirrorAct(d, { type: 'glass_panes/mirror/swipe_panes', panes: list }, 'Pane order saved')));
    return card;
  }

  /** An ordered list of panes with up, down and remove, and a picker to add one (swipe panes, up-and-down panes). */
  _paneList(d, title, key, chosen, emptyText, save) {
    const name = (id) => (this.state.panes.find((p) => p.id === id) || { name: id }).name;
    // title null: the card's own heading names the list (Pane order), so no second label
    const list = h('div', { 'data-settings': key }, title ? h('div', { class: 'name', style: 'margin-top:8px', text: title }) : null);
    if (!chosen.length) list.append(h('div', { class: 'hint', text: emptyText }));
    chosen.forEach((id, i) => {
      const move = (to) => { const l = chosen.slice(); l.splice(i, 1); l.splice(to, 0, id); save(l); };
      list.append(h('div', { class: 'row', style: 'gap:6px;align-items:center;margin:4px 0' },
        h('span', { class: 'grow', text: (i + 1) + '. ' + name(id) }),
        h('button', { class: 'btn sm ghost', 'aria-label': 'Move ' + name(id) + ' earlier', disabled: i === 0, onClick: () => move(i - 1) }, '↑'),
        h('button', { class: 'btn sm ghost', 'aria-label': 'Move ' + name(id) + ' later', disabled: i === chosen.length - 1, onClick: () => move(i + 1) }, '↓'),
        h('button', { class: 'btn sm ghost', 'aria-label': 'Remove ' + name(id), onClick: () => save(chosen.filter((x) => x !== id)) }, '✕')));
    });
    const rest = this.state.panes.filter((p) => !chosen.includes(p.id));
    if (rest.length && chosen.length < 30) {
      // starts on "Choose a pane…", so an empty list never looks as if a pane were already in it; Add pane waits for a choice
      const add = h('button', { class: 'btn sm', disabled: true, onClick: () => { if (pick.value) save(chosen.concat([pick.value])); } }, 'Add pane');
      const pick = h('select', { class: 'field', style: 'width:auto', 'aria-label': 'Pane to add to ' + (title || 'the pane order').toLowerCase(),
        onChange: () => { add.disabled = !pick.value; } },
        h('option', { value: '', selected: true, text: 'Choose a pane…' }), rest.map((p) => h('option', { value: p.id, text: p.name })));
      list.append(h('div', { class: 'row', style: 'gap:6px;margin-top:6px' }, pick, add));
    }
    return list;
  }

  /** Gesture setup (the mirror's gesture_setup capability). The mirror's own screen leads it; this only starts, stops or forgets it
   *  and shows how it is going, read back from the mirror's status (`gesture.setup`). Numbers only: no picture is ever kept. */
  _gestureSetup(d) {
    const st = this._mirrorSt(d.id).status;
    const box = h('div', { 'data-settings': 'gesture-setup', style: 'margin-top:12px' });
    const caps = st && st.kiosk && st.kiosk.capabilities;
    if (!st) { box.append(h('div', { class: 'hint', text: 'Reading the mirror…' })); return box; }
    if (Array.isArray(caps) && !caps.includes('gesture_setup')) {
      const linux = st.kiosk && st.kiosk.platform === 'linux';
      box.append(this._row('Set up gestures', h('span', { class: 'pill', text: linux ? 'Needs a newer kiosk' : 'Needs a newer app' }),
        'The mirror walks you through ten swipes each way.' + (linux ? ' Needs a later Linux kiosk.' : '')));
      return box;
    }
    const setup = (st.gesture && st.gesture.setup) || { state: 'idle', samples: 0, sessions: 0, last: null };
    const busy = this._mirrorSt(d.id).busy;
    const act = (action, done) => this._mirrorCall(d, { type: 'glass_panes/mirror/gesture_setup', action }).then((r) => {
      if (r && r.ok !== false) { if (done) this.toast(done); }
      return this._mirrorRefresh(d).then(() => { if (action === 'start') this._watchGestureSetup(d); });
    });
    const steps = { ready: 'Get ready', still: 'Stand still', arm_left: 'Arm swipes to your left', arm_right: 'Arm swipes to your right',
      hand_left: 'Hand flicks to your left', hand_right: 'Hand flicks to your right' };
    if (setup.state === 'running' && setup.manual) {
      box.append(this._row('Setting up on the mirror', h('div', { style: 'display:flex;gap:8px' },
        h('button', { class: 'btn sm primary', 'data-gesture-setup': 'open', onClick: () => this._gestureSetupScreen(d) }, 'Open setup'),
        h('button', { class: 'btn sm', 'data-gesture-setup': 'stop', disabled: busy, onClick: () => act('stop', 'Gesture setup stopped') }, 'Stop')),
        'A gesture setup is open on the mirror.'));
      return box;
    }
    if (setup.state === 'running') {
      const where = (setup.step_index && setup.steps ? 'Step ' + setup.step_index + ' of ' + setup.steps + ': ' : '') + (steps[setup.step] || 'Working');
      const count = setup.target ? ' · ' + (setup.count || 0) + ' of ' + setup.target : '';
      const left = typeof setup.seconds_left === 'number' ? ' · ' + setup.seconds_left + ' s left' : '';
      box.append(this._row('Setting up on the mirror', h('button', { class: 'btn sm', 'data-gesture-setup': 'stop', disabled: busy, onClick: () => act('stop', 'Gesture setup stopped') }, 'Stop'),
        where + count + left + '. Follow the mirror’s screen.'));
      this._watchGestureSetup(d);
      return box;
    }
    // one sweep at a time: Mirror app 1.1 (it came with gesture_zone) and every Linux kiosk that has gesture setup
    if (!Array.isArray(caps) || caps.includes('gesture_zone') || this._isLinux(d)) {
      box.append(this._row('Set up gestures', h('button', { class: 'btn sm primary', 'data-gesture-setup': 'open', disabled: busy, onClick: () => this._gestureSetupScreen(d) }, 'Set up gestures…'),
        'Teach the mirror your swipe, one sweep at a time. Left and right are needed; up and down are optional.'));
    } else
    box.append(this._row('Set up gestures', h('button', { class: 'btn sm primary', 'data-gesture-setup': 'start', disabled: busy, onClick: () => act('start', 'Look at the mirror') }, 'Start on the mirror'),
      'Stand in front of the mirror and press Start. It takes about two minutes. Others in your home can run it too.'));
    const last = setup.last;
    const lines = [];
    if (setup.state === 'stopped') lines.push('The last setup was stopped, so nothing was saved.');
    else if (last && last.ok) lines.push('Last setup: caught ' + (last.caught_arm || 0) + ' of ' + (last.arms || 0) + ' arm swipes' +
      (last.hands ? ' and ' + (last.caught_hand || 0) + ' of ' + last.hands + ' hand flicks' : '') + '.');
    else if (last && !last.ok) lines.push('The last setup didn’t finish: ' + (last.problem || 'not enough swipes were seen') + '. Nothing changed.');
    if (setup.samples) lines.push('Learned from ' + setup.sessions + (setup.sessions === 1 ? ' setup' : ' setups') + ', ' + setup.samples + ' swipes.');
    if (lines.length || setup.samples) {
      box.append(h('div', { class: 'hint', 'data-settings': 'gesture-setup-result', style: 'margin-top:6px' }, ...lines.map((t) => h('div', { text: t })),
        setup.samples ? h('button', { class: 'btn sm ghost', style: 'margin-top:6px', 'data-gesture-setup': 'forget', disabled: busy,
          onClick: () => { if (confirm('Forget your gesture setup? Swipes go back to the defaults.')) act('forget', 'Gesture setup forgotten'); } }, 'Forget setup') : null));
    }
    return box;
  }

  /**
   * Set up gestures, one sweep at a time (Mirror app 1.1): its own screen. It starts the setup on the mirror, then follows it: the
   * person picks a gesture here, stands still, makes one sweep at the mirror, and keeps it or does it again, here or with a hand
   * raised to their head. Nothing is learned from a sweep that was not kept. Finish fits what was kept and saves it on the mirror.
   */
  _gestureSetupScreen(d) {
    const st = this._mirrorSt(d.id);
    if (st.setupOpen) return;
    st.setupOpen = true;
    const linux = this._isLinux(d);       // no body-outline model there: no stick figure, no hand to the head, no areas to mark
    const names = { arm_left: 'Arm swipe to your left', arm_right: 'Arm swipe to your right', up: 'Swipe up', down: 'Swipe down' };
    const MIN = 6;
    const body = h('div', { 'data-gesture-setup': 'body' });
    const modal = h('div', { class: 'modal', 'data-gesture-setup': 'screen' }, h('div', { class: 'dialog' }, h('h2', { text: 'Set up gestures' }), body));
    let setup = { state: 'idle' }, busy = false, open = true, error = '';
    const call = async (action) => {
      busy = true; draw();
      let r;
      try { r = await this.ws({ type: 'glass_panes/mirror/gesture_setup', display_id: d.id, action }); }
      catch (e) { r = { ok: false, error: (e && (e.message || e.error)) || String(e) }; }
      busy = false;
      error = r && r.ok === false && !/already running/.test(r.error || '') ? (r.error || 'The mirror did not accept that.') : '';
      if (r && r.setup) setup = r.setup;
      draw();
      return r;
    };
    const close = async (stop) => {
      open = false; st.setupOpen = false; modal.remove();
      if (stop && setup.state === 'running') { try { await this.ws({ type: 'glass_panes/mirror/gesture_setup', display_id: d.id, action: 'stop' }); } catch (e) { /* the card shows it */ } }
      this._mirrorRefresh(d);
    };
    const follow = async () => {
      while (open && this.isConnected) {
        await new Promise((r) => setTimeout(r, 700));
        if (!open) return;
        if (busy) continue;
        try {
          const r = await this.ws({ type: 'glass_panes/mirror/gesture_setup', display_id: d.id, action: 'status' });
          if (r && r.setup && !busy) { setup = r.setup; draw(); }
        } catch (e) { /* a missed read: the next one comes in a moment */ }
        if (setup.state !== 'running') return;
      }
    };
    const draw = () => {
      const kids = [];
      if (error) kids.push(h('div', { class: 'warnbox', text: error }));
      if (setup.state === 'running' && setup.place) {
        // where to stand, or an edge the person marks by standing at it
        const spots = { spot: ['Stand where you usually stand', 'The mirror tells you how to stand until it is a good spot to teach from.'],
          swipe_left: ['Swipe area: your left edge', 'Step to your left as far as swipes should still work.'],
          swipe_right: ['Swipe area: your right edge', 'Step to your right as far as swipes should still work.'],
          swipe_far: ['Swipe area: the back', 'Step back as far as swipes should still work.'],
          presence_left: ['Presence: your left edge', 'Step to your left as far as the mirror should still notice you.'],
          presence_right: ['Presence: your right edge', 'Step to your right as far as the mirror should still notice you.'] };
        const hints = { not_seen: 'The mirror can’t see your shoulders.', step_back: 'Step back a little.', step_closer: 'Step closer.',
          towards_picture_left: 'Move sideways, as the mirror says.', towards_picture_right: 'Move sideways, as the mirror says.', good: 'This is a good spot.' };
        const [title, what] = spots[setup.place];
        const isSpot = setup.place === 'spot';
        kids.push(h('p', { 'data-gesture-setup': 'place', style: 'font-size:18px;font-weight:600;margin:10px 0 4px', text: title }));
        kids.push(h('div', { class: 'hint', text: what + ' ' + (isSpot ? (hints[setup.place_hint] || '') : (setup.place_hint === 'not_seen' ? hints.not_seen : 'The mirror has you.')) }));
        kids.push(h('div', { class: 'row', style: 'margin:14px 0;gap:8px' },
          h('button', { class: 'btn primary', 'data-gesture-setup': 'mark', disabled: busy || setup.place_hint === 'not_seen', onClick: () => call('mark') }, isSpot ? 'Next' : 'Mark here'),
          h('button', { class: 'btn', 'data-gesture-setup': 'skip', disabled: busy, onClick: () => call('skip') }, 'Skip')));
        kids.push(h('div', { class: 'hint', text: 'Or raise a hand to your head at the mirror.' }));
        kids.push(h('div', { class: 'row', style: 'margin-top:16px' }, h('button', { class: 'btn', 'data-gesture-setup': 'cancel', disabled: busy, onClick: () => close(true) }, 'Cancel')));
      } else if (setup.state === 'running') {
        const c = setup.counts || {};
        const phase = setup.phase;
        const caught = setup.caught;
        const line = phase === 'settle' ? 'Stand still…'
          : phase === 'go' ? 'Go: make one sweep, then let your arm come back.'
          : phase === 'caught' ? 'Caught' + (caught && typeof caught.travel === 'number' ? ': ' + Math.round(caught.travel / 10) + ' % of the view in ' + ((caught.ms || 0) / 1000).toFixed(1) + ' s' : '') + '. Keep it?'
          : (Object.values(c).some((n) => n > 0) ? 'Pick another gesture, or finish.' : 'Stand in front of the mirror and pick a gesture.');
        kids.push(h('p', { 'data-gesture-setup': 'phase', style: 'font-size:18px;font-weight:600;margin:10px 0 4px', text: line }));
        kids.push(h('div', { class: 'hint', text: linux ? 'Follow the mirror’s screen, and keep or redo each sweep here.'
          : setup.person_seen === false ? 'The mirror can’t see you yet. Stand where you usually stand; it draws you as a stick figure when it can.'
          : 'Follow the mirror’s screen. To keep a sweep without touching this, raise a hand to your head.' }));
        kids.push(h('div', { class: 'row', style: 'margin:12px 0;gap:8px' },
          h('button', { class: 'btn primary', 'data-gesture-setup': 'keep', disabled: busy || phase !== 'caught', onClick: () => call('keep') }, 'Keep'),
          h('button', { class: 'btn', 'data-gesture-setup': 'redo', disabled: busy || (phase !== 'caught' && phase !== 'go'), onClick: () => call('redo') }, 'Redo')));
        for (const [id, label] of Object.entries(names)) {
          const n = c[id] || 0;
          const now = setup.step === id && phase !== 'pick';
          const note = n + ' of ' + (setup.target || 10) + (id.startsWith('arm_') ? (n < MIN ? ' · needs ' + MIN : '') : ' · optional');
          kids.push(h('div', { class: 'row', 'data-gesture': id, style: 'justify-content:space-between;gap:8px;padding:6px 0;border-top:1px solid var(--ui-line)' },
            h('div', {}, h('div', { style: now ? 'font-weight:650' : '', text: label + (now ? ' · now' : '') }), h('div', { class: 'hint', text: note })),
            h('button', { class: 'btn sm' + (now ? '' : ' ghost'), disabled: busy || now, onClick: () => call('step:' + id) }, now ? 'Teaching' : (n ? 'Teach more' : 'Teach'))));
        }
        const marked = setup.marked || [];
        const done = (ids) => ids.every((id) => marked.includes(id));
        if (!linux) kids.push(h('div', { class: 'row', 'data-gesture-setup': 'areas', style: 'justify-content:space-between;gap:8px;padding:10px 0 4px;border-top:1px solid var(--ui-line);flex-wrap:wrap' },
          h('div', {}, h('div', { text: 'Where it should work' }), h('div', { class: 'hint', text: 'Stand at the edges to mark them. Swipes: both sides and the back. Presence: both sides.' })),
          h('div', { style: 'display:flex;gap:8px;flex-wrap:wrap' },
            h('button', { class: 'btn sm ghost', disabled: busy, onClick: () => call('place:spot') }, 'Check where I stand'),
            h('button', { class: 'btn sm ghost', disabled: busy, onClick: () => call('place:swipe_left') }, done(['swipe_left', 'swipe_right']) ? 'Swipe area ✓' : 'Mark swipe area'),
            h('button', { class: 'btn sm ghost', disabled: busy, onClick: () => call('place:presence_left') }, done(['presence_left', 'presence_right']) ? 'Presence area ✓' : 'Mark presence area'))));
        const ready = (c.arm_left || 0) >= MIN && (c.arm_right || 0) >= MIN;
        kids.push(h('div', { class: 'row', style: 'margin-top:16px;gap:8px' },
          h('button', { class: 'btn primary', 'data-gesture-setup': 'finish', disabled: busy || !ready, onClick: () => call('finish') }, 'Finish and save'),
          h('button', { class: 'btn', 'data-gesture-setup': 'cancel', disabled: busy, onClick: () => close(true) }, 'Cancel')));
        if (!ready) kids.push(h('div', { class: 'hint', style: 'margin-top:6px', text: 'Finish needs at least ' + MIN + ' kept swipes to your left and ' + MIN + ' to your right. Ten of each is better.' }));
        if (setup.redone || setup.missed) kids.push(h('div', { class: 'hint', style: 'margin-top:6px', text: 'Done again: ' + (setup.redone || 0) + '. Nothing caught: ' + (setup.missed || 0) + '.' }));
      } else if (setup.state === 'done' || setup.state === 'failed') {
        const last = setup.last || {};
        if (setup.state === 'done') {
          const used = last.used || {};
          const parts = Object.entries(names).filter(([id]) => used[id]).map(([id, label]) => label.toLowerCase() + ' ' + used[id]);
          kids.push(h('p', { 'data-gesture-setup': 'result', text: 'Saved on the mirror. Learned from: ' + (parts.join(', ') || 'your swipes') + '.' }));
          if (!linux) kids.push(h('div', { class: 'hint', text: last.shoulders ? 'It also measured where you stand, so swipes count only with someone standing about there.' : 'It could not measure where you stand (too dim, or your shoulders were out of view), so that check is unchanged.' }));
        } else kids.push(h('div', { class: 'warnbox', 'data-gesture-setup': 'result', text: (last.problem || 'Not enough swipes were kept') + '. Nothing changed.' }));
        kids.push(h('div', { class: 'row', style: 'margin-top:16px;gap:8px' },
          h('button', { class: 'btn primary', onClick: () => close(false) }, 'Done'),
          h('button', { class: 'btn', disabled: busy, onClick: async () => { await call('start'); follow(); } }, 'Start again')));
      } else if (setup.state === 'stopped') {
        kids.push(h('p', { text: 'The setup was stopped. Nothing was saved.' }));
        kids.push(h('div', { class: 'row', style: 'margin-top:16px;gap:8px' }, h('button', { class: 'btn primary', onClick: () => close(false) }, 'Close'),
          h('button', { class: 'btn', disabled: busy, onClick: async () => { await call('start'); follow(); } }, 'Start again')));
      } else {
        kids.push(h('p', { text: busy ? 'Starting on the mirror…' : 'The mirror has not started the setup.' }));
        kids.push(h('div', { class: 'row', style: 'margin-top:16px' }, h('button', { class: 'btn', onClick: () => close(false) }, 'Close')));
      }
      body.replaceChildren(...kids);
    };
    this.shadowRoot.querySelector('.app').append(modal);       // the top level, so it also shows over the mirror page
    draw();
    call('start').then(follow);
  }

  /** While a gesture setup runs, read the mirror's status every 2 s (for up to 6 minutes) so the card follows the steps. */
  async _watchGestureSetup(d) {
    const st = this._mirrorSt(d.id);
    if (st.watchingSetup) return;
    st.watchingSetup = true;
    try {
      for (let i = 0; i < 180; i++) {
        await new Promise((r) => setTimeout(r, 2000));
        if (!this.isConnected || !this.state.displays.some((x) => x.id === d.id)) return;
        await this._mirrorRefresh(d);
        const s = st.status && st.status.gesture && st.status.gesture.setup;
        if (!s || s.state !== 'running') return;
      }
    } finally { st.watchingSetup = false; }
  }

  _swipeTuning(d) {
    const st = this._mirrorSt(d.id).status;
    const caps = st && st.kiosk && st.kiosk.capabilities;
    const box = h('div', { 'data-settings': 'swipe-tuning' });
    if (Array.isArray(caps) && !caps.includes('gesture_tuning')) {
      box.append(this._needApp('Swipe tuning', 'Mirror app 1.0.0'));
      return box;
    }
    const g = st && st.gesture;
    const t = g && g.tuning;
    if (!t) {
      box.append(h('div', { class: 'hint', text: st ? 'The mirror hasn’t said how its swipes are tuned yet.' : 'Reading the mirror…' }));
      return box;
    }
    const busy = this._mirrorSt(d.id).busy;
    const tune = (v, done) => this._mirrorAct(d, { type: 'glass_panes/mirror/gesture_tune', ...v }, done);
    const flag = (key, label, hint) => {
      const sw = h('input', { type: 'checkbox', class: 'switch', checked: !!t[key], disabled: busy, 'aria-label': label, 'data-tune': key,
        onChange: () => tune({ [key]: sw.checked }, label + (sw.checked ? ' on' : ' off')) });
      return this._row(label, sw, hint);
    };
    const words = { low: 'Low', normal: 'Normal', high: 'High' };
    const sens = h('select', { class: 'field', style: 'width:auto', 'aria-label': 'Swipe sensitivity', 'data-tune': 'sensitivity', disabled: busy,
      onChange: () => tune({ sensitivity: sens.value }, 'Swipe sensitivity ' + words[sens.value].toLowerCase()) },
      Object.entries(words).map(([v, w]) => h('option', { value: v, selected: t.sensitivity === v, text: w })));
    box.append(this._row('Swipe sensitivity', sens, 'Turn it up if swipes are missed, down if panes change by themselves.'));
    box.append(flag('arms', 'Arm swipes', 'A sweep of the whole arm across your body.'));
    // hand flicks went with Mirror app 1.1 (major movements only); an older app still has them
    if (Array.isArray(caps) && !caps.includes('gesture_zone')) box.append(flag('hands', 'Hand swipes', 'A quick flick of the hand at chest height.'));
    this._swipeZone(d, box, t, caps, busy, tune, flag);
    const turns = { 0: '0°', 90: '90°', 180: '180°', 270: '270°' };
    const rot = h('select', { class: 'field', style: 'width:auto', 'aria-label': 'Camera turned', 'data-tune': 'rotation', disabled: busy,
      onChange: () => tune({ rotation: Number(rot.value) }, 'Camera turn saved') },
      Object.entries(turns).map(([v, w]) => h('option', { value: v, selected: t.rotation === Number(v), text: w })));
    box.append(this._row('Camera turned', rot, 'Change only if swipes never come or count as up and down. 270° is right for the tested unit.'));
    box.append(flag('mirrored', 'Camera picture is flipped', 'Switch this if every swipe goes the wrong way.'));
    return box;
  }

  _swipeZone(d, box, t, caps, busy, tune, flag) {
    if (Array.isArray(caps) && !caps.includes('gesture_zone')) {
      box.append(this._needApp('Gesture zone, swipes up and down', 'Mirror app 1.1.0'));
      return;
    }
    const pick = (key, label, hint, words, value, send) => {
      const el = h('select', { class: 'field', style: 'width:auto', 'aria-label': label, 'data-tune': key, disabled: busy,
        onChange: () => tune({ [key]: send(el.value) }, label + ': ' + words[el.value].toLowerCase()) },
        Object.entries(words).map(([v, w]) => h('option', { value: v, selected: String(value) === v, text: w })));
      box.append(this._row(label, el, hint));
    };
    pick('band', 'Gesture zone', t.band_lo != null || t.band_hi != null ? 'Marked in Set up gestures. Picking a width replaces it.' : 'Narrower ignores people passing at the sides.',
      { 50: 'Narrow', 65: 'Medium', 80: 'Wide', 100: 'Whole view' }, [50, 65, 80, 100].reduce((a, b) => (Math.abs(b - t.band) < Math.abs(a - t.band) ? b : a)), Number);
    box.append(flag('close_only', 'Close to the mirror only', 'Ignores small flicks from across the room, which are often false.'));
    box.append(flag('pose_check', 'Check someone is standing there', t.pose_shoulders
      ? 'A swipe counts only when someone has stood still in front of the mirror for about a second. Skipped in a dim room.'
      : 'Ignores swipes unless someone stands in front of the mirror. Run Set up gestures to measure where you stand.'));
    pick('up_down', 'Swipes up and down', 'Tell Home Assistant fires a Gesture event for automations. Change pane: up for next, down for previous.',
      { off: 'Off', event: 'Tell Home Assistant', panes: 'Change pane', both: 'Both' }, t.up_down || 'off', String);
    if (t.up_down === 'panes' || t.up_down === 'both') {
      box.append(this._paneList(d, 'Up and down panes', 'up-down-panes', (t.up_down_panes || []).slice(), 'Pick the panes, in order.',
        (list) => tune({ up_down_panes: list }, 'Up and down panes saved')));
    }
    pick('transition', 'Pane change', 'Video, camera and dashboard panes always change at once.',
      { slide: 'Slide', fade: 'Fade', none: 'At once' }, t.transition || 'slide', String);
    box.append(flag('arrows', 'Swipe arrow', 'An arrow shows for a moment when a swipe is taken.'));
  }

  /** What the camera made of the sweeps it saw since the mirror app started: swipes, and near misses by reason. Numbers only. */
  _swipeReadout(g) {
    const n = (v) => (typeof v === 'number' ? v : 0);
    const reasons = [['short', 'too short'], ['slow', 'too slow'], ['few_looks', 'too quick to see'], ['arm_back', 'the arm coming back'],
      ['same_sweep', 'the same sweep twice'], ['body', 'a whole body walking by'], ['moving', 'already moving'],
      ['kept_going', 'kept walking'], ['came_in', 'came into view'], ['walked_out', 'walked out of view'], ['still_moving', 'never went still'],
      ['outside', 'outside the zone'], ['far', 'too far away'], ['diagonal', 'a diagonal']];
    const near = g.near_misses || {};
    const hand = near.hand || {};
    const ud = near.up_down || {};
    const missed = reasons.map(([k, w]) => [w, n(near[k]) + n(hand[k]) + n(ud[k])]).filter(([, c]) => c > 0);
    if (n(near.too_early)) missed.push(['before it had noticed you', n(near.too_early)]);
    const last = g.last ? (g.last === 'next' ? 'the next pane' : 'the pane before') + (typeof g.seconds_since_swipe === 'number' ? ', ' + this._ago(g.seconds_since_swipe) : '') : 'none yet';
    const rows = h('div', { class: 'hint', 'data-settings': 'swipe-readout', style: 'margin-top:8px' },
      h('div', { text: 'Swipes: ' + n(g.swipes) + (n(g.hand_swipes) ? ' (' + n(g.hand_swipes) + ' by hand)' : '') + '. Last: ' + last + '.' }),
      h('div', { text: missed.length ? 'Not counted: ' + missed.map(([w, c]) => c + ' ' + w).join(', ') + '.' : 'Nothing missed so far.' }),
      ...(g.pose && (n(g.pose.passed) + n(g.pose.no_person) + n(g.pose.too_far) + n(g.pose.off_centre) + n(g.pose.not_armed) + n(g.pose.torso_moved) + n(g.pose.dim)) ? [h('div', { 'data-settings': 'pose-readout',
        text: 'Standing check: ' + n(g.pose.passed) + ' passed, ' + n(g.pose.no_person) + ' nobody found, ' + n(g.pose.too_far) + ' too far or side-on, ' + n(g.pose.off_centre) + ' off to the side, ' + n(g.pose.not_armed) + ' not standing still first, ' + n(g.pose.torso_moved) + ' the body moved, ' + n(g.pose.dim) + ' skipped (too dim).' })] : []),
      h('div', { text: 'Since the mirror app started.' }));
    return rows;
  }

  _ago(s) {
    if (s < 60) return s + ' s ago';
    if (s < 3600) return Math.round(s / 60) + ' min ago';
    return Math.round(s / 3600) + ' h ago';
  }

  /** Diagnostics: read-only facts, counters, the raw presence numbers, memory tools and the app update. Closed until opened. */
  _diagnosticsCard(d) {
    const m = this._mirrorSt(d.id);
    const box = h('div', { 'data-settings': 'diagnostics-rows' });
    const rows = [['page_loaded', 'Page loaded'], ['memory_available', 'Memory available'], ['app_memory', 'Mirror app memory'],
      ['app_uptime', 'Mirror app running for'], ['app_version', 'Mirror app version'], ['clock_behind', 'Clock behind Home Assistant']];
    rows.forEach(([n, label]) => {
      const e = this._ent(d, n);
      if (!e) return;
      const s = e.st;
      let v = s ? s.state : 'unknown';
      if (s && n === 'page_loaded') v = s.state === 'on' ? 'yes' : s.state === 'off' ? 'no' : s.state;
      else if (s && s.attributes.unit_of_measurement && !isNaN(Number(s.state))) v = Math.round(Number(s.state) * 10) / 10 + ' ' + s.attributes.unit_of_measurement;
      box.append(this._row(label, h('span', { class: 'hint', text: v })));
    });
    const update = this._appUpdateRow(d);
    if (update) box.append(update);                 // append(null) would write the word "null"
    const g = m.status && m.status.gesture;
    if (g) box.append(h('div', { class: 'name', style: 'margin-top:10px', text: 'Swipes' }), this._swipeReadout(g));
    box.append(this._mirrorSection(d));
    box.append(h('div', { class: 'row', style: 'margin-top:10px;gap:8px;flex-wrap:wrap' },
      h('button', { class: 'btn sm', 'data-settings': 'show-log', onClick: () => this._mirrorLogDialog(d) }, 'Show log…'),
      h('span', { class: 'hint', text: 'What the mirror did: browser boxes, low memory, blocked loads, restarts.' })));
    const reload = this._ent(d, 'reload_page');
    if (reload) {
      // the Reload page button entity (HA parity: the device page and automations press the same one); unavailable = mirror not reachable
      const off = !reload.st || reload.st.state === 'unavailable';
      box.append(h('div', { class: 'row', style: 'margin-top:8px;gap:8px;flex-wrap:wrap' },
        h('button', { class: 'btn sm', 'data-settings': 'reload-page', disabled: off,
          onClick: async (ev) => {
            const b = ev.currentTarget;
            b.disabled = true;
            try { await this._hass.callService('button', 'press', { entity_id: reload.id }); this.toast('The mirror is loading its page again'); }
            catch (e) { this.toast('Could not reload: ' + ((e && (e.message || e.error)) || String(e)), true); }
            finally { b.disabled = false; }
          } }, 'Reload page'),
        h('span', { class: 'hint', text: off ? 'The mirror can’t be reached right now.' : 'For a page that looks stuck or out of date. The mirror shows its current pane again.' })));
    }
    if (!this._solo) box.append(h('div', { class: 'hint', style: 'margin-top:8px', text: 'Also on the mirror’s device page, for automations.' }));
    return h('div', { class: 'card' },
      h('details', { class: 'fold', 'data-settings': 'diagnostics', style: 'margin-top:0;border-top:0', open: !!this.state.diagOpen || !!m.error, onToggle: (ev) => { this.state.diagOpen = ev.target.open; } },
        h('summary', { text: 'Diagnostics' }), box));
  }

  /** The Mirror app update entity: what is installed, what is newer, and Install when Home Assistant can install it. */
  _appUpdateRow(d) {
    const u = this._ent(d, 'app_update');
    if (!u || !u.st) return null;
    const a = u.st.attributes || {};
    const newer = u.st.state === 'on';
    const can = ((a.supported_features || 0) & 1) === 1;           // UpdateEntityFeature.INSTALL
    const busy = !!a.in_progress;
    return this._row('Mirror app update', newer && can
      ? h('button', { class: 'btn sm primary', 'data-settings': 'app-install', disabled: busy, onClick: () => this._svc('update', 'install', { entity_id: u.id }) }, busy ? 'Installing…' : 'Install ' + (a.latest_version || ''))
      : h('span', { class: 'hint', text: newer ? (a.latest_version || 'A newer version') + ' is out' : 'Up to date' }),
      (newer || this._solo) && a.release_summary ? a.release_summary : null);      // without Home Assistant the mirror also says here why it could not look or install
  }

  /**
   * Show log (issue #34): the mirror's diary for this run or the one before, newest last, filtered by kind, with Copy. Read through
   * Home Assistant (glass_panes/mirror/log, administrators only); the app never writes a login or key into it.
   */
  _mirrorLogDialog(d) {
    const v = { boot: 'current', kind: '', events: null, error: '', loading: false };
    const body = h('div', { 'data-log': 'body' });
    const kindSel = h('select', { class: 'field', 'data-log': 'kind', style: 'flex:1;min-width:200px', onChange: (ev) => { v.kind = ev.target.value; draw(); } });
    const bootSel = h('select', { class: 'field', 'data-log': 'boot', style: 'flex:1;min-width:200px', onChange: (ev) => { v.boot = ev.target.value; v.kind = ''; load(); } },
      h('option', { value: 'current', text: 'Since it last started' }), h('option', { value: 'previous', text: 'Before the last restart' }));
    const copy = h('button', { class: 'btn sm', 'data-log': 'copy', disabled: true, onClick: async () => {
      try { await navigator.clipboard.writeText(ops.logView(v.events, v.kind).text); copy.textContent = 'Copied'; } catch (e) { copy.textContent = 'Select the lines and copy them'; }
    } }, icon('copy'), 'Copy');
    const draw = () => {
      body.replaceChildren();
      copy.disabled = true;
      if (v.loading) { body.append(h('div', { class: 'hint', 'data-log': 'loading', text: 'Reading the log from ' + d.name + '…' })); return; }
      if (v.error) {
        body.append(h('div', { class: 'warnbox poor', role: 'alert', 'data-log': 'error' }, h('span', { text: 'Couldn’t read the log: ' + v.error })),
          h('button', { class: 'btn sm', style: 'margin-top:8px', onClick: load }, 'Try again'));
        return;
      }
      const view = ops.logView(v.events, v.kind);
      kindSel.replaceChildren(h('option', { value: '', text: 'Every kind (' + view.total + ')' }), ...view.kinds.map((k) => h('option', { value: k, selected: k === v.kind, text: k })));
      if (!view.rows.length) { body.append(h('div', { class: 'hint', 'data-log': 'empty', text: v.boot === 'previous' ? 'Nothing kept from before the last restart.' : 'Nothing in the log yet.' })); return; }
      copy.disabled = false;
      body.append(h('div', { class: 'hint', text: view.rows.length < view.total && !v.kind ? 'The last ' + view.rows.length + ' of ' + view.total + ' lines, newest at the bottom.' : 'Newest at the bottom.' }),
        h('div', { class: 'mono', 'data-log': 'rows', style: 'max-height:50vh;overflow:auto;font-size:12px;line-height:1.45;margin-top:6px;white-space:pre-wrap;word-break:break-word' },
          view.rows.map((r) => h('div', {}, h('span', { class: 'hint', text: r.when + '  ' }), h('b', { text: r.kind }), r.detail ? '  ' + r.detail : ''))));
      requestAnimationFrame(() => { const rows = body.querySelector('[data-log="rows"]'); if (rows) rows.scrollTop = rows.scrollHeight; });
    };
    const load = async () => {
      v.loading = true; v.error = ''; draw();
      const r = await this._mirrorCall(d, { type: 'glass_panes/mirror/log', boot: v.boot }, { quiet: true });
      v.loading = false;
      if (r && r.ok !== false) v.events = r.events || [];
      else v.error = (r && r.error) || this._mirrorSt(d.id).error || 'the mirror did not answer';
      draw();
    };
    const modal = h('div', { class: 'modal', 'data-log': 'dialog' }, h('div', { class: 'dialog', style: 'width:min(720px,100%)' },
      h('h2', { text: d.name + ': log' }),
      h('div', { class: 'row', style: 'gap:8px;flex-wrap:wrap;margin-top:8px' }, bootSel, kindSel),
      h('div', { style: 'margin-top:10px' }, body),
      h('div', { class: 'row', style: 'margin-top:14px;gap:8px;flex-wrap:wrap' }, copy,
        h('button', { class: 'btn sm', onClick: load }, 'Refresh'),
        h('button', { class: 'btn', style: 'margin-left:auto', text: 'Close', onClick: () => modal.remove() }))));
    this.shadowRoot.querySelector('.app').append(modal);
    load();
  }

  _mirrorMeasureDialog(d) {
    const st = this._mirrorSt(d.id);
    const modal = h('div', { class: 'modal' }, h('div', { class: 'dialog' },
      h('h2', { text: 'Measure what presence costs?' }),
      h('div', { class: 'warnbox', text: 'Turns presence off on ' + d.name + ' for about 20 seconds to measure its memory use, then back on.' }),
      h('p', { text: 'Turns presence back on afterwards, even if something goes wrong.' }),
      h('div', { class: 'row', style: 'margin-top:16px' },
        h('button', { class: 'btn primary', 'data-mirror': 'confirm-measure', onClick: async () => {
          modal.remove(); st.measuring = true; st.result = null; this._renderRail(true);
          const r = await this._mirrorCall(d, { type: 'glass_panes/mirror/measure', confirm: true });
          st.measuring = false;
          if (r && r.ok) { st.result = r; this.toast('Measured'); }
          await this._mirrorRefresh(d);
        } }, 'Yes, measure'),
        h('button', { class: 'btn', text: 'Cancel', onClick: () => modal.remove() }))));
    this.shadowRoot.querySelector('.app').append(modal);       // the top level, so it also shows over the mirror page
  }

  async _setDisplayPane(id, pane) {
    // through the mirror's select entity when it has one, so Home Assistant and its automations see the same change
    const d = this.state.displays.find((x) => x.id === id);
    const p = this.state.panes.find((x) => x.id === pane);
    try {
      if (d && d.entity_id && this._hass && this._hass.states[d.entity_id]) await this._hass.callService('select', 'select_option', { entity_id: d.entity_id, option: pane });
      else await this.ws({ type: 'glass_panes/displays/save', display: { id, pane } });
      this.toast((d ? d.name : 'The mirror') + ' now shows ' + (p ? p.name : pane) + '.');
    } catch (e) { this.fail(e); }
    await this._reload();
  }

  /**
   * Pair a mirror from the code on its screen (app 0.12.0+). Home Assistant makes the display's login and sends it to the mirror
   * itself, so nobody copies a token. The builder only carries the six digits, the mirror's address and the address of Home Assistant
   * that the MIRROR can reach (an internal http address, not the browser's cloud address).
   */
  _pairBox(d) {
    const open = this.state.pairing === d.id;
    if (!open) {
      return h('div', { style: 'margin-top:10px' },
        h('button', { class: 'btn sm', 'data-field': 'pair-open', onClick: () => { this.state.pairing = d.id; this._renderRail(true); } }, d.has_mirror ? 'Pair again…' : 'Pair with a code…'),
        d.has_mirror ? null : h('div', { class: 'hint', style: 'margin-top:6px', text: 'A mirror that is not set up shows a six-digit code and its address on its screen.' }));
    }
    const cfg = this._hass.config || {};
    let base = cfg.internal_url || location.origin;
    const code = h('input', { class: 'field', 'data-field': 'pair-code', type: 'text', inputmode: 'numeric', maxlength: 7, placeholder: '482 913', autocomplete: 'off' });
    const mirror = h('input', { class: 'field', 'data-field': 'pair-mirror', type: 'text', maxlength: 100, autocomplete: 'off', spellcheck: 'false',
      placeholder: d.has_mirror ? 'Same as now' : 'As shown, e.g. mirror.local' });
    const go = h('button', { class: 'btn sm primary', 'data-field': 'pair-go', onClick: async () => {
      go.disabled = true;
      try {
        await this.ws({ type: 'glass_panes/mirror/pair', display_id: d.id, endpoint: mirror.value.trim(), code: code.value.trim(), base_url: base.trim() });
        this.state.pairing = null;
        this.toast('Paired. Waiting for it to load its page…');
        await this._reload();
        this._watchPairing(d.id);
      } catch (e) { this.fail(e); go.disabled = false; }
    } }, 'Pair');
    return h('div', { class: 'rulecard', style: 'margin-top:10px', 'data-pair': d.id },
      d.has_mirror ? this._showCodeRow(d) : null,
      h('label', { class: 'lbl', text: 'The code on the mirror' }), code,
      h('label', { class: 'lbl', text: d.has_mirror ? 'The address under the code (only if it changed)' : 'The address under the code' }), mirror,
      this._haAddressField(base, (ev) => { base = ev.target.value; }, 'pair-base'),
      h('div', { class: 'row', style: 'margin-top:8px' }, go, h('button', { class: 'btn sm ghost', onClick: () => { this.state.pairing = null; this._renderRail(true); } }, 'Cancel')),
      h('div', { class: 'hint', text: 'Home Assistant sends the mirror its login over your home network. You never see it.' }));
  }

  /**
   * Pair again without a cable (the mirror's pair_again capability): Home Assistant, which holds the mirror's key, asks it to show a
   * new code. Every state: still reading the mirror, can't reach it, an older app or kiosk (the cable or SSH way), and ready.
   */
  _showCodeRow(d) {
    const m = this._mirrorSt(d.id);
    const st = m.status;
    if (!st && !m.requested) { m.requested = true; this._mirrorRefresh(d); }
    const caps = st && st.kiosk && st.kiosk.capabilities;
    const linux = this._isLinux(d);
    const can = Array.isArray(caps) && caps.includes('pair_again');
    const btn = h('button', { class: 'btn sm', 'data-field': 'pair-show', disabled: !can, onClick: async () => {
      btn.disabled = true;
      try {
        await this.ws({ type: 'glass_panes/mirror/show_code', display_id: d.id });
        this.toast('The mirror shows a new code in a few seconds.');
      } catch (e) { this.fail(e); }
      btn.disabled = false;
    } }, 'Show a code on the mirror');
    const offline = !st && !!m.error;
    let hint;
    if (offline) hint = 'Home Assistant can’t reach the mirror right now (' + m.error + '), so it can’t ask for a code. If the mirror shows one, type it below.';
    else if (!st) hint = 'Asking the mirror…';
    else if (!can) {
      this._need(linux ? LINUX_NEEDS : 'Mirror app 1.3.1');
      hint = linux ? 'Until then, over SSH: sudo glass-panes set pairing on, then restart it.'
        : 'Until then, with a cable: adb shell "am start -n com.nimrod.mirrorkiosk/.MainActivity --es pair 1"';
    } else hint = 'Then type the code below. The mirror keeps working until the new pairing replaces the old one.';
    return h('div', { style: 'margin-bottom:8px' },
      h('div', { class: 'row' }, btn, can ? null : h('span', { class: 'pill', 'data-show-code': offline ? 'offline' : !st ? 'checking' : 'needs', text: offline ? 'Offline' : !st ? 'Checking' : linux ? 'Not on this kiosk yet' : 'Needs a newer app' })),
      h('div', { class: 'hint', 'data-field': 'pair-show-hint', text: hint }));
  }

  /** The time zone of one display: type a place, or leave it empty to follow Home Assistant's own zone (so a daylight-saving change just works). */
  _displayZoneField(d) {
    const ha = d.ha_timezone || (this._hass.config && this._hass.config.time_zone) || '';
    const whose = this._solo ? 'the mirror’s own clock' : 'Home Assistant';
    let zones;
    try { zones = Intl.supportedValuesOf('timeZone'); } catch (e) { zones = ['America/New_York', 'America/Chicago', 'America/Denver', 'America/Los_Angeles', 'Europe/London', 'Europe/Paris', 'Asia/Tokyo', 'Australia/Sydney', 'UTC']; }
    const input = h('input', { class: 'field', type: 'text', list: 'gp-tzlist', 'data-display-zone': d.id, value: d.timezone || '', autocomplete: 'off', spellcheck: 'false',
      placeholder: ha ? 'Follows ' + whose + ' (' + ha + ')' : 'Follows ' + whose,
      onChange: () => this._setDisplayZone(d, input) });
    return h('div', {}, h('label', { class: 'lbl', text: 'Time zone' }), input,
      h('datalist', { id: 'gp-tzlist' }, zones.map((z) => h('option', { value: z }))),
      h('div', { class: 'hint', text: d.timezone ? 'This mirror keeps its own zone. Empty the box to follow ' + whose + (ha ? ' (' + ha + ')' : '') + '.'
        : 'Following ' + whose + (ha ? ' (' + ha + ')' : '') + ', so a daylight-saving change is picked up. Type a place to give this mirror its own.' }));
  }

  async _setDisplayZone(d, input) {
    const v = input.value.trim();
    if (v && !validZone(v)) { this.toast('“' + v + '” is not a time zone name. Try one like America/Chicago.', true); input.value = d.timezone || ''; return; }
    try { await this.ws({ type: 'glass_panes/displays/save', display: { id: d.id, timezone: v } }); this.toast(v ? 'Time zone set to ' + v : this._solo ? 'Following the mirror’s own clock' : 'Following Home Assistant’s time zone'); } catch (e) { this.fail(e); }
    await this._reload();
  }

  async _addDisplay(name, tz, withLink = false) {
    name = name.trim();
    if (!name) return;
    const display = { name };
    if (tz.trim()) display.timezone = tz.trim();
    let made = null;
    try { const r = await this.ws({ type: 'glass_panes/displays/save', display }); made = r.display; this.toast('Added ' + r.display.name); this.state.newDisplay = false; } catch (e) { this.fail(e); }
    await this._reload();
    if (made && withLink) await this._makeLogin(made, false);          // Add display > A tablet or a browser: the link comes next
  }

  // A display signs in as its own limited user with its own long-lived token. The token is made here, shown once, and kept nowhere.
  async _makeLogin(d, replacing) {
    if (replacing && !confirm('Make a new login for "' + d.name + '"? The old one stops working and the mirror must be set up again.')) return;
    try {
      const reply = await this.ws({ type: 'glass_panes/displays/login/create', display_id: d.id });
      await this._reload();
      this._showLoginDialog(d, reply);
    } catch (e) { this.fail(e); }
  }

  async _revokeLogin(d) {
    if (!confirm('Remove the login for "' + d.name + '"? The mirror asks to sign in until you set up a new one.')) return;
    try { await this.ws({ type: 'glass_panes/displays/login/revoke', display_id: d.id }); this.toast('Login removed'); await this._reload(); } catch (e) { this.fail(e); }
  }

  _showLoginDialog(d, reply) {
    const link = location.origin + PLAYER + '?display=' + encodeURIComponent(d.id) + '#t=' + reply.token;
    const copyButton = (text) => {
      const b = h('button', { class: 'btn sm', onClick: async () => { try { await navigator.clipboard.writeText(text); b.textContent = 'Copied'; } catch (e) { b.textContent = 'Select the text and copy it'; } } }, icon('copy'), 'Copy');
      return b;
    };
    const box = (text, rows) => h('textarea', { class: 'field mono', readonly: true, rows, onClick: (ev) => ev.target.select() }, text);
    const modal = h('div', { class: 'modal' }, h('div', { class: 'dialog' },
      h('h2', { text: 'Login for ' + d.name }),
      h('div', { class: 'warnbox', text: 'This is shown once. Anyone who has it can read your Home Assistant data, so treat it like a password.' }),
      h('label', { class: 'lbl', text: '1. Open this link on the mirror' }),
      box(link, 4), h('div', { style: 'margin-top:6px' }, copyButton(link)),
      h('div', { class: 'hint', style: 'margin-top:6px', text: 'Open it in the mirror’s browser. The mirror saves the login and clears it from the address.' }),
      h('label', { class: 'lbl', text: 'Or paste just the token on the display’s sign-in screen' }),
      box(reply.token, 3), h('div', { style: 'margin-top:6px' }, copyButton(reply.token)),
      h('label', { class: 'lbl', text: 'What this login is' }),
      h('div', { class: 'hint', text: 'An ordinary user called “' + reply.user + '”. It can read and control what any ordinary user can, can’t change settings, and signs in only from your home network. Remove it with Revoke.' }),
      h('label', { class: 'lbl', text: 'Prefer to make a token yourself?' }),
      h('ol', { class: 'steps' }, h('li', { text: 'In Home Assistant, click your name at the bottom of the sidebar.' }), h('li', { text: 'Open the Security tab, then Long-lived access tokens, then Create token.' }),
        h('li', { text: 'Copy it and paste it on the display’s sign-in screen.' })),
      h('div', { class: 'row', style: 'margin-top:16px' }, h('button', { class: 'btn primary', onClick: () => modal.remove() }, 'Done'))));
    this.shadowRoot.querySelector('.app').append(modal);       // the top level, so it also shows over the mirror page
  }

  // only the shown name changes: entity ids and the device's "Glass Panes <name>" id prefix were made from the first name and stay
  async _renameDisplay(d) {
    const name = (prompt('New name for "' + d.name + '"', d.name) || '').trim();
    if (!name || name === d.name) return;
    try { await this.ws({ type: 'glass_panes/displays/save', display: { id: d.id, name } }); this.toast('Renamed to ' + name); } catch (e) { this.fail(e); }
    await this._reload();
  }

  async _removeDisplay(d) {
    if (!confirm('Remove the mirror "' + d.name + '"? Its device and entities in Home Assistant go too. Panes are kept.')) return;
    try { await this.ws({ type: 'glass_panes/displays/delete', display_id: d.id }); this.toast('Removed ' + d.name); } catch (e) { this.fail(e); }
    await this._reload();
  }
}
