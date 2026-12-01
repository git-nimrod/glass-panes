// The mic sign and the swipe arrow, drawn by the page for a kiosk that can't draw over it (the Linux kiosk): the page asks the kiosk
// every second (/sign). The Android app draws its own and answers /sign with 404, which ends this at once. Loaded only in a kiosk.

export function showMicSign(state) {
  let el = document.getElementById('mic-sign');
  if (!el) { el = document.createElement('div'); el.id = 'mic-sign'; document.body.appendChild(el); }
  const s = ['mic_open', 'listening', 'thinking'].includes(state) ? state : 'off';
  el.className = s;
  el.textContent = s === 'listening' ? 'Listening…' : s === 'thinking' ? 'Thinking…' : '';
}

let swiped = null;
export function watchSign(appUrl) {
  const tick = () => fetch(appUrl + '/sign', { mode: 'cors', cache: 'no-store' })
    .then((r) => { if (r.status === 404) throw new Error('no sign here'); return r.json(); })
    .then((d) => {
      showMicSign(d && d.sign);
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
    .catch((e) => { if (e.message !== 'no sign here') { showMicSign('off'); setTimeout(tick, 5000); } });
  tick();
}
