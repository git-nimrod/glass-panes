// The Home Assistant card widget (ha_card) in the inspector: pick a card from one of your dashboards, or paste one, and set up the
// dashboard the cards live in (cards_dashboard.py) the first time.
//
// Kept in its own file so the big panel file stays about the canvas. These are the panel's own methods: addCardsUi() puts them on
// the panel class, so `this` is the panel (its state, ws(), toast(), _patch ...), like sets-ui.js.

import * as ops from './ops.js';
import { h, icon } from './dom.js';

const PLACEHOLDER = 'type: custom:mushroom-entity-card\nentity: sensor.outside_temperature';

/** Put the card methods on the panel class. */
export function addCardsUi(Panel) {
  for (const name of Object.getOwnPropertyNames(CardsUi.prototype)) {
    if (name !== 'constructor') Object.defineProperty(Panel.prototype, name, Object.getOwnPropertyDescriptor(CardsUi.prototype, name));
  }
}

class CardsUi {
  /** The ha_card part of the inspector: the card it shows, where the mirror draws it, and the two ways to choose one. */
  _haCardEditor(box, w) {
    const o = w.options || {};
    const card = o.card && typeof o.card === 'object' ? o.card : null;
    box.append(this._cardsSetup());
    if (card) {
      const odd = ops.browserCards({ cards: [card] });
      box.append(h('label', { class: 'lbl', text: 'Card' }),
        h('div', { class: 'rulecard', 'data-field': 'card-now' },
          h('b', { text: ops.cardLabel(card) }),
          o.source ? h('div', { class: 'hint', text: 'From ' + o.source }) : null,
          h('div', { class: 'hint', text: odd.length ? 'On the Android mirror this card shows in a browser box (uses more memory).' : 'On the Android mirror the app draws this card itself.' })));
    }
    box.append(this._cardPicker(w), this._cardPaste(w));
  }

  /**
   * Before the first card can show on a mirror, the dashboard that holds the cards has to exist (one button makes it). Asked again each
   * time a card widget is selected (someone may have deleted the dashboard by hand), drawn from the last answer meanwhile.
   */
  _cardsSetup() {
    const slot = h('div', { 'data-field': 'cards-setup' });
    const draw = () => { slot.replaceChildren(...this._cardsSetupParts()); };
    if (!this._cardsStatusAt || Date.now() - this._cardsStatusAt > 3000) {
      this._cardsStatusAt = Date.now();
      this.ws({ type: 'glass_panes/cards/status' })
        .then((st) => { this._cardsStatusCache = st; this._cardsStatusError = null; })
        .catch((e) => { this._cardsStatusError = (e && e.message) || String(e); })
        .then(() => { if (slot.isConnected) draw(); });
    }
    draw();
    return slot;
  }

  _cardsSetupParts() {
    const st = this._cardsStatusCache, err = this._cardsStatusError;
    if (err) return [h('div', { class: 'hint', 'data-field': 'cards-status-problem', text: 'Couldn’t check the cards dashboard: ' + err })];
    if (!st) return [h('div', { class: 'hint', text: 'Checking the cards dashboard…' })];
    const out = [];
    if (st.state === 'not_storage') {
      out.push(h('div', { class: 'warnbox poor', role: 'alert', 'data-field': 'cards-yaml' },
        h('div', { text: 'A dashboard written in YAML already uses the address ' + st.url_path + ', so cards can’t show on the mirror.' }),
        h('div', { class: 'hint', text: 'Lemon Glass Panes never writes over a file. Remove that dashboard from configuration.yaml (or give it another address) and restart Home Assistant.' })));
    } else if (st.state === 'edited') {
      const go = h('button', { class: 'btn sm', 'data-field': 'cards-replace', onClick: () => this._replaceCardsDashboard(go) }, 'Replace it with my panes’ cards');
      out.push(h('div', { class: 'warnbox poor', role: 'alert', 'data-field': 'cards-edited' },
        h('div', { text: 'The "' + st.title + '" dashboard was changed outside the builder, so it was left alone. Cards you add or change here don’t reach the mirror.' }),
        h('div', { class: 'hint', text: 'To save what’s in it, copy it to another dashboard first (Settings > Dashboards).' }),
        go));
    } else if (!st.ready) {
      const go = h('button', { class: 'btn sm primary', 'data-field': 'cards-make', onClick: () => this._makeCardsDashboard(go) }, icon('plus'), 'Set up cards');
      out.push(h('div', { class: 'warnbox', role: 'status' },
        h('div', { text: 'Cards on the mirror live in their own Home Assistant dashboard, "' + st.title + '". It isn’t there yet.' }),
        h('div', { class: 'hint', text: 'It goes in Settings > Dashboards, hidden from the sidebar. Lemon Glass Panes keeps it up to date, so change your cards here and not there.' }),
        go));
    }
    if ((st.template_clashes || []).length) {
      out.push(h('div', { class: 'warnbox', role: 'status', 'data-field': 'cards-clash' },
        h('div', { text: 'Two cards bring different templates with the same name: ' + st.template_clashes.join(', ') + '.' }),
        h('div', { class: 'hint', text: 'Only one of each can be on the mirror, so one of those cards may look different there. Rename the template on one of your dashboards and pick the card again.' })));
    }
    return out;
  }

  async _makeCardsDashboard(button) {
    const st = this._cardsStatusCache || {};
    button.disabled = true;
    try {
      await this.ws({ type: 'lovelace/dashboards/create', url_path: st.url_path || 'glass-panes-cards', title: st.title || 'Lemon Glass Panes cards',
        icon: st.icon || 'mdi:cards-outline', show_in_sidebar: false, require_admin: false });
    } catch (e) {
      if (!/already|exists/i.test(String((e && e.message) || e))) { button.disabled = false; this.toast('Couldn’t make the dashboard: ' + ((e && e.message) || e), true); return; }
    }
    try {
      this._cardsStatusCache = await this.ws({ type: 'glass_panes/cards/sync' }); this._cardsStatusAt = Date.now(); this._cardsStatusError = null;
      if (this._cardsStatusCache.state !== 'edited') this.toast('Cards are set up. Save the pane and the mirror shows them.');
    } catch (e) { this.toast('The dashboard is there, but the cards could not be written: ' + ((e && e.message) || e), true); }
    this._renderInspector();
  }

  /** The person's answer to a cards dashboard that was edited by hand: put the panes' cards back in it. */
  async _replaceCardsDashboard(button) {
    if (!confirm('Replace everything in the cards dashboard with the cards from your panes? Changes made there by hand are lost.')) return;
    button.disabled = true;
    try {
      const st = await this.ws({ type: 'glass_panes/cards/sync', force: true });
      this._cardsStatusCache = st; this._cardsStatusAt = Date.now(); this._cardsStatusError = null;
      if (st.ready) this.toast('The cards dashboard is up to date again.'); else this.toast('The dashboard couldn’t be replaced. Check the Home Assistant log.', true);
    } catch (e) { this.toast('The dashboard couldn’t be replaced: ' + ((e && e.message) || e), true); }
    this._renderInspector();
  }

  /** Pick a card from a dashboard view: dashboard, view, then the card. Brings the button-card / decluttering templates it uses. */
  _cardPicker(w) {
    const hass = this._hass || this.hass;
    const wrap = h('div', { class: 'cardpick' }, h('label', { class: 'lbl', text: 'Pick from a dashboard' }));
    const cardSel = h('select', { class: 'field', 'data-field': 'card-pick', disabled: true }, h('option', { text: 'Pick a view first' }));
    const use = h('button', { class: 'btn sm', 'data-field': 'card-use', disabled: true }, icon('check'), 'Use this card');
    const hint = h('div', { class: 'hint' });
    let cards = [], config = null, source = '';
    if (!hass || !hass.callWS) { wrap.append(h('div', { class: 'hint', text: 'Your dashboards show when the builder runs in Home Assistant. You can still paste a card.' })); return wrap; }
    // the picker starts where the person last picked (the inspector is drawn again after every change)
    const picker = this._dashPicker(this._cardPickAt || '', async (p) => {
      this._cardPickAt = p.path;
      cardSel.replaceChildren(h('option', { text: 'Loading…' })); cardSel.disabled = true; use.disabled = true; hint.textContent = '';
      const [dash, view] = [p.path.split('/')[0], p.path.split('/').slice(1).join('/')];
      try {
        config = await hass.callWS(dash === 'lovelace' ? { type: 'lovelace/config' } : { type: 'lovelace/config', url_path: dash });
      } catch (e) {
        cardSel.replaceChildren(); hint.textContent = (e && e.code === 'config_not_found') ? 'Home Assistant makes this dashboard up as it goes, so it has no cards to pick. Pick another, or paste a card.' : 'Couldn’t read it: ' + ((e && e.message) || e);
        return;
      }
      const all = ops.dashboardViews(config);
      const v = (config.views || [])[Math.max(0, all.findIndex((x) => x.path === view))];
      cards = ops.viewCards(v);
      source = p.dashTitle + (p.views > 1 ? ' · ' + p.viewTitle : '');
      if (!cards.length) { cardSel.replaceChildren(); hint.textContent = v && v.strategy ? 'This view is made automatically and has no cards of its own.' : 'No cards on this view.'; return; }
      cardSel.replaceChildren(...cards.map((c, i) => h('option', { value: String(i), text: ops.cardLabel(c) })));
      cardSel.disabled = false; use.disabled = false;
    });
    use.addEventListener('click', () => {
      const card = cards[Number(cardSel.value) || 0];
      if (!card) return;
      const templates = ops.usedTemplates(card, config);
      this._patch(w.id, (x) => {
        x.options = { ...(x.options || {}), card: JSON.parse(JSON.stringify(card)), source };
        if (Object.keys(templates).length) x.options.templates = JSON.parse(JSON.stringify(templates)); else delete x.options.templates;
      });
      this.toast('Card picked: ' + ops.cardLabel(card));
    });
    const viewNote = picker.querySelector('[data-field="dash-note"]');
    if (viewNote) viewNote.hidden = true;            // that note is about a whole view; the card's own line above says what the mirror does
    wrap.append(picker, h('label', { class: 'lbl', text: 'Card' }), cardSel, use, hint);
    return wrap;
  }

  /** Paste a card as YAML (from a card's Show code editor) or JSON. Home Assistant reads it; the reason shows when it can't. */
  _cardPaste(w) {
    const text = h('textarea', { class: 'field', 'data-field': 'card-yaml', rows: 6, spellcheck: false, placeholder: PLACEHOLDER, style: 'font-family:monospace;font-size:12px;width:100%' });
    const why = h('div', { class: 'hint', role: 'alert', 'data-field': 'card-yaml-problem' });
    const use = h('button', { class: 'btn sm', 'data-field': 'card-yaml-use' }, icon('check'), 'Use pasted card');
    use.addEventListener('click', async () => {
      why.textContent = '';
      use.disabled = true;
      try {
        const r = await this.ws({ type: 'glass_panes/cards/parse', text: text.value });
        this._patch(w.id, (x) => { x.options = { ...(x.options || {}), card: r.card }; delete x.options.source; delete x.options.templates; });
        this.toast('Card pasted: ' + ops.cardLabel(r.card));
      } catch (e) { why.textContent = (e && e.message) || String(e); } finally { use.disabled = false; }
    });
    return h('details', { class: 'cardpaste', open: !((w.options || {}).card) && !(this._hass || this.hass) },
      h('summary', { text: 'Or paste a card' }),
      h('div', { class: 'hint', text: 'In Home Assistant, open the card’s editor and choose Show code editor, then copy it here. A button-card template is not copied this way: pick the card from its dashboard instead.' }),
      text, use, why);
  }
}
