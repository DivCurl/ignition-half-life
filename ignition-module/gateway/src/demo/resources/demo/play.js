// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// The demo build's part of the play page (served only by -showcase.modl, at /system/halflife/demo/play.js):
// the plant mirror panel over the game (TIC-101, the Lead Smelter's loop that this player's fire
// closes: PV and SP on the faceplate's bar, OUT and the PID's figure, WINDUP, the scores; and the
// line's state, which follows this player's life), an alarm banner and a slow, faint red pulse while
// a High plant alarm is active, and a [PLANT: ON] switch on the bar. It reads only the demo module's
// own state route (the demo plant in [GameHalfLife]DemoPlant and its alarm state, once a second)
// and tells the gateway that this browser is the one on the presenter's screen (the Featured Player
// panel). It never touches the game itself.
(function () {
  'use strict';
  const BASE = '/system/halflife/';
  const q = new URLSearchParams(location.search);
  const match = (q.get('match') || '').replace(/[^0-9a-f]/g, '').slice(0, 32);
  let shown = true;
  try { shown = localStorage.getItem('hl.demoPlant') !== 'off'; } catch (e) { /* private window: on */ }

  const css = `
.demo-mirror { position: absolute; right: 14px; top: 14px; width: 236px; background: rgba(22, 24, 28, .88); border: 1px solid #3a3f47;
  border-radius: 4px; padding: 10px 12px; font: 12px 'Segoe UI', Arial, sans-serif; color: #c9ced6; z-index: 5; pointer-events: none; }
.demo-mirror .h { display: flex; justify-content: space-between; align-items: center; letter-spacing: 1px; font-size: 11px; color: #9aa3ad; text-transform: uppercase; }
.demo-mirror .h b { color: #d7dbe0; font-weight: 600; }
.demo-mirror .chip { font-size: 10px; font-weight: 600; letter-spacing: .8px; color: #eba585; background: #2a160e; border: 1px solid #d9541e;
  border-radius: 3px; padding: 1px 6px; }
.demo-mirror .what { margin-top: 6px; color: #9aa3ad; font-size: 11px; letter-spacing: .5px; }
.demo-mirror .row { display: flex; justify-content: space-between; align-items: baseline; margin-top: 2px; }
.demo-mirror .v { font-size: 26px; color: #e6e9ed; }
.demo-mirror .v.dev { color: #f0c36a; }
.demo-mirror .v small { font-size: 13px; color: #9aa3ad; margin-left: 3px; }
.demo-mirror .sp { font-size: 11px; color: #9aa3ad; }
.demo-mirror .sp b { font-size: 15px; color: #e6e9ed; font-weight: 400; margin-left: 4px; }
.demo-mirror svg { display: block; width: 100%; height: 25px; margin-top: 4px; overflow: visible; }
.demo-mirror .lim { display: flex; justify-content: space-between; align-items: center; margin-top: 5px; font-size: 11px; color: #9aa3ad; }
.demo-mirror .lim b { color: #d7dbe0; font-weight: 400; }
.demo-mirror .lamp { font-size: 10px; font-weight: 600; letter-spacing: .8px; color: #5d646d; border: 1px solid #3a3f47; border-radius: 3px; padding: 1px 6px; }
.demo-mirror .lamp.on { color: #f0c36a; background: #2b2310; border-color: #8a6a1f; }
.demo-mirror .state { margin-top: 6px; font-size: 11px; color: #9aa3ad; }
.demo-mirror .state b { color: #f0c36a; font-weight: 600; }
.demo-mirror.alarm { border-color: #c0392b; }
.demo-mirror.alarm .v { color: #ff6b5e; }
.demo-banner { position: absolute; left: 14px; top: 44px; max-width: 430px; background: rgba(30, 10, 10, .9); border: 1px solid #7a2a22;
  border-left: 4px solid #e74c3c; padding: 9px 14px; font: 13px 'Segoe UI', Arial, sans-serif; color: #f1d2ce; z-index: 5; pointer-events: none; display: none; }
.demo-banner .t { color: #ff6b5e; font-weight: 700; letter-spacing: 2px; font-size: 12px; }
.demo-banner .s { margin-top: 3px; color: #f4e6e4; }
.demo-pulse { position: absolute; inset: 0; pointer-events: none; z-index: 4; opacity: 0; transition: opacity 1.5s;
  box-shadow: inset 0 0 160px 40px rgba(220, 40, 30, .55); }
.demo-pulse.on { opacity: 1; animation: demoPulse 2s ease-in-out infinite; }
@keyframes demoPulse { 0%, 100% { opacity: .15; } 50% { opacity: .55; } }
@media (prefers-reduced-motion: reduce) { .demo-pulse.on { animation: none; opacity: .3; } }
.demo-off .demo-mirror, .demo-off .demo-banner, .demo-off .demo-pulse { display: none !important; }
`;
  const style = document.createElement('style');
  style.textContent = css;
  document.head.appendChild(style);

  const stage = document.getElementById('stage') || document.body;
  const pulse = document.createElement('div');
  pulse.className = 'demo-pulse';
  const banner = document.createElement('div');
  banner.className = 'demo-banner';
  banner.innerHTML = '<div class="t" id="demoBannerTitle">HIGH ALARM</div><div class="s" id="demoBannerText"></div>';
  const mirror = document.createElement('div');
  mirror.className = 'demo-mirror';
  // TIC-101's bar, as on the dashboard's faceplate: 64 to 80 °C, the band shaded, PV a fill, SP a
  // line, the High limit dashed
  const BW = 212, BH = 12, LO = 64, HI = 80;
  const bx = (v) => Math.max(0, Math.min(BW, (v - LO) / (HI - LO) * BW)).toFixed(1);
  let scale = '';
  for (let v = LO; v <= HI; v += 4) {
    scale += '<line x1="' + bx(v) + '" y1="' + BH + '" x2="' + bx(v) + '" y2="' + (BH + 3) + '" stroke="#5d646d"/>'
      + '<text x="' + Math.min(BW - 5, Math.max(5, +bx(v))) + '" y="' + (BH + 12) + '" fill="#8b939c" font-size="9" text-anchor="middle">' + v + '</text>';
  }
  mirror.innerHTML = '<div class="h"><b>Plant Mirror</b><span class="chip" id="demoMode">MAN: PLAYER</span></div>'
    + '<div class="what" id="demoWhat">TIC-101 · LEAD SMELTER · Z3</div>'
    + '<div class="row"><div class="v" id="demoV"><span id="demoVal">--</span><small>°C</small></div><div class="sp">SP<b id="demoSp">--</b></div></div>'
    + '<svg viewBox="0 0 ' + BW + ' ' + (BH + 13) + '"><rect x="0" y="0" width="' + BW + '" height="' + BH + '" fill="#15171b" stroke="#2e333a"/>'
    + '<rect id="demoBand" y="0" height="' + BH + '" fill="#8b939c" opacity=".22"/>'
    + '<rect id="demoFill" x="0" y="' + BH * 0.3 + '" height="' + BH * 0.4 + '"/>'
    + '<line x1="' + bx(76) + '" y1="0" x2="' + bx(76) + '" y2="' + BH + '" stroke="#e5484d" stroke-width="1.2" stroke-dasharray="2 2"/>'
    + '<line id="demoSpLine" y1="-3" y2="' + (BH + 3) + '" stroke="#d7dbe0" stroke-width="2"/>' + scale + '</svg>'
    + '<div class="lim"><span id="demoOut">OUT -- · PID --</span><span class="lamp" id="demoWindup">WINDUP</span></div>'
    + '<div class="lim"><span id="demoIae">IAE -- · PID --</span><span id="demoTol">in tol --</span></div>'
    + '<div class="state" id="demoLineState">LINE --</div>';
  stage.appendChild(pulse);
  stage.appendChild(banner);
  stage.appendChild(mirror);

  // [Plant: On] on the bar, before [Quick Save]
  const mid = document.querySelector('.bar-mid');
  if (mid) {
    const b = document.createElement('button');
    b.className = 'bar-link';
    b.id = 'btnPlant';
    b.title = 'The plant over the game: the mirror panel, and the banner and red pulse during a High alarm';
    const save = document.getElementById('btnSave');
    mid.insertBefore(b, save || null);
    const label = () => { b.textContent = shown ? '[Plant: On]' : '[Plant: Off]'; document.body.classList.toggle('demo-off', !shown); };
    b.addEventListener('click', () => { shown = !shown; try { localStorage.setItem('hl.demoPlant', shown ? 'on' : 'off'); } catch (e) { /* not kept */ } label(); });
    label();
  }

  // This browser is the featured player (the dashboard's Featured Player panel)
  function claim() {
    fetch(BASE + 'demo/featured', { method: 'POST', credentials: 'same-origin', body: new URLSearchParams({ match }) }).catch(() => {});
  }
  claim();
  setInterval(claim, 30000);   // again now and then: another browser may have claimed it meanwhile

  const val = document.getElementById('demoVal');
  const vBox = document.getElementById('demoV');
  const spText = document.getElementById('demoSp');
  const mode = document.getElementById('demoMode');
  const what = document.getElementById('demoWhat');
  const band = document.getElementById('demoBand');
  const fill = document.getElementById('demoFill');
  const spLine = document.getElementById('demoSpLine');
  const outText = document.getElementById('demoOut');
  const windup = document.getElementById('demoWindup');
  const iaeText = document.getElementById('demoIae');
  const tolText = document.getElementById('demoTol');
  const lineState = document.getElementById('demoLineState');
  const bannerTitle = document.getElementById('demoBannerTitle');
  const bannerText = document.getElementById('demoBannerText');

  function draw(s) {
    if (!s || !s.on) {
      mirror.style.display = 'none';
      return;
    }
    mirror.style.display = '';
    const m = s.mirror;
    const a = s.alarm || {};
    // TIC-101: PV (amber outside the band), SP, the bar, OUT and the PID's figure, WINDUP, the scores
    const inBand = Math.abs(m.pv - m.sp) <= m.band;
    val.textContent = m.pv.toFixed(1);
    vBox.classList.toggle('dev', !inBand);
    spText.textContent = m.sp.toFixed(1);
    mode.textContent = m.mode;
    what.textContent = m.loop + ' · ' + String(m.name).toUpperCase() + ' · Z3';
    band.setAttribute('x', bx(m.sp - m.band));
    band.setAttribute('width', (bx(m.sp + m.band) - bx(m.sp - m.band)).toFixed(1));
    fill.setAttribute('width', bx(m.pv));
    fill.setAttribute('fill', inBand ? '#56b6c2' : '#f0c36a');
    spLine.setAttribute('x1', bx(m.sp));
    spLine.setAttribute('x2', bx(m.sp));
    outText.innerHTML = 'OUT <b>' + m.out.toFixed(0) + ' %</b> · PID <b>' + m.pid.toFixed(0) + ' %</b>';
    windup.classList.toggle('on', !!m.windup);
    const n = (v) => (v < 0 ? '--' : v.toFixed(0));
    iaeText.innerHTML = 'IAE <b>' + n(m.iae) + '</b> · PID <b>' + n(m.iaePid) + '</b>';
    tolText.innerHTML = 'in tol <b>' + n(m.inTol) + (m.inTol < 0 ? '' : ' %') + '</b>';
    const alarm = a.active && a.high;
    mirror.classList.toggle('alarm', !!alarm);
    // The line follows this player: running, tripped (Man Down, its own Medium alarm), waiting
    const down = !!m.manDown;
    lineState.innerHTML = 'LINE · ' + (down ? '<b>' : '') + String(m.line || '--').replace(/[<>&]/g, '') + (down ? '</b>' : '');
    // The banner and the pulse follow the real alarm (Ignition's alarm state), not the manual trip
    if (alarm) {
      const path = String(a.displayPath || 'Plant alarm');
      bannerTitle.textContent = String(a.priority || 'High').toUpperCase() + ' ALARM';
      bannerText.textContent = path
        + (/Lead Smelter/.test(path) ? ' · ' + m.pv.toFixed(1) + ' °C (limit ' + m.hi.toFixed(1) + ')' : '')
        + (/Windup/.test(path) ? ' · ' + m.windupZ3.toFixed(1) + ' °C (limit ' + m.hi.toFixed(1) + ')' : '')
        + (a.acked ? ' · acknowledged' : '');
      banner.style.display = 'block';
      pulse.classList.add('on');
    } else {
      banner.style.display = 'none';
      pulse.classList.remove('on');
    }
  }

  async function tick() {
    try {
      const r = await fetch(BASE + 'demo/state?match=' + match, { credentials: 'same-origin', cache: 'no-store' });
      if (r.ok) {
        draw(await r.json());
      }
    } catch (e) {
      /* the gateway restarting: the next second tries again */
    }
  }
  tick();
  setInterval(tick, 1000);
})();
