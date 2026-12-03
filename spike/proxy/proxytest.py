# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# The module behind a real reverse proxy: nginx (halflife-test-nginx, host port 18123) in front of
# halflife-test-proxy (18122), on the network halflife-test-proxynet with two client containers
# (halflife-test-client1 .21, client2 .22). For each nginx variant, with the proxy trusted (Admin
# Settings, Trusted Proxies) and not: the address the gateway sees, forged X-Forwarded-For and
# X-Forwarded-Host, same-origin POSTs from the host on port 18123 and from a client on port 80, the
# WebSocket's handshake. Then, per client, with the proxy trusted and not: the play password's
# lockout, the sign-in lockout and the matches hosted per address. Prints a line per check.
#
# Setup (Git Bash, from the repository; MSYS_NO_PATHCONV=1 for the docker cp):
#   docker network create --subnet 172.31.251.0/24 halflife-test-proxynet
#   scripts/setup-ignition-container.sh halflife-test-proxy --port 18122 -y
#   docker network connect --ip 172.31.251.5 halflife-test-proxynet halflife-test-proxy
#   docker run -d --name halflife-test-nginx --network halflife-test-proxynet --ip 172.31.251.10 -p 18123:80 nginx:1.27.5-alpine
#   for i in 1 2; do docker run -d --name halflife-test-client$i --network halflife-test-proxynet \
#     --ip 172.31.251.2$i python:3.13-alpine sleep infinity; docker cp spike/proxy/pc.py halflife-test-client$i:/pc.py; done
# Usage: python spike/proxy/proxytest.py [VARIANT...] [--no-limits]   (the lockouts hold 5 minutes)
#        python spike/proxy/proxytest.py --set VARIANT trusted|not   (nginx and the setting only,
#        for the browser runs: spike/proxy/browser-runs.sh)
# Afterwards: docker rm -f halflife-test-nginx halflife-test-client1 halflife-test-client2 halflife-test-proxy;
# docker network rm halflife-test-proxynet
import json, os, re, secrets, subprocess, sys, tempfile, time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import pc  # noqa: E402

ADMIN_PW = "proxy-test-pw"
PLAY_PW = "play-proxy-123"
NGINX_IP, C1, C2 = "172.31.251.10", "172.31.251.21", "172.31.251.22"
HG = "http://127.0.0.1:18122/system/halflife/"        # the host, straight to the gateway
HN = "http://127.0.0.1:18123/system/halflife/"        # the host, through nginx
CN = "http://halflife-test-nginx/system/halflife/"    # a client container, through nginx (port 80)
CG = "http://halflife-test-proxy:8088/system/halflife/"  # a client container, straight to the gateway
ORIGIN_HG, ORIGIN_HN, ORIGIN_CN = "http://127.0.0.1:18122", "http://127.0.0.1:18123", "http://halflife-test-nginx"
VARIANTS = {
    "default": "",
    "xfh": "        proxy_set_header X-Forwarded-Host $host;",
    "host": "        proxy_set_header Host $host;",
    "http_host": "        proxy_set_header Host $http_host;",
    "host_xfh": "        proxy_set_header Host $host;\n        proxy_set_header X-Forwarded-Host $http_host;",
    "recommended": "        proxy_set_header Host $http_host;\n        proxy_set_header X-Forwarded-Host $http_host;",
}
# What reaches the gateway: Host as nginx's upstream name, the browser's host without its port
# ($host), or with it ($http_host); and the X-Forwarded-Host nginx sets, if any
HOST = {"default": "upstream", "xfh": "upstream", "host": "bare", "http_host": "full", "host_xfh": "bare", "recommended": "full"}
SETS_XFH = {"xfh", "host_xfh", "recommended"}
XFH_FULL = {"host_xfh", "recommended"}
results = []
fails = 0


def passes(variant, trusted, port80):
    """Whether a POST with the page's own Origin should pass the same-origin check."""
    h = HOST[variant]
    if h == "full" or h == "bare" and port80:
        return True
    # From the trusted proxy, its X-Forwarded-Host; a host without the port ($host) means the
    # default port (80), so a page on 18123 passes only where the port is kept ($http_host)
    return trusted and (variant in XFH_FULL or variant in SETS_XFH and port80)


def env():
    return dict(os.environ, MSYS_NO_PATHCONV="1")


def run(where, reqs):
    if where == "host":
        return [pc.one(r) for r in reqs]
    out = subprocess.run(["docker", "exec", where, "python", "-I", "/pc.py", json.dumps(reqs)],
                         capture_output=True, text=True, env=env())
    if out.returncode != 0:
        raise RuntimeError(out.stderr)
    return json.loads(out.stdout)


def req(where, m, u, h=None, d=None):
    return run(where, [{"m": m, "u": u, "h": h or {}, "d": d}])[0]


def record(variant, trust, what, got, want):
    global fails
    ok = want is None or got == want
    if not ok:
        fails += 1
    results.append((variant, trust, what, got, want, ok))
    print("%-4s %-11s %-7s %-62s %s%s" % ("ok" if ok else "FAIL", variant, trust, what, got,
                                         "" if want is None or ok else "  (expected %s)" % want), flush=True)


def nginx(variant):
    conf = open(os.path.join(HERE, "nginx.conf.in")).read().replace("VARIANT_LINES", VARIANTS[variant])
    path = os.path.join(tempfile.gettempdir(), "halflife-proxy-default.conf")
    open(path, "w", newline="\n").write(conf)
    subprocess.run(["docker", "cp", path, "halflife-test-nginx:/etc/nginx/conf.d/default.conf"], check=True, env=env())
    subprocess.run(["docker", "exec", "halflife-test-nginx", "nginx", "-s", "reload"], check=True, capture_output=True, env=env())
    time.sleep(1.5)


# The admin, straight to the gateway: the master password set with the setup code, or logged in
logs = subprocess.run(["docker", "logs", "halflife-test-proxy"], capture_output=True, text=True, env=env())
codes = re.findall(r"setup code for the master password[^:]*: ([A-Z0-9-]+)", logs.stdout + logs.stderr)
r = req("host", "POST", HG + "admin/setup", d="code=%s&password=%s" % (codes[-1] if codes else "", ADMIN_PW))
if "hladmin" not in r["c"]:
    r = req("host", "POST", HG + "admin/login", d="password=" + ADMIN_PW)
ADMIN = r["c"]["hladmin"]
AC = {"Cookie": "hladmin=" + ADMIN}
st = json.loads(req("host", "GET", HG + "admin/state", AC)["b"])


def settings(proxies, required):
    r = req("host", "POST", HG + "admin/settings", AC, "storeMb=%s&totalMb=%s&savesKeptDays=%s&playRequired=%s&playPassword=%s&trustedProxies=%s"
            % (st["storeMb"], st["totalMb"], st["savesKeptDays"], "true" if required else "false", PLAY_PW if required else "", proxies))
    assert r["s"] == 200, r


def trust(on, required=False):
    settings(NGINX_IP if on else "", required)


def you(where, base, extra=None):
    r = req(where, "GET", base + "admin/state", dict(AC, **(extra or {})))
    j = json.loads(r["b"])
    return j["you"] + (" via " + j["via"] if j["via"] else "")


def browser():
    return secrets.token_hex(16)


def create(where, base, origin, pid, name, admin=False):
    """mp/create as this browser; waits out the server's first start. (status, id or error)"""
    cookie = "hlplayer=" + pid + ("; hladmin=" + ADMIN if admin else "")
    body = "map=crossfire&timeLimit=10&name=%s%s" % (name, "&persistent=1" if admin else "")
    for _ in range(90):
        r = req(where, "POST", base + "mp/create", {"Cookie": cookie, "Origin": origin}, body)
        if r["s"] == 409 and "getting ready" in r["b"]:
            time.sleep(2)
            continue
        j = json.loads(r["b"] or "{}")
        return r["s"], j.get("id") or j.get("error", "")
    return 0, "timed out"


def end(mid):
    req("host", "POST", HG + "mp/end", {"Cookie": "hlplayer=%s; hladmin=%s" % (browser(), ADMIN)}, "id=" + mid)


if len(sys.argv) == 4 and sys.argv[1] == "--set":   # for the browser runs
    nginx(sys.argv[2])
    trust(sys.argv[3] == "trusted")
    print("nginx %s, proxy %s" % (sys.argv[2], sys.argv[3]))
    sys.exit(0)

# A match kept running for the tickets (the admin's, straight to the gateway)
s, MATCH = create("host", HG, ORIGIN_HG, browser(), "Proxy", admin=True)
assert s == 200, (s, MATCH)
print("match", MATCH, flush=True)

only = [a for a in sys.argv[1:] if not a.startswith("--")] or list(VARIANTS)
for variant in only:
    nginx(variant)
    for on in (False, True):
        t = "trusted" if on else "not"
        trust(on)
        record(variant, t, "start page through nginx", req("host", "GET", HN)["s"], 200)
        # The address the gateway sees (Admin Settings shows it)
        record(variant, t, "address: client1 via nginx", you("halflife-test-client1", CN), C1 + " via " + NGINX_IP if on else NGINX_IP)
        record(variant, t, "address: client1 via nginx, XFF 203.0.113.9 forged",
               you("halflife-test-client1", CN, {"X-Forwarded-For": "203.0.113.9"}), C1 + " via " + NGINX_IP if on else NGINX_IP)
        record(variant, t, "address: client1 straight, XFF forged", you("halflife-test-client1", CG, {"X-Forwarded-For": "203.0.113.9"}), C1)
        record(variant, t, "address: the host via nginx", you("host", HN), None)
        # Same-origin POSTs: the page's origin is where the browser addressed nginx
        pid = browser()
        ck = {"Cookie": "hlplayer=" + pid}
        ok_hn, ok_cn = passes(variant, on, False), passes(variant, on, True)
        record(variant, t, "POST player/signout, Origin 127.0.0.1:18123",
               req("host", "POST", HN + "player/signout", dict(ck, Origin=ORIGIN_HN), "")["s"], 200 if ok_hn else 403)
        record(variant, t, "POST mp/ticket, Origin 127.0.0.1:18123 (404: passed)",
               req("host", "POST", HN + "mp/ticket", dict(ck, Origin=ORIGIN_HN), "id=none&name=Px")["s"], 404 if ok_hn else 403)
        record(variant, t, "POST mp/ticket, client1 on port 80, Origin halflife-test-nginx",
               req("halflife-test-client1", "POST", CN + "mp/ticket", dict(ck, Origin=ORIGIN_CN), "id=none&name=Px")["s"], 404 if ok_cn else 403)
        record(variant, t, "POST player/signout, Origin evil.example", req("host", "POST", HN + "player/signout",
               dict(ck, Origin="http://evil.example"), "")["s"], 403)
        # Another port on the same host is another site: refused even from the trusted proxy
        record(variant, t, "POST player/signout, Origin 127.0.0.1:18124 (another port)",
               req("host", "POST", HN + "player/signout", dict(ck, Origin="http://127.0.0.1:18124"), "")["s"], 403)
        record(variant, t, "POST mp/ticket, client1, Origin halflife-test-nginx:8443",
               req("halflife-test-client1", "POST", CN + "mp/ticket", dict(ck, Origin="http://halflife-test-nginx:8443"),
                   "id=none&name=Px")["s"], 403)
        # A client's own X-Forwarded-Host: nginx replaces it where it sets one; passed on otherwise,
        # and believed then from a trusted proxy (a browser can't send it cross-site: no CORS)
        record(variant, t, "POST mp/ticket, Origin evil + forged X-Forwarded-Host", req("host", "POST", HN + "mp/ticket",
               dict(ck, **{"Origin": "http://evil.example", "X-Forwarded-Host": "evil.example"}), "id=none&name=Px")["s"],
               None if on and variant not in SETS_XFH else 403)
        # The WebSocket, through nginx, with a ticket the page would get
        tk = req("host", "POST", HN + "mp/ticket", dict(ck, Origin=ORIGIN_HN), "id=%s&name=Px" % MATCH)
        ticket = json.loads(tk["b"]).get("ticket", "none") if tk["s"] == 200 else "none"
        record(variant, t, "WebSocket handshake through nginx (ticket %s)" % ("yes" if ticket != "none" else "no"),
               req("host", "WS", "ws://127.0.0.1:18123/system/halflife-ws?ticket=" + ticket, {"Origin": ORIGIN_HN})["s"],
               101 if ok_hn else None)
end(MATCH)

if "--no-limits" not in sys.argv:
    nginx("http_host")
    # The play password: five wrong guesses from client1 through nginx
    for on in (True, False):
        t = "trusted" if on else "not"
        trust(on, required=True)
        codes = [req("halflife-test-client1", "POST", CN + "auth", d="password=wrong-%d-guess" % i)["s"] for i in range(5)]
        record("play-lock", t, "client1: five wrong play passwords", ",".join(map(str, codes)), "401,401,401,401,401")
        record("play-lock", t, "client1: a sixth guess", req("halflife-test-client1", "POST", CN + "auth", d="password=sixth-guess")["s"], 429)
        record("play-lock", t, "client2 through nginx: the right password",
               req("halflife-test-client2", "POST", CN + "auth", d="password=" + PLAY_PW)["s"], 200 if on else 429)
        if on:   # client1 is locked out by its own address: a forged X-Forwarded-For doesn't help
            record("play-lock", t, "client1 straight, XFF forged: the right password",
                   req("halflife-test-client1", "POST", CG + "auth", {"X-Forwarded-For": "198.51.100.7"}, "password=" + PLAY_PW)["s"], 429)
            record("play-lock", t, "client1 via nginx, XFF forged: the right password",
                   req("halflife-test-client1", "POST", CN + "auth", {"X-Forwarded-For": "198.51.100.7"}, "password=" + PLAY_PW)["s"], 429)
    # Sign-ins: five name and password pairs that find nobody from client1 (each counted)
    for on in (True, False):
        t = "trusted" if on else "not"
        trust(on)
        tag = secrets.token_hex(3)
        codes = [req("halflife-test-client1", "POST", CN + "player/signin", d="name=p%s%d&password=guess-%d-guess" % (tag, i, i))["s"]
                 for i in range(5)]
        record("signin-lock", t, "client1: five unknown sign-ins", ",".join(map(str, codes)), "200,200,200,200,200")
        record("signin-lock", t, "client1: a sixth", req("halflife-test-client1", "POST", CN + "player/signin",
               d="name=p%s9&password=guess-9-guess" % tag)["s"], 429)
        record("signin-lock", t, "client2 through nginx: a sign-in",
               req("halflife-test-client2", "POST", CN + "player/signin", d="name=q%s&password=client2-pass" % tag)["s"], 200 if on else 429)
    # Matches hosted per address (two), each from a browser of its own, through nginx
    for on in (True, False):
        t = "trusted" if on else "not"
        trust(on)
        made = []
        plan = [("halflife-test-client1", 200), ("halflife-test-client1" if on else "halflife-test-client2", 200),
                ("halflife-test-client1" if on else "halflife-test-client2", 409), ("halflife-test-client2", 200 if on else 409)]
        for i, (where, want) in enumerate(plan):
            s, what = create(where, CN, ORIGIN_CN, browser(), "Lim%d" % i)
            if s == 200:
                made.append(what)
            record("host-limit", t, "%s hosts a match (%d)" % (where[-7:], i + 1), s, want)
            if s != want:
                print("     ", what)
        for mid in made:
            end(mid)
        time.sleep(5)
    trust(False)

print("failed", fails)
sys.exit(1 if fails else 0)
