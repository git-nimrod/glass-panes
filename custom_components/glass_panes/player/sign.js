// The mic sign, the swipe arrow and gesture setup's words, drawn by the page for a kiosk that can't draw over it (the Linux kiosk): the page asks the kiosk
// every second (/sign). The Android app draws its own and answers /sign with 404, which ends this at once. Loaded only in a kiosk.

export function showMicSign(state) {
  let el = document.getElementById('mic-sign');
  if (!el) { el = document.createElement('div'); el.id = 'mic-sign'; document.body.appendChild(el); }
  const s = ['mic_open', 'listening', 'thinking'].includes(state) ? state : 'off';
  el.className = s;
  el.textContent = s === 'listening' ? 'Listening…' : s === 'thinking' ? 'Thinking…' : '';
}

// Gesture setup on the Linux kiosk (one sweep at a time): Home Assistant's setup screen picks, keeps and redoes; this shows the person
// at the mirror what to do now. Words only: the Linux kiosk has no stick figure.
const SETUP_TITLES = { arm_left: 'Swipe towards your left', arm_right: 'Swipe towards your right', up: 'Swipe up', down: 'Swipe down' };
export function showSetup(s) {
  let el = document.getElementById('gp-setup');
  if (!s) { if (el) el.remove(); return; }
  if (!el) { el = document.createElement('div'); el.id = 'gp-setup'; document.body.appendChild(el); }
  const now = s.phase === 'settle' ? 'Stand still…' : s.phase === 'go' ? 'Go: one sweep'
    : s.phase === 'caught' ? 'Caught' + (s.caught ? ': ' + Math.round(s.caught.travel / 10) + ' % of the view in ' + (s.caught.ms / 1000).toFixed(1) + ' s' : '') : '';
  const how = s.phase === 'settle' ? 'Arms down. Sweep ' + (s.count + 1) + ' of ' + s.target + ' comes next'
    : s.phase === 'go' ? 'Then let your arm come back and stand still'
    : s.phase === 'caught' ? 'Press Keep or Redo in Home Assistant' : 'Pick a gesture in Home Assistant';
  const lines = [['h', 'Gesture setup'], ['t', SETUP_TITLES[s.step] || 'Stand where you usually stand'],
    ['d', s.step ? '\u25CF'.repeat(s.count) + '\u25CB'.repeat(Math.max(0, s.target - s.count)) : ''], ['n ' + s.phase, now], ['w', how]];
  el.replaceChildren(...lines.map(([c, text]) => { const d = document.createElement('div'); d.className = c; d.textContent = text; return d; }));
}

let swiped = null;
export function watchSign(appUrl) {
  const tick = () => fetch(appUrl + '/sign', { mode: 'cors', cache: 'no-store' })
    .then((r) => { if (r.status === 404) throw new Error('no sign here'); return r.json(); })
    .then((d) => {
      showMicSign(d && d.sign);
      showSetup(d && d.setup);
      // a swipe the Linux kiosk saw since the last ask: a big arrow for a moment, as the Android app draws over the page
      if (d && swiped !== null && d.swipes > swiped) {
        const a = document.createElement('div');
        a.className = 'gp-swipe ' + (d.last === 'next' ? 'next' : 'prev');
        a.textContent = d.last === 'next' ? '\u25B6' : '\u25C0';
        document.body.appendChild(a);
        setTimeout(() => a.remove(), 900);
      }
      if (d) swiped = d.swipes | 0;
      setTimeout(tick, 1000);
    })
    .catch((e) => { if (e.message !== 'no sign here') { showMicSign('off'); showSetup(null); setTimeout(tick, 5000); } });
  tick();
}
