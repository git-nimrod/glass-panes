// Glass Panes rendering engine: turns a pane (its layout) plus its bindings into widgets inside a stage the pane's size.
//
// The player page and the sidebar builder both use this, so what you see in the builder is what the display shows.
// It knows nothing about where data comes from (a `client` with state/calendar/service/track is passed in) and nothing about
// Home Assistant addresses or tokens.

import { widgets } from './widgets.js';
import { applyTheme, paneBackground } from './themes.js';
import { deferrableIds, widgetShouldShow, conditionsOf, entitySlots, usesClock, usesPresence, clockOf, evaluateCondition, nextMinuteDelay, styledFor, STYLE_SLOT } from './conditions.js';
import { isSeparator, paneSize } from './util.js';

export const COLORS = { fg: 'var(--gp-fg)', dim: 'var(--gp-dim)', faint: 'var(--gp-faint)', accent: 'var(--gp-accent)', warn: 'var(--gp-warn)', good: 'var(--gp-good)', bad: 'var(--gp-bad)' };
export const FONTS = {
  inter: "'Inter', system-ui, sans-serif", outfit: "'Outfit', system-ui, sans-serif", jost: "'Jost', system-ui, sans-serif",
  'space-grotesk': "'Space Grotesk', system-ui, sans-serif", 'jetbrains-mono': "'JetBrains Mono', ui-monospace, monospace",
  'cormorant-garamond': "'Cormorant Garamond', Georgia, serif", 'playfair-display': "'Playfair Display', Georgia, serif",
  montserrat: "'Montserrat', system-ui, sans-serif", lora: "'Lora', Georgia, serif", 'dm-serif-display': "'DM Serif Display', Georgia, serif",
  galactic: "'GP Galactic', monospace", 'system-sans': 'system-ui, sans-serif', 'system-serif': "Georgia, 'Times New Roman', serif", 'system-mono': 'ui-monospace, Menlo, Consolas, monospace',
};
// A timer on the wall clock's boundaries (each second on the second), not from when the widget was drawn: clocks tick together
// and never drift. Each tick lands a few ms after the boundary. Returns the function that stops it.
export function alignedTimer(fn, ms, now = () => Date.now(), later = setTimeout, cancel = clearTimeout) {
  let id = null, stopped = false;
  const next = () => {
    if (stopped) return;
    id = later(() => { if (stopped) return; fn(); next(); }, ms - (now() % ms) + 15);
  };
  next();
  return () => { stopped = true; cancel(id); };
}

const LINE_HEIGHT = { clock: 1, date: 1.2, message: 1.25, entity_value: 1.1, text: 1.15 };

/** pane.motion.fade_s: how long a fade takes (0.6 to 2 s, 0.6 when left out). */
export function fadeSeconds(pane) {
  const s = Number(pane && pane.motion && pane.motion.fade_s);
  return Number.isFinite(s) && s > 0 ? Math.min(2, Math.max(0.6, s)) : 0.6;
}

export class PaneRenderer {
  /**
   * @param {object} o
   * @param {HTMLElement} o.stage      the element widgets are placed in (show() sizes it to the pane)
   * @param {object} o.client          data source: state(id), track(ids), calendar(id,start,end), service(domain,name,data)
   * @param {object} o.time            time helpers for the display's timezone (see util.makeTime)
   * @param {string} [o.assetBase]     where images and videos named in a pane live
   * @param {boolean} [o.kiosk]        inside the kiosk app: video is played natively through it
   * @param {string} [o.appUrl]        the kiosk app's control address
   * @param {boolean} [o.debug]        outline widgets whose content does not fit
   * @param {function} [o.onError]     called with (where, error)
   * @param {boolean} [o.defer]      build a widget that can wait (deferrableIds) only while its rule holds: the player, not the builder
   * @param {function} [o.pick]        (widget, slots) -> the data client that widget should use (the builder mixes demo and live data)
   */
  constructor(o) {
    this.stage = o.stage;
    this.client = o.client;
    this.time = o.time;
    this.assetBase = o.assetBase || '../assets/';
    this.kiosk = !!o.kiosk;
    this.appUrl = o.appUrl || 'http://127.0.0.1:8099';
    this.debug = !!o.debug;
    this.pick = o.pick || null;
    this.defer = !!o.defer;
    this.waits = new Set();
    this.pictures = null;            // the select's picture_revisions (setPictures)
    this.onError = o.onError || ((where, err) => console.error('[glass_panes]', where, err));
    this.mounted = [];
    this.watchers = new Map();
    this.resizer = null;
    this.layoutQueued = false;
    // "show when" rules (see conditions.js)
    this.entityStates = new Map();   // entity id -> its state, or null when it does not exist; missing = not fetched yet
    this.slotsFor = {};              // widget id -> its bindings, where the entities of entity conditions are found
    this.ruleFns = [];               // [entity id, fn] watchers to undo in clear()
    this.ruleTimer = null;           // the once-a-minute check for time and day rules
    this.clockSig = '';
    this.force = new Map();          // preview only: widget id -> 'show' | 'hide', overrides the widget's rule; never saved
    this.generation = 0;             // bumped by clear() so a late answer for an old pane is ignored
    this.presenceEntity = null;      // the display's Someone there sensor (presence conditions)
    this.updateStyle = 'live';
  }

  /** live | calm (redraw at most every 10 s) | still (once a minute, animations paused) */
  setUpdateStyle(style) {
    this.updateStyle = ['live', 'calm', 'still'].includes(style) ? style : 'live';
    this.stage.classList.toggle('gp-still', this.updateStyle === 'still');
  }

  _redrawWait() {
    return this.updateStyle === 'still' ? 60000 : this.updateStyle === 'calm' ? 10000 : 250;
  }

  // ---------------------------------------------------------------- showing a pane

  /** Draw a pane. `slotsFor` maps widget id -> its entity bindings ({slot: entity | [entities] | [rules]}). */
  show(pane, slotsFor = {}) {
    this.clear();
    this.size = paneSize(pane);
    this.stage.style.width = this.size.w + 'px';
    this.stage.style.height = this.size.h + 'px';
    this.stage.classList.toggle('gp-wide', this.size.wide);
    this.stage.classList.add('gp-settling');      // no fades until the first layout has hidden what rules hide (#15)
    // a theme supplies the colours, and its background unless the pane keeps its own (own_background, true black on a mirror)
    applyTheme(this.stage, pane.theme);
    this.stage.style.background = paneBackground(pane);
    // pane.motion.widgets "fade": widgets switched by show-when rules fade instead of popping (player.css; off with reduced motion)
    this.stage.classList.toggle('gp-fade', !!(pane.motion && pane.motion.widgets === 'fade'));
    if (pane.motion && pane.motion.fade_s) this.stage.style.setProperty('--gp-fade-s', fadeSeconds(pane) + 's');
    else this.stage.style.removeProperty('--gp-fade-s');     // a pane without its own length adds nothing to the stage
    // pane.burn_in_saver: the pane wanders 6 px over 40 minutes (player.css); `translate` keeps the stage's scale.
    this.stage.classList.toggle('gp-pane-drift', pane.burn_in_saver === true);
    this.slotsFor = slotsFor;
    this.pane = pane;
    this.waits = this.defer ? deferrableIds(pane.widgets || [], pane.motion && pane.motion.widgets) : new Set();
    this.backdrop = this._mountBackdrop(pane);
    (pane.widgets || []).forEach((w) => this.mounted.push(this._mount(pane, w, slotsFor[w.id] || {}, this.waits.has(w.id))));
    this._startRules(pane);
    this.resizer = new ResizeObserver(() => this.scheduleLayout());
    this.mounted.forEach((inst) => { if (inst.spec.auto_height) this.resizer.observe(inst.root); });
    this.layout();
    void this.stage.offsetHeight;                 // hidden is now their starting look
    this.stage.classList.remove('gp-settling');
    if (document.fonts && document.fonts.ready) document.fonts.ready.then(() => this.scheduleLayout());
  }

  /** #65 glass_panes.refresh_picture: the select's picture_revisions (entity -> number). An image widget whose entity's number changed
   *  fetches its picture again. The first call only remembers them. */
  setPictures(revs) {
    const old = this.pictures;
    this.pictures = revs || {};
    if (old) Object.keys(this.pictures).forEach((id) => { if (old[id] !== this.pictures[id]) (this.watchers.get('picture:' + id) || []).forEach((fn) => fn()); });
  }

  /** Remove everything that is drawn and stop every timer and watcher. */
  clear() {
    (this.backdrop ? [this.backdrop, ...this.mounted] : this.mounted).forEach((inst) => { this._drop(inst); inst.root.remove(); });
    this.mounted = [];
    this.backdrop = null;
    if (this.resizer) { this.resizer.disconnect(); this.resizer = null; }
    this.generation++;
    clearTimeout(this.ruleTimer);
    this.ruleFns.forEach(([id, fn]) => { const set = this.watchers.get(id); if (set) set.delete(fn); });
    this.ruleFns = [];
    this.entityStates.clear();
  }

  /** The data source says an entity changed (null = everything may have, e.g. after a reconnect). */
  notify(entityId) {
    if (entityId === null || entityId === undefined) this.watchers.forEach((set) => set.forEach((fn) => fn()));
    else (this.watchers.get(entityId) || []).forEach((fn) => fn());
  }

  /** Stop a widget's timers, watchers and clean-ups (its root stays where it is). */
  _drop(inst) {
    inst.alive = false;
    inst.timers.forEach((t) => (typeof t === 'function' ? t() : clearInterval(t)));
    inst.fns.forEach(([id, fn]) => { const set = this.watchers.get(id); if (set) set.delete(fn); });
    inst.destroy.forEach((fn) => { try { fn(); } catch (e) { /* ignore */ } });
  }

  // ---------------------------------------------------------------- styling

  _applyStyle(node, type, st) {
    const s = node.style;
    s.fontFamily = FONTS[st.font] || (st.font ? "'gp-" + st.font + "', system-ui, sans-serif" : '');   // lookalike fonts: gp-<id> (fonts.css)
    s.fontSize = st.size ? st.size + 'px' : '';             // cleared when absent, so a style rule that stops matching puts the old look back
    s.fontWeight = st.weight || '';
    s.color = st.color ? (COLORS[st.color] || st.color) : '';
    s.opacity = st.opacity != null ? st.opacity : '';
    if (st.align) s.textAlign = st.align;
    node.dataset.align = st.align || 'left';   // lets the CSS line up lists, rows and flex layouts the same way
    if (st.italic) s.fontStyle = 'italic';
    if (st.uppercase) s.textTransform = 'uppercase';
    if (st.letter_spacing != null) s.letterSpacing = st.letter_spacing + 'px';
    s.lineHeight = st.line_height || LINE_HEIGHT[type] || 1.3;
    // also for lines with their own line height (.gp-headline)
    if (st.line_height) s.setProperty('--gp-line-height', String(st.line_height)); else s.removeProperty('--gp-line-height');
  }

  // ---------------------------------------------------------------- widget lifecycle

  _addWatcher(id, fn) {
    if (!this.watchers.has(id)) this.watchers.set(id, new Set());
    this.watchers.get(id).add(fn);
  }

  _mount(pane, w, slots, wait) {
    const root = document.createElement('div');
    root.className = 'gp-widget' + (usesPresence(w) ? ' gp-fade-one' : '');      // presence widgets always fade
    root.dataset.widget = w.id;
    const s = root.style;
    s.left = w.x + 'px'; s.top = w.y + 'px'; s.width = w.w + 'px'; s.height = w.h + 'px';
    if (w.z != null) s.zIndex = w.z;
    if (w.auto_height) s.height = 'auto';
    this._applyStyle(root, w.type, w.style || {});
    this.stage.appendChild(root);

    const self = this;
    const inst = { root, spec: w, timers: [], fns: [], destroy: [], alive: true, styleFns: [], waiting: !!wait };
    if (wait) return inst;                              // #64: an empty box until its rule holds (layout builds it)
    // live: after 250 ms of quiet; calm/still: at most once per window (a busy entity still gets redrawn)
    const debounced = (fn) => {
      let t = null;
      return () => {
        const wait = self._redrawWait();
        if (wait <= 250) { clearTimeout(t); t = setTimeout(fn, wait); return; }
        if (!t) t = setTimeout(() => { t = null; fn(); }, wait);
      };
    };
    const ctx = {
      root, data: this.pick ? this.pick(w, slots) : this.client, time: this.time, slots, opts: w.options || {}, style: w.style || {}, x: w.x, y: w.y, w: w.w, h: w.h, auto: !!w.auto_height, presence: () => self.presenceEntity,
      paneId: pane.id, widgetId: w.id, assetBase: this.assetBase, kiosk: this.kiosk, appUrl: this.appUrl,
      onDestroy: (fn) => inst.destroy.push(fn),
      onStyle: (fn) => inst.styleFns.push(fn),          // called with the style the widget wears now (its own plus a matching style rule)
      refresh(fn, ids, ms) {
        const run = () => { if (inst.alive) Promise.resolve().then(fn).catch((e) => self.onError(w.type + '/' + w.id, e)); };
        run();
        const onChange = debounced(run);
        (ids || []).filter(Boolean).forEach((id) => { self.client.track([id]); self._addWatcher(id, onChange); inst.fns.push([id, onChange]); });
        // a period that divides a minute (1 s, 5 s, 30 s, 1 min ...) ticks on the clock's own boundaries; longer ones just repeat
        if (ms) inst.timers.push(60000 % ms === 0 ? alignedTimer(run, ms) : setInterval(run, ms));
      },
      every(ms, fn) { ctx.refresh(fn, [], ms); },
      onPicture(id, fn) { const k = 'picture:' + id; self._addWatcher(k, fn); inst.fns.push([k, fn]); },     // setPictures
      alive: () => inst.alive,                          // false once the pane is cleared (a widget whose code loads later checks it)
      fail: (e) => self.onError(w.type + '/' + w.id, e),
    };
    const render = widgets[w.type] || (/^custom:/.test(w.type) && ((c) => import('./custom.js').then((m) => m.mount(c, w.type)).catch(c.fail)));   // a custom widget (custom.js)
    if (!render) { this.onError('unknown widget type', w.type); return inst; }
    try { render(ctx); } catch (e) { this.onError(w.type + '/' + w.id, e); }
    return inst;
  }

  /** pane.photo_background: a slideshow widget filling the stage (photos come shrunk, two held), drawn first, plus an optional veil.
   *  Not one of the pane's widgets: never laid out, selected or overflow-checked. Nothing loads when the pane has none. */
  _mountBackdrop(pane) {
    const bg = pane.photo_background;
    if (!bg || typeof bg !== 'object' || !bg.folder) return null;
    const size = paneSize(pane);
    const spec = { id: '', type: 'slideshow', x: 0, y: 0, w: size.w, h: size.h,
      options: { folder: bg.folder, photo: bg.photo || null, interval_s: bg.interval_s || 300, shuffle: bg.shuffle !== false, fade: bg.fade !== false, fit: 'cover' } };
    const inst = this._mount(pane, spec, {});
    inst.root.className = 'gp-backdrop';
    delete inst.root.dataset.widget;
    const dim = Math.min(Math.max(Number(bg.dim) || 0, 0), 0.8);
    if (dim) {
      const veil = document.createElement('div');
      veil.className = 'gp-backdrop-veil';
      veil.style.background = 'rgba(0,0,0,' + dim + ')';
      inst.root.appendChild(veil);
    }
    return inst;
  }

  // ---------------------------------------------------------------- "show when" rules
  // A widget may carry a rule (conditions.js). The engine only gathers the facts: the state of each entity a rule names, the clock,
  // and what the other widgets are showing. It asks again when an entity changes, when a widget's size changes (that goes through
  // layout) and once a minute for time rules. Nothing runs per frame.

  _entityOf(widgetId, slot) {
    let v = (this.slotsFor[widgetId] || {})[slot];
    if (Array.isArray(v)) v = v[0];
    if (v && typeof v === 'object') v = v.entity;
    return typeof v === 'string' ? v : null;
  }

  _startRules(pane) {
    const ids = new Set();
    let clock = false;
    (pane.widgets || []).forEach((w) => {
      entitySlots(w).forEach((slot) => { const id = this._entityOf(w.id, slot); if (id) ids.add(id); });
      if (w.style_rules && w.style_rules.length) { const id = this._entityOf(w.id, STYLE_SLOT); if (id) ids.add(id); }      // conditional formatting reads the entity too
      if (usesClock(w)) clock = true;
      if (usesPresence(w) && this.presenceEntity) ids.add(this.presenceEntity);
    });
    const gen = this.generation;
    ids.forEach((id) => {
      const load = () => {
        Promise.resolve(this.client.state(id)).then((s) => {
          if (gen !== this.generation) return;
          this.entityStates.set(id, s || null);
          this._restyleAll();
          this.scheduleLayout();
        }).catch(() => { /* keep the last known state */ });
      };
      this.client.track([id]);
      this._addWatcher(id, load);
      this.ruleFns.push([id, load]);
      load();
    });
    clearTimeout(this.ruleTimer);
    if (clock) {
      this.clockSig = this._clockSignature();
      const tick = () => {
        const sig = this._clockSignature();
        if (sig !== this.clockSig) { this.clockSig = sig; this.scheduleLayout(); }     // only lay out again if a time rule flipped
        this.ruleTimer = setTimeout(tick, nextMinuteDelay(Date.now()));
      };
      this.ruleTimer = setTimeout(tick, nextMinuteDelay(Date.now()));
    }
  }

  /** Conditional formatting: each widget with `style_rules` wears its own style plus the first matching rule's changes. */
  _restyleAll() {
    this.mounted.forEach((inst) => {
      const w = inst.spec;
      if (!w.style_rules || !w.style_rules.length) return;
      const id = this._entityOf(w.id, STYLE_SLOT);
      const { style, rule } = styledFor(w, id ? this.entityStates.get(id) : undefined);
      this._applyStyle(inst.root, w.type, style);
      inst.styleFns.forEach((fn) => { try { fn(style); } catch (e) { this.onError(w.type + '/' + w.id, e); } });
      const mark = rule ? String(w.style_rules.indexOf(rule) + 1) : '';
      if ((inst.root.dataset.gpRule || '') !== mark) { if (mark) inst.root.dataset.gpRule = mark; else delete inst.root.dataset.gpRule; }      // lets tests see which rule won
    });
  }

  /** What every time or day condition says right now, as a string: it changes only when one of them flips. */
  _clockSignature() {
    const clock = clockOf(this.time);
    return this.mounted.map((inst) => conditionsOf(inst.spec).filter((c) => c.kind === 'time' || c.kind === 'days')
      .map((c) => (evaluateCondition(c, { clock }) ? 1 : 0)).join('')).join('|');
  }

  /** Preview only (the builder's eye control, ?force= on the player): { widgetId: 'show' | 'hide' } overrides those widgets' rules. */
  setForce(map) {
    this.force = new Map(Object.entries(map || {}).filter(([, v]) => v === 'show' || v === 'hide'));
    this.layout();
  }

  /** How a widget is right now: { state: 'on' | 'empty' | 'off', why, forced } ('empty' = allowed on, but with nothing to show). */
  statusOf(id) {
    const inst = this.mounted.find((m) => m.spec.id === id);
    return inst && inst.status ? inst.status : null;
  }

  // ---------------------------------------------------------------- layout
  // Most widgets sit at a fixed y. Widgets with `auto_height` size themselves to their content, and widgets with `flow` sit below
  // whatever they follow, so a section that grows pushes the next one down instead of landing on it. Empty sections take no space,
  // a divider only shows between two non-empty things, and a widget with a rule (or the older flow.show_if) shows only while the rule
  // holds. A widget that is off, or empty, closes its gap unless it says `when_hidden: "keep"`: then it holds its box height and the
  // widgets below do not move.

  scheduleLayout() {
    if (this.layoutQueued) return;
    this.layoutQueued = true;
    requestAnimationFrame(() => { this.layoutQueued = false; this.layout(); });
  }

  layout() {
    const mounted = this.mounted;
    const byId = new Map();
    mounted.forEach((inst) => { byId.set(inst.spec.id, inst); });
    // natural height: what the content needs (auto_height) or the box. A hidden widget keeps its box (visibility), so it can be measured.
    mounted.forEach((inst) => { inst.h = inst.spec.auto_height ? inst.root.offsetHeight : inst.spec.h; inst.rec = null; inst.on = undefined; });
    const time = this.time;
    let clock = null;                                                   // read the clock once, and only if some rule needs it
    const env = (inst) => ({
      entityState: (slot) => { const id = this._entityOf(inst.spec.id, slot); return id ? this.entityStates.get(id) : undefined; },
      hasContent: (id) => { const t = byId.get(id); return !!t && allowed(t) && !(t.spec.auto_height && t.h === 0); },
      get clock() { return clock || (clock = clockOf(time)); },
      presence: () => { const s = this.presenceEntity ? this.entityStates.get(this.presenceEntity) : null; return s ? s.state === 'on' : undefined; },
    });
    // is the widget allowed on by its rule (or by the preview toggle)? A loop counts as off while it is being worked out.
    const allowed = (inst) => {
      if (inst.on !== undefined) return inst.on;
      const forced = this.force.get(inst.spec.id);
      if (forced) return (inst.on = forced === 'show');
      inst.on = false;
      inst.on = widgetShouldShow(inst.spec, env(inst));
      return inst.on;
    };
    const contentless = (inst) => !allowed(inst) || (inst.spec.auto_height && inst.h === 0);

    // who flows after whom, so a divider can tell whether anything with content comes after it
    const dependents = new Map();
    mounted.forEach((inst) => {
      if (inst.spec.flow) [].concat(inst.spec.flow.after).forEach((id) => { if (!dependents.has(id)) dependents.set(id, []); dependents.get(id).push(inst); });
    });
    const hasContentAfter = (id, seen) => {
      if (seen.has(id)) return false;
      seen.add(id);
      return (dependents.get(id) || []).some((d) => (!isSeparator(d.spec) && !contentless(d)) || hasContentAfter(d.spec.id, seen));
    };

    const place = (inst, trail) => {
      if (inst.rec) return inst.rec;
      const s = inst.spec, f = s.flow;
      let top = s.y, pred = null, firstTop = null, hidden = !allowed(inst);
      const why = hidden ? (this.force.has(s.id) ? 'forced' : 'rule') : null;
      if (f) {
        [].concat(f.after).forEach((id) => {
          const a = byId.get(id);
          if (!a || trail.has(id)) return;                                  // missing or circular: ignore
          const r = place(a, new Set(trail).add(s.id));
          if (firstTop === null) firstTop = r.top;
          const p = r.empty ? r.pred : r;                                   // skip over empty things
          if (p && (!pred || p.top + p.h > pred.top + pred.h)) pred = p;
        });
        if (pred) top = pred.top + pred.h + (f.gap || 0);
        else if (firstTop !== null) top = firstTop;
        // a divider only shows between two things that have content: not after nothing, not after another divider, not before nothing
        if (isSeparator(s) && (!pred || pred.spec.type === 'divider' || !hasContentAfter(s.id, new Set()))) hidden = true;
      }
      const nothing = hidden || (s.auto_height && inst.h === 0);
      const keep = s.when_hidden === 'keep';
      // the room it takes: its content; with "keep the space" at least its own box, and exactly its box when there is nothing to show
      const room = keep ? (nothing ? s.h : Math.max(inst.h, s.h)) : (nothing ? 0 : inst.h);
      inst.rec = { top, h: room, empty: nothing && !keep, pred, spec: s };
      inst.root.style.top = top + 'px';
      inst.root.classList.toggle('gp-hidden', hidden);
      const state = hidden ? 'off' : nothing ? 'empty' : 'on';
      inst.status = { state, why: why || (hidden ? 'divider' : null), forced: this.force.get(s.id) || null };
      if (inst.root.dataset.gp !== state) inst.root.dataset.gp = state;      // lets tests and styles see it
      return inst.rec;
    };
    mounted.forEach((inst) => place(inst, new Set()));
    // #64: build a waiting widget whose rule now holds; one whose rule stopped holding goes back to an empty box
    let swapped = false;
    if (this.waits && this.waits.size) mounted.forEach((inst, i) => {
      const off = inst.status.state === 'off';
      if (!this.waits.has(inst.spec.id) || off === inst.waiting) return;
      const n = this._mount(this.pane, inst.spec, this.slotsFor[inst.spec.id] || {}, off);
      this._drop(inst);
      inst.root.replaceWith(n.root);
      n.root.className = inst.root.className;
      n.root.style.top = inst.root.style.top;
      n.root.dataset.gp = inst.root.dataset.gp;
      Object.assign(n, { rec: inst.rec, status: inst.status, h: inst.h, on: inst.on });
      mounted[i] = n;
      swapped = true;
    });
    if (swapped) this._restyleAll();
  }

  // ---------------------------------------------------------------- overflow check
  // Nothing is clipped, so a widget whose content is bigger than its box would spill over its neighbours. This measures every
  // widget and lists the ones that do. With `debug` they also get a red dashed outline.
  checkOverflow() {
    const bad = [];
    this.mounted.forEach((inst) => {
      if (inst.root.classList.contains('gp-hidden')) { inst.root.classList.remove('gp-overflow'); return; }   // switched off: nothing to fit
      // a single line of text can measure a little taller than its line box because of font metrics; allow for that
      const r = inst.root, slack = 1 + 0.2 * (parseFloat(getComputedStyle(r).fontSize) || 0), rec = inst.rec;
      const tooTall = !inst.spec.auto_height && r.scrollHeight > r.clientHeight + slack;
      const tooWide = r.scrollWidth > r.clientWidth + 1;
      const offCanvas = rec && !rec.empty && rec.top + rec.h > ((this.size && this.size.h) || 1920) + 1;
      const over = tooTall || tooWide || offCanvas;
      r.classList.toggle('gp-overflow', over && this.debug);
      if (over) bad.push({ widget: r.dataset.widget, box: r.clientWidth + 'x' + r.clientHeight, content: r.scrollWidth + 'x' + r.scrollHeight, offCanvas: !!offCanvas });
    });
    return bad;
  }
}
