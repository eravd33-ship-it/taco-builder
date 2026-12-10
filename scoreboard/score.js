/* Scoreboard: state, sync between pages, sounds and hotkeys.
   Shared by index.html (the OBS overlay) and control.html (the control panel). */
(function () {
  'use strict';

  var KEY = 'scoreboard.v1';
  var CHANNEL = 'scoreboard.v1';
  var listeners = [];
  var mem = null; // fallback if localStorage is blocked

  function readStored() {
    var raw = null;
    try { raw = localStorage.getItem(KEY); } catch (e) { return mem; }
    if (!raw) return null;
    try {
      var s = JSON.parse(raw);
      if (s && isFinite(s.l) && isFinite(s.r)) {
        return { l: Math.max(0, s.l | 0), r: Math.max(0, s.r | 0), rev: String(s.rev || '0') };
      }
    } catch (e) { /* ignore */ }
    return null;
  }

  var state = readStored() || { l: 0, r: 0, rev: '0' };
  var bc = null;
  try { bc = 'BroadcastChannel' in window ? new BroadcastChannel(CHANNEL) : null; } catch (e) { bc = null; }

  function emit(prev, next, local) {
    listeners.forEach(function (fn) { try { fn(prev, next, local); } catch (e) { console.error(e); } });
  }

  function adopt(next) {
    if (!next || next.rev === state.rev) return;
    var prev = state;
    state = next;
    emit(prev, next, false);
  }

  function commit(l, r) {
    var prev = state;
    var next = { l: Math.max(0, l | 0), r: Math.max(0, r | 0), rev: Date.now() + '.' + Math.random().toString(36).slice(2, 7) };
    state = next;
    mem = next;
    try { localStorage.setItem(KEY, JSON.stringify(next)); } catch (e) { /* ignore */ }
    if (bc) { try { bc.postMessage(next); } catch (e) { /* ignore */ } }
    emit(prev, next, true);
  }

  // Sync from other pages: BroadcastChannel, storage event, and a slow poll as a safety net
  if (bc) bc.onmessage = function (ev) { adopt(ev.data); };
  window.addEventListener('storage', function (ev) { if (ev.key === KEY) adopt(readStored()); });
  setInterval(function () { adopt(readStored()); }, 400);

  // ---------- Sound (WebAudio, no files needed) ----------
  var ctx = null;
  var volume = 0.6;
  var muted = false;

  function audio() {
    if (!ctx) {
      var AC = window.AudioContext || window.webkitAudioContext;
      if (!AC) return null;
      ctx = new AC();
    }
    if (ctx.state === 'suspended') { try { ctx.resume(); } catch (e) { /* ignore */ } }
    return ctx;
  }

  function note(freq, start, dur, type, gain) {
    var c = audio();
    if (!c) return;
    var t0 = c.currentTime + start;
    var osc = c.createOscillator();
    var g = c.createGain();
    var lp = c.createBiquadFilter();
    lp.type = 'lowpass';
    lp.frequency.value = 5200;
    osc.type = type;
    osc.frequency.setValueAtTime(freq, t0);
    g.gain.setValueAtTime(0.0001, t0);
    g.gain.exponentialRampToValueAtTime(gain * volume, t0 + 0.012);
    g.gain.exponentialRampToValueAtTime(0.0001, t0 + dur);
    osc.connect(lp); lp.connect(g); g.connect(c.destination);
    osc.start(t0);
    osc.stop(t0 + dur + 0.05);
  }

  var sound = {
    // "point scored": a bright two-note coin-style ding
    ding: function () {
      if (muted) return;
      note(987.77, 0, 0.12, 'square', 0.22);   // B5
      note(1318.51, 0.09, 0.55, 'square', 0.22); // E6
      note(1318.51, 0.09, 0.7, 'triangle', 0.35);
      note(2637.02, 0.09, 0.35, 'sine', 0.12);   // sparkle
    },
    // point removed (correction): soft low blip
    tick: function () {
      if (muted) return;
      note(392, 0, 0.14, 'triangle', 0.3);
      note(293.66, 0.08, 0.2, 'triangle', 0.3);
    },
    setVolume: function (v) { volume = Math.min(1, Math.max(0, v)); },
    setMuted: function (m) { muted = !!m; },
    isMuted: function () { return muted; },
    unlock: audio
  };

  // Browsers (not OBS) only allow sound after a click: unlock on the first interaction
  ['pointerdown', 'keydown', 'touchstart'].forEach(function (name) {
    window.addEventListener(name, function () { audio(); }, { once: true, capture: true });
  });

  // ---------- Hotkeys ----------
  // Left arrow = +1 for the left player, right arrow = +1 for the right player. Shift = -1.
  function hotkeys() {
    window.addEventListener('keydown', function (ev) {
      if (ev.ctrlKey || ev.altKey || ev.metaKey) return;
      var t = ev.target && ev.target.tagName;
      if (t === 'INPUT' || t === 'TEXTAREA') return;
      var side = null;
      if (ev.code === 'ArrowLeft' || ev.code === 'KeyA') side = 'l';
      else if (ev.code === 'ArrowRight' || ev.code === 'KeyL') side = 'r';
      else if (ev.code === 'KeyZ') { side = 'l'; ev.shiftKey = true; }
      else if (ev.code === 'KeyM') { side = 'r'; ev.shiftKey = true; }
      if (!side) return;
      ev.preventDefault();
      api.add(side, ev.shiftKey ? -1 : 1);
    });
  }

  var api = {
    get: function () { return { l: state.l, r: state.r }; },
    add: function (side, delta) {
      commit(side === 'l' ? state.l + delta : state.l, side === 'r' ? state.r + delta : state.r);
    },
    set: function (l, r) { commit(l, r); },
    reset: function () { commit(0, 0); },
    on: function (fn) { listeners.push(fn); },
    sound: sound,
    hotkeys: hotkeys,
    params: new URLSearchParams(location.search)
  };

  var qp = api.params;
  if (qp.has('vol')) sound.setVolume(parseFloat(qp.get('vol')) || 0);
  if (qp.get('mute') === '1') sound.setMuted(true);

  window.Score = api;
})();
