#!/usr/bin/env python3
"""A fake Home Assistant, Jellyfin and wallpaper sources for testing ksar in the emulator. Made-up devices, films
and pictures only.

Home Assistant: the config file, the websocket (auth, subscribe_entities, call_service, ping), /api/template and
/api/services. Jellyfin: Quick Connect (code 424242, approved on the second poll), continue watching, next up,
recently added and generated stills. Every service call is logged, and devices change state as asked.
Wallpapers (the config's "wallpaper_mock" points ksar's three hosts here): Wallhaven's search (3 pages of 24), the
walls collection's manifest and files, and the thumbnail proxy. All pictures are generated gradients.

  python3 tools/mock_ha.py build/calls.log          # listens on 127.0.0.1:8123; the emulator sees it as 10.0.2.2
  printf '{"ha":"http://10.0.2.2:8123","token":"test"}' > build/setup.json
  adb push build/setup.json /sdcard/Android/data/io.github.mkyloa.ksar/files/setup.json
  # ⚙ › jellyfin signs in with Quick Connect. Jellyfin's answers can be switched:
  curl -X POST localhost:8123/mock/empty               # or ok, fail (500), auth (401)
  curl -X POST localhost:8123/mock/proxy-off           # the thumbnail proxy answers 502 (proxy-on puts it back)

It accepts any token, so it only listens on this computer."""
import base64, colorsys, functools, hashlib, json, socket, struct, sys, threading, time, urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

LOG = open(sys.argv[1] if len(sys.argv) > 1 else "calls.log", "a", buffering=1)
CONFIG = {
    "theme": "gruvbox",
    "jellyfin": "http://10.0.2.2:8123",
    "sleep": ["light.desk", "scene.night"],
    "rooms": [{"name": "living room", "lights": [
        {"id": "light.desk", "name": "ceiling"},
        {"id": "light.strip", "name": "tv strip"},
        {"id": "light.lamp", "name": "floor lamp"},
        {"id": "light.hall", "name": "hall"},
        {"id": "climate.living", "name": "heating"},
        {"id": "cover.blind", "name": "blinds"},
        {"id": "media_player.soundbar", "name": "soundbar"},
        {"id": "lock.front", "name": "front door"},
        {"id": "binary_sensor.balcony", "name": "balcony"}]}],
    "status": [{"id": "sensor.temp", "name": "inside"}, {"id": "weather.home", "name": "out"}],
    "wallpaper_mock": "http://10.0.2.2:8123",  # a test-only key: Wallhaven, GitHub and the thumbnail proxy are here
    "wallpaper_topics": ["studio ghibli"],
}
STATES = {
    "light.desk": {"s": "on", "a": {"brightness": 153, "color_temp_kelvin": 3000, "min_color_temp_kelvin": 2200,
                                    "max_color_temp_kelvin": 6500, "supported_color_modes": ["color_temp"]}},
    "light.strip": {"s": "on", "a": {"brightness": 200, "rgb_color": [80, 120, 255], "supported_color_modes": ["rgb"]}},
    # whites and colours both; and one that only goes on and off
    "light.lamp": {"s": "off", "a": {"min_color_temp_kelvin": 2000, "max_color_temp_kelvin": 6500,
                                     "supported_color_modes": ["color_temp", "hs"]}},
    "light.hall": {"s": "on", "a": {"supported_color_modes": ["onoff"]}},
    "climate.living": {"s": "heat", "a": {"temperature": 21.5, "current_temperature": 20.3, "min_temp": 7,
                                          "max_temp": 30, "target_temp_step": 0.5}},
    "cover.blind": {"s": "open", "a": {"current_position": 60}},
    "media_player.soundbar": {"s": "paused", "a": {"volume_level": 0.3}},
    "sensor.temp": {"s": "20.3", "a": {"unit_of_measurement": "°C"}},
    "weather.home": {"s": "partlycloudy", "a": {"temperature": 3.4}},
    "scene.night": {"s": "2026-12-20T00:00:00", "a": {}},
    "lock.front": {"s": "locked", "a": {}},
    "binary_sensor.balcony": {"s": "on", "a": {"device_class": "door"}},
}
subs = []  # (sock, lock, sub id)
JF = {"mode": "ok", "polls": 0}  # ok | empty | fail | auth
WALL = {"proxy": True}
# the walls collection: folders of pictures; one too small, one portrait and one video, which ksar must leave out
WALLS = {"gruvbox": 6, "nord": 5, "minimal": 3}
import zlib


def grad(w, h, seed):
    import colorsys
    a = colorsys.hsv_to_rgb((seed * 0.17) % 1, 0.55, 0.85)
    b = colorsys.hsv_to_rgb((seed * 0.17 + 0.12) % 1, 0.75, 0.30)
    rows = []
    for y in range(h):
        row = bytearray(b"\0")
        for x in range(w):
            t = (x / w * 0.6 + y / h * 0.4)
            row += bytes(int(255 * (a[i] * (1 - t) + b[i] * t)) for i in range(3))
        rows.append(bytes(row))
    raw = b"".join(rows)
    def chunk(t, d): return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b"")


def png(w, h, rgb):
    raw = b"".join(b"\0" + bytes(rgb) * w for _ in range(h))
    def chunk(t, d): return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b"")


@functools.lru_cache(maxsize=64)
def wallpng(w, h, seed):
    """A picture quick enough to draw at 1920x1080: 48 columns of colour that fade downwards, and a lighter band."""
    import colorsys
    a = colorsys.hsv_to_rgb((seed * 0.137) % 1, 0.6, 0.9)
    b = colorsys.hsv_to_rgb((seed * 0.137 + 0.15) % 1, 0.8, 0.25)
    cols, rows = 48, []
    for y in range(h):
        band = 0.25 if (y * 9 // h) == seed % 9 else 0
        row = bytearray(b"\0")
        for c in range(cols):
            t = min(1.0, c / cols * 0.6 + y / h * 0.4)
            px = bytes(min(255, int(255 * (a[i] * (1 - t) + b[i] * t + band))) for i in range(3))
            row += px * (w // cols + (1 if c < w % cols else 0))
        rows.append(bytes(row))
    def chunk(t, d): return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(b"".join(rows), 1)) + chunk(b"IEND", b"")


def seed_of(name):
    return int(hashlib.md5(name.encode()).hexdigest()[:6], 16)


def manifest():
    files = []
    for cat, n in WALLS.items():
        for i in range(n):
            files.append({"category": cat, "name": f"{cat} {i + 1}.png", "path": f"{cat}/{cat} {i + 1}.png", "ext": "png",
                          "type": "image", "bytes": 60000, "alt": f"{cat} {i + 1}", "width": 1920, "height": 1080})
    files += [{"category": "minimal", "name": "small.png", "path": "minimal/small.png", "ext": "png", "type": "image",
               "bytes": 9000, "width": 1280, "height": 720},
              {"category": "minimal", "name": "tall.png", "path": "minimal/tall.png", "ext": "png", "type": "image",
               "bytes": 9000, "width": 2160, "height": 3840},
              {"category": "minimal", "name": "clip.mp4", "path": "minimal/clip.mp4", "ext": "mp4", "type": "video", "bytes": 9000}]
    cats = [{"slug": c, "label": c.title(), "count": n, "cover": f"{c}/{c} 1.png"} for c, n in WALLS.items()]
    return {"generatedAt": "2026-12-21T00:00:00.000Z", "categories": cats, "files": files}


def item(i, typ, name, pct=0, thumb=True, **kw):
    it = {"Id": "%032x" % i, "Type": typ, "Name": name, "RunTimeTicks": 6 * 10**8 * 90,
          "UserData": {"PlayedPercentage": pct, "PlaybackPositionTicks": int(6 * 10**8 * 90 * pct / 100)},
          "ImageTags": {"Thumb": "t%d" % i} if thumb else {}, "BackdropImageTags": []}
    it.update(kw)
    return it


LATEST = [dict(item(5, "Series", "Cosmos Laundromat", 0), UserData={"UnplayedItemCount": 3}),
          item(6, "Movie", "Spring", 0, ProductionYear=2019),
          item(7, "Movie", "Agent 327", 0, ProductionYear=2017),
          item(8, "Movie", "Caminandes", 0, ProductionYear=2013)]
RESUME = [item(1, "Movie", "Tears of Steel", 35, ProductionYear=2012),
          item(2, "Episode", "The Wanderer", 70, thumb=False, SeriesName="Sintel Stories", ParentIndexNumber=1, IndexNumber=3,
               ImageTags={"Primary": "p2"}),
          item(3, "Movie", "Big Buck Bunny", 15, ProductionYear=2008)]
NEXTUP = [dict(item(4, "Episode", "The Gate", 0, thumb=False, SeriesName="Sintel Stories", ParentIndexNumber=1, IndexNumber=4,
                    ParentThumbItemId="%032x" % 9, ParentThumbImageTag="pt"), UserData={"PlayedPercentage": 0, "PlaybackPositionTicks": 0})]


def log(*a):
    LOG.write(time.strftime("%H:%M:%S ") + " ".join(str(x) for x in a) + "\n")


def send(sock, lock, obj):
    data = json.dumps(obj).encode()
    n = len(data)
    head = bytes([0x81]) + (bytes([n]) if n < 126 else bytes([126]) + struct.pack(">H", n) if n < 65536 else bytes([127]) + struct.pack(">Q", n))
    with lock:
        sock.sendall(head + data)


def recv(sock):
    def exact(k):
        b = b""
        while len(b) < k:
            c = sock.recv(k - len(b))
            if not c:
                raise EOFError
            b += c
        return b
    b0, b1 = exact(2)
    n = b1 & 0x7f
    if n == 126: n = struct.unpack(">H", exact(2))[0]
    elif n == 127: n = struct.unpack(">Q", exact(8))[0]
    mask = exact(4) if b1 & 0x80 else b"\0\0\0\0"
    p = bytes(x ^ mask[i % 4] for i, x in enumerate(exact(n)))
    return b0 & 0x0f, p


def change(eid, s=None, **attrs):
    st = STATES[eid]
    plus = {}
    if s is not None:
        st["s"] = s
        plus["s"] = s
    if attrs:
        st["a"].update(attrs)
        plus["a"] = attrs
    for sock, lock, sid in list(subs):
        try:
            send(sock, lock, {"id": sid, "type": "event", "event": {"c": {eid: {"+": plus}}}})
        except Exception:
            pass


def service(domain, svc, data):
    log("CALL", domain, svc, json.dumps(data))
    eid = data.get("entity_id")
    if isinstance(eid, list):
        for e in eid: service(domain, svc, dict(data, entity_id=e))
        return
    if eid not in STATES: return
    st = STATES[eid]
    if domain == "light":
        if svc == "turn_off": change(eid, "off")
        elif svc == "toggle": change(eid, "off" if st["s"] == "on" else "on")
        else:
            a = {}
            if "brightness_pct" in data: a["brightness"] = round(data["brightness_pct"] * 2.55)
            if "color_temp_kelvin" in data:  # a white: no colour is reported, so ksar works it out from the kelvin
                a.update(color_temp_kelvin=data["color_temp_kelvin"], rgb_color=None, hs_color=None)
            if "rgb_color" in data: a["rgb_color"] = data["rgb_color"]
            if "hs_color" in data:
                h, s = data["hs_color"]
                a.update(hs_color=[h, s], color_temp_kelvin=None,
                         rgb_color=[round(c * 255) for c in colorsys.hsv_to_rgb(h / 360, s / 100, 1)])
            if st["s"] != "on" and "brightness" not in a and "onoff" not in st["a"].get("supported_color_modes", []):
                a["brightness"] = st["a"].get("brightness") or 255
            change(eid, "on", **a)
    elif domain == "climate":
        if svc == "set_temperature": change(eid, None, temperature=data["temperature"])
        else: change(eid, "off" if svc == "turn_off" else "heat")
    elif domain == "cover":
        if svc == "set_cover_position":
            p = data["position"]; change(eid, "closed" if p == 0 else "open", current_position=p)
        elif svc == "toggle":
            closed = st["s"] == "closed"; change(eid, "open" if closed else "closed", current_position=100 if closed else 0)
    elif domain == "media_player":
        if svc == "volume_set": change(eid, None, volume_level=data["volume_level"])
        elif svc == "media_play_pause": change(eid, "paused" if st["s"] == "playing" else "playing")
        elif svc == "turn_on": change(eid, "idle")
    elif domain == "lock":
        change(eid, "locked" if svc == "lock" else "unlocked")


class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def body(self):
        n = int(self.headers.get("Content-Length") or 0)
        return self.rfile.read(n) if n else b""

    def reply(self, code, data, ctype="application/json"):
        b = data if isinstance(data, bytes) else data.encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)
        return True

    def jf(self, method):
        path = self.path.split("?")[0]
        if not path.startswith(("/mock/", "/QuickConnect", "/Users", "/Sessions", "/Items", "/UserItems", "/Shows")):
            return None
        log("JF", method, self.path[:90], self.headers.get("Authorization", "")[-30:])
        if path.startswith("/mock/proxy-"):
            WALL["proxy"] = path.endswith("on")
            return self.reply(200, "{}")
        if path.startswith("/mock/"):
            JF["mode"] = path[6:]; JF["polls"] = 0
            return self.reply(200, "{}")
        if path == "/QuickConnect/Initiate": return self.reply(200, json.dumps({"Secret": "sec", "Code": "424242"}))
        if path == "/QuickConnect/Connect":
            JF["polls"] += 1
            return self.reply(200, json.dumps({"Authenticated": JF["polls"] >= 2}))
        if path == "/Users/AuthenticateWithQuickConnect":
            return self.reply(200, json.dumps({"AccessToken": "jtok", "User": {"Id": "u1", "Name": "Tester"}}))
        if path == "/Sessions/Logout": return self.reply(204, b"")
        if "/Images/" in path:
            return self.reply(200, grad(320, 180, int(path.split("/")[2][-1], 16)), "image/png")
        if JF["mode"] == "fail": return self.reply(500, "{}")
        if JF["mode"] == "auth" or "jtok" not in self.headers.get("Authorization", ""): return self.reply(401, "{}")
        if path == "/Users/Me": return self.reply(200, json.dumps({"Id": "u1"}))
        if path == "/UserItems/Resume": return self.reply(200, json.dumps({"Items": [] if JF["mode"] == "empty" else RESUME}))
        if path == "/Items/Latest":
            return self.reply(200, json.dumps([] if JF["mode"] == "empty" else LATEST))
        if path == "/Shows/NextUp": return self.reply(200, json.dumps({"Items": [] if JF["mode"] == "empty" else NEXTUP}))
        return self.reply(404, "{}")

    def walls(self):
        """Wallhaven's search, the walls collection on GitHub and the thumbnail proxy, all in one place."""
        u = urllib.parse.urlsplit(self.path)
        q = urllib.parse.parse_qs(u.query)
        me = "http://" + self.headers.get("Host", "10.0.2.2:8123")
        if u.path == "/api/v1/search":
            log("WALL", self.path)
            page = int(q.get("page", ["1"])[0])
            tag = hashlib.md5((q.get("q", [""])[0] + q.get("sorting", [""])[0] + q.get("colors", [""])[0]).encode()).hexdigest()[:4]
            data = [{"id": f"{tag}{page}{i:02d}", "path": f"{me}/full/{tag}{page}{i:02d}.png", "dimension_x": 1920, "dimension_y": 1080,
                     "resolution": "1920x1080", "file_size": 60000, "file_type": "image/png", "purity": "sfw",
                     "thumbs": {"small": f"{me}/th/{tag}{page}{i:02d}.png"}} for i in range(24 if page <= 3 else 0)]
            seed = "mockseed" if q.get("sorting") == ["random"] else None
            return self.reply(200, json.dumps({"data": data, "meta": {"current_page": page, "last_page": 3, "per_page": 24,
                                                                      "total": 72, "query": q.get("q", [None])[0], "seed": seed}}))
        if u.path.startswith("/full/"):
            log("WALL", self.path)
            return self.reply(200, wallpng(1920, 1080, seed_of(u.path[6:-4])), "image/png")
        if u.path.startswith("/th/"):
            return self.reply(200, wallpng(300, 168, seed_of(u.path[4:-4])), "image/png")
        if u.path == "/dharmx/walls/main/docs/manifest.json":
            log("WALL", self.path)
            return self.reply(200, json.dumps(manifest()))
        if u.path.startswith("/dharmx/walls/main/"):
            log("WALL", self.path)
            return self.reply(200, wallpng(1920, 1080, seed_of(urllib.parse.unquote(u.path[19:]))), "image/png")
        if u.path == "/" and "url" in q:  # the thumbnail proxy: ?url=<host>/dharmx/walls/main/<path>&w=400&h=225
            if not WALL["proxy"]: return self.reply(502, "{}")
            return self.reply(200, wallpng(400, 225, seed_of(q["url"][0].split("/main/", 1)[-1])), "image/png")
        return None

    def do_GET(self):
        if self.jf("GET"): return
        if self.walls(): return
        if self.path.startswith("/local/ksar/config.json"):
            return self.reply(200, json.dumps(CONFIG))
        if self.path == "/api/websocket":
            return self.ws()
        if self.path == "/api/":
            return self.reply(200, '{"message":"API running."}')
        self.reply(404, "{}")

    def do_POST(self):
        b = self.body()
        if self.path.split("?")[0] in ("/QuickConnect/Initiate", "/Users/AuthenticateWithQuickConnect", "/Sessions/Logout") or self.path.startswith("/mock/"):
            self.jf("POST"); return
        if self.path == "/api/template":
            return self.reply(200, "".join(f"{e}\ttest\t{e.split('.')[1]}\n" for e in STATES if not e.startswith("sensor")), "text/plain")
        if self.path.startswith("/api/services/"):
            _, _, _, d, s = self.path.split("/")
            service(d, s, json.loads(b or b"{}"))
            return self.reply(200, "[]")
        self.reply(404, "{}")

    def ws(self):
        key = self.headers["Sec-WebSocket-Key"]
        acc = base64.b64encode(hashlib.sha1((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode()).digest()).decode()
        self.wfile.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                          f"Sec-WebSocket-Accept: {acc}\r\n\r\n").encode())
        self.wfile.flush()
        sock, lock = self.connection, threading.Lock()
        send(sock, lock, {"type": "auth_required"})
        try:
            while True:
                op, p = recv(sock)
                if op == 8: break
                if op == 9: continue
                m = json.loads(p)
                t = m.get("type")
                if t == "auth":
                    send(sock, lock, {"type": "auth_ok"})
                elif t == "subscribe_entities":
                    sid = m["id"]
                    send(sock, lock, {"id": sid, "type": "result", "success": True})
                    ids = m.get("entity_ids") or list(STATES)
                    send(sock, lock, {"id": sid, "type": "event", "event": {"a": {e: STATES[e] for e in ids if e in STATES}}})
                    subs.append((sock, lock, sid))
                elif t == "call_service":
                    send(sock, lock, {"id": m["id"], "type": "result", "success": True})
                    service(m["domain"], m["service"], m.get("service_data") or {})
                elif t == "ping":
                    send(sock, lock, {"id": m["id"], "type": "pong"})
        except Exception:
            pass
        finally:
            subs[:] = [x for x in subs if x[0] is not sock]


ThreadingHTTPServer(("127.0.0.1", 8123), H).serve_forever()
