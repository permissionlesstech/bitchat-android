// The BitChat side of every mini app, added to the page before any of its own scripts run.
// Specified in docs/MINI_APPS_V1.md.
(function () {
  'use strict';
  // A page can only reach the people it was opened with. These would go around that.
  for (const name of ['RTCPeerConnection', 'webkitRTCPeerConnection', 'RTCDataChannel', 'WebTransport',
    'WebSocket', 'EventSource', 'WebSocketStream', 'Worker', 'SharedWorker', 'open']) {
    try {
      Object.defineProperty(window, name, { value: undefined, writable: false, configurable: false });
    } catch (e) { /* Not in this WebView. */ }
  }
  // `bitchat.haptic` keeps to a limit and to the settings of the phone.
  try { Object.defineProperty(Navigator.prototype, 'vibrate', { value: () => false, writable: false, configurable: false }); } catch (e) { /* Not in this WebView. */ }
  if (window !== window.top) return;

  const port = window.bitchatPort;
  try { delete window.bitchatPort; } catch (e) { /* Fine, it only does what the API does. */ }
  if (!port) return;

  const parse = JSON.parse, stringify = JSON.stringify, setProperty = CSSStyleDeclaration.prototype.setProperty;
  const listeners = new Map();
  const waiting = new Map();
  const log = [];
  let nextID = 1;
  let started = null;

  const compare = (a, b) => a.clock - b.clock || (a.from < b.from ? -1 : a.from > b.from ? 1 : a.seq - b.seq);

  function call(name, fields) {
    return new Promise((resolve, reject) => {
      const id = nextID++;
      waiting.set(id, { resolve, reject });
      port.postMessage(stringify(Object.assign({ id, call: name }, fields)));
    });
  }

  function fire(type, detail) {
    for (const listener of Array.from(listeners.get(type) || [])) {
      try { listener(detail); } catch (error) { console.error(error); }
    }
  }

  // What others send is only as good as their copy of the app. What is no JSON is left out.
  function read(raw) {
    try {
      return { from: raw.from, seq: raw.seq, clock: raw.clock, data: parse(raw.json) };
    } catch (e) { return null; }
  }

  function take(raw) {
    const message = read(raw);
    if (!message) return null;
    let index = log.length;
    while (index > 0 && compare(message, log[index - 1]) < 0) index--;
    message.late = index < log.length;
    log.splice(index, 0, message);
    return message;
  }

  function applyTheme(theme) {
    const root = document.documentElement;
    if (!root) return;
    for (const name of Object.keys(theme.colors)) setProperty.call(root.style, '--bitchat-' + name, theme.colors[name]);
    setProperty.call(root.style, 'color-scheme', theme.dark ? 'dark' : 'light');
  }

  port.onmessage = (event) => {
    const message = parse(event.data);
    if (message.reply !== undefined) {
      const call = waiting.get(message.reply);
      waiting.delete(message.reply);
      if (!call) return;
      if (message.error !== undefined) call.reject(new Error(message.error)); else call.resolve(message.value);
      return;
    }
    switch (message.event) {
      case 'messages':
        for (const raw of message.messages) {
          const taken = take(raw);
          if (taken) fire('message', taken);
        }
        break;
      case 'live': {
        const taken = read(message);
        if (taken) fire('live', { from: taken.from, data: taken.data });
        break;
      }
      case 'players':
        api.players = message.players;
        fire('players', api.players);
        break;
      case 'theme':
        api.theme = message.theme;
        applyTheme(api.theme);
        fire('theme', api.theme);
        break;
      case 'back':
        fire('back');
        break;
      case 'sound':
        api.sound = message.sound;
        fire('sound', api.sound);
        break;
    }
  };

  const api = {
    version: 1,
    me: null,
    host: null,
    kind: null,
    language: null,
    theme: null,
    sound: true,
    players: [],
    saved: null,
    start() {
      if (!started) {
        started = call('start').then((value) => {
          for (const name of ['me', 'host', 'kind', 'language', 'theme', 'sound', 'players']) api[name] = value[name];
          applyTheme(api.theme);
          try { api.saved = parse(value.saved); } catch (e) { /* Nothing saved yet. */ }
          for (const raw of value.messages) take(raw);
          for (const message of log.slice()) fire('message', message);
          return api;
        });
      }
      return started;
    },
    on(type, listener) {
      if (!listeners.has(type)) listeners.set(type, new Set());
      listeners.get(type).add(listener);
      return () => api.off(type, listener);
    },
    off(type, listener) {
      const set = listeners.get(type);
      if (set) set.delete(listener);
    },
    messages: () => log.slice(),
    player: (id) => api.players.find((player) => player.id === id) || null,
    send: (data) => call('send', { json: stringify(data) }),
    save: (data) => {
      const json = stringify(data);
      return call('save', { json }).then(() => { api.saved = parse(json); });
    },
    sendLive: (data) => { call('live', { json: stringify(data) }).catch(() => {}); },
    holdBack: (isHeld) => { port.postMessage(stringify({ id: 0, call: 'back', held: !!isHeld })); },
    haptic: (kind) => { port.postMessage(stringify({ id: 0, call: 'haptic', kind: String(kind || 'tap') })); }
  };
  Object.defineProperty(window, 'bitchat', { value: api, writable: false, configurable: false });
})();
