// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// The start page's Admin Settings: first-visit setup of the master password (with the setup code
// from the gateway log), login, and the settings dialog (play password, storage per player and for
// all players, game events as tags, trusted proxies, master password). Talks to /system/halflife/admin/*.
(function () {
  'use strict';

  var API = '/system/halflife/admin/';
  var state = null;
  var changed = false;   // reload the page when the dialog closes, so it shows the new settings

  function $(id) { return document.getElementById(id); }

  function post(action, params) {
    return fetch(API + action, { method: 'POST', body: new URLSearchParams(params || {}) })
      .then(function (r) {
        return r.json().catch(function () { return {}; }).then(function (j) {
          if (!r.ok) throw new Error(j.error || ('Request failed (' + r.status + ')'));
          return j;
        });
      });
  }

  function loadState() {
    return fetch(API + 'state').then(function (r) {
      if (!r.ok) throw new Error('Admin state unavailable (' + r.status + ')');
      return r.json();
    }).then(function (s) { state = s; return s; });
  }

  // ── building blocks ──────────────────────────────────────────────────────────
  function el(tag, attrs, children) {
    var e = document.createElement(tag);
    Object.keys(attrs || {}).forEach(function (k) {
      if (k === 'text') e.textContent = attrs[k];
      else if (k === 'onclick') e.addEventListener('click', attrs[k]);
      else e.setAttribute(k, attrs[k]);
    });
    (children || []).forEach(function (c) { if (c) e.appendChild(c); });
    return e;
  }

  function input(id, type, attrs) {
    var a = { id: id, type: type || 'text', autocomplete: 'off', spellcheck: 'false' };
    Object.keys(attrs || {}).forEach(function (k) { a[k] = attrs[k]; });
    return el('input', a);
  }

  function field(label, control, hint) {
    return el('div', { 'class': 'd-field' }, [
      el('label', { text: label }), control,
      hint ? el('div', { 'class': 'd-hint', text: hint }) : null
    ]);
  }

  function msg(id) { return el('div', { id: id, 'class': 'd-msg' }); }

  function say(id, text, ok) {
    var m = $(id);
    if (!m) return;
    m.textContent = text || '';
    m.className = 'd-msg' + (ok ? ' ok' : '');
  }

  function show(content) {
    var box = $('adminBox');
    box.innerHTML = '';
    box.appendChild(content);
    $('adminDialog').classList.add('visible');
    var first = box.querySelector('input:not([type=checkbox])');
    if (first) setTimeout(function () { first.focus(); }, 50);
  }

  function close() {
    $('adminDialog').classList.remove('visible');
    if (changed) location.reload();
  }

  function onEnter(ids, fn) {
    ids.forEach(function (id) {
      var i = $(id);
      if (i) i.addEventListener('keydown', function (e) { if (e.key === 'Enter') fn(); });
    });
  }

  // ── setting the master password (first visit, or forgotten) ─────────────────
  function openSetup(reset) {
    show(el('div', {}, [
      el('div', { 'class': 'd-title', text: reset ? 'Reset Master Password' : 'Welcome to Ignition Half-Life' }),
      el('p', { 'class': 'd-text', text: reset
        ? 'Enter the setup code from the gateway log and choose a new master password.'
        : 'Choose a master password to finish setting up. It opens Admin Settings, where you can require a password to play (off by default) and set how much each player may keep on the gateway.' }),
      field('Setup Code', input('aCode', 'text', { placeholder: 'XXXX-XXXX-XXXX' }),
        'Printed in the gateway log at every start: search for "setup code". In Docker: docker logs <container> | grep "setup code"'),
      field('New Master Password', input('aPw', 'password', { placeholder: 'At least 8 characters' })),
      field('Confirm Password', input('aPw2', 'password')),
      msg('aMsg'),
      el('div', { 'class': 'd-actions' }, [
        el('button', { 'class': 'btn', text: 'Set Password', onclick: submitSetup }),
        el('button', { 'class': 'd-link', text: reset ? 'Cancel' : 'Not Now', onclick: function () {
          try { sessionStorage.setItem('hlSetupLater', '1'); } catch (x) { }
          close();
        } })
      ])
    ]));
    onEnter(['aCode', 'aPw', 'aPw2'], submitSetup);
  }

  function submitSetup() {
    if ($('aPw').value !== $('aPw2').value) { say('aMsg', 'The passwords do not match.'); return; }
    say('aMsg', 'Saving...', true);
    post('setup', { code: $('aCode').value, password: $('aPw').value })
      .then(function (j) { changed = true; return loadState().then(function () { openSettings(j.warning); }); })
      .catch(function (e) { say('aMsg', e.message); });
  }

  // ── login ────────────────────────────────────────────────────────────────────
  function openLogin() {
    show(el('div', {}, [
      el('div', { 'class': 'd-title', text: 'Admin Settings' }),
      el('p', { 'class': 'd-text', text: 'Enter the master password.' }),
      input('aLogin', 'password', { placeholder: 'Master password' }),
      msg('aMsg'),
      el('div', { 'class': 'd-actions' }, [
        el('button', { 'class': 'btn', text: 'Log In', onclick: submitLogin }),
        el('button', { 'class': 'd-link', text: 'Cancel', onclick: close })
      ]),
      el('button', { 'class': 'd-link block', text: 'Forgot it? Reset with the setup code', onclick: function () { openSetup(true); } })
    ]));
    onEnter(['aLogin'], submitLogin);
  }

  function submitLogin() {
    say('aMsg', 'Checking...', true);
    post('login', { password: $('aLogin').value })
      .then(function () { changed = true; return loadState().then(function () { openSettings(); }); })
      .catch(function (e) { say('aMsg', e.message); $('aLogin').select(); });
  }

  // ── the settings dialog ──────────────────────────────────────────────────────

  function openSettings(warning) {
    if (!state || state.setupRequired) { openSetup(false); return; }
    if (!state.admin) { openLogin(); return; }
    var s = state;

    var req = el('input', { type: 'checkbox', id: 'sReq' });
    req.checked = !!s.playRequired;
    var pw = input('sPlayPw', 'text', { placeholder: 'No password set' });
    pw.value = s.playPassword || '';
    var forever = el('input', { type: 'checkbox', id: 'sForever' });
    forever.checked = s.savesKeptDays === 0;

    show(el('div', {}, [
      el('div', { 'class': 'd-title', text: 'Admin Settings' }),
      !s.persistent ? el('div', { 'class': 'd-msg', text: 'Settings could not be saved on the gateway; changes last until the next restart.' }) : null,

      el('div', { 'class': 'd-section', text: 'Play Password' }),
      el('label', { 'class': 'check', style: 'margin: 0 0 10px 0' }, [req, document.createTextNode(' Require a password to play')]),
      el('div', { 'class': 'd-row' }, [
        pw,
        el('button', { 'class': 'd-small-btn', text: 'Generate', onclick: function () {
          post('generate').then(function (j) { $('sPlayPw').value = j.password; say('sMsg', 'New password generated. Click Save Changes to use it.', true); })
            .catch(function (e) { say('sMsg', e.message); });
        } }),
        el('button', { 'class': 'd-small-btn', text: 'Copy', onclick: function () { copy($('sPlayPw').value, 'sMsg'); } })
      ]),
      el('div', { 'class': 'd-hint', text: 'Needed to open the play page and download the game data (case, spaces and dashes are ignored). A new password asks every browser for it again; a game already open keeps running, but its saves do not reach the gateway until the player enters it.' }),

      el('div', { 'class': 'd-section', text: 'Saves' }),
      el('div', { 'class': 'fields' }, [
        field('Storage Per Player (MB)', input('sStore', 'number', { min: '16', max: '4096', value: String(s.storeMb) }),
          'Saved games, their pictures and settings kept on the gateway for each signed-in player (or anonymous game). A save that would go over it is refused.'),
        field('Storage For All Players (MB)', input('sTotal', 'number', { min: '64', max: '1048576', value: String(s.totalMb) }),
          'The most the gateway keeps for all players together, so its disk can\'t fill up: ' + s.playersMB + ' MB used by '
          + s.players + (s.players === 1 ? ' player' : ' players') + '. When full, new players are refused; delete folders in user-lib/halflife/players/ to make room.'),
        field('Saves Kept (Days)', el('div', { 'class': 'd-row' }, [
          input('sKept', 'number', { min: '1', max: '365', value: String(s.savesKeptDays || 7) }),
          el('label', { 'class': 'check' }, [forever, document.createTextNode(' Forever')])
        ]), "A signed-in player's saves are deleted this long after their last game (their sign-in stays). "
          + "Anonymous players' saves go when their game ends.")
      ]),

      tagsSection(s.tags),
      s.demo ? demoSection() : null,

      el('div', { 'class': 'd-section', text: 'Reverse Proxy' }),
      field('Trusted Proxies', input('sProxies', 'text', { placeholder: 'None', value: s.proxies || '' })),
      el('div', { 'class': 'd-hint', style: 'margin-top:-6px' }, [
        document.createTextNode('Reverse proxies in front of the gateway, by address or range (10.20.0.0/24). Their X-Forwarded-For is believed, '
          + "so password lockouts and the per-address match limits count each player, not the proxy; anyone else's is ignored, as anyone can send it. "
          + 'List only proxies you run: a client in a listed range could pick its own address (0.0.0.0/0 is refused). This browser: '),
        el('b', { text: s.you || 'unknown' }), document.createTextNode(s.via ? ', via proxy ' + s.via + '.' : ', direct.')
      ]),

      msg('sMsg'),
      el('div', { 'class': 'd-actions' }, [
        el('button', { 'class': 'btn', text: 'Save Changes', onclick: save })
      ]),

      el('div', { 'class': 'd-section', text: 'Master Password' }),
      el('div', { id: 'sMaster' }, [
        el('button', { 'class': 'd-small-btn', text: 'Change Master Password', onclick: showChangeMaster })
      ]),

      el('div', { 'class': 'd-footer' }, [
        el('button', { 'class': 'd-link', text: 'Log Out', onclick: logout }),
        el('button', { 'class': 'd-link', text: 'Close', onclick: close })
      ])
    ]));
    if (warning) say('sMsg', warning);
  }

  // Game events as tags: the matches' kills, suicides and frag limits in a tag provider of the
  // module's own, for a project's alarms and scripts. Off by default; saved with Save Changes.
  // The showcase build's showcase mode (only that build has it): Auto, On or Off, saved at once
  function demoSection() {
    var sel = el('select', { id: 'sDemoMode' }, [
      el('option', { value: 'auto', text: 'Auto' }),
      el('option', { value: 'on', text: 'On' }), el('option', { value: 'off', text: 'Off' })]);
    var hint = el('div', { 'class': 'd-hint', id: 'sDemoHint', text: 'Loading...' });
    function show(j) {
      sel.value = j.mode;
      var why = j.reason ? ': ' + j.reason.replace(/\.$/, '') + '.' : '.';
      hint.textContent = 'Showcase mode is ' + (j.on ? 'on' : 'off') + why
        + ' On, the plant runs and a showcase match stays up. Auto turns it on only on a gateway with nothing but the showcase.';
    }
    fetch('/system/halflife/demo/mode', { credentials: 'same-origin', cache: 'no-store' })
      .then(function (r) { return r.json(); }).then(show).catch(function () { hint.textContent = 'Unknown.'; });
    sel.addEventListener('change', function () {
      post('../demo/mode', { mode: sel.value }).then(show).catch(function (e) { hint.textContent = e.message; });
    });
    return el('div', {}, [el('div', { 'class': 'd-section', text: 'Showcase Mode' }), field('Showcase Mode', sel), hint]);
  }

  function tagsSection(t) {
    if (!t) return null;
    var head = el('div', { 'class': 'd-section', text: 'Game Events as Tags' });
    if (!t.available) {
      return el('div', {}, [head, el('div', { 'class': 'd-hint', text: 'Not available on this gateway: see the gateway log.' })]);
    }
    var on = el('input', { type: 'checkbox', id: 'sTagsOn' });
    on.checked = !!t.enabled;
    var names = el('input', { type: 'checkbox', id: 'sTagNames' });
    names.checked = !!t.names;
    return el('div', { id: 'sTags' }, [head,
      el('label', { 'class': 'check', style: 'margin: 0 0 6px 0' }, [on, document.createTextNode(' Publish match events as tags in [' + t.provider + ']')]),
      el('div', { 'class': 'd-hint', text: "Kills, suicides, frag limits and players in matches, written at most once a second, for a project's own alarms, scripts and screens. "
        + 'Game data, not plant data: keep any alarm on them at Diagnostic priority. '
        + (t.exists ? 'Turned off, the tags stay with Bad quality, so what a project put on them is kept.' : 'While off, the gateway has no such tag provider.') }),
      el('label', { 'class': 'check', style: 'margin: 10px 0 6px 0' }, [names, document.createTextNode(" Include signed-in players' names in event texts")]),
      el('div', { 'class': 'd-hint', text: 'Off: events say "a player". On: anyone who can read the gateway\'s tags can see who played, and when. Anonymous players are never named.' })
    ]);
  }

  function save() {
    var required = $('sReq').checked;
    say('sMsg', 'Saving...', true);
    var fields = {
      playRequired: required, playPassword: $('sPlayPw').value.trim(),
      storeMb: $('sStore').value, totalMb: $('sTotal').value,
      savesKeptDays: $('sForever').checked ? '0' : $('sKept').value,
      trustedProxies: $('sProxies').value.trim()
    };
    if ($('sTagsOn')) { fields.tagsEnabled = $('sTagsOn').checked; fields.tagNames = $('sTagNames').checked; }
    post('settings', fields).then(function (j) {
      changed = true;
      return loadState().then(function () {
        say('sMsg', j.warning || (required ? 'Saved. Players now need the play password.' : 'Saved. No password is needed to play.'), !j.warning);
      });
    }).catch(function (e) { say('sMsg', e.message); });
  }

  function showChangeMaster() {
    var area = $('sMaster');
    area.innerHTML = '';
    area.appendChild(el('div', {}, [
      field('Current Password', input('mCur', 'password')),
      field('New Password', input('mNew', 'password', { placeholder: 'At least 8 characters' })),
      field('Confirm New Password', input('mNew2', 'password')),
      msg('mMsg'),
      el('button', { 'class': 'd-small-btn', text: 'Update Master Password', onclick: function () {
        if ($('mNew').value !== $('mNew2').value) { say('mMsg', 'The passwords do not match.'); return; }
        post('password', { current: $('mCur').value, password: $('mNew').value })
          .then(function (j) { say('mMsg', j.warning || 'Master password changed.', !j.warning); })
          .catch(function (e) { say('mMsg', e.message); });
      } })
    ]));
    $('mCur').focus();
  }

  function logout() {
    post('logout').finally(function () { changed = true; close(); });
  }

  function copy(text, msgId) {
    if (!text) return;
    var done = function () { say(msgId, 'Copied.', true); };
    if (navigator.clipboard && window.isSecureContext) {
      navigator.clipboard.writeText(text).then(done).catch(function () { copyFallback(text); done(); });
    } else { copyFallback(text); done(); }
  }

  function copyFallback(text) {   // the clipboard API needs HTTPS; plain-HTTP gateways land here
    var t = el('textarea', {});
    t.value = text;
    document.body.appendChild(t);
    t.select();
    try { document.execCommand('copy'); } catch (x) { /* nothing more to try */ }
    document.body.removeChild(t);
  }

  var link = $('adminLink');
  if (link) link.addEventListener('click', function (e) { e.preventDefault(); window.openAdminSettings(); });

  window.openAdminSettings = function () {
    loadState().then(function () { openSettings(); }).catch(function () { openLogin(); });
  };

  loadState().then(function (s) {
    var later = false;
    try { later = sessionStorage.getItem('hlSetupLater') === '1'; } catch (x) { }
    if (s.setupRequired && !later) openSetup(false);
    else if (/[?&]settings=1/.test(location.search)) openSettings();
  }).catch(function (e) { console.warn(e.message); });
})();
