// A table: one row per bound entity; columns show name, state, an attribute or text.
// A column's style rules look at the cell's own value.
// Its own module, loaded only for a pane with a table (LAZY in widgets.js), so other panes don't download it.

import { pickStyleRule } from './conditions.js';
import { clear, el } from './util.js';
import { isMoment, tableCell } from './format.js';
import { iconNode, loadIcon } from './icons.js';

const asList = (v) => (Array.isArray(v) ? v : v ? [v] : []);
const COLORS_CSS = { fg: 'var(--gp-fg)', dim: 'var(--gp-dim)', faint: 'var(--gp-faint)', accent: 'var(--gp-accent)', warn: 'var(--gp-warn)', good: 'var(--gp-good)', bad: 'var(--gp-bad)' };

export function table(ctx) {
  const o = ctx.opts, ids = asList(ctx.slots.rows), cols = o.columns || [], S = ctx.style.size || 28;
  let moving = false;
  const render = async () => {
    const states = await Promise.all(ids.slice(0, o.max_rows || 8).map((id) => ctx.data.state(id)));
    // every cell once: its text, and the style rule (if any) that its value triggers
    moving = false;
    const cells = states.map((st, r) => cols.map((c) => {
      const { text, raw } = tableCell(c, st, ids[r], { time: ctx.time });
      moving = moving || isMoment(raw);
      return { text, rule: pickStyleRule(c.style_rules, { state: raw === undefined ? '' : String(raw) }) };
    }));
    const wanted = new Set(cells.flat().map((x) => x.rule && x.rule.style.icon).filter(Boolean));
    const loaded = new Map(await Promise.all([...wanted].map(async (n) => [n, await loadIcon(n)])));
    clear(ctx.root);
    const grid = el('div', 'gp-table');
    grid.style.cssText = 'display:grid;grid-template-columns:' + cols.map(() => 'auto').join(' ') + ';column-gap:' + Math.round(S * 0.9) + 'px;row-gap:' + Math.round(S * 0.3) + 'px;align-items:baseline';
    const put = (text, c, extra) => {
      const cell = el('div', 'gp-ellip', text);
      cell.style.textAlign = c.align || 'left';
      if (extra) extra(cell);
      grid.appendChild(cell);
      return cell;
    };
    if (o.show_header !== false && cols.some((c) => c.header)) {
      cols.forEach((c) => put(c.header || '', c, (cell) => { cell.classList.add('gp-dim'); cell.style.fontSize = Math.round(S * 0.7) + 'px'; cell.style.textTransform = 'uppercase'; cell.style.letterSpacing = '1px'; }));
    }
    cells.forEach((row) => row.forEach(({ text, rule }, i) => {
      const c = cols[i];
      put(text, c, (cell) => {
        const s = rule ? rule.style : {};
        if (s.color) cell.style.color = COLORS_CSS[s.color] || s.color;
        if (s.weight) cell.style.fontWeight = s.weight;
        if (s.size) cell.style.fontSize = s.size + 'px';
        if (s.opacity != null) cell.style.opacity = s.opacity;
        const d = s.icon ? loaded.get(s.icon) : null;
        if (d) { const ic = iconNode(d, Math.round((s.size || S) * 0.8)); ic.style.marginRight = Math.round(S * 0.15) + 'px'; cell.insertBefore(ic, cell.firstChild); }
      });
    }));
    ctx.root.appendChild(grid);
  };
  ctx.refresh(render, ids, 0);
  ctx.refresh(() => moving && render(), [], 60000);
}
