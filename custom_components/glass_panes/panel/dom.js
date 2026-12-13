// The builder's two small screen-building helpers, shared by the panel and its modules (settings-ui, rules-ui, warnings-ui,
// icon-picker). They used to live inside glass-panes-panel.js and were handed to every module by hand.

export function h(tag, props, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) {
    if (k === 'class') e.className = v;
    else if (k === 'text') e.textContent = v;
    else if (k.startsWith('on')) e.addEventListener(k.slice(2).toLowerCase(), v);
    else if (v === true) e.setAttribute(k, '');
    else if (v !== false && v != null) e.setAttribute(k, v);
  }
  for (const c of kids.flat()) if (c != null && c !== false) e.append(c.nodeType ? c : document.createTextNode(c));
  return e;
}

// simple line icons, drawn here so the panel needs nothing else
const ICONS = {
  alert: 'M12 9v4M12 17h.01M10.3 3.9L1.8 18a2 2 0 001.7 3h17a2 2 0 001.7-3L13.7 3.9a2 2 0 00-3.4 0z',
  plus: 'M12 5v14M5 12h14', front: 'M12 19V5M6 11l6-6 6 6', back: 'M12 5v14M6 13l6 6 6-6', x: 'M6 6l12 12M18 6L6 18', check: 'M5 13l4 4L19 7',
  undo: 'M9 14L4 9l5-5M4 9h10a6 6 0 010 12h-3', redo: 'M15 14l5-5-5-5M20 9H10a6 6 0 000 12h3',
  edit: 'M4 20h4L19 9l-4-4L4 16v4zM13 7l4 4', trash: 'M5 7h14M9 7V4h6v3M7 7l1 13h8l1-13', copy: 'M9 9h10v10H9zM5 15V5h10', download: 'M12 4v11M7 10l5 5 5-5M5 20h14',
  left: 'M4 4v16M8 8h12M8 14h7', center: 'M12 4v16M6 8h12M8 14h8', right: 'M20 4v16M4 8h12M9 14h7',
  top: 'M4 4h16M8 8v12M14 8v7', middle: 'M4 12h16M8 6v12M14 8v8', bottom: 'M4 20h16M8 4v12M14 9v7',
  'distribute-h': 'M4 4v16M20 4v16M10 8h4v8h-4z', 'distribute-v': 'M4 4h16M4 20h16M8 10v4h8v-4z',
  'same-width': 'M3 5v14M21 5v14M7 9h10M7 15h10', 'same-height': 'M5 3h14M5 21h14M9 7v10M15 7v10',
  align: 'M4 6h16M4 12h10M4 18h16', contrast: 'M12 3a9 9 0 100 18 9 9 0 000-18zM12 3v18', gear: 'M12 15a3 3 0 100-6 3 3 0 000 6zM19.4 15a1.7 1.7 0 00.3 1.8l.1.1a2 2 0 11-2.8 2.8l-.1-.1a1.7 1.7 0 00-1.8-.3 1.7 1.7 0 00-1 1.5V21a2 2 0 01-4 0v-.1a1.7 1.7 0 00-1.1-1.5 1.7 1.7 0 00-1.8.3l-.1.1a2 2 0 11-2.8-2.8l.1-.1a1.7 1.7 0 00.3-1.8 1.7 1.7 0 00-1.5-1H3a2 2 0 010-4h.1a1.7 1.7 0 001.5-1.1 1.7 1.7 0 00-.3-1.8l-.1-.1a2 2 0 112.8-2.8l.1.1a1.7 1.7 0 001.8.3H9a1.7 1.7 0 001-1.5V3a2 2 0 014 0v.1a1.7 1.7 0 001 1.5 1.7 1.7 0 001.8-.3l.1-.1a2 2 0 112.8 2.8l-.1.1a1.7 1.7 0 00-.3 1.8V9a1.7 1.7 0 001.5 1H21a2 2 0 010 4h-.1a1.7 1.7 0 00-1.5 1z', eye: 'M2 12s4-7 10-7 10 7 10 7-4 7-10 7S2 12 2 12zM12 9a3 3 0 100 6 3 3 0 000-6z',
};
export function icon(name) {
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', '0 0 24 24'); svg.setAttribute('class', 'i');
  const p = document.createElementNS(ns, 'path');
  p.setAttribute('d', ICONS[name] || ''); svg.append(p);
  return svg;
}
