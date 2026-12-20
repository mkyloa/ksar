package io.github.mkyloa.ksar;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * A few read-only Jellyfin calls for the "continue watching" row, plus Quick Connect sign-in. Blocking: call it off the
 * UI thread. Nothing here changes what has been watched.
 */
final class Jellyfin {
    /** One tile: something half-watched, or the next episode of a show. */
    static final class Item {
        final String id, title, sub, image;
        final int pct; // how far in, 0 for "next up"

        Item(String id, String title, String sub, String image, int pct) {
            this.id = id;
            this.title = title;
            this.sub = sub;
            this.image = image;
            this.pct = pct;
        }
    }

    /** Thrown with a short message the row can show ("token rejected", "no answer"…). */
    static final class Failed extends Exception {
        final boolean auth;
        final int code; // the HTTP status, 0 when the server didn't answer

        Failed(String m, boolean auth) {
            this(m, auth, 0);
        }

        Failed(String m, boolean auth, int code) {
            super(m);
            this.auth = auth;
            this.code = code;
        }
    }

    private final String base, token, device;

    /** @param token null before signing in (only Quick Connect works then) */
    Jellyfin(String base, String token, String device) {
        String b = base.trim().replaceAll("/+$", "");
        this.base = b.matches("(?i)^https?://.*") ? b : "http://" + b;
        this.token = token;
        this.device = device;
    }

    String base() {
        return base;
    }

    /** Half-watched videos first (most recent first), then next episodes not already there; at most {@code max}. */
    List<Item> continueWatching(String user, int max, int imgW) throws Failed {
        List<Item> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String q = "userId=" + enc(user) + "&limit=" + max + "&enableImageTypes=Primary,Thumb,Backdrop&imageTypeLimit=1"
                + "&fields=ParentId&enableUserData=true";
        add(out, seen, get("/UserItems/Resume?" + q + "&mediaTypes=Video").optJSONArray("Items"), max, imgW);
        if (out.size() < max) try { // a show you finished an episode of: the next one
            add(out, seen, get("/Shows/NextUp?" + q + "&enableResumable=false&disableFirstEpisode=true").optJSONArray("Items"), max, imgW);
        } catch (Failed f) {
            if (f.auth) throw f; // otherwise the half-watched ones are still worth showing
        }
        return out;
    }

    /** Newest unwatched films and shows (a show's new episodes come as one tile), minus what's in {@code skip}. */
    List<Item> latest(String user, int max, int imgW, Set<String> skip) throws Failed {
        List<Item> out = new ArrayList<>();
        Set<String> seen = new HashSet<>(skip);
        add(out, seen, get("/Items/Latest?userId=" + enc(user) + "&limit=" + (max + skip.size())
                + "&includeItemTypes=Movie,Episode&isPlayed=false&groupItems=true"
                + "&enableImageTypes=Primary,Thumb,Backdrop&imageTypeLimit=1&enableUserData=true").optJSONArray("Items"), max, imgW);
        return out;
    }

    private void add(List<Item> out, Set<String> seen, JSONArray items, int max, int imgW) {
        if (items == null) return;
        for (int i = 0; i < items.length() && out.size() < max; i++) {
            JSONObject it = items.optJSONObject(i);
            String id = it == null ? "" : it.optString("Id", "");
            if (id.isEmpty() || !seen.add(id)) continue;
            String type = it.optString("Type", ""), name = it.optString("Name", "");
            String title, sub;
            if (type.equals("Episode")) {
                title = it.optString("SeriesName", name);
                int s = it.optInt("ParentIndexNumber", -1), e = it.optInt("IndexNumber", -1);
                sub = (s >= 0 && e >= 0 ? "s" + s + "e" + e + " · " : "") + name;
            } else if (type.equals("Series")) { // new episodes of a show, grouped
                title = name;
                JSONObject u = it.optJSONObject("UserData");
                int n = u == null ? 0 : u.optInt("UnplayedItemCount", 0);
                sub = n > 1 ? n + " new episodes" : n == 1 ? "a new episode" : "new episodes";
            } else {
                title = name;
                int y = it.optInt("ProductionYear", 0);
                sub = y > 0 ? String.valueOf(y) : "";
            }
            JSONObject ud = it.optJSONObject("UserData");
            int pct = ud == null ? 0 : (int) Math.round(ud.optDouble("PlayedPercentage", 0));
            long ticks = it.optLong("RunTimeTicks", 0), pos = ud == null ? 0 : ud.optLong("PlaybackPositionTicks", 0);
            if (ticks > 0 && pos > 0) {
                long left = Math.max(1, (ticks - pos) / 600_000_000L); // ticks are 100 ns
                sub = (sub.isEmpty() ? "" : sub + " · ") + (left >= 60 ? left / 60 + " h " + left % 60 + " min" : left + " min") + " left";
            } else if (type.equals("Episode")) sub = "next · " + sub;
            out.add(new Item(id, title.toLowerCase(Locale.ROOT), sub.toLowerCase(Locale.ROOT), image(it, imgW), Math.max(0, Math.min(100, pct))));
        }
    }

    /** A wide picture for a 16:9 tile: the item's own thumb, an episode still, the show's thumb, then a backdrop. */
    private String image(JSONObject it, int w) {
        String id = it.optString("Id");
        JSONObject tags = it.optJSONObject("ImageTags");
        if (tags != null && tags.has("Thumb")) return img(id, "Thumb", tags.optString("Thumb"), w);
        if ("Episode".equals(it.optString("Type")) && tags != null && tags.has("Primary"))
            return img(id, "Primary", tags.optString("Primary"), w);
        if (it.has("ParentThumbItemId") && it.has("ParentThumbImageTag"))
            return img(it.optString("ParentThumbItemId"), "Thumb", it.optString("ParentThumbImageTag"), w);
        if (it.has("SeriesId") && it.has("SeriesThumbImageTag"))
            return img(it.optString("SeriesId"), "Thumb", it.optString("SeriesThumbImageTag"), w);
        JSONArray bd = it.optJSONArray("BackdropImageTags");
        if (bd != null && bd.length() > 0) return img(id, "Backdrop/0", bd.optString(0), w);
        JSONArray pbd = it.optJSONArray("ParentBackdropImageTags");
        if (pbd != null && pbd.length() > 0 && it.has("ParentBackdropItemId"))
            return img(it.optString("ParentBackdropItemId"), "Backdrop/0", pbd.optString(0), w);
        return tags != null && tags.has("Primary") ? img(id, "Primary", tags.optString("Primary"), w) : "";
    }

    private String img(String id, String type, String tag, int w) {
        return base + "/Items/" + id + "/Images/" + type + "?maxWidth=" + w + "&quality=85" + (tag.isEmpty() ? "" : "&tag=" + enc(tag));
    }

    /** The signed-in user's id, for a token that belongs to a user (Quick Connect gives one). */
    String me() throws Failed {
        return get("/Users/Me").optString("Id", "");
    }

    /** Ends this sign-in on the server too, so the token stops working (Jellyfin › devices loses the entry). */
    void logout() throws Failed {
        send("POST", "/Sessions/Logout", null);
    }

    // ---- Quick Connect: the TV shows a code, you approve it in Jellyfin (web, or Erg's settings) -------------------

    /** @return {secret, code} */
    String[] quickConnectStart() throws Failed {
        JSONObject o;
        try {
            o = send("POST", "/QuickConnect/Initiate", null);
        } catch (Failed f) { // a server with Quick Connect turned off answers 401
            throw f.code == 401 || f.code == 403 ? new Failed("quick connect is off on the server", false, f.code)
                    : f.code == 0 ? new Failed("jellyfin didn't answer", false) : f;
        }
        String secret = o.optString("Secret", ""), code = o.optString("Code", "");
        if (secret.isEmpty() || code.isEmpty()) throw new Failed("quick connect is off on the server", false);
        return new String[]{secret, code};
    }

    /**
     * @return {token, user id, user name} once approved, or null while it's still waiting (or the network blinked)
     * @throws Failed when the code is gone (it ran out) or the sign-in itself fails
     */
    String[] quickConnectPoll(String secret) throws Failed {
        try {
            if (!get("/QuickConnect/Connect?secret=" + enc(secret)).optBoolean("Authenticated", false)) return null;
        } catch (Failed f) {
            if (f.code == 404 || f.code == 400) throw new Failed("the code ran out · try again", false, f.code);
            if (f.code == 0 || f.code >= 500) return null; // a passing hiccup: keep waiting
            throw f;
        }
        JSONObject r = send("POST", "/Users/AuthenticateWithQuickConnect", "{\"Secret\":" + JSONObject.quote(secret) + "}");
        JSONObject u = r.optJSONObject("User");
        String t = r.optString("AccessToken", "");
        if (t.isEmpty() || u == null) throw new Failed("sign-in failed", true);
        return new String[]{t, u.optString("Id", ""), u.optString("Name", "")};
    }

    // ---- http -------------------------------------------------------------------------------------------------

    private JSONObject get(String path) throws Failed {
        return send("GET", path, null);
    }

    private JSONObject send(String method, String path, String body) throws Failed {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(base + path).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(8000);
            c.setRequestMethod(method);
            c.setRequestProperty("Authorization", auth());
            c.setRequestProperty("Accept", "application/json");
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream o = c.getOutputStream()) {
                    o.write(body.getBytes(StandardCharsets.UTF_8));
                }
            } else if (method.equals("POST")) c.setFixedLengthStreamingMode(0);
            int code = c.getResponseCode();
            if (code == 401 || code == 403) throw new Failed("token rejected", true, code);
            if (code / 100 != 2) throw new Failed("http " + code, false, code);
            String s = read(c.getInputStream()).trim();
            // a few endpoints (/Items/Latest) answer with a bare list: it comes back as {"Items": [...]}
            return s.startsWith("{") ? new JSONObject(s) : s.startsWith("[") ? new JSONObject().put("Items", new JSONArray(s)) : new JSONObject();
        } catch (Failed f) {
            throw f;
        } catch (Exception e) {
            throw new Failed("no answer", false);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Fetches a picture as bytes (the caller decodes it at the tile's size). */
    byte[] bytes(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(4000);
            c.setReadTimeout(10000);
            c.setRequestProperty("Authorization", auth());
            if (c.getResponseCode() != 200) return null;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                for (int n; (n = in.read(buf)) > 0 && b.size() < 4 << 20; ) b.write(buf, 0, n);
                return b.toByteArray();
            }
        } finally {
            c.disconnect();
        }
    }

    private String auth() {
        return "MediaBrowser Client=\"ksar\", Device=\"Android TV\", DeviceId=\"" + device + "\", Version=\"0.1.0\""
                + (token == null ? "" : ", Token=\"" + token + "\"");
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static String read(InputStream in) throws java.io.IOException {
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = s.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }
}
