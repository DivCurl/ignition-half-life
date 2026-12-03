// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// Start page: keeps the Player bar's settings in this browser, signs players in and out, and opens
// the play page in a tab of its own. Each new game gets an id (game=): an anonymous player's saves
// live with that game on the gateway until it ends; a signed-in player's are kept.
'use strict';
(() => {
  const $ = (id) => document.getElementById(id);
  // Start isn't kept: the page always offers New Game first
  const keep = { hlRenderer: 'hl.renderer', hlRes: 'hl.res', hlSkill: 'hl.skill', hlDiag: 'hl.diag', hlFps: 'hl.fps', hlModels: 'hl.models' };
  // The browser's storage may be blocked: the page still works, without remembering
  const lsGet = (k) => { try { return localStorage.getItem(k); } catch (e) { return null; } };
  const lsPut = (k, v) => { try { localStorage.setItem(k, v); } catch (e) { /* this visit only */ } };
  // Start with Full Health, Armor and Weapons, for any start (the play page gives it): off unless
  // this browser turned it on (a key of its own: the old hl.kit meant on unless turned off)
  const loadout = $('hlLoadout');
  loadout.checked = lsGet('hl.loadout') === '1';
  loadout.addEventListener('change', () => lsPut('hl.loadout', loadout.checked ? '1' : '0'));
  for (const [id, key] of Object.entries(keep)) {
    const el = $(id);
    if (!el) continue;
    const v = lsGet(key);
    if (v !== null && (el.tagName !== 'SELECT' || [...el.options].some(o => o.value === v && !o.disabled))) el.value = v;
    el.addEventListener('change', () => lsPut(key, el.value));
  }
  // Models: HD (the page's default where the gateway has valve_hd; a browser's choice of Original is
  // kept above) adds the hd pack to a first visit's download (the Single Player card says how much)
  const hdModels = () => !!$('hlModels') && $('hlModels').value === 'hd' && !!$('hlModels').dataset.hdBytes;
  const showFirst = () => {
    const f = $('firstMb');
    if (f) f.textContent = Math.round((Number(f.dataset.bytes) + (hdModels() ? Number($('hlModels').dataset.hdBytes) : 0)) / 1e6);
  };
  if ($('hlModels')) $('hlModels').addEventListener('change', showFirst);
  showFirst();

  // The name in the game (hl.name, for the play page): the signed-in player's; anonymous, none
  const signedAs = ($('acct') && $('acct').dataset.player) || '';
  try { localStorage.setItem('hl.name', signedAs); } catch (e) { /* the play page then plays anonymously */ }

  // Games open in their own tab, so this page stays as it is. One tab for the game: starting
  // another game while one runs replaces it there (two games would sync over each other's saves).
  // A tab may only be opened during the click itself (else the browser blocks it as a pop-up), so
  // the play password's state is read when this page loads, not when a game starts.
  const GAME_TAB = 'halflife-game';
  // This page in the game's own tab (its Back where the tab can't close, the play password asked
  // again, a typed address) would find itself by that name, and the next game would load over it
  if (window.name === GAME_TAB) window.name = '';
  const openGame = (url, tab) => {
    const w = tab || window.open(url, GAME_TAB);
    if (!w) { location.href = url; return; }   // tabs blocked: play here
    if (tab) w.location.href = url;
    w.focus();
  };
  let access = null;   // { playRequired, playAllowed }
  fetch('/system/halflife/admin/state', { cache: 'no-store' }).then(r => r.json()).then(s => { access = s; }).catch(() => {});

  // The play password (when the admin turned it on): asked once, then a pass kept 30 days
  const dialog = $('playDialog');
  let pending = null;   // the play page to open once the password is in
  const askPassword = (then) => {
    pending = then;
    $('playMsg').textContent = '';
    $('playPw').value = '';
    dialog.classList.add('visible');
    setTimeout(() => $('playPw').focus(), 50);
  };
  const sendPassword = () => {
    $('playMsg').textContent = '';
    // The game's tab opens now, during the click, and gets the play page once the password is in
    // (pending.game: a start that opens a game, given that tab)
    const tab = typeof pending === 'string' || (pending && pending.game) ? window.open('', GAME_TAB) : null;
    fetch('/system/halflife/auth', { method: 'POST', body: new URLSearchParams({ password: $('playPw').value }) })
      .then(r => r.json().catch(() => ({})).then(j => { if (!r.ok) throw new Error(j.error || 'Request failed (' + r.status + ')'); }))
      .then(() => {
        dialog.classList.remove('visible');
        if (access) access.playAllowed = true;
        const then = pending;
        pending = null;
        if (typeof then === 'function') then(tab);   // a sign-in or Host and Play, tried again
        else if (then) openGame(then, tab);
      })
      .catch(e => {
        if (tab) tab.close();
        $('playMsg').textContent = e.message;
        $('playPw').select();
      });
  };
  $('playOk').addEventListener('click', sendPassword);
  $('playPw').addEventListener('keydown', (e) => { if (e.key === 'Enter') sendPassword(); });
  $('playCancel').addEventListener('click', () => dialog.classList.remove('visible'));
  $('playAdmin').addEventListener('click', () => { dialog.classList.remove('visible'); if (window.openAdminSettings) window.openAdminSettings(); });
  if (/[?&]play=1/.test(location.search)) askPassword(null);   // sent back from the play page

  // A new game's id (32 hex digits); Continue for an anonymous player goes on in the running game
  const newGame = () => [...crypto.getRandomValues(new Uint8Array(16))].map(b => b.toString(16).padStart(2, '0')).join('');
  const play = (params, game) => {
    params.set('game', game || newGame());
    params.set('res', $('hlRes').value);
    params.set('models', hdModels() ? 'hd' : 'original');
    const url = '/system/halflife/play?' + params.toString();
    if (access && access.playRequired && !access.playAllowed) askPassword(url);
    else openGame(url);   // a pass that expired meanwhile: the play page sends that tab here to ask
  };
  $('hlPlay').addEventListener('click', () => {
    const p = new URLSearchParams({ map: $('hlStart').value, skill: $('hlSkill').value });
    if (loadout.checked) p.set('loadout', '1');
    play(p);
  });
  // Multiplayer: host a match (and play, in the game's tab), or start it for others; the Matches
  // card's Join, Link and End. A match's server runs on the gateway: the first one compiles it
  // (a few seconds), so creating retries meanwhile.
  const mpPost = (path, fields) => fetch('/system/halflife/' + path, { method: 'POST', body: new URLSearchParams(fields) })
    .then(r => r.json().catch(() => ({})).then(j => {
      if (r.status === 401 && j.needPassword) { askPassword(null); throw new Error('The play password is needed.'); }
      if (!r.ok) { const e = new Error(j.error || 'Request failed (' + r.status + ')'); e.status = r.status; throw e; }
      return j;
    }));
  const playMatch = (id) => '/system/halflife/play?match=' + encodeURIComponent(id);
  // A match needs a name: the signed-in player's, else Name in Matches (kept in this browser as
  // hl.matchName, which the play page uses). An anonymous player is asked for one when it is
  // empty, and always when arriving by a shared link (prefilled with the name used before),
  // before joining. The dialog's button is a click, so the game's tab can open.
  const NAME_OK = /^[A-Za-z0-9 _.-]{1,15}$/;
  const storedName = () => { try { return localStorage.getItem('hl.matchName') || ''; } catch (e) { return ''; } };
  if ($('mpName') && !signedAs) $('mpName').value = storedName();
  const keepName = (n) => { try { localStorage.setItem('hl.matchName', n); } catch (e) { /* the play page asks */ } };
  const typedName = () => ($('mpName') && !signedAs ? $('mpName').value.trim().replace(/\s+/g, ' ') : '');
  if ($('mpName') && !signedAs) $('mpName').addEventListener('change', () => { if (NAME_OK.test(typedName())) keepName(typedName()); });
  let nameThen = null, nameOnCancel = null;
  // always: the dialog even when a name is known (a shared link: nothing joins without a click,
  // which also lets the game's tab open; a tab opened at page load is a blocked pop-up)
  const askName = (title, button, then, always, onCancel) => {
    const typed = typedName();
    if (!always && (signedAs || NAME_OK.test(typed))) {
      if (!signedAs) keepName(typed);
      then();
      return;
    }
    nameThen = then;
    nameOnCancel = onCancel || null;
    $('nameTitle').textContent = title;
    $('nameOk').textContent = button;
    $('nameAsk').value = signedAs || typed || storedName();
    $('nameAsk').readOnly = !!signedAs;   // a signed-in player plays under their player name
    $('nameSignIn').style.display = signedAs ? 'none' : '';
    $('nameMsg').textContent = '';
    $('nameDialog').classList.add('visible');
    setTimeout(() => { (signedAs ? $('nameOk') : $('nameAsk')).focus(); if (!signedAs) $('nameAsk').select(); }, 50);
  };
  const closeName = () => $('nameDialog').classList.remove('visible');
  const cancelName = () => {
    closeName();
    if (nameOnCancel) nameOnCancel();
  };
  const submitName = () => {
    const v = $('nameAsk').value.trim().replace(/\s+/g, ' ');
    if (!signedAs) {   // a signed-in player's name is their player name (the gateway's)
      if (!NAME_OK.test(v)) {
        $('nameMsg').textContent = 'A name is 1 to 15 letters, digits, spaces, dots, dashes or underscores.';
        return;
      }
      if ($('mpName')) $('mpName').value = v;
      keepName(v);
    }
    closeName();
    const then = nameThen;
    nameThen = null;
    if (then) then();
  };
  if ($('nameDialog')) {
    $('nameOk').addEventListener('click', submitName);
    $('nameAsk').addEventListener('keydown', (e) => {
      if (e.key === 'Enter') submitName();
      if (e.key === 'Escape') cancelName();
    });
    $('nameCancel').addEventListener('click', cancelName);
    // Signing in reloads the page; a shared link's ?match= is kept, so it joins under the sign-in name
    $('nameSignIn').addEventListener('click', () => { closeName(); openSignIn(false); });
  }
  const createMatch = async (say) => {
    const fields = { map: $('mpMap').value, maxPlayers: $('mpMax').value, fragLimit: $('mpFrag').value, timeLimit: $('mpTime').value,
      persistent: $('mpPersist') && $('mpPersist').checked ? '1' : '0', name: signedAs || typedName() };
    for (let i = 0; ; i++) {
      try {
        return (await mpPost('mp/create', fields)).id;
      } catch (e) {
        if (e.status !== 409 || !/getting ready/.test(e.message) || i >= 40) throw e;
        say('Getting the game server ready (the first match takes a few seconds)...');
        await new Promise(r => setTimeout(r, 1000));
      }
    }
  };
  const mpErr = (t) => { if ($('mpErr')) $('mpErr').textContent = t; };
  const listErr = (t) => { if ($('mpListErr')) $('mpListErr').textContent = t; };
  // Joining: the play page with named=1 joins at once under the name this browser keeps
  const joinMatch = (id) => play(new URLSearchParams({ match: id, named: '1' }));
  if ($('mpHost')) {
    $('mpHost').addEventListener('click', () => {
      mpErr('');
      // held: the tab the play password's click opened
      const host = (held) => {
        const tab = held || window.open('', GAME_TAB);   // now, during the click: a tab opened later is a blocked pop-up
        createMatch(mpErr).then(id => {
          mpErr('');
          openGame(playMatch(id) + '&named=1&res=' + encodeURIComponent($('hlRes').value) + '&models=' + (hdModels() ? 'hd' : 'original'), tab);
          setTimeout(() => location.reload(), 1500);
        }).catch(e => { if (tab) tab.close(); mpErr(e.message); });
      };
      host.game = true;
      askName('Host a Match', 'Host and Play', () => {
        if (access && access.playRequired && !access.playAllowed) askPassword(host);
        else host();
      });
    });
    // Start Server Only: back here with the match in view (hosted=1: its host chooses whether to join)
    $('mpServer').addEventListener('click', () => {
      mpErr('');
      createMatch(mpErr).then(id => { location.href = '/system/halflife/?match=' + encodeURIComponent(id) + '&hosted=1'; })
        .catch(e => mpErr(e.message));
    });
  }
  document.addEventListener('click', (e) => {
    const b = e.target.closest('.mp-join, .mp-link, .mp-end');
    if (!b) return;
    const id = b.dataset.match;
    if (b.classList.contains('mp-join')) {
      askName('Join Match', 'Join', () => joinMatch(id));
    } else if (b.classList.contains('mp-link')) {
      // The shared link opens this page, which asks the name before joining
      const url = location.origin + '/system/halflife/join?match=' + encodeURIComponent(id);
      const done = () => { b.textContent = 'Copied'; setTimeout(() => { b.textContent = 'Link'; }, 2000); };
      if (navigator.clipboard && window.isSecureContext) navigator.clipboard.writeText(url).then(done, () => window.prompt('Link to this match:', url));
      else window.prompt('Link to this match:', url);   // the clipboard needs HTTPS (or localhost)
    } else if (!b.classList.contains('confirm')) {   // End: a second click ends it
      b.classList.add('confirm');
      b.textContent = 'Sure?';
      setTimeout(() => { b.classList.remove('confirm'); b.textContent = 'End'; }, 4000);
    } else {
      b.disabled = true;
      mpPost('mp/end', { id }).then(() => location.reload()).catch(err => { b.disabled = false; listErr(err.message); });
    }
  });
  // A shared link (?match=ID): that match in view, joined once a name is chosen (or why not). The
  // link is then taken out of the address, so a reload or the Back button doesn't join again;
  // signing in from the name dialog keeps it, to join under the new sign-in after the reload
  {
    const q = new URLSearchParams(location.search);
    const linked = (q.get('match') || '').replace(/[^0-9a-f]/g, '').slice(0, 32);
    const dropLink = () => { if (location.search) history.replaceState(null, '', location.pathname); };
    if (linked) {
      const row = document.querySelector('tr[data-match="' + linked + '"]');
      if (row) {
        row.classList.add('picked');
        row.scrollIntoView({ block: 'center' });
        const b = row.querySelector('.mp-join');
        if (b && !b.disabled && !q.has('hosted')) {
          askName('Join Match', 'Join', () => { dropLink(); joinMatch(linked); }, true, dropLink);
        } else {
          if (b && b.disabled) listErr("That match can't be joined right now (it may be full).");
          dropLink();
        }
      } else {
        listErr('That match has ended.');
        dropLink();
      }
    }
  }

  // Saves: Continue (the newest) and each save's Load and Delete
  const loadSave = (name, map, game) => play(new URLSearchParams({ load: name, map: map || '' }), game);
  $('hlContinue').addEventListener('click', (e) => {
    const c = e.currentTarget.dataset;
    loadSave(c.save, c.map, c.game);
  });
  const saves = $('hlSaves');
  if (saves) {
    saves.addEventListener('click', (e) => {
      const row = e.target.closest('.save');
      if (!row) return;
      if (e.target.closest('.save-load')) loadSave(row.dataset.save, row.dataset.map);
      const del = e.target.closest('.save-delete');
      if (!del) return;
      if (!del.classList.contains('confirm')) {   // a second click deletes
        del.classList.add('confirm');
        del.textContent = 'Sure?';
        setTimeout(() => { del.classList.remove('confirm'); del.textContent = 'Delete'; }, 4000);
        return;
      }
      del.disabled = true;
      const name = row.dataset.save;
      // The save, its screenshot and its map note (whichever there are)
      Promise.all(['sav', 'bmp', 'tga', 'png', 'map'].map(ext =>
        fetch('/system/halflife/store/save/' + encodeURIComponent(name) + '.' + ext, { method: 'DELETE' })))
        .then(r => {
          if (r.some(x => !x.ok)) throw new Error('HTTP ' + r.find(x => !x.ok).status);
          location.reload();   // the list, Continue and the storage used, all current
        })
        .catch(err => { del.disabled = false; del.textContent = 'Failed'; del.title = err.message; });
    });
    // The older autosaves and quick saves, shown on request
    const olderLink = $('hlOlderSaves');
    if (olderLink) {
      olderLink.addEventListener('click', (e) => {
        e.preventDefault();
        const shown = saves.classList.toggle('show-older');
        const n = olderLink.dataset.count;
        olderLink.textContent = shown ? '[Hide ' + n + ' older autosaves and quick saves]' : '[Show ' + n + ' older autosaves and quick saves]';
      });
    }
    // "2 h ago", with the date in the tooltip
    const ago = (ms) => {
      const m = Math.round((Date.now() - ms) / 60000);
      if (m < 1) return 'just now';
      if (m < 60) return m + ' min ago';
      if (m < 48 * 60) return Math.round(m / 60) + ' h ago';
      return Math.round(m / 1440) + ' days ago';
    };
    // the date in this browser's time zone (the page's own is the gateway's)
    for (const w of saves.querySelectorAll('.save-when')) {
      const t = Number(w.dataset.time);
      w.title = new Date(t).toLocaleString([], { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' });
      w.textContent = ago(t) + ' · ' + w.title;
    }
  }

  // ---- Sign In: a name and a password find the player's saves on the gateway, from any browser ----
  // A pair the gateway hasn't seen asks before making a new player (a mistyped password shows
  // there), and offers the anonymous game being played now: its saves become the new player's
  const post = async (path, params) => {
    const r = await fetch('/system/halflife/' + path, { method: 'POST', body: new URLSearchParams(params) });
    const j = await r.json().catch(() => ({}));
    if (!r.ok) throw Object.assign(new Error(j.error || ('HTTP ' + r.status)), { needPassword: !!j.needPassword });
    return j;
  };
  const sd = $('signDialog');
  const signPane = (pane) => {
    $('signForm').style.display = pane === 'form' ? '' : 'none';
    $('signNew').style.display = pane === 'new' ? '' : 'none';
  };
  const say = (el, text, ok) => { el.className = 'd-msg' + (ok ? ' ok' : ''); el.textContent = text; };
  const openSignIn = (keepPassword) => {
    signPane('form');
    say($('signMsg'), '');
    if (!keepPassword) $('signPw').value = '';
    sd.classList.add('visible');
    setTimeout(() => ($('signName').value ? $('signPw') : $('signName')).focus(), 50);
  };
  const closeSignIn = () => sd.classList.remove('visible');
  const plural = (n, what) => n + ' ' + what + (n === 1 ? '' : 's');
  const DAY = 86400000;
  const daysAgo = (ms) => { const d = Math.floor(ms / DAY); return d <= 0 ? 'today' : d === 1 ? 'yesterday' : d + ' days ago'; };
  const ahead = (ms) => { const d = Math.ceil(ms / DAY); return d <= 0 ? 'today' : d === 1 ? 'tomorrow' : d + ' days from now'; };
  const welcome = (j) => {
    if (j.created) return 'Welcome, ' + j.name + '. Your saves are kept from now on.';
    if (!j.saves && j.savesDeleted) {
      return 'Welcome back, ' + j.name + ': your saves were deleted after ' + plural(j.savesDeletedDays, 'day') + ' without play.';
    }
    let s = 'Welcome back, ' + j.name + ': ' + plural(j.saves, 'save') + ', last played ' + daysAgo(j.now - j.lastPlayed);
    if (j.saves && j.keptDays) s += ' (kept until ' + ahead(j.lastPlayed + j.keptDays * DAY - j.now) + ')';
    return s + '.';
  };
  const signIn = async (create) => {
    const msg = create ? $('signNewMsg') : $('signMsg');
    const buttons = [$('signOk'), $('signCreate')];
    say(msg, create ? 'Creating the player...' : 'Checking...', true);
    buttons.forEach((b) => { b.disabled = true; });
    try {
      const keepIt = $('signKeepRow').style.display !== 'none' && $('signKeep').checked;
      const j = await post('player/signin', { name: $('signName').value.trim(), password: $('signPw').value,
        create: create ? '1' : '0', keep: keepIt ? '1' : '0' });
      if (j.new) {
        $('signNewName').textContent = j.name;
        $('signNewName2').textContent = j.name;
        $('signCreate').textContent = 'Create Player ' + j.name;
        $('signKeepRow').style.display = j.anonGame ? '' : 'none';
        $('signKeepText').textContent = j.anonSaves > 0
          ? 'Keep the ' + plural(j.anonSaves, 'save') + ' from the game you\'re playing now, as ' + j.name + '\'s'
          : 'Keep the saves you make in the game you\'re playing now, as ' + j.name + '\'s';
        say($('signNewMsg'), '');
        signPane('new');
        return;
      }
      say(msg, welcome(j), true);
      setTimeout(() => location.reload(), 1600);   // the Player bar, signed in
    } catch (e) {
      if (e.needPassword) {
        closeSignIn();
        askPassword(() => { sd.classList.add('visible'); signIn(create); });
      } else {
        say(msg, e.message);
      }
    } finally {
      buttons.forEach((b) => { b.disabled = false; });
    }
  };
  if ($('signIn')) $('signIn').addEventListener('click', () => openSignIn(false));
  if ($('signOut')) {
    $('signOut').addEventListener('click', async () => {
      await post('player/signout', {}).catch(() => {});
      location.reload();
    });
  }
  $('signOk').addEventListener('click', () => signIn(false));
  $('signCreate').addEventListener('click', () => signIn(true));
  $('signBack').addEventListener('click', () => openSignIn(false));
  $('signCancel').addEventListener('click', closeSignIn);
  for (const id of ['signName', 'signPw']) {
    $(id).addEventListener('keydown', (e) => {
      if (e.key === 'Enter') signIn(false);
      if (e.key === 'Escape') closeSignIn();
    });
  }
  if ($('savesSignIn')) $('savesSignIn').addEventListener('click', (e) => { e.preventDefault(); openSignIn(false); });
})();
