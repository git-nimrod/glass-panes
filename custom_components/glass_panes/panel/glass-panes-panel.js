// The Glass Panes sidebar panel: see your panes, switch displays, and edit a pane by dragging things around.
//
// Home Assistant mounts this custom element as a full-screen panel and keeps giving it a fresh `hass` object. Everything is read and
// changed through the integration's websocket API (glass_panes/...), which is admin-only for changes. Panes are drawn with the very same
// engine the player uses, so the preview is what a display shows. Live data comes through the panel's own connection: no token.
//
// Editing (the "Edit pane" button) lays a transparent layer of boxes over the preview, one per widget. Dragging a box moves the widget
// (snapping to a 40px grid), the corner dots resize it, "+" opens a list of your own entities to add. The rules for moving, resizing,
// aligning and adding live in ops.js; this file is the screen and the wiring.

import { PaneRenderer } from '/glass_panes/player/engine.js';
import { HassClient } from '/glass_panes/player/hass-client.js';
import { validZone } from '/glass_panes/player/widgets.js';
import { MockClient, mockBindings } from '/glass_panes/player/mock.js';
import { makeTime } from '/glass_panes/player/util.js';
import { CSS as PANEL_CSS } from '/glass_panes/panel/styles.js';
import { h, icon } from '/glass_panes/panel/dom.js';                  // the element builder and line icons every builder module uses
import * as ops from '/glass_panes/panel/ops.js';
import { THEMES, themeIsDark, paneBackground } from '/glass_panes/player/themes.js';
import { iconField } from '/glass_panes/panel/icon-picker.js';
import { warningsEditor, asCheck } from '/glass_panes/panel/warnings-ui.js';
import { ruleSection, styleRulesSection, RULES_CSS, forceControl } from '/glass_panes/panel/rules-ui.js';          // "Show when" and the preview on/off controls
import { findRuleLoops, foldShowIf, usesRules } from '/glass_panes/player/conditions.js';
import { addSettingsPage } from '/glass_panes/panel/settings-ui.js';     // the mirror's Settings page and Add mirror
import { addSavedSets } from '/glass_panes/panel/sets-ui.js';             // Add > Saved sets: your own sets, sharing them, the shared catalogue
import { addCardsUi } from '/glass_panes/panel/cards-ui.js';              // the Home Assistant card widget: pick or paste a card
import { LOOK_FONTS } from '/glass_panes/panel/font-list.js';            // the lookalike fonts for the font menu

// Developer mode (this browser only): shows the looks widgets.json marks `dev`. In the browser console: localStorage.glass_panes_dev = '1'
const devMode = () => { try { return localStorage.getItem('glass_panes_dev') === '1'; } catch (e) { return false; } };

const clone = (o) => JSON.parse(JSON.stringify(o));

const ALIGN_BUTTONS = [['left', 'Align left'], ['center', 'Align centres'], ['right', 'Align right'], ['top', 'Align top'], ['middle', 'Align middles'],
  ['bottom', 'Align bottom'], ['distribute-h', 'Space evenly across'], ['distribute-v', 'Space evenly down'], ['same-width', 'Same width'], ['same-height', 'Same height']];

// the bundled fonts must be registered on the page itself (not inside the panel's shadow root)
function ensureFonts() {
  if (document.getElementById('glass-panes-fonts')) return;
  document.head.appendChild(h('link', { id: 'glass-panes-fonts', rel: 'stylesheet', href: '/glass_panes/player/fonts.css' }));
}

const hasBinding = (b) => !!b && Object.values(b).some((v) => (Array.isArray(v) ? v.length : v));
// slots named when_... hold the entities of "show when" conditions, not data for the widget itself
const isWhenSlot = (slot) => slot.startsWith('when_');
const hasEntityBinding = (b) => !!b && Object.entries(b).some(([k, v]) => !isWhenSlot(k) && (Array.isArray(v) ? v.length : v));
const whenSlots = (b) => Object.fromEntries(Object.entries(b || {}).filter(([k]) => isWhenSlot(k)));
const DOMAIN_ORDER = ['calendar', 'weather', 'media_player', 'todo', 'person', 'light', 'sensor', 'event', 'input_number', 'number', 'binary_sensor', 'switch', 'climate', 'cover'];
const ELEMENT_INFO = {
  clock: 'The time', date: 'Today’s date', text: 'Any words you type', image: 'A picture from your device, or an image or camera entity', slideshow: 'Photos from a media folder, one after another', video: 'A looping video from your device',
  divider: 'A thin line between sections', icon: 'A symbol from the icon library', message: 'Lines of text that rotate', rss: 'Headlines from any news feed address',
  ha_dashboard: 'A Lovelace dashboard view with all its cards',
};
// How the display sits in the mirror in Mirror view. Estimated from two photos of a real Lululemon Studio Mirror, so approximate, not measured:
// a very thin frame, the display close to the edges at the top and sides, a longer strip of plain glass below it (the display is roughly
// four fifths of the glass height), and an open rounded loop stand under the glass about 17% as tall as the glass.
// Shares are of the display's own width / height. One place to adjust (later this can be a per-display setting).
const MIRROR_GLASS = { left: 0.03, right: 0.03, top: 0.03, bottom: 0.22 };
const MIRROR_GLASS_WIDE = { left: 0.22, right: 0.03, top: 0.03, bottom: 0.03 };   // the same glass hung on its side: its deep edge is at one end
const MIRROR_STAND = 0.17;                      // the loop's height as a share of the glass height
const COLORS = ['fg', 'dim', 'faint', 'accent', 'good', 'warn', 'bad'];
const HEX6 = /^#[0-9a-fA-F]{6}$/;                 // a colour the browser's picker can show
// the fonts a text item can use: [value in the pane file, name shown]. Same list as the schema's style.font and engine.js FONTS.
const FONT_CHOICES = [['inter', 'Inter'], ['outfit', 'Outfit'], ['jost', 'Jost'], ['space-grotesk', 'Space Grotesk'], ['jetbrains-mono', 'JetBrains Mono'],
  ['cormorant-garamond', 'Cormorant Garamond (formal serif)'], ['playfair-display', 'Playfair Display (formal serif)'], ['lora', 'Lora (book serif)'],
  ['dm-serif-display', 'DM Serif Display (headlines)'], ['montserrat', 'Montserrat'], ['galactic', 'Galactic (alien alphabet)'], ['system-sans', 'System sans'], ['system-serif', 'System serif'], ['system-mono', 'System mono']];
// on/off choices per widget type: [option, label, default]
const TOGGLES = {
  clock: [['show_seconds', 'Show seconds', false]],
  calendar_agenda: [['show_all_day', 'All-day events', true], ['grid_lines', 'Grid lines', false, (o) => !!o.view && o.view !== 'list'], ['week_numbers', 'Week numbers', false, (o) => !!o.view && o.view !== 'list']],
  countdown: [['hide_when_done', 'Hide when there is nothing to count down to', true]],
  now_playing: [['show_art', 'Album art', true], ['cd_case', 'CD case beside the disc (CD look)', true], ['burn_in_saver', 'Burn-in saver (very slow drift)', false]],
  people: [['show_avatar', 'Photos', true]],
  lights_summary: [['show_dots', 'Color dots', true]],
  sports: [['show_logos', 'Team logos', true], ['show_next', 'Upcoming games', true], ['game_day_only', 'Only on game day', false], ['verbose_text', 'Spell out wins and losses', false], ['head_top', 'Headline above the logos (narrow columns)', false], ['show_series', 'Playoff series (“Series tied 2-2”)', true]],
  news: [['show_source', 'Source name', false]],
  ha_dashboard: [['fit', 'Fit the whole view on the pane', false], ['hide_header', 'Hide Home Assistant’s top bar', true], ['transparent', 'See-through background', true], ['dark', 'Dark cards', true]],
  ha_card: [['fit', 'Fit the card to its box', true], ['transparent', 'See-through background', true], ['dark', 'Dark cards', true]],
  rss: [['show_source', 'Feed name', false], ['show_time', 'How long ago', false], ['show_summary', 'A line of the story', false]],
  entity_value: [['show_label', 'Name label', true], ['keep_line_breaks', 'Keep line breaks', false, (o) => !o.look || o.look === 'plain']],
};

// pick-one choices per widget type: [option, label, [[value, words], ...], default]
const CHOICES = {
  camera: [['fit', 'Picture', [['cover', 'Fill the box'], ['contain', 'Whole picture']], 'cover'],
    ['live', 'Live', [['presence', 'While someone is at the mirror'], ['always', 'Whenever it is on screen']], 'presence'],
    ['when_off', 'When the camera is off', [['card', 'Say so on a small card'], ['hide', 'Show nothing']], 'card']],
  date: [['format', 'Format', [
    ['weekday_month_day', 'Tuesday, Nov 24'], ['weekday_full_month_day', 'Tuesday, November 24'], ['weekday_month_day_year', 'Tuesday, November 24, 2026'],
    ['short_weekday_month_day', 'Tue, Nov 24'], ['month_day', 'Nov 24'], ['month_day_year', 'November 24, 2026'], ['mdy', '11/24/26'], ['mdy_long', '11/24/2026'],
    ['weekday_day_month', 'Tuesday 24 November'], ['weekday_day_month_year', 'Tuesday 24 November 2026'], ['short_weekday_day_month', 'Tue 24 Nov'],
    ['day_month', '24 Nov'], ['day_month_year', '24 November 2026'], ['dmy', '24/11/26'], ['dmy_long', '24/11/2026'], ['dmy_dots', '24.11.2026'], ['dmy_dashes', '24-11-2026'],
    ['weekday', 'Tuesday'], ['iso', '2026-11-24']], 'weekday_month_day', (o) => !o.cards || o.cards === 'none'],
    ['show_week', 'Week number', [['none', 'Off'], ['iso', 'ISO (weeks start Monday)'], ['us', 'US (weeks start Sunday)']], 'none', (o) => !o.cards || o.cards === 'none'],
    ['card_colors', 'Card colors', [['mixed', 'Date light, words dark'], ['dark', 'All dark'], ['light', 'All light']], 'mixed', (o) => !!o.cards && o.cards !== 'none']],
  calendar_agenda: [['face', 'Style', [['plain', 'Plain'], ['poster', 'Poster (big bold numbers)']], 'plain', (o) => !!o.view && o.view !== 'list'],
    ['agenda_side', "Today's events beside the grid", [['none', 'Off'], ['left', 'On the left'], ['right', 'On the right']], 'none', (o) => !!o.view && o.view !== 'list'],
    ['cell', 'Each day shows', [['dots', 'Dots'], ['titles', 'Event names']], 'dots', (o) => !!o.view && o.view !== 'list'],
    ['week_start', 'Week starts on', [['sun', 'Sunday'], ['mon', 'Monday'], ['today', 'Today (rolls with the date)'], ['yesterday', 'Yesterday (rolls with the date)'], ['two_days_ago', '2 days ago (rolls with the date)']], 'sun', (o) => !!o.view && o.view !== 'list'],
    ['color_mode', 'Colors', [['single', 'One color'], ['per_calendar', 'A color per calendar']], 'single']],
  clock: [['style', 'Look', [['digital', 'Digital numbers'], ['analog', 'Traditional clock face'], ['alarm', 'Alarm clock'], ['bars', 'Bars (no numbers)'], ['flip', 'Flip cards'], ['words', 'In words']], 'digital'],
    ['face', 'Clock face', [['light', 'Light face'], ['dark', 'Dark face']], 'light', (o) => o.style === 'analog' || o.style === 'alarm'],
    ['card_colors', 'Card colors', [['mixed', 'Light cards'], ['dark', 'Dark cards']], 'mixed', (o) => o.style === 'flip'],
    ['orientation', 'Direction', [['horizontal', 'In a line'], ['stacked', 'Stacked (hours over minutes)'], ['sideways', 'Sideways (reads top to bottom)']], 'horizontal', (o) => !o.style || o.style === 'digital']],
  now_playing: [['style', 'Look', [['card', 'Card (album art and words)'], ['vinyl', 'Vinyl record with tonearm'], ['cd', 'CD']], 'card'],
    ['layout', 'Layout', [['side', 'Side by side'], ['stacked', 'Stacked (art on top, words under it)']], 'side']],
};

// colour swatches in "The basics": [token, name]; '' is the widget's default colour
const SWATCHES = [['', 'Default'], ['dim', 'Dim'], ['accent', 'Accent'], ['good', 'Good'], ['warn', 'Warm']];
// the token colours of the original look (player.css), for the swatches when the pane has no theme
const BASE_TONES = { fg: '#f2f2f2', dim: '#8a8a8a', faint: '#5f5f5f', accent: '#6fb4ff', warn: '#ffb347', good: '#5fd38d', bad: '#ff6b6b' };

// the Add panel's Widgets tab: [id, chip label]; widgetGroup() puts each widget type in one
// Widgets that only Home Assistant can feed (lights, people, players, its dashboards and cards ...): a mirror set up without it leaves them out of Add.
const NEEDS_HA = new Set(['camera', 'now_playing', 'people', 'lights_summary', 'flights', 'ha_dashboard', 'ha_card']);
const SOLO_NEEDS = { weather: 'Needs a place for the weather: the mirror’s Settings, Weather and calendars.', calendar_agenda: 'Needs a calendar link: the mirror’s Settings, Weather and calendars.',
  todo_list: 'Needs a list: the mirror’s Settings, To-do lists.', news: 'Needs a news feed: the mirror’s Settings, Weather and calendars.', sports: 'Needs a team to follow: the mirror’s Settings, Sports teams.' };
const WIDGET_GROUPS = [['all', 'All'], ['words', 'Time & words'], ['home', 'Your home'], ['media', 'Pictures & music'], ['fun', 'Sports & news'], ['sky', 'Sky & stars'], ['decorations', 'Decorations'], ['custom', 'Custom']];
const GROUP_OF = { clock: 'words', date: 'words', countdown: 'words', text: 'words', message: 'words', divider: 'words', icon: 'words',
  image: 'media', slideshow: 'media', video: 'media', now_playing: 'media', sports: 'fun', news: 'fun', rss: 'fun' };
const widgetGroup = (type, reg) => (reg && reg.group) || GROUP_OF[type] || 'home';

/** A small picture of a look for its card in the inspector (drawn with plain elements; no pane rendering). */
function lookThumb(type, look) {
  const o = look.options || {}, st = look.style || {};
  const box = h('span', { class: 'thumb' });
  if (type === 'clock') {
    if (o.style === 'words') box.append(h('span', { style: 'font-size:8px;line-height:1.05;text-align:left', text: "It's ten past ten" }));
    else if (o.style === 'flip') {
      const card = (t, big, light) => h('span', { style: 'display:inline-flex;align-items:center;justify-content:center;border-radius:2px;font:700 ' + (big ? 13 : 7) + "px 'gp-arimo',Arial,sans-serif;letter-spacing:-.5px;padding:1px 2px;min-width:" + (big ? 18 : 14) + 'px;background:' + (light ? '#f2f2f0' : '#1c1c1c') + ';color:' + (light ? '#111' : '#f2f2f2') + ';border:1px solid #444', text: t });
      box.append(h('span', { style: 'display:flex;gap:2px' }, card('10', true, true), card('08', true, true)));
    } else if (o.style === 'bars') {
      const bars = [];
      for (let i = 0; i < 12; i++) bars.push('<rect x="' + (i % 3 ? 20.8 : 20.2) + '" y="3" width="' + (i % 3 ? 1.4 : 2.6) + '" height="' + (i % 3 ? 4 : 7) + '" fill="currentColor" transform="rotate(' + i * 30 + ' 22 22)"/>');
      box.innerHTML = '<svg viewBox="0 0 44 44" width="38" height="38" aria-hidden="true">' + bars.join('') + '<rect x="20.5" y="10" width="3" height="15" fill="currentColor" transform="rotate(304 22 22)"/><rect x="21" y="5" width="2" height="20" fill="currentColor" transform="rotate(48 22 22)"/></svg>';
    } else if (o.style === 'analog') {
      box.innerHTML = '<svg viewBox="0 0 44 44" width="38" height="38" aria-hidden="true"><circle cx="22" cy="22" r="19" fill="none" stroke="currentColor" stroke-width="1.6"/><line x1="22" y1="22" x2="22" y2="9" stroke="currentColor" stroke-width="2" stroke-linecap="round"/><line x1="22" y1="22" x2="31" y2="22" stroke="currentColor" stroke-width="1.6" stroke-linecap="round"/></svg>';
    } else if (o.style === 'alarm') {
      box.append(h('span', { class: 'alarm', text: '09:02' }));
    } else if (o.orientation === 'stacked') {
      box.append(h('span', { class: 'stack', style: 'display:flex;flex-direction:column;line-height:.95;font-size:13px' }, h('span', { text: '09' }), h('span', { text: '02' })));
    } else if (o.orientation === 'sideways') {
      box.append(h('span', { text: '9:02', style: 'writing-mode:vertical-rl;font-size:13px' }));
    } else {
      box.append(h('span', { text: '9:02', style: `font-weight:${st.weight || 300};letter-spacing:${(st.letter_spacing || 0) / 2}px` }));
    }
  } else if (type === 'countdown') {
    box.append(o.style === 'line' ? h('span', { style: 'font-size:9px', text: '12 days until' }) : h('span', { style: 'display:flex;flex-direction:column;align-items:flex-start;line-height:1' }, h('b', { style: 'font-size:17px', text: '12' }), h('span', { style: 'font-size:7px', text: 'days until' })));
  } else if (type === 'date') {
    const card = (t, big, light) => h('span', { style: 'display:inline-flex;align-items:center;justify-content:center;border-radius:2px;font:700 ' + (big ? 13 : 7) + "px 'gp-arimo',Arial,sans-serif;letter-spacing:-.5px;padding:1px 2px;min-width:" + (big ? 18 : 14) + 'px;background:' + (light ? '#f2f2f0' : '#1c1c1c') + ';color:' + (light ? '#111' : '#f2f2f2') + ';border:1px solid #444', text: t });
    if (o.cards === 'stack') box.append(h('span', { style: 'display:flex;flex-direction:column;gap:1px;align-items:stretch' }, card('TUE', false, false), card('24', true, true), card('NOV', false, false)));
    else if (o.cards === 'big') box.append(card('24', true, true));
    else if (o.cards === 'row') box.append(h('span', { style: 'display:flex;gap:1px;align-items:center' }, card('TUE', false, false), card('24', true, true), card('NOV', false, false)));
    else box.append(h('span', { style: 'font-size:11px', text: 'Tue, Nov 24' }));
  } else if (type === 'calendar_agenda') {
    // list: three lines; grids: little squares, 7 across (5 rows for a month, 2 for two weeks, 1 tall row for a week)
    const rows = o.view === 'month' ? 5 : o.view === 'two_weeks' ? 2 : o.view === 'week' ? 1 : 0;
    if (o.face === 'poster') box.append(h('span', { style: "display:flex;flex-direction:column;line-height:.9;font:700 15px 'gp-arimo',Arial,sans-serif;letter-spacing:-1px" }, h('span', { style: 'font-size:8px;letter-spacing:0', text: 'May' }), h('span', { text: '12 13' })));
    else if (!rows) box.append(h('span', { class: 'card' }, h('span', { class: 'lines' })));
    else {
      const ch = rows === 1 ? 16 : rows === 2 ? 8 : 4, cells = [];
      for (let r = 0; r < rows; r++) for (let c = 0; c < 7; c++) cells.push('<rect x="' + (c * 5.6) + '" y="' + (r * (ch + 1.4)) + '" width="4.4" height="' + ch + '" rx="1" fill="currentColor" opacity="' + (r === 0 && c === 2 ? 1 : .35) + '"/>');
      box.innerHTML = '<svg viewBox="0 0 39 ' + (rows * (ch + 1.4)) + '" width="36" aria-hidden="true">' + cells.join('') + '</svg>';
    }
  } else if (type === 'now_playing') {
    if (o.style === 'vinyl') box.append(h('span', { class: 'disc vinyl' }));
    else if (o.style === 'cd') box.append(h('span', { class: 'disc cd' }));
    else box.append(h('span', { class: 'card' }, h('span', { class: 'art' }), h('span', { class: 'lines' })));
  } else if (type === 'sports') {
    if (o.layout === 'line') box.append(h('span', { style: 'font-size:10px;white-space:nowrap', text: 'W 3–1' }));
    else if (o.layout === 'box') box.append(h('span', { style: 'display:grid;grid-template-columns:auto auto;gap:0 5px;font-size:10px;line-height:1.15' }, h('span', { text: 'LIO' }), h('b', { text: '3' }), h('span', { text: 'BEA' }), h('b', { text: '1' })));
    else {
      const big = !!o.head_top;
      box.append(h('span', { style: 'display:flex;flex-direction:column;align-items:center;line-height:1' },
        big ? h('span', { style: 'font-size:7px;letter-spacing:.5px', text: 'FINAL' }) : null,
        h('span', { style: 'display:flex;align-items:center;gap:3px;font-size:' + (big ? 15 : 11) + 'px' },
          h('span', { style: 'width:7px;height:7px;border-radius:50%;background:#d9453d' }), h('b', { text: '3–1' }), h('span', { style: 'width:7px;height:7px;border-radius:50%;background:#4d96ff' }))));
    }
  } else if (type === 'flights') {
    const plane = '<path d="M12 2c.8 0 1.3.7 1.3 1.6v5.6l7.7 4.4v2l-7.7-2.3v4.8l2.2 1.6v1.6L12 20.4l-3.5.9v-1.6l2.2-1.6v-4.8L3 15.6v-2l7.7-4.4V3.6C10.7 2.7 11.2 2 12 2z" fill="currentColor"/>';
    if (o.look === 'radar') box.innerHTML = '<svg viewBox="0 0 44 44" width="38" height="38" aria-hidden="true"><circle cx="22" cy="22" r="18" fill="none" stroke="currentColor" stroke-opacity=".4"/><circle cx="22" cy="22" r="9" fill="none" stroke="currentColor" stroke-opacity=".4"/><g transform="translate(27 11) rotate(40) scale(.4) translate(-12 -12)">' + plane + '</g><g transform="translate(13 28) rotate(-70) scale(.4) translate(-12 -12)">' + plane + '</g></svg>';
    else if (o.look === 'board') box.append(h('span', { style: 'font-family:monospace;font-size:9px;line-height:1.3;text-align:left;white-space:pre', text: 'BA1484 LHR→GLA' + String.fromCharCode(10) + 'RYR24 STN→DUB' }));
    else box.innerHTML = '<svg viewBox="0 0 24 24" width="30" height="30" aria-hidden="true" style="transform:rotate(45deg)">' + plane + '</svg>';
  } else if (type === 'moon') {
    const ink = o.look === 'line' ? 'currentColor' : '#f1ecdc';
    box.innerHTML = '<svg viewBox="0 0 44 44" width="38" height="38" aria-hidden="true">' + (o.look === 'glow' ? '' : '<circle cx="22" cy="22" r="17" fill="' + (o.look === 'line' ? 'none' : '#22252b') + '" stroke="' + (o.look === 'line' ? 'currentColor' : 'none') + '" stroke-width="1.4"/>') +
      '<path d="M22 5A17 17 0 0 1 22 39A8 17 0 0 1 22 5Z" fill="' + ink + '"' + (o.look === 'glow' ? ' style="filter:drop-shadow(0 0 3px #fff)"' : '') + '/></svg>';
    if (o.layout === 'side') box.append(h('span', { style: 'font-size:9px;margin-left:2px', text: '73%' }));
  } else if (type === 'art_pond') {
    const pad = (x, y, r, c) => '<ellipse cx="' + x + '" cy="' + y + '" rx="' + r + '" ry="' + (r * 0.45) + '" fill="' + c + '"/>';
    if (o.set === 'own') { box.append(h('span', { style: 'font-size:18px', text: '\u2702' })); return box; }
    box.innerHTML = '<svg viewBox="0 0 44 44" width="38" height="38" aria-hidden="true">' + (o.depth === false
      ? pad(9, 30, 7, '#4f7a63') + pad(22, 30, 7, '#5f8f6f') + pad(35, 30, 7, '#4f7a63')
      : pad(12, 16, 5, '#5f8f6f') + pad(30, 20, 6, '#4f7a63') + pad(18, 33, 10, '#3f6b55') + '<circle cx="18" cy="30" r="3" fill="#f2a7c3"/>') + '</svg>';
  } else if (type === 'weather_particles') {
    const snow = o.effect === 'snow' || o.effect === 'sleet' || o.effect === 'hail';
    box.innerHTML = '<svg viewBox="0 0 44 44" width="38" height="38" aria-hidden="true">' + (snow
      ? [[10, 8], [26, 6], [18, 20], [34, 22], [8, 32], [26, 36]].map(([x, y]) => '<circle cx="' + x + '" cy="' + y + '" r="2.6" fill="#ffffff"/>').join('')
      : [[8, 4], [20, 10], [32, 2], [14, 24], [28, 22], [38, 28]].map(([x, y]) => '<line x1="' + (x + 3) + '" y1="' + y + '" x2="' + x + '" y2="' + (y + 13) + '" stroke="#b8d0ff" stroke-width="2" stroke-linecap="round"/>').join('')) +
      (o.effect === 'storm' ? '<path d="M24 14l-6 11h5l-3 10 9-13h-5l3-8z" fill="#fff3b0"/>' : '') + '</svg>';
  } else if (type === 'petals') {
    const tones = { white: ['#ffffff', '#f6f1f3'], autumn: ['#ff9f43', '#d9453d'] }[o.palette] || ['#ffc4d6', '#f9a8c0'];
    const petal = 'M12 23C7 19 4.4 13 7.3 7.2C8.4 5 10 3.7 11 3.2L12 5.2L13 3.2C14 3.7 15.6 5 16.7 7.2C19.6 13 17 19 12 23Z';
    box.innerHTML = '<svg viewBox="0 0 44 44" width="38" height="38" aria-hidden="true">' + [[4, 3, 0.6, -20], [22, 12, 0.5, 35], [9, 24, 0.7, 70]].map(([x, y, k, a], i) =>
      '<path transform="translate(' + x + ' ' + y + ') scale(' + k + ') rotate(' + a + ' 12 12)" d="' + petal + '" fill="' + tones[i % 2] + '"/>').join('') + '</svg>';
  } else if (type === 'message') {
    const shapes = { bubble: 'border-radius:9px', thought: 'border-radius:12px' };
    box.append(h('span', { style: 'font-size:10px;padding:2px 6px;white-space:nowrap;' + (shapes[o.look] ? 'background:#fff;color:#151515;border:1.5px solid #151515;' + shapes[o.look] : 'font-style:italic'), text: 'Hi!' }));
  } else if (type === 'weather') {
    if (o.icon === 'chibi') box.append(h('span', { style: 'display:flex;align-items:center;gap:2px;font-size:10px' + (o.layout === 'stacked' ? ';flex-direction:column' : '') },
      h('span', { style: 'width:14px;height:14px;border-radius:50%;background:#ffd166;display:inline-block' }), h('span', { text: '61\u00b0' })));
    else box.append(h('span', { style: 'font-size:10px;line-height:1.1;text-align:center;white-space:pre', text: o.layout === 'stacked' ? '61\u00b0\nSunny' : '61\u00b0 Sunny' }));
  } else if (type === 'ascii_art') {
    const ink = { green: '#3dff7a', amber: '#ffb000' }[o.look];
    box.append(h('span', { style: "display:block;padding:2px 4px;border-radius:4px;background:#050805;font:9px/1.1 'JetBrains Mono',monospace;white-space:pre;color:" + (ink || '#ddd') +
      (o.scanlines ? ';background-image:repeating-linear-gradient(to bottom,transparent 0 2px,rgba(0,0,0,.45) 2px 3px)' : ''), text: ' ( (\n|   |]\n`---\'' }));
  } else if (type === 'radar') {
    const r = o.frame === 'circle' ? '50%' : o.frame === 'none' ? '0' : '7px';
    box.append(h('span', { style: 'display:block;width:36px;height:36px;border-radius:' + r + ';background:radial-gradient(circle at 35% 40%, #6bcb77 0 18%, #ffd93d 19% 26%, transparent 27%),radial-gradient(circle at 68% 66%, #4d96ff 0 16%, transparent 17%),#1d2a38' + (o.frame === 'none' ? '' : ';box-shadow:inset 0 0 0 1px rgba(255,255,255,.35)') }));
  } else if (type === 'sparkles') {
    const tones = { pastel: ['#ffb3d1', '#bfe8ff', '#ffe3b3'], gold: ['#ffd76a', '#f5c542', '#fff3c4'], ice: ['#bfe8ff', '#9fd6ff', '#e0f4ff'] }[o.palette] || ['#ffb3d1', '#bfe8ff', '#ffe3b3'];
    const star = 'M12 0C13 7 17 11 24 12C17 13 13 17 12 24C11 17 7 13 0 12C7 11 11 7 12 0Z', five = 'M12 1.2L14.9 8.6L22.8 9L16.6 13.9L18.7 21.6L12 17.3L5.3 21.6L7.4 13.9L1.2 9L9.1 8.6Z';
    const at = [[4, 4, 12], [24, 10, 9], [12, 24, 14]];
    box.innerHTML = '<svg viewBox="0 0 44 44" width="38" height="38" aria-hidden="true">' + at.map(([x, y, s], i) =>
      '<path transform="translate(' + x + ' ' + y + ') scale(' + (s / 24) + ')" d="' + (o.stars && i === 2 ? five : star) + '" fill="' + tones[i] + '"/>').join('') + '</svg>';
  } else {
    box.append(h('span', { text: look.label }));
  }
  return box;
}

let unsaved = null;          // edits kept while Home Assistant rebuilds this page: { pane, bindings, undo, redo }

class GlassPanesPanel extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: 'open' });
    this._hass = null;
    this._narrow = false;
    this.client = new HassClient();
    this.state = { mirror: false, stand: true, media: [], panes: [], full: {}, displays: [], bindings: { bindings: {} }, registry: {}, pane: null, source: '', demo: null, tab: 'panes', newPane: false, newDisplay: false };
    this.mirrorState = {};            // per display: what the "Display settings" section last read from its mirror (see _mirrorSection)
    this.edit = null;                 // while editing: { pane, bindings, undo, redo, selected, dirty }
    this._started = false;
    this._scale = 0;
    // note: a custom element's constructor must not add attributes (Home Assistant creates it with createElement), so tabindex is set in connectedCallback
  }

  // ---------------------------------------------------------------- properties Home Assistant sets
  set hass(hass) {
    this._hass = hass;
    this.client.setHass(hass);
    if (!this._started) this._start();
    else {
      // an automation can change what a display shows at any time: redraw the header strip and the pane tags, but only when that really changed
      if (this._loaded && ops.showingSignature(this._showingNow()) !== this._showSig) {
        this._renderStrip(false);
        this._renderRail(false);
      }
      if (this.state.view === 'settings') {
        const sig = this._settingsSig();
        if (sig !== this._settingsSigLast) { this._settingsSigLast = sig; this._renderSettings(); }
      }
    }
  }

  set narrow(v) { this._narrow = v; if (this._menu) this._menu.narrow = v; }

  set panel(v) { this._panel = v; }

  set route(v) { this._route = v; }

  connectedCallback() {
    ensureFonts();
    if (!this.hasAttribute('tabindex')) this.tabIndex = 0;       // lets the panel receive keyboard shortcuts (Delete, arrows, undo)
    if (this._built) return;
    this._built = true;
    this.shadowRoot.innerHTML = `
      <style>${PANEL_CSS}${RULES_CSS}</style>
      <link rel="stylesheet" href="/glass_panes/player/player.css">
      <div class="app">
        <header class="top"><span id="menu"></span><div class="brand"><img class="logo-img" src="/glass_panes/player/logo-mark.png?v=lemon1" alt=""><span class="brandname">Lemon Glass Panes</span></div><div class="showing" id="showing"></div><span class="spacer"></span><span id="status"></span><a class="btn sm" id="issuebtn" href="https://github.com/git-nimrod/glass-panes/issues/new/choose" target="_blank" rel="noopener noreferrer" title="Report a problem or ask for a feature on GitHub (opens in a new tab)" aria-label="Report an issue"></a><button class="btn sm" id="themebtn" title="Switch between the cream and dark look"></button></header>
        <div class="layout" id="layout">
          <aside class="rail">
            <h2 class="railhead">Panes</h2>
            <div class="railbody" id="railbody"></div>
          </aside>
          <main>
            <div class="stagebar"><span class="title" id="title">Choose a pane</span><span id="source"></span><span id="fit"></span><div class="actions" id="actions"></div></div>
            <form class="details card" id="details">
              <label class="lbl" style="margin-top:0" for="dname">Name</label><input class="field" id="dname" maxlength="80" required>
              <label class="lbl">Description</label><textarea class="field" id="ddesc" rows="2" maxlength="400" placeholder="What is this pane for? (optional)"></textarea>
              <div class="hint" style="margin:8px 0">Its id <code id="did"></code> never changes, so automations that use it keep working.</div>
              <div class="row"><button class="btn primary" type="submit">Save</button><button class="btn" type="button" id="dcancel">Cancel</button></div>
            </form>
            <div id="wrap"><div id="device"><div id="glass"><div id="preview"><div class="gp-stage" id="stage"></div><div id="overlay"></div></div><span class="caption">Solid line: the screen. Around it is plain mirror glass.</span></div><div class="stand"></div></div></div>
            <div id="notice"></div>
            <div class="dock" id="dock"></div>
          </main>
          <aside class="inspector" id="inspector"></aside>
          <div class="scrim" id="scrim"></div>
          <div class="drawer" id="drawer"></div>
        </div>
        <section class="settingspage" id="settingspage" aria-label="Settings"></section>
        <div id="toast" role="status" aria-live="polite"></div>
      </div>`;
    const $ = (id) => this.shadowRoot.getElementById(id);
    this.$ = $;
    // Moss & Cream is the default; the moon button switches to the dark moss look and remembers the choice on this device
    let dark = false;
    try { dark = localStorage.getItem('glass_panes_dark') === '1'; } catch (e) { /* no storage: stay cream */ }
    const applyTheme = () => {
      this.classList.toggle('dark', dark);
      const b = $('themebtn');
      b.textContent = '';
      b.append(icon('contrast'), h('span', { class: 'btntext', text: dark ? 'Light mode' : 'Dark mode' }));      // says what a click will switch to
      b.title = dark ? 'Switch to the light look' : 'Switch to the dark look';
    };
    $('themebtn').addEventListener('click', () => { dark = !dark; applyTheme(); try { localStorage.setItem('glass_panes_dark', dark ? '1' : '0'); } catch (e) { /* ignore */ } });
    applyTheme();
    $('issuebtn').append(icon('alert'), h('span', { class: 'btntext', text: 'Report an issue' }));
    // a dashboard widget found it does not fit its box (dashboard.js): show the hint on it now, not at the next edit
    this.shadowRoot.addEventListener('gp-fit', () => { if (this.edit) this._syncOverlay(); });
    $('dcancel').addEventListener('click', () => { $('details').style.display = 'none'; });
    $('details').addEventListener('submit', (e) => { e.preventDefault(); this._saveDetails(); });
    $('scrim').addEventListener('click', () => this._closeDrawer());
    const overlay = $('overlay');
    overlay.addEventListener('pointerdown', (e) => this._pointerDown(e));
    overlay.addEventListener('pointermove', (e) => this._pointerMove(e));
    overlay.addEventListener('pointerup', (e) => this._pointerUp(e));
    overlay.addEventListener('pointercancel', (e) => this._pointerUp(e, true));
    this.addEventListener('keydown', (e) => this._keyDown(e));
    this.shadowRoot.addEventListener('pointerdown', (e) => {          // a click outside an open menu closes it
      const m = this._openMenu;
      if (m && !e.composedPath().includes(m.wrap)) this._closeMenus();
    }, true);
    $('wrap').addEventListener('wheel', (e) => {            // Ctrl + wheel zooms the editor (only while editing)
      if (!e.ctrlKey || !this.edit) return;
      e.preventDefault(); this._setZoom((this._zoom || 1) * (e.deltaY < 0 ? 1.1 : 1 / 1.1));
    }, { passive: false });
    this._ro = new ResizeObserver(() => this._fitPreview());
    this._ro.observe($('wrap'));
    // the sidebar button on narrow screens, if this version of the frontend provides the element
    if (customElements.get('ha-menu-button')) {
      this._menu = document.createElement('ha-menu-button');
      this._menu.hass = this._hass;
      this._menu.narrow = this._narrow;
      $('menu').appendChild(this._menu);
    }
    if (this._hass && !this._started) this._start();
  }

  disconnectedCallback() {
    // Home Assistant throws this page away when its tab was in the background for 5 minutes, or when another sidebar page is opened,
    // and makes a new one on the way back: unsaved changes wait for it (see _start)
    if (this.edit && this.edit.dirty) unsaved = { pane: this.edit.pane, bindings: this.edit.bindings, undo: this.edit.undo, redo: this.edit.redo };
    if (this._ro) this._ro.disconnect();
    if (this.renderer) this.renderer.clear();
    clearTimeout(this._fitTimer);
    clearInterval(this._syncTimer);
  }

  // ---------------------------------------------------------------- talking to the integration
  ws(msg) { return this._hass.callWS(msg); }

  toast(text, isError = false) {
    const t = this.$('toast');
    t.textContent = text;
    t.className = 'show' + (isError ? ' error' : '');
    t.setAttribute('role', isError ? 'alert' : 'status');
    clearTimeout(this._toastTimer);
    this._toastTimer = setTimeout(() => { t.className = ''; }, isError ? 7000 : 2600);
  }

  fail(e) { this.toast((e && (e.message || e.error || e.code)) || String(e), true); }

  async _start() {
    if (this._started || !this._built) return;
    this._started = true;
    if (this._menu) this._menu.hass = this._hass;
    this.time = makeTime((this._hass.config && this._hass.config.time_zone) || undefined);
    this.mock = new MockClient(this.time);
    this.mock.mediaUrl = (id) => this.client.mediaUrl(id);       // uploaded files are real even when the rest of a preview is made-up
    this.renderer = new PaneRenderer({
      stage: this.$('stage'), client: this.client, time: this.time, onError: (w, e) => console.warn('[glass_panes]', w, e),
      pick: (w, slots) => this._clientFor(w, slots),
    });
    this.client.onChange((id) => this.renderer.notify(id));       // live values: a changed entity refreshes the widgets showing it
    try {
      await this._reload();
      // open the pane a mirror is showing right now (the first display's), so the builder starts on what is on the glass
      if (await this._resumeEdit()) return;
      const onGlass = this._showingNow().find((s) => s.known);
      const first = (onGlass && this.state.panes.find((p) => p.id === onGlass.pane))
        || this.state.panes.find((p) => p.id === 'mirror') || this.state.panes[0];
      if (first) await this._select(first.id);
    } catch (e) {
      this.toast('Could not load Lemon Glass Panes: ' + (e.message || e), true);
    }
  }

  /** Changes that were not saved when Home Assistant took the page away: back in the editor with them. */
  async _resumeEdit() {
    const kept = unsaved;
    unsaved = null;
    if (!kept || !this.state.panes.some((p) => p.id === kept.pane.id)) return false;
    await this._select(kept.pane.id);
    this._startEdit();
    if (!this.edit) { unsaved = kept; return false; }                    // the pane could not be read just now: keep them for the next try
    Object.assign(this.edit, kept, { dirty: true });
    this._draw();
    this.toast('Your unsaved changes are still here.');
    return true;
  }

  async _reload() {
    const [panes, displays, bindings, widgets] = await Promise.all([
      this.ws({ type: 'glass_panes/panes/list' }),
      this.ws({ type: 'glass_panes/displays/list' }),
      this.ws({ type: 'glass_panes/bindings/get' }),
      this.ws({ type: 'glass_panes/widgets/list' }),
    ]);
    this.state.panes = panes.panes;
    this.state.displays = displays.displays;
    this.state.bindings = bindings;
    this._takeRegistry(widgets);
    try { this.state.media = (await this.ws({ type: 'glass_panes/media/list' })).media; } catch (e) { this.state.media = []; }
    // the full layout of every pane draws the little wireframes in the list
    const full = {};
    await Promise.all(this.state.panes.map(async (p) => {
      try { full[p.id] = (await this.ws({ type: 'glass_panes/panes/get', pane_id: p.id })).pane; } catch (e) { /* no thumbnail */ }
    }));
    this.state.full = full;
    this._loaded = true;
    this._renderStrip(true);
    this._renderRail(true);
  }

  // ---------------------------------------------------------------- the left rail
  _renderRail(force) {
    const body = this.$('railbody');
    if (!body) return;
    const focused = this.shadowRoot.activeElement;
    if (!force && focused && /^(SELECT|INPUT|TEXTAREA)$/.test(focused.tagName)) return;     // do not rebuild under the user's hand
    body.textContent = '';
    this._renderPanesTab(body);
    if (this.state.view === 'settings') this._renderSettings();          // the mirror page shares these refreshes
  }

  // ---------------------------------------------------------------- what each display is showing: a strip in the header (every tab) and tags on the pane cards
  _showingNow() { return ops.showingNow(this.state.displays, this._hass && this._hass.states, this.state.panes); }

  // one chip per display, "Name: pane v". Choosing a pane goes through the same path as the Showing choice on the Displays tab.
  _renderStrip(force) {
    const box = this.$('showing');
    if (!box) return;
    const focused = this.shadowRoot.activeElement;
    if (!force && focused && box.contains(focused)) return;            // do not rebuild under the user's hand
    const showing = this._showingNow();
    this._showSig = ops.showingSignature(showing);
    box.textContent = '';
    if (!showing.length) {
      box.append(h('button', { class: 'chip addchip', 'data-add': 'chip', onClick: () => { this.state.newDisplay = 'code'; this._openSettings(); } }, icon('plus'), 'Add mirror'));
      return;
    }
    showing.forEach((s) => {
      const options = this.state.panes.map((p) => h('option', { value: p.id, selected: p.id === s.pane, text: p.name }));
      if (!s.known) options.push(h('option', { value: s.pane || '', selected: true, text: s.pane || '(nothing yet)' }));   // a pane that is not in the list
      const sel = h('select', { 'aria-label': 'What ' + s.name + ' is showing', onChange: () => this._setDisplayPane(s.id, sel.value) }, options);
      const here = this.state.view === 'settings' && this.state.settingsDisplay === s.id;
      box.append(h('div', { class: 'chip' + (here ? ' here' : ''), 'data-display': s.id },
        h('button', { class: 'chipgo', 'data-mirror-page': s.id, 'aria-label': 'Open ' + s.name + '’s page', 'aria-current': here ? 'page' : null, onClick: () => this._openSettings(s.id) }, icon('gear'), h('span', { class: 'cname', text: s.name })),
        h('span', { class: 'cname', 'aria-hidden': 'true', text: 'shows' }), sel));
    });
  }


  _thumb(pane) {
    const ns = 'http://www.w3.org/2000/svg';
    const svg = document.createElementNS(ns, 'svg');
    // a wide pane shows as a band across the middle of the tall thumbnail, so the two shapes are told apart at a glance
    const c = ops.isWide(pane) ? ops.WIDE : ops.TALL;
    svg.setAttribute('viewBox', '0 0 ' + c.width + ' ' + c.height);
    svg.setAttribute('preserveAspectRatio', ops.isWide(pane) ? 'xMidYMid meet' : 'none');
    const add = (tag, attrs) => { const e = document.createElementNS(ns, tag); for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, v); svg.append(e); };
    add('rect', { width: c.width, height: c.height, fill: paneBackground(pane) });
    ((pane && pane.widgets) || []).forEach((w) => {
      if (w.type === 'video') add('rect', { x: w.x, y: w.y, width: w.w, height: w.h, fill: '#ffffff22' });
      else add('rect', { x: w.x, y: w.y, width: w.w, height: Math.max(w.h, 24), rx: 14, fill: w.type === 'divider' ? '#ffffff55' : '#ffffffaa', opacity: w.type === 'divider' ? 1 : 0.55 });
    });
    return svg;
  }

  _renderPanesTab(body) {
    const showing = this._showingNow();
    this.state.panes.forEach((p) => {
      const text = h('div', { class: 'grow' }, h('div', { class: 'name', text: p.name }), h('div', { class: 'sub desc', text: p.description || p.widgets + (p.widgets === 1 ? ' widget' : ' widgets') }));
      const on = ops.showingOn(p.id, showing);
      if (on.length || p.wide) text.append(h('div', { class: 'showtags' }, p.wide ? h('span', { class: 'showtag', text: 'Wide' }) : null, on.map((s) => h('span', { class: 'showtag', text: 'On ' + s.name }))));
      const row = h('div', { class: 'pane' + (this.state.pane && this.state.pane.id === p.id ? ' on' : ''), onClick: () => this._guardedSelect(p.id) },
        h('div', { class: 'thumb' }, this._thumb(this.state.full[p.id])),
        text,
        p.customized ? h('span', { class: 'tag mine', text: 'Edited' }) : null);
      body.append(row);
    });
    if (!this.state.newPane) {
      const picker = h('input', { type: 'file', accept: '.json,application/json', style: 'display:none', onChange: () => { const f = picker.files && picker.files[0]; picker.value = ''; this._importPane(f); } });
      body.append(h('div', { class: 'row newpane' },
        h('button', { class: 'btn grow', onClick: () => { this.state.newPane = true; this._renderRail(true); } }, icon('plus'), 'New pane'),
        h('button', { class: 'btn', title: 'Add a pane someone shared as a file', onClick: () => picker.click() }, 'Import…'), picker));
      return;
    }
    // three ways to start: blank, a copy of a pane, or one of this Home Assistant's own dashboards filling the pane
    const mode = this._solo && this.state.newFrom === 'dash' ? 'blank' : this.state.newFrom || 'blank';
    const name = h('input', { class: 'field', 'data-field': 'newpane-name', placeholder: 'Pane name, e.g. Movie night', maxlength: 80, required: true,
      onInput: () => { name.dataset.typed = '1'; } });
    const ways = h('div', { class: 'seg newfrom' }, [['blank', 'Blank'], ['copy', 'A copy'], ...(this._solo ? [] : [['dash', 'A dashboard']])].map(([k, t]) =>
      h('button', { type: 'button', class: k === mode ? 'on' : '', 'data-from': k, text: t, onClick: () => { this.state.newFrom = k; this._renderRail(true); } })));
    const form = h('form', { class: 'card newpane' }, h('label', { class: 'lbl', style: 'margin-top:0', text: 'Start from' }), ways);
    // its shape: tall, or wide for a mirror hung on its side. It starts out matching your mirrors (a copy keeps the shape it copies)
    const turned = this._mirrorShapes();
    if (this.state.newShape == null) this.state.newShape = turned.wide.length && !turned.tall.length ? 'wide' : 'tall';
    const shape = this.state.newShape;
    const shapes = h('div', { class: 'seg newshape' }, [['tall', 'Tall'], ['wide', 'Wide']].map(([k, t]) =>
      h('button', { type: 'button', class: k === shape ? 'on' : '', 'data-shape': k, text: t, onClick: () => { this.state.newShape = k; this._renderRail(true); } })));
    const shapeHint = turned.wide.length
      ? (shape === 'wide' ? 'Fits ' : 'Wide fits ') + turned.wide.join(', ') + ', turned on its side.'
      : 'Wide is for a mirror hung on its side (set its Orientation to Landscape).';
    const shapeFields = mode === 'copy' ? [] : [h('label', { class: 'lbl', text: 'Shape' }), shapes, h('div', { class: 'hint', text: shapeHint })];
    let submit;
    if (mode === 'dash') {
      const dark = h('input', { type: 'checkbox', 'data-field': 'dash-dark', checked: true });
      const bare = h('input', { type: 'checkbox', 'data-field': 'dash-bare', checked: true });
      let picked = null;
      const picker = this._dashPicker('', (p) => {
        picked = p;
        // the name follows the dashboard (and the view, when it has more than one) until you type your own
        if (!name.dataset.typed) name.value = p.dashTitle + (p.views > 1 ? ' · ' + p.viewTitle : '');
      });
      form.append(picker, h('label', { class: 'lbl', text: 'Pane name' }), name, ...shapeFields,
        h('label', { class: 'check' }, dark, 'Dark cards'),
        h('label', { class: 'check' }, bare, 'Hide Home Assistant’s top bar'));
      submit = () => {
        if (!picked) { this.toast('Pick a dashboard first'); return; }
        this._addPane(name.value, null, { dashboard: picked.path, dashboard_options: { dark: dark.checked, hide_header: bare.checked }, orientation: shape });
      };
    } else {
      form.append(h('div', { style: 'height:8px' }), name);
      let from = null;
      if (mode === 'copy') {
        from = h('select', { class: 'field', 'data-field': 'newpane-copy' }, this.state.panes.map((p) => h('option', { value: p.id, text: 'Copy of ' + p.name })));
        form.append(h('div', { style: 'height:8px' }), from);
      }
      else form.append(...shapeFields);
      submit = () => this._addPane(name.value, from ? from.value : '', from ? null : { orientation: shape });
    }
    form.addEventListener('submit', (e) => { e.preventDefault(); submit(); });
    form.append(h('div', { style: 'height:10px' }),
      h('div', { class: 'row' }, h('button', { class: 'btn primary', type: 'submit', text: 'Create' }),
        h('button', { class: 'btn', type: 'button', text: 'Cancel', onClick: () => { this.state.newPane = false; this.state.newFrom = null; this.state.newShape = null; this._renderRail(true); } })));
    body.append(form);
    if (mode !== 'dash') setTimeout(() => name.focus(), 0);
  }

  /**
   * A dashboard picker: this Home Assistant's dashboards and the views of the one picked, plus what the mirror will make of that view
   * (all drawn by the app, or which cards go in a browser box). [current] is a dashboard widget's address (ang-day/today) to start
   * on; [onPick] gets {path, dashTitle, viewTitle, views} and whether a person picked it (false for the first one shown).
   */
  _dashPicker(current, onPick) {
    const hass = this._hass || this.hass;
    const dashSel = h('select', { class: 'field', 'data-field': 'dash-dashboard' }, h('option', { value: '', text: 'Loading your dashboards…' }));
    const viewSel = h('select', { class: 'field', 'data-field': 'dash-view', disabled: true });
    const note = h('div', { class: 'hint', 'data-field': 'dash-note' });
    const m = /^([^/]+)(?:\/(.+))?$/.exec(current || '');
    const curDash = m ? (m[1] === 'lovelace' ? '' : m[1]) : null, curView = m ? (m[2] || '') : '';
    let dashes = [], views = [], config = null;
    const say = (text) => { note.textContent = text; };
    const pick = (byUser) => {
      const d = dashes[dashSel.selectedIndex];
      const v = views.find((x) => x.path === viewSel.value) || views[0];
      if (!d) return;
      const all = (config && config !== 'made' && config.views) ? ops.dashboardViews(config) : [];
      const viewConfig = v && config && config.views ? config.views[all.findIndex((x) => x.path === v.path)] : null;
      const odd = config === 'made' ? ['strategy'] : ops.browserCards(viewConfig);
      if (odd.includes('strategy')) say('On the mirror this shows in a browser box, which uses more memory.');
      else if (odd.length) say('On the mirror: drawn by the app, except ' + odd.map((t) => t.replace(/^custom:/, '')).join(', ') + (odd.length > 1 ? ', which show' : ', which shows') + ' in a browser box (that uses more memory).');
      else say('On the mirror: every card is drawn by the app itself.');
      onPick({ path: ops.dashboardPath(d.url_path, v ? v.path : ''), dashTitle: d.title, viewTitle: v ? v.title : '', views: views.length }, byUser === true);
    };
    const loadViews = async (byUser) => {
      const d = dashes[dashSel.selectedIndex];
      viewSel.replaceChildren(h('option', { text: 'Loading…' })); viewSel.disabled = true; say('');
      try {
        config = await hass.callWS(d.url_path ? { type: 'lovelace/config', url_path: d.url_path } : { type: 'lovelace/config' });
        views = ops.dashboardViews(config).filter((v) => !v.subview);
      } catch (e) {
        // no saved config (Home Assistant's own auto-generated Overview): it still shows, made up by Home Assistant
        config = (e && e.code === 'config_not_found') ? 'made' : null;
        views = config === 'made' ? [{ path: '', title: 'The whole dashboard' }] : [];
        if (!config) { viewSel.replaceChildren(); say('Couldn’t read this dashboard: ' + ((e && e.message) || e) + '.'); return; }
      }
      if (!views.length) { viewSel.replaceChildren(); say('This dashboard has no views yet.'); return; }
      viewSel.replaceChildren(...views.map((v) => h('option', { value: v.path, text: v.title })));
      if (curView && views.some((v) => v.path === curView)) viewSel.value = curView;
      viewSel.disabled = views.length < 2;
      pick(byUser);
    };
    dashSel.addEventListener('change', () => loadViews(true));
    viewSel.addEventListener('change', () => pick(true));
    if (!hass || !hass.callWS) { dashSel.replaceChildren(h('option', { text: 'Dashboards show when the builder runs in Home Assistant' })); dashSel.disabled = true; }
    else hass.callWS({ type: 'lovelace/dashboards/list' }).then((ds) => {
      dashes = [{ url_path: '', title: 'Overview' }].concat((ds || []).filter((d) => d.url_path && d.mode !== 'yaml_missing')
        .map((d) => ({ url_path: d.url_path, title: d.title || d.url_path })).sort((a, b) => a.title.localeCompare(b.title)));
      dashSel.replaceChildren(...dashes.map((d) => h('option', { value: d.url_path, text: d.title })));
      const at = curDash === null ? -1 : dashes.findIndex((d) => d.url_path === curDash);
      dashSel.selectedIndex = at >= 0 ? at : (dashes.length > 1 ? 1 : 0);
      loadViews();
    }).catch((e) => { dashSel.replaceChildren(h('option', { text: 'Couldn’t list your dashboards' })); say(String((e && e.message) || e)); });
    return h('div', { class: 'dashpick' }, h('label', { class: 'lbl', text: 'Dashboard' }), dashSel, h('label', { class: 'lbl', text: 'View' }), viewSel, note);
  }

  /**
   * The table's columns: each says what to show for every row (the row's entity name, its state, one attribute, or fixed words), how to
   * format it, and, optionally, colours by value. Every change is one undoable step through _patch.
   */
  _tableColumns(box, w) {
    const cols = (w.options && w.options.columns) || [];
    const change = (fn) => this._patch(w.id, (x) => { x.options = JSON.parse(JSON.stringify(x.options || {})); x.options.columns = x.options.columns || []; fn(x.options); });
    box.append(h('label', { class: 'lbl', text: 'Columns' }),
      h('div', { class: 'hint', text: 'Each entity you add is a row. Each column shows one detail of it.' }));
    const SOURCES = [['name', 'Its name'], ['state', 'Its state'], ['attribute', 'One attribute'], ['text', 'Fixed words']];
    const FORMATS = [['auto', 'As is'], ['time', 'Time'], ['date', 'Date'], ['datetime', 'Date and time'], ['relative', 'Relative (in 5 min)'], ['duration', 'Duration (1 h 15 min)'], ['number', 'Number'], ['raw', 'Exactly as stored']];
    cols.forEach((c, i) => {
      const card = h('div', { class: 'rulecard', 'data-column': i + 1 });
      const set = (key, value) => change((o) => { if (value === '' || value == null) delete o.columns[i][key]; else o.columns[i][key] = value; });
      card.append(h('div', { class: 'row' },
        h('input', { class: 'field', style: 'flex:1', 'data-field': 'header', type: 'text', maxlength: 40, placeholder: 'Column title (optional)', value: c.header || '', onChange: (ev) => set('header', ev.target.value.trim()) }),
        h('button', { class: 'btn sm ghost', title: 'Move left', disabled: i === 0, onClick: () => change((o) => { const [m] = o.columns.splice(i, 1); o.columns.splice(i - 1, 0, m); }) }, '\u2190'),
        h('button', { class: 'btn sm ghost', title: 'Move right', disabled: i === cols.length - 1, onClick: () => change((o) => { const [m] = o.columns.splice(i, 1); o.columns.splice(i + 1, 0, m); }) }, '\u2192'),
        h('button', { class: 'btn sm ghost danger', title: 'Remove this column', disabled: cols.length < 2, onClick: () => change((o) => { o.columns.splice(i, 1); }) }, icon('x'))));
      card.append(h('select', { class: 'field', 'data-field': 'source', onChange: (ev) => change((o) => {
        const col = o.columns[i]; col.source = ev.target.value;
        if (col.source !== 'attribute') delete col.attribute;
        if (col.source !== 'text') delete col.text;
        if (col.source === 'attribute' && !col.attribute) col.attribute = 'value';
        if (col.source === 'text' && !col.text) col.text = 'text';
        if (col.source === 'name' || col.source === 'text') { delete col.format; delete col.decimals; delete col.unit; delete col.duration_unit; }
      }) }, SOURCES.map(([v, t]) => h('option', { value: v, selected: c.source === v, text: t }))));
      if (c.source === 'attribute') card.append(h('input', { class: 'field', 'data-field': 'attribute', type: 'text', maxlength: 64, spellcheck: false, placeholder: 'Attribute name, like leave_by', value: c.attribute || '',
        onChange: (ev) => { const v = ev.target.value.trim().toLowerCase(); if (/^[a-z0-9_]{1,64}$/.test(v)) set('attribute', v); else this.toast('An attribute name uses lower case letters, digits and _ only.', true); } }));
      if (c.source === 'text') card.append(h('input', { class: 'field', 'data-field': 'text', type: 'text', maxlength: 80, placeholder: 'Words shown in every row', value: c.text || '', onChange: (ev) => set('text', ev.target.value.trim()) }));
      if (c.source === 'state' || c.source === 'attribute') {
        card.append(h('div', { class: 'grid2' },
          h('select', { class: 'field', 'data-field': 'format', title: 'How the value is shown', onChange: (ev) => set('format', ev.target.value === 'auto' ? '' : ev.target.value) }, FORMATS.map(([v, t]) => h('option', { value: v, selected: (c.format || 'auto') === v, text: t }))),
          h('select', { class: 'field', 'data-field': 'align', title: 'Alignment', onChange: (ev) => set('align', ev.target.value === 'left' ? '' : ev.target.value) }, [['left', 'Left'], ['center', 'Centre'], ['right', 'Right']].map(([v, t]) => h('option', { value: v, selected: (c.align || 'left') === v, text: t }))),
          h('input', { class: 'field', 'data-field': 'decimals', type: 'number', min: 0, max: 6, placeholder: 'Decimals', value: c.decimals != null ? c.decimals : '', onChange: (ev) => { const n = parseInt(ev.target.value, 10); set('decimals', Number.isFinite(n) ? Math.max(0, Math.min(6, n)) : ''); } }),
          h('input', { class: 'field', 'data-field': 'unit', type: 'text', maxlength: 20, placeholder: 'Unit', value: c.unit || '', onChange: (ev) => set('unit', ev.target.value.trim()) })));
        if (c.format === 'duration') card.append(h('select', { class: 'field', 'data-field': 'duration_unit', title: 'What the number counts', onChange: (ev) => set('duration_unit', ev.target.value === 'minutes' ? '' : ev.target.value) },
          [['minutes', 'The number is minutes'], ['seconds', 'The number is seconds'], ['hours', 'The number is hours']].map(([v, t]) => h('option', { value: v, selected: (c.duration_unit || 'minutes') === v, text: t }))));
      }
      if (c.source === 'state' || c.source === 'attribute') {
        const sec = styleRulesSection({ w: { ...w, options: { columns: cols } }, noEntityHint: true, title: 'Colors by value (this column)', owner: (x) => x.options.columns[i],
          edit: (fn) => change((o) => { fn({ options: o }); }), styleOpen: this._styleOpen === w.id + ':' + i, setStyleOpen: (on) => { this._styleOpen = on ? w.id + ':' + i : null; } }, true);
        if (sec) card.append(sec);
      }
      box.append(card);
    });
    if (cols.length < 8) box.append(h('button', { class: 'btn sm', 'data-field': 'add-column', onClick: () => change((o) => { o.columns.push({ source: 'state' }); }) }, icon('plus'), 'Add a column'));
    box.append(h('label', { class: 'check', style: 'margin-top:8px' }, h('input', { type: 'checkbox', 'data-field': 'show-header', checked: (w.options || {}).show_header !== false,
      onChange: (ev) => change((o) => { if (ev.target.checked) delete o.show_header; else o.show_header = false; }) }), 'Show the column titles'));
  }

  /** The widget registry from widgets/list or widgets/reload, with the custom widgets folder's status (custom_widgets.py). */
  _takeRegistry(answer) {
    this.state.registry = answer.widgets;
    this.state.custom = answer.custom || { folder: '', widgets: [], problems: [] };
    ops.addCustomDefaults(answer.widgets);
  }

  /** Add > Widgets > Custom: "Look again" reads config/glass_panes/widgets/ afresh, so a widget dropped in there shows up with no restart. */
  async _reloadCustomWidgets(D) {
    this._customBusy = true; this._customError = '';
    this._renderDrawerList(D);
    try {
      this._takeRegistry(await this.ws({ type: 'glass_panes/widgets/reload' }));
      this._schemaDefs = null; this._schemaLoading = null;                  // the "More options" form reads the custom options from the schema
      try { (await import('/glass_panes/player/custom.js')).forget(); } catch (e) { /* not loaded yet: nothing to forget */ }
      this._draw();                                                          // a pane already using a changed widget redraws with its new code
      const n = this.state.custom.widgets.length;
      this.toast(n ? 'Found ' + n + ' custom widget' + (n === 1 ? '' : 's') : 'No custom widgets found');
    } catch (e) {
      this._customError = (e && e.message) || String(e);
    }
    this._customBusy = false;
    this._renderDrawerList(D);
  }

  /** The top of Add > Widgets > Custom: where the folder is, what was skipped and why, Look again, and how to make one. */
  _customHead(D) {
    const c = this.state.custom || { folder: '', widgets: [], problems: [] };
    const folder = 'config/glass_panes/widgets/';
    const box = h('div', { class: 'customhead', 'data-custom-head': '' },
      h('div', { class: 'hint', text: c.widgets.length
        ? 'Widgets you or others made, read from ' + folder + '. On an original Mirror they draw in a browser box, like any widget the app can’t draw itself.'
        : 'No custom widgets yet. Put one in its own folder in ' + folder + ' (a widget.json and a widget.js), then press Look again.' }),
      h('div', { class: 'row', style: 'display:flex;gap:8px;align-items:center;margin:8px 0' },
        h('button', { class: 'btn sm', 'data-action': 'reload-custom', disabled: !!this._customBusy, onClick: () => this._reloadCustomWidgets(D) }, this._customBusy ? 'Looking…' : 'Look again'),
        h('a', { href: 'https://github.com/git-nimrod/glass-panes/blob/main/docs/custom-widgets.md', target: '_blank', rel: 'noopener', text: 'How to make one' })));
    if (this._customError) box.append(h('div', { class: 'warnbox poor', role: 'alert', text: 'Couldn’t read the folder: ' + this._customError }));
    if (c.problems.length) {
      box.append(h('div', { class: 'warnbox', role: 'status', 'data-custom-problems': '' },
        h('b', { text: c.problems.length === 1 ? 'One folder was skipped:' : c.problems.length + ' problems, so some folders were skipped:' }),
        h('ul', { style: 'margin:4px 0 0;padding-left:18px' }, c.problems.slice(0, 12).map((p) => h('li', { text: p })))));
    }
    return box;
  }

  /** A load that failed: what didn't load, and Try again. */
  _loadFailed(what, retry) {
    return h('div', { class: 'warnbox poor', role: 'alert', 'data-load-failed': what, style: 'display:flex;align-items:center;gap:10px;justify-content:space-between' },
      h('span', { text: 'Couldn’t load ' + what + '. Check that Home Assistant is reachable.' }),
      h('button', { class: 'btn sm', onClick: retry }, 'Try again'));
  }

  // Sharing: a pane is just layout (no entities), so it can go in a file. Uploaded pictures and videos stay behind: they live on this Home Assistant.
  _exportPane() {
    if (!this.state.pane) return;
    const pane = clone(this.state.pane);
    pane.widgets = ops.shareableWidgets(pane.widgets);                  // uploaded pictures, videos and pond cut-outs stay home
    this._download(pane.id + '.glass-pane.json', { glass_panes_pane: 1, pane });
  }

  /** Hand the person a JSON file, and say what was saved. */
  _download(name, doc) {
    const blob = new Blob([JSON.stringify(doc, null, 2)], { type: 'application/json' });
    const link = document.createElement('a');
    link.href = URL.createObjectURL(blob);
    link.download = name;
    this.shadowRoot.append(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(link.href), 4000);
    this.toast('Saved ' + name + '. Pictures and videos are not included.');
  }

  async _importPane(file) {
    if (!file || !this._mayLeave()) return;
    let doc;
    try { doc = JSON.parse(await file.text()); } catch (e) { this.toast('That is not a Lemon Glass Panes file (it is not valid JSON).', true); return; }
    if (!doc || doc.glass_panes_pane !== 1 || !doc.pane || typeof doc.pane !== 'object' || !Array.isArray(doc.pane.widgets)) {
      this.toast('That file is not an exported Lemon Glass Panes pane.', true);
      return;
    }
    const pane = doc.pane;
    const taken = new Set(this.state.panes.map((p) => p.id));
    const original = String(pane.id || 'pane');
    let id = original, n = 2;
    while (taken.has(id)) id = original + '_' + n++;
    if (id !== original) pane.name = String(pane.name || original) + ' (imported)';
    pane.id = id;
    try {
      await this.ws({ type: 'glass_panes/panes/save', pane });
      this.toast('Imported ' + pane.name);
      await this._reload();
      await this._select(id);
    } catch (e) { this.fail(e); }          // the same checks as the builder: a pane that is not valid is refused with the reason
  }

  // ---------------------------------------------------------------- managing panes
  _current() { return this.state.panes.find((p) => this.state.pane && p.id === this.state.pane.id) || null; }

  async _addPane(name, copyFrom, extra) {
    name = name.trim();
    if (!name || !this._mayLeave()) return;
    const msg = { type: 'glass_panes/panes/create', name, ...(extra || {}) };
    if (copyFrom) msg.copy_from = copyFrom;
    try {
      const r = await this.ws(msg);
      this.state.newPane = false; this.state.newFrom = null; this.state.newShape = null;
      this.toast('Added ' + r.pane.name);
      await this._reload();
      await this._select(r.pane.id);
    } catch (e) { this.fail(e); }
  }

  async _duplicatePane() {
    const cur = this._current();
    if (!cur) return;
    try {
      const r = await this.ws({ type: 'glass_panes/panes/create', name: cur.name + ' copy', description: cur.description || '', copy_from: cur.id });
      this.toast('Made ' + r.pane.name);
      await this._reload();
      await this._select(r.pane.id);
    } catch (e) { this.fail(e); }
  }

  _openDetails() {
    const cur = this._current();
    if (!cur) return;
    this.$('dname').value = cur.name;
    this.$('ddesc').value = cur.description || '';
    this.$('did').textContent = cur.id;
    this.$('details').style.display = 'block';
    this.$('dname').focus();
  }

  async _saveDetails() {
    const cur = this._current();
    if (!cur) return;
    try {
      await this.ws({ type: 'glass_panes/panes/update', pane_id: cur.id, name: this.$('dname').value, description: this.$('ddesc').value });
      this.$('details').style.display = 'none';
      this.toast('Saved');
      await this._reload();
      await this._select(cur.id);
    } catch (e) { this.fail(e); }
  }

  // a pane of your own is deleted; a built-in one you changed goes back to the original; an untouched built-in one cannot be removed
  async _deletePane() {
    const cur = this._current();
    if (!cur || cur.source !== 'user') return;
    const reset = cur.customized;
    if (!confirm(reset ? 'Put "' + cur.name + '" back to the built-in version? Your changes to it are lost.' : 'Delete the pane "' + cur.name + '"?')) return;
    try {
      await this.ws({ type: 'glass_panes/panes/delete', pane_id: cur.id });
      this.toast(reset ? 'Put back to the built-in version' : 'Deleted ' + cur.name);
      await this._reload();
      await this._select(reset ? cur.id : (this.state.panes.find((p) => p.id === 'mirror') || this.state.panes[0]).id);
    } catch (e) { this.fail(e); }       // for example: it is showing on a display
  }

  // ---------------------------------------------------------------- the preview
  /** On a phone the pane list stays on the page while editing: ask before anything that opens another pane. */
  _mayLeave() { return !(this.edit && this.edit.dirty) || confirm('Leave without saving your changes?'); }

  _guardedSelect(id) {
    if (this._mayLeave()) this._select(id);
  }

  async _select(id) {
    try {
      const r = await this.ws({ type: 'glass_panes/panes/get', pane_id: id });
      this._stopEdit(true);
      this.state.pane = r.pane;
      this.state.source = r.source;
      this.state.demo = null;                                           // decide again for this pane
      this.$('details').style.display = 'none';
      this._renderRail(true);
      this._draw();
    } catch (e) { this.fail(e); }
  }

  _boundSlots() {
    const all = (this.state.bindings && this.state.bindings.bindings) || {};
    return (this.state.pane && all[this.state.pane.id]) || {};
  }

  _shownPane() { return this.edit ? this.edit.pane : this.state.pane; }

  _shownBindings() { return this.edit ? this.edit.bindings : this._boundSlots(); }

  // which data a widget reads: its own entities when it has some (or when demo data is off), made-up data otherwise
  _useMock(w) { return (this.state.demo && !hasEntityBinding(this._shownBindings()[w.id])) || !!(this.edit && this.edit.sample.has(w.id)); }

  _clientFor(w) { return this._useMock(w) ? this.mock : this.client; }

  _draw() {
    const pane = this._shownPane();
    if (!pane || !this.renderer) return;
    // the editing rules (ops) and the preview follow the pane's shape: tall 1080 x 1920 or wide 1920 x 1080
    ops.setCanvas(pane);
    if (this._shape !== ops.CANVAS_W) { this._shape = ops.CANVAS_W; this._scale = 0; }
    const bound = this._shownBindings();
    if (this.state.demo === null) this.state.demo = !Object.values(bound).some(hasEntityBinding);       // nothing bound yet: show made-up data so it is not blank
    const mock = mockBindings(this.state.registry, pane);
    const slots = {};
    // a condition's entity is always the real one (made-up data would just answer for any name), even where the widget shows demo data
    // a widget bound to an image or camera entity keeps that entity in demo mode too (the demo client draws a made-up picture for it)
    const keep = (w) => (bound[w.id] && /^(camera|image)\./.test(String(bound[w.id].entity || '')) ? { entity: bound[w.id].entity } : {});
    (pane.widgets || []).forEach((w) => { slots[w.id] = this._useMock(w) ? { ...(mock[w.id] || {}), ...keep(w), ...whenSlots(bound[w.id]) } : (bound[w.id] || {}); });
    this.renderer.time = this.time;
    this.renderer.force = new Map(Object.entries(this._forceMap()));          // preview only: the eye controls
    this.renderer.show(pane, slots);
    this._renderChrome();
    this._fitPreview();
    this._buildOverlay();
    clearTimeout(this._fitTimer);
    this._fitTimer = setTimeout(() => this._reportFit(), 1800);
  }

  // the title, badges, buttons and dock that depend on what you are doing
  _renderChrome() {
    const pane = this._shownPane();
    const cur = this._current();
    const editing = !!this.edit;
    this.$('layout').classList.toggle('editing', editing);
    this.$('layout').classList.toggle('has-inspector', editing);
    this.$('title').textContent = pane ? pane.name : 'Choose a pane';
    const src = this.$('source');
    src.textContent = '';
    if (pane) src.append(h('span', { class: 'pill' + (editing ? ' on' : this.state.source === 'user' ? ' on' : ''), text: editing ? 'Editing' : this.state.source === 'user' ? 'Saved' : 'Built in' }));
    const st = this.$('status');
    st.textContent = '';
    if (editing && this.edit.dirty) st.append(h('span', { class: 'pill warn' }, h('span', { class: 'dot' }), 'Unsaved changes'));

    const actions = this.$('actions');
    actions.textContent = '';
    actions.classList.remove('panebar');
    if (!editing && pane) {
      actions.append(
        h('button', { class: 'btn sm ghost', onClick: () => this._openDetails() }, 'Name & description'),
        h('button', { class: 'btn sm ghost', onClick: () => this._duplicatePane() }, icon('copy'), 'Duplicate'),
        h('button', { class: 'btn sm ghost', title: 'Save this pane as a file you can share', onClick: () => this._exportPane() }, 'Export'));
      if (cur && cur.source === 'user') actions.append(h('button', { class: 'btn sm ghost danger', onClick: () => this._deletePane() }, icon('trash'), cur.customized ? 'Reset to built-in' : 'Delete'));
    } else if (editing) {
      // the pane's own settings (theme, background, brightness, grid, fade, burn-in) live in the panel on the right when nothing is selected
      // (_renderPaneSettings); the bar keeps only the view controls
      const ctl = (...kids) => h('span', { class: 'ctl' }, ...kids);         // a label and its control never wrap apart
      actions.classList.add('panebar');
      actions.append(ctl(h('label', { class: 'lbl', text: 'Zoom' }),
        h('button', { class: 'btn sm ghost', id: 'zoomout', title: 'Zoom out', onClick: () => this._setZoom((this._zoom || 1) / 1.25) }, '−'),
        h('button', { class: 'btn sm ghost', id: 'zoomlbl', title: 'Fit to screen', onClick: () => this._setZoom(1) }, this._zoom > 1 ? Math.round(this._zoom * 100) + '%' : 'Fit'),
        h('button', { class: 'btn sm ghost', id: 'zoomin', title: 'Zoom in (or Ctrl + mouse wheel)', onClick: () => this._setZoom((this._zoom || 1) * 1.25) }, '+')));
      actions.append(this._showOnMirrorButton());
    }
    this._renderDock();
    this._renderInspector();
  }

  /** The displays showing the pane being edited right now (so "Show on the mirror" knows where to send it). */
  _displaysShowing() {
    const id = this.edit && this.edit.pane.id;
    return (this._showingNow() || []).filter((s) => s.pane === id).map((s) => this.state.displays.find((d) => d.id === s.id)).filter(Boolean);
  }

  /** Mirrors a draft can be tried on: every paired mirror that is online, the ones showing this pane first. */
  _tryTargets() {
    const showing = new Set(this._displaysShowing().map((d) => d.id));
    const online = (d) => { const st = d.entity_id && this._hass && this._hass.states[d.entity_id]; return !!(st && st.state !== 'unavailable'); };
    return this.state.displays.filter((d) => d.entity_id).map((d) => ({ d, ok: online(d), here: showing.has(d.id) }))
      .sort((a, b) => (b.here - a.here) || (b.ok - a.ok));
  }

  /** "Try on <mirror> for 2 minutes": send the unsaved draft to any paired mirror, then it goes back on its own. */
  _showOnMirrorButton() {
    const targets = this._tryTargets();
    const usable = targets.filter((t) => t.ok);
    if (!usable.length) {
      return h('button', { class: 'btn sm ghost', disabled: true, title: targets.length ? 'No mirror is connected right now.' : 'Add a mirror first, then you can try a draft on it.' }, icon('eye'), 'Try on a mirror');
    }
    if (targets.length === 1) {
      const d = targets[0].d;
      return h('button', { class: 'btn sm ghost', title: 'Show this unsaved draft on ' + d.name + ' for 2 minutes, then it goes back', onClick: () => this._showOnMirror(d) }, icon('eye'), 'Try on ' + d.name);
    }
    const menu = h('div', { class: 'rulemenu', id: 'showmenu', role: 'menu' }, h('div', { class: 'hint', text: 'Shows the draft for 2 minutes, then it goes back.' }),
      targets.map(({ d, ok, here }) => h('div', { class: 'item' }, h('button', { class: 'btn sm ghost', role: 'menuitem', disabled: !ok,
        onClick: () => { this._closeMenus(); this._showOnMirror(d); } }, d.name + (here ? ' (shows this pane)' : ok ? '' : ' (offline)')))));
    return this._dropdown(h('button', { class: 'btn sm ghost' }, icon('eye'), 'Try on a mirror'), menu);
  }

  async _showOnMirror(display) {
    try {
      const r = await this.ws({ type: 'glass_panes/preview_pane', display_id: display.id, pane: this.edit.pane, bindings: this.edit.bindings, seconds: 120 });
      this.toast('Showing your draft on ' + display.name + ' for ' + Math.round((r.seconds || 120) / 60) + ' min. It goes back on its own.');
    } catch (e) {
      this.toast('Could not show it on ' + display.name + ': ' + (e && e.message ? e.message : 'try again'), true);
    }
  }

  /** Set (or clear, with an empty value) the pane's colour theme. It goes through _commit, so it can be undone and shows at once. */
  _setTheme(id) {
    if (!this.edit) return;
    const pane = clone(this.edit.pane);
    if (id && THEMES[id]) {
      pane.theme = id;
      // a dark theme starts on true black (see-through on a mirror) with the theme's text colours; a light theme needs its own light background
      if (!themeIsDark(id)) delete pane.own_background; else if (pane.own_background === undefined) pane.own_background = true;
    } else { delete pane.theme; delete pane.own_background; }
    this._commit(pane);
  }

  /** Your mirrors by the way they hang, from their Screen orientation: { wide: [names], tall: [names] } (a mirror that does not say is left out). */
  _mirrorShapes() {
    const out = { wide: [], tall: [] };
    (this.state.displays || []).forEach((d) => {
      const e = this._ent(d, 'orientation'), now = e && e.st ? e.st.state : '';
      if (now === 'landscape' || now === 'landscape_reverse') out.wide.push(d.name);
      else if (now === 'portrait' || now === 'portrait_reverse' || now === 'auto') out.tall.push(d.name);
    });
    return out;
  }

  /** Turn the pane tall or wide. Widgets keep their size and move to the same share of the new canvas (ops.reshapePane). Undoable. */
  _setShape(wide) {
    if (!this.edit || ops.isWide(this.edit.pane) === !!wide) return;
    this._commit(ops.reshapePane(this.edit.pane, !!wide, this._grid()));
    this.toast((wide ? 'Now wide' : 'Now tall') + '. Widgets kept their size, so check the layout. Undo turns it back.');
  }

  /** Set (or clear, with null) one pane-level field such as background or brightness. Undoable, like every edit. */
  _setPaneField(key, value) {
    if (!this.edit) return;
    const pane = clone(this.edit.pane);
    if (value == null) delete pane[key]; else pane[key] = value;
    this._commit(pane);
  }

  _mirrorSwitch() {
    const box = h('input', { type: 'checkbox', onChange: () => { this.state.mirror = box.checked; this._scale = 0; this._applyMirror(); } });
    box.checked = !!this.state.mirror;
    return h('label', { class: 'switch', title: 'See it as on the mirror' }, box, 'Mirror view');
  }

  // the cream wall and the stand, only offered while Mirror view is on
  _standSwitch() {
    if (!this.state.mirror) return document.createDocumentFragment();
    const box = h('input', { type: 'checkbox', onChange: () => { this.state.stand = box.checked; this._scale = 0; this._applyMirror(); } });
    box.checked = !!this.state.stand;
    return h('label', { class: 'switch', title: 'Show the cream wall and the stand the mirror rests on' }, box, 'Stand & wall');
  }

  _applyMirror() {
    this.$('layout').classList.toggle('mirrorview', !!this.state.mirror);
    this.$('layout').classList.toggle('room', !!this.state.mirror && !!this.state.stand);
    this._renderDock();
    this._fitPreview();
  }

  _demoSwitch() {
    const box = h('input', { type: 'checkbox', onChange: () => { this.state.demo = box.checked; this._draw(); } });
    box.checked = !!this.state.demo;
    return h('label', { class: 'switch', title: 'Fill empty widgets with made-up data' }, box, 'Demo data');
  }

  _renderDock() {
    const dock = this.$('dock');
    dock.textContent = '';
    if (!this._shownPane()) return;
    if (!this.edit) {
      dock.append(h('div', { class: 'grp' }, h('button', { class: 'btn primary', onClick: () => this._startEdit() }, icon('edit'), 'Edit pane')),
        h('div', { class: 'grp' }, this._demoSwitch(), this._mirrorSwitch(), this._standSwitch(), this._forceButton()));
      return;
    }
    const e = this.edit, many = e.selected.length > 1;
    const menu = h('div', { class: 'menu', id: 'alignmenu' }, ALIGN_BUTTONS.map(([mode, label]) =>
      h('button', { class: 'btn icon ghost', title: label, 'aria-label': label, onClick: () => { this._align(mode); this._closeMenus(true); } }, icon(mode))));
    dock.append(h('div', { class: 'grp tools' },
      h('button', { class: 'btn primary', onClick: () => this._openDrawer('add') }, icon('plus'), 'Add'),
      h('button', { class: 'btn icon ghost', title: 'Undo', disabled: !e.undo.length, onClick: () => this._undo() }, icon('undo')),
      h('button', { class: 'btn icon ghost', title: 'Redo', disabled: !e.redo.length, onClick: () => this._redo() }, icon('redo')),
      this._dropdown(h('button', { class: 'btn icon ghost', title: many ? 'Align' : 'Select two or more items to align them', 'aria-label': 'Align', disabled: !many }, icon('align')), menu),
      ),
      h('div', { class: 'grp view' }, this._demoSwitch(), this._mirrorSwitch(), this._standSwitch(), this._forceButton()),
      h('div', { class: 'grp save' },
        e.dirty ? h('button', { class: 'btn', onClick: () => this._discard() }, 'Discard') : null,
        e.dirty ? h('button', { class: 'btn primary', onClick: () => this._save() }, icon('check'), 'Save')
          : h('button', { class: 'btn primary', title: 'Nothing changed. Leave the editor.', onClick: () => this._stopEdit() }, icon('check'), 'Done')));
  }

  /** The snap grid in pixels (10, 20, 40, or 0 for off). A builder setting kept in this browser, not in the pane file. */
  _grid() {
    try { const v = parseInt(localStorage.getItem('glass_panes_grid'), 10); if (ops.GRID_CHOICES.includes(v)) return v; } catch (e) { /* no storage: default */ }
    return ops.GRID;
  }

  /** Zoom the editor: 1 is "fit to screen"; the view then scrolls. Handles keep their screen size through --inv. */
  _setZoom(z) {
    this._zoom = z == null ? 1 : Math.min(ops.ZOOM_MAX, Math.max(1, Math.round(z * 100) / 100));
    this._scale = 0; this._fitPreview();
    const lbl = this.$('zoomlbl'); if (lbl) lbl.textContent = this._zoom === 1 ? 'Fit' : Math.round(this._zoom * 100) + '%';
  }

  _fitPreview() {
    const wrap = this.$('wrap'), preview = this.$('preview'), stage = this.$('stage'), overlay = this.$('overlay');
    if (!wrap || !preview) return;
    const cs = getComputedStyle(wrap);
    const availW = wrap.clientWidth - parseFloat(cs.paddingLeft) - parseFloat(cs.paddingRight) - 18;
    const W = ops.CANVAS_W, H = ops.CANVAS_H, wide = W > H;
    // the loop under the glass takes room too (a mirror hung on its side is on the wall, with no stand)
    const standShare = this.state.mirror && this.state.stand && !wide ? MIRROR_STAND : 0;
    const availH = wrap.clientHeight - parseFloat(cs.paddingTop) - parseFloat(cs.paddingBottom) - 18;
    // in mirror view the glass reaches past the display on every side
    const g = this.state.mirror ? (wide ? MIRROR_GLASS_WIDE : MIRROR_GLASS) : { left: 0, right: 0, top: 0, bottom: 0 };       // glass around the display, as a share of the display's size
    const gl = W * g.left, gr = W * g.right, gt = H * g.top, gb = H * g.bottom;
    const s = Math.max(0.05, Math.min(availW / (W + gl + gr), availH / ((H + gt + gb) * (1 + standShare)))) * (this._zoom || 1);
    if (Math.abs(s - this._scale) < 0.0005) return;
    this._scale = s;
    preview.style.width = Math.floor(W * s) + 'px';
    preview.style.height = Math.floor(H * s) + 'px';
    overlay.style.width = W + 'px'; overlay.style.height = H + 'px';
    this.$('layout').classList.toggle('wide-pane', wide);
    // the frame, the stand's metal and its corners are sized from the mirror's own width, so they scale with the view like the real thing
    const dev = this.$('device'), mirrorW = Math.min(W + gl + gr, H + gt + gb) * s;
    const thick = Math.max(3, Math.min(16, Math.round(mirrorW * 0.028)));
    dev.style.setProperty('--stand-h', Math.round((H + gt + gb) * standShare * s) + 'px');
    dev.style.setProperty('--stand-t', thick + 'px');
    dev.style.setProperty('--stand-r', Math.round(thick * 1.8) + 'px');
    dev.style.setProperty('--join', Math.max(3, Math.round(thick * 0.6)) + 'px');
    dev.style.setProperty('--frame', Math.max(2, Math.min(8, Math.round(mirrorW * 0.012))) + 'px');
    const glass = this.$('glass');
    glass.style.padding = this.state.mirror ? [gt, gr, gb, gl].map((v) => Math.round(v * s) + 'px').join(' ') : '';
    stage.style.cssText += `;position:absolute;left:0;top:0;transform-origin:top left;transform:scale(${s})`;
    overlay.style.transform = `scale(${s})`;
    overlay.style.setProperty('--inv', String(1 / s));          // lets handles and outlines keep the same size on screen at any zoom
  }

  _reportFit() {
    if (!this.renderer) return;
    const bad = this.renderer.checkOverflow();
    const el = this.$('fit');
    el.textContent = '';
    if (!this._shownPane()) return;
    el.append(bad.length
      ? h('span', { class: 'pill bad', title: ops.misfitNames(bad, (this._shownPane() || {}).widgets || [], (w) => this._label(w)).join(', ') }, bad.length + (bad.length > 1 ? ' items do' : ' item does') + ' not fit')
      : h('span', { class: 'pill good' }, h('span', { class: 'dot' }), 'Everything fits'));
  }

  // ---------------------------------------------------------------- edit mode
  _startEdit() {
    if (!this.state.pane) return;
    this.edit = { pane: clone(this.state.pane), bindings: clone(this._boundSlots()), undo: [], redo: [], selected: [], dirty: false, edgeOk: new Set(), sample: new Set() };
    // where each widget was when editing began: a drag can always land there again (see _dragNext)
    this.edit.origin = new Map((this.state.pane.widgets || []).map((w) => [w.id, { x: w.x, y: w.y, w: w.w, h: w.h }]));
    // with nothing selected the panel on the right shows this pane's settings, or the Add panel: an empty pane starts on Add
    this._paneView = (this.edit.pane.widgets || []).length ? 'pane' : 'add';
    this._draw();
    clearInterval(this._syncTimer);
    this._syncTimer = setInterval(() => this._syncOverlay(), 450);
    this.focus();
  }

  _stopEdit(quiet) {
    clearInterval(this._syncTimer);
    this.edit = null;
    if (this._zoom > 1) this._setZoom(1);                  // the zoom controls live in the edit toolbar, so the viewer goes back to Fit
    this._closeDrawer();
    if (!quiet) this._draw();
  }

  _discard() {
    if (this.edit.dirty && !confirm('Throw away your changes to this pane?')) return;
    this._stopEdit();
  }

  async _save() {
    const e = this.edit;
    if (!e || !e.dirty) return;
    const loops = findRuleLoops(e.pane.widgets);
    if (loops.length) {
      const name = (id) => { const x = e.pane.widgets.find((y) => y.id === id); return x ? (x.name || x.type) : id; };
      this.toast('Can’t save: ' + loops[0].map(name).join(' → ') + ' each wait for the other. Change one of their When it shows rules.', true);
      return;
    }
    try {
      const id = e.pane.id;
      await this.ws({ type: 'glass_panes/panes/save', pane: e.pane });
      // keep only the entities of widgets that still exist
      const mine = {};
      e.pane.widgets.forEach((w) => { if (hasBinding(e.bindings[w.id])) mine[w.id] = e.bindings[w.id]; });
      // read again: the command replaces every pane's entities, and another tab or an assistant may have changed some since this page loaded
      const all = clone((await this.ws({ type: 'glass_panes/bindings/get' })).bindings || {});
      if (Object.keys(mine).length) all[id] = mine; else delete all[id];
      await this.ws({ type: 'glass_panes/bindings/set', bindings: all });
      this.toast('Saved');
      const demo = this.state.demo;
      this._stopEdit(true);
      await this._reload();
      await this._select(id);
      this.state.demo = demo;                  // keep the Demo data setting you had while editing
      this._draw();
    } catch (err) { this.fail(err); }
  }

  /** Record a change: remember the old state for undo, then show the new one. */
  _commit(pane, bindings) {
    const e = this.edit;
    e.undo.push(JSON.stringify({ pane: e.pane, bindings: e.bindings }));
    if (e.undo.length > 100) e.undo.shift();
    e.redo = [];
    const before = new Map(e.pane.widgets.map((w) => [w.id, w]));
    const changed = pane.widgets.filter((w) => { const o = before.get(w.id); return !o || ['x', 'y', 'w', 'h', 'auto_height'].some((k) => o[k] !== w[k]); }).map((w) => w.id);
    e.pane = pane;
    if (bindings) e.bindings = bindings;
    e.dirty = true;
    const ids = new Set(pane.widgets.map((w) => w.id));
    e.selected = e.selected.filter((id) => ids.has(id));
    this._draw();
    this._showNotice([]);
    if (changed.length) setTimeout(() => this._checkEdges(changed), 150);       // once the engine has placed everything
  }

  // Items may go to the very edge. Anything reaching into the outer strip gets a heads-up, because a mirror's frame can hide it.
  _checkEdges(ids) {
    const e = this.edit;
    if (!e) return;
    const offenders = [];
    ids.forEach((id) => {
      const w = this._widget(id);
      if (!w) return;
      const outside = ops.outsideSafe(this._rectOf(w));
      if (!outside) e.edgeOk.delete(id);
      else if (!e.edgeOk.has(id)) offenders.push(w);
    });
    this._showNotice(offenders);
  }

  _showNotice(offenders) {
    const box = this.$('notice');
    box.textContent = '';
    if (!offenders.length) return;
    const names = offenders.map((w) => this._label(w)).join(', ');
    box.append(h('div', { class: 'notice' },
      h('b', { text: 'At the frame edge' }),
      h('div', { class: 'hint', text: names + (offenders.length > 1 ? ' are' : ' is') + ' in the outer ' + ops.SAFE + ' px, which the frame can hide.' }),
      h('div', { class: 'row' },
        h('button', { class: 'btn primary sm', onClick: () => { offenders.forEach((w) => this.edit.edgeOk.add(w.id)); this._showNotice([]); } }, 'Keep at the edge'),
        h('button', { class: 'btn sm', onClick: () => {
          const pane = clone(this.edit.pane);
          pane.widgets = pane.widgets.map((w) => (offenders.some((o) => o.id === w.id) ? ops.pulledInside(w, this._rectOf(w)) : w));
          this._commit(pane);
        } }, 'Pull inside'))));
  }

  _restore(json) {
    const e = this.edit, s = JSON.parse(json);
    e.pane = s.pane; e.bindings = s.bindings; e.dirty = true;
    const ids = new Set(e.pane.widgets.map((w) => w.id));
    e.selected = e.selected.filter((id) => ids.has(id));
    this._draw();
  }

  _undo() {
    const e = this.edit;
    if (!e || !e.undo.length) return;
    e.redo.push(JSON.stringify({ pane: e.pane, bindings: e.bindings }));
    this._restore(e.undo.pop());
  }

  _redo() {
    const e = this.edit;
    if (!e || !e.redo.length) return;
    e.undo.push(JSON.stringify({ pane: e.pane, bindings: e.bindings }));
    this._restore(e.redo.pop());
  }

  _selectWidgets(ids, view) {
    this.edit.selected = ids;
    if (view) this._paneView = view;                    // 'add' from "+ Add" and the back link; otherwise letting go shows the pane's settings
    else if (ids.length) this._paneView = 'pane';
    this._syncOverlay();
    this._renderChrome();
  }

  _boundIds(widgetId) {
    const b = (this.edit && this.edit.bindings[widgetId]) || {};
    return Object.entries(b).filter(([slot]) => !isWhenSlot(slot)).map(([, v]) => v).flat().map((v) => (typeof v === 'string' ? v : v && v.entity)).filter(Boolean);
  }

  // where a widget really is right now (the engine places flowing and self-sizing widgets), in canvas pixels
  _rectOf(w) {
    const inst = this.renderer.mounted.find((m) => m.spec.id === w.id);
    const r = inst && inst.root;
    // a widget switched off keeps its place (the engine hides it, it does not remove it), so it is shown as a dashed ghost where it would be
    if (r && r.offsetWidth > 0 && r.offsetHeight > 0) return { x: r.offsetLeft, y: r.offsetTop, w: r.offsetWidth, h: r.offsetHeight, ghost: r.classList.contains('gp-hidden') };
    return { x: w.x, y: w.y, w: w.w, h: Math.max(w.h, 40), ghost: true };
  }

  /** The widget toolbar sits over the box's right edge; a box too near the canvas' left side for it (a narrow one at x 0, say) gets
   *  it over its left edge instead, so it is not cut off (a user on the latest release, Dec 3: only "grid" of "Month grid" showed). */
  _toolSide(box, x, w) {
    const bar = box.querySelector('.wtool');
    box.classList.toggle('toolleft', !!bar && bar.offsetWidth > 0 && x + w < bar.offsetWidth);
  }

  _buildOverlay() {
    const overlay = this.$('overlay');
    overlay.textContent = '';
    if (!this.edit) return;
    overlay.append(h('div', { class: 'safe', title: 'Safe zone' }));
    // the mirror app plays a video full screen over everything, whatever its box: show that honestly (pointer events pass through)
    if (this.edit.pane.widgets.some((w) => w.type === 'video')) {
      overlay.append(h('div', { class: 'vidfull' }, h('span', { text: 'On the mirror, the video covers this whole pane.' })));
    }
    // a lot moving at once lags on the mirror: say so where it is built, before someone wonders why (pointer events pass through)
    const motion = ops.motionLoad(this.edit.pane);
    if (motion.heavy) {
      overlay.append(h('div', { class: 'motionwarn', role: 'note' }, h('span', { text: 'Lots of motion here (' + motion.parts.join(', ') + '). It may lag on the mirror. Fewer moving widgets help.' })));
    }
    this.edit.pane.widgets.forEach((w) => {
      overlay.append(h('div', { class: 'box', 'data-id': w.id, title: 'Tap again to pick the widget underneath.', tabindex: 0, role: 'button', 'aria-label': this._label(w),
        onKeyDown: (ev) => {            // Tab reaches each widget; Enter or Space picks it (Shift adds it to the picked ones), arrows then move it
          if (ev.target !== ev.currentTarget || (ev.key !== 'Enter' && ev.key !== ' ')) return;
          ev.preventDefault();
          const sel = this.edit.selected;
          this._selectWidgets(ev.shiftKey ? (sel.includes(w.id) ? sel.filter((x) => x !== w.id) : [...sel, w.id]) : [w.id]);
        } },
        h('span', { class: 'tagname', text: this._label(w) }),
        h('span', { class: 'why' }),
        h('button', { class: 'x', title: 'Remove' }, icon('x')),
        h('button', { class: 'eye', title: 'Preview only: Follow rules, Show, Hide. Not saved.' }, icon('eye')),
        ['nw', 'ne', 'sw', 'se'].map((c) => h('span', { class: 'handle', 'data-h': c })),
        this._widgetToolbar(w)));
    });
    this._syncOverlay();
  }

  /** The small toolbar on the selected widget (shown by CSS on a lone selection): its look, copy, forward/back, remove. */
  _widgetToolbar(w) {
    const looks = ((this.state.registry || {})[w.type] || {}).looks || [];
    const dflts = this._optDefaults(w.type);
    const bar = h('span', { class: 'wtool', role: 'toolbar', 'aria-label': 'Widget actions' });
    if (looks.length) {
      const cur = ops.lookOf(w, looks, dflts);
      bar.append(h('select', { class: 'wlook', title: 'Look', 'aria-label': 'Look',
        onChange: (ev) => this._patch(w.id, (x) => { const y = ops.withLook(x, looks, ev.target.value, dflts); Object.keys(x).forEach((k) => delete x[k]); Object.assign(x, y); }) },
      cur ? null : h('option', { value: '', text: 'Custom', selected: true, disabled: true }),
      ops.shownLooks(looks, cur, devMode()).map((l) => h('option', { value: l.id, selected: l.id === cur, text: l.label }))));
    }
    bar.append(
      h('button', { title: 'Duplicate', 'aria-label': 'Duplicate', onClick: () => this._duplicateWidgets([w.id]) }, icon('copy')),
      h('button', { title: 'Bring forward', 'aria-label': 'Bring forward', onClick: () => this._restack(w.id, 'up') }, icon('front')),
      h('button', { title: 'Send back', 'aria-label': 'Send back', onClick: () => this._restack(w.id, 'down') }, icon('back')),
      h('button', { class: 'danger', title: 'Remove', 'aria-label': 'Remove', onClick: () => this._removeWidgets([w.id]) }, icon('trash')));
    return bar;
  }

  _syncOverlay() {
    if (!this.edit || this._dragging) return;
    const overlay = this.$('overlay');
    overlay.classList.toggle('jiggle', this.edit.selected.length === 0);
    const byId = new Map(this.edit.pane.widgets.map((w) => [w.id, w]));
    overlay.querySelectorAll('.box').forEach((box) => {
      const w = byId.get(box.dataset.id);
      if (!w) return;
      const r = this._rectOf(w);
      box.style.left = r.x + 'px'; box.style.top = r.y + 'px'; box.style.width = r.w + 'px'; box.style.height = Math.max(r.h, 36) + 'px';
      box.classList.toggle('ghost', r.ghost);
      this._syncEye(box, w);
      box.classList.toggle('sel', this.edit.selected.includes(w.id));
      box.setAttribute('aria-pressed', String(this.edit.selected.includes(w.id)));
      box.classList.toggle('toolbelow', r.y < 120);
      this._toolSide(box, r.x, r.w);
      this.$('overlay').classList.toggle('multi', this.edit.selected.length > 1);
      const entityIds = this._boundIds(w.id);
      const explain = r.ghost && entityIds.length > 0 && !this.edit.sample.has(w.id);
      const opts = w.options || {};
      const noMedia = (w.type === 'image' && !opts.media && !opts.asset && !this._boundIds(w.id).length) || (w.type === 'slideshow' && !opts.folder) || (w.type === 'video' && !opts.media && !(opts.sources || []).length);
      const needs = this._useMock(w) ? '' : ops.missingBinding(w, this.edit.bindings[w.id], this.state.registry);
      const status = this.renderer.statusOf(w.id);
      const ruleOff = !!status && status.state === 'off' && status.why === 'rule';         // switched off by its Show when rule
      // a dashboard taller than its box even at the smallest zoom (dashboard.js marks it): the bottom is cut off on the mirror
      const inst = w.type === 'ha_dashboard' && this.renderer.mounted.find((m) => m.spec.id === w.id);
      const short = !!(inst && inst.root && inst.root.dataset.fit === 'short');
      box.classList.toggle('bound', explain || noMedia || ruleOff || !!needs || short);
      if (explain || noMedia || ruleOff || needs || short) {
        const why = box.querySelector('.why');
        const text = short ? 'Doesn’t fit: even at 75% the bottom is cut off. Make the box taller, pick a shorter view, or give it its own pane.'
          : ruleOff ? 'Hidden now by its When it shows rule. Use the eye to preview it.'
          : needs ? needs.charAt(0).toUpperCase() + needs.slice(1) + '. Pick it in the panel on the right.'
          : noMedia ? (w.type === 'video' ? 'Choose a video in the panel on the right' : w.type === 'slideshow' ? 'Type a photo folder in the panel on the right' : 'Choose a picture in the panel on the right')
            : ops.whyEmpty(w.type, entityIds, (this._hass && this._hass.states) || {});
        if (why.textContent !== text) why.textContent = text;
      }
    });
  }

  // ---------------------------------------------------------------- dragging
  _pointerDown(e) {
    if (!this.edit || e.button > 0) return;
    // an inline text editor open elsewhere: this press commits it (and nothing else), so clicking away saves
    const openEdit = this.shadowRoot.querySelector('.inlineedit');
    if (openEdit && !openEdit.contains(e.target)) { e.preventDefault(); if (openEdit.__finish) openEdit.__finish(true); return; }
    const box = e.target.closest('.box');
    if (!box) { this._selectWidgets([]); return; }
    const id = box.dataset.id;
    if (e.target.closest('.x')) { this._removeWidgets([id]); e.preventDefault(); return; }
    if (e.target.closest('.eye')) { this._cycleForce(id); e.preventDefault(); return; }
    if (e.target.closest('.wtool') || e.target.closest('.inlineedit')) return;
    const additive = e.shiftKey || e.ctrlKey || e.metaKey;
    let sel = this.edit.selected;
    // Widgets can sit on top of each other (an empty one, like Now playing with nothing playing, is easily covered by the one that slid up
    // into its place). Everything under the pointer, in a fixed order, so clicking again steps through all of them.
    const order = new Map(this.edit.pane.widgets.map((x, i) => [x.id, i]));
    const under = this.shadowRoot.elementsFromPoint(e.clientX, e.clientY)
      .filter((n) => n.classList && n.classList.contains('box')).map((n) => n.dataset.id).sort((a, b) => order.get(a) - order.get(b));
    const stacked = under.length > 1 && !additive ? under : null;
    // a second press on the same lone widget within 350 ms is a double-click: edit Text/Message in place (stacked widgets keep click-to-cycle)
    const now = Date.now();
    const dbl = this._lastDown && this._lastDown.id === id && now - this._lastDown.t < 350 && !e.target.closest('.handle') && !stacked;
    this._lastDown = { id, t: now };
    if (dbl) {
      const dw = this._widget(id);
      if (dw && ['text', 'message'].includes(dw.type)) { this._lastDown = null; this._selectWidgets([id]); this._editTextInline(dw, box); e.preventDefault(); return; }
    }
    if (e.altKey && stacked) {                                           // Alt-click: straight to the next one underneath
      const at = sel.length === 1 ? stacked.indexOf(sel[0]) : -1;
      this._selectWidgets([stacked[(at + 1) % stacked.length]]);
      e.preventDefault();
      return;
    }
    const cycle = stacked && sel.length === 1 && sel[0] === id ? stacked : null;   // a plain click on the one already selected
    if (additive) sel = sel.includes(id) ? sel.filter((x) => x !== id) : [...sel, id];
    else if (!sel.includes(id)) sel = [id];
    this._selectWidgets(sel);
    if (!sel.includes(id)) return;
    const handle = e.target.closest('.handle');
    const rects = new Map();
    sel.forEach((sid) => { const w = this.edit.pane.widgets.find((x) => x.id === sid); if (w) rects.set(sid, this._rectOf(w)); });
    this._drag = { mode: handle ? 'resize' : 'move', handle: handle && handle.dataset.h, id, x: e.clientX, y: e.clientY, rects, active: false, cycle };
    try { this.$('overlay').setPointerCapture(e.pointerId); } catch (err) { /* the drag still works without capture */ }
    e.preventDefault();
  }

  // a widget whose main text has an explicit size (text, message, a sized clock...) scales that size when the box is resized by its height
  _scalesText(w) { return w && !w.auto_height && !['divider', 'image', 'video'].includes(w.type) && w.style && typeof w.style.size === 'number'; }
  _scaledSize(w, oldH, newH) { return Math.max(8, Math.min(400, Math.round(w.style.size * (newH / Math.max(1, oldH))))); }

  /**
   * Where a dragged widget lands. A drag snaps to where the widget began, to the canvas' edges and middle and the other widgets'
   * edges and middles (ops.guideLines), and otherwise to the grid; Alt held down snaps to nothing (any pixel). When several are
   * moved, the one under the pointer decides and the others move by the same amount.
   */
  _dragNext(d, w, rect, dx, dy, e) {
    const free = !!e.altKey;
    const grid = free ? 0 : this._grid();
    if (!d.lines) {
      const ids = [...d.rects.keys()];
      d.lines = ops.guideLines(this.edit.pane.widgets.filter((x) => !ids.includes(x.id)).map((x) => this._rectOf(x)).filter((r) => r && !r.ghost));
    }
    // close enough to stick: 8 px on the screen, but never so wide that the grid between two guides cannot be reached
    const reach = 8 / Math.max(0.05, this._scale);
    const near = free ? 0 : (grid > 0 ? Math.min(reach, grid * 0.4) : reach);
    const first = (id) => (this.edit.origin && this.edit.origin.get(id)) || null;
    if (d.mode === 'resize') return ops.resized(w, rect, d.handle, dx, dy, grid, free ? null : d.lines, near, first(w.id));
    const lead = d.rects.get(d.id) || rect;
    const by = ops.snappedMove(lead, dx, dy, grid, free ? null : d.lines, near, first(d.id));
    return ops.moved(w, rect, by.dx, by.dy, 0, ops.followsAny(w, [...d.rects.keys()]));
  }

  _pointerMove(e) {
    const d = this._drag;
    if (!d) return;
    const dx = (e.clientX - d.x) / this._scale, dy = (e.clientY - d.y) / this._scale;
    if (!d.active) {
      if (Math.hypot(e.clientX - d.x, e.clientY - d.y) < 4) return;
      d.active = true; this._dragging = true;
      this.$('overlay').classList.remove('jiggle');
    }
    const overlay = this.$('overlay');
    const widgets = this.edit.pane.widgets;
    d.rects.forEach((rect, id) => {
      if (d.mode === 'resize' && id !== d.id) return;
      const w = widgets.find((x) => x.id === id);
      const box = overlay.querySelector('.box[data-id="' + id.replace(/"/g, '') + '"]');
      if (!w || !box) return;
      const next = this._dragNext(d, w, rect, dx, dy, e);
      const hh = next.auto_height ? rect.h : next.h;
      box.classList.add('dragging');
      box.style.left = next.x + 'px'; box.style.top = next.y + 'px'; box.style.width = next.w + 'px'; box.style.height = Math.max(hh, 36) + 'px';
      this._toolSide(box, next.x, next.w);
      // resize of a sized-text widget: grow the real text live so you can judge it (committed on drop)
      if (d.mode === 'resize' && this._scalesText(w)) {
        const real = this.$('stage').querySelector('[data-widget="' + id.replace(/"/g, '') + '"]');
        if (real) { real.style.fontSize = this._scaledSize(w, rect.h, next.h) + 'px'; d.sized = real; }
      }
      // the real widget follows a move (a transform only: nothing is saved and nothing re-renders until the drop)
      if (d.mode === 'move') {
        const real = this.$('stage').querySelector('[data-widget="' + id.replace(/"/g, '') + '"]');
        if (real) { real.style.translate = (next.x - rect.x) + 'px ' + (next.y - rect.y) + 'px'; d.moved = d.moved || new Set(); d.moved.add(real); }
      }
    });
  }

  _pointerUp(e, cancelled) {
    const d = this._drag;
    this._drag = null;
    if (!d) return;
    try { this.$('overlay').releasePointerCapture(e.pointerId); } catch (err) { /* already released */ }
    this._dragging = false;
    if (d.moved) d.moved.forEach((el) => { el.style.translate = ''; });
    if (d.sized) d.sized.style.fontSize = '';
    if (!d.active || cancelled) {
      if (!cancelled && !d.active && d.cycle && !d.handle) this._selectWidgets([d.cycle[(d.cycle.indexOf(d.id) + 1) % d.cycle.length]]);   // clicked again, did not drag: the next one underneath
      this._buildOverlay();
      return;
    }
    const dx = (e.clientX - d.x) / this._scale, dy = (e.clientY - d.y) / this._scale;
    const pane = clone(this.edit.pane);
    pane.widgets = pane.widgets.map((w) => {
      const rect = d.rects.get(w.id);
      if (!rect) return w;
      if (d.mode === 'resize') {
        if (w.id !== d.id) return w;
        const next = this._dragNext(d, w, rect, dx, dy, e);
        if (this._scalesText(w) && next.h !== rect.h) { const size = this._scaledSize(w, rect.h, next.h); return { ...next, style: { ...w.style, size } }; }
        return next;
      }
      return this._dragNext(d, w, rect, dx, dy, e);
    });
    // a widget dragged well past the widget it was placed below is unlinked (ops.moved): say so, with the way back
    const before = this.edit.pane.widgets;
    const freed = d.mode === 'move' ? pane.widgets.filter((w) => !w.flow && (before.find((x) => x.id === w.id) || {}).flow) : [];
    this._commit(pane);
    if (freed.length) {
      const name = (w) => (w && (w.name || this._label(w))) || '';
      const anchor = before.find((x) => x.id === [].concat(before.find((x) => x.id === freed[0].id).flow.after)[0]);
      this.toast(name(freed[0]) + ' is no longer placed below ' + (name(anchor) || 'the widget above') + '. Undo puts it back.');
    }
  }

  /** An editable box laid over the widget: Text edits options.text, Message edits options.lines (one per line). Enter or blur saves, Escape cancels. */
  _editTextInline(w, box) {
    if (box.querySelector('.inlineedit')) return;
    const o = w.options || {};
    const value = w.type === 'message' ? (o.lines || []).join('\n') : (o.text || '');
    const ta = h('textarea', { class: 'inlineedit', spellcheck: 'false' });
    ta.value = value;
    ta.style.fontSize = ((w.style && w.style.size) || 32) + 'px';
    ta.style.textAlign = (w.style && w.style.align) || 'left';
    box.append(ta);
    this.$('overlay').classList.add('editingtext');
    let done = false;
    const finish = (save) => {
      if (done) return; done = true;
      this.$('overlay').classList.remove('editingtext');
      if (save) {
        const v = ta.value;
        this._patch(w.id, (x) => {
          x.options = { ...(x.options || {}) };
          if (w.type === 'message') x.options.lines = v.split('\n').map((s) => s.trim()).filter(Boolean);
          else x.options.text = v;
        });
      } else { ta.remove(); }
    };
    ta.addEventListener('keydown', (ev) => {
      ev.stopPropagation();                                              // the canvas key shortcuts (Delete, arrows) must not fire while typing
      if (ev.key === 'Escape') { ev.preventDefault(); finish(false); }
      else if (ev.key === 'Enter' && (w.type === 'text' || ev.ctrlKey || ev.metaKey)) { ev.preventDefault(); finish(true); }
    });
    ta.__finish = finish;                                              // so a pointerdown elsewhere can commit this editor
    ta.addEventListener('blur', () => finish(true));
    ta.addEventListener('pointerdown', (ev) => ev.stopPropagation());   // clicking in the field must not start a drag or reselect
    setTimeout(() => { ta.focus(); ta.select(); }, 0);
  }

  /** A button that opens a small menu: aria-expanded follows it, Escape or a click outside closes it, focus goes back to the button. */
  _dropdown(btn, menu) {
    const wrap = h('div', { class: 'menuwrap' }, btn, menu);
    btn.setAttribute('aria-haspopup', 'true');
    btn.setAttribute('aria-expanded', 'false');
    btn.addEventListener('click', () => {
      const open = !menu.classList.contains('open');
      this._closeMenus();
      if (!open) return;
      menu.classList.add('open');
      btn.setAttribute('aria-expanded', 'true');
      this._openMenu = { btn, menu, wrap };
      const first = menu.querySelector('button:not([disabled]), select, input');
      if (first) first.focus();
    });
    return wrap;
  }

  _closeMenus(focusBack = false) {
    const m = this._openMenu;
    if (!m) return;
    this._openMenu = null;
    m.menu.classList.remove('open');
    m.btn.setAttribute('aria-expanded', 'false');
    if (focusBack && m.btn.isConnected) m.btn.focus();
  }

  _keyDown(e) {
    if (e.key === 'Escape' && this._openMenu) { e.preventDefault(); this._closeMenus(true); return; }
    if (!this.edit) return;
    const t = e.composedPath()[0];
    if (t && /^(INPUT|TEXTAREA|SELECT)$/.test(t.tagName)) return;
    const mod = e.ctrlKey || e.metaKey;
    if (mod && e.key.toLowerCase() === 'z') { e.preventDefault(); if (e.shiftKey) this._redo(); else this._undo(); return; }
    if (mod && e.key.toLowerCase() === 'y') { e.preventDefault(); this._redo(); return; }
    if (e.key === 'Escape') { if (this.$('drawer').classList.contains('open')) this._closeDrawer(); else this._selectWidgets([]); return; }
    const sel = this.edit.selected;
    if (!sel.length) return;
    if (e.key === 'Delete' || e.key === 'Backspace') { e.preventDefault(); this._removeWidgets(sel); return; }
    const step = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1] }[e.key];
    if (step) {
      e.preventDefault();
      const pane = clone(this.edit.pane);
      // one grid step from where it is (it used to jump onto the grid, so a widget off the grid could never be nudged back); Shift = 1 px
      const by = e.shiftKey ? 1 : (this._grid() || 1);
      pane.widgets = pane.widgets.map((w) => (sel.includes(w.id) ? ops.moved(w, this._rectOf(w), step[0] * by, step[1] * by, 0, ops.followsAny(w, sel)) : w));
      this._commit(pane);
    }
  }

  // ---------------------------------------------------------------- changing widgets
  _widget(id) { return this.edit.pane.widgets.find((w) => w.id === id); }

  _patch(id, fn) {
    const pane = clone(this.edit.pane);
    const w = pane.widgets.find((x) => x.id === id);
    if (!w) return;
    fn(w);
    this._commit(pane);
  }

  _removeWidgets(ids) {
    const pane = clone(this.edit.pane), bindings = clone(this.edit.bindings);
    ids.forEach((id) => { pane.widgets = ops.removeWidget(pane.widgets, id); delete bindings[id]; });
    this.edit.selected = [];
    this._commit(pane, bindings);
  }

  /** The Time zone box of a Clock or Date widget: type a place (the browser suggests the names), or leave it empty for the display's own zone. */
  _timezoneField(box, w) {
    let zones;
    try { zones = Intl.supportedValuesOf('timeZone'); } catch (e) { zones = ['America/New_York', 'America/Chicago', 'America/Denver', 'America/Los_Angeles', 'Europe/London', 'Europe/Paris', 'Asia/Tokyo', 'Australia/Sydney', 'UTC']; }
    const current = (w.options || {}).timezone || '';
    const input = h('input', { class: 'field', type: 'text', list: 'gp-tzlist', 'data-option': 'timezone', value: current, autocomplete: 'off', spellcheck: 'false',
      placeholder: 'The mirror’s own time zone',
      onChange: () => {
        const v = input.value.trim();
        if (v && !validZone(v)) { this.toast('“' + v + '” is not a time zone name. Try one like America/Chicago.', true); input.value = current; return; }
        this._patch(w.id, (x) => { x.options = { ...(x.options || {}) }; if (!v) delete x.options.timezone; else x.options.timezone = v; });
      } });
    box.append(h('label', { class: 'lbl', text: 'Time zone' }), input,
      h('datalist', { id: 'gp-tzlist' }, zones.map((z) => h('option', { value: z }))),
      h('div', { class: 'hint', text: 'Leave empty for the mirror’s time zone, or type a place like Asia/Tokyo.' }));
  }

  /** The pane schema's $defs, fetched once; null until it arrives (the inspector redraws then). */
  _ensureSchema() {
    if (this._schemaDefs) return this._schemaDefs;
    if (!this._schemaLoading) {
      this._schemaLoading = fetch('/glass_panes/schema/pane.schema.json')
        .then((r) => { if (!r.ok) throw new Error(r.status); return r.json(); })
        .then((s) => { this._schemaError = false; this._schemaDefs = s.$defs || {}; this._renderInspector(); })
        .catch(() => { this._schemaError = true; this._renderInspector(); });
    }
    return null;
  }

  /** Each option's default for a widget type: from the schema once it is loaded, and the hand-made choices' defaults meanwhile. */
  _optDefaults(type) {
    const out = {};
    (CHOICES[type] || []).forEach(([k, , , d]) => { out[k] = d; });
    (TOGGLES[type] || []).forEach(([k, , d]) => { out[k] = d; });
    const def = (this._schemaDefs || {})['opt_' + type];
    Object.entries((def && def.properties) || {}).forEach(([k, p]) => { if (p.default !== undefined) out[k] = p.default; });
    return out;
  }

  /** The opacity slider (one element list, so it can be spread into a section). */
  _opacityRow(style, setStyle) {
    const pct = Math.round((style.opacity == null ? 1 : style.opacity) * 100);
    const out = h('span', { class: 'hint volout', text: pct + '%' });
    return [h('label', { class: 'lbl', text: 'Opacity' }),
      h('div', { class: 'row', style: 'gap:8px;flex-wrap:nowrap' },
        h('input', { type: 'range', min: 10, max: 100, step: 5, value: pct, style: 'flex:1', 'aria-label': 'Opacity',
          onInput: (ev) => { out.textContent = ev.target.value + '%'; },
          onChange: (ev) => { const v = parseInt(ev.target.value, 10); setStyle('opacity', v >= 100 ? null : v / 100); } }), out)];
  }

  /** One option drawn from the schema (ops.optionFields): a checkbox, a choice (buttons when there are 2 or 3), a number, text, ticks or a list. */
  _optionRow(w, f) {
    const opts = w.options || {};
    const apply = (raw) => {
      const v = ops.optionValue(f, raw);
      if (v === null) { this.toast(f.label + ': that does not fit. ' + f.hint); this._renderInspector(); return; }
      this._patch(w.id, (x) => { x.options = { ...(x.options || {}) }; if (v === undefined || v === f.dflt) delete x.options[f.key]; else x.options[f.key] = v; });
    };
    const shown = opts[f.key] !== undefined ? opts[f.key] : f.dflt;
    const words = (v) => String(v).replace(/_/g, ' ');
    const row = h('div', { class: 'opt', 'data-opt': f.key });
    if (f.kind === 'bool') {
      row.append(h('label', { class: 'check', title: f.hint }, h('input', { type: 'checkbox', checked: !!shown, onChange: (ev) => apply(ev.target.checked) }), f.label));
      return row;
    }
    row.append(h('label', { class: 'lbl', text: f.label }));
    if (f.kind === 'enum' && f.values.length <= 3 && f.dflt !== undefined) {
      row.append(h('div', { class: 'seg', 'data-option': f.key }, f.values.map((v, i) => h('button', { class: v === shown ? 'on' : '', 'data-value': v, onClick: () => apply(i), text: words(v) }))));
    } else if (f.kind === 'enum') {
      row.append(h('select', { class: 'field', onChange: (ev) => (ev.target.value === '' ? apply(undefined) : apply(ev.target.value)) },
        f.dflt === undefined ? h('option', { value: '', text: 'Default', selected: shown === undefined }) : null,
        f.values.map((v, i) => h('option', { value: i, selected: v === shown, text: words(v) + (v === f.dflt ? ' (default)' : '') }))));
    } else if (f.kind === 'int' || f.kind === 'number') {
      row.append(h('input', { class: 'field', type: 'number', min: f.min, max: f.max, step: f.kind === 'int' ? 1 : 'any', value: opts[f.key] !== undefined ? opts[f.key] : '',
        placeholder: f.dflt !== undefined ? String(f.dflt) : 'Auto', onChange: (ev) => apply(ev.target.value) }));
    } else if (f.kind === 'text') {
      row.append(h('input', { class: 'field', type: 'text', maxlength: f.max, value: opts[f.key] || '', placeholder: f.dflt !== undefined ? String(f.dflt) : '', onChange: (ev) => apply(ev.target.value) }));
    } else if (f.kind === 'multi') {
      const cur = shown || [];
      row.append(h('div', { class: 'grid2' }, f.values.map((v) => h('label', { class: 'check' },
        h('input', { type: 'checkbox', checked: cur.includes(v), onChange: (ev) => apply(ev.target.checked ? cur.concat(v) : cur.filter((x) => x !== v)) }), words(v)))));
    } else if (f.kind === 'list') {
      row.append(h('textarea', { class: 'field', rows: 3, placeholder: 'One per line', onChange: (ev) => apply(ev.target.value) }, (opts[f.key] || []).join('\n')));
    }
    if (f.hint) row.append(h('div', { class: 'hint', text: f.hint }));
    return row;
  }

  /**
   * "More options": every option of the widget's type that has no control above (the basics, the looks, the hand-made ones),
   * built from the pane schema (ops.optionFields). Until the schema arrives the section is simply not there.
   */
  _moreOptions(box, w) {
    if (!this._ensureSchema()) {
      if (this._schemaError) box.append(this._loadFailed('this widget’s other options', () => { this._schemaLoading = null; this._schemaError = false; this._ensureSchema(); this._renderInspector(); }));
      return;
    }
    const reg = this.state.registry[w.type] || {};
    const shownAbove = (k) => !reg.basics || reg.basics.includes(k);           // hand-made switches outside the basics are offered here instead
    const skip = ['text', 'lines', 'media', 'asset', 'sources', 'folder', 'icon', 'columns', 'pieces'].concat(w.type === 'rss' ? ['url'] : [], w.type === 'ha_dashboard' ? ['path'] : [], w.type === 'ha_card' ? ['card', 'templates', 'source'] : [])
      .concat((TOGGLES[w.type] || []).map((t) => t[0]).filter(shownAbove), (CHOICES[w.type] || []).map((c) => c[0]).filter(shownAbove),
        w.type === 'clock' || w.type === 'date' ? ['timezone'] : [], reg.basics || [], (reg.looks || []).flatMap((l) => Object.keys(l.options || {})));
    const fields = ops.optionFields(this._schemaDefs['opt_' + w.type], skip);
    if (!fields.length) return;
    // remember open/closed the moment the heading is clicked (the 'toggle' event comes a little later, and a quick edit
    // re-draws the inspector before it: the section would close under the person's hands)
    const more = h('details', { class: 'more', open: this._moreOpen === true },
      h('summary', { class: 'lbl', text: 'More options (' + fields.length + ')', onClick: () => { this._moreOpen = !more.open; } }));
    more.addEventListener('toggle', () => { if (more.isConnected) this._moreOpen = more.open; });
    fields.forEach((f) => more.append(this._optionRow(w, f)));
    box.append(more);
  }

  /** Bring a widget over ('up') or under ('down') the widgets it overlaps, as one undoable step (ops.restacked). */
  _restack(id, dir) {
    if (!this.edit) return;
    const pane = clone(this.edit.pane);
    const rects = new Map(pane.widgets.map((w) => [w.id, this._rectOf(w)]));
    pane.widgets = ops.restacked(pane.widgets, id, rects, dir);
    this._commit(pane);
  }

  _duplicateWidgets(ids) {
    const pane = clone(this.edit.pane), bindings = clone(this.edit.bindings);
    const made = [];
    ids.forEach((id) => {
      const src = pane.widgets.find((w) => w.id === id);
      if (!src) return;
      const copy = clone(src);
      copy.id = ops.uniqueWidgetId(src.id, pane.widgets);
      delete copy.flow;
      const rect = this._rectOf(src);
      copy.x = Math.min(ops.snap(rect.x + (this._grid() || ops.GRID), this._grid()), ops.CANVAS_W - copy.w); copy.y = Math.min(ops.snap(rect.y + (this._grid() || ops.GRID), this._grid()), ops.CANVAS_H - copy.h);
      pane.widgets.push(copy);
      if (bindings[id]) bindings[copy.id] = clone(bindings[id]);
      made.push(copy.id);
    });
    this.edit.selected = made;
    this._commit(pane, bindings);
  }

  _align(mode) {
    const e = this.edit;
    if (e.selected.length < 2) return;
    const rects = {};
    e.selected.forEach((id) => { const w = this._widget(id); if (w) rects[id] = this._rectOf(w); });
    const pane = clone(e.pane);
    pane.widgets = ops.keptOnCanvas(ops.aligned(pane.widgets, e.selected, rects, mode));
    this._commit(pane);
  }

  _addWidget(type, label, entityId, slot, kind) {
    const pane = clone(this.edit.pane), bindings = clone(this.edit.bindings);
    const made = ops.newWidget(type, label, pane.widgets.map((w) => ({ ...w, ...this._rectOf(w) })), entityId, slot, kind, this._grid());   // where widgets are drawn: flowed ones keep stale numbers
    if (type === 'slideshow' && this._solo) made.widget.options = { ...(made.widget.options || {}), folder: 'uploads' };      // a mirror without Home Assistant shows its uploaded pictures
    pane.widgets.push(made.widget);
    if (hasBinding(made.binding)) bindings[made.widget.id] = made.binding;
    this.edit.selected = [made.widget.id];
    this._commit(pane, bindings);
    this._closeDrawer();
    this.toast('Added ' + label);
    // a widget that can't show anything without an entity: open the chooser for its first empty required slot straight away
    const spec = this.state.registry[type] || {};
    const empty = Object.entries(spec.slots || {}).find(([name, def]) => def.required === true && !(made.binding || {})[name]);
    if (empty) this._openDrawer('bind', { id: made.widget.id, slot: empty[0], def: empty[1] });
  }

  _bindEntity(widgetId, slot, kind, entityId) {
    const bindings = clone(this.edit.bindings);
    const cur = bindings[widgetId] || {};
    if (kind === 'entity') cur[slot] = entityId;
    else cur[slot] = [...new Set([...(Array.isArray(cur[slot]) ? cur[slot] : []), entityId])];
    bindings[widgetId] = cur;
    this._commit(clone(this.edit.pane), bindings);
    this._closeDrawer();
  }

  _unbind(widgetId, slot, entityId) {
    const bindings = clone(this.edit.bindings);
    const cur = bindings[widgetId] || {};
    if (Array.isArray(cur[slot])) cur[slot] = cur[slot].filter((v) => (typeof v === 'string' ? v : v.entity) !== entityId);
    else delete cur[slot];
    if (hasBinding(cur)) bindings[widgetId] = cur; else delete bindings[widgetId];
    this._commit(clone(this.edit.pane), bindings);
  }

  // ---------------------------------------------------------------- the inspector (the panel on the right)
  /** A readable label for a widget: its name, or its kind plus a hint of what it shows (ops.widgetLabel). */
  _label(w) {
    if (!w) return '';
    const b = this.edit ? (this.edit.bindings[w.id] || {}) : {};
    const first = Object.values(b).map((v) => (Array.isArray(v) ? v[0] : v)).find((v) => typeof v === 'string' || (v && v.entity));
    return ops.widgetLabel(w, this.state.registry, first ? this._friendly(typeof first === 'string' ? first : first.entity) : null);
  }

  _friendly(id) {
    const s = this._hass && this._hass.states[id];
    return (s && s.attributes && s.attributes.friendly_name) || id;
  }

  _renderInspector() {
    let box = this.$('inspector');
    this._clearCardPreviews();                     // the Widgets cards' little renderers stop with the panel they were in
    box.textContent = '';
    if (!this.edit) return;
    if (!this.edit.selected.length) { if (this._paneView === 'add') this._renderAddPanel(box); else this._renderPaneSettings(box); return; }
    const sel = this.edit.selected.map((id) => this._widget(id)).filter(Boolean);
    if (sel.length > 1) {
      box.append(h('h3', { text: sel.length + ' items selected' }), h('div', { class: 'hint', text: 'Line them up, or press Delete to remove them.' }),
        h('div', { class: 'grid2', style: 'margin-top:12px' }, ALIGN_BUTTONS.map(([mode, label]) => h('button', { class: 'btn sm', onClick: () => this._align(mode) }, icon(mode), label.replace('Align ', '').replace('Space evenly ', 'Spread ')))),
        h('div', { class: 'row', style: 'margin-top:14px' },
          h('button', { class: 'btn sm', onClick: () => this._duplicateWidgets(this.edit.selected) }, icon('copy'), 'Duplicate'),
          h('button', { class: 'btn sm danger', onClick: () => this._removeWidgets(this.edit.selected) }, icon('trash'), 'Remove')),
        this._saveGroupBox());
      return;
    }
    const w = sel[0];
    if (!w) return;
    const reg = this.state.registry[w.type] || { label: w.type, slots: {} };
    const rect = this._rectOf(w);
    const style = w.style || {};
    const number = (label, value, apply, extra) => h('div', {}, h('label', { class: 'lbl', text: label }),
      h('input', { class: 'field', type: 'number', value: Math.round(value), step: 10, ...(extra || {}), onChange: (ev) => { const v = parseFloat(ev.target.value); if (!isNaN(v)) apply(v); } }));
    // typed numbers: pin the widget where it is shown, then apply the one number that changed
    const setBox = (k) => (v) => this._patch(w.id, (x) => {
      const r = this._rectOf(w);
      const next = { x: r.x, y: r.y, w: r.w, h: x.auto_height ? x.h : r.h, [k]: Math.round(v) };
      next.w = Math.max(40, Math.min(next.w, ops.CANVAS_W)); next.h = Math.max(10, Math.min(next.h, ops.CANVAS_H));
      next.x = Math.max(0, Math.min(next.x, ops.CANVAS_W - next.w)); next.y = Math.max(0, Math.min(next.y, ops.CANVAS_H - next.h));
      delete x.flow;
      x.x = next.x; x.y = next.y; x.w = next.w; x.h = next.h;
      if (k === 'h') delete x.auto_height;
    });
    const setStyle = (k, v) => this._patch(w.id, (x) => { x.style = { ...(x.style || {}) }; if (v === '' || v == null) delete x.style[k]; else x.style[k] = v; if (!Object.keys(x.style).length) delete x.style; });
    const setOpt = (k, v) => this._patch(w.id, (x) => { x.options = { ...(x.options || {}) }; x.options[k] = v; });

    box.append(h('button', { class: 'btn sm ghost backlink', onClick: () => this._selectWidgets([], 'add') }, '← Add something'));
    const shownName = this._label(w), typeName = reg.label || w.type;
    box.append(
      h('h3', { text: shownName }),
      ...(shownName.trim().toLowerCase() !== String(typeName).trim().toLowerCase() ? [h('div', { class: 'sub', text: typeName })] : []),      // the type only when the name differs
      h('div', { class: 'wactions' },
        h('button', { class: 'btn sm', title: 'Bring forward (over what it overlaps)', 'data-act': 'front', onClick: () => this._restack(w.id, 'up') }, icon('front'), 'Bring forward'),
        h('button', { class: 'btn sm', title: 'Send back (under what it overlaps)', 'data-act': 'back', onClick: () => this._restack(w.id, 'down') }, icon('back'), 'Send back'),
        h('button', { class: 'btn sm', title: 'Duplicate', onClick: () => this._duplicateWidgets([w.id]) }, icon('copy'), 'Duplicate'),
        h('button', { class: 'btn sm danger', title: 'Remove', onClick: () => this._removeWidgets([w.id]) }, icon('trash'), 'Remove')));

    if (w.type === 'text') {
      box.append(h('label', { class: 'lbl', text: 'Text' }), h('textarea', { class: 'field', rows: 3, onChange: (ev) => setOpt('text', ev.target.value) }, (w.options || {}).text || ''));
    }
    if (w.type === 'icon' || w.type === 'entity_value') {
      const current = (w.options || {}).icon || '';
      box.append(h('label', { class: 'lbl', text: 'Icon' }), iconField({
        value: current, auto: true, emptyLabel: w.type === 'icon' ? 'The entity’s own icon, if one is bound' : 'No icon',
        onPick: (name) => this._patch(w.id, (x) => { x.options = { ...(x.options || {}) }; if (name) x.options.icon = name; else delete x.options.icon; }),
      }));
    }
    if (w.type === 'table') this._tableColumns(box, w);
    if (w.type === 'message') {
      box.append(h('label', { class: 'lbl', text: 'Lines (one per line)' }),
        h('textarea', { class: 'field', rows: 4, onChange: (ev) => setOpt('lines', ev.target.value.split('\n').map((s) => s.trim()).filter(Boolean)) }, ((w.options || {}).lines || []).join('\n')));
    }

    if (w.type === 'image' || w.type === 'video') box.append(this._mediaPicker(w));
    if (w.type === 'art_pond' && (w.options || {}).set === 'own') box.append(this._pondPicker(w));
    if (w.type === 'ascii_art' && ((w.options || {}).art === 'custom' || (!(w.options || {}).art && (w.options || {}).text))) {
      box.append(h('label', { class: 'lbl', text: 'Your ASCII art' }),
        h('textarea', { class: 'field', rows: 7, spellcheck: false, 'data-option': 'text', style: "font-family:'JetBrains Mono',ui-monospace,monospace;white-space:pre;overflow-wrap:normal;overflow-x:auto",
          onChange: (ev) => setOpt('text', ev.target.value.replace(/\s+$/, '')) }, (w.options || {}).text || ''),
        h('div', { class: 'hint', text: 'Each line is a row. Plain keyboard characters work best.' }));
    }
    if (w.type === 'slideshow') {
      const folder = (w.options || {}).folder || '';
      const input = h('input', { class: 'field', type: 'text', value: folder, placeholder: 'photos/family', maxlength: 240, spellcheck: false,
        onChange: (ev) => { const v = ev.target.value.trim(); this._patch(w.id, (x) => { x.options = { ...(x.options || {}) }; if (v) x.options.folder = v; else delete x.options.folder; }); } });
      if (this._solo) box.append(this._photosPicker());        // without Home Assistant there are no media folders: the slideshow shows what was uploaded
      else box.append(h('label', { class: 'lbl', text: 'Photo folder' }), input,
        h('div', { class: 'hint', text: 'A folder in your Home Assistant media (network storage shows under /media). Full-size photos are fine.' }));
    }
    if (w.type === 'ha_card') this._haCardEditor(box, w);
    if (w.type === 'ha_dashboard') {
      const path = (w.options || {}).path || '';
      const listId = 'gp-dash-list';
      const list = h('datalist', { id: listId });
      // the dashboards this Home Assistant has, as suggestions (lovelace is the default "Overview" dashboard)
      const hass = this._hass || this.hass;
      if (hass && hass.callWS) {
        list.append(h('option', { value: 'lovelace' }));
        hass.callWS({ type: 'lovelace/dashboards/list' }).then((ds) => (ds || []).forEach((d) => {
          if (d.url_path && d.mode !== 'yaml_missing') list.append(h('option', { value: d.url_path, label: d.title || d.url_path }));
        })).catch(() => {});
      }
      const input = h('input', { class: 'field', type: 'text', value: path, placeholder: 'lovelace/0', maxlength: 120, spellcheck: false, list: listId,
        onChange: (ev) => {
          const v = ev.target.value.trim().replace(/^https?:\/\/[^/]+/i, '').replace(/^\/+|\/+$/g, '');
          if (v && !/^[a-z0-9][a-z0-9_-]*(\/[A-Za-z0-9_-]+)?$/.test(v)) { ev.target.setCustomValidity('Type the part after the host, like dashboard-mirror/kitchen.'); ev.target.reportValidity(); return; }
          ev.target.setCustomValidity('');
          this._patch(w.id, (x) => { x.options = { ...(x.options || {}) }; if (v) x.options.path = v; else delete x.options.path; });
        } });
      const picker = this._dashPicker(path, (p, byUser) => {
        if (!byUser || p.path === ((w.options || {}).path || '')) return;      // only a person's pick changes the pane
        input.value = p.path;
        this._patch(w.id, (x) => { x.options = { ...(x.options || {}), path: p.path }; });
      });
      box.append(picker, h('label', { class: 'lbl', text: 'Address' }), input, list,
        h('div', { class: 'hint', text: 'Pick a dashboard and view, or type its path. The mirror’s login must be allowed to see it.' }));
    }
    if (w.type === 'rss') {
      const url = (w.options || {}).url || '';
      const input = h('input', { class: 'field', type: 'url', id: 'feedurl', value: url, placeholder: 'https://example.com/news/rss.xml', maxlength: 500, spellcheck: false,
        onChange: (ev) => {
          const v = ev.target.value.trim();
          if (v && !/^https?:\/\//i.test(v)) { ev.target.setCustomValidity('A feed address starts with http:// or https://'); ev.target.reportValidity(); return; }
          ev.target.setCustomValidity('');
          this._patch(w.id, (x) => { x.options = { ...(x.options || {}) }; if (v) x.options.url = v; else delete x.options.url; });
        } });
      box.append(h('label', { class: 'lbl', text: 'Feed address' }), input,
        h('div', { class: 'hint', text: 'The address of a news feed (RSS or Atom).' }));
    }

    // what feeds this widget
    Object.entries(reg.slots || {}).forEach(([slot, def]) => {
      const value = ((this.edit.bindings[w.id] || {})[slot]);
      const list = Array.isArray(value) ? value : value ? [value] : [];
      box.append(h('label', { class: 'lbl', text: def.label || slot }));
      if (def.kind === 'checks') {
        box.append(warningsEditor({
          checks: list, friendly: (id) => this._friendly(id),
          add: () => this._openDrawer('bind', { id: w.id, slot, def }),
          edit: (fn) => {
            const bindings = clone(this.edit.bindings), cur = bindings[w.id] || {};
            const rows = (Array.isArray(cur[slot]) ? cur[slot] : []).map(asCheck);
            fn(rows);
            const kept = rows.map((r) => (Object.keys(r).length === 1 ? r.entity : r));          // a check with only an entity goes back to a plain id
            if (kept.length) cur[slot] = kept; else delete cur[slot];
            if (hasBinding(cur)) bindings[w.id] = cur; else delete bindings[w.id];
            this._commit(clone(this.edit.pane), bindings);
          },
        }));
        return;
      }
      box.append(h('div', { class: 'chips' }, list.map((v) => { const id = typeof v === 'string' ? v : v.entity; return h('span', { class: 'chip' }, h('span', { text: this._friendly(id), title: id }), h('button', { title: 'Remove', onClick: () => this._unbind(w.id, slot, id) }, icon('x'))); })));
      box.append(h('button', { class: 'btn sm', onClick: () => this._openDrawer('bind', { id: w.id, slot, def }) }, icon('plus'), def.kind === 'entity' ? (list.length ? 'Change' : 'Choose entity') : 'Add entity'));
    });

    // ---- three tabs under what it shows: Look, When it shows, More (the choice is kept while you pick other widgets)
    const inUse = !!w.show_when || !!w.flow || !!w.auto_height || w.when_hidden != null;
    const tab = this._inspTab || 'look';
    const panels = {}, tabs = h('div', { class: 'seg insptabs', role: 'tablist', 'aria-label': 'Widget settings' });
    [['look', 'Look'], ['rules', 'When it shows'], ['more', 'More']].forEach(([id, label]) => {
      panels[id] = h('div', { class: 'insppanel', role: 'tabpanel', id: 'insp-' + id, 'data-insp': id, hidden: id !== tab });
      tabs.append(h('button', { role: 'tab', id: 'insptab-' + id, class: id === tab ? 'on' : '', 'aria-selected': String(id === tab), 'aria-controls': 'insp-' + id, tabindex: id === tab ? 0 : -1,
        onClick: () => { this._inspTab = id; this._renderInspector(); const b = this.shadowRoot.getElementById('insptab-' + id); if (b) b.focus(); },
        onKeyDown: (ev) => {
          const ids = ['look', 'rules', 'more'], i = ids.indexOf(id), step = { ArrowRight: 1, ArrowLeft: -1 }[ev.key];
          if (!step) return;
          ev.preventDefault(); ev.stopPropagation();
          this._inspTab = ids[(i + step + 3) % 3]; this._renderInspector();
          const b = this.shadowRoot.getElementById('insptab-' + this._inspTab); if (b) b.focus();
        } }, label, id === 'rules' && inUse ? h('span', { class: 'tabdot', 'aria-label': ' (has a rule)' }) : null));
    });
    box.append(tabs, panels.look, panels.rules, panels.more);
    box = panels.look;

    // ---- Look: named presets from the registry (schema/widgets.json `looks`), shown as picture cards
    const looks = reg.looks || [];
    const dflts = this._optDefaults(w.type);
    // options a look decides get no control of their own; except the calendar's Style, which the Poster month card sets but every
    // grid view (week, two weeks) can use, so it keeps its own control too
    const lookSet = new Set(looks.flatMap((l) => Object.keys(l.options || {})).filter((k) => !(w.type === 'calendar_agenda' && k === 'face')));
    if (looks.length) {
      const cur = ops.lookOf(w, looks, dflts);
      box.append(h('label', { class: 'lbl', text: 'Look' }),
        h('div', { class: 'looks' }, ops.shownLooks(looks, cur, devMode()).map((l) => h('button', { class: 'look' + (l.id === cur ? ' on' : ''), 'data-look': l.id, title: l.label,
          onClick: () => this._patch(w.id, (x) => { const y = ops.withLook(x, looks, l.id, dflts); Object.keys(x).forEach((k) => delete x[k]); Object.assign(x, y); }) },
        lookThumb(w.type, l), h('span', { class: 'name', text: l.label })))),
        ...(cur ? [] : [h('div', { class: 'hint', text: 'Custom look. Pick a look to start again from it.' })]));
    }

    // ---- The basics: the few things people change most. A type with a `basics` list shows only those; others show their usual switches.
    const basics = reg.basics || null;
    const inBasics = (k) => !lookSet.has(k) && (!basics || basics.includes(k));
    const toggles = (TOGGLES[w.type] || []).filter(([k]) => inBasics(k));
    const choices = (CHOICES[w.type] || []).filter(([k]) => inBasics(k));
    const textual = !['divider', 'image', 'video'].includes(w.type);
    if (toggles.length || choices.length || textual || (basics && basics.length)) box.append(h('div', { class: 'section', text: 'The basics' }));
    toggles.forEach(([key, label, dflt, when]) => {
      if (when && !when(w.options || {})) return;          // a switch that only matters for some looks appears with them
      const on = (w.options || {})[key] === undefined ? dflt : !!(w.options || {})[key];
      const input = h('input', { type: 'checkbox', onChange: () => setOpt(key, input.checked) });
      input.checked = on;
      box.append(h('label', { class: 'check' }, input, label));
    });
    // pick-one options (the clock face for the round looks). Choosing the default removes the option so the pane file stays tidy.
    choices.forEach(([key, label, values, dflt, when]) => {
      if (when && !when(w.options || {})) return;          // a choice that only matters for some looks appears with them
      const current = (w.options || {})[key] || dflt;
      box.append(h('label', { class: 'lbl', text: label }),
        h('select', { class: 'field', 'data-option': key, onChange: (ev) => this._patch(w.id, (x) => { x.options = { ...(x.options || {}) }; if (ev.target.value === dflt) delete x.options[key]; else x.options[key] = ev.target.value; }) },
          values.map(([v, text]) => h('option', { value: v, selected: v === current, text }))));
    });
    const noNames = ops.calendarNamesNote(w);
    if (noNames) box.append(h('div', { class: 'warnbox', role: 'status', 'data-cal-names': '', text: noNames }));
    // basics that have no hand-made control: drawn from the schema the same way as "More options"
    if (basics) {
      const handled = new Set([...(TOGGLES[w.type] || []).map((t) => t[0]), ...(CHOICES[w.type] || []).map((c) => c[0]), 'timezone', ...lookSet]);
      const want = basics.filter((k) => !handled.has(k));
      const defs = this._ensureSchema();
      if (defs && want.length) {
        const all = ops.optionFields(defs['opt_' + w.type], []);
        want.forEach((k) => { const f = all.find((x) => x.key === k); if (f) box.append(this._optionRow(w, f)); });
      }
    }
    if ((w.type === 'clock' || w.type === 'date') && inBasics('timezone')) this._timezoneField(box, w);
    if (textual) {
      // colour by name from the pane's theme; "Any" opens the browser's colour picker. The full list is under Fine-tune text.
      const th = this.edit.pane.theme && THEMES[this.edit.pane.theme];
      const tone = (c) => (th && th[c]) || BASE_TONES[c];
      box.append(h('label', { class: 'lbl', text: 'Color' }),
        h('div', { class: 'swatches' },
          SWATCHES.map(([c, name]) => h('button', { class: 'sw' + ((style.color || '') === c ? ' on' : ''), 'data-color': c || 'default', title: name, onClick: () => setStyle('color', c || null) },
            h('span', { class: 'dot', style: 'background:' + tone(c || 'fg') }), h('span', { class: 'name', text: name }))),
          h('label', { class: 'sw any' + (HEX6.test(style.color || '') ? ' on' : ''), title: 'Pick any color' },
            h('input', { type: 'color', value: HEX6.test(style.color || '') ? style.color : '#ffffff', onChange: (ev) => setStyle('color', ev.target.value.toLowerCase()) }),
            h('span', { class: 'name', text: 'Any' }))),
        this._readabilityNote(w));
    }

    // ---- Fine-tune text, and Name, position and size: closed until opened (remembered while you edit)
    const fold = (cls, title, openKey, ...kids) => h('details', { class: 'fold ' + cls, open: this[openKey] === true },
      h('summary', { onClick: (ev) => { this[openKey] = !ev.currentTarget.parentElement.open; } }, h('span', { class: 'lbl', style: 'display:inline;margin:0', text: title })), ...kids);
    if (textual) {
      box.append(fold('finetune', 'Fine-tune text', '_fineOpen',
        h('label', { class: 'lbl', text: 'Font' }),
        h('select', { class: 'field', id: 'fontpick', onChange: (ev) => setStyle('font', ev.target.value || null) },
          h('option', { value: '', text: 'Default' }), h('optgroup', { label: 'Bundled' }, FONT_CHOICES.map(([v, name]) => h('option', { value: v, selected: style.font === v, text: name }))),
          ['Classic', 'Screen', 'Display', 'Script'].map((g) => h('optgroup', { label: g + ' lookalikes' }, LOOK_FONTS.filter((f) => f[2] === g).map(([v, name, , like]) => h('option', { value: v, selected: style.font === v, text: name + ' (' + like + ')' }))))),
        h('div', { class: 'grid2' }, number('Size', style.size || 32, (v) => setStyle('size', Math.max(8, Math.min(400, Math.round(v)))), { step: 2 }),
          h('div', {}, h('label', { class: 'lbl', text: 'Weight' }),
            h('select', { class: 'field', onChange: (ev) => setStyle('weight', ev.target.value ? parseInt(ev.target.value, 10) : null) },
              h('option', { value: '', text: 'Default' }), [200, 300, 400, 500, 700].map((n) => h('option', { value: n, selected: style.weight === n, text: n }))))),
        h('label', { class: 'lbl', text: 'Color by name' }),
        h('select', { class: 'field', onChange: (ev) => setStyle('color', ev.target.value || null) },
          h('option', { value: '', text: 'Default' }), COLORS.map((c) => h('option', { value: c, selected: style.color === c, text: c })),
          style.color && !COLORS.includes(style.color) ? h('option', { value: style.color, selected: true, text: style.color }) : null),
        h('label', { class: 'lbl', text: 'Alignment' }),
        h('div', { class: 'seg' }, ['left', 'center', 'right'].map((a) => h('button', { class: (style.align || 'left') === a ? 'on' : '', onClick: () => setStyle('align', a === 'left' ? null : a), text: a }))),
        h('details', { class: 'fold textmore', open: this._textOpen === true }, h('summary', { class: 'hint', text: 'More text options', onClick: (ev) => { this._textOpen = !ev.currentTarget.parentElement.open; } }),      // stays open while you edit
          h('div', { class: 'grid2', style: 'margin-top:8px' },
            h('label', { class: 'check' }, h('input', { type: 'checkbox', checked: !!style.italic, onChange: (ev) => setStyle('italic', ev.target.checked || null) }), 'Italic'),
            h('label', { class: 'check' }, h('input', { type: 'checkbox', checked: !!style.uppercase, onChange: (ev) => setStyle('uppercase', ev.target.checked || null) }), 'ALL CAPS')),
          h('div', { class: 'grid2' },
            h('div', {}, h('label', { class: 'lbl', text: 'Letter spacing (px)' }),
              h('input', { class: 'field', type: 'number', min: -10, max: 40, step: 0.5, value: style.letter_spacing != null ? style.letter_spacing : 0,
                onChange: (ev) => { const v = parseFloat(ev.target.value); setStyle('letter_spacing', isNaN(v) || v === 0 ? null : Math.max(-10, Math.min(40, v))); } })),
            h('div', {}, h('label', { class: 'lbl', text: 'Line height' }),
              h('input', { class: 'field', type: 'number', min: 0.8, max: 3, step: 0.05, value: style.line_height != null ? style.line_height : '', placeholder: 'Auto',
                onChange: (ev) => { const v = parseFloat(ev.target.value); setStyle('line_height', isNaN(v) ? null : Math.max(0.8, Math.min(3, v))); } })))),
        ...(w.type !== 'video' ? this._opacityRow(style, setStyle) : [])));
    }
    box = panels.more;
    box.append(fold('placebox', 'Name, position and size', '_placeOpen',
      h('label', { class: 'lbl', text: 'Name' }), h('input', { class: 'field', id: 'namepick', value: w.name || '', maxlength: 80, onChange: (ev) => this._patch(w.id, (x) => { x.name = ev.target.value; }) }),
      ...(!textual && w.type !== 'video' ? this._opacityRow(style, setStyle) : []),
      h('label', { class: 'lbl', text: 'Position and size' }),
      h('div', { class: 'grid2' }, number('X', rect.x, setBox('x')), number('Y', rect.y, setBox('y')), number('Width', rect.w, setBox('w')), number('Height', rect.h, setBox('h'))),
      h('div', { class: 'hint', style: 'margin-top:6px', text: (this._grid() ? 'Snaps to ' + this._grid() + ' px.' : 'Grid is off: drags land on any pixel.') + ' Type a number for an exact spot.' })));

    // "When it shows": the rule and the layout rules, on their own tab
    const rules = h('div', { class: 'rulesbox' });
    if (w.type === 'video') rules.append(h('div', { class: 'hint', style: 'margin-top:12px', text: 'Looping videos can’t follow rules. Put the video on its own pane.' }));
    else rules.append(ruleSection(this._ruleCtx(w)));

    if (this._boundIds(w.id).length) {
      const sample = h('input', { type: 'checkbox', onChange: () => { if (sample.checked) this.edit.sample.add(w.id); else this.edit.sample.delete(w.id); this._draw(); } });
      sample.checked = this.edit.sample.has(w.id);
      rules.append(h('label', { class: 'check', style: 'margin-top:12px', title: 'Only for this preview. Nothing is saved.' }, sample, 'Preview with sample data'));
    }
    panels.rules.append(rules);
    // colours and sizes that change with the entity's value (only for a widget that has an `entity` slot to look at)
    const slots = ((this.state.registry || {})[w.type] || {}).slots || {};
    const styled = styleRulesSection({ ...this._ruleCtx(w), styleOpen: this._styleOpen === w.id, setStyleOpen: (on) => { this._styleOpen = on ? w.id : null; } }, !!slots.entity && slots.entity.kind === 'entity');
    if (styled) box.append(styled);
    this._moreOptions(box, w);
    if (!panels.look.childNodes.length) panels.look.append(h('div', { class: 'hint', style: 'margin-top:10px', text: 'This widget has no look to change. Its size and name are under More.' }));
  }

  // ---------------------------------------------------------------- "Show when" rules and the preview on/off controls (rules-ui.js draws them)
  // The preview controls (Auto / Shown / Hidden) never touch the pane or the bindings: they live in this.state.forceByPane only.

  _forceMap() { const p = this.state.pane; return (p && (this.state.forceByPane || {})[p.id]) || {}; }

  _setForce(id, mode) {
    const p = this.state.pane;
    if (!p) return;
    const all = this.state.forceByPane || (this.state.forceByPane = {});
    const map = { ...(all[p.id] || {}) };
    if (mode === 'show' || mode === 'hide') map[id] = mode; else delete map[id];
    all[p.id] = map;
    if (this.renderer) this.renderer.setForce(map);                     // no redraw: the engine just lays out again
    this._syncOverlay();
    if (this.edit) this._renderInspector();
    this._renderForceMenu();
  }

  _cycleForce(id) { const next = { undefined: 'show', show: 'hide', hide: null }[this._forceMap()[id]]; this._setForce(id, next || null); }

  // the little eye on a widget's box shows the preview state and whether the widget has a rule
  _syncEye(box, w) {
    const mode = this._forceMap()[w.id] || '';
    const status = this.renderer && this.renderer.statusOf(w.id);
    box.classList.toggle('ruled', usesRules(w) || !!mode);
    box.classList.toggle('off', !!status && status.state === 'off');
    const eye = box.querySelector('.eye');
    if (eye && eye.dataset.mode !== mode) eye.dataset.mode = mode;
  }

  // the facts the Show when section needs about one widget
  _ruleCtx(w) {
    const e = this.edit;
    const slotEntity = (slot) => ((e.bindings[w.id] || {})[slot]);
    return {
      w, widgets: e.pane.widgets, rect: this._rectOf(w), label: (x) => this._label(x),
      entityName: (slot) => { const id = slotEntity(slot); return id ? this._friendly(typeof id === 'string' ? id : id.entity) : null; },
      chooseEntity: (slot) => this._openDrawer('bind', { id: w.id, slot, def: { kind: 'entity', domains: [], label: 'Entity for this condition' } }),
      edit: (fn) => this._editRule(w.id, fn),
      open: this._ruleOpen === w.id, setOpen: (on) => { this._ruleOpen = on ? w.id : null; this._renderInspector(); },
      force: this._forceMap()[w.id] || 'auto',
      setForce: (mode) => this._setForce(w.id, mode),
      status: this.renderer && this.renderer.statusOf(w.id),
    };
  }

  // change a widget's rule (and, with it, the bindings of its entity conditions) as one undoable step; flow.show_if is folded into the rule first
  _editRule(id, fn) {
    const pane = clone(this.edit.pane), bindings = clone(this.edit.bindings);
    const at = pane.widgets.findIndex((x) => x.id === id);
    if (at < 0) return;
    pane.widgets[at] = foldShowIf(pane.widgets[at]);
    fn(pane.widgets[at], bindings);
    this._commit(pane, bindings);
  }

  // Preview on/off for every widget that can change, reachable without editing too (the "viewer" side of the same control)
  _renderForceMenu() {
    const menu = this.shadowRoot.getElementById('rulemenu');
    if (!menu) return;
    const pane = this._shownPane();
    menu.textContent = '';
    (pane ? pane.widgets : []).filter((w) => usesRules(w) || w.auto_height).forEach((w) => {
      menu.append(h('div', { class: 'item' }, h('span', { class: 'name', text: this._label(w) }), forceControl(this._forceMap()[w.id], (mode) => this._setForce(w.id, mode))));
    });
  }

  _forceButton() {
    const pane = this._shownPane();
    if (!pane || !pane.widgets.some((w) => usesRules(w) || w.auto_height)) return document.createDocumentFragment();
    const menu = h('div', { class: 'rulemenu', id: 'rulemenu' });
    const btn = h('button', { class: 'btn', id: 'forcebtn', title: 'Preview widgets shown or hidden. Not saved.' }, icon('eye'), 'Preview');
    setTimeout(() => this._renderForceMenu(), 0);
    return this._dropdown(btn, menu);
  }

  // a warning when the text could get lost in the background
  _readabilityNote(w) {
    const st = w.style || {};
    const r = ops.readability(st.color, this.edit.pane.background, { opacity: st.opacity == null ? 1 : st.opacity, size: st.size || 32, weight: st.weight || 400, theme: this.edit.pane.theme, ownBackground: this.edit.pane.own_background === true });
    if (r.level === 'unknown') return h('div', { class: 'hint', style: 'margin-top:8px', text: 'Readability can’t be checked against this kind of background.' });
    if (r.level === 'good') return document.createDocumentFragment();
    return h('div', { class: 'warnbox ' + r.level }, h('b', { text: r.level === 'poor' ? 'Hard to see. ' : 'Might be hard to see. ' }),
      (r.level === 'low' ? 'Too faint for small text (' : 'Too faint (') + r.ratio + ':1 on ' + (this.edit.pane.theme && THEMES[this.edit.pane.theme] ? 'the ' + (THEMES[this.edit.pane.theme].label || this.edit.pane.theme) + ' theme' : 'this background') + '). Try a lighter colour, bigger text or a darker background.');
  }

  // ---------------------------------------------------------------- uploaded pictures and videos
  // A picture or video comes from the media library. "Upload" opens the device's own chooser: on a computer a file window, on a phone
  // the photo library, the camera or the files app. The file goes to Home Assistant's upload endpoint first, then Glass Panes takes it.
  /** Width, height and (for a video) duration, read in this browser before uploading. Missing values just mean fewer checks. */
  async _measureMedia(file) {
    const kind = /^video\//.test(file.type) || /\.(mp4|mov|m4v|webm)$/i.test(file.name) ? 'video' : 'image';
    const info = { kind, type: file.type, name: file.name, size: file.size };
    const url = URL.createObjectURL(file);
    try {
      await Promise.race([new Promise((done) => {
        if (kind === 'video') {
          const v = document.createElement('video');
          v.preload = 'metadata'; v.muted = true;
          v.onloadedmetadata = () => { info.width = v.videoWidth; info.height = v.videoHeight; info.duration = v.duration; done(); };
          v.onerror = done; v.src = url;
        } else {
          const img = new Image();
          img.onload = () => { info.width = img.naturalWidth; info.height = img.naturalHeight; done(); };
          img.onerror = done; img.src = url;
        }
      }), new Promise((done) => setTimeout(done, 5000))]);
    } finally { URL.revokeObjectURL(url); }
    return info;
  }

  async _uploadMedia(file) {
    if (!file) return null;
    const warnings = ops.mediaWarnings(await this._measureMedia(file).catch(() => ({})));
    if (warnings.length && !confirm('A heads-up about ' + file.name + ':\n\n• ' + warnings.join('\n\n• ') + '\n\nUpload it anyway?')) return null;
    try {
      if (!this._hass.fetchWithAuth) throw new Error('Uploading is not available here');
      this.toast('Uploading ' + file.name + '…');
      const form = new FormData();
      form.append('file', file);
      const response = await this._hass.fetchWithAuth('/api/file_upload', { method: 'POST', body: form });
      if (!response.ok) {
        const said = this._solo ? await response.json().then((j) => j && j.message, () => '') : '';          // the mirror says why in words (too big, storage full)
        throw new Error(said || (response.status === 413 ? 'That file is too big (the limit is 100 MB)' : 'The upload failed (' + response.status + ')'));
      }
      const { file_id: fileId } = await response.json();
      const reply = await this.ws({ type: 'glass_panes/media/add', file_id: fileId, name: file.name.replace(/\.[^.]+$/, '') });
      this.state.media = reply.all;
      this.client.forgetMedia();
      this.toast('Uploaded');
      return reply.media;
    } catch (e) { this.fail(e); return null; }
  }

  async _deleteMedia(m) {
    if (this.edit && this.edit.pane.widgets.some((x) => (x.options || {}).media === m.id)) { this.toast('"' + m.name + '" is used on this pane. Choose something else for that item first.', true); return; }
    if (!confirm('Delete "' + m.name + '" from your uploads?')) return;
    try {
      const reply = await this.ws({ type: 'glass_panes/media/delete', media_id: m.id });
      this.state.media = reply.all;
      this.client.forgetMedia();
      this._renderInspector();
    } catch (e) { this.fail(e); }              // for example: a pane still uses it
  }

  /** The art pond's pieces: every uploaded picture as a tile; a click moves it through base -> accent -> edge -> not used. */
  _pondPicker(w) {
    const pieces = (w.options || {}).pieces || [];
    const roleOf = new Map(pieces.map((p) => [p.media, p.role || 'base']));
    const words = { base: 'Group', accent: 'On top', edge: 'Edge' };
    const set = (list) => this._patch(w.id, (x) => { x.options = { ...(x.options || {}) }; if (list.length) x.options.pieces = list; else delete x.options.pieces; });
    const input = h('input', { type: 'file', style: 'display:none', accept: 'image/png,image/webp,image/gif,image/*',
      onChange: async () => { const file = input.files && input.files[0]; input.value = ''; const made = await this._uploadMedia(file); if (made) set(ops.cyclePiece(pieces, made.id)); } });
    const items = this.state.media.filter((m) => m.kind === 'image');
    const tiles = items.map((m) => h('div', { class: 'mtile' + (roleOf.has(m.id) ? ' on' : ''), title: m.name, 'data-media': m.id, onClick: () => set(ops.cyclePiece(pieces, m.id)) },
      h('img', { src: m.url, alt: '' }), h('span', { class: 'mname', text: roleOf.has(m.id) ? words[roleOf.get(m.id)] : m.name })));
    return h('div', {},
      h('label', { class: 'lbl', text: 'Your cut-outs' }),
      h('div', { class: 'row' }, h('button', { class: 'btn sm primary', onClick: () => input.click() }, icon('plus'), 'Upload a cut-out…')),
      input,
      items.length ? h('div', { class: 'media-grid' }, tiles) : h('div', { class: 'hint', style: 'margin-top:8px', text: 'Nothing uploaded yet.' }),
      h('div', { class: 'hint', text: 'Tap a picture to change its role: In clusters, On top, Edge or Off. Small PNG or WebP files work best. Use pictures you have the right to use.' }));
  }

  /** A slideshow's photos on a mirror without Home Assistant: every uploaded picture, with upload and delete. */
  _photosPicker() {
    const input = h('input', { type: 'file', style: 'display:none', accept: 'image/jpeg,image/png,image/webp,image/*', multiple: true,
      onChange: async () => { const files = [...(input.files || [])]; input.value = ''; for (const file of files) await this._uploadMedia(file); this._renderInspector(); } });
    const items = this.state.media.filter((m) => m.kind === 'image');
    return h('div', { 'data-field': 'slideshow-photos' },
      h('label', { class: 'lbl', text: 'Photos' }),
      h('div', { class: 'row' }, h('button', { class: 'btn sm primary', onClick: () => input.click() }, icon('plus'), 'Upload photos…')), input,
      items.length ? h('div', { class: 'media-grid' }, items.map((m) => h('div', { class: 'mtile', title: m.name }, h('img', { src: m.url, alt: '', loading: 'lazy' }), h('span', { class: 'mname', text: m.name }),
        h('button', { class: 'mdel', title: 'Delete this file', 'aria-label': 'Delete ' + m.name, onClick: (ev) => { ev.stopPropagation(); this._deleteMedia(m); } }, icon('x')))))
        : h('div', { class: 'hint', style: 'margin-top:8px', text: 'Nothing uploaded yet.' }),
      h('div', { class: 'hint', text: 'The slideshow shows every picture uploaded to this mirror. JPEG, PNG or WebP, up to 25 MB each; photos around 2000 pixels wide are plenty and go easier on the mirror.' }));
  }

  _mediaPicker(w) {
    const kind = w.type === 'video' ? 'video' : 'image';
    const current = (w.options || {}).media || null;
    const pick = (id) => this._patch(w.id, (x) => { x.options = { ...(x.options || {}) }; if (id) x.options.media = id; else delete x.options.media; });
    const input = h('input', {
      type: 'file', style: 'display:none',
      accept: kind === 'video' ? 'video/mp4,video/quicktime,video/webm,video/*' : 'image/jpeg,image/png,image/webp,image/gif,image/*',
      onChange: async () => { const file = input.files && input.files[0]; input.value = ''; const made = await this._uploadMedia(file); if (made) pick(made.id); },
    });
    const items = this.state.media.filter((m) => m.kind === kind);
    const tiles = items.map((m) => h('div', { class: 'mtile' + (m.id === current ? ' on' : ''), title: m.name, onClick: () => pick(m.id) },
      kind === 'video' ? h('video', { src: m.url + '#t=0.1', muted: true, preload: 'metadata', playsinline: true }) : h('img', { src: m.url, alt: '' }),
      h('span', { class: 'mname', text: m.name }),
      h('button', { class: 'mdel', title: 'Delete this file', onClick: (ev) => { ev.stopPropagation(); this._deleteMedia(m); } }, icon('x'))));
    return h('div', {},
      h('label', { class: 'lbl', text: kind === 'video' ? 'Video' : 'Picture' }),
      h('div', { class: 'row' },
        h('button', { class: 'btn sm primary', onClick: () => input.click() }, icon('plus'), 'Upload from this device…'),
        current ? h('button', { class: 'btn sm', onClick: () => pick(null) }, 'Clear') : document.createDocumentFragment()),
      input,
      items.length ? h('div', { class: 'media-grid' }, tiles) : h('div', { class: 'hint', style: 'margin-top:8px', text: 'Nothing uploaded yet.' }),
      h('div', { class: 'hint', text: kind === 'video'
        ? 'MP4 (H.264) plays on the most mirrors. Up to 100 MB.'
        : 'JPEG, PNG, WebP or GIF, up to 25 MB.' }));
  }

  // ---------------------------------------------------------------- the Add panel and the entity chooser
  // While editing with nothing selected, the right-hand column IS the Add panel. Choosing an entity for one widget's slot opens a slide-over.
  /** schema/works_with.json's widgets map (integrations that feed each widget), fetched once; null until it arrives (the list redraws then). */
  _loadWorksWith() {
    if (this._worksWith) return this._worksWith;
    if (!this._worksWithLoading) {
      const redraw = () => { if (this._addState && this._addState.tab === 'elements') this._renderDrawerList(this._addState); };
      this._worksWithLoading = fetch('/glass_panes/schema/works_with.json').then((r) => { if (!r.ok) throw new Error(r.status); return r.json(); })
        .then((j) => { this._worksWithError = false; this._worksWith = j.widgets || {}; redraw(); })
        .catch(() => { this._worksWithError = true; this._worksWithLoading = null; redraw(); });
    }
    return null;
  }

  /** Draw one Widgets card's preview: the widget alone, with made-up data, scaled into the card. */
  _cardPreview(prev, e) {
    if (!e.pane) { prev.append(h('span', { class: 'none', text: 'Plays on the mirror itself' })); return; }
    const W = 150, H = 84;
    const stage = h('div', { class: 'gp-stage' });
    const bh = e.box.auto ? Math.min(e.box.h * 2, 600) : e.box.h;
    stage.style.width = e.box.w + 'px'; stage.style.height = bh + 'px';
    const scale = Math.min(W / e.box.w, H / bh, 1);
    stage.style.transform = 'scale(' + scale + ')';
    stage.style.left = Math.max(0, (W - e.box.w * scale) / 2) + 'px'; stage.style.top = Math.max(0, (H - bh * scale) / 2) + 'px';      // centred in the card
    prev.append(stage);
    try {
      const r = new PaneRenderer({ stage, client: this.mock, time: this.time, onError: () => { /* a preview may fail quietly */ } });
      (this._cardRenderers || (this._cardRenderers = [])).push(r);
      r.show(e.pane, mockBindings(this.state.registry, e.pane));
    } catch (err) { prev.append(h('span', { class: 'none', text: 'No preview' })); }
  }

  _clearCardPreviews() { (this._cardRenderers || []).forEach((r) => { try { r.clear(); } catch (e) { /* gone already */ } }); this._cardRenderers = []; }

  /** The panel on the right when nothing is selected: this pane's own settings, with "Add something" on top. */
  _renderPaneSettings(box) {
    const pane = this.edit.pane;
    const lightTheme = !!pane.theme && !themeIsDark(pane.theme);
    const useThemeBg = !!pane.theme && (pane.own_background !== true || lightTheme);
    const toggle = (id, label, hint, on, set) => h('label', { class: 'check paneopt' },
      h('input', { type: 'checkbox', id, checked: on, onChange: (ev) => set(ev.target.checked) }),
      h('span', {}, h('span', { text: label }), hint ? h('span', { class: 'hint', text: hint }) : null));
    // a theme is picked by sight: a small card in its own colours ("Original" is the plain look with no theme)
    const themeCard = (id, t) => h('button', { class: 'themecard' + ((pane.theme || '') === id ? ' on' : ''), 'data-theme': id, title: t.label,
      onClick: () => this._setTheme(id) },
    h('span', { class: 'sample', style: `background:${t.bg};color:${t.fg}`, text: 'Aa' }), h('span', { class: 'name', text: t.label }));
    box.append(
      h('button', { class: 'btn primary addbig', onClick: () => this._openDrawer('add') }, icon('plus'), 'Add something'),
      h('h3', { text: 'This pane' }),
      ...this._shapeFields(pane),
      h('label', { class: 'lbl', text: 'Theme' }),
      h('div', { class: 'themecards' }, themeCard('', { label: 'Original', bg: '#000000', fg: '#f2f2f2' }), Object.entries(THEMES).map(([id, t]) => themeCard(id, t))),
      ...(pane.theme ? [h('label', { class: 'check', title: lightTheme ? 'A light theme needs its own light background (its text is dark)' : 'Use the theme’s own lit background instead of black' },
        h('input', { type: 'checkbox', id: 'themebgpick', checked: useThemeBg, disabled: lightTheme, onChange: (ev) => this._setPaneField('own_background', ev.target.checked ? null : true) }), 'Theme background')] : []),
      h('label', { class: 'lbl', text: 'Background' }),
      h('div', { class: 'row', style: 'gap:8px;flex-wrap:nowrap;align-items:center' },
        h('input', { type: 'color', class: 'swatch', id: 'bgpick', value: HEX6.test(pane.background || '') ? pane.background : '#000000', disabled: useThemeBg,
          title: useThemeBg ? 'The theme sets the background. Untick Theme background to pick your own.' : 'Background. Pure black is see-through on a two-way mirror.',
          onChange: (ev) => this._setPaneField('background', ev.target.value.toLowerCase() === '#000000' ? null : ev.target.value.toLowerCase()) }),
        h('span', { class: 'hint', text: 'Black keeps the glass a mirror.' })),
      ...this._photoBackgroundFields(pane),
      h('label', { class: 'lbl', text: 'Brightness while this pane shows' }),
      h('select', { id: 'brightpick', class: 'field', title: 'Sets the mirror’s brightness when this pane comes up. Moving the mirror’s Brightness slider later wins until the next pane change.', onChange: (ev) => this._setPaneField('brightness', ev.target.value === '' ? null : parseInt(ev.target.value, 10)) },
        h('option', { value: '', text: 'Don’t change it' }), [10, 20, 30, 40, 50, 60, 70, 80, 90, 100].map((n) => h('option', { value: n, selected: pane.brightness === n, text: n + '%' })),
        pane.brightness != null && pane.brightness % 10 ? h('option', { value: pane.brightness, selected: true, text: pane.brightness + '%' }) : null),
      h('div', { class: 'section', text: 'While you edit and on the mirror' }),
      h('label', { class: 'lbl', text: 'Snap to grid' }),
      h('select', { id: 'gridpick', class: 'field', title: 'Snap size while you drag (kept in this browser)',
        onChange: (ev) => { try { localStorage.setItem('glass_panes_grid', ev.target.value); } catch (e) { /* ignore */ } this._renderInspector(); } },
      ops.GRID_CHOICES.map((n) => h('option', { value: n, selected: this._grid() === n, text: n ? n + ' px' : 'Off (any pixel)' }))),
      h('div', { class: 'hint', 'data-hint': 'snap', text: 'Drags snap to edges, the middle and other widgets. Hold Alt to place freely. Arrow keys move one step, Shift + arrow one pixel.' }),
      toggle('fadepick', 'Fade', 'Widgets with a When it shows rule fade in and out', !!(pane.motion && pane.motion.widgets === 'fade'), (on) => this._setPaneField('motion', on ? { widgets: 'fade' } : null)),
      ...(pane.motion && pane.motion.widgets === 'fade' ? [
        h('label', { class: 'lbl', text: 'Fade length' }),
        h('select', { id: 'fadelenpick', class: 'field', title: 'How long a widget takes to fade in or out',
          onChange: (ev) => { const s = parseFloat(ev.target.value); this._setPaneField('motion', s === 0.6 ? { widgets: 'fade' } : { widgets: 'fade', fade_s: s }); } },
        [[0.6, 'Quick (0.6 s)'], [1, '1 second'], [1.5, '1.5 seconds'], [2, 'Slow (2 s)']].map(([s, text]) =>
          h('option', { value: s, text, selected: (pane.motion.fade_s || 0.6) === s })),
        pane.motion.fade_s && ![0.6, 1, 1.5, 2].includes(pane.motion.fade_s) ? h('option', { value: pane.motion.fade_s, selected: true, text: pane.motion.fade_s + ' s' }) : null)] : []),
      toggle('driftpick', 'Burn-in drift', 'The whole pane moves a few pixels over 40 minutes', pane.burn_in_saver === true, (on) => this._setPaneField('burn_in_saver', on ? true : null)));
  }

  /** "Shape" in This pane: tall 1080 x 1920, or wide 1920 x 1080 for a mirror hung on its side, with a word when it does not match where it shows. */
  _shapeFields(pane) {
    const wide = ops.isWide(pane);
    const turned = this._mirrorShapes();
    const on = new Set(this._displaysShowing().map((d) => d.name));
    const odd = (wide ? turned.tall : turned.wide).filter((n) => on.has(n));
    const hint = odd.length ? 'Shown on ' + odd.join(', ') + ', which is ' + (wide ? 'standing up' : 'on its side') + ', so it shows as a ' + (wide ? 'band across' : 'strip down') + ' the middle.'
      : wide ? 'For a mirror hung on its side.' : 'For a mirror standing up.';
    return [
      h('label', { class: 'lbl', text: 'Shape' }),
      h('select', { id: 'shapepick', class: 'field', title: 'Turning a pane keeps each widget’s size and moves it to the same part of the screen', onChange: (ev) => this._setShape(ev.target.value === 'wide') },
        h('option', { value: 'tall', selected: !wide, text: 'Tall (1080 × 1920)' }), h('option', { value: 'wide', selected: wide, text: 'Wide (1920 × 1080)' })),
      h('div', { class: 'hint', 'data-hint': 'shape', text: hint }),
    ];
  }

  /** "Background photo" in This pane: none, one photo, or a slideshow of a media folder (pane.photo_background). The photos come from the
   *  same place as the Photo slideshow widget and are shrunk by the integration before a display gets them. */
  _photoBackgroundFields(pane) {
    const bg = pane.photo_background || null;
    const mode = !bg ? '' : bg.photo ? 'one' : 'show';
    const set = (changes) => {
      const next = { ...(bg || {}), ...changes };
      Object.keys(next).forEach((k) => { if (next[k] == null || next[k] === '') delete next[k]; });
      this._setPaneField('photo_background', next.folder ? next : null);
    };
    const opt = (value, text, on) => h('option', { value, text, selected: on });
    const fields = [
      h('label', { class: 'lbl', text: 'Background photo' }),
      h('select', { id: 'photobgmode', class: 'field', onChange: (ev) => {
        const v = ev.target.value;
        if (!v) { this._setPaneField('photo_background', null); return; }
        if (!bg || !bg.folder) { this._photoBgDraft = v; this._renderInspector(); return; }      // ask for the folder first
        if (v === 'show') { set({ photo: null }); return; }
        const first = bg.photo || this._photoNames(bg.folder)[0];
        if (first) set({ photo: first }); else this._loadPhotoNames(bg.folder, true);          // the first photo, once the folder is read
      } }, opt('', 'None', !mode && !this._photoBgDraft), opt('one', 'One photo', mode === 'one' || (!mode && this._photoBgDraft === 'one')),
      opt('show', 'Slideshow', mode === 'show' || (!mode && this._photoBgDraft === 'show'))),
    ];
    if (!mode && !this._photoBgDraft) return fields;
    const folder = (bg && bg.folder) || '';
    fields.push(h('input', { id: 'photobgfolder', class: 'field', type: 'text', value: folder, placeholder: 'Photo folder, for example photos/family', maxlength: 240, spellcheck: false,
      onChange: (ev) => {
        const v = ev.target.value.trim();
        if (!v) { this._setPaneField('photo_background', null); return; }
        const wantOne = (mode || this._photoBgDraft) === 'one';
        this._photoBgDraft = null;
        set({ folder: v, photo: wantOne ? (bg && bg.folder === v ? bg.photo : null) : null });
        if (wantOne) this._loadPhotoNames(v, true);
      } }));
    if (!folder) {
      fields.push(h('div', { class: 'hint', text: 'A folder in your Home Assistant media. Full-size photos are fine.' }));
      return fields;
    }
    if (this._photoErrors && this._photoErrors.has(folder)) {
      fields.push(this._loadFailed('the photos in ' + folder, () => { this._photoErrors.delete(folder); this._loadPhotoNames(folder, false); this._renderInspector(); }));
    }
    if (mode === 'one') {
      const names = this._photoErrors && this._photoErrors.has(folder) ? [] : this._photoNames(folder);
      fields.push(h('select', { id: 'photobgpick', class: 'field', title: 'Which photo', onChange: (ev) => set({ photo: ev.target.value }) },
        names.length ? names.map((n) => opt(n, n, n === bg.photo)) : opt(bg.photo || '', bg.photo || 'Looking in the folder…', true),
        bg.photo && names.length && !names.includes(bg.photo) ? opt(bg.photo, bg.photo + ' (not found)', true) : null));
    } else {
      const secs = bg.interval_s || 300;
      fields.push(h('select', { id: 'photobgsecs', class: 'field', title: 'How long each photo stays', onChange: (ev) => set({ interval_s: parseInt(ev.target.value, 10) }) },
        [[30, 'Every 30 seconds'], [60, 'Every minute'], [300, 'Every 5 minutes'], [900, 'Every 15 minutes'], [3600, 'Every hour']].map(([n, t]) => opt(n, t, n === secs)),
        [30, 60, 300, 900, 3600].includes(secs) ? null : opt(secs, 'Every ' + secs + ' seconds', true)));
    }
    const dim = Number(bg.dim) || 0;
    fields.push(h('select', { id: 'photobgdim', class: 'field', title: 'A dark veil over the photo so text stays readable', onChange: (ev) => set({ dim: parseFloat(ev.target.value) || null }) },
      [[0, 'No dimming'], [0.2, 'Dim a little'], [0.4, 'Dim'], [0.6, 'Dim a lot']].map(([n, t]) => opt(n, t, Math.abs(n - dim) < 0.01)),
      [0, 0.2, 0.4, 0.6].some((n) => Math.abs(n - dim) < 0.01) ? null : opt(dim, 'Dim ' + Math.round(dim * 100) + '%', true)),
    h('div', { class: 'hint', text: 'A photo is not see-through on a mirror (only black is).' }));
    return fields;
  }

  /** File names in a media folder for the "One photo" list, read once per folder from the slideshow listing. */
  _photoNames(folder) {
    const cache = this._photoNameCache || (this._photoNameCache = new Map());
    if (!cache.has(folder) && !(this._photoErrors && this._photoErrors.has(folder))) this._loadPhotoNames(folder, false);
    return cache.get(folder) || [];
  }

  _loadPhotoNames(folder, pickFirst) {
    const cache = this._photoNameCache || (this._photoNameCache = new Map());
    if (cache.has(folder) && !pickFirst) return;
    cache.set(folder, cache.get(folder) || []);
    if (this._photoErrors) this._photoErrors.delete(folder);
    Promise.resolve(this._hass ? this.ws({ type: 'glass_panes/slideshow/list', folder, w: 128, h: 128 }) : { items: [] })
      .then((r) => {
        const names = (r.names || []).filter((n) => typeof n === 'string');
        cache.set(folder, names);
        const bg = this.edit && this.edit.pane.photo_background;
        if (pickFirst && bg && bg.folder === folder && !bg.photo && names.length) this._setPaneField('photo_background', { ...bg, photo: names[0] });
        else if (this.edit && !this.edit.selected.length && this._paneView !== 'add') this._renderInspector();
      }).catch(() => {
        (this._photoErrors || (this._photoErrors = new Set())).add(folder);
        cache.delete(folder);
        if (this.edit && !this.edit.selected.length && this._paneView !== 'add') this._renderInspector();
      });
  }

  _renderAddPanel(box) {
    const D = this._addState || (this._addState = { mode: 'add', docked: true, tab: 'elements', query: '', open: null });
    D.host = box;
    this._renderDrawer(D);
  }

  _openDrawer(mode, target) {
    if (mode === 'add') {                                         // "+ Add": let go of the selection so the Add panel shows
      if (!this.edit) return;
      this._selectWidgets([], 'add');
      setTimeout(() => { const q = this.$('inspector').querySelector('input'); if (q) q.focus(); }, 60);
      return;
    }
    this._drawer = { mode, target, host: this.$('drawer'), tab: mode === 'bind' ? 'entities' : 'elements', query: '', open: null };
    this._renderDrawer(this._drawer);
    this.$('scrim').classList.add('open');
    this.$('drawer').classList.add('open');
    setTimeout(() => { const q = this.$('drawer').querySelector('input'); if (q) q.focus(); }, 60);
  }

  _closeDrawer() {
    if (!this._built) return;
    this.$('scrim').classList.remove('open');
    this.$('drawer').classList.remove('open');
  }

  _renderDrawer(D = this._drawer) {
    const dr = D.host;
    dr.textContent = '';
    const bind = D.mode === 'bind';
    const search = h('input', { class: 'field', placeholder: 'Search your entities…', value: D.query, onInput: (ev) => { D.query = ev.target.value; this._renderDrawerList(D); } });
    const head = h('header', D.docked ? { style: 'padding: 0 0 8px' } : {},
      h('h2', {}, bind ? 'Choose an entity' : 'Add to this pane', D.docked ? null : h('button', { class: 'btn icon ghost', title: 'Close', onClick: () => this._closeDrawer() }, icon('x'))));
    if (!bind) {
      head.append(h('div', { class: 'seg' },
        ['elements', 'entities', 'groups'].map((t) => h('button', { class: D.tab === t ? 'on' : '', text: t === 'entities' ? 'By entity' : t === 'groups' ? 'Saved sets' : 'Widgets', onClick: () => { D.tab = t; this._renderDrawer(D); } }))));
    }
    if (!bind && D.docked) {
      head.prepend(h('button', { class: 'btn sm ghost backlink', id: 'panelink', onClick: () => { this._paneView = 'pane'; this._renderInspector(); } }, '← This pane'));
      head.append(h('div', { class: 'hint', text: 'Drag to move. Drag a corner to resize.' }));
    }
    if (D.tab === 'entities') head.append(search);
    if (D.tab === 'elements') head.append(h('input', { class: 'field', type: 'search', 'data-field': 'widget-search', placeholder: 'Search widgets, like door or power…', value: D.wquery || '',
      onInput: (ev) => { D.wquery = ev.target.value; this._renderDrawerList(D); } }));
    dr.append(head, h('div', { class: 'list', style: D.docked ? 'padding: 0' : '' }));
    this._renderDrawerList(D);
  }

  _renderDrawerList(D = this._drawer) {
    const list = D.host && D.host.querySelector('.list');
    if (!list) return;
    list.textContent = '';
    if (D.tab === 'groups') { this._renderSetsList(list, D); return; }
    if (D.tab === 'elements') {
      // every kind of widget as a card with a small live preview (made-up data); a card that needs data says where to get it
      this._clearCardPreviews();
      const cat = D.cat || 'all';
      list.append(h('div', { class: 'cats' }, WIDGET_GROUPS.map(([id, label]) => h('button', { class: 'catchip' + (cat === id ? ' on' : ''), 'data-cat': id, text: label,
        onClick: () => { D.cat = id; this._renderDrawerList(D); } }))));
      const ww = this._worksWithError ? null : this._loadWorksWith();
      if (this._worksWithError) list.append(this._loadFailed('which integrations feed each widget', () => { this._worksWithError = false; this._loadWorksWith(); this._renderDrawerList(D); }));
      const cards = h('div', { class: 'wcards' });
      const q = (D.wquery || '').trim();
      // a search looks through every kind (the chips narrow only when nothing is typed)
      const shown = ops.catalogueEntries(this.state.registry).filter((e) => e.box && !(this._solo && NEEDS_HA.has(e.type)) && (q ? ops.widgetMatches(e, q, ELEMENT_INFO[e.type]) : cat === 'all' || (cat === 'custom' ? e.custom : widgetGroup(e.type, this.state.registry[e.type]) === cat)));
      if (cat === 'custom' && !q) list.append(this._customHead(D));
      else if (!shown.length) list.append(h('div', { class: 'empty', text: 'No widget matches “' + q + '”. Try another word, or By entity to start from something in your home.' }));
      shown.forEach((e) => {
        const prev = h('span', { class: 'wprev', 'aria-hidden': 'true' });
        const card = h('div', { class: 'wcard', 'data-widget-type': e.type },
          h('button', { class: 'tile', 'data-type': e.type, title: 'Add ' + e.label + ' to this pane', onClick: () => this._addWidget(e.type, e.label) },
            prev, h('b', { text: e.label }, e.custom ? h('span', { class: 'custombadge', text: 'Custom' }) : null), h('span', { class: 'sub', text: ELEMENT_INFO[e.type] || e.description })));
        const links = (ww && ww[e.type]) || [];
        if (e.needs && this._solo) { if (SOLO_NEEDS[e.type]) card.append(h('div', { class: 'needs' }, h('span', { text: SOLO_NEEDS[e.type] }))); }
        else if (e.needs) card.append(h('div', { class: 'needs' }, h('span', { text: 'Needs ' + e.needs + '.' }),
          ...(links.length ? [h('span', { text: ' Get one from ' }), ...links.flatMap((l, i) => [i ? h('span', { text: i === links.length - 1 ? ' or ' : ', ' }) : null,
            h('a', { href: l.url, target: '_blank', rel: 'noopener', title: l.gives, text: l.name + (l.source === 'hacs' ? ' (HACS)' : '') })].filter(Boolean)), h('span', { text: '.' })] : [])));
        cards.append(card);
        this._cardPreview(prev, e);
      });
      list.append(cards);
      return;
    }
    const states = (this._hass && this._hass.states) || {};
    const q = D.query.trim().toLowerCase();
    const domains = D.mode === 'bind' && D.target.def.domains && D.target.def.domains.length ? D.target.def.domains : null;
    let ids = Object.keys(states).filter((id) => !domains || domains.includes(id.split('.')[0]));
    if (q) ids = ids.filter((id) => id.includes(q) || this._friendly(id).toLowerCase().includes(q));
    const rank = (id) => { const i = DOMAIN_ORDER.indexOf(id.split('.')[0]); return i < 0 ? 99 : i; };
    ids.sort((a, b) => rank(a) - rank(b) || a.localeCompare(b));
    if (!ids.length) { list.append(h('div', { class: 'empty', text: q ? 'Nothing matches “' + D.query + '”.' : 'No entities of this kind found in Home Assistant yet.' })); return; }
    const shown = ids.slice(0, q ? 120 : 80);
    let group = null;
    shown.forEach((id) => {
      const domain = id.split('.')[0];
      if (domain !== group) { group = domain; list.append(h('div', { class: 'group', text: domain.replace(/_/g, ' ') })); }
      const s = states[id];
      const cands = D.mode === 'add' ? ops.candidatesFor(id, s, this.state.registry) : [];
      const row = h('div', { class: 'ent', onClick: () => {
        if (D.mode === 'bind') { this._bindEntity(D.target.id, D.target.slot, D.target.def.kind, id); return; }
        if (cands.length === 1) { this._addWidget(cands[0].type, cands[0].label, id, cands[0].slot, cands[0].kind); return; }
        D.open = D.open === id ? null : id; this._renderDrawerList(D);
      } },
      h('div', { class: 'row' }, h('div', { class: 'grow' }, h('div', { class: 'name', text: this._friendly(id) }), h('div', { class: 'sub', text: id })), h('span', { class: 'sub', text: String(s.state).slice(0, 18) })));
      if (D.open === id && cands.length > 1) {
        row.append(h('div', { class: 'add' }, cands.map((c, i) => h('button', { class: 'btn sm' + (i === 0 ? ' primary' : ''), onClick: (ev) => { ev.stopPropagation(); this._addWidget(c.type, c.label, id, c.slot, c.kind); } }, 'Add as ' + c.label))));
      }
      list.append(row);
    });
    if (ids.length > shown.length) list.append(h('div', { class: 'hint', style: 'padding:12px 8px', text: (ids.length - shown.length) + ' more. Type in the search box to narrow it down.' }));
  }
}

addSettingsPage(GlassPanesPanel);
addSavedSets(GlassPanesPanel);
addCardsUi(GlassPanesPanel);
if (!customElements.get('glass-panes-panel')) customElements.define('glass-panes-panel', GlassPanesPanel);      // a second load of this file (a panel reload after an update) must not throw
