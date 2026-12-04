/* Copyright (C) 2026 Mike Dillmann (DivCurl)
   GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
   The presenter closing TIC-101's loop for spike/demo/loop.sh, run in the play page and joined to
   one line (semicolons, block comments only). With the 9mm pistol it fires single rounds at a rate
   a person would pick: the rate that holds SP (one round a second is 72 degC) plus a little for the
   error it sees, read from the demo's own state route 10 times a second, 0.4 s late, as eyes and
   hands are. A reload comes when the magazine runs dry. L.fight(n) brings the other player in front
   and fires n rounds as fast as the pistol goes (the overshoot); L.stop() lets go. */
window.L = (() => {
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
  const st = { on: false, shots: 0, t0: performance.now(), last: null, seen: [], log: [], fighting: false };
  const say = (s) => st.log.push(Math.round((performance.now() - st.t0) / 100) / 10 + 's ' + s);
  async function state() {
    try {
      return await fetch('/system/halflife/demo/state', { cache: 'no-store' }).then((r) => r.json());
    } catch (e) {
      return st.last;
    }
  }
  async function poll() {
    while (st.on) {
      const s = await state();
      if (s) { st.last = s; st.seen.push(s.mirror); if (st.seen.length > 50) { st.seen.shift(); } }
      await sleep(100);
    }
  }
  async function tap() {
    hl.cmd('+attack');
    await sleep(40);
    hl.cmd('-attack');
  }
  async function hold() {
    let acc = 0, lastT = performance.now(), lastAmmo = 0;
    while (st.on) {
      await sleep(50);
      const now = performance.now();
      if (now - lastAmmo > 20000) { lastAmmo = now; hl.cmd('give ammo_9mmclip'); setTimeout(() => hl.cmd('give ammo_9mmclip'), 300); }   /* rounds for the next while (sv_cheats on the test gateway) */
      const dt = (now - lastT) / 1000;
      lastT = now;
      if (st.fighting || st.seen.length < 5) { continue; }
      const m = st.seen[st.seen.length - 5];   /* what was on screen 0.4 s ago */
      const rate = Math.max(0, Math.min(3, (m.sp - 60) / 0.6 / 20 + 0.6 * (m.sp - m.pv)));
      acc = Math.min(1.5, acc + rate * dt);
      if (acc >= 1) { acc -= 1; st.shots++; tap(); }
    }
  }
  return {
    st,
    log() { return JSON.stringify(st.log.splice(0)); },
    /* The pistol in hand, rounds for it, a look at the floor a few meters ahead, then the band held */
    async start() {
      hl.cmd('give ammo_9mmclip');
      await sleep(300);
      hl.cmd('give ammo_9mmclip');
      await sleep(300);
      hl.cmd('weapon_9mmhandgun');
      await sleep(800);
      hl.cmd('+lookdown');
      await sleep(250);
      hl.cmd('-lookdown');
      st.on = true;
      poll();
      hold();
      say('holding');
      return 'holding';
    },
    /* A fight: the other player brought in front, n rounds as fast as the pistol fires */
    async fight(n) {
      st.fighting = true;
      hl.cmd('-lookdown');
      hl.cmd('+lookup');
      await sleep(250);
      hl.cmd('-lookup');
      for (let i = 0; i < n; i++) {
        if (i % 4 === 0) { hl.cmd('ent_fire 2 movehere'); await sleep(120); }
        await tap();
        await sleep(280);
      }
      hl.cmd('+lookdown');
      await sleep(250);
      hl.cmd('-lookdown');
      st.fighting = false;
      say('fought: ' + n + ' rounds');
      return 'fought: ' + n + ' rounds';
    },
    stop() { st.on = false; say('stopped after ' + st.shots + ' taps'); return 'stopped after ' + st.shots + ' taps'; },
  };
})();
'loop ready';
