'use strict';
// What the apps of BitChat share: look, texts, sound, movement, turns, fair dice and scoreboards.
// MiniAppLibrary puts it into each app, so what is shared in a chat is still one file.
// How to use it: docs/MINI_APPS_KIT.md.

const $ = (selector, root = document) => root.querySelector(selector);
const clamp = (x, low, high) => Math.min(high, Math.max(low, x));
const range = (n, map = (i) => i) => Array.from({ length: n }, (_, i) => map(i));
const isInt = (x, low, high) => Number.isInteger(x) && x >= low && x <= high;
const wait = (ms) => new Promise((done) => setTimeout(done, ms));
const isCalm = matchMedia('(prefers-reduced-motion: reduce)').matches;
/** Shows or takes away a part of the page. Its place stays, so nothing around it moves. */
const setShown = (node, isShown) => { node.classList.toggle('away', !isShown); return node; };
const css = (name) => getComputedStyle(document.documentElement).getPropertyValue(name).trim();
const HUES = ['clay', 'slate', 'sage', 'ochre', 'plum', 'teal', 'rose', 'cocoa'];
const INKS = { clay: '#c8734f', ochre: '#d9b44a', sage: '#6f8f63', slate: '#4f7390', plum: '#7d5f92', rose: '#d98a9a', teal: '#4f918b', cocoa: '#8a6a52' };

/** el('button.pill', { onclick }, 'Play', child) */
function el(tag, props, ...children) {
  const [name, ...classes] = tag.split('.');
  const isDrawing = ['svg', 'path', 'circle', 'rect', 'line', 'g', 'ellipse', 'polygon', 'polyline', 'text'].includes(name);
  const node = isDrawing ? document.createElementNS('http:' + '//www.w3.org/2000/svg', name) : document.createElement(name);
  if (classes.length) node.setAttribute('class', classes.join(' '));
  for (const [key, value] of Object.entries(props || {})) {
    if (value === undefined || value === null || value === false) continue;
    if (key === 'style' && typeof value === 'object') for (const [k, v] of Object.entries(value)) node.style.setProperty(k, v);
    else if (key.startsWith('on')) node[key] = value;
    else if (key === 'html') node.innerHTML = value;
    else if (key in node && !isDrawing && !key.includes('-')) node[key] = value;
    else node.setAttribute(key, value === true ? '' : value);
  }
  node.append(...children.flat().filter((c) => c !== null && c !== undefined && c !== false));
  return node;
}

const ICONS = {
  undo: '<path d="M4 9h10a6 6 0 0 1 0 12h-3"/><path d="M8 5 4 9l4 4"/>',
  close: '<path d="M6 6l12 12M18 6 6 18"/>', plus: '<path d="M12 5v14M5 12h14"/>', check: '<path d="M5 13l4 4L19 7"/>',
  trash: '<path d="M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13"/>', pen: '<path d="M4 20l1-5L16 4l4 4L9 19z"/>',
  play: '<path d="M7 5l12 7-12 7z"/>', stop: '<path d="M7 7h10v10H7z"/>', turn: '<path d="M20 11a8 8 0 1 0-2 6"/><path d="M20 5v6h-6"/>'
};
const icon = (name) => { const s = el('svg', { viewBox: '0 0 24 24', 'aria-hidden': 'true' }); s.innerHTML = ICONS[name]; return s; };

// Texts

const TEXTS = /*texts*/{ en: '' };
const ENGLISH = TEXTS.en.split('|');
function textLanguage() {
  const [language, ...rest] = (bitchat.language || 'en').split('-');
  if (language === 'zh') return ['Hant', 'TW', 'HK', 'MO'].some((x) => rest.includes(x)) ? 'zh-TW' : 'zh';
  return [`${language}-${rest[rest.length - 1]}`, language].find((x) => TEXTS[x]) || 'en';
}
function t(text, name) {
  const own = TEXTS[textLanguage()].split('|')[ENGLISH.indexOf(text)] || text;
  return name === undefined ? own : own.replace('{0}', () => name);
}
const ABOUT = ($('meta[name=description]') || { content: '' }).content;
const number = (n) => Number(n).toLocaleString(bitchat.language || 'en');
/** Such as 2 / 6, in this order and on one line in every language. */
const ratio = (part, all) => `\u2066${number(part)}\u00a0/\u00a0${number(all)}\u2069`;
// Somebody who is not in the chat is written as a plus and their name, see withGuests().
const nameOf = (id) => (id[0] === '+' ? id.slice(1) : id === 'bot' || /^bot\d/.test(id) ? '🤖' : (bitchat.player(id) || { name: t('Someone') }).name);
const shownName = (id) => (id === bitchat.me ? t('You') : nameOf(id));

// People

/** A colour for each person that is the same on every phone. */
function hueOf(id) {
  const taken = {};
  for (const other of bitchat.players.map((p) => p.id).concat(id).sort()) {
    if (Object.values(taken).includes(other)) continue;
    let slot = parseInt(other.slice(0, 6), 16) % 8 || 0;
    for (let i = 0; i < 8 && taken[slot] !== undefined; i++) slot = (slot + 1) % 8;
    if (taken[slot] === undefined || other === id) taken[slot] = other;
    if (other === id) return HUES[slot];
  }
  return HUES[0];
}
const colorOf = (id) => INKS[hueOf(id)];
function face(id, color) {
  const person = bitchat.player(id);
  const letter = [...(nameOf(id).replace(/^@/, '') || '?')][0].toUpperCase();
  return el('i.face' + (person && person.here && id !== bitchat.me ? '.here' : ''), { style: { '--of': color || colorOf(id), 'font-style': 'normal' }, 'aria-hidden': 'true' }, letter);
}

// Chance

function sha256(text) {
  const primes = [];
  for (let n = 2; primes.length < 64; n++) if (primes.every((p) => n % p)) primes.push(n);
  const fraction = (x) => ((x - Math.floor(x)) * 0x100000000) | 0;
  const k = primes.map((p) => fraction(Math.cbrt(p)));
  const h = primes.slice(0, 8).map((p) => fraction(Math.sqrt(p)));
  const input = new TextEncoder().encode(text);
  const bytes = new Uint8Array(((input.length + 8 >> 6) + 1) * 64);
  bytes.set(input);
  bytes[input.length] = 0x80;
  const view = new DataView(bytes.buffer);
  view.setUint32(bytes.length - 4, input.length * 8);
  const turn = (x, n) => (x >>> n) | (x << (32 - n));
  const w = new Int32Array(64);
  for (let offset = 0; offset < bytes.length; offset += 64) {
    for (let i = 0; i < 64; i++) {
      if (i < 16) { w[i] = view.getInt32(offset + i * 4); continue; }
      const a = w[i - 15], b = w[i - 2];
      w[i] = w[i - 16] + (turn(a, 7) ^ turn(a, 18) ^ (a >>> 3)) + w[i - 7] + (turn(b, 17) ^ turn(b, 19) ^ (b >>> 10));
    }
    const v = h.slice();
    for (let i = 0; i < 64; i++) {
      const one = (v[7] + (turn(v[4], 6) ^ turn(v[4], 11) ^ turn(v[4], 25)) + ((v[4] & v[5]) ^ (~v[4] & v[6])) + k[i] + w[i]) | 0;
      const two = ((turn(v[0], 2) ^ turn(v[0], 13) ^ turn(v[0], 22)) + ((v[0] & v[1]) ^ (v[0] & v[2]) ^ (v[1] & v[2]))) | 0;
      v.pop();
      v.unshift((one + two) | 0);
      v[4] = (v[4] + one) | 0;
    }
    v.forEach((x, i) => { h[i] = (h[i] + x) | 0; });
  }
  return h.map((x) => (x >>> 0).toString(16).padStart(8, '0')).join('');
}

/** The same numbers from the same seed on every phone. */
function Random(seed) {
  let state = parseInt(sha256(String(seed)).slice(0, 8), 16);
  const next = () => {
    state = (state + 0x6d2b79f5) | 0;
    let x = Math.imul(state ^ (state >>> 15), 1 | state);
    x = (x + Math.imul(x ^ (x >>> 7), 61 | x)) ^ x;
    return ((x ^ (x >>> 14)) >>> 0) / 4294967296;
  };
  const random = { next, int: (n) => Math.floor(next() * n), between: (a, b) => a + next() * (b - a), pick: (list) => list[Math.floor(next() * list.length)] };
  random.shuffle = (list) => {
    const out = list.slice();
    for (let i = out.length - 1; i > 0; i--) { const j = random.int(i + 1); [out[i], out[j]] = [out[j], out[i]]; }
    return out;
  };
  return random;
}
const secret = () => [...crypto.getRandomValues(new Uint8Array(8))].map((b) => b.toString(16).padStart(2, '0')).join('');
const dayKey = (date = new Date()) => `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`;

// What stays on this phone

const Store = {
  all: {}, timer: 0,
  get: (key, otherwise) => (key in Store.all ? Store.all[key] : otherwise),
  set(key, value) {
    Store.all[key] = value;
    clearTimeout(Store.timer);
    Store.timer = setTimeout(Store.flush, 600);
  },
  flush() { clearTimeout(Store.timer); return bitchat.save(Store.all).catch(() => {}); }
};

// Sound, made here from nothing

const Sound = {
  context: null,
  get isOn() { return bitchat.sound; },
  wake() { return Sound.isOn ? Sound.open() : null; },
  /** The clock of the sound, also while nobody wants to hear it. */
  open() {
    try {
      Sound.context = Sound.context || new (window.AudioContext || window.webkitAudioContext)();
      if (Sound.context.state === 'suspended') Sound.context.resume();
    } catch (e) { return null; }
    return Sound.context;
  }
};
function tone(hz, { at = 0, long = 0.15, kind = 'sine', loud = 0.15, to } = {}) {
  const c = Sound.isOn && Sound.context;
  if (!c || c.state !== 'running') return;
  const start = c.currentTime + at, o = c.createOscillator(), g = c.createGain();
  o.type = kind;
  o.frequency.setValueAtTime(hz, start);
  if (to) o.frequency.exponentialRampToValueAtTime(to, start + long);
  g.gain.setValueAtTime(0.0001, start);
  g.gain.exponentialRampToValueAtTime(loud, start + 0.008);
  g.gain.exponentialRampToValueAtTime(0.0001, start + long);
  o.connect(g).connect(c.destination);
  o.start(start);
  o.stop(start + long + 0.02);
}
function hiss({ at = 0, long = 0.1, loud = 0.12, hz = 1800, kind = 'bandpass', q = 0.8 } = {}) {
  const c = Sound.isOn && Sound.context;
  if (!c || c.state !== 'running') return;
  const buffer = c.createBuffer(1, Math.ceil(c.sampleRate * long), c.sampleRate), data = buffer.getChannelData(0);
  for (let i = 0; i < data.length; i++) data[i] = (Math.random() * 2 - 1) * (1 - i / data.length) ** 2;
  const s = c.createBufferSource(), f = c.createBiquadFilter(), g = c.createGain();
  s.buffer = buffer;
  f.type = kind; f.frequency.value = hz; f.Q.value = q;
  g.gain.value = loud;
  s.connect(f).connect(g).connect(c.destination);
  s.start(c.currentTime + at);
}
const SOUNDS = {
  tap: () => tone(420, { long: 0.05, kind: 'triangle', loud: 0.08 }),
  place: () => { hiss({ long: 0.05, hz: 900, loud: 0.25 }); tone(190, { long: 0.09, kind: 'triangle', loud: 0.16, to: 130 }); },
  take: () => { hiss({ long: 0.09, hz: 2200, loud: 0.16 }); tone(330, { long: 0.12, kind: 'triangle', to: 180 }); },
  slide: () => hiss({ long: 0.16, hz: 700, loud: 0.14 }),
  pop: () => tone(300, { long: 0.08, to: 720, loud: 0.16 }),
  coin: () => { tone(880, { long: 0.08, kind: 'triangle', loud: 0.1 }); tone(1320, { at: 0.07, long: 0.22, kind: 'triangle', loud: 0.1 }); },
  no: () => tone(170, { long: 0.16, kind: 'triangle', to: 120 }),
  dice: () => range(5).forEach((i) => hiss({ at: i * 0.06 + Math.random() * 0.03, long: 0.04, hz: 1500 + Math.random() * 1200, loud: 0.3 })),
  boom: () => { hiss({ long: 0.5, hz: 260, loud: 0.6, kind: 'lowpass' }); tone(110, { long: 0.45, to: 38, loud: 0.4 }); },
  splash: () => hiss({ long: 0.35, hz: 1100, loud: 0.25 }),
  whoosh: () => hiss({ long: 0.3, hz: 500, loud: 0.2 }),
  win: () => [523, 659, 784, 1047].forEach((hz, i) => tone(hz, { at: i * 0.1, long: 0.32, kind: 'triangle', loud: 0.14 })),
  lose: () => [392, 330, 262].forEach((hz, i) => tone(hz, { at: i * 0.14, long: 0.3, kind: 'triangle', loud: 0.11 })),
  turn: () => { tone(660, { long: 0.1, loud: 0.08 }); tone(880, { at: 0.09, long: 0.16, loud: 0.08 }); }
};
const play = (name) => SOUNDS[name] && SOUNDS[name]();
const buzz = (kind = 'tap') => bitchat.haptic(kind);
addEventListener('pointerdown', () => Sound.wake(), true);

// Words and paper on top of the page

let toastTimer;
function toast(text, long = 2200) {
  const node = $('#toast') || document.body.appendChild(el('div#toast', { id: 'toast', role: 'status' }));
  node.textContent = text;
  requestAnimationFrame(() => node.classList.add('on'));
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => node.classList.remove('on'), long);
}

/** A sheet from below. `fill(close)` returns what is in it. */
const sheets = new Set();
bitchat.on('back', () => { const last = [...sheets].pop(); if (last) last(); });
function sheet(title, fill, onClose) {
  const veil = el('div.veil', { onclick: (e) => { if (e.target === veil) close(); } });
  const close = () => { veil.remove(); removeEventListener('keydown', onKey); sheets.delete(close); bitchat.holdBack(sheets.size > 0); if (onClose) onClose(); };
  const onKey = (e) => { if (e.key === 'Escape') close(); };
  addEventListener('keydown', onKey);
  veil.append(el('div.sheet', { role: 'dialog', 'aria-modal': 'true', 'aria-label': title }, title && el('h2', {}, title), ...[fill(close)].flat()));
  document.body.append(veil);
  sheets.add(close);
  bitchat.holdBack(true);
  return close;
}

/** Asks for a line or two of text. */
function ask(title, { max = 120, value = '', long = false, hint = '', done = t('Done'), onDone }) {
  sheet(title, (close) => {
    const field = el(long ? 'textarea.field' : 'input.field', { maxLength: max, value, placeholder: hint, rows: long ? 3 : undefined, 'aria-label': title, dir: 'auto', enterkeyhint: 'done' });
    const finish = () => { const text = field.value.trim(); if (!text) { field.focus(); return; } close(); onDone(text); };
    if (!long) field.onkeydown = (e) => { if (e.key === 'Enter') finish(); };
    setTimeout(() => field.focus(), 60);
    return [field, el('button.pill', { onclick: finish }, done)];
  });
}

/** Paper snippets for whoever has won. */
function confetti(colors = Object.values(INKS), count = 110) {
  if (isCalm) return;
  const canvas = $('#party') || document.body.appendChild(el('canvas', { id: 'party', 'aria-hidden': 'true' }));
  const w = canvas.width = innerWidth, h = canvas.height = innerHeight, c = canvas.getContext('2d');
  const bits = range(count, (i) => ({ x: w * (i % 2 ? 0.1 : 0.9), y: h * 0.6, vx: (i % 2 ? 1 : -1) * (2 + Math.random() * 7) * w / 400, vy: -(6 + Math.random() * 11) * h / 750,
    a: Math.random() * 6, s: 5 + Math.random() * 7, c: colors[i % colors.length] }));
  let left = 170;
  (function fall() {
    c.clearRect(0, 0, w, h);
    if (left-- <= 0) { canvas.remove(); return; }
    for (const b of bits) {
      b.x += b.vx; b.y += b.vy; b.vy += 0.28; b.vx *= 0.985; b.a += 0.14;
      c.save(); c.translate(b.x, b.y); c.rotate(b.a); c.globalAlpha = Math.min(1, left / 40); c.fillStyle = b.c;
      c.fillRect(-b.s / 2, -b.s / 2 * Math.cos(b.a * 1.7), b.s, b.s * Math.cos(b.a * 1.7)); c.restore();
    }
    requestAnimationFrame(fall);
  })();
}

/** A button that has to be tapped twice. Without `isReady` it is there, but cannot be tapped yet. */
function sureButton(label, sure, onclick, tag = 'button.pill.soft', isReady = true) {
  const texts = [el('span', {}, label), el('span.away', {}, sure)], button = el(tag + '.sure', { disabled: !isReady }, texts);
  let timer = 0;
  const turn = (isSure) => texts.forEach((node, i) => setShown(node, isSure === !!i));
  button.onclick = () => {
    if (timer) { clearTimeout(timer); timer = 0; onclick(); return; }
    turn(true);
    timer = setTimeout(() => { timer = 0; turn(false); }, 3000);
  };
  return button;
}

// Drawing

/** A canvas as wide as its parent, sharp on every screen. `draw(c, w, h, ms)` is called when needed, or always if `isLive`. */
function Stage(canvas, { aspect = 1, isLive = false, draw }) {
  const c = canvas.getContext('2d');
  const stage = { canvas, c, w: 0, h: 0, isLive, redraw() { if (!waiting) { waiting = true; requestAnimationFrame(frame); } } };
  let waiting = false, last = 0;
  function frame(now) {
    waiting = false;
    if (!canvas.isConnected) return;
    const ms = Math.min(50, now - last || 16);
    last = now;
    const ratio = Math.min(3, devicePixelRatio || 1);
    c.setTransform(ratio, 0, 0, ratio, 0, 0);
    if (stage.w) draw(c, stage.w, stage.h, ms);
    if (stage.isLive) stage.redraw();
  }
  const fit = () => {
    const w = canvas.parentElement.clientWidth, h = aspect ? w / aspect : canvas.parentElement.clientHeight;
    if (!w || !h || (w === stage.w && h === stage.h)) return;
    const ratio = Math.min(3, devicePixelRatio || 1);
    stage.w = w; stage.h = h;
    canvas.width = Math.round(w * ratio); canvas.height = Math.round(h * ratio);
    canvas.style.width = w + 'px'; canvas.style.height = h + 'px';
    stage.redraw();
  };
  new ResizeObserver(fit).observe(canvas.parentElement);
  fit();
  /** Where a finger is, from 0 to 1. */
  stage.at = (e) => { const box = canvas.getBoundingClientRect(); return [(e.clientX - box.left) / box.width, (e.clientY - box.top) / box.height]; };
  return stage;
}

function onDrag(node, { down, move, up }) {
  node.addEventListener('pointerdown', (e) => {
    if (down && down(e) === false) return;
    node.setPointerCapture(e.pointerId);
    const moved = (ev) => { if (ev.pointerId === e.pointerId && move) (ev.getCoalescedEvents ? ev.getCoalescedEvents().concat(ev).slice(-6) : [ev]).forEach(move); };
    const ended = (ev) => {
      if (ev.pointerId !== e.pointerId) return;
      node.removeEventListener('pointermove', moved); node.removeEventListener('pointerup', ended); node.removeEventListener('pointercancel', ended);
      if (up) up(ev);
    };
    node.addEventListener('pointermove', moved); node.addEventListener('pointerup', ended); node.addEventListener('pointercancel', ended);
  });
}

/** Leaves out points of a line that make no difference. */
function simplify(points, far = 4) {
  if (points.length < 3) return points;
  const [a, b] = [points[0], points[points.length - 1]], dx = b[0] - a[0], dy = b[1] - a[1], long = Math.hypot(dx, dy);
  let at = 0, most = 0;
  points.forEach((p, i) => { const d = long ? Math.abs(dy * (p[0] - a[0]) - dx * (p[1] - a[1])) / long : Math.hypot(p[0] - a[0], p[1] - a[1]); if (d > most) { most = d; at = i; } });
  return most <= far ? [a, b] : simplify(points.slice(0, at + 1), far).slice(0, -1).concat(simplify(points.slice(at), far));
}
const PAINTS = ['#2b2825', '#c8553d', '#e08a3c', '#e3b93f', '#6f8f63', '#4f918b', '#4f7390', '#7d5f92', '#d98a9a', '#8a6a52', '#fffdf6'];
/** A line is { c: paint, w: width, p: [x, y, x, y, …] } on paper 1000 wide. */
const isLine = (l, high = 1000) => l && isInt(l.c, 0, PAINTS.length - 1) && isInt(l.w, 2, 90) && Array.isArray(l.p) && l.p.length >= 2 && l.p.length <= 800 && l.p.length % 2 === 0 && l.p.every((x, i) => isInt(x, -60, (i % 2 ? high : 1000) + 60));
function linePath(p) {
  if (p.length < 4) return `M${p[0]} ${p[1]}h.1`;
  let d = `M${p[0]} ${p[1]}`;
  for (let i = 2; i < p.length - 2; i += 2) d += `Q${p[i]} ${p[i + 1]} ${(p[i] + p[i + 2]) / 2} ${(p[i + 1] + p[i + 3]) / 2}`;
  return d + `L${p[p.length - 2]} ${p[p.length - 1]}`;
}
const lineNode = (l) => el('path', { d: linePath(l.p), stroke: PAINTS[l.c], 'stroke-width': l.w, fill: 'none', 'stroke-linecap': 'round', 'stroke-linejoin': 'round' });
/** What was drawn, at any size. */
const sketch = (lines, high = 1000, top = 0) => el('svg.sketch', { viewBox: `0 ${top} 1000 ${high}`, 'aria-hidden': 'true' }, lines.map(lineNode));
/** Splits lines over messages that are small enough to send. */
function parcels(lines, most = 3000) {
  const out = [[]];
  let size = 0;
  for (const l of lines) { const n = JSON.stringify(l).length + 1; if (size + n > most && out[out.length - 1].length) { out.push([]); size = 0; } out[out.length - 1].push(l); size += n; }
  return out;
}
/**
 * Paper to draw on with paint pots below. `onLine(line)` runs after each line and `canDraw()` says if a finger draws.
 * `show(lines)` replaces what is on it. `under` is drawn below everything.
 */
function Pad(node, { high = 1000, onLine, onUndo, canDraw = () => true, paints = PAINTS.map((_, i) => i), widths = [9, 26, 64], under, isBare = false } = {}) {
  const pad = { lines: [], paint: paints[0], width: widths[0] };
  const page = el('svg', { viewBox: `0 0 1000 ${high}`, class: 'sketch' }), paper = el('div.paper', { style: { 'aspect-ratio': `1000 / ${high}` } }, page);
  const tools = el('div.tools');
  node.replaceChildren(paper, ...(isBare ? [] : [tools]));
  const look = () => tools.replaceChildren(
    el('button.width', { 'aria-label': t('Width'), onclick: () => { pad.width = widths[(widths.indexOf(pad.width) + 1) % widths.length]; play('tap'); look(); } }, el('i', { style: { width: 6 + pad.width * 0.32 + 'px', background: PAINTS[pad.paint] } })),
    el('div.pots', {}, paints.map((i) => el('button' + (i === pad.paint ? '.on' : ''), { style: { '--of': PAINTS[i] }, 'aria-label': `${t('Color')} ${i + 1}`, onclick: () => { pad.paint = i; play('tap'); look(); } }))),
    onUndo && el('button.icon', { 'aria-label': t('Undo'), onclick: () => { play('slide'); onUndo(); } }, icon('undo')));
  look();
  let points = null, now = null;
  const spot = (e) => { const box = page.getBoundingClientRect(); return [Math.round(clamp((e.clientX - box.left) / box.width, -0.02, 1.02) * 1000), Math.round(clamp((e.clientY - box.top) / box.height, -0.02, 1.02) * high)]; };
  onDrag(paper, {
    down(e) { if (!canDraw()) return false; points = [spot(e)]; now = page.appendChild(lineNode({ c: pad.paint, w: pad.width, p: points[0] })); },
    move(e) { if (!points) return; const p = spot(e), last = points[points.length - 1]; if (Math.hypot(p[0] - last[0], p[1] - last[1]) < 5) return; points.push(p); now.setAttribute('d', linePath(points.flat())); if (pad.onMove) pad.onMove(points, pad); },
    up() { if (!points) return; const line = { c: pad.paint, w: pad.width, p: simplify(points).slice(0, 380).flat() }; now.setAttribute('d', linePath(line.p)); points = null; pad.lines = pad.lines.concat(line); if (onLine) onLine(line); }
  });
  pad.show = (lines) => { if (points) return; pad.lines = lines.slice(); page.replaceChildren(...(under ? under() : []), ...lines.map(lineNode)); };
  pad.look = look; pad.page = page; pad.paper = paper;
  return pad;
}

/** Runs `go('left' | 'right' | 'up' | 'down')` for a swipe or an arrow key, and `tap` for a tap. */
function onSwipe(node, go, tap) {
  let from = null;
  onDrag(node, {
    down(e) { from = [e.clientX, e.clientY]; },
    move(e) { if (!from) return; const dx = e.clientX - from[0], dy = e.clientY - from[1]; if (Math.max(Math.abs(dx), Math.abs(dy)) < 24) return; from = null; go(Math.abs(dx) > Math.abs(dy) ? dx > 0 ? 'right' : 'left' : dy > 0 ? 'down' : 'up'); },
    up() { if (from && tap) tap(); from = null; }
  });
  addEventListener('keydown', (e) => { const way = { ArrowLeft: 'left', ArrowRight: 'right', ArrowUp: 'up', ArrowDown: 'down' }[e.key]; if (way && !$('.veil')) { e.preventDefault(); go(way); } });
}
/** The row of numbers above a game: [[label, value], …] */
const stats = (list) => { const node = $('#stats'); node.className = 'stats'; node.replaceChildren(...list.map(([label, value]) => el('div.stat', {}, el('small', {}, label), el('b', {}, String(value))))); };
const clock = (seconds) => `${Math.floor(seconds / 60)}:${String(Math.floor(seconds % 60)).padStart(2, '0')}`;

// Boards

/** Cells to tap and pieces that glide over them. */
function Board(node, { cols, rows, tap, label = () => '', cellClass = () => '' }) {
  node.classList.add('board');
  node.style.aspectRatio = `${cols} / ${rows}`;
  const cells = range(cols * rows, (i) => el('button', { onclick: () => tap && tap(i % cols, Math.floor(i / cols), i), class: cellClass(i % cols, Math.floor(i / cols)) }));
  cells.forEach((cell, i) => { cell.className = cellClass(i % cols, Math.floor(i / cols)); });
  const grid = el('div.cells', { style: { 'grid-template': `repeat(${rows}, 1fr) / repeat(${cols}, 1fr)` } }, cells);
  const layer = el('div.pieces', { 'aria-hidden': 'true' });
  node.replaceChildren(grid, layer);
  const pieces = new Map();
  return {
    cells, layer,
    mark(name, test) { cells.forEach((cell, i) => cell.classList.toggle(name, !!test(i % cols, Math.floor(i / cols), i))); },
    /** `list` has { id, x, y, class, html, color }. What is new pops in, what is gone fades out. */
    show(list, isFirst) {
      const seen = new Set();
      for (const p of list) {
        seen.add(p.id);
        let piece = pieces.get(p.id);
        if (!piece) {
          piece = el('div.piece', { style: { width: 100 / cols + '%', height: 100 / rows + '%' } });
          pieces.set(p.id, piece);
          layer.append(piece);
          if (!isFirst) piece.classList.add('new');
        }
        const inside = p.html || '<div class="disc"></div>';
        if (piece.inside !== inside) { piece.inside = inside; piece.innerHTML = inside; }
        piece.className = 'piece' + (piece.classList.contains('new') ? ' new' : '') + (p.class ? ' ' + p.class : '');
        if (p.color) piece.style.setProperty('--of', p.color);
        piece.style.left = 100 * p.x / cols + '%';
        piece.style.top = 100 * p.y / rows + '%';
        piece.style.zIndex = p.z || 0;
      }
      for (const [id, piece] of pieces) {
        if (seen.has(id)) continue;
        pieces.delete(id);
        piece.classList.add('gone');
        setTimeout(() => piece.remove(), 260);
      }
      cells.forEach((cell, i) => cell.setAttribute('aria-label', label(i % cols, Math.floor(i / cols), i) || `${String.fromCharCode(65 + i % cols)}${rows - Math.floor(i / cols)}`));
    }
  };
}

const PIPS = [[], [4], [2, 6], [2, 4, 6], [0, 2, 6, 8], [0, 2, 4, 6, 8], [0, 2, 3, 5, 6, 8]];
/** A die with `n` pips. */
const die = (n, props = {}) => el('div.die', { 'aria-label': String(n), role: 'img', ...props }, PIPS[n].map((at) => el('i', { style: { left: `${17 + at % 3 * 23}%`, top: `${17 + Math.floor(at / 3) * 23}%` } })));

// Sharing

let isSending = false;
async function send(data) {
  if (isSending) return false;
  isSending = true;
  try { await bitchat.send(data); return true; } catch (e) { toast(t('Could not send that')); return false; } finally { isSending = false; }
}
/** Sends one after the other, for what comes quickly. */
let queue = Promise.resolve();
const sendSoon = (data) => { queue = queue.then(() => bitchat.send(data)).catch(() => toast(t('Could not send that'))); return queue; };
let hasSaidNearby = false;
/** For what is lost without live messages, which only go over the mesh. Says so once, or it would look as if nothing happened. */
function needsNearby() {
  const others = bitchat.players.filter((p) => p.here && p.id !== bitchat.me);
  if (hasSaidNearby || !others.length || !others.every((p) => p.near === false)) return;
  hasSaidNearby = true; toast(t('Live only works when you are close to each other'), 3500);
}
let liveAt = 0;
const live = (data, everyMs = 90) => { const now = Date.now(); if (now - liveAt < everyMs) return; liveAt = now; bitchat.sendLive(data); };

const onLanguage = () => {
  document.documentElement.lang = textLanguage();
  document.documentElement.dir = ['ar', 'fa', 'he', 'pa-PK', 'ur'].includes(textLanguage()) ? 'rtl' : 'ltr';
  document.querySelectorAll('[data-t]').forEach((node) => { node.textContent = t(node.dataset.t); });
};

// While a finger is on a button the page is not built anew, or the button would be gone before the tap counts. Right after
// a quick stroke the browser can also take a tap for the end of a scroll and leave out the click, which is then made here.
const press = { isOn: false, timer: 0, show: null, isNew: false, on: null, made: null, end() {
  clearTimeout(press.timer); press.isOn = false; press.on = null;
  const { show, isNew } = press; press.show = null; press.isNew = false;
  if (show) show(isNew);
} };
addEventListener('pointerdown', (e) => {
  const button = e.isPrimary && e.target.closest && e.target.closest('button'); if (!button) return;
  clearTimeout(press.timer); press.isOn = true; press.on = { button, x: e.clientX, y: e.clientY, at: Date.now(), isTouch: e.pointerType === 'touch' }; press.made = null; press.timer = setTimeout(press.end, 700);
}, true);
addEventListener('pointerup', (e) => {
  const { on } = press; if (!press.isOn || !on || !e.isPrimary) return;
  const isTap = on.isTouch && Date.now() - on.at < 600 && Math.hypot(e.clientX - on.x, e.clientY - on.y) < 12;
  clearTimeout(press.timer); press.timer = setTimeout(() => { if (isTap && on.button.isConnected && !on.button.disabled) { on.button.click(); press.made = { button: on.button, at: Date.now() }; } press.end(); }, 60);
}, true);
addEventListener('click', (e) => {
  if (e.isTrusted && press.made && Date.now() - press.made.at < 400 && press.made.button.contains(e.target)) { e.stopPropagation(); e.preventDefault(); press.made = null; return; }
  if (press.isOn) { press.on = null; clearTimeout(press.timer); press.timer = setTimeout(press.end, 0); }
}, true);
addEventListener('pointercancel', () => press.end(), true);

/**
 * An app whose state follows from its messages alone. `apply(state, data, from, message)` must skip what
 * breaks the rules; `render(state, isNew)` shows the rest. Both run again from the start if a message turns up late.
 */
function Shared({ init, apply, render, heard, ready }) {
  const shared = { state: null, isReady: false, show: (isNew = false) => { if (!shared.isReady) return; if (press.isOn) { press.show = shared.show; press.isNew = press.isNew || isNew; return; } render(shared.state, isNew); fit(); } };
  const take = (m) => { if (m.data && typeof m.data === 'object') { try { apply(shared.state, m.data, m.from, m); } catch (e) { console.error(e); } } };
  const replay = () => { shared.state = init(); bitchat.messages().forEach(take); };
  bitchat.on('message', (m) => {
    if (!shared.isReady) return;
    if (m.late) replay(); else take(m);
    if (heard) heard(shared.state, m);
    shared.show(!m.late);
  });
  bitchat.on('players', () => shared.show());
  bitchat.on('theme', () => shared.show());
  bitchat.start().then(() => {
    Store.all = bitchat.saved && typeof bitchat.saved === 'object' ? bitchat.saved : {};
    onLanguage();
    replay();
    shared.isReady = true;
    if (ready) ready(shared.state);
    frame();
    shared.show();
    $('main').classList.add('ready');
  });
  return shared;
}

/** The main button goes to the bottom of the screen. */
function frame() {
  const dock = $('#actions') && $('#actions').closest('main > *');
  if (dock && !$('main.tool')) { dock.classList.add('dock'); $('main').append(dock); }
}
let bestOf = null;
/** The buttons at the bottom. A game with `Scores` starts them with the best results of everyone. */
const actions = (...nodes) => { const list = nodes.flat().filter(Boolean); $('#actions').replaceChildren(...(bestOf && list.length ? [bestOf()] : []), ...list); };
/** For a puzzle of the day: the one of today, or once that is done or given up, another one. */
const otherPuzzle = (seed, begin) => (seed === dayKey() ? el('button.pill.soft', { onclick: () => begin(secret()) }, t('Another one')) : el('button.pill.soft', { onclick: () => begin(dayKey()) }, t('The one of today')));
/** Starts something again from nothing, once it is tapped twice. */
const startOver = (isReady, begin) => sureButton(t('Start over'), t('Tap again to confirm'), begin, 'button.pill.soft', isReady);
/** What a list shows while there is nothing in it. */
const nothing = (title, text = '', sign = '') => el('div.empty', {}, sign && el('span.sign', { 'aria-hidden': 'true' }, sign), title && el('b', {}, title), text);

/** One `--vh` is a hundredth of the page, and stays that while a keyboard covers half of it. */
let page = [0, 0], less = 0, tries = 0;
function measure() {
  const isTyping = document.activeElement && document.activeElement.matches('input, textarea');
  // What a keyboard covers least is the part that somebody writes about, so the rows above it make room.
  document.documentElement.classList.toggle('typing', !!isTyping && page[0] === innerWidth && innerHeight < page[1] - 100 && !document.activeElement.closest('.veil'));
  if (page[0] === innerWidth && (isTyping || innerHeight === page[1])) return;
  page = [innerWidth, innerHeight];
  document.documentElement.style.setProperty('--vh', innerHeight / 100 + 'px');
  document.documentElement.classList.toggle('short', innerHeight <= 700);
  less = tries = 0;
  document.documentElement.style.setProperty('--less', '0px');
  fit();
}
/** Larger text takes some of the room of the game, so that the page does not scroll by a few pixels. */
function fit() {
  const root = document.documentElement, set = (px) => { less = px; root.style.setProperty('--less', px + 'px'); };
  if (!$('main') || $('main.tool') || root.classList.contains('typing')) return;
  const over = root.scrollHeight - innerHeight;
  if (over <= 0 || over > 60 || tries > 5) return;
  // A page that is long for another reason stays as it is. A canvas takes a moment to follow.
  if (++tries > 5) { set(0); return; }
  set(less + over);
  requestAnimationFrame(() => requestAnimationFrame(fit));
}
measure();
addEventListener('resize', () => { measure(); const field = document.activeElement; if (field && field.closest('.sheet')) requestAnimationFrame(() => field.scrollIntoView({ block: 'nearest' })); });

/**
 * Best results of everyone in the chat. Put `post(value)` where a game ends. With `day: true` every day
 * starts anew, as everyone gets the same puzzle that day.
 */
function Scores({ low = false, day = false, format = number } = {}) {
  let best = {};
  const isBetter = (a, b) => b === undefined || (low ? a < b : a > b);
  const read = (m) => {
    const d = m.data;
    if (!d || d.k !== 'best' || typeof d.v !== 'number' || !Number.isFinite(d.v)) return false;
    if (day && d.day !== dayKey()) return false;
    if (!isBetter(d.v, best[m.from])) return false;
    best[m.from] = d.v;
    return true;
  };
  const ranks = () => Object.entries(best).sort((a, b) => (low ? a[1] - b[1] : b[1] - a[1])).slice(0, 20);
  const list = el('div.scores');
  const show = () => {
    list.replaceChildren(...ranks().map(([id, v], i) => el('div', {}, el('em', {}, String(i + 1)), face(id), el('span', {}, shownName(id)), el('b', {}, format(v)))));
    button.disabled = !ranks().length;
  };
  const title = day ? t('Best today') : t('Best');
  const button = el('button.pill.soft.best', { 'aria-label': title, onclick: () => sheet(title, () => list), html: '<svg viewBox="0 0 24 24"><path d="M8 4h8v6a4 4 0 0 1-8 0zM8 6H4c0 3 1 5 4 5M16 6h4c0 3-1 5-4 5M12 14v6M8 20h8"/></svg>' });
  bestOf = () => button;
  const scores = {
    get mine() { return best[bitchat.me]; },
    get top() { return Object.values(best).reduce((a, b) => (isBetter(b, a) ? b : a), undefined); },
    show,
    post(v) { if (!isBetter(v, best[bitchat.me])) return false; const isTop = isBetter(v, scores.top); sendSoon({ k: 'best', v, ...(day ? { day: dayKey() } : {}) }); if (isTop) { confetti(); play('win'); buzz('success'); } return true; }
  };
  bitchat.on('message', (m) => {
    const before = scores.top;
    if (read(m)) { show(); if (scores.isReady && m.from !== bitchat.me && isBetter(m.data.v, before)) toast(`${nameOf(m.from)} · ${format(m.data.v)}`); }
  });
  bitchat.on('players', show);
  scores.ready = () => { scores.isReady = true; show(); };
  show();
  return scores;
}

// Games in turns

/**
 * Seats, turns, rounds, scores, practice against the phone and dice nobody can load. See docs/MINI_APPS_KIT.md.
 * A game gives `setup`, `play`, `result` and `render`, and `moves` with `rate`, or `bot`, for practice.
 */
function Game(game) {
  const [min, max] = [game.seats].flat().length === 2 ? game.seats : [game.seats, game.seats];
  const isDuel = max === 2;
  const canPractise = !!(game.bot || game.moves);
  const rotate = (list) => list.slice(1).concat(list[0]);
  const short = (text) => sha256(text).slice(0, 12);
  let practice = null;
  let shown = { match: null, round: 0, count: 0 };
  let botTimer = 0;
  let busy = null;

  const fresh = () => ({ players: [], waiting: [], isOn: false, round: 0, count: 0, state: null, result: null, last: null, score: {}, pool: '', chain: {}, salt: {}, next: {} });
  function begin(match, players) {
    Object.assign(match, { players, waiting: [], isOn: true, count: 0, result: null, last: null, round: match.round + 1 });
    match.state = game.setup({ n: players.length, players, random: Random(match.pool + match.round), round: match.round });
  }
  const turnOf = (match) => (match.isOn && !match.result && !game.isFree ? match.state.turn : -1);

  // Dice nobody can load. The secrets of a person are a chain in which each is the hash of the next, so their
  // first message fixes all of them. A roll mixes theirs with one that somebody else has shown since then.
  const CHAIN = 2000;
  let links = null;
  const link = (i) => {
    if (!links) { links = [short(Store.get('seed'))]; while (links.length <= CHAIN) links.push(short(links[links.length - 1])); }
    return links[CHAIN - i];
  };
  /** Checks the secret that comes with a message. Whoever breaks their chain once is out for good. */
  function unveil(match, data, from, seat) {
    const before = match.chain[from];
    if (before === false || typeof data.s !== 'string') return false;
    if (before !== undefined) {
      if (short(data.s) !== before) { match.chain[from] = false; return false; }
      // The first one counts, or somebody could skip those that they do not like.
      if (match.next[from] === undefined) match.next[from] = data.s;
    }
    match.chain[from] = data.s;
    if (seat >= 0 || data.k === 'sit') Object.keys(match.chain).forEach((id) => { if (id !== from && !match.salt[id]) match.salt[id] = data.s; });
    return true;
  }
  /** Fixes our secrets, or shows one to somebody whose dice still wait for that. */
  let isGreeting = false;
  function greet(match) {
    if (!game.hasDice || match === practice || isGreeting || !match.players.includes(bitchat.me)) return;
    const mine = match.chain[bitchat.me];
    if (mine === false || mine !== undefined && !match.players.some((id) => id !== bitchat.me && match.chain[id] && !match.salt[id])) return;
    isGreeting = true;
    act({ k: 'hi' }).catch(() => {}).then(() => { isGreeting = false; });
  }
  const isWaitingForDice = (match, id) => !!game.hasDice && match !== practice && !match.salt[id];

  function apply(match, data, from) {
    const seat = match.players.indexOf(from);
    if (game.hasDice && match !== practice && !unveil(match, data, from, seat)) return;
    if (data.k === 'sit') {
      if (seat >= 0 || match.waiting.includes(from)) return;
      if (match.isOn) { if (!isDuel) match.waiting.push(from); return; }
      if (match.players.length >= max) return;
      match.players.push(from);
      match.pool = sha256(match.pool + from + data.x);
      if (isDuel && match.players.length === 2) begin(match, match.players);
    } else if (data.k === 'go') {
      if (seat >= 0 && !match.isOn && match.players.length >= min) { match.pool = sha256(match.pool + data.x); begin(match, match.players); }
    } else if (data.r !== match.round) {
      return;
    } else if (data.k === 'm') {
      if (seat < 0 || !match.isOn || match.result) return;
      if (!game.isFree && (data.n !== match.count || match.state.turn !== seat)) return;
      const isFair = game.hasDice && match !== practice, drawn = isFair ? match.next[from] : data.s;
      if (isFair && !match.salt[from]) return;
      const random = Random(`${match.pool}|${isFair ? match.salt[from] : ''}|${drawn}|${match.count}`);
      if (game.play(match.state, data.d, seat, { random, players: match.players, secret: drawn }) === false) return;
      match.pool = sha256(match.pool + from + (drawn || JSON.stringify(data.d)));
      delete match.next[from];
      match.count++;
      match.last = { data: data.d, seat, from };
      finish(match, game.result(match.state));
    } else if (data.k === 'quit') {
      if (isDuel && seat >= 0 && match.isOn && !match.result) finish(match, { winner: 1 - seat, why: ['{0} gave up', from] });
    } else if (data.k === 'again') {
      if (seat >= 0 && match.result) begin(match, rotate(match.players).concat(match.waiting).slice(0, max));
    } else if (data.k === 'lobby') {
      if (seat >= 0 && !isDuel && match.isOn) Object.assign(match, { isOn: false, result: null, state: null, players: match.players.concat(match.waiting).slice(0, max), waiting: [] });
    } else if (data.k === 'leave') {
      if (seat >= 0 && !match.isOn) match.players.splice(seat, 1);
    }
  }
  function finish(match, result) {
    if (!result) return;
    match.result = { ...result, winners: result.winner === undefined || result.winner === null || result.winner === -1 ? [] : [result.winner].flat() };
    match.result.winners.forEach((seat) => { const id = match.players[seat]; match.score[id] = (match.score[id] || 0) + 1; });
  }

  const shared = Shared({
    init() {
      const match = fresh();
      match.pool = String(bitchat.host);
      match.players = [bitchat.host];
      const other = bitchat.kind === 'direct' && bitchat.players.find((p) => p.id !== bitchat.host);
      if (other && min <= 2) begin(match, [bitchat.host, other.id]);
      return match;
    },
    apply,
    heard(match, m) {
      if (m.from !== bitchat.me && practice && turnOf(match) === match.players.indexOf(bitchat.me)) { toast(t('Your turn')); play('turn'); }
    },
    ready() { if (game.ready) game.ready(); },
    render: show
  });

  async function act(data) {
    if (practice) { apply(practice, data.k === 'm' ? { ...data, s: secret(), r: practice.round, n: practice.count } : { ...data, r: practice.round }, bitchat.me); show(); return; }
    const match = shared.state;
    const message = { ...data, r: match.round };
    if (data.k === 'm' && !game.isFree) message.n = match.count;
    if (data.k === 'sit' || data.k === 'go') message.x = secret();
    if (game.hasDice) {
      if (!Store.get('seed')) { Store.set('seed', secret() + secret()); await Store.flush(); }
      message.s = link(bitchat.messages().filter((m) => m.from === bitchat.me && m.data && m.data.s).length);
      if (!message.s) return;
    }
    await send(message);
    show();
  }
  const move = (d) => act({ k: 'm', d });

  function practise() {
    practice = fresh();
    practice.pool = secret();
    begin(practice, [bitchat.me, ...range(isDuel ? 1 : game.bots || 2, (i) => 'bot' + i)]);
    show();
  }

  /** Looks ahead for as long as nobody notices. */
  function search(state, seat) {
    const copy = game.copy || ((x) => JSON.parse(JSON.stringify(x)));
    const end = Date.now() + (game.think || 260);
    const random = Random(secret());
    const value = (s, depth, alpha, beta) => {
      const over = game.result(s);
      if (over) return over.winner === seat ? 1e6 + depth : over.winner === -1 || over.winner === null || over.winner === undefined ? 0 : -1e6 - depth;
      if (!depth || Date.now() > end) return game.rate(s, seat);
      const isMine = s.turn === seat;
      let best = isMine ? -Infinity : Infinity;
      for (const d of game.moves(s, s.turn)) {
        const next = copy(s);
        if (game.play(next, d, s.turn, { random }) === false) continue;
        const v = value(next, depth - 1, alpha, beta);
        if (isMine) { best = Math.max(best, v); alpha = Math.max(alpha, v); } else { best = Math.min(best, v); beta = Math.min(beta, v); }
        if (beta <= alpha) break;
      }
      return Number.isFinite(best) ? best : game.rate(s, seat);
    };
    let options = random.shuffle(game.moves(state, seat)).map((d) => ({ d, v: 0 }));
    for (let depth = 0; depth <= (game.depth || 4) && Date.now() < end; depth++) {
      const round = [];
      for (const { d } of options) {
        const next = copy(state);
        if (game.play(next, d, seat, { random }) === false) continue;
        round.push({ d, v: value(next, depth, -Infinity, Infinity) });
        if (Date.now() > end && depth) break;
      }
      if (round.length === options.length || !depth) options = round.sort((a, b) => b.v - a.v);
    }
    return options.length ? options[0].d : null;
  }

  const suggest = (state, seat) => (game.bot ? game.bot(state, seat, Random(secret())) : search(state, seat));

  function letBotPlay(match) {
    clearTimeout(botTimer);
    if (match !== practice || match.result) return;
    const seats = game.isFree ? range(match.players.length).slice(1) : [match.state.turn].filter((seat) => seat > 0);
    if (!seats.length) return;
    botTimer = setTimeout(() => {
      if (match !== practice) return;
      const seat = seats[Math.floor(Math.random() * seats.length)];
      const d = suggest(match.state, seat);
      if (d !== null && d !== undefined) { const before = match.count; apply(match, { k: 'm', d, s: secret(), r: match.round, n: match.count }, match.players[seat]); if (match.count !== before) { shared.show(); return; } }
      if (game.isFree) letBotPlay(match);
    }, game.botWait || 620);
  }

  function show() {
    if (!shared.isReady) return;
    const match = practice || shared.state;
    const seat = match.players.indexOf(bitchat.me);
    const isNew = shown.match === match && shown.round === match.round && match.count === shown.count + 1;
    const isStart = shown.match !== match || shown.round !== match.round;
    if (busy && busy.timer && !isNew && !isStart && match.count === shown.count) return;
    const wasOver = shown.match === match && shown.round === match.round && shown.isOver;
    const wasMine = shown.isMine;
    const turn = turnOf(match);
    // A shot takes its time to fly. Until it has landed nobody is told how it went.
    if (busy && (isNew || isStart)) { clearTimeout(busy.timer); busy = null; }
    const isLanded = !!busy && !busy.timer;
    if (isLanded) busy = null;
    const isMine = !busy && match.isOn && !match.result && seat >= 0 && !isWaitingForDice(match, bitchat.me) && (game.isFree ? !game.canAct || game.canAct(match.state, seat) : turn === seat);
    shown = { match, round: match.round, count: match.count, isOver: !!match.result, isMine };
    const state = match.state || game.setup({ n: Math.max(2, min), players: [], random: Random('preview'), round: 1 });
    const view = { state, seat, isMine, isOver: !!match.result, isOn: match.isOn, isNew, isStart, last: match.last, players: match.players, result: match.result, move, random: Random(secret()), isLanded };
    const flight = isNew && !isCalm && game.takes ? game.takes(view) : 0;
    if (flight) busy = { timer: setTimeout(() => { busy.timer = 0; show(); }, flight) };
    if (busy) { view.isMine = false; view.isOver = false; view.flight = flight; }

    const people = $('#people') || $('main').insertBefore(el('div', { id: 'people' }), $('main').firstChild);
    const seats = match.players.slice().sort((a, b) => (b === bitchat.host) - (a === bitchat.host) || (a < b ? -1 : 1));
    // Three to a row, or two where one would be left alone or the points are long.
    const isWide = match.isOn && game.points && seats.some((id) => String(game.points(state, match.players.indexOf(id))).length > 3);
    people.className = match.players.length > 2 ? match.players.length % 3 === 1 || isWide ? 'many two' : 'many' : '';
    people.replaceChildren(...seats.map((id) => {
      const at = match.players.indexOf(id);
      const isOn = !busy && match.isOn && !match.result && (game.isFree ? !!game.canAct && game.canAct(state, at) : turn === at);
      const points = match.isOn && game.points ? game.points(state, at) : match.score[id] || 0;
      const isOut = match.isOn && game.isOut && game.isOut(state, at);
      return el('div.person' + (isOn ? '.on' : '') + (isOut ? '.out' : ''), { 'data-id': id }, face(id, game.colors && match.isOn ? game.colors[at] : undefined), el('span', {}, /^bot/.test(id) ? '' : shownName(id)), el('b', {}, String(points)));
    }), ...(isDuel && match.players.length < 2 ? [el('div.person', {}, el('span.muted', {}, t('Waiting for someone to play')))] : []));

    let status;
    if (!match.isOn) status = match.players.length < min ? t('Waiting for someone to play') : t('Ready to start');
    else if (match.result) {
      const { winners } = match.result;
      const end = match.result.text || (!winners.length ? t('A draw') : winners.includes(seat) ? t('You won') : t('{0} won', winners.map((w) => nameOf(match.players[w])).join(', ')));
      const why = match.result.why && [match.result.why].flat();
      status = why ? `${end} · ${t(why[0], why[1] && nameOf(why[1]))}` : end;
    } else if (seat >= 0 && isWaitingForDice(match, bitchat.me) && match.chain[bitchat.me] !== false) {
      status = t('Waiting for {0}', nameOf(match.players.find((id) => id !== bitchat.me)));
    } else status = (game.status && game.status(state, view)) || (isMine ? t('Your turn') : turn >= 0 ? t("{0}'s turn", nameOf(match.players[turn])) : '');
    $('#status').textContent = busy ? '' : status;
    const hint = $('#hint');
    if (hint) hint.textContent = busy || match.result ? '' : (game.hint && game.hint(state, view)) || (match.count < 2 && ABOUT ? t(ABOUT) : '');

    const buttons = [];
    let leave = null;
    /** Without `onclick` the button is there, but cannot be tapped yet. */
    const add = (text, onclick, tag = 'button.pill') => buttons.push(el(tag, { onclick, disabled: !onclick }, text));
    const canSit = seat < 0 && !match.waiting.includes(bitchat.me) && (match.isOn ? !isDuel && match.players.length < max : match.players.length < max);
    if (canSit) add(t('Play'), () => act({ k: 'sit' }));
    if (!match.isOn && seat >= 0 && match.players.length >= min) add(t('Start'), () => act({ k: 'go' }));
    if (match.result && seat >= 0) add(t('Play again'), () => (practice ? practise() : act({ k: 'again' })));
    if (game.buttons) game.buttons(state, view, add);
    if (practice) leave = el('button.pill.soft.leave', { onclick: () => { practice = null; clearTimeout(botTimer); show(); } }, t('Stop practice'));
    else {
      const isAlone = !match.players.some((id) => id !== bitchat.me && (bitchat.player(id) || {}).here);
      if (canPractise && !match.result && (seat < 0 || !match.isOn || isAlone && !match.count)) add(t('Practice'), practise, 'button.pill.soft');
      if (match.isOn && !match.result && seat >= 0 && match.count) {
        if (isDuel) leave = sureButton(t('Give up'), t('Tap again to give up'), () => act({ k: 'quit' }), 'button.pill.soft.leave');
        else leave = sureButton(t('New round'), t('Tap again to confirm'), () => act({ k: 'lobby' }), 'button.pill.soft.leave');
      }
    }
    // Giving up stays where it is, whatever comes and goes next to it. A game that needs the room for something else can move `view.leave`.
    $('#actions').classList.toggle('shared', !!game.buttons);
    $('#actions').classList.toggle('many', buttons.length > 1);
    view.leave = leave;
    actions(leave, busy ? [] : buttons);

    game.render(view);
    if (isNew && busy) play(typeof game.sound === 'function' ? game.sound(view) : game.sound || 'place');
    else if (isNew || isLanded) {
      if (match.result && (!wasOver || isLanded)) {
        const isWinner = match.result.winners.includes(seat);
        play(isWinner ? 'win' : 'lose');
        buzz(isWinner ? 'success' : 'error');
        if (isWinner) confetti();
      } else {
        if (!isLanded) play(typeof game.sound === 'function' ? game.sound(view) : game.sound || 'place');
        if (isMine && !wasMine) buzz('tap');
      }
    }
    if (!busy) letBotPlay(match);
    greet(match);
    fit();
  }
  return { show, move, act, practise, suggest, get match() { return practice || shared.state; }, get isPractice() { return !!practice; } };
}

// Useful things for groups: lists of things that everyone adds to

const newId = () => secret().slice(0, 12);
/** Whether [x] is something that a person has written, no longer than it may be. */
const isWritten = (x, max) => typeof x === 'string' && x.trim() !== '' && x.length <= max;
const field = (hint, { max = 80, ...more } = {}) => el('input.field', { maxLength: max, placeholder: hint, 'aria-label': hint, dir: 'auto', enterkeyhint: 'done', ...more });
/** A line above a part of a list or of a sheet. */
const caption = (text) => el('div.caption', {}, text);
/** The faces of a few people next to each other. */
const faces = (ids, most = 5) => el('div.faces', {}, ids.slice(0, most).map((id) => face(id)), ids.length > most && el('small', {}, `+${number(ids.length - most)}`));
/** Removes something once it is tapped twice. Does not change its size. */
function binButton(onclick) {
  let timer = 0;
  const button = el('button.icon', { 'aria-label': t('Remove'), onclick: () => {
    if (timer) { clearTimeout(timer); timer = 0; onclick(); return; }
    button.classList.add('sure-of-it'); toast(t('Tap again to confirm'));
    timer = setTimeout(() => { timer = 0; button.classList.remove('sure-of-it'); }, 3000);
  } }, icon('trash'));
  return button;
}
/** A few choices in one row, of which one is on. `options` are `[value, text, label]`. */
const tabs = (options, chosen, onpick) => el('div.tabs', { role: 'group' }, options.map(([value, text, name]) => el('button' + (value === chosen ? '.on' : ''), { 'aria-pressed': String(value === chosen), 'aria-label': name, onclick: () => { play('tap'); onpick(value); } }, text)));
/** A number between a minus and a plus. */
function stepper(value, low, high, onchange, format = number) {
  const node = el('div.stepper');
  const show = () => node.replaceChildren(
    el('button.icon', { disabled: value <= low, 'aria-label': '−', onclick: () => { value--; play('tap'); show(); onchange(value); } }, '−'), el('b', {}, format(value)),
    el('button.icon', { disabled: value >= high, 'aria-label': '+', onclick: () => { value++; play('tap'); show(); onchange(value); } }, '+'));
  show();
  return node;
}
/** People to choose from, as chips. With `guests`, somebody who is not in the chat can be added by name. */
function peopleChips(chosen, { one = false, guests = false, all = [], onchange = () => {} } = {}) {
  const node = el('div.chips'), known = [...new Set(bitchat.players.map((p) => p.id).concat(all, chosen))];
  const show = () => node.replaceChildren(...known.map((id) => el('button.chip' + (chosen.includes(id) ? '.on' : ''), { 'aria-pressed': String(chosen.includes(id)), onclick: () => {
    const next = one ? [id] : chosen.includes(id) ? chosen.filter((x) => x !== id) : chosen.concat(id);
    chosen.splice(0, chosen.length, ...next); play('tap'); show(); onchange();
  } }, face(id), shownName(id))), guests && el('button.chip', { onclick: () => ask(t('Add a name'), { max: 24, onDone: (name) => {
    const id = '+' + name; if (!known.includes(id)) known.push(id); if (one) chosen.length = 0; if (!chosen.includes(id)) chosen.push(id); show(); onchange();
  } }) }, '+ ' + t('Add a name')));
  show();
  return node;
}
/** Whether [x] can be the id of a person or the name of a guest. Never a name that every object already has. */
const isPerson = (x) => typeof x === 'string' && x.length > 1 && x.length < 40 && !(x in {});

// Days are text such as 2026-08-24, so they are the same day wherever somebody reads them
const isDay = (x) => typeof x === 'string' && /^\d{4}-\d\d-\d\d$/.test(x) && !isNaN(new Date(x + 'T12:00'));
const dayText = (day, options = { weekday: 'short', day: 'numeric', month: 'short' }) => new Date(day + 'T12:00').toLocaleDateString(bitchat.language || 'en', options);
const daysUntil = (day) => Math.round((new Date(day + 'T12:00') - new Date(dayKey() + 'T12:00')) / 86400000);
/** Such as "tomorrow", "in 5 days" or "3 days ago". */
const dayFromNow = (days) => new Intl.RelativeTimeFormat(bitchat.language || 'en', { numeric: 'auto' }).format(days, 'day');
/** A day the way a calendar on the wall shows it. */
const dayTile = (day) => el('div.day', { 'aria-label': dayText(day, { dateStyle: 'full' }) }, el('small', {}, dayText(day, { month: 'short' })), el('b', {}, dayText(day, { day: 'numeric' })), el('small', {}, dayText(day, { weekday: 'short' })));
/** A month to tap days in. Always six weeks high, so nothing moves from month to month. */
function calendar(chosen, { one = false, most = 12, onchange = () => {} } = {}) {
  const node = el('div.calendar'), first = new Date((chosen[0] || dayKey()) + 'T12:00'), language = bitchat.language || 'en';
  let year = first.getFullYear(), month = first.getMonth();
  const start = (() => { try { const l = new Intl.Locale(language); return ((l.getWeekInfo ? l.getWeekInfo() : l.weekInfo) || {}).firstDay % 7; } catch (e) { return 1; } })() || 0;
  const turn = (by) => { const d = new Date(year, month + by, 1, 12); year = d.getFullYear(); month = d.getMonth(); play('tap'); show(); };
  const show = () => {
    const at = new Date(year, month, 1, 12), before = (at.getDay() - start + 7) % 7;
    node.replaceChildren(
      el('button.icon', { 'aria-label': '‹', disabled: at <= new Date(), onclick: () => turn(-1) }, '‹'), el('b.month', {}, at.toLocaleDateString(language, { month: 'long', year: 'numeric' })), el('button.icon', { 'aria-label': '›', onclick: () => turn(1) }, '›'),
      ...range(7, (i) => el('small', {}, new Date(2023, 0, 1 + start + i, 12).toLocaleDateString(language, { weekday: 'narrow' }))),
      ...range(42, (i) => {
        const date = new Date(year, month, 1 - before + i, 12), day = dayKey(date), isOn = chosen.includes(day);
        return el('button' + (isOn ? '.on' : '') + (date.getMonth() === month ? '' : '.other') + (day === dayKey() ? '.today' : ''), { disabled: day < dayKey(), 'aria-pressed': String(isOn), 'aria-label': dayText(day, { dateStyle: 'full' }), onclick: () => {
          if (!isOn && !one && chosen.length >= most) { play('no'); return; }
          const next = one ? [day] : isOn ? chosen.filter((x) => x !== day) : chosen.concat(day).sort();
          chosen.splice(0, chosen.length, ...next); play('tap'); show(); onchange();
        } }, date.toLocaleDateString(language, { day: 'numeric' }).replace(/[^\p{Nd}]/gu, ''));
      }));
  };
  show();
  return node;
}

// Money is in hundredths, as whole numbers
const money = (n) => (n / 100).toLocaleString(bitchat.language || 'en', { minimumFractionDigits: n % 100 ? 2 : 0, maximumFractionDigits: 2 });
/**
 * Reads what somebody typed, in their own digits. One or two digits after the last comma or point are
 * hundredths, and three are thousands. Null if it is no amount.
 */
function cents(text) {
  const plain = text.replace(/[٠-٩]/g, (c) => c.charCodeAt(0) - 1632).replace(/[۰-۹]/g, (c) => c.charCodeAt(0) - 1776).replace(/[०-९]/g, (c) => c.charCodeAt(0) - 2406).replace(/[০-৯]/g, (c) => c.charCodeAt(0) - 2534)
    .replace(/[^\d.,٫٬\-−]/g, '').replace(/[.,٫٬]$/, '');
  const [, whole, small] = /^(.*?)(?:[.,٫](\d{1,2}))?$/.exec(plain);
  if (!/^(\d*|[1-9]\d{0,2}([.,٫٬]\d{2,3})*[.,٫٬]\d{3})$/.test(whole) || !(whole || small)) return null;
  const n = Number(whole.replace(/\D/g, '') || 0) * 100 + Number((small || '').padEnd(2, '0'));
  return isInt(n, 1, 1e10) ? n : null;
}
const moneyField = (hint, value) => field(hint, { max: 14, inputMode: 'decimal', value: value ? String(value / 100) : '', dir: 'ltr' });
