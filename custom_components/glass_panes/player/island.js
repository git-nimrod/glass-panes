// Island mode (?island=<widget id>&pane=<pane id>): the Mirror Kiosk app draws a pane natively and asks the browser engine for only the
// widgets it can't draw itself (a WebRTC-only camera, a dashboard with browser-only cards, a widget or option not native yet). The app
// puts a small browser box exactly over that widget's spot and loads the player like this: the one widget, at the top left, filling the
// box, on the pane's own background and theme. The pane stays put (the app switches panes, not this page), and nothing here talks to
// the app (no heartbeat, brightness or video), so an island can never take the screen over. Loaded only in island mode.

/** The pane with only widget [id], moved to the top left; no photo background (the app draws that) and no brightness. */
export function islandPane(pane, id) {
  const w = (pane.widgets || []).find((x) => x.id === id);
  if (!w) throw new Error('pane "' + pane.id + '" has no widget "' + id + '"');
  const one = Object.assign({}, w, { x: 0, y: 0 });
  delete one.flow; delete one.z;
  const out = Object.assign({}, pane, { widgets: [one] });
  delete out.photo_background; delete out.brightness;
  return out;
}

/** The stage at the top left, the widget's own size (so nothing reaches past the box: a phone-style browser would widen the page to
 *  a 1080 px stage), scaled so the widget fills the window (1:1 on the mirror, where the box is the widget's size). */
export function islandFit(stage, w) {
  const ww = Math.max(1, (w && w.w) || 1080), hh = Math.max(1, (w && w.h) || 1920);
  stage.style.width = ww + 'px'; stage.style.height = hh + 'px';
  const s = document.documentElement.clientWidth / ww;
  stage.style.left = '0'; stage.style.top = '0'; stage.style.transformOrigin = '0 0';
  stage.style.transform = 'scale(' + s + ')';
}
