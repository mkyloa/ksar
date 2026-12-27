package io.github.mkyloa.ksar;

import android.os.Handler;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collection;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Minimal Home Assistant websocket client (RFC 6455 over a plain LAN socket, no libraries):
 * auth, subscribe_entities for a fixed set of entities, call_service, ping. Runs only between start() and stop().
 */
final class Ha {
    interface Listener {
        void onEntity(String id); // UI thread

        void onStatus(String status); // UI thread

        void onCallFailed(String id, String error); // UI thread; HA answered success=false
    }

    static final class Ent {
        volatile String state = "unavailable";
        volatile int brightness = -1; // 0..255, -1 = none
        volatile String unit = "";
        volatile String deviceClass = "";         // binary_sensor.*: door, window, motion…
        volatile double temperature = Double.NaN; // weather.*: outside; climate.*: the target
        volatile double current = Double.NaN;     // climate.*: the room's temperature now
        volatile double minT = 7, maxT = 35, stepT = 0.5; // climate.*: what the target may be set to
        volatile int position = -1;               // cover.*: 0 (closed) … 100 (open), -1 = can't be set
        volatile double volume = -1;              // media_player.*: 0..1, -1 = none
        volatile int kelvin = -1, minK = 2000, maxK = 6500; // light colour temperature, -1 = none (or not in white mode)
        volatile boolean ct;                      // the light can do colour temperature
        volatile int rgb = -1;                    // a light's colour (0xRRGGBB) while it's on, -1 = none
        volatile float hue = -1;                  // its hue in degrees while it's on, -1 = none
        volatile boolean colour;                  // the light can do colour
        volatile boolean dim = true;              // the light can be dimmed (false: it only goes on and off)
        volatile long changedAt; // when the state last changed (our clock)

        boolean on() {
            return "on".equals(state);
        }

        boolean available() {
            return !"unavailable".equals(state) && !"unknown".equals(state);
        }

        int pct() {
            return brightness < 0 ? -1 : Math.round(brightness / 2.55f);
        }
    }

    final Map<String, Ent> ents = new ConcurrentHashMap<>();
    private final String host;
    private final int port;
    private final boolean tls;
    private final String token;
    private final Collection<String> ids;
    private final Listener listener;
    private final Handler ui;
    private final ScheduledExecutorService tx = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "ha-tx"));
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final SecureRandom rnd = new SecureRandom();
    private volatile boolean running;
    private volatile Socket socket;
    private volatile OutputStream out;
    private Thread rx;

    Ha(String base, String token, Collection<String> ids, Listener listener, Handler ui) {
        URI u = URI.create(base);
        if (u.getHost() == null) throw new IllegalArgumentException("no host in " + base);
        this.host = u.getHost();
        this.tls = "https".equalsIgnoreCase(u.getScheme());
        this.port = u.getPort() > 0 ? u.getPort() : tls ? 443 : 80;
        this.token = token;
        this.ids = ids;
        this.listener = listener;
        this.ui = ui;
        for (String id : ids) ents.put(id, new Ent());
    }

    void start() {
        running = true;
        rx = new Thread(this::loop, "ha-rx");
        rx.setDaemon(true);
        rx.start();
        tx.scheduleWithFixedDelay(() -> {
            if (out != null) sendNow(obj("type", "ping"), true);
        }, 20, 20, TimeUnit.SECONDS);
    }

    void stop() {
        running = false;
        tx.shutdownNow();
        closeSocket();
    }

    /** @param about the entity the call is for, so a failure can be shown on its tile */
    void call(String domain, String service, JSONObject data, String about) {
        JSONObject m = obj("type", "call_service");
        try {
            m.put("domain", domain).put("service", service).put("service_data", data);
        } catch (Exception ignored) {
        }
        if (!tx.isShutdown()) tx.execute(() -> {
            int id = nextId.getAndIncrement();
            try {
                m.put("id", id);
            } catch (Exception ignored) {
            }
            if (pending.size() > 64) pending.clear();
            if (about != null) pending.put(id, about); // before sending: the result can come back at once
            if (sendNow(m, false) < 0) pending.remove(id);
        });
    }

    private final Map<Integer, String> pending = new ConcurrentHashMap<>();

    // ---- connection -----------------------------------------------------------------------------------------

    private void loop() {
        long backoff = 1000;
        while (running) {
            status("connecting…");
            try {
                session();
                backoff = 1000;
            } catch (Exception e) {
                // fall through to reconnect
            }
            closeSocket();
            if (!running) break;
            status("reconnecting…");
            try {
                Thread.sleep(backoff);
            } catch (InterruptedException e) {
                break;
            }
            backoff = Math.min(backoff * 2, 30000);
        }
    }

    private void session() throws IOException {
        Socket s = new Socket();
        socket = s;
        s.connect(new InetSocketAddress(host, port), 5000);
        if (tls) { // https: the same socket wrapped in TLS, with the certificate checked against the host name
            javax.net.ssl.SSLSocket t = (javax.net.ssl.SSLSocket) ((javax.net.ssl.SSLSocketFactory)
                    javax.net.ssl.SSLSocketFactory.getDefault()).createSocket(s, host, port, true);
            javax.net.ssl.SSLParameters sp = t.getSSLParameters();
            sp.setEndpointIdentificationAlgorithm("HTTPS");
            t.setSSLParameters(sp);
            t.setSoTimeout(10000);
            t.startHandshake();
            socket = s = t;
        }
        s.setSoTimeout(45000); // we ping every 20 s, so silence this long means the link is dead
        s.setTcpNoDelay(true);
        OutputStream o = s.getOutputStream();
        DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));

        byte[] key = new byte[16];
        rnd.nextBytes(key);
        String req = "GET /api/websocket HTTP/1.1\r\nHost: " + host + ":" + port
                + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: "
                + Base64.getEncoder().encodeToString(key) + "\r\nSec-WebSocket-Version: 13\r\n\r\n";
        o.write(req.getBytes(StandardCharsets.US_ASCII));
        o.flush();
        String head = readHead(in);
        if (!head.startsWith("HTTP/1.1 101")) throw new IOException("no upgrade: " + head);
        out = o;

        ByteArrayOutputStream msg = new ByteArrayOutputStream();
        while (running) {
            int b0, b1;
            b0 = in.readUnsignedByte();
            b1 = in.readUnsignedByte();
            int op = b0 & 0x0f;
            boolean fin = (b0 & 0x80) != 0;
            long len = b1 & 0x7f;
            if (len == 126) len = in.readUnsignedShort();
            else if (len == 127) len = in.readLong();
            if (len < 0 || len > 32L * 1024 * 1024) throw new IOException("frame too big");
            byte[] mask = null;
            if ((b1 & 0x80) != 0) {
                mask = new byte[4];
                in.readFully(mask);
            }
            byte[] p = new byte[(int) len];
            in.readFully(p);
            if (mask != null) for (int i = 0; i < p.length; i++) p[i] ^= mask[i & 3];
            switch (op) {
                case 0x8:
                    throw new IOException("closed by server");
                case 0x9:
                    frame(0xA, p);
                    break;
                case 0xA:
                    break;
                case 0x0:
                case 0x1:
                    msg.write(p);
                    if (fin) {
                        handle(new String(msg.toByteArray(), StandardCharsets.UTF_8));
                        msg.reset();
                    }
                    break;
                default:
                    break;
            }
        }
    }

    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c, state = 0;
        while (state < 4 && (c = in.read()) >= 0) {
            b.write(c);
            if (b.size() > 8192) throw new IOException("header too long");
            state = (c == '\r' && (state == 0 || state == 2)) || (c == '\n' && (state == 1 || state == 3)) ? state + 1 : 0;
        }
        return b.toString(StandardCharsets.US_ASCII.name());
    }

    private void closeSocket() {
        out = null;
        Socket s = socket;
        socket = null;
        if (s != null) try {
            s.close();
        } catch (IOException ignored) {
        }
    }

    private synchronized void frame(int op, byte[] payload) throws IOException {
        OutputStream o = out;
        if (o == null) throw new IOException("not connected");
        ByteArrayOutputStream f = new ByteArrayOutputStream(payload.length + 14);
        f.write(0x80 | op);
        int n = payload.length;
        if (n < 126) f.write(0x80 | n);
        else if (n < 65536) {
            f.write(0x80 | 126);
            f.write(n >>> 8);
            f.write(n & 0xff);
        } else {
            f.write(0x80 | 127);
            for (int i = 7; i >= 0; i--) f.write((int) ((long) n >>> (8 * i)) & 0xff);
        }
        byte[] mask = new byte[4];
        rnd.nextBytes(mask);
        f.write(mask, 0, 4);
        for (int i = 0; i < n; i++) f.write(payload[i] ^ mask[i & 3]);
        o.write(f.toByteArray());
        o.flush();
    }

    /**
     * Sends on the calling thread (rx or tx). withId adds the HA message id that every command except auth needs.
     *
     * @return the message id (0 without one), or -1 when it couldn't be sent
     */
    private int sendNow(JSONObject m, boolean withId) {
        if (out == null) return -1; // not connected (yet): leave the handshake alone
        try {
            int id = withId ? nextId.getAndIncrement() : 0;
            if (withId) m.put("id", id);
            frame(0x1, m.toString().getBytes(StandardCharsets.UTF_8));
            return id;
        } catch (Exception e) {
            closeSocket(); // rx notices and reconnects
            return -1;
        }
    }

    // ---- protocol ---------------------------------------------------------------------------------------------

    private void handle(String text) {
        JSONObject m;
        try {
            m = new JSONObject(text);
        } catch (Exception e) {
            return;
        }
        switch (m.optString("type")) {
            case "auth_required": {
                JSONObject a = obj("type", "auth");
                try {
                    a.put("access_token", token);
                } catch (Exception ignored) {
                }
                sendNow(a, false);
                break;
            }
            case "auth_invalid":
                running = false;
                status("token rejected");
                closeSocket();
                break;
            case "auth_ok": {
                status("connected");
                JSONObject sub = obj("type", "subscribe_entities");
                try {
                    sub.put("entity_ids", new JSONArray(ids));
                } catch (Exception ignored) {
                }
                sendNow(sub, true);
                break;
            }
            case "event":
                onEvent(m.optJSONObject("event"));
                break;
            case "result": {
                String about = pending.remove(m.optInt("id"));
                if (about != null && !m.optBoolean("success", true)) {
                    JSONObject err = m.optJSONObject("error");
                    String msg = err == null ? "failed" : err.optString("message", "failed");
                    ui.post(() -> {
                        if (running) listener.onCallFailed(about, msg);
                    });
                }
                break;
            }
            default:
                break;
        }
    }

    /** subscribe_entities compressed events: a = added (full), c = changed (+ add / - remove), r = removed. */
    private void onEvent(JSONObject ev) {
        if (ev == null) return;
        JSONObject a = ev.optJSONObject("a");
        if (a != null) for (Iterator<String> it = a.keys(); it.hasNext(); ) {
            String id = it.next();
            JSONObject e = a.optJSONObject(id);
            Ent ent = ent(id);
            if (e == null) continue;
            setState(ent, e.optString("s", "unavailable"));
            ent.brightness = -1;
            ent.unit = "";
            ent.temperature = ent.current = Double.NaN;
            ent.position = ent.kelvin = ent.rgb = -1;
            ent.volume = ent.hue = -1;
            ent.ct = ent.colour = false;
            ent.dim = true;
            JSONObject attrs = e.optJSONObject("a");
            if (attrs != null) attrs(ent, attrs);
            changed(id);
        }
        JSONObject c = ev.optJSONObject("c");
        if (c != null) for (Iterator<String> it = c.keys(); it.hasNext(); ) {
            String id = it.next();
            JSONObject d = c.optJSONObject(id);
            Ent ent = ent(id);
            if (d == null) continue;
            JSONObject plus = d.optJSONObject("+");
            if (plus != null) {
                if (plus.has("s")) setState(ent, plus.optString("s", ent.state));
                JSONObject attrs = plus.optJSONObject("a");
                if (attrs != null) attrs(ent, attrs);
            }
            JSONObject minus = d.optJSONObject("-");
            JSONArray gone = minus == null ? null : minus.optJSONArray("a");
            if (gone != null) for (int i = 0; i < gone.length(); i++)
                switch (gone.optString(i)) { // e.g. a light turning off loses its brightness and colour
                    case "brightness": ent.brightness = -1; break;
                    case "color_temp_kelvin": ent.kelvin = -1; break;
                    case "rgb_color": ent.rgb = -1; break;
                    case "hs_color": ent.hue = -1; break;
                    case "volume_level": ent.volume = -1; break;
                    case "current_position": ent.position = -1; break;
                    default: break;
                }
            changed(id);
        }
        JSONArray r = ev.optJSONArray("r");
        if (r != null) for (int i = 0; i < r.length(); i++) {
            String id = r.optString(i);
            Ent ent = ent(id);
            setState(ent, "unavailable");
            ent.brightness = -1;
            changed(id);
        }
    }

    private static void setState(Ent e, String s) {
        if (!s.equals(e.state)) e.changedAt = System.currentTimeMillis();
        e.state = s;
    }

    /** Only the attributes the tiles use; keys missing from a change event keep their value. */
    private static void attrs(Ent e, JSONObject a) {
        if (a.has("brightness")) e.brightness = a.isNull("brightness") ? -1 : a.optInt("brightness", -1);
        if (a.has("unit_of_measurement")) e.unit = a.optString("unit_of_measurement", "");
        if (a.has("device_class")) e.deviceClass = a.optString("device_class", "");
        if (a.has("temperature")) e.temperature = a.optDouble("temperature", Double.NaN);
        if (a.has("current_temperature")) e.current = a.optDouble("current_temperature", Double.NaN);
        if (a.has("min_temp")) e.minT = a.optDouble("min_temp", e.minT);
        if (a.has("max_temp")) e.maxT = a.optDouble("max_temp", e.maxT);
        if (a.has("target_temp_step")) e.stepT = a.optDouble("target_temp_step", e.stepT);
        if (a.has("current_position")) e.position = a.isNull("current_position") ? -1 : a.optInt("current_position", -1);
        if (a.has("volume_level")) e.volume = a.isNull("volume_level") ? -1 : a.optDouble("volume_level", -1);
        if (a.has("color_temp_kelvin")) e.kelvin = a.isNull("color_temp_kelvin") ? -1 : a.optInt("color_temp_kelvin", -1);
        if (a.has("rgb_color")) {
            JSONArray c = a.optJSONArray("rgb_color");
            e.rgb = c == null || c.length() < 3 ? -1 : (c.optInt(0) & 255) << 16 | (c.optInt(1) & 255) << 8 | c.optInt(2) & 255;
        }
        if (a.has("hs_color")) {
            JSONArray c = a.optJSONArray("hs_color");
            e.hue = c == null || c.length() < 2 ? -1 : (float) c.optDouble(0, -1);
        }
        if (a.has("min_color_temp_kelvin")) e.minK = a.optInt("min_color_temp_kelvin", e.minK);
        if (a.has("max_color_temp_kelvin")) e.maxK = a.optInt("max_color_temp_kelvin", e.maxK);
        if (a.has("supported_color_modes")) {
            JSONArray m = a.optJSONArray("supported_color_modes");
            boolean ct = false, colour = false, dim = m == null || m.length() == 0;
            for (int i = 0; m != null && i < m.length(); i++) {
                String mode = m.optString(i);
                ct |= "color_temp".equals(mode);
                colour |= mode.equals("hs") || mode.equals("xy") || mode.startsWith("rgb");
                dim |= !"onoff".equals(mode);
            }
            e.ct = ct;
            e.colour = colour;
            e.dim = dim;
        }
    }

    private Ent ent(String id) {
        Ent e = ents.get(id);
        if (e == null) {
            e = new Ent();
            ents.put(id, e);
        }
        return e;
    }

    private void changed(String id) {
        ui.post(() -> {
            if (running) listener.onEntity(id);
        });
    }

    private void status(String s) {
        ui.post(() -> listener.onStatus(s));
    }

    private static JSONObject obj(String k, String v) {
        JSONObject o = new JSONObject();
        try {
            o.put(k, v);
        } catch (Exception ignored) {
        }
        return o;
    }
}
