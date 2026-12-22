// Add > Saved sets: the person's own sets (widgets saved together, with what they are bound to), sharing a set as a file, reading
// one in, and the shared catalogue of sets other people made (fetched by Home Assistant from the public repository; shared_sets.py).
//
// Kept in its own file so the big panel file stays about the canvas. These are the panel's own methods: addSavedSets() puts them on
// the panel class, so `this` is the panel (its state, ws(), toast(), _commit ...), like settings-ui.js.

import * as ops from './ops.js';
import { h, icon } from './dom.js';

const SHARE_HOW = 'https://github.com/git-nimrod/glass-panes/tree/main/shared-sets';
const clone = (o) => JSON.parse(JSON.stringify(o));
const count = (n) => n + (n === 1 ? ' widget' : ' widgets');
const slug = (name) => String(name).toLowerCase().replace(/[^a-z0-9]+/g, '_').replace(/^_+|_+$/g, '').slice(0, 40) || 'set';

/** Put the Saved sets methods on the panel class. */
export function addSavedSets(Panel) {
  for (const name of Object.getOwnPropertyNames(SavedSets.prototype)) {
    if (name !== 'constructor') Object.defineProperty(Panel.prototype, name, Object.getOwnPropertyDescriptor(SavedSets.prototype, name));
  }
}

class SavedSets {
  // ---------------------------------------------------------------- your own sets
  /** "Reuse these": a name and Save as a set, under a selection of widgets. The set keeps the widgets, their look and what they are bound to. */
  _saveGroupBox() {
    const name = h('input', { class: 'field', 'data-field': 'group-name', type: 'text', maxlength: 80, placeholder: 'Set name, like Trips table' });
    return h('div', { style: 'margin-top:14px' }, h('label', { class: 'lbl', text: 'Reuse these' }), name,
      h('button', { class: 'btn sm', style: 'margin-top:6px', 'data-field': 'group-save', onClick: () => this._saveGroup(name.value) }, icon('plus'), 'Save as a set'),
      h('div', { class: 'hint', text: 'Find it under Add > Saved sets. Links to widgets outside the set are dropped.' }));
  }

  async _saveGroup(name) {
    name = name.trim();
    if (!name) { this.toast('Give the set a name first.', true); return; }
    const made = ops.groupFrom(this.edit.pane.widgets, this.edit.selected, this.edit.bindings);
    if (!made) return;
    try {
      const r = await this.ws({ type: 'glass_panes/groups/save', name, widgets: made.widgets, bindings: made.bindings });
      this.state.groups = r.groups;
      this.toast('Saved the set “' + name + '”');
      this._renderInspector();
    } catch (e) { this.fail(e); }
  }

  async _loadGroups() {
    this._groupsError = false;
    try { this.state.groups = (await this.ws({ type: 'glass_panes/groups/list' })).groups; } catch (e) { this._groupsError = true; this.state.groups = this.state.groups || null; }
    this._redrawSets();
  }

  _dropGroup(group) {
    const pane = clone(this.edit.pane), bindings = clone(this.edit.bindings);
    const placed = ops.groupDrop(group, pane.widgets, this._grid());
    if (pane.widgets.length + placed.widgets.length > 128) { this.toast('A pane holds at most 128 widgets.', true); return; }
    pane.widgets.push(...placed.widgets);
    Object.assign(bindings, placed.bindings);
    this.edit.selected = placed.ids;
    this._commit(pane, bindings);
    this._closeDrawer();
    this.toast('Added the set “' + group.name + '”');
  }

  async _deleteGroup(group) {
    if (!confirm('Delete the saved set “' + group.name + '”? Panes that use its widgets keep them.')) return;
    try { this.state.groups = (await this.ws({ type: 'glass_panes/groups/delete', group_id: group.id })).groups; this._redrawSets(); } catch (e) { this.fail(e); }
  }

  // ---------------------------------------------------------------- sharing a set as a file
  _exportGroup(group) {
    this._download(slug(group.name) + '.glass-set.json', ops.setFile(group));
  }

  async _importGroup(file) {
    if (!file) return;
    let doc;
    try { doc = JSON.parse(await file.text()); } catch (e) { this.toast('That is not a Lemon Glass Panes file (it is not valid JSON).', true); return; }
    const read = ops.readSetFile(doc);
    if (read.error) { this.toast(read.error, true); return; }
    try {
      // the integration checks the widgets like a pane's, and refuses a set this version cannot draw, with the reason
      this.state.groups = (await this.ws({ type: 'glass_panes/groups/save', name: read.name, widgets: read.widgets, bindings: {} })).groups;
      this.toast('Added “' + read.name + '” to your sets. Bind its entities after you drop it in.');
      this._redrawSets();
    } catch (e) { this.fail(e); }
  }

  // ---------------------------------------------------------------- the Saved sets tab
  /** Draw the Saved sets list again wherever it shows: the Add panel docked on the right, or the slide-over drawer. (Something that
   *  arrives later, like the list from Home Assistant, must not redraw a drawer that is not the one on screen.) */
  _redrawSets() {
    for (const D of [this._addState, this._drawer]) if (D && D.tab === 'groups' && D.host && D.host.isConnected) this._renderDrawerList(D);
  }

  _renderSetsList(list, D) {
    const view = D.setsView || 'yours';
    list.append(h('div', { class: 'seg setsview', style: 'margin:0 0 10px' }, [['yours', 'Your sets'], ['shared', 'Shared sets']].map(([id, label]) =>
      h('button', { class: view === id ? 'on' : '', 'data-sets': id, text: label, onClick: () => { D.setsView = id; this._renderDrawerList(D); } }))));
    if (view === 'shared') { this._renderSharedSets(list, D); return; }
    const picker = h('input', { type: 'file', accept: '.json,application/json', style: 'display:none', onChange: () => { const f = picker.files && picker.files[0]; picker.value = ''; this._importGroup(f); } });
    list.append(h('div', { class: 'row', style: 'margin-bottom:8px' }, h('button', { class: 'btn sm', 'data-field': 'set-import', title: 'Add a set someone shared as a file', onClick: () => picker.click() }, 'Import a set…'), picker));
    if (!this.state.groups && this._groupsError) { list.append(this._loadFailed('saved sets', () => this._loadGroups())); return; }
    if (!this.state.groups) { this._loadGroups(); list.append(h('div', { class: 'hint', style: 'padding:8px 6px', text: 'Loading…' })); return; }
    if (!this.state.groups.length) list.append(h('div', { class: 'hint', style: 'padding:8px 6px', text: 'No saved sets yet. Pick two or more widgets, then press Save as a set, or add one from Shared sets.' }));
    this.state.groups.forEach((g) => list.append(h('div', { class: 'row', 'data-group': g.id },
      h('button', { class: 'tile grow', onClick: () => this._dropGroup(g) }, h('b', { text: g.name }), h('span', { class: 'sub', text: count(g.widgets.length) })),
      h('button', { class: 'btn sm ghost', title: 'Save this set as a file to share (no entities, no uploaded pictures)', 'aria-label': 'Export ' + g.name, 'data-field': 'set-export', onClick: () => this._exportGroup(g) }, icon('download')),
      h('button', { class: 'btn sm ghost danger', title: 'Delete this set', 'aria-label': 'Delete ' + g.name, onClick: () => this._deleteGroup(g) }, icon('trash')))));
  }

  async _loadSharedSets(refresh = false) {
    this._shared = { loading: true, data: (this._shared || {}).data || null };
    this._redrawSets();
    try { this._shared = { data: await this.ws({ type: 'glass_panes/shared_sets/list', ...(refresh ? { refresh: true } : {}) }) }; } catch (e) { this._shared = { error: e, data: (this._shared || {}).data || null }; }
    this._redrawSets();
  }

  _renderSharedSets(list) {
    const S = this._shared;
    if (!S) { this._loadSharedSets(); return; }
    const data = S.data;
    if (S.loading && !data) { list.append(h('div', { class: 'hint', style: 'padding:8px 6px', text: 'Loading the shared sets…' })); return; }
    if (S.error && !data) { list.append(this._loadFailed('the shared sets', () => this._loadSharedSets(true))); return; }
    if (data.problem) list.append(h('div', { class: 'warnbox poor', role: 'alert', 'data-shared-problem': '' }, h('span', { text: data.problem + (data.sets.length ? '. Showing the last list it got.' : '. Check that Home Assistant can reach github.com.') })));
    if (!data.sets.length && !data.problem) list.append(h('div', { class: 'hint', style: 'padding:8px 6px', text: 'Nobody has shared a set yet.' }));
    data.sets.forEach((s) => list.append(h('div', { class: 'sharedset' + (s.problem ? ' off' : ''), 'data-shared': s.id },
      h('b', { text: s.name }),
      h('span', { class: 'sub', text: count(s.widget_count) + (s.author ? ' · by ' + s.author : '') }),
      s.description ? h('p', { class: 'sub', text: s.description }) : null,
      s.problem ? h('div', { class: 'hint', text: 'Can’t add it here: it ' + s.problem + '.' })
        : h('button', { class: 'btn sm primary', 'data-field': 'shared-add', onClick: () => this._addSharedSet(s) }, icon('plus'), 'Add to my sets'))));
    list.append(h('div', { class: 'row', style: 'margin-top:10px;justify-content:space-between;align-items:center;gap:8px' },
      h('span', { class: 'hint', style: 'margin:0' }, 'Made a good one? ', h('a', { href: SHARE_HOW, target: '_blank', rel: 'noopener', text: 'Share your set' }), '.'),
      h('button', { class: 'btn sm ghost', disabled: !!S.loading, onClick: () => this._loadSharedSets(true) }, S.loading ? 'Checking…' : 'Check again')));
  }

  async _addSharedSet(s) {
    try {
      this.state.groups = (await this.ws({ type: 'glass_panes/shared_sets/add', set_id: s.id })).groups;
      this.toast('Added “' + s.name + '” to your sets. Drop it into the pane from Your sets, then bind its entities.');
      [this._addState, this._drawer].forEach((D) => { if (D) D.setsView = 'yours'; });
      this._redrawSets();
    } catch (e) { this.fail(e); }
  }
}
