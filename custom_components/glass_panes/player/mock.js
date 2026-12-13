// Made-up data so a pane can be previewed with no Home Assistant at all: MockClient answers like the real client, and mockBindings
// gives every widget something to read. The builder's preview and catalogue use it, and the player only when asked (?mock=1).
// It lives in its own file so a display that talks to a real Home Assistant never downloads it.

import { slugDomain } from './util.js';

function hash(str) {
  let h = 0;
  for (let i = 0; i < str.length; i++) h = (Math.imul(h, 31) + str.charCodeAt(i)) >>> 0;
  return h;
}

// Made-up album art for the sample track: a plain square of colour with a few circles, drawn inline as an SVG data link,
// so previews never load a picture from anywhere.
export const MOCK_ALBUM_ART = 'data:image/svg+xml;utf8,' + encodeURIComponent(
  '<svg xmlns="http://www.w3.org/2000/svg" width="300" height="300" viewBox="0 0 300 300">' +
  '<defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#1f4e79"/><stop offset="1" stop-color="#c0583a"/></linearGradient></defs>' +
  '<rect width="300" height="300" fill="url(#g)"/><circle cx="150" cy="150" r="90" fill="none" stroke="#f2e6c9" stroke-width="10"/>' +
  '<circle cx="150" cy="150" r="48" fill="#f2e6c9"/><circle cx="230" cy="70" r="22" fill="#e8b04a"/></svg>');

// A little round badge with the team's first letter, standing in for the team logo a real sensor would give.
function badge(name, color) {
  const svg = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100"><circle cx="50" cy="50" r="46" fill="' + color +
    '"/><text x="50" y="67" font-size="50" text-anchor="middle" fill="#fff" font-family="sans-serif">' + name.charAt(0) + '</text></svg>';
  return 'data:image/svg+xml;utf8,' + encodeURIComponent(svg);
}

const TEAMS = [['Lions', 'Vikings'], ['Spurs', 'Jazz'], ['Red Wings', 'Bruins'], ['Cubs', 'Cardinals']];

export class MockClient {
  async mediaUrl() { return null; }          // nothing is uploaded in mock mode

  // Six made-up pictures, so a fresh install (or ?mock=1) shows the slideshow working with no folder at all.
  async slideshowItems(folder, w, h, name) {
    const tones = [['#1f4e79', '#c0583a'], ['#2f6b4f', '#e8b04a'], ['#5b3a7a', '#e07a8a'], ['#27566b', '#8cc7b0'], ['#7a3b2e', '#f2d8a7'], ['#33415c', '#9db4d4']];
    const items = tones.map((t, i) => 'data:image/svg+xml;utf8,' + encodeURIComponent(
      '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 400 300"><defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="' + t[0] +
      '"/><stop offset="1" stop-color="' + t[1] + '"/></linearGradient></defs><rect width="400" height="300" fill="url(#g)"/><text x="200" y="170" font-size="64" ' +
      'text-anchor="middle" fill="#fff" fill-opacity=".85" font-family="sans-serif">Photo ' + (i + 1) + '</text></svg>'));
    return { items: folder ? (name ? items.slice(0, 1) : items) : [], problem: null };
  }

  // Made-up headlines for the news feed widget (demo data and ?mock=1).
  async feed() {
    const now = Math.floor(Date.now() / 1000);
    const items = [
      ['City council approves new bike lanes on Main Street', 'The plan adds 4 miles of protected lanes by next summer.', 2],
      ['Local library extends weekend hours through the winter', 'Saturday and Sunday opening moves to 9 am.', 5],
      ['High school robotics team heads to the state final', 'The team won its regional round on Saturday.', 9],
      ['Why your energy bill is going up this month', '', 12],
      ['Farmers market moves indoors for the cold season', 'Find it at the community hall from December.', 20],
    ].map(([title, summary, h], i) => ({ title, summary, link: 'https://example.com/' + i, time: now - h * 3600 }));
    return { title: 'Demo News', items, hash: 'demo', problem: null };
  }

  async picture(entity) {
    if (String(entity || '').startsWith('media_player.')) return MOCK_ALBUM_ART;          // a cover, not a camera snapshot
    if (/radar/.test(String(entity || ''))) {                                            // a made-up radar map
      return 'data:image/svg+xml;utf8,' + encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 400 400"><rect width="400" height="400" fill="#1d2a38"/>' +
        '<path d="M0 260 C80 230 120 300 200 270 S330 210 400 240" stroke="#3b5068" stroke-width="3" fill="none"/><path d="M60 0 L140 400 M300 0 L250 400" stroke="#3b5068" stroke-width="2"/>' +
        '<ellipse cx="150" cy="150" rx="90" ry="55" fill="#6bcb77" opacity=".8"/><ellipse cx="160" cy="145" rx="45" ry="28" fill="#ffd93d" opacity=".9"/><ellipse cx="165" cy="142" rx="15" ry="10" fill="#ff5c5c"/>' +
        '<ellipse cx="290" cy="290" rx="70" ry="40" fill="#4d96ff" opacity=".7"/><circle cx="210" cy="215" r="5" fill="#fff"/></svg>');
    }
    return 'data:image/svg+xml;utf8,' + encodeURIComponent(
      '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 400 300"><rect width="400" height="300" fill="#26364a"/><circle cx="130" cy="110" r="38" fill="#e8b04a"/>' +
      '<path d="M0 300 L120 170 L200 240 L290 140 L400 300 Z" fill="#4f7a63"/><text x="200" y="285" font-size="22" text-anchor="middle" fill="#fff" font-family="sans-serif">' +
      String(entity || '').replace(/[<>&"]/g, '') + '</text></svg>');
  }

  constructor(time) {
    this.time = time;
    this.live = true;
    this.over = {};        // states set by hand with set(), for testing pane switching
    this.listeners = [];
  }

  onChange(fn) { this.listeners.push(fn); }

  set(id, state, attributes = {}) {
    this.over[id] = { state, attributes };
    this.listeners.forEach((fn) => fn(id, this._state(id)));
  }

  track() { /* nothing to subscribe to */ }

  connect() { /* nothing to connect */ }

  async state(id) {
    // dev previews only: ?states=<file> (a JSON map of entity id -> state) puts real-looking states in place of the made-up ones
    if (this._file === undefined) {
      const f = typeof location !== 'undefined' && new URLSearchParams(location.search).get('states');
      this._file = f ? fetch(f).then((r) => r.json()).catch(() => ({})) : Promise.resolve({});
    }
    const real = (await this._file)[id];
    return real || this._state(id);
  }

  _state(id) {
    if (id in this.over) return { entity_id: id, state: this.over[id].state, attributes: this.over[id].attributes, last_changed: new Date().toISOString() };
    const domain = slugDomain(id), name = String(id).split('.')[1] || '', now = Date.now(), iso = (t) => new Date(t).toISOString();
    // a made-up home for the live radar map (Kansas City, the middle of the US radar network)
    if (domain === 'zone') return { entity_id: id, state: '0', attributes: { latitude: 39.1, longitude: -94.6, friendly_name: 'Home' }, last_changed: iso(now) };
    const make = (state, attributes = {}) => ({ entity_id: id, state, attributes, last_changed: iso(now - 3600000), last_updated: iso(now) });
    switch (domain) {
      case 'weather': return make('partlycloudy', { temperature: 61, friendly_name: 'Weather' });
      case 'person': {
        const home = hash(name) % 2 === 0;
        return make(home ? 'home' : 'not_home', { friendly_name: ['Alex Morgan', 'Sam Rivera', 'Jo Kim'][hash(name) % 3] });
      }
      case 'light': {
        if (name.endsWith('_all')) {
          return make('on', { entity_id: [1, 2, 3, 4, 5, 6, 7, 8].map((n) => 'light.demo_' + n) });
        }
        return make(hash(name) % 2 ? 'on' : 'off');
      }
      case 'media_player': {
        // a widget's first made-up player (its name ends in _1) always plays, so a sample preview always has a track to show
        const first = /_1$/.test(name) || hash(name) % 3 === 0;
        return first
          ? make('playing', { friendly_name: 'Living room speaker', media_title: 'Blue in Green', media_artist: 'Miles Davis', media_album_name: 'Kind of Blue', app_name: 'Music', entity_picture: MOCK_ALBUM_ART })
          : make('idle', { friendly_name: 'Bedroom speaker' });
      }
      case 'input_text': case 'text': return make('Welcome home');
      case 'binary_sensor': return make(name === 'demo_a' ? 'on' : 'off', { friendly_name: name });
      case 'lock': return make('locked');
      case 'todo': return make('3');
      case 'calendar': return make('off');
      case 'event': {
        const n = 1 + hash(name) % 3, topics = ['Council approves the new transit budget', 'Senate votes on the spending bill', 'Mayor announces a downtown plan'];
        return make(iso(now - n * 3600000), {
          title: topics[(n - 1) % 3], link: 'https://example.invalid/story/' + name, friendly_name: 'Demo news',
          description: '<p>A short summary of the story that sits under the headline in the feed.</p>', content: '',
        });
      }
      case 'sensor': {
        const m = /^demo_team_(\d)$/.exec(name);
        if (m) return this._game(id, +m[1]);
        const v = (hash(name) % 700) / 10 + 20;
        return make(v.toFixed(1), { unit_of_measurement: '%', friendly_name: name });
      }
      default: return make('on');
    }
  }

  _game(id, n) {
    const now = Date.now(), h = 3600000, [team, opp] = TEAMS[(n - 1) % TEAMS.length];
    const base = { team_name: team, opponent_name: opp, team_logo: badge(team, '#3a7bd5'), opponent_logo: badge(opp, '#c0562b'), team_colors: ['#4a90d9'], tv_network: 'NET', league: 'DEMO', team_homeaway: n % 2 ? 'home' : 'away' };
    const kinds = {
      1: ['POST', now - 3 * h, { team_score: 27, opponent_score: 20, team_winner: true }],
      2: ['PRE', now + 2 * h, {}],
      3: ['IN', now - h, { team_score: 2, opponent_score: 1, clock: '5:12', quarter: 3 }],
      4: ['PRE', now + 30 * h, {}],
    };
    const [state, t, extra] = kinds[n] || kinds[4];
    return { entity_id: id, state, attributes: { ...base, ...extra, date: new Date(t).toISOString() }, last_changed: new Date(now).toISOString() };
  }

  // Hard cases for the calendar grids (a widget whose id has "stress" in it): very long names, one long unbroken word, busy days,
  // events with no name (private events), all-day events running over a week and over the month's end, a party that crosses midnight.
  _calendarStress(id, start, end) {
    const h = 3600000, out = [], pad = (v) => String(v).padStart(2, '0'), seed = hash(String(id)) % 5;
    const date = (ms) => { const p = this.time.parts(new Date(ms + 6 * h)); return p.y + '-' + pad(p.mo) + '-' + pad(p.d); };
    const long = ['Parent-teacher conference with Ms. Abernathy-Kowalczyk', 'Supercalifragilisticexpialidocious', 'Pick up dry cleaning and groceries on the way home', 'Q4 planning offsite (bring laptop)'];
    for (let d = 0, m = start.getTime(); m < end.getTime(); d++, m += 24 * h) {
      const busy = (d + seed) % 6 === 0 ? 9 : (d + seed) % 3;            // some days hold nine events
      for (let k = 0; k < busy; k++) out.push({ summary: k % 4 === 3 ? '' : long[(d + k + seed) % long.length], start: { dateTime: new Date(m + (7 + k) * h + 15 * 60000).toISOString() }, end: { dateTime: new Date(m + (8 + k) * h).toISOString() } });
      if ((d + seed) % 9 === 4) out.push({ summary: 'Late party', start: { dateTime: new Date(m + 22 * h).toISOString() }, end: { dateTime: new Date(m + 26 * h).toISOString() } });
    }
    const s = start.getTime(), e = end.getTime();
    out.push({ summary: 'Family vacation to the lake house', start: { date: date(s + (5 + seed) * 24 * h) }, end: { date: date(s + (12 + seed) * 24 * h) } });
    out.push({ summary: 'Conference', start: { date: date(e - 3 * 24 * h) }, end: { date: date(e + 4 * 24 * h) } });
    return out;
  }

  async calendar(id, start, end) {
    const h = 3600000;
    // a grid asks for weeks at once: spread a few made-up events over those days (a one-day ask gets the usual four)
    if (end && end.getTime() - start.getTime() > 36 * h && /stress/.test(String(id))) return this._calendarStress(id, start, end);
    if (end && end.getTime() - start.getTime() > 36 * h) {
      const out = [], names = ['Gym', 'Dentist', 'Book club', 'Soccer practice', 'Dinner with friends', 'Team standup', 'Piano lesson', 'Date night'];
      const pad = (v) => String(v).padStart(2, '0'), seed = hash(String(id));
      for (let d = 0, m = start.getTime(); m < end.getTime(); d++, m += 24 * h) {
        const n = (seed + d * 7) % 5 === 0 ? 0 : (seed + d * 3) % 4;     // 0-3 events, some days empty
        for (let k = 0; k < n; k++) out.push({ summary: names[(seed + d + k * 3) % names.length], start: { dateTime: new Date(m + (8 + k * 4 + (seed % 3)) * h).toISOString() } });
        if ((seed + d) % 11 === 0) { const p = this.time.parts(new Date(m + 6 * h)); out.push({ summary: 'Sam’s birthday', start: { date: p.y + '-' + pad(p.mo) + '-' + pad(p.d) } }); }
      }
      return out;
    }
    const t = this.time, p = t.parts(new Date(start.getTime() + 6 * h)), pad = (v) => String(v).padStart(2, '0');
    const date = p.y + '-' + pad(p.mo) + '-' + pad(p.d);
    const all = [
      { summary: 'Team standup', start: { dateTime: new Date(start.getTime() + 9 * h).toISOString() } },
      { summary: 'Dentist', start: { dateTime: new Date(start.getTime() + 14.5 * h).toISOString() } },
      { summary: 'Dinner with friends', start: { dateTime: new Date(start.getTime() + 18 * h).toISOString() } },
      { summary: 'Sam’s birthday', start: { date } },
    ];
    return hash(String(id)) % 2 ? all.slice(0, 3) : all.slice(1);
  }

  async service(domain, name, data) {
    const t = this.time, ent = data.entity_id;
    if (domain === 'weather') {
      const out = [];
      if (data.type === 'twice_daily') {
        for (let i = 0; i < 4; i++) {
          const day = t.dayStart(i), dt = new Date(day.getTime() + 7 * 3600000);
          out.push({ datetime: dt.toISOString(), is_daytime: true, temperature: 76 - i, condition: 'sunny' });
          out.push({ datetime: new Date(day.getTime() + 19 * 3600000).toISOString(), is_daytime: false, temperature: 58 - i, condition: 'clear-night' });
        }
      } else {
        for (let i = 0; i < 4; i++) out.push({ datetime: t.dayStart(i).toISOString(), temperature: 76 - i, templow: 58 - i, condition: 'sunny' });
      }
      return { service_response: { [ent]: { forecast: out } } };
    }
    if (domain === 'todo') {
      // made-up items; due dates near today (in the display's zone) so sticky notes show their Late / Today / weekday chips
      const day = (n) => { const p = t.parts(new Date(t.dayStart(0).getTime() + (n * 24 + 12) * 3600000)); return p.y + '-' + String(p.mo).padStart(2, '0') + '-' + String(p.d).padStart(2, '0'); };
      return { service_response: { [ent]: { items: [{ summary: 'Take out the recycling', due: day(0) }, { summary: 'Call the plumber', description: 'about the kitchen tap' },
        { summary: 'Buy milk' }, { summary: 'Water the plants', due: day(-1) }, { summary: 'Book the train', due: day(3) }, { summary: 'Dentist 2:30', description: 'bring the card', due: day(1) }] } } };
    }
    return null;
  }
}

// For previews: invents a binding for every slot of every widget in a pane, so the whole pane has something to show.
export function mockBindings(registry, pane) {
  const widgets = {};
  for (const w of pane.widgets) {
    const slots = (registry[w.type] || {}).slots || {};
    const out = {};
    // a message with its own lines shows those lines in the preview too (its entity slot is optional)
    if (w.type === 'message' && w.options && Array.isArray(w.options.lines) && w.options.lines.length) continue;
    for (const [name, spec] of Object.entries(slots)) {
      // an image shows its uploaded picture; it only shows an entity's picture when someone bound one, so demo data invents none
      if (w.type === 'image' && spec.required === false) continue;
      // a countdown counts to its own date unless someone bound a calendar; demo data must not invent one (the preview would lie)
      if (w.type === 'countdown' && spec.required === false && !(w.options && w.options.match)) continue;
      if (w.type === 'weather_particles' && name === 'snow_depth') continue;   // a made-up depth would bury every preview in a full pile
      if (w.type === 'radar' && w.options && (w.options.url || w.options.source === 'live_map')) continue;   // a radar from the web needs no made-up entity
      const dom = (spec.domains && spec.domains[0]) || 'sensor';
      if (spec.kind === 'entity') out[name] = dom + '.demo_' + w.id;
      else if (spec.kind === 'entities') {
        if (w.type === 'sports') out[name] = [1, 2, 3, 4].map((n) => 'sensor.demo_team_' + n);
        else if (w.type === 'lights_summary') out[name] = ['light.demo_all'];
        else out[name] = [1, 2, 3].map((n) => dom + '.demo_' + w.id + '_' + n);
      } else if (spec.kind === 'checks') {
        out[name] = [
          { entity: 'binary_sensor.demo_a', name: 'Front door', bad: ['on'], text: 'is open' },
          { entity: 'binary_sensor.demo_b', name: 'Back door', bad: ['on'], text: 'is open' },
        ];
      } else if (spec.kind === 'feeds') {
        out[name] = [1, 2, 3].map((n) => ({ entity: 'event.demo_feed_' + n, name: 'Demo News', filter: 'all' }));
      }
    }
    if (Object.keys(out).length) widgets[w.id] = out;
  }
  return widgets;
}
