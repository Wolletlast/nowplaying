'use strict';
// Модель оформления NowPlaying (ПК). Один файл работает и в Node (server.js), и в браузерных окнах (ui/*.html).
// Схема элементов лежит в theme-schema.json и одинакова на ПК и в Android-приложении.
//
// Тема хранит только изменения относительно значений по умолчанию:
//   { v: 1, glass: { refract, specular, saturate, fps }, el: { <id элемента>: { <свойство>: значение } } }
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory(require('./theme-schema.json'));
  else root.NPTheme = factory(root.__NP_SCHEMA__);
}(typeof self !== 'undefined' ? self : this, (schema) => {
  const DEV = 'pc';
  const HEX = /^#[0-9a-f]{6}$/i;
  const byId = new Map(schema.elements.map((e) => [e.id, e]));
  const clamp = (v, a, b) => Math.min(b, Math.max(a, v));

  const known = (id, dev = DEV) => {
    const e = byId.get(id);
    return e && e.dev.includes(dev) ? e : null;
  };
  const rangeOf = (e, p) => (e.ranges && e.ranges[p]) || [schema.props[p].min, schema.props[p].max];
  const defaultsOf = (e, dev = DEV) => (dev === 'phone' ? { ...e.def, ...(e.defPhone || {}) } : { ...e.def });
  const labelOf = (e, p) => (e.labels && e.labels[p]) || schema.props[p].label;

  /** Проверяет одно значение. Возвращает очищенное значение или undefined, если оно не годится. */
  function cleanValue(e, p, v) {
    const spec = schema.props[p];
    if (!spec || !e.props.includes(p)) return undefined;
    if (spec.type === 'color') {
      if (typeof v !== 'string') return undefined;
      if (v === '' && spec.empty) return '';
      return HEX.test(v) ? v.toLowerCase() : undefined;
    }
    if (spec.type === 'bool') return typeof v === 'boolean' ? v : undefined;
    const n = Number(v);
    if (!Number.isFinite(n)) return undefined;
    const [lo, hi] = rangeOf(e, p);
    return clamp(Math.round(n), lo, hi);
  }

  function cleanGlass(g) {
    const out = {};
    if (!g || typeof g !== 'object') return out;
    for (const [k, spec] of Object.entries(schema.glassProps)) {
      const n = Number(g[k]);
      if (g[k] != null && Number.isFinite(n)) out[k] = clamp(Math.round(n), spec.min, spec.max);
    }
    return out;
  }

  /** Приводит любые входные данные к безопасной теме: лишнее отбрасывается, числа ограничиваются. */
  function sanitize(raw, dev = DEV) {
    const out = { v: 1, glass: cleanGlass(raw && raw.glass), el: {} };
    const src = raw && typeof raw.el === 'object' && raw.el ? raw.el : {};
    for (const id of Object.keys(src)) {
      const e = known(id, dev);
      if (!e || !src[id] || typeof src[id] !== 'object') continue;
      for (const p of e.props) {
        if (!(p in src[id])) continue;
        const v = cleanValue(e, p, src[id][p]);
        if (v !== undefined) (out.el[id] = out.el[id] || {})[p] = v;
      }
    }
    return out;
  }

  /** Накладывает изменения. Значение null снимает правку и возвращает умолчание. */
  function applyPatch(theme, patch, dev = DEV) {
    const out = { v: 1, glass: { ...theme.glass }, el: JSON.parse(JSON.stringify(theme.el)) };
    if (!patch || typeof patch !== 'object') return out;
    if (patch.resetAll === true) { out.glass = {}; out.el = {}; }
    if (Array.isArray(patch.reset)) patch.reset.forEach((id) => { delete out.el[id]; });
    if (patch.glass && typeof patch.glass === 'object') {
      for (const k of Object.keys(patch.glass)) {
        if (!schema.glassProps[k]) continue;
        if (patch.glass[k] === null) delete out.glass[k];
        else Object.assign(out.glass, cleanGlass({ [k]: patch.glass[k] }));
      }
    }
    if (patch.el && typeof patch.el === 'object') {
      for (const id of Object.keys(patch.el)) {
        const e = known(id, dev);
        if (!e || !patch.el[id] || typeof patch.el[id] !== 'object') continue;
        for (const p of Object.keys(patch.el[id])) {
          if (!e.props.includes(p)) continue;
          const raw = patch.el[id][p];
          if (raw === null) {
            if (out.el[id]) { delete out.el[id][p]; if (!Object.keys(out.el[id]).length) delete out.el[id]; }
            continue;
          }
          const v = cleanValue(e, p, raw);
          if (v !== undefined) (out.el[id] = out.el[id] || {})[p] = v;
        }
      }
    }
    return out;
  }

  /** Полные значения всех элементов (умолчания + правки). */
  function resolve(theme, dev = DEV) {
    const res = { glass: { ...schema.glassDefaults, ...(theme.glass || {}) }, el: {} };
    for (const e of schema.elements) {
      if (!e.dev.includes(dev)) continue;
      res.el[e.id] = { ...defaultsOf(e, dev), ...((theme.el || {})[e.id] || {}) };
    }
    return res;
  }

  const preset = (id, dev = DEV) => {
    const p = schema.presets.find((x) => x.id === id);
    return p ? sanitize({ glass: p.glass, el: p.el }, dev) : null;
  };

  /** Что отправляется на другое устройство: готовые значения общих элементов, чтобы вид совпал. */
  function exportShared(theme, dev = DEV) {
    const res = resolve(theme, dev);
    const out = { v: 1, glass: res.glass, el: {} };
    for (const id of schema.shared) if (res.el[id]) out.el[id] = res.el[id];
    return out;
  }

  /** Принимает тему с другого устройства: заменяются только общие элементы и параметры стекла. */
  function importShared(theme, incoming, dev = DEV) {
    const inc = sanitize(incoming, dev);
    const out = { v: 1, glass: { ...theme.glass, ...inc.glass }, el: JSON.parse(JSON.stringify(theme.el)) };
    for (const id of schema.shared) {
      if (inc.el[id]) out.el[id] = inc.el[id];
    }
    return out;
  }

  // ---------- CSS ----------
  // Зерно для «матовых» поверхностей: серый шум с прозрачностью (накладывается режимом soft-light).
  const GRAIN_SVG = "<svg xmlns='http://www.w3.org/2000/svg' width='120' height='120'><filter id='n'>"
    + "<feTurbulence type='fractalNoise' baseFrequency='.9' numOctaves='2' stitchTiles='stitch'/>"
    + "<feColorMatrix values='0 0 0 0 .5  0 0 0 0 .5  0 0 0 0 .5  0 0 0 .9 0'/></filter>"
    + "<rect width='100%' height='100%' filter='url(#n)'/></svg>";
  const GRAIN = `url("data:image/svg+xml,${encodeURIComponent(GRAIN_SVG)}")`;
  const rgbOf = (hex) => [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16));
  const rgba = (hex, a) => `rgba(${rgbOf(hex).join(',')},${a})`;

  /** Набор CSS-переменных для одного элемента (только те, что у него есть). */
  function elVars(e) {
    const v = {};
    if ('color' in e) {
      v['--c'] = rgbOf(e.color).join(',');
      v['--bg'] = rgba(e.color, 'opacity' in e ? e.opacity / 100 : 1);
    }
    if ('opacity' in e) v['--a'] = String(e.opacity / 100);
    if ('color2' in e) {
      v['--bg2'] = e.color2 ? e.color2 : 'transparent';
      v['--c2'] = e.color2 ? rgbOf(e.color2).join(',') : '0,0,0';
    }
    if ('fg' in e) v['--fg'] = rgba(e.fg, 'fgA' in e ? e.fgA / 100 : 1);
    if ('stroke' in e) {
      v['--line'] = rgba(e.stroke, 'strokeA' in e ? e.strokeA / 100 : 1);
      v['--lw'] = ('strokeW' in e ? e.strokeW : 0) + 'px';
    }
    if ('size' in e) v['--s'] = String(e.size / 100);
    if ('frost' in e) { v['--frost'] = String(e.frost / 100); v['--blur'] = (e.frost * 0.2).toFixed(1) + 'px'; }
    if ('radius' in e) v['--r'] = e.radius + 'px';
    if ('sat' in e) v['--sat'] = String(e.sat / 100);
    if ('bright' in e) v['--bri'] = String(e.bright / 100);
    return v;
  }

  /**
   * Применяет тему к документу: переменные на каждом элементе с data-el и на корне (--e-<id>-<имя>),
   * а также класс .glass у элементов, где включён Liquid Glass.
   */
  function apply(res, doc) {
    const rootEl = doc.documentElement;
    const g = res.glass;
    rootEl.style.setProperty('--grain', GRAIN);
    rootEl.style.setProperty('--g-spec', String(g.specular / 100));
    rootEl.style.setProperty('--g-sat', String(g.saturate / 100));
    for (const id of Object.keys(res.el)) {
      const vars = elVars(res.el[id]);
      for (const k of Object.keys(vars)) rootEl.style.setProperty(`--e-${id}-${k.slice(2)}`, vars[k]);
    }
    doc.querySelectorAll('[data-el]').forEach((n) => {
      const e = res.el[n.dataset.el];
      if (!e) return;
      const vars = elVars(e);
      for (const k of Object.keys(vars)) n.style.setProperty(k, vars[k]);
      n.classList.toggle('glass', e.glass === true);
    });
  }

  return {
    schema, DEV, byId, known, rangeOf, defaultsOf, labelOf, cleanValue, sanitize, applyPatch, resolve, preset,
    exportShared, importShared, elVars, apply, rgbOf, rgba,
  };
}));
