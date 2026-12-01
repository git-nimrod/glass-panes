// Puts a feature's CSS where a widget is drawn: the page itself, or the shadow root the builder's preview draws into (a style in the
// page's head does not reach inside a shadow root). Once per place. Used by the modules that load only when a pane needs them.
export function ensureCss(node, id, css) {
  if (typeof document === 'undefined') return;
  const root = node && node.getRootNode ? node.getRootNode() : document;
  const where = typeof ShadowRoot !== 'undefined' && root instanceof ShadowRoot ? root : document;
  if (where.querySelector('#' + id)) return;
  const st = document.createElement('style');
  st.id = id;
  st.textContent = css;
  (where === document ? document.head || document.documentElement : where).appendChild(st);
}
