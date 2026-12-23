/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// Glass Panes: fits a full-screen island's card to its box. The page is the box, so only the page can see that its card runs past the
// bottom. It looks for the largest zoom (minZoom to maxZoom, glass px per CSS px) at which the whole card fits, and a card that keeps its
// shape at any zoom (a round gauge) is made narrower, down to a third. `ratio`: the browser engine's own px per CSS px.
function vitroFit(win, ratio, minZoom, maxZoom) {
  const doc = win.document;
  const meta = doc.querySelector('meta[name="viewport"]');
  const mount = doc.getElementById('mount');
  const wait = (ms) => new Promise((done) => setTimeout(done, ms));
  let zoom = 0, narrow = 1, settled = 0, busy = false, boxW = 0, boxH = 0;
  const read = () => { const m = /initial-scale=([\d.]+)/.exec(meta.content); return m ? m[1] * ratio : ratio; };
  zoom = read();
  const setZoom = async (z) => {
    if (Math.abs(z - zoom) < 0.005) return;
    zoom = z;
    const s = (z / ratio).toFixed(4);
    meta.content = 'initial-scale=' + s + ',minimum-scale=' + s + ',maximum-scale=' + s;
    if (win.__vitroViewportResize) win.__vitroViewportResize(boxW / z, boxH / z);
    await wait(400);
  };
  const setWidth = (f) => { narrow = f; mount.style.width = f < 1 ? (f * 100).toFixed(1) + '%' : ''; mount.style.margin = f < 1 ? '0 auto' : ''; };
  // How tall the card wants to be, in glass px: with #mount's own height off, or a card of height 100% would always say "the box".
  const tall = () => {
    const card = mount.firstElementChild;
    if (!card) return 0;
    mount.style.height = 'auto';
    const h = card.getBoundingClientRect().height * zoom;
    mount.style.height = '';
    return h;
  };
  const fits = (h) => h <= boxH + 1;
  const search = async () => {
    await setZoom(maxZoom);
    if (fits(tall())) return;
    let lo = minZoom, hi = maxZoom;
    while (hi - lo > 0.05) {
      const mid = Math.round((lo + hi) * 50) / 100;
      await setZoom(mid);
      if (fits(tall())) lo = mid; else hi = mid;
    }
    await setZoom(lo);
  };
  const fit = async () => {
    setWidth(1);
    await search();
    for (let from = 0, h = tall(); !fits(h) && narrow > 0.34; h = tall()) {
      if (from && h >= from - 1) { setWidth(1); await search(); break; }       // narrower made it no shorter (words wrap)
      from = h;
      setWidth(Math.max(0.33, narrow * boxH / h * 0.98));
      await search();
    }
    if (narrow === 1 || !fits(tall())) return;
    // The widest card that fits can have the smallest text (an icon that takes a share of the width leaves no room for the words):
    // give up more width while that evens the two out.
    const score = () => Math.min(zoom / maxZoom, narrow);
    let best = { zoom, narrow, score: score() };
    while (best.zoom / maxZoom < best.narrow && best.narrow > 0.34) {
      setWidth(Math.max(0.33, best.narrow * 0.85));
      await search();
      if (!fits(tall()) || score() <= best.score) { setWidth(best.narrow); await setZoom(best.zoom); break; }
      best = { zoom, narrow, score: score() };
    }
  };
  // The last fit of this kind of card in a box this size: a start, checked like any other.
  const key = () => 'vitro-fit:' + mount.firstElementChild.localName + ':' + Math.round(boxW) + 'x' + Math.round(boxH);
  const good = (h) => fits(h) && (h >= boxH * 0.85 || zoom >= maxZoom - 0.01);
  const check = async () => {
    if (busy) return;
    boxW = win.innerWidth * zoom; boxH = win.innerHeight * zoom;
    const h = tall();
    if (h <= 0 || boxH <= 0 || good(h) || Math.abs(h - settled) <= 2) return;
    busy = true;
    try {
      if (!settled) {
        try {
          const last = JSON.parse(win.localStorage.getItem(key()) || 'null');
          if (last && last.zoom >= minZoom && last.zoom <= maxZoom && last.narrow >= 0.33 && last.narrow <= 1) { setWidth(last.narrow); await setZoom(last.zoom); }
        } catch (e) {}
      }
      if (settled || !good(tall())) await fit();
      settled = tall();
      try { win.localStorage.setItem(key(), JSON.stringify({ zoom, narrow })); } catch (e) {}
    } finally { busy = false; }
  };
  // Once the card has had a moment to fill in, then only when its height has changed.
  setTimeout(check, 1500);
  setInterval(check, 30000);
  return check;
}
