// Widgets people add themselves: a pane widget of type custom:<name> is drawn by config/glass_panes/widgets/<name>/widget.js, which
// Home Assistant serves at /glass_panes/widgets/<name>/widget.js (docs/custom-widgets.md). This file loads only when a pane has one.
// The module's render(ctx) (or its default export) gets the same ctx as a built-in widget (see widgets.js). Its version in the widget
// registry changes whenever a file changes, so a page loads the new code instead of a kept copy.

const mods = new Map();
let registry = null;

function versions() {
  registry = registry || fetch(new URL('../schema/widgets.json', import.meta.url), { cache: 'no-cache' })
    .then((r) => (r.ok ? r.json() : {})).then((j) => j.widgets || {}).catch(() => ({}));
  return registry;
}

/** The builder calls this after "Look again", so the next draw reads the registry and the widget's code afresh. */
export function forget() { registry = null; mods.clear(); }

/** A short line in the widget's box, in the builder and a desktop browser only: on a mirror the box just stays empty. */
function note(ctx, text, bad) {
  if (ctx.kiosk) return;
  const d = document.createElement('div');
  d.className = bad ? 'gp-custom-note gp-bad' : 'gp-custom-note gp-dim';
  d.style.cssText = 'font-size:20px;line-height:1.3;padding:8px;opacity:.8';
  d.textContent = text;
  ctx.root.replaceChildren(d);
}

export async function mount(ctx, type) {
  const name = type.slice('custom:'.length);
  const spec = (await versions())[type];
  if (!ctx.alive()) return;
  if (!spec || !spec.custom) { note(ctx, 'Custom widget “' + name + '” is not installed (config/glass_panes/widgets/' + name + '/).'); return; }
  const url = new URL('../widgets/' + name + '/widget.js?v=' + encodeURIComponent(spec.custom.version || ''), import.meta.url).href;
  try {
    if (!mods.has(url)) mods.set(url, import(url));
    const m = await mods.get(url);
    if (!ctx.alive()) return;
    const draw = typeof m.render === 'function' ? m.render : m.default;
    if (typeof draw !== 'function') throw new Error('widget.js has no render(ctx) export');
    await draw(ctx);
  } catch (e) {
    mods.delete(url);                    // try again on the next draw (after a fix and a reload)
    note(ctx, 'Custom widget “' + name + '” failed: ' + ((e && e.message) || e), true);
    throw e;
  }
}
