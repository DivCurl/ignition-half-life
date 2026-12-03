// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// The play page: fetches the engine, its modules and the game data packs from the gateway (with
// progress and a heartbeat), keeps the packs in this browser (IndexedDB), starts the game, adds
// the rest of the packs while it plays, keeps the player's saves and settings on the gateway and
// tells the gateway who is playing what.
//
// Query string: map=c0a0|t0a0 and skill=1..3 (a new game), or load=NAME and map=MAP (a save);
// res=native|half.
'use strict';

const BASE = '/system/halflife/';

// The tab keeps the page's own title ("Ignition Half-Life"): the engine sets its window title, which
// Emscripten writes to document.title
{
  const title = document.title;
  Object.defineProperty(document, 'title', { configurable: true, get: () => title, set: () => {} });
}
const q = new URLSearchParams(location.search);
// This browser's storage (a browser can block it: the page still runs, without its settings)
const ls = (k) => { try { return localStorage.getItem(k); } catch (e) { return null; } };
const lsSet = (k, v) => { try { localStorage.setItem(k, v); } catch (e) { /* this visit only */ } };
// The signed-in player's name (the start page's); "" anonymous
const playerName = (ls('hl.name') || '').replace(/[^A-Za-z0-9 _.-]/g, '').slice(0, 15).trim();
// This game's id (the start page's game=): the gateway binds the game's saves to it, the signed-in
// player's or, anonymous, the game's own until it ends. A page opened without one gets one (kept
// in the address, so a reload goes on in the same game)
const GAME = /^[a-f0-9]{32}$/.test(q.get('game') || '') ? q.get('game')
  : [...crypto.getRandomValues(new Uint8Array(16))].map(b => b.toString(16).padStart(2, '0')).join('');
if (q.get('game') !== GAME) {
  q.set('game', GAME);
  history.replaceState(null, '', location.pathname + '?' + q.toString());
}
const anonymous = !playerName;
const $ = (id) => document.getElementById(id);
const hl = window.hl = {
  t0: performance.now(), frames: 0, firstFrameMs: 0, map: '', dataBytes: 0,
  mounted: new Set(),   // packs in the engine's file system
  scanned: new Set(),   // ... that the engine has seen (mounted before its start or a rescan)
  waits: [],            // maps the game waited for: { map, ms, mb }
  sync: { restored: 0, up: 0, deleted: 0, errors: 0 }, lastSaved: 0, log: [],
};

// ------------------------------------------------------------------ page status and heartbeat

const net = { bytes: 0, last: 0, rate: 0, retries: 0, active: 0, error: '' };
// What the page does that can hold up a frame, counted for the stall diagnostics (client/web/hldiag.js)
const act = { mounts: 0, rescans: 0, storeWrites: 0, storeWriting: 0, syncs: 0, syncing: 0, waiting: 0, prints: 0, lastPrint: '' };
const diagOn = ls('hl.diag') === 'on';
let rateSample = { t: performance.now(), bytes: 0 };
const START_LIBS = {   // engine side modules: file -> names the engine opens them by
  'filesystem_stdio.wasm': ['/filesystem_stdio.so'],
  'libmenu.wasm': ['/libmenu.so', '/rodir/valve/cl_dlls/menu_emscripten_wasm32.so'],
  'libref_gles3compat.wasm': ['/libref_gles3compat.so'],
  // the game's own code (hlsdk-portable, Valve's Half Life 1 SDK License): separate modules
  'hl_emscripten_wasm32.wasm': ['/rodir/valve/dlls/hl_emscripten_wasm32.so'],
  'client_emscripten_wasm32.wasm': ['/rodir/valve/cl_dlls/client_emscripten_wasm32.so'],
};
const ENGINE_WASM = 'xash.wasm';
const load = { phase: 'starting', total: 0, done: 0, client: 0, title: 'Loading Half-Life', steps: [
  { text: 'Engine and game code', state: 'now' },
  { text: 'Game data: core pack', state: 'next' },
  { text: 'First map', state: 'next' },
  { text: 'Start the game', state: 'next' },
] };

// Half-Life's chapters, by map name (the names alone are cryptic)
// (c1a0c, after the disaster, is where Unforeseen Consequences' title shows)
const CHAPTERS = [[/^c0a0/, 'Black Mesa Inbound'], [/^c1a0c$/, 'Unforeseen Consequences'], [/^c1a0/, 'Anomalous Materials'],
  [/^c1a1/, 'Unforeseen Consequences'],
  [/^c1a2/, 'Office Complex'], [/^c1a3/, "We've Got Hostiles"], [/^c1a4/, 'Blast Pit'], [/^c2a1/, 'Power Up'],
  [/^c2a2/, 'On A Rail'], [/^c2a3/, 'Apprehension'], [/^c2a4[a-c]?$/, 'Residue Processing'], [/^c2a4[d-g]$/, 'Questionable Ethics'],
  [/^c2a5/, 'Surface Tension'], [/^c3a1/, 'Forget About Freeman!'], [/^c3a2/, 'Lambda Core'], [/^c4a1$/, 'Xen'],
  [/^c4a1[a-f]$/, 'Interloper'], [/^c4a2/, "Gonarch's Lair"], [/^c4a3/, 'Nihilanth'], [/^c5a1/, 'Endgame'], [/^t0a0/, 'Hazard Course']];
/** "c1a0 (Anomalous Materials)" */
function levelName(map) {
  if (matchId && map) return `${map} (Deathmatch)`;
  const c = CHAPTERS.find(([re]) => re.test(map));
  return c ? `${map} (${c[1]})` : map;
}

function mb(n) { return (n / 1e6).toFixed(n >= 1e8 ? 0 : 1); }
function esc(s) { return String(s).replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]); }

function beatClass() {
  if (net.active === 0) return 'idle';
  return performance.now() - net.last > 5000 ? 'stalled' : 'live';
}

/** Sets an element's HTML only when it changed (a rewrite drops its tooltips and hover). */
function setHtml(el, html) {
  if (el.__html !== html) { el.innerHTML = html; el.__html = html; }
}

function render() {
  const now = performance.now();
  if (now - rateSample.t >= 1000) {
    const r = (net.bytes - rateSample.bytes) * 1000 / (now - rateSample.t);
    net.rate = net.rate ? net.rate * 0.6 + r * 0.4 : r;
    rateSample = { t: now, bytes: net.bytes };
  }
  const beat = beatClass();
  const quiet = net.last ? ((now - net.last) / 1000).toFixed(1) : '-';
  const st = $('status');
  if (load.phase === 'ended') {
    setHtml(st, '<span>Game closed</span>');
    return;
  }
  if (load.phase === 'name') return;   // the Join card waits for the player's name
  if (load.phase !== 'playing') {
    const pct = load.total ? Math.min(100, Math.floor(load.done * 100 / load.total)) : 0;
    const left = net.rate > 0 ? Math.ceil((load.total - load.done) / net.rate) : 0;
    const stalled = beat === 'stalled';
    setHtml(st, (stalled ? `<span class="warn">Loading &middot; no data for ${quiet} s</span>` : `<span>Loading &middot; ${pct}%</span>`)
      + `<span class="beat ${beat}"></span>`);
    const steps = load.steps.map(s => `<div class="${s.state}">${s.state === 'done' ? '&#10003;' : s.state === 'now' ? '&#9656;' : s.state === 'fail' ? '!' : '&middot;'} ${esc(s.text)}</div>`).join('');
    const heart = load.phase === 'error'
      ? `<span class="warn">${esc(net.error)}</span>`
      : stalled
        ? `<span class="warn">No data from the gateway for ${quiet} s. Still trying${net.retries ? ` (retry ${net.retries})` : ''}.</span>`
        : `<span>${net.active ? `Receiving data &middot; last block ${quiet} s ago` : 'Starting the game'} &middot; ${((now - hl.t0) / 1000).toFixed(0)} s elapsed</span>`;
    setHtml($('overlay'), `<div class="load"><div class="load-title">${esc(load.title)}</div>
      <div class="pct-row"><span class="pct">${pct}%</span><span class="amount">${mb(load.done)} of ${mb(load.total)} MB
      ${net.rate > 1000 ? `&middot; ${mb(net.rate)} MB/s` : ''}${left > 0 && left < 3600 && !stalled ? ` &middot; about ${left} s left` : ''}</span></div>
      <div class="track"><div class="fill" style="width:${pct}%"></div></div><div class="steps">${steps}</div>
      <div class="heart"><span class="beat ${stalled || load.phase === 'error' ? 'stalled' : beat}"></span>${heart}</div></div>
      ${keepsFiles ? '<div class="note">Your saved games and settings come from the gateway before the game starts.</div>' : ''}`
      + (load.phase === 'error' ? '<div class="ended-row"><a class="bar-link" href="" onclick="location.reload();return false">[Reload]</a></div>' : ''));
    return;
  }
  // Playing: one status line in the bar; a card over the game only while it waits for data
  if (wait) {
    const total = wait.bytes, done = Math.min(total, waitDone());
    const pct = total ? Math.floor(done * 100 / total) : 100;
    const stalled = beat === 'stalled';
    setHtml($('overlay'), `<div class="load small"><div class="load-title">Loading level ${esc(levelName(wait.map))}</div>
      <div class="pct-row"><span class="pct">${pct}%</span><span class="amount">${mb(done)} of ${mb(total)} MB
      ${net.rate > 1000 ? `&middot; ${mb(net.rate)} MB/s` : ''}</span></div>
      <div class="track"><div class="fill" style="width:${pct}%"></div></div>
      <div class="heart"><span class="beat ${stalled || wait.error ? 'stalled' : beat}"></span>${wait.error
        ? `<span class="warn">${esc(wait.error)}</span>` : stalled
        ? `<span class="warn">No data from the gateway for ${quiet} s. Still trying${net.retries ? ` (retry ${net.retries})` : ''}.</span>`
        : `<span>The game goes on when this map's data is in &middot; ${((now - wait.t0) / 1000).toFixed(0)} s</span>`}</div></div>`);
  } else if ($('overlay').firstChild) {
    setHtml($('overlay'), '');
  }
  const fps = hl.fps ? `${Math.round(hl.fps)} fps` : '';
  const saved = hl.syncError ? `<span class="sep">|</span><span class="warn" title="${esc(hl.syncError)}">Saves not on the gateway</span>`
    : hl.lastSaved ? `<span class="sep">|</span><span class="ok">Saved ${new Date(hl.lastSaved).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}</span>` : '';
  setHtml(st, `<span class="minor">${esc(hl.renderer || 'OpenGL')} &middot; ${hl.width}x${hl.height}${fps ? ' &middot; ' + fps : ''}</span><span class="sep minor">|</span>`
    // in a match, Ping matters more than the data: the data goes first on a narrow window
    + `<span class="${beat === 'stalled' ? 'warn' : matchId ? 'minor' : ''}">Data ${mb(hl.dataBytes)} / ${mb(packTotal())} MB</span><span class="beat ${beat}${matchId && beat !== 'stalled' ? ' minor' : ''}"></span>${saved}`
    + (diagOn && Module.hldiag ? `<span class="sep">|</span><span title="Freezes of 250 ms or more; F8 marks a moment for the gateway's metrics log">Stalls ${Module.hldiag.stalls.count} &middot; F8: mark${Module.hldiag.marks.length ? ' (' + Module.hldiag.marks.length + ')' : ''}</span>` : '')
    + (hl.shared ? `<span class="sep">|</span><span class="warn" title="Another browser is playing as ${esc(playerName)} right now: your saves may overwrite each other">Also playing elsewhere</span>` : '')
    + (matchId && match.rtt && !match.reconnecting ? `<span class="sep minor">|</span><span title="The round trip to the gateway${LAG ? ' (with lag=' + esc(q.get('lag')) + ')' : ''}">Ping ${Math.round(match.rtt)} ms</span>` : '')
    + (match.reconnecting ? `<span class="sep">|</span><span class="warn">Reconnecting to the match...</span>` : ''));
  setHtml($('where'), (playerName ? ` &middot; ${esc(playerName)}` : '')
    + (hl.map ? ` &middot; Level: ${esc(levelName(hl.map))}${hl.skillName ? ' &middot; ' + esc(hl.skillName) : ''}` : ''));
  $('where').title = $('where').textContent.replace(/^ · /, '');
}
setInterval(render, 250);

// ------------------------------------------------------------------ downloads

/**
 * Fetches a URL with progress; retries with backoff and aborts a transfer that goes quiet. While
 * hold() is true the transfer stops reading (TCP slows the sender), so a map the game waits for
 * gets the bandwidth.
 */
async function fetchBytes(url, expected, onProgress, hold, info) {
  const t0 = performance.now();
  for (let attempt = 0; ; attempt++) {
    const ctl = new AbortController();
    let quietTimer;
    const arm = () => { clearTimeout(quietTimer); quietTimer = setTimeout(() => ctl.abort(), 20000); };
    net.active++;
    try {
      arm();
      const r = await fetch(url, { signal: ctl.signal });
      if (info) { info.firstByteMs = Math.round(performance.now() - t0); info.retries = attempt; }
      if (!r.ok) {
        const err = new Error(url + ': HTTP ' + r.status);
        err.status = r.status;
        err.fatal = r.status === 401 || r.status === 404;   // the password or the data changed: no retry helps
        throw err;
      }
      // a compressed response's Content-Length counts the compressed bytes: check plain ones only
      const len = r.headers.get('Content-Encoding') ? 0 : Number(r.headers.get('Content-Length')) || expected || 0;
      const reader = r.body.getReader();
      const parts = [];
      let got = 0;
      for (;;) {
        if (hold && hold()) {
          clearTimeout(quietTimer);
          while (hold()) await new Promise(res => setTimeout(res, 200));
          arm();
        }
        const { done, value } = await reader.read();
        if (done) break;
        arm();
        parts.push(value);
        got += value.length;
        net.bytes += value.length;
        net.last = performance.now();
        if (onProgress) onProgress(value.length);
      }
      if (len && got !== len) throw new Error(url + ': got ' + got + ' of ' + len + ' bytes');
      const out = new Uint8Array(got);
      let p = 0;
      for (const part of parts) { out.set(part, p); p += part.length; }
      net.retries = 0;
      return out;
    } catch (e) {
      if (e.fatal || attempt >= 30) throw e;
      net.retries = attempt + 1;
      if (onProgress) onProgress(0, true);   // the caller rewinds its count for this file
      await new Promise(res => setTimeout(res, Math.min(15000, 1000 * 2 ** Math.min(attempt, 4))));
    } finally {
      clearTimeout(quietTimer);
      net.active--;
    }
  }
}

// IndexedDB: the packs, keyed "FINGERPRINT/NAME"; packs of other data versions are removed
let dbPromise;
function db() {
  dbPromise = dbPromise || new Promise((res, rej) => {
    const r = indexedDB.open('ignition-halflife', 1);
    r.onupgradeneeded = () => r.result.createObjectStore('packs');
    r.onsuccess = () => res(r.result);
    r.onerror = () => rej(r.error);
  });
  return dbPromise;
}
async function idb(mode, fn) {
  const d = await db();
  return new Promise((res, rej) => {
    const tx = d.transaction('packs', mode);
    const req = fn(tx.objectStore('packs'));
    tx.oncomplete = () => res(req && req.result);
    tx.onerror = () => rej(tx.error);
    tx.onabort = () => rej(tx.error || new Error('IndexedDB transaction aborted'));
  });
}
async function cachedPack(key) { try { return await idb('readonly', s => s.get(key)); } catch (e) { return undefined; } }
async function storePack(key, bytes) {
  act.storeWriting++;
  try { await idb('readwrite', s => s.put(bytes, key)); act.storeWrites++; }
  catch (e) { report.storeErrors++; /* storage full: play anyway */ }
  finally { act.storeWriting--; }
}
async function prunePacks(fingerprint) {
  try {
    const keys = await idb('readonly', s => s.getAllKeys());
    const old = keys.filter(k => !String(k).startsWith(fingerprint + '/'));
    if (old.length) await idb('readwrite', s => { old.forEach(k => s.delete(k)); return null; });
  } catch (e) { /* ignore */ }
}

let index;            // the gateway's pack index (packs/FINGERPRINT/index.json)
let packBase;         // packs/FINGERPRINT/
// Models: HD (the start page's Player bar, kept in this browser): the gateway's optional hd pack, the
// High Definition models from valve_hd/. Mounted before the engine starts or not at all, never during
// a game: a model loaded before it came would stay original while its animation files, read later,
// came from the pack. HD unless this browser chose Original; a gateway without valve_hd has no hd
// pack: the original models, then
const wantHd = (q.get('models') || ls('hl.models') || 'hd') === 'hd';
let hdInfo = null;    // the hd pack's entry in the index, when this page plays with it
function packTotal() { return index ? index.packs.reduce((s, p) => s + p.size, 0) + (hdInfo ? hdInfo.size : 0) : 0; }
function packInfo(name) { return index.packs.find(p => p.name === name) || (hdInfo && name === hdInfo.name ? hdInfo : undefined); }

/** A pack's bytes: from this browser's store, else from the gateway (then kept). */
async function getPack(name, onProgress) {
  const key = index.fingerprint + '/' + name;
  const t0 = performance.now();
  const have = await cachedPack(key);
  if (have) {
    report.packs.push({ name, mb: +(have.byteLength / 1e6).toFixed(2), from: 'browser', ms: Math.round(performance.now() - t0) });
    if (onProgress) onProgress(have.byteLength);
    return new Uint8Array(have);
  }
  // held while the game waits for a map that doesn't need this pack
  const info = {};
  const bytes = await fetchBytes(packBase + name + '.pk3', packInfo(name).size, onProgress,
    () => !!wait && !wait.need.includes(name), info);
  const ms = performance.now() - t0;
  report.packs.push({ name, mb: +(bytes.length / 1e6).toFixed(2), from: 'gateway', firstByteMs: info.firstByteMs,
    ms: Math.round(ms), mbps: +(bytes.length * 8 / 1e6 / (ms / 1000)).toFixed(1), retries: info.retries || 0 });
  const w0 = performance.now();
  storePack(key, bytes).then(() => { report.storeWriteMs += Math.round(performance.now() - w0); });
  return bytes;
}

/**
 * Files the engine needs loose before it mounts archives: it recognizes the game folder by its
 * liblist.gam (gameinfo.txt) on disk. Extracted from the core pack (deflate, DecompressionStream).
 */
const LOOSE = ['liblist.gam', 'gameinfo.txt'];
async function extractLoose(bytes) {
  const dv = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  let eocd = bytes.length - 22;
  while (eocd >= 0 && dv.getUint32(eocd, true) !== 0x06054b50) eocd--;
  if (eocd < 0) return;
  const count = dv.getUint16(eocd + 10, true);
  let p = dv.getUint32(eocd + 16, true);
  const dec = new TextDecoder();
  for (let i = 0; i < count; i++) {
    const method = dv.getUint16(p + 10, true), csize = dv.getUint32(p + 20, true);
    const nameLen = dv.getUint16(p + 28, true), extraLen = dv.getUint16(p + 30, true);
    const commentLen = dv.getUint16(p + 32, true), local = dv.getUint32(p + 42, true);
    const name = dec.decode(bytes.subarray(p + 46, p + 46 + nameLen));
    p += 46 + nameLen + extraLen + commentLen;
    if (!LOOSE.includes(name.toLowerCase())) continue;
    const start = local + 30 + dv.getUint16(local + 26, true) + dv.getUint16(local + 28, true);
    let data = bytes.subarray(start, start + csize);
    if (method === 8) {
      const stream = new Blob([data]).stream().pipeThrough(new DecompressionStream('deflate-raw'));
      data = new Uint8Array(await new Response(stream).arrayBuffer());
    }
    put('/rodir/valve/' + name.toLowerCase(), data);
  }
}

function mountPack(name, bytes) {
  act.mounts++;
  // The HD models: in valve_hd/ under the engine's base dir, where fs_mount_hd looks (over valve/
  // and its packs); the page's saves sync covers only /rwdir/valve/, so it's never uploaded
  put(hdInfo && name === hdInfo.name ? '/rwdir/valve_hd/pak_hd.pk3' : '/rodir/valve/pak_' + name + '.pk3', bytes);
  hl.mounted.add(name);
  // each pack once, from the set mounted (the total, packTotal, has the HD pack when this page took it)
  hl.dataBytes = [...hl.mounted].reduce((s, n) => s + ((packInfo(n) || {}).size || 0), 0);
}

// One fetch per pack, whoever asks first (the start, the background queue or a waiting map)
const inflight = new Map();   // pack name -> promise (fetched and mounted)
const got = new Map();        // pack name -> bytes received so far
function ensurePack(name) {
  if (hl.mounted.has(name)) return Promise.resolve();
  if (!inflight.has(name)) {
    got.set(name, 0);
    inflight.set(name, getPack(name, (n, rewind) => got.set(name, rewind ? 0 : got.get(name) + n))
      .then(bytes => mountPack(name, bytes))
      .finally(() => { inflight.delete(name); got.delete(name); }));
  }
  return inflight.get(name);
}
/** Bytes of these packs held or received so far. */
function packsDone(names) {
  return names.reduce((s, n) => s + (hl.mounted.has(n) ? packInfo(n).size : got.get(n) || 0), 0);
}

/**
 * The packs a map needs before it starts, in download order (the gateway's index: from the files
 * the engine opened on each map; a saved game also needs those of the maps linked to it). A map the
 * index lists without them (not in the manifest) needs every pack but the voices and the music;
 * an unknown map, none (the engine reports it missing).
 */
/** obj[key] when obj has it as its own property (index keys are map names: "constructor" is a name). */
function prop(obj, key) { return obj && Object.prototype.hasOwnProperty.call(obj, key) ? obj[key] : undefined; }

function needsFor(map, save) {
  map = String(map || '').toLowerCase();
  if (!index || !prop(index.maps, map)) return null;
  const order = index.packs.map(p => p.name);
  const own = prop(index.needs, map);
  const want = own ? new Set([...index.start, ...own, ...(save && prop(index.saveNeeds, map) || [])])
    : new Set(order.filter(n => n !== 'voices' && n !== 'music'));
  return order.filter(n => want.has(n));
}

/** The map a saved game was made on, from its header (as the engine's SV_GetSaveComment reads it). */
function saveMap(path) {
  let d;
  try { d = FS.readFile(SYNC_ROOT + '/' + path); } catch (e) { return ''; }
  try {
    const dv = new DataView(d.buffer, d.byteOffset, d.byteLength);
    if (dv.getInt32(0, true) !== 0x5641534a) return '';   // "JSAV"
    const size = dv.getInt32(8, true), tokenCount = dv.getInt32(12, true), tokenSize = dv.getInt32(16, true);
    if (tokenCount < 0 || tokenCount > 0x4000 || tokenSize < 0 || size < 0 || 20 + size + tokenSize > d.length) return '';
    // the token table: tokenCount strings in tokenSize bytes (a damaged save can't run past it)
    const dec = new TextDecoder('latin1'), end = 20 + tokenSize;
    let p = 20;
    const tokens = [];
    for (let i = 0; i < tokenCount && p < end; i++) {
      const s = p;
      while (p < end && d[p]) p++;
      tokens.push(dec.decode(d.subarray(s, p)));
      p++;
    }
    let fieldSize = dv.getInt16(p, true);
    if (tokens[dv.getInt16(p + 2, true)] !== 'GameHeader') return '';
    const fields = d[p + 4];
    p += 4 + fieldSize;
    for (let i = 0; i < fields; i++) {
      fieldSize = dv.getInt16(p, true);
      const field = tokens[dv.getInt16(p + 2, true)];
      p += 4;
      if (field === 'mapName') {
        let e = p;
        while (e < p + fieldSize && d[e]) e++;
        const map = dec.decode(d.subarray(p, e)).toLowerCase();
        return /^[a-z0-9_]{1,32}$/.test(map) ? map : '';
      }
      p += fieldSize;
    }
  } catch (e) { /* not a save we can read: the engine decides */ }
  return '';
}

/** Has the engine rescan its packs (fs_rescan), then run `then` (console commands). */
function rescan(then) {
  act.rescans++;
  hl.cmd('fs_rescan' + (then ? '\n' + then : ''));
  hl.mounted.forEach(n => hl.scanned.add(n));
}

// ------------------------------------------------------------------ the data gate (patch 07)

// The engine asks before it starts a map (new game, level change, map command) or loads a saved
// game. When the map's packs aren't all in, it gets false (a level change pauses the game) and
// the page fetches them first, then rescans and runs the engine's command again.
let wait = null;   // { map, need, retry, bytes (still to come at the start), t0 }
function waitDone() { return wait ? packsDone(wait.missing) : 0; }

function dataKnown(map) { return !!(index && prop(index.maps, String(map).toLowerCase())); }
function dataReady(kind, name, retry) {
  let ok;
  try {
    ok = gate(kind, name, retry);
  } catch (e) {   // never stop the engine over the page's own trouble: it reports a missing map itself
    console.warn('data gate: ' + e.message);
    ok = true;
  }
  // The engine goes ahead with it: what the next spawn into a level comes from (the full loadout)
  if (ok) loadout.next = { kind, name: String(name), retry: String(retry), t: Date.now() };
  return ok;
}
function gate(kind, name, retry) {
  const map = kind === 'save' ? saveMap(name) : String(name).toLowerCase();
  const need = needsFor(map, kind === 'save');
  if (!need || need.every(n => hl.scanned.has(n))) {
    // A request that can go ahead replaces a wait still open (the player loaded something else
    // meanwhile): that wait's retry must not run in this game
    if (wait) { wait = null; act.waiting = 0; }
    return true;
  }
  const missing = need.filter(n => !hl.scanned.has(n));
  const prev = wait;
  wait = { map, need, retry, missing, bytes: missing.reduce((s, n) => s + packInfo(n).size, 0),
    t0: prev && !prev.error ? prev.t0 : performance.now() };
  console.log(`data gate: ${map} waits for ${missing.length} pack(s): ${missing.join(' ')}`);
  act.waiting = 1;
  runWait(wait);
  return false;
}

/** Fetches what wait w needs, then rescans and runs its retry; stops when another wait (or none) replaces it. */
async function runWait(w) {
  while (wait === w && !hl.stopped && !hl.quit) {
    const next = w.need.find(n => !hl.mounted.has(n));
    if (!next) {
      wait = null;
      act.waiting = 0;
      hl.waits.push({ map: w.map, ms: Math.round(performance.now() - w.t0), mb: +(w.bytes / 1e6).toFixed(1) });
      if (hl.waits.length > 100) hl.waits.splice(0, 50);
      rescan(w.retry);
      return;
    }
    try {
      await ensurePack(next);
    } catch (e) {
      console.warn('pack ' + next + ' failed: ' + e.message);
      if (wait !== w) return;
      if (e.fatal) {   // stays paused: the player reloads (saves are on the gateway)
        w.error = e.status === 401
          ? 'The play password changed. Open the start page, enter it, then load your last save.'
          : 'The game data on the gateway changed. Reload the page, then load your last save.';
        return;
      }
      await new Promise(res => setTimeout(res, 5000));
    }
  }
}

// ------------------------------------------------------------------ a match's files (patch 13)

// A match's page joins once its map's packs are in, but the server's resource list can name files
// only other packs hold (a deathmatch precaches what single player doesn't open: the weapon box a
// dead player drops, crossfire's jet). Before the client checks the list, the engine gives the page
// the files it lacks. The page fetches each from the pack holding it (files.json says which; the
// gateway sends the one file, NAME.pk3?entry=PATH, not the whole pack, which can be the 20 MB voices
// pack for one sound), puts it loose in the game folder, rescans, and the client goes on
// (ignition_resources): the server needn't send it. Files no pack holds, the server sends.
let packFiles = null;   // a promise of file (as named in the packs) -> pack
function filesIndex() {
  packFiles = packFiles || fetchBytes(packBase + 'files.json', 0).then((b) => {
    const where = new Map();
    for (const [pack, files] of Object.entries(JSON.parse(new TextDecoder().decode(b)))) {
      for (const f of files) where.set(f, pack);
    }
    return where;
  }).catch((e) => { packFiles = null; throw e; });
  return packFiles;
}
function resourcesReady(list) {
  const names = String(list).split('\n').filter(Boolean).map(n => n.toLowerCase().replace(/\\/g, '/'));
  if (!matchId || !names.length) return true;
  holdResources(names);
  return false;
}
async function holdResources(names) {
  const t0 = performance.now();
  const res = match.resources = { files: names.length, fetched: [], bytes: 0, notInPacks: [], ms: 0 };
  try {
    const where = await filesIndex();
    for (const name of names) {
      const pack = where.get(name);
      if (!pack) { res.notInPacks.push(name); continue; }
      if (hl.mounted.has(pack)) continue;   // its pack came meanwhile: the rescan below finds it
      // (a file that doesn't come is the server's to send: the client goes on regardless)
      const bytes = await fetchBytes(packBase + pack + '.pk3?entry=' + encodeURIComponent(name), 0).catch(() => null);
      if (!bytes || hl.mounted.has(pack)) continue;
      put('/rodir/valve/' + name, bytes);
      res.fetched.push(name);
      res.bytes += bytes.length;
    }
  } catch (e) {
    console.warn('files.json: ' + e.message);   // the server sends what's missing
  }
  res.ms = Math.round(performance.now() - t0);
  console.log(`match files: ${names.length} missing; fetched ${res.fetched.length} (${(res.bytes / 1e3).toFixed(0)} KB, ${res.ms} ms): `
    + res.fetched.join(' ') + (res.notInPacks.length ? `; ${res.notInPacks.length} in no pack (the server sends them)` : ''));
  res.notInPacks = res.notInPacks.slice(0, 20);
  if (!hl.quit) rescan('ignition_resources');
}

// ------------------------------------------------------------------ virtual file system

function mkdirs(path) {
  let cur = '';
  for (const part of path.split('/').slice(1, -1)) {
    cur += '/' + part;
    try { FS.mkdir(cur); } catch (e) { /* exists */ }
  }
}
function put(path, bytes) { mkdirs(path); FS.writeFile(path, bytes); }

// ------------------------------------------------------------------ start-up

const startMap = (q.get('map') || 'c0a0').toLowerCase().replace(/[^a-z0-9_]/g, '');
// Multiplayer: play?match=ID joins a match on the gateway instead of starting a game here
const matchId = (q.get('match') || '').replace(/[^0-9a-f]/g, '').slice(0, 32);
let matchMap = '', matchName = '';
// An anonymous player's match keeps no files on the gateway: an anonymous game there is a
// single-player game's, and starting one would end the one this browser is playing
const keepsFiles = !(matchId && anonymous);
// A match isn't saved (the engine refuses in multiplayer): no Quick Save button; End Game is Leave
if (matchId) {
  $('btnSave').style.display = 'none';
  $('btnEnd').textContent = '[Leave]';
}

// The match's network (patch 09: the engine's UDP socket is this): the server is 10.0.0.1:27015,
// each of its packets one binary WebSocket message, both ways. Without a match, nothing goes out.
const SERVER_IP = ((10 << 24) | 1) >>> 0, SERVER_PORT = 27015;
const match = { ws: null, queue: [], up: 0, down: 0, closed: null, reconnects: 0, reconnecting: false, lastHeard: 0, silences: 0,
  t0: 0, joinMs: 0, rtt: 0, rtts: [], pktUp: 0, pktDown: 0 };

// Testing over the internet from a LAN: lag=RTT[,JITTER[,SPIKES[,SPIKEMS]]] (milliseconds; SPIKES:
// the chance in percent, each second, of a stall of SPIKEMS, as TCP's resend of a lost packet holds
// up everything behind it) delays the match's packets both ways, half the round trip each, plus up
// to JITTER at random. Packets keep their order, as on a WebSocket. Off without lag=.
const LAG = (() => {
  const v = (q.get('lag') || '').split(',').map(Number);
  if (!matchId || !(v[0] > 0)) return null;
  return { rtt: Math.min(v[0], 2000), jitter: Math.min(v[1] || 0, 1000), spikes: Math.min(v[2] || 0, 100), spikeMs: Math.min(v[3] || 300, 5000) };
})();
const lagDir = () => ({ last: 0, spikeEnd: 0 });
const lagUp = lagDir(), lagDown = lagDir();
function lagged(dir, fn) {
  if (!LAG) { fn(); return; }
  const now = performance.now();
  let at = now + LAG.rtt / 2 + Math.random() * LAG.jitter;
  if (now < dir.spikeEnd) at = Math.max(at, dir.spikeEnd + LAG.rtt / 2);
  at = Math.max(at, dir.last);   // in order
  dir.last = at;
  setTimeout(fn, at - now);
}
if (LAG && LAG.spikes) {
  setInterval(() => {
    for (const d of [lagUp, lagDown]) if (Math.random() * 100 < LAG.spikes) d.spikeEnd = performance.now() + LAG.spikeMs;
  }, 1000);
}

const matchNet = {
  send(ip, port, bytes) {
    const ws = match.ws;
    if (!ws || ws.readyState !== 1 || ip !== SERVER_IP || port !== SERVER_PORT) return -1;
    const copy = bytes.slice();   // a copy: the engine's memory may move or change
    lagged(lagUp, () => { if (ws.readyState === 1) ws.send(copy); });
    match.up += bytes.length;
    match.pktUp++;
    return bytes.length;
  },
  recv() { return match.queue.shift() || null; },
};

// The round trip to the match's gateway (its WebSocket's ping and pong, every 2 s): the play bar's
// Ping, and the session report's
setInterval(() => {
  const ws = match.ws;
  if (!ws || ws.readyState !== 1 || document.hidden) return;
  const t = performance.now().toFixed(1);
  lagged(lagUp, () => { if (ws.readyState === 1) ws.send('ping:' + t); });
}, 2000);
function pong(text) {
  const rtt = performance.now() - Number(text.slice(5));
  if (!(rtt >= 0 && rtt < 60000)) return;
  match.rtt = match.rtt ? match.rtt * 0.7 + rtt * 0.3 : rtt;
  match.rtts.push(Math.round(rtt));
  if (match.rtts.length > 2000) match.rtts.splice(0, 1000);
}

const NAME_OK = /^[A-Za-z0-9 _.-]{1,15}$/;
let askedName = '';   // the name chosen here (also when the browser's storage is blocked)
/**
 * Anonymous, the player names themselves before joining (everyone in the match sees it): the name
 * this browser used last, to keep or change. Not asked when the start page just did (named=1) or
 * the player is signed in (their player name). The engine's script is in by now; its data waits.
 */
function askMatchName() {
  const last = (ls('hl.matchName') || '').trim();
  if (playerName || (q.get('named') === '1' && NAME_OK.test(last))) {
    askedName = last;
    return Promise.resolve();
  }
  return new Promise((resolve) => {
    load.phase = 'name';
    setHtml($('status'), '<span>Joining a match</span>');
    setHtml($('overlay'), `<div class="load"><div class="load-title">Join the Match</div>
      <div class="ended-text">Your name in the match, which the other players see:</div>
      <form class="ended-row" id="nameForm" autocomplete="off"><input class="name-in" id="nameIn" maxlength="15" value="${esc(last)}"
        placeholder="Up to 15 letters, digits, spaces, _ . -"><button class="bar-link" type="submit">[Join]</button></form>
      <div class="ended-text warn" id="nameErr"></div>
      <div class="ended-text minor-text">Sign in on the start page to play under your player name.</div></div>`);
    const input = $('nameIn');
    input.focus();
    input.select();
    $('nameForm').addEventListener('submit', (e) => {
      e.preventDefault();
      const n = input.value.trim().replace(/\s+/g, ' ');
      if (!NAME_OK.test(n)) {
        $('nameErr').textContent = 'Up to 15 letters, digits, spaces, _ . or -.';
        input.focus();
        return;
      }
      lsSet('hl.matchName', n);
      askedName = n;
      setHtml($('overlay'), '');
      load.phase = 'starting';
      resolve();
    });
  });
}

/** Joins the match: a ticket (this path has the browser's cookies), then the WebSocket. Its map. */
async function joinMatch() {
  const list = await (await fetch(BASE + 'mp/matches', { cache: 'no-store' })).json();
  const m = (list.matches || []).find(x => x.id === matchId);
  if (!m) throw new Error('This match has ended. Start or join another from the start page.');
  await openMatchSocket();
  return m.map;
}

/**
 * A ticket and the match's WebSocket. The gateway closes it on purpose with 4000 (the match ended,
 * or another tab of this browser took its place): the end screen. Any other close is the network:
 * a new ticket and socket, for up to a minute (the server keeps the player for 65 s; the address
 * is this browser's, so the game goes on where it was).
 */
async function openMatchSocket() {
  if (match.done) throw new Error('left');
  const ac = new AbortController();
  const ticketTimer = setTimeout(() => ac.abort(), 10000);
  let t;
  try {
    t = await fetch(BASE + 'mp/ticket', { method: 'POST', body: new URLSearchParams({ id: matchId, name: ls('hl.matchName') || askedName }), signal: ac.signal });
  } catch (e) {
    throw new Error('Could not reach the gateway.');
  } finally {
    clearTimeout(ticketTimer);
  }
  const tj = await t.json().catch(() => ({}));
  if (!t.ok) throw new Error(tj.error || 'Could not join the match (' + t.status + ').');
  // The player's name in the match: the signed-in player's (the gateway has it), else the one asked
  matchName = (tj.name || '').replace(/[^A-Za-z0-9 _.-]/g, '').slice(0, 15).trim();
  const url = (location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/system/halflife-ws?ticket=' + encodeURIComponent(tj.ticket);
  await new Promise((resolve, reject) => {
    const ws = new WebSocket(url);
    ws.binaryType = 'arraybuffer';
    let opened = false;
    const openTimer = setTimeout(() => {   // a socket that neither opens nor fails: given up
      if (opened) return;
      ws.onclose = null;
      try { ws.close(); } catch (e) { /* closed */ }
      reject(new Error('Could not reach the match.'));
    }, 10000);
    ws.onopen = () => {
      opened = true;
      clearTimeout(openTimer);
      if (match.done) {   // the page left the match meanwhile
        ws.onclose = null;
        ws.close(1000, 'left');
        resolve();
        return;
      }
      match.ws = ws;
      match.reconnecting = false;
      match.lastHeard = performance.now();   // the watchdog counts from here
      resolve();
    };
    ws.onmessage = (e) => {
      match.lastHeard = performance.now();
      if (typeof e.data === 'string') {
        if (e.data.startsWith('pong:')) lagged(lagDown, () => pong(e.data));
        return;
      }
      match.down += e.data.byteLength;
      match.pktDown++;
      const packet = { ip: SERVER_IP, port: SERVER_PORT, data: new Uint8Array(e.data) };
      lagged(lagDown, () => { if (match.queue.length < 2000) match.queue.push(packet); });
    };
    ws.onclose = (e) => {
      clearTimeout(openTimer);
      if (match.ws === ws) match.ws = null;
      if (!opened) { reject(new Error(e.reason || 'Could not reach the match.')); return; }
      if (e.code !== 4000 && !hl.quit && !match.done && load.phase !== 'ended') { reconnectMatch(); return; }
      matchOver('Match over', e.reason || 'The connection to the gateway closed.', false);
    };
  });
}

/**
 * The watchdog: the server sends every player something many times a second, so 20 s without a
 * word means the connection is gone even if the socket looks open (a network that dropped it
 * silently). The socket is closed and a new one tried, as for any lost connection. Time the page
 * itself was frozen (the browser can freeze a hidden tab) doesn't count.
 */
const SILENCE_MS = 20000;
let watchLast = 0;
setInterval(() => {
  const now = performance.now();
  const frozen = watchLast && now - watchLast > 5000;
  watchLast = now;
  if (!matchId || load.phase !== 'playing' || hl.quit || !match.ws || match.reconnecting) return;
  if (frozen || !match.lastHeard) { match.lastHeard = now; return; }
  if (now - match.lastHeard > SILENCE_MS) {
    match.silences++;
    report.errors.push('match silent for ' + Math.round((now - match.lastHeard) / 1000) + ' s at ' + Math.round(now / 1000) + ' s');
    match.lastHeard = now;
    // The old socket's close event can take a minute on a dead network: dropped now, a new one tried
    const ws = match.ws;
    match.ws = null;
    ws.onclose = null;
    try { ws.close(4001, 'silent'); } catch (e) { /* closed */ }
    reconnectMatch();
  }
}, 1000);

/**
 * The match is over for this page (the gateway closed it on purpose, or a reconnect gave up): its
 * socket goes, and the page says why; before the game runs, the loading screen does.
 */
function matchOver(title, text, reload) {
  match.closed = text;
  closeMatch();
  if (hl.quit) return;
  if (load.phase === 'playing') {
    load.phase = 'ended';   // the overlay stays (render() leaves an ended page alone)
    hl.cmd('disconnect');   // the engine stops calling a server that's gone
    ended(title, reload ? text + ' Reload to go back in.' : text, reload);
  } else if (load.phase !== 'ended' && load.phase !== 'error') {
    fail(new Error(text));
  }
}

/**
 * The page is done with the match (left it, quit, crashed, stopped): its socket closes, so the
 * gateway frees the player's place at once, and nothing reconnects.
 */
function closeMatch() {
  if (!matchId) return;
  match.done = true;
  const ws = match.ws;
  match.ws = null;
  if (ws) {
    ws.onclose = null;
    try { ws.close(1000, 'left'); } catch (e) { /* closed */ }
  }
}

/** The network dropped the match's socket: a new one, for up to a minute. */
async function reconnectMatch() {
  if (match.reconnecting) return;
  match.reconnecting = true;
  match.reconnects++;
  const t0 = performance.now();
  const LOST = 'lost';
  let why = LOST;
  for (let wait = 500; performance.now() - t0 < 60000 && !hl.quit && !match.done; wait = Math.min(wait * 2, 5000)) {
    await new Promise(r => setTimeout(r, wait));
    try {
      await openMatchSocket();
      return;
    } catch (e) {
      if (/ended/.test(e.message)) { why = e.message; break; }   // the gateway says the match is over (or restarted)
    }
  }
  match.reconnecting = false;
  if (match.done) return;
  if (why === LOST) matchOver('Connection lost', 'The connection to the gateway was lost.', true);
  else matchOver('Match over', why, false);
}
const loadSave = (q.get('load') || '').replace(/[^A-Za-z0-9_.-]/g, '');
const skill = Math.min(3, Math.max(1, Number(q.get('skill')) || 2));
hl.skillName = loadSave || q.get('match') ? '' : ['Easy', 'Medium', 'Hard'][skill - 1];

async function loadAll() {
  if (matchId) await askMatchName();
  // The pack index (the redirect leads to the current data's folder)
  const r = await fetch(BASE + 'packs/index.json', { cache: 'no-store' });
  if (!r.ok) throw new Error(r.status === 503 ? 'The gateway is still preparing the game data; try again in a minute.' : 'No game data on the gateway (HTTP ' + r.status + ').');
  packBase = r.url.replace(/index\.json$/, '');
  index = await r.json();
  hdInfo = wantHd && (index.optional || []).find(p => p.name === 'hd') || null;
  report.models = hdInfo ? 'hd' : 'original';
  prunePacks(index.fingerprint);
  if (navigator.storage && navigator.storage.persist) navigator.storage.persist().catch(() => {});

  // The player's saves and settings first (small): a saved game names its own map
  try { FS.mkdir('/rwdir'); } catch (e) { /* exists */ }
  if (keepsFiles) await restoreFromGateway();
  if (matchId) {
    matchMap = await joinMatch();
    // The engine reads its arguments as it starts, after this: the player's name before +connect,
    // and 60 updates a second from the server and 60 commands to it (the engine's defaults are 20
    // and 30; a Steam install's config has 60 and 60). The server's frames cost about 1.5 times as
    // much and the traffic 1.4 times (NOTES 7.9); the server's limit per player is sv_lan_rate
    // (GameServer sets the engine's maximum)
    args.splice(args.indexOf('+connect'), 0, '+name', '"' + matchName + '"', '+cl_updaterate', '60', '+cl_cmdrate', '60');
  }
  if (keepsFiles) startHeartbeat();
  const map = matchMap || (loadSave && saveMap('save/' + loadSave + '.sav')) || startMap;
  hl.startMap = map;
  const need = needsFor(map, !!loadSave) || [...index.start, ...(prop(index.maps, map) ? [prop(index.maps, map)] : [])];
  // A match: the other players' models too (the rest pack); a deathmatch map has no level changes
  if (matchId && index.packs.some(p => p.name === 'rest') && !need.includes('rest')) need.push('rest');
  const first = index.packs.map(p => p.name).filter(n => index.start.includes(n) || need.includes(n));
  if (hdInfo) first.push(hdInfo.name);   // the HD models: in before the engine starts, like the map's own
  const firstBytes = first.reduce((s, n) => s + packInfo(n).size, 0);
  load.total = firstBytes + load.client;
  load.steps[1].text = `Game data: core pack (${mb(packInfo('core').size)} MB)`;
  load.steps[2].text = `${matchId ? 'Match' : loadSave ? 'Saved game' : 'First map'}: ${map || '?'} (${mb(firstBytes - packInfo('core').size - (hdInfo ? hdInfo.size : 0))} MB)`
    + (hdInfo ? `, HD models (${mb(hdInfo.size)} MB)` : '');
  // The engine reads valve/vfs.cfg as it starts, before the game's folders are mounted: whether to
  // mount valve_hd/ (fs_mount_hd). Written after the player's files are restored, so a vfs.cfg the
  // store kept (the engine writes one) can't override this browser's setting
  put(SYNC_ROOT + '/vfs.cfg', new TextEncoder().encode(`fs_mount_hd "${hdInfo ? 1 : 0}"\n`));

  const libs = Object.keys(START_LIBS);
  const count = (n, rewind) => { if (rewind) return; load.done += n; };
  const libBytes = await Promise.all(libs.map(n => fetchBytes(BASE + 'client/' + n, 0, count)));
  libs.forEach((n, i) => START_LIBS[n].forEach(p => put(p, libBytes[i])));
  await engineWasm;
  load.steps[0].state = 'done';
  load.steps[1].state = 'now';
  const clientDone = load.done;
  const tick = setInterval(() => { load.done = clientDone + packsDone(first); }, 100);
  try {
    for (const name of first) {
      await ensurePack(name);
      if (name === 'core') {
        await extractLoose(FS.readFile('/rodir/valve/pak_core.pk3'));
        load.steps[1].state = 'done';
        load.steps[2].state = 'now';
      }
    }
  } finally {
    clearInterval(tick);
  }
  load.done = clientDone + firstBytes;
  // The default keys the engine runs after default.cfg (see args)
  try {
    const b = await fetch(BASE + 'binds.cfg', { cache: 'no-store' });
    if (b.ok) put('/rodir/valve/browser-binds.cfg', new Uint8Array(await b.arrayBuffer()));
  } catch (e) { /* default.cfg's keys only */ }
  hl.mounted.forEach(n => hl.scanned.add(n));   // the engine mounts them as it starts
  load.steps[2].state = 'done';
  load.steps[3].state = 'now';
}

// The engine module, fetched here so it counts in the progress; Emscripten gets it compiled
let resolveEngine;
const engineWasm = new Promise(res => { resolveEngine = res; });
function instantiateEngine(imports, success) {
  // build.json lists the client's files and sizes: the progress bar's total from the start
  fetch(BASE + 'client/build.json', { cache: 'no-store' }).then(r => r.ok ? r.json() : { files: {} }).catch(() => ({ files: {} }))
    .then(b => {
      report.build = String(b.build || '');
      load.client = Object.values(b.files || {}).reduce((s, n) => s + n, 0) || 7e6;
      load.total = load.client;
      return fetchBytes(BASE + 'client/' + ENGINE_WASM, 0, (n, rewind) => { if (!rewind) load.done += n; });
    })
    .then(bytes => WebAssembly.instantiate(bytes, imports))
    .then(r => { resolveEngine(); success(r.instance, r.module); })
    .catch(e => fail(e));
  return {};
}

/** The engine quit (its menu's Quit): the last sync and report, then a page that says so. */
function quitted(code) {
  if (hl.quit) return;
  closeMatch();
  if (code) {   // not the menu's Quit: an error ended the engine (its saves stay, anonymous too)
    crashed('exit code ' + code);
    hl.quit = true;
    return;
  }
  hl.quit = true;
  load.phase = 'ended';
  if (document.pointerLockElement) document.exitPointerLock();
  if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
  $('btnSave').disabled = $('btnEnd').disabled = true;
  if (hl.stopped) {   // the gateway stopped it (stopGame): its message is up
    sendReport('stopped');
    return;
  }
  sendReport('quit');
  if (matchId) {
    if (keepsFiles) syncToGateway(false);   // the config the engine wrote as it shut down
    ended('Left the match', 'The game left the match (its Disconnect, or the server dropped it). Reload to join it again, or go back to the start page.', true);
  } else if (anonymous) {
    // An anonymous game ends with its quit: its saves go (and nothing more is synced)
    hl.stopped = 'quit';
    fetch(BASE + 'game/end', { method: 'POST', body: new URLSearchParams({ game: GAME }), keepalive: true }).catch(() => {});
    ended('Game closed', 'The game has quit. You were playing anonymously, so the game has ended, and its saves with it '
      + '(unless you signed in and chose to keep them). Close this tab, or go back to the start page.', false);
  } else {
    syncToGateway(false);   // the config the engine wrote as it shut down
    ended('Game closed', 'The game has quit. Your saves are on the gateway: reload to play on from your last save, or close this tab.', true);
  }
  closeSoon();
}

/**
 * The engine failed while playing (an error it reported, or a WebAssembly trap that stopped its
 * frames): the picture would freeze with the mouse captured. Says so; the saves stay (an
 * anonymous game too, for a reload).
 */
function crashed(what) {
  if (hl.stopped || hl.quit || load.phase !== 'playing') {
    if (load.phase !== 'playing' && load.phase !== 'ended') fail(new Error('The game stopped: ' + what));
    return;
  }
  report.errors.push(('crash: ' + what).slice(0, 300));
  sendReport('crash');
  closeMatch();
  (keepsFiles ? syncToGateway(false) : Promise.resolve()).finally(() => { hl.stopped = 'crashed'; });
  load.phase = 'ended';
  if (document.pointerLockElement) document.exitPointerLock();
  if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
  $('btnSave').disabled = $('btnEnd').disabled = true;
  ended('The game stopped', 'The game ran into an error and stopped (' + what + '). '
    + (matchId ? 'Reload to join the match again.' : 'Reload to play on from your last save.'), true);
}

// Back to the start page: the start page opens games in a tab of its own and stays open, so from
// that tab this closes it, back to the start page (its saves list refreshed); opened any other
// way, the start page comes here
function startPage() {
  try { return window.opener && !window.opener.closed && window.opener.location.pathname.startsWith(BASE) ? window.opener : null; }
  catch (x) { return null; }   // another site's page
}
let leaving = false;
async function backToStart() {
  if (leaving) return;
  leaving = true;
  // A match: the engine tells the server it's leaving (its next frames send that), so its player
  // goes from the game at once, not after the server's timeout (a minute)
  if (matchId && !match.done && !hl.quit && !hl.stopped && load.phase === 'playing') {
    match.leaving = true;
    hl.cmd('disconnect');
    await new Promise(res => setTimeout(res, 300));
  }
  // A save still uploading would be lost with the tab (the game's files live only in it): first
  // a last sync, then what is uploading (at most 20 s)
  closeMatch();
  if (keepsFiles && !hl.stopped && !hl.quit) syncToGateway(false);
  if (uploading.size) {
    const label = $('closeLabel');
    if (label) label.textContent = 'Saving to the gateway...';
    await Promise.race([Promise.all([...uploading.values()]), new Promise(res => setTimeout(res, 20000))]);
  }
  const home = startPage();
  if (!home) {
    location.href = BASE;
    return;
  }
  home.location.reload();
  home.focus();
  window.close();
  setTimeout(() => { location.href = BASE; }, 300);   // still open (the browser refused): here instead
}

/** After a quit from the game's menu: back to the start page in 5 s (the game tab closes), unless the player stays. */
function closeSoon() {
  let left = 5;
  const note = document.createElement('div');
  note.className = 'ended-row';
  note.style.alignItems = 'baseline';
  note.innerHTML = '<span id="closeLabel" style="color:#9a9a9a;font-size:12px"></span><a class="bar-link" href="" id="btnStay">[Stay on this page]</a>';
  const box = $('overlay').querySelector('.load');
  if (!box) return;
  box.appendChild(note);
  const show = () => {
    $('closeLabel').textContent = (startPage() ? 'Closing this tab in ' : 'Back to the start page in ') + left + ' s.';
  };
  show();
  const timer = setInterval(() => {
    if (--left > 0) { show(); return; }
    clearInterval(timer);
    backToStart();
  }, 1000);
  $('btnStay').addEventListener('click', (e) => {
    e.preventDefault();
    clearInterval(timer);
    note.remove();
  });
}

/**
 * The gateway won't take this game's saves any more: the player signed out on the start page
 * (signedOut), or the anonymous game was ended (a newer game in this browser, or the gateway's
 * restart). The game stops, so nothing is played that can't be saved.
 */
function stopGame(why) {
  if (hl.stopped || hl.quit) return;
  if (matchId) {   // a match keeps nothing that matters on the store: it plays on, and only the syncing stops
    storeOff = true;
    return;
  }
  hl.stopped = why;
  load.phase = 'ended';
  if (document.pointerLockElement) document.exitPointerLock();
  if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
  ended(why === 'signedOut' ? 'Signed out' : 'Game ended',
    why === 'signedOut' ? 'You signed out on the start page, so this game stopped. Sign in again there to play on from your saves.'
      : 'This game has ended on the gateway (a new game was started in this browser, or the gateway restarted). '
        + 'You played anonymously, so its saves were deleted.', false);
  hl.cmd('quit');
}
const stopReason = (status) => status === 409 ? 'signedOut' : status === 410 ? 'ended' : '';
let storeOff = false;   // a match whose store refused it (signed out meanwhile): no more syncing

/** The game has stopped: a title, what happened, and the way on (reload, or back to the start page). */
function ended(title, text, reload) {
  $('canvas').style.visibility = 'hidden';   // black at once, not the last frame fading
  $('overlay').__html = null;
  $('overlay').innerHTML = `<div class="load"><div class="load-title">${esc(title)}</div>
    <div class="ended-text">${esc(text)}</div>
    <div class="ended-row">${reload ? '<a class="bar-link" href="" id="btnReload">[Reload]</a>' : ''}
    <a class="bar-link" href="/system/halflife/" id="btnHome">[Back to the start page]</a></div></div>`;
  if (reload) $('btnReload').addEventListener('click', (e) => { e.preventDefault(); reloadFromNewestSave(); });
  $('btnHome').addEventListener('click', (e) => { e.preventDefault(); backToStart(); });
}

/** Reload, playing on from the newest save (the address's own start would begin the game again). */
function reloadFromNewestSave() {
  if (matchId) {   // a match: joined again (its saves are single-player's)
    location.reload();
    return;
  }
  const p = new URLSearchParams(location.search);
  if (hl.newestSave) {
    p.set('load', hl.newestSave);
    ['map', 'kit', 'loadout', 'skill'].forEach(k => p.delete(k));
  }
  location.href = location.pathname + '?' + p.toString();
}

function fail(e) {
  load.phase = 'error';
  closeMatch();   // a match's page that can't start holds no place in it (nor its name in the list)
  net.error = (e && e.message) || String(e);
  report.errors.push(net.error.slice(0, 300));
  sendReport('error');
  load.steps.forEach(s => { if (s.state === 'now') s.state = 'fail'; });
  console.error(e);
}

// ------------------------------------------------------------------ after the start

/** The rest of the packs in download order; each added with a rescan (batched). */
async function fetchRest() {
  await fetchRemaining();
  report.allPacksS = Math.round(performance.now() / 1000);
  sendReport('all packs in');
}

async function fetchRemaining() {
  const queue = index.packs.map(p => p.name).filter(n => !hl.mounted.has(n));
  let timer = null;
  for (const name of queue) {
    if (hl.quit || hl.stopped) return;   // the game has ended: no more downloads
    try {
      if (hl.mounted.has(name)) continue;   // a waiting map fetched it
      await ensurePack(name);
      if (!timer) timer = setTimeout(() => { timer = null; rescan(); }, 2000);
    } catch (e) {
      console.warn('pack ' + name + ' failed: ' + e.message);
    }
  }
}

// Frames: animation frames in which the engine drew; and the frame rate over the last second
function countFrames(canvas) {
  const orig = canvas.getContext;
  let draws = 0, seen = 0, window0 = performance.now(), frames0 = 0;
  canvas.getContext = function (type, attrs) {
    const ctx = orig.call(this, type, Object.assign({}, attrs, { alpha: false }));
    if (ctx && !ctx.__hl && typeof ctx.drawArrays === 'function') {
      try {   // the GPU, for the session's report
        const info = ctx.getExtension('WEBGL_debug_renderer_info');
        report.gpu = String(ctx.getParameter(info ? info.UNMASKED_RENDERER_WEBGL : ctx.RENDERER)).slice(0, 160);
      } catch (e) { /* not available */ }
      const da = ctx.drawArrays.bind(ctx), de = ctx.drawElements.bind(ctx);
      ctx.drawArrays = (m, first, n) => { draws++; return da(m, first, n); };
      ctx.drawElements = (m, n, type, offset) => { draws++; return de(m, n, type, offset); };
      ctx.__hl = true;
    }
    return ctx;
  };
  const tick = () => {
    if (draws !== seen) {
      seen = draws;
      hl.frames++;
      if (!hl.firstFrameMs) {
        hl.firstFrameMs = Math.round(performance.now() - hl.t0);
        started();
      }
    }
    const now = performance.now();
    if (now - window0 >= 1000) {
      hl.fps = (hl.frames - frames0) * 1000 / (now - window0);
      window0 = now;
      frames0 = hl.frames;
    }
    requestAnimationFrame(tick);
  };
  requestAnimationFrame(tick);
}

// ------------------------------------------------------------------ the session's report

// Loading and play, measured and posted to the gateway (its metrics log): at the first frame, once
// every pack is in, and when the page closes. Stalls and level loads come from hldiag.js.
const report = {
  page: Math.random().toString(36).slice(2, 10), build: '', ua: navigator.userAgent, gpu: '',
  window: `${innerWidth}x${innerHeight}`, start: loadSave ? 'load ' + loadSave : startMap, diagnostics: diagOn,
  firstFrameS: 0, allPacksS: 0, packs: [], storeWriteMs: 0, storeErrors: 0, maps: [], waits: hl.waits,
  fps: null, stalls: null, loads: null, syncErrors: 0, glContextLost: 0, audio: '', errors: [],
};
const fpsSamples = [];
setInterval(() => {   // the frame rate each second while a map is shown and the page visible
  if (load.phase === 'playing' && hl.map && !document.hidden && hl.fps) {
    fpsSamples.push(Math.round(hl.fps));
    if (fpsSamples.length > 7200) fpsSamples.splice(0, 3600);
  }
}, 1000);
$('canvas').addEventListener('webglcontextlost', () => {
  report.glContextLost++;
  report.errors.push('WebGL context lost at ' + Math.round(performance.now() / 1000) + ' s');
  if (load.phase !== 'playing' || hl.stopped || hl.quit) return;
  load.phase = 'ended';
  if (document.pointerLockElement) document.exitPointerLock();
  if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
  $('btnSave').disabled = $('btnEnd').disabled = true;
  ended('Graphics reset', 'The browser reset its graphics (WebGL context lost). '
    + (matchId ? 'Reload to join the match again.' : 'Reload to carry on from your last save.'), true);
  closeMatch();
  // its last saves to the gateway, then the engine stops (no game/end: an anonymous game goes on after a reload)
  (keepsFiles ? syncToGateway(false) : Promise.resolve()).finally(() => { hl.stopped = 'graphics'; hl.cmd('quit'); });
});

function summary() {
  const d = Module.hldiag;
  const sorted = fpsSamples.slice().sort((a, b) => a - b);
  report.fps = sorted.length ? { seconds: sorted.length, avg: Math.round(sorted.reduce((a, b) => a + b, 0) / sorted.length),
    p5: sorted[Math.floor(sorted.length * 0.05)], min: sorted[0], max: sorted[sorted.length - 1] } : null;
  report.stalls = d ? d.stalls : null;
  report.loads = d ? d.loads.slice(-40) : null;
  report.marks = d && d.marks.length ? d.marks.length : 0;
  report.syncErrors = hl.sync.errors;
  report.audio = [...audioContexts].map(c => c.state).join(',');
  report.dataMB = Math.round(hl.dataBytes / 1e6);
  const pace = Module.hlpace;   // the frame rate cap and the display's measured rate
  report.pace = pace ? { cap: pace.cap || 'display', refreshHz: pace.refreshHz, every: pace.every } : null;
  report.seconds = Math.round(performance.now() / 1000);
  if (matchId) {
    const r = match.rtts.slice().sort((a, b) => a - b);
    report.match = { lag: LAG, joinMs: Math.round(match.joinMs), reconnects: match.reconnects, silences: match.silences,
      up: match.up, down: match.down, pktUp: match.pktUp, pktDown: match.pktDown, net: hl.netStats(), files: match.resources || null,
      rtt: r.length ? { n: r.length, min: r[0], median: r[r.length >> 1], p95: r[Math.floor(r.length * 0.95)], max: r[r.length - 1] } : null };
  }
  return report;
}

/** Posts to the gateway's metrics log (an event, or the report). */
function hlSend(body, beacon) {
  const data = JSON.stringify(Object.assign({ page: report.page, name: matchName || playerName }, body));
  if (beacon && navigator.sendBeacon) navigator.sendBeacon(BASE + 'metrics', new Blob([data], { type: 'application/json' }));
  else fetch(BASE + 'metrics', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: data, keepalive: data.length < 60000 }).catch(() => {});
}
function sendReport(when, beacon) { hlSend({ event: 'report', when, report: summary() }, beacon); }
addEventListener('pagehide', () => sendReport('end', true));

// Settings for the browser, after the player's own config (which archives them and would put the
// old values back): sound mixed 60 ms ahead instead of 120 (a browser adds about 50 ms of its own),
// and the HUD drawn as on a 960-wide screen, then stretched. Half-Life's HUD sprites were made for
// 640-wide screens, so on a 1920-wide game the icons (the kill notices, the ammo) were too small
// and hard to read; the HUD reads the screen size every frame, so this applies at once
const BROWSER_TUNING = '_snd_mixahead 0.06; hud_scale 960';

function started() {
  if (matchId && (match.done || load.phase === 'error')) {
    hl.cmd('disconnect');
    return;
  }
  if (matchId) {
    match.t0 = performance.now();   // the engine connects with its first frames: the join's time starts
    const bg = () => { if (Module.hlpace && Module.hlpace.setBackground) Module.hlpace.setBackground(document.hidden); };
    document.addEventListener('visibilitychange', bg);
    bg();
  }
  hl.cmd(BROWSER_TUNING);
  report.firstFrameS = +(hl.firstFrameMs / 1000).toFixed(1);
  sendReport('first frame');
  load.phase = 'playing';
  $('overlay').innerHTML = '';
  $('btnSave').disabled = !!matchId;
  $('btnEnd').disabled = false;
  watchMap();
  if (keepsFiles) startSync();
  fetchRest();
}

let beating = false;
function startHeartbeat() {
  if (beating) return;
  beating = true;
  heartbeat();
  setInterval(heartbeat, 5000);
}

// Console commands (Cbuf_AddText is on the engine's export list)
hl.cmd = (text) => {
  const fn = Module._Cbuf_AddText;
  if (!fn || hl.quit) return;   // after the engine has shut down, nothing may run in it
  const ptr = stringToNewUTF8(text + '\n');
  fn(ptr);
  if (Module._free) Module._free(ptr);
};
// The client's signs of network trouble so far (patch 11): prediction corrections and
// interpolation clamps; the latency checks compare them with a direct player's
hl.netStats = () => {
  const fn = Module._Host_EmscriptenNetStat;
  return fn && !hl.quit ? { predictionErrors: fn(0), clamps: fn(1) } : null;
};

// The map being played, from the engine (patch 05's Host_EmscriptenMapName; the map file is read
// from inside a pack, so the file system can't tell)
function watchMap() {
  setInterval(() => {
    const fn = Module._Host_EmscriptenMapName;
    const m = matchId ? matchMap : fn ? UTF8ToString(fn()).toLowerCase() : '';
    if (m && m !== hl.map) {
      report.maps.push({ map: m, t: Math.round(performance.now() / 1000),
        heapMB: typeof wasmMemory !== 'undefined' && wasmMemory ? Math.round(wasmMemory.buffer.byteLength / 1048576) : -1 });
      if (report.maps.length > 200) report.maps.splice(0, 100);
    }
    hl.map = m;
    // A chapter start, once the player is in: what the level change would have run, then cheats
    // off again (the game's own cheat command)
    const inGame = Module._Host_EmscriptenInGame ? Module._Host_EmscriptenInGame() !== 0 : !!m;
    // A match: the game's own Disconnect (or a New Game or Load from its menu, a local server) takes
    // it out of the match: the page leaves it too ("Left the match"), so its place isn't held
    if (matchId && !match.done && !match.leaving && !hl.quit && Module._Host_EmscriptenClientState) {
      const cs = Module._Host_EmscriptenClientState();
      if (cs === 2 && !inGame) {
        match.inLevel = true;
        match.droppedAt = 0;
      } else if (cs === 1) {
        match.connecting = true;
        match.droppedAt = 0;
      } else if (match.inLevel && inGame) {
        hl.cmd('quit');   // a New Game or Load from its menu: a game of its own, not the match
      } else if (cs === 0 && (match.inLevel || match.connecting)) {
        // Out of the match: its own Disconnect, or the server dropped it (an error, a kick, a
        // timeout). A few seconds first: when the match itself ended, the gateway's reason comes
        // on the socket (matchOver), which says more
        if (!match.droppedAt) match.droppedAt = performance.now();
        else if (performance.now() - match.droppedAt > 7000) {
          if (match.reconnecting) matchOver('Connection lost', 'The connection to the match was lost.', true);
          else if (!match.inLevel) matchOver('Could not join', "The match's server turned this player away (it may be full).", true);
          else hl.cmd('quit');
        }
      }
    }
    // A match: joined once the player is in the level (the client active, in the game, not a menu)
    if (matchId && !match.joinMs && match.t0 && Module._Host_EmscriptenWantsMouse && Module._Host_EmscriptenWantsMouse()) {
      match.joinMs = performance.now() - match.t0;
    }
    if (startFire && m && inGame && !hl.chapterReady) {
      hl.chapterReady = true;
      setTimeout(() => hl.cmd('fire ' + startFire), 500);
      setTimeout(() => hl.cmd('sv_cheats 0'), 2500);
    }
    if (!loadout.hooked) loadoutFrame();   // no main loop hooks: once a second instead
  }, 1000);
}

// ------------------------------------------------------------------ the full loadout

// Start with Full Health, Armor and Weapons (the start page's checkbox): the game's own impulse 101
// (the HEV suit, a battery, every weapon and some ammo for each), run eleven times, which charges the
// suit to 100 (a battery is 15, 10 on Hard) and tops every ammo up to its maximum; impulse 101 drops
// whatever the player can't take, so nothing is left lying around. The first one hands the player
// new weapons, and the game ignores impulses while a weapon is being drawn (half a second), so the
// rest wait for that. It needs sv_cheats, on for two seconds while it's given. Health is already 100
// at each moment it comes.
//
// When: as the chosen chapter begins, and again whenever that level starts over without what it
// gave: after dying there with no save to go back to (the game starts the level again), or back to
// a save of this game made there before it was given. Never on any other save, which holds what the
// player had, never once the player has moved on to another level, and never after a New Game from
// the game's own menu. New Game and Anomalous Materials: on reaching c1a0a, through the airlock.
// The suit in c1a0d's locker is what lets Barney open it, and a player already wearing one can't
// pick it up (shut in), so the player puts that suit on first.
const LOADOUT_IMPULSES = 11;
const loadout = {
  on: !loadSave && !matchId && (q.get('loadout') === '1' || q.get('kit') === '1'),   // kit: a start page from before
  map: ['c0a0', 'c1a0'].includes(startMap) ? 'c1a0a' : startMap,
  next: null,      // what the engine was last asked to start (dataReady): { kind, name, retry, t }
  since: 0,        // when this game began: saves older than that are another game's
  given: 0,        // when the loadout was last given (0: not given, or taken back by a restart or an older save)
  done: false,     // moved on: from here the game carries the inventory on itself
  inGame: false,
  hooked: false,   // loadoutFrame runs after each engine frame
  steps: [],       // its console commands still to run: { at, cmd }, one a frame
  log: [],         // each spawn and what came of it (the tests read it)
};
hl.loadout = loadout;

/** Each engine frame (the main loop's hook): a new spawn into a level, and the loadout's commands. */
function loadoutFrame() {
  if (!loadout.on || hl.quit) return;
  const fn = Module._Host_EmscriptenInGame;
  const inGame = !!fn && fn() !== 0;
  if (inGame && !loadout.inGame) loadoutSpawned();
  loadout.inGame = inGame;
  // One command a frame: two impulses in one frame would be one (a frame's command carries one)
  if (inGame && loadout.steps.length && performance.now() >= loadout.steps[0].at) hl.cmd(loadout.steps.shift().cmd);
}

/** The player is in a level again: what brought them here decides whether the loadout is due. */
function loadoutSpawned() {
  if (loadout.steps.length) {   // the level left while it was being given: never leave cheats on
    loadout.steps = [];
    hl.cmd('sv_cheats 0');
  }
  const why = loadout.next || { kind: 'restart', name: '', retry: '', t: Date.now() };
  loadout.next = null;
  const fn = Module._Host_EmscriptenMapName;
  const map = fn ? UTF8ToString(fn()).toLowerCase() : '';
  let from;
  if (why.kind === 'save') {
    // A save of this game made before the loadout went in: the level as it was without it
    let t = 0;
    try { t = +FS.stat(SYNC_ROOT + '/' + why.name).mtime; } catch (e) { /* gone: as another game's */ }
    if (t >= loadout.since && (!loadout.given || t < loadout.given)) {
      from = 'save before';
      loadout.given = 0;
      loadout.done = false;
    } else if (t < loadout.since) {
      from = 'older save';
      loadout.done = true;
    } else {
      from = 'save after';
    }
  } else if (why.kind === 'restart' || (why.kind === 'map' && !loadout.since)) {
    // The game's start, or the level started over (a death with no save to go back to)
    from = why.kind === 'restart' ? 'restart' : 'start';
    if (!loadout.since) loadout.since = why.t;
    loadout.given = 0;
    loadout.done = false;
  } else if (/^changelevel/.test(why.retry)) {
    from = 'level change';
    if (loadout.given && map !== loadout.map) loadout.done = true;
  } else {
    from = 'new game';   // a New Game, the Hazard Course or a map from the game's own menu or console
    loadout.done = true;
  }
  const due = !loadout.done && !loadout.given && map === loadout.map;
  loadout.log.push({ map, from, given: due, t: Math.round(performance.now() / 1000) });
  if (loadout.log.length > 50) loadout.log.splice(0, 25);
  if (due) giveLoadout();
}

function giveLoadout() {
  const now = performance.now();
  loadout.steps = [{ at: now + 400, cmd: 'sv_cheats 1' }];
  loadout.steps.push({ at: now + 500, cmd: 'impulse 101' });
  for (let i = 1; i < LOADOUT_IMPULSES; i++) loadout.steps.push({ at: now + 1150 + (i - 1) * 120, cmd: 'impulse 101' });
  loadout.steps.push({ at: now + 2400, cmd: 'sv_cheats 0' });
  // A save made while it's being given is one from before it (loading one gives it again)
  loadout.given = Date.now() + 2400;
}

// ------------------------------------------------------------------ saves and settings on the gateway

const SYNC_ROOT = '/rwdir/valve';
const STORE = BASE + 'store/';
// This game's store (the gateway knows whose): p=1 when the page was opened signed in, so a game
// whose binding the gateway lost (a restart) is bound again as the same player, never as another
const GAME_Q = 'game=' + GAME + (anonymous ? '' : '&p=1');
const storeUrl = (path) => STORE + path + '?' + GAME_Q;
const synced = new Map();     // path -> hash the gateway has (as far as this page knows)
const stored = new Set();     // paths on the gateway: deleted there when the game deletes them
const failed = new Map();     // path -> { hash, until }: uploads that failed, not retried before `until`
const uploading = new Map();  // path -> its PUT or DELETE in flight (one at a time per file)
const syncErrors = new Map(); // path -> why its last upload failed

function fnv(d) {
  let h = 0x811c9dc5;
  for (let i = 0; i < d.length; i++) h = Math.imul(h ^ d[i], 0x01000193) >>> 0;
  return h.toString(16).padStart(8, '0');
}

/** The files the store keeps: path (relative to the game folder) -> file in the virtual file system. */
function syncedFiles() {
  const out = new Map();
  let names = [];
  try { names = FS.readdir(SYNC_ROOT); } catch (e) { return out; }
  for (const n of names) {
    if (/^[A-Za-z0-9_.-]{1,64}\.cfg$/.test(n) && FS.isFile(FS.stat(SYNC_ROOT + '/' + n).mode)) out.set(n, SYNC_ROOT + '/' + n);
  }
  try {
    for (const n of FS.readdir(SYNC_ROOT + '/save')) {
      if (/^[A-Za-z0-9_.-]{1,64}\.(sav|tga|bmp|png|map)$/i.test(n)) out.set('save/' + n, SYNC_ROOT + '/save/' + n);
    }
  } catch (e) { /* no saves yet */ }
  return out;
}

// Each file's hash as last read, by modification time and size: a sync reads and hashes only the
// files that changed (with many saves, hashing them all took about 1 ms per MB every 3 s)
const hashes = new Map();   // path -> { key, hash }
function fileHash(path, file) {
  const st = FS.stat(file);
  const key = (+st.mtime) + ':' + st.size;
  const h = hashes.get(path);
  if (h && h.key === key) return h.hash;
  const hash = fnv(FS.readFile(file));
  hashes.set(path, { key, hash });
  return hash;
}

/**
 * A config saved by an earlier version, when default.cfg wasn't run, has no movement keys and starts
 * with unbindall, which would clear the defaults again: that line goes, the player's binds stay.
 */
function repairConfig(bytes) {
  const text = new TextDecoder().decode(bytes);
  const letterBinds = /^bind\s+"?[a-z]"?\s/im.test(text);   // the defaults bind many letters (WASD ...)
  if (letterBinds || !/^unbindall/m.test(text)) return bytes;
  return new TextEncoder().encode(text.replace(/^unbindall\s*$/m, '// unbindall (removed: saved without the default key bindings)'));
}

/**
 * A store request, tried again on a network error, a 5xx (the gateway restarting) or no answer in
 * 30 s: up to 4 times.
 */
async function storeFetch(url) {
  for (let attempt = 0; ; attempt++) {
    let r = null;
    const ctl = new AbortController();
    const timer = setTimeout(() => ctl.abort(), 30000);
    try {
      r = await fetch(url, { cache: 'no-store', signal: ctl.signal });
      if (r.status < 500) {
        // the body too, within the time (a stalled transfer would hold the start for good)
        const body = new Uint8Array(await r.arrayBuffer());
        return { ok: r.ok, status: r.status, json: async () => JSON.parse(new TextDecoder().decode(body)), arrayBuffer: async () => body.buffer };
      }
    } catch (e) {
      r = null;
      if (attempt >= 3) throw new Error('The gateway did not answer (' + (e.name === 'AbortError' ? 'timed out' : e.message) + '). Reload to try again.');
    } finally {
      clearTimeout(timer);
    }
    if (r && attempt >= 3) return r;
    await new Promise(res => setTimeout(res, 1000 * 2 ** attempt));
  }
}

async function restoreFromGateway() {
  // new=1: the page's first request, which may start this game on the gateway
  const r = await storeFetch(storeUrl('') + '&new=1');
  if (stopReason(r.status) === 'signedOut') throw new Error('You signed out on the start page. Start the game from there again.');
  if (stopReason(r.status) === 'ended') throw new Error('This game has ended (a newer game was started in this browser). Start a new game from the start page.');
  if (r.status === 401) throw new Error('The play password is needed: enter it on the start page, then start the game again.');
  if (!r.ok) {
    const j = await r.json().catch(() => ({}));
    throw new Error((j.error || 'The gateway could not list your saves (HTTP ' + r.status + ').') + ' Reload to try again.');
  }
  // Every file or none: a game started without the player's config would write its defaults
  // over it at the first sync
  for (const [path, info] of Object.entries(await r.json())) {
    const f = await storeFetch(storeUrl(path));
    if (!f.ok) throw new Error('Your saves could not be loaded from the gateway (' + path + ': HTTP ' + f.status + '). Reload to try again.');
    let bytes = new Uint8Array(await f.arrayBuffer());
    if (path === 'config.cfg') bytes = repairConfig(bytes);
    const file = SYNC_ROOT + '/' + path;
    put(file, bytes);
    // its time back: the game picks the newest save by time (loading after dying, the menus' order)
    if (info.time > 0) { try { FS.utime(file, info.time, info.time); } catch (e) { /* the restore time */ } }
    synced.set(path, path === 'config.cfg' ? fnv(bytes) === info.hash ? info.hash : '' : info.hash);
    stored.add(path);
    hl.sync.restored++;
  }
}

async function syncToGateway(keepalive) {
  act.syncs++;
  act.syncing++;
  try {
    await syncFiles(keepalive);
  } finally {
    act.syncing--;
  }
}

/** One request per file at a time (two PUTs of a file could finish out of order and leave the older). */
function track(path, promise) {
  const p = promise.finally(() => { if (uploading.get(path) === p) uploading.delete(path); });
  uploading.set(path, p);
  return p;
}

function showSyncError() {
  hl.syncError = syncErrors.size ? syncErrors.values().next().value : '';
}

async function syncFiles(keepalive) {
  if (hl.stopped || storeOff) return;
  // A save that changed gets a note of the map it was made in (the start page lists it): the
  // save's own map (an autosave at a level change is the previous map's), else the one played
  const files = syncedFiles();
  let newest = null;
  for (const [path, file] of files) {
    if (!path.endsWith('.sav')) continue;
    const t = +FS.stat(file).mtime;
    if (!newest || t > newest.t) newest = { t, name: path.slice(5, -4) };
    if (synced.get(path) !== fileHash(path, file)) {
      const map = saveMap(path) || hl.map;
      if (!map) continue;
      const note = path.replace(/\.sav$/, '.map');
      put(SYNC_ROOT + '/' + note, new TextEncoder().encode(map));
      files.set(note, SYNC_ROOT + '/' + note);
    }
  }
  hl.newestSave = newest ? newest.name : '';
  const jobs = [];
  for (const [path, file] of files) {
    if (uploading.has(path)) continue;   // the next sync looks again
    const h = fileHash(path, file);
    if (synced.get(path) === h) continue;
    const f = failed.get(path);
    if (f && f.hash === h && performance.now() < f.until) continue;   // failed lately: not every 3 s
    const data = FS.readFile(file);
    synced.set(path, h);
    hl.sync.up++;
    jobs.push(track(path, fetch(storeUrl(path), { method: 'PUT', body: data, keepalive: keepalive && data.length < 60000 })
      .then(async r => {
        if (stopReason(r.status)) stopGame(stopReason(r.status));
        if (!r.ok) {
          const j = await r.json().catch(() => ({}));
          throw Object.assign(new Error(j.error || 'HTTP ' + r.status), { status: r.status });
        }
        failed.delete(path);
        stored.add(path);
        syncErrors.delete(path);
        showSyncError();
        if (path.endsWith('.sav')) hl.lastSaved = Date.now();
      })
      .catch((e) => {
        hl.sync.errors++;
        if (synced.get(path) === h) synced.delete(path);
        // full or too big: tried again when the file changes; anything else in 30 s
        failed.set(path, { hash: h, until: e.status === 507 || e.status === 413 ? Infinity : performance.now() + 30000 });
        syncErrors.set(path, e.status === 401 ? 'The play password changed: saves are not reaching the gateway'
          : e.status ? e.message : 'The gateway can\'t be reached: saves are kept in this tab for now');
        showSyncError();
      })));
  }
  // Files the game deleted: deleted on the gateway too (kept to try again until it answers)
  for (const path of new Set([...synced.keys(), ...stored])) {
    if (files.has(path) || uploading.has(path)) continue;
    const h = synced.get(path);
    synced.delete(path);
    hashes.delete(path);
    failed.delete(path);
    jobs.push(track(path, fetch(storeUrl(path), { method: 'DELETE', keepalive })
      .then(r => {
        if (stopReason(r.status)) stopGame(stopReason(r.status));
        if (!r.ok && r.status !== 404) throw new Error('HTTP ' + r.status);
        stored.delete(path);
        syncErrors.delete(path);
        hl.sync.deleted++;
      })
      .catch(() => {
        hl.sync.errors++;
        stored.add(path);   // the next sync tries again
        if (h && !synced.has(path)) synced.set(path, h);
      })));
  }
  await Promise.all(jobs);
}

function startSync() {
  setInterval(() => {
    hl.cmd('host_writeconfig');
    setTimeout(() => syncToGateway(false), 250);
  }, 3000);
  addEventListener('pagehide', () => syncToGateway(true));
  // Leaving while a save is still uploading: the browser asks first (the save would be lost)
  addEventListener('beforeunload', (e) => {
    if (!leaving && (uploading.size || unsynced())) { e.preventDefault(); e.returnValue = ''; }
  });
}

/** A save or setting changed since the last upload (a quick save a moment ago, say). */
function unsynced() {
  if (hl.stopped || hl.quit || storeOff) return false;
  try {
    for (const [path, file] of syncedFiles()) {
      if (path.endsWith('.sav') && synced.get(path) !== fileHash(path, file)) return true;
    }
  } catch (e) { /* the file system is gone */ }
  return false;
}

function heartbeat() {
  // A closed game's page isn't playing; a crashed one (or one that lost its graphics) still says
  // it's there, so an anonymous game isn't ended as idle while it offers a reload
  const offersReload = hl.stopped === 'crashed' || hl.stopped === 'graphics';
  if ((hl.stopped || hl.quit) && !offersReload || storeOff) return;
  fetch(BASE + 'heartbeat?' + GAME_Q, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      map: hl.map,
      status: load.phase === 'ended' ? 'Closed' : load.phase !== 'playing' ? 'Loading' : wait ? 'Loading ' + wait.map : 'Playing', fps: Math.round(hl.fps || 0), data: hl.dataBytes, hd: hdInfo ? 1 : 0,
      stalls: Module.hldiag ? Module.hldiag.stalls.count : 0,
    }),
    keepalive: true,
  }).then(r => {
    if (stopReason(r.status)) stopGame(stopReason(r.status));
    return r.ok ? r.json() : null;
  }).then(j => { if (j) hl.shared = !!j.shared; }).catch(() => {});
}

// ------------------------------------------------------------------ bar buttons

const audioContexts = new Set();
{
  const AC = window.AudioContext || window.webkitAudioContext;
  if (AC) {
    window.AudioContext = class extends AC {
      constructor(...a) { super(...a); audioContexts.add(this); }
      resume() { return silent() ? Promise.resolve() : super.resume(); }
    };
  }
}
let muted = ls('hl.muted') === '1';
// Sound off, or the page hidden (a hidden match plays on, silently: a player who looks away doesn't
// hear it, and the browser would keep an audible page's timers at full rate for nothing)
const silent = () => muted || document.hidden;
function applySound() {
  $('btnSound').textContent = muted ? '[Sound: Off]' : '[Sound: On]';
  for (const c of audioContexts) (silent() ? c.suspend() : c.resume()).catch(() => {});
}
document.addEventListener('visibilitychange', applySound);
$('btnSound').addEventListener('click', () => { muted = !muted; lsSet('hl.muted', muted ? '1' : '0'); applySound(); $('canvas').focus(); });
setInterval(() => { if (silent()) applySound(); }, 2000);   // contexts the engine makes later
applySound();
$('btnFull').addEventListener('click', async () => {
  if (document.fullscreenElement) { document.exitFullscreen(); return; }
  try {
    await $('stage').requestFullscreen();
    if (navigator.keyboard && navigator.keyboard.lock) navigator.keyboard.lock().catch(() => {});
  } catch (e) { /* refused */ }
  $('canvas').focus();
});
$('btnSave').addEventListener('click', () => { hl.cmd('save quick'); $('canvas').focus(); });
// End Game: the game's own quit, as from its menu (an anonymous game's saves go with it: it ends);
// in a match, Leave (the match goes on: its host or the admin ends it)
$('btnEnd').addEventListener('click', () => {
  if (load.phase !== 'playing' || hl.quit || hl.stopped) return;
  if (matchId) {
    backToStart();
    return;
  }
  if (!confirm(anonymous
    ? 'End this game? You are playing anonymously: its saves are deleted too (unless you signed in and chose to keep them).'
    : 'End this game? Progress since your last save is lost; your saves are kept.')) {
    $('canvas').focus();
    return;
  }
  hl.cmd('quit');   // the engine writes its config as it shuts down; quitted() takes it from there
});
// Back: to the start page's own tab when it opened this one (its saves list refreshed); else here
$('btnBack').addEventListener('click', (e) => {
  e.preventDefault();
  backToStart();
});

// The mouse: the game wants it captured (pointer lock) while in a level, but the browser lets it go
// when the page loses focus (another window, another tab, Esc). Until the player clicks the game
// again, a hint says so; that click only captures the mouse (it doesn't reach the game, where it
// would fire). In its menu and console the game lets the mouse go on purpose: no hint then
{
  // The browser may refuse the lock (just after Esc, or when not asked from a click or key), and the
  // next click asks again. Every request, the page's and the engine's (SDL through Emscripten), has
  // its refusal caught here, so none lands in the console as an unhandled error
  const lock = $('canvas').requestPointerLock;
  if (lock) {
    $('canvas').requestPointerLock = function () {
      const p = lock.apply(this, arguments);
      if (p && p.catch) p.catch(() => {});
      return p;
    };
  }
  const hint = document.createElement('div');
  hint.id = 'mouseHint';
  hint.textContent = 'Click to capture the mouse';
  hint.style.cssText = 'position:absolute;left:50%;top:50%;transform:translate(-50%,-50%);display:none;'
    + 'background:rgba(0,0,0,.7);border:1px solid #a14d1c;color:#f6dccd;padding:10px 18px;font-size:13px;'
    + 'letter-spacing:2px;text-transform:uppercase;pointer-events:none;z-index:5';
  $('stage').appendChild(hint);
  const wantsMouse = () => load.phase === 'playing' && !hl.stopped && !hl.quit && !document.hidden && !wait
    && !!Module._Host_EmscriptenWantsMouse && Module._Host_EmscriptenWantsMouse() !== 0;
  const showHint = () => { hint.style.display = wantsMouse() && !document.pointerLockElement ? 'block' : 'none'; };
  document.addEventListener('pointerlockchange', () => { lockErrors = 0; showHint(); });
  setInterval(showHint, 250);   // the game takes or lets go of the mouse as menus open and close
  // Where the browser refuses pointer lock again and again (some embedded pages), clicks go to the game
  let lockErrors = 0;
  document.addEventListener('pointerlockerror', () => { lockErrors++; });
  window.addEventListener('mousedown', (e) => {
    if (e.target !== $('canvas') || document.pointerLockElement || !wantsMouse() || lockErrors >= 3) return;
    e.stopImmediatePropagation();
    e.preventDefault();
    $('canvas').focus();
    try {
      const p = $('canvas').requestPointerLock();
      if (p && p.catch) p.catch(() => {});   // too soon after Esc: the next click
    } catch (x) { /* the next click */ }
  }, true);
}

// ------------------------------------------------------------------ the engine

const canvas = $('canvas');
countFrames(canvas);
const half = q.get('res') === 'half';
const stage = $('stage').getBoundingClientRect();
hl.width = Math.max(320, Math.round(stage.width / (half ? 2 : 1)));
hl.height = Math.max(240, Math.round(stage.height / (half ? 2 : 1)));
// -vao: WebGL needs vertex arrays in buffers; scr_drawversion 0: no engine version text over the
// game (it shows for a few seconds after each map load otherwise)
// +exec default.cfg: Half-Life's default key bindings (WASD and the rest). Neither the engine nor
// valve.rc runs it (on Steam an existing config.cfg holds them); the player's own config.cfg runs
// after it and keeps their changes
// +exec browser-binds.cfg: the 25th anniversary release's own defaults on top (Use on E, scores on
// Tab; from the gateway, which reads gfx/shell/kb_def.lst) and Duck on C too (Ctrl+W closes the tab)
const args = ['-vao', '-windowed', '-width', String(hl.width), '-height', String(hl.height), '+scr_drawversion', '0',
  '+exec', 'default.cfg', '+exec', 'browser-binds.cfg'];
if (q.get('dev')) args.push('-dev', String(Number(q.get('dev')) || 1));   // troubleshooting: engine output in the console
// (the full loadout turns sv_cheats on while it's given: see giveLoadout)
// What the level change into a chapter's first map runs there, which starting that map skips: Office
// Complex's elevator ride, which opens the elevator (without it the player is shut in), and Lambda
// Core's entrance doors. The game's fire command runs it, which needs sv_cheats too.
const CHAPTER_STARTS = { c1a2: 'elestartmm', c3a2e: 'c3a2startdoors' };
const startFire = !loadSave && Object.prototype.hasOwnProperty.call(CHAPTER_STARTS, startMap) ? CHAPTER_STARTS[startMap] : '';
const cheats = !!startFire;
// (a match: the name comes from the gateway with the ticket, so +name is set as the engine starts, in preRun)
if (matchId) args.push('-noip6', '+connect', '10.0.0.1:27015');   // the match's network is IPv4
else if (loadSave) args.push('+load', loadSave);
else args.push('+skill', String(skill), ...(cheats ? ['+sv_cheats', '1'] : []), '+map', startMap);

var Module = {
  canvas,
  arguments: args,
  print: (s) => { act.prints++; act.lastPrint = s; hl.log.push(s); if (hl.log.length > 300) hl.log.shift(); console.log(s); },
  onExit: (code) => quitted(code),
  printErr: (s) => {
    if (/^program exited \(with status: (-?\d+)\)/.test(s)) quitted(Number(RegExp.$1));
    act.prints++; act.lastPrint = s; hl.log.push(s); if (hl.log.length > 300) hl.log.shift(); console.warn(s); },
  hlActivity: act,   // shared with hldiag.js
  hlSend: (body) => hlSend(body),
  instantiateWasm: instantiateEngine,
  hlDataReady: dataReady,   // patch 07's data gate
  hlNet: matchNet,          // patch 09: the match's network
  hlDataKnown: dataKnown,
  hlResourcesReady: resourcesReady,   // patch 13: a match's files before the client checks them
  preRun: [() => {
    // The full loadout watches each engine frame (MainLoop: Emscripten's, a global in xash.js)
    if (typeof MainLoop !== 'undefined' && MainLoop.postMainLoop) {
      MainLoop.postMainLoop.push(loadoutFrame);
      loadout.hooked = true;
    }
    ENV.XASH3D_BASEDIR = '/rwdir';
    ENV.XASH3D_RODIR = '/rodir';
    ENV.LD_LIBRARY_PATH = '/';
    addRunDependency('hl-data');
    loadAll().then(() => removeRunDependency('hl-data'), fail);
  }],
  onAbort: (what) => (load.phase === 'playing' ? crashed(String(what)) : fail(new Error('The game stopped: ' + what))),
};
window.addEventListener('error', (e) => {
  if (load.phase !== 'playing') { if (load.phase !== 'ended') fail(e.error || new Error(e.message)); return; }
  // While playing: an error from the engine (a trap stops its frames); the page's own are logged only
  if ((typeof WebAssembly !== 'undefined' && e.error instanceof WebAssembly.RuntimeError) || /xash\.js/.test(e.filename || '')) {
    crashed(e.error && e.error.message ? e.error.message : String(e.message));
  }
});
