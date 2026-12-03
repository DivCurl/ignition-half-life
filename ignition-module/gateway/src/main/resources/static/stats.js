// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// The start page's match stats: a signed-in player's line in the Player bar (kills and deaths
// against other players, suicides apart) and the Leaderboard dialog, where the player may choose
// to be listed. Talks to /system/halflife/stats/*. An anonymous player keeps no stats: nothing is shown.
(function () {
  'use strict';

  var API = '/system/halflife/stats/';
  var line = document.getElementById('hlStats');
  if (!line) return;
  var me = null;

  // The game's log names weapons by their code names
  var WEAPONS = {
    crowbar: 'Crowbar', '9mmhandgun': '9mm Pistol', '357': '.357 Magnum', '9mmAR': 'MP5', shotgun: 'Shotgun',
    crossbow: 'Crossbow', bolt: 'Crossbow', rpg_rocket: 'RPG', tau_cannon: 'Tau Cannon', gluon_gun: 'Gluon Gun',
    hornet: 'Hornet Gun', grenade: 'Grenade', satchel: 'Satchel Charge', tripmine: 'Tripmine', snark: 'Snark'
  };

  function el(tag, attrs, children) {
    var e = document.createElement(tag);
    Object.keys(attrs || {}).forEach(function (k) {
      if (k === 'text') e.textContent = attrs[k];
      else if (k === 'onclick') e.addEventListener('click', attrs[k]);
      else e.setAttribute(k, attrs[k]);
    });
    (children || []).forEach(function (c) { if (c) e.appendChild(typeof c === 'string' ? document.createTextNode(c) : c); });
    return e;
  }

  function kd(k, d) { return d > 0 ? (k / d).toFixed(2) : (k > 0 ? k.toFixed(2) : '-'); }

  function played(s) {
    var m = Math.round(s / 60);
    return m < 60 ? m + ' min' : Math.floor(m / 60) + ' h ' + (m % 60) + ' min';
  }

  function item(label, value, title) {
    var a = { 'class': 'st' };
    if (title) a.title = title;
    return el('span', a, [label + ' ', el('b', { text: String(value) })]);
  }

  function render() {
    line.innerHTML = '';
    if (!me || !me.signedIn) { line.style.display = 'none'; return; }
    line.style.display = '';
    line.appendChild(el('span', { 'class': 'st-title', text: 'Stats' }));
    if (!me.matches) {
      line.appendChild(el('span', { 'class': 'st', text: 'None yet: they count from your next match.' }));
    } else {
      [
        item('Kills', me.kills), item('Deaths', me.deaths, 'Killed by other players'),
        item('K/D', kd(me.kills, me.deaths), 'Kills per death, against other players only'),
        item('Suicides', me.suicides, 'Your own weapons, falls and the like'),
        me.topWeapon ? item('Best Weapon', (WEAPONS[me.topWeapon] || me.topWeapon) + ' (' + me.topWeaponKills + ')') : null,
        item('Matches', me.matches), item('Played', played(me.seconds))
      ].forEach(function (x) { if (x) line.appendChild(x); });
    }
    line.appendChild(el('button', { 'class': 'd-small-btn', id: 'lbOpen', text: 'Leaderboard', onclick: openBoard }));
  }

  function load() {
    return fetch(API + 'me').then(function (r) { return r.json(); })
      .then(function (j) { me = j; render(); })
      .catch(function () { line.style.display = 'none'; });
  }

  // ── the leaderboard ──────────────────────────────────────────────────────────
  var dialog = el('div', { 'class': 'dialog', id: 'lbDialog' }, [el('div', { 'class': 'dialog-box', id: 'lbBox', style: 'max-width:620px' })]);
  document.body.appendChild(dialog);
  dialog.addEventListener('click', function (e) { if (e.target === dialog) dialog.classList.remove('visible'); });

  function openBoard() {
    var box = document.getElementById('lbBox');
    box.innerHTML = '';
    box.appendChild(el('div', { 'class': 'd-title', text: 'Leaderboard' }));
    box.appendChild(el('div', { 'class': 'd-text', text: 'Signed-in players who chose to be listed, by kills in matches. Kills and deaths count against other players; suicides are counted apart.' }));
    var table = el('div', { id: 'lbRows', 'class': 'muted', text: 'Loading...' });
    box.appendChild(table);
    if (me && me.signedIn) {
      var cb = el('input', { type: 'checkbox', id: 'lbMe' });
      cb.checked = !!me.leaderboard;
      cb.addEventListener('change', function () {
        var on = cb.checked;
        say('Saving...', true);
        fetch(API + 'leaderboard', { method: 'POST', body: new URLSearchParams({ on: on }) })
          .then(function (r) { return r.json().then(function (j) { if (!r.ok) throw new Error(j.error || 'Failed'); return j; }); })
          .then(function () { me.leaderboard = on; say(on ? 'You are on the leaderboard.' : 'You are off the leaderboard.', true); rows(); })
          .catch(function (e) { cb.checked = !on; say(e.message); });
      });
      box.appendChild(el('label', { 'class': 'check', style: 'margin:16px 0 0 0' }, [cb, ' Show me on the leaderboard (as ' + me.name + ')']));
    }
    box.appendChild(el('div', { 'class': 'd-msg', id: 'lbMsg' }));
    box.appendChild(el('div', { 'class': 'd-actions' }, [
      el('button', { 'class': 'd-link', text: 'Close', onclick: function () { dialog.classList.remove('visible'); } })
    ]));
    dialog.classList.add('visible');
    rows();
  }

  function say(text, ok) {
    var m = document.getElementById('lbMsg');
    if (m) { m.textContent = text || ''; m.className = 'd-msg' + (ok ? ' ok' : ''); }
  }

  function rows() {
    fetch(API + 'leaderboard').then(function (r) { return r.json(); }).then(function (j) {
      var t = document.getElementById('lbRows');
      if (!t) return;
      t.innerHTML = '';
      t.className = '';
      if (!j.rows || !j.rows.length) {
        t.className = 'muted';
        t.textContent = 'Nobody is listed yet.';
        return;
      }
      var tb = el('tbody');
      j.rows.forEach(function (r, i) {
        tb.appendChild(el('tr', {}, [el('td', { text: String(i + 1) }), el('td', { text: r.name + (r.you ? ' (you)' : '') }),
          el('td', { text: String(r.kills) }), el('td', { text: String(r.deaths) }), el('td', { text: kd(r.kills, r.deaths) }),
          el('td', { text: String(r.suicides) }), el('td', { text: String(r.matches) })]));
      });
      var head = el('tr');
      ['#', 'Name', 'Kills', 'Deaths', 'K/D', 'Suicides', 'Matches'].forEach(function (h) { head.appendChild(el('th', { text: h })); });
      t.appendChild(el('table', {}, [el('thead', {}, [head]), tb]));
    }).catch(function () {
      var t = document.getElementById('lbRows');
      if (t) t.textContent = 'The leaderboard is unavailable.';
    });
  }

  load();
})();
