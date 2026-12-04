# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# TIC-101's process and PI, sized for a deathmatch: the Lead Smelter (two first-order lags after a
# transport delay, heated by damage-weighted fire) with the player in MANUAL and a PI twin in AUTO,
# as DemoLoop.java runs them. The reference round is the 9mm pistol's (the weapon every player
# spawns with: 17 rounds, a 1.5 s reload). A human model fires taps toward a guessed rate with a
# reaction delay, gets into fights that empty a magazine whatever the setpoint, and dies now and
# then (a deathmatch respawn is a few seconds); the setpoint steps every 45 s. Prints each
# candidate's numbers: a reload's dip, a burst's overshoot, and the player's and the twin's IAE and
# time in tolerance over 2 minutes.
#
#   python spike/demo/loop-tune.py
import random

DT = 0.05
T0, BAND, HI = 60.0, 2.0, 76.0
SHOT = 20.0          # %.s of heat per 9mm-equivalent round: 100 % is 5 rounds a second
TICK = 0.25          # the plant's tick: heat arrives in its steps


def simc(k, tau1, tau2, theta0):
    """Skogestad's half rule to a first-order-plus-dead-time model, then SIMC with tau_c = theta."""
    tau = tau2 + tau1 / 2.0
    theta = theta0 + tau1 / 2.0 + TICK / 2.0
    kc = tau / (k * 2 * theta)
    ti = min(tau, 8 * theta)
    return kc, ti, tau, theta


class Plant:
    def __init__(self, k, tau1, tau2, theta0, sp):
        self.k, self.tau1, self.tau2, self.theta0 = k, tau1, tau2, theta0
        self.x1 = self.x2 = (sp - T0) / k
        self.queue, self.pending = [], 0.0

    def pv(self):
        return T0 + self.k * self.x2

    def step(self, t, heat):
        self.pending += heat
        if abs(t / TICK - round(t / TICK)) < 1e-6:   # the plant's tick takes what came in
            if self.pending:
                self.queue.append((t + self.theta0, self.pending))
            self.pending = 0.0
        due = sum(h for (td, h) in self.queue if td <= t + 1e-9)
        self.queue = [(td, h) for (td, h) in self.queue if td > t + 1e-9]
        self.x1 += -self.x1 * DT / self.tau1 + due / self.tau1
        self.x2 += (self.x1 - self.x2) * DT / self.tau2


class Gun:
    def __init__(self, mag, reload):
        self.size, self.reload = mag, reload
        self.mag, self.left, self.acc = mag, 0.0, 0.0

    def fire(self, rps, can=True):
        if self.left > 0:
            self.left -= DT
            if self.left <= 0:
                self.mag = self.size
            return 0
        if not can:
            self.acc = 0
            return 0
        self.acc += max(0.0, rps) * DT
        n = 0
        while self.acc >= 1.0 and self.mag > 0:
            self.acc -= 1.0
            self.mag -= 1
            n += 1
        if self.mag == 0:
            self.left = self.reload
            self.acc = 0
        return n


def run(k, tau1, tau2, theta0, mag, reload, seed=3, secs=600.0):
    kc, ti, _, _ = simc(k, tau1, tau2, theta0)
    rnd = random.Random(seed)
    sp = 72.0
    pl, tw = Plant(k, tau1, tau2, theta0, sp), Plant(k, tau1, tau2, theta0, sp)
    pg, tg = Gun(mag, reload), Gun(mag, reload)
    integ = (sp - T0) / k
    seen = []
    burst_left = 0
    fight_at = rnd.uniform(20, 40)
    dead_until = -1.0
    next_death = rnd.uniform(60, 120)
    rows = []
    t = 0.0
    while t < secs:
        if t >= 45 and abs(t % 45) < DT / 2:
            sp = rnd.choice([v for v in (70.0, 71.0, 72.0, 73.0, 74.0) if abs(v - sp) >= 2])
        alive = t >= dead_until
        if t >= next_death:
            dead_until = t + 4.0   # fragged: a deathmatch respawn, and the walk back to the fight
            next_death = t + rnd.uniform(60, 120)
        # the player: a reaction delay of 0.4 s, taps toward a guessed rate
        seen.append(pl.pv())
        pv_seen = seen[-9] if len(seen) > 9 else seen[0]
        if t >= fight_at:   # a fight: 6 to 12 rounds as fast as the pistol goes, whatever the setpoint
            burst_left = rnd.randint(6, 12)
            fight_at = t + rnd.uniform(25, 55)
        if burst_left > 0:
            rps = 3.3
        else:
            rps = (sp - T0) / k / SHOT * (1 + rnd.gauss(0, 0.05)) + 0.5 * (sp - pv_seen)
            rps = min(3.3, max(0.0, rps))
        n = pg.fire(rps, alive)
        if burst_left > 0:
            burst_left = max(0, burst_left - n)
        pl.step(t, n * SHOT)
        # the twin: PI on its own furnace, the same magazine and reload, held while the player can't fire
        e = sp - tw.pv()
        u = min(200.0, max(0.0, kc * e + integ))
        if alive and tg.left <= 0 and 0 < kc * e + integ < 200:
            integ += kc * e * DT / ti
        nt = tg.fire(u / SHOT, alive)
        tw.step(t, nt * SHOT)
        rows.append((t, sp, pl.pv(), tw.pv()))
        t += DT
    return rows, kc, ti


def scores(rows, last=120.0):
    w = [r for r in rows if r[0] >= rows[-1][0] - last]
    iae_p = sum(abs(r[1] - r[2]) for r in w) * DT
    iae_t = sum(abs(r[1] - r[3]) for r in w) * DT
    tol_p = 100.0 * sum(1 for r in w if abs(r[1] - r[2]) <= BAND) / len(w)
    tol_t = 100.0 * sum(1 for r in w if abs(r[1] - r[3]) <= BAND) / len(w)
    return iae_p, iae_t, tol_p, tol_t


def dip(k, tau1, tau2, theta0, reload):
    """PV's fall over a reload at SP 72 (holding 1 round a second before it), and the time back in the band."""
    p = Plant(k, tau1, tau2, theta0, 72.0)
    t, low, back = 0.0, 99.0, None
    while t < 40:
        firing = t < 10 or t >= 10 + reload
        rate = (72 - T0) / k / SHOT
        if t >= 10 + reload:   # catching up: twice the rate until PV is back at SP
            rate *= 2 if p.pv() < 72 else 1
        n = 1 if firing and int((t + DT) * rate) > int(t * rate) else 0
        p.step(t, n * SHOT)
        if t > 10:
            low = min(low, p.pv())
            if back is None and t > 10 + reload and p.pv() >= 72 - BAND and low < 72 - BAND:
                back = t - 10
        t += DT
    return 72 - low, back


def burst(k, tau1, tau2, theta0, n, secs, shot=SHOT):
    """PV's peak after n rounds over secs (each worth shot), from SP 72 at 1 round a second."""
    p = Plant(k, tau1, tau2, theta0, 72.0)
    t, peak = 0.0, 0.0
    rate = (72 - T0) / k / SHOT
    while t < 25:
        heat = SHOT if int((t + DT) * rate) > int(t * rate) else 0
        if 5 <= t < 5 + secs:
            heat += shot if int((t - 5 + DT) * n / secs) > int((t - 5) * n / secs) else 0
        p.step(t, heat)
        peak = max(peak, p.pv())
        t += DT
    return peak - 72


if __name__ == "__main__":
    # 9mm pistol 8 damage, MP5 5, .357 40, shotgun 30 (a shell's pellets), crossbow 120
    for name, k, tau1, tau2, theta0 in (("built", 0.6, 2.0, 8.0, 0.5), ("faster", 0.6, 1.5, 6.0, 0.5), ("slower", 0.5, 2.5, 10.0, 0.5)):
        kc, ti, tau, theta = simc(k, tau1, tau2, theta0)
        print("%-7s K %.2f tau1 %.1f tau2 %.1f theta0 %.1f -> FOPDT tau %.2f theta %.2f; PI Kc %.2f %%/C Ti %.2f s"
              % (name, k, tau1, tau2, theta0, tau, theta, kc, ti))
        for wname, mag, reload in (("pistol", 17, 1.5), ("mp5", 50, 1.5), ("357", 6, 2.0)):
            d, back = dip(k, tau1, tau2, theta0, reload)
            print("        %-6s reload %.1f s: dip %.1f C (back in band %s s)" % (wname, reload, d, "%.1f" % back if back else "never left"))
        print("        pistol 3 rounds in 1 s +%.1f C; a magazine (17 in 5 s) +%.1f C; MP5 1 s burst (10) +%.1f C, 3 s (30) +%.1f C;"
              " .357 one shot +%.1f C, crossbow +%.1f C"
              % (burst(k, tau1, tau2, theta0, 3, 1.0), burst(k, tau1, tau2, theta0, 17, 5.0), burst(k, tau1, tau2, theta0, 10, 1.0, SHOT * 5 / 8),
                 burst(k, tau1, tau2, theta0, 30, 3.0, SHOT * 5 / 8), burst(k, tau1, tau2, theta0, 1, 0.1, SHOT * 40 / 8),
                 burst(k, tau1, tau2, theta0, 1, 0.1, SHOT * 120 / 8)))
        res = [scores(run(k, tau1, tau2, theta0, 17, 1.5, seed=s)[0]) for s in range(1, 9)]
        avg = [sum(r[i] for r in res) / len(res) for i in range(4)]
        print("        2 min, 8 runs, pistol: IAE player %.0f vs PID %.0f; in tolerance %.0f %% vs %.0f %%" % tuple(avg))
