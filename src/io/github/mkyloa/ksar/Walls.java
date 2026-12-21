package io.github.mkyloa.ksar;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntConsumer;

/**
 * Wallpapers: where new ones are found (Wallhaven's search, and the dharmx/walls collection on GitHub) and the
 * collection kept on the TV, one original file per picture. Blocking calls: run them off the UI thread.
 */
final class Walls {
    static final String REPO = "dharmx/walls";
    static final long CAP = 64L << 20; // the largest picture taken, as for one picked from a file
    static final String[] TOPICS = {"nature", "mountains", "forest", "ocean", "space", "city", "architecture",
            "minimal", "abstract", "pixel art", "anime", "cars"};
    /** The only colours Wallhaven's search can be asked for; the greys are the last {@link #GREYS}. */
    private static final int[] COLORS = {0x660000, 0x990000, 0xcc0000, 0xcc3333, 0xea4c88, 0x993399, 0x663399, 0x333399,
            0x0066cc, 0x0099cc, 0x66cccc, 0x77cc33, 0x669900, 0x336600, 0x666600, 0x999900, 0xcccc33, 0xffff00, 0xffcc33,
            0xff9900, 0xff6600, 0xcc6633, 0x996633, 0x663300, 0x000000, 0x424153, 0x999999, 0xcccccc, 0xffffff};
    private static final int GREYS = 5;

    static String wallhaven = "https://wallhaven.cc", raw = "https://raw.githubusercontent.com", proxy = "https://images.weserv.nl";
    static int proxyFails; // in a row; after three the proxy is left alone until a folder is opened again

    /** Config "wallpaper_mock" (tools/mock_ha.py) sends every request to that one address instead. */
    static void hosts(String mock) {
        boolean m = mock != null && !mock.isEmpty();
        wallhaven = m ? mock : "https://wallhaven.cc";
        raw = m ? mock : "https://raw.githubusercontent.com";
        proxy = m ? mock : "https://images.weserv.nl";
    }

    /** One picture: found online ({@code thumb} and {@code full} are addresses), or in the collection ({@code file}). */
    static final class Item {
        final String name; // its file name in the collection
        final String thumb, full;
        final File file;
        final long bytes;
        final int w, h;

        Item(String name, String thumb, String full, File file, long bytes, int w, int h) {
            this.name = name;
            this.thumb = thumb;
            this.full = full;
            this.file = file;
            this.bytes = bytes;
            this.w = w;
            this.h = h;
        }

        /** "3840×2160 · 2.1 MB" */
        String label() {
            return (w > 0 && h > 0 ? w + "×" + h + " · " : "") + size(bytes);
        }
    }

    /** In the units Android's own storage settings use: 1 MB is a million bytes. */
    static String size(long bytes) {
        if (bytes < 999_500) return Math.round(bytes / 1000.0) + " KB";
        double mb = bytes / 1e6;
        return (mb >= 9.95 ? String.valueOf(Math.round(mb)) : String.format(Locale.ROOT, "%.1f", mb)) + " MB";
    }

    // ---- wallhaven ----------------------------------------------------------------------------------------------

    /** One page of a search. */
    static final class Page {
        final List<Item> items = new ArrayList<>();
        int last = 1;     // how many pages there are
        String seed = ""; // what keeps "random" in the same order from page to page
    }

    /** General and anime pictures, safe for work only (all it gives without a key), 16:9 and no smaller than the screen. */
    static String searchUrl(String base, String sorting, String query, String color, String seed, int page, int sw, int sh) {
        StringBuilder s = new StringBuilder(base).append("/api/v1/search?categories=110&purity=100&ratios=16x9&atleast=")
                .append(sw).append('x').append(sh).append("&sorting=").append(sorting);
        if (sorting.equals("toplist")) s.append("&topRange=1M");
        if (!query.isEmpty()) s.append("&q=").append(enc(query));
        if (!color.isEmpty()) s.append("&colors=").append(color);
        if (!seed.isEmpty()) s.append("&seed=").append(enc(seed));
        return s.append("&page=").append(page).toString();
    }

    static Page search(String sorting, String query, String color, String seed, int page, int sw, int sh) throws Exception {
        JSONObject o = new JSONObject(text(searchUrl(wallhaven, sorting, query, color, seed, page, sw, sh), "wallhaven"));
        Page p = new Page();
        JSONObject meta = o.optJSONObject("meta");
        if (meta != null) {
            p.last = Math.max(1, meta.optInt("last_page", 1));
            p.seed = meta.isNull("seed") ? "" : meta.optString("seed", "");
        }
        JSONArray data = o.optJSONArray("data");
        for (int i = 0; data != null && i < data.length(); i++) {
            JSONObject d = data.getJSONObject(i), t = d.optJSONObject("thumbs");
            String id = d.optString("id"), full = d.optString("path");
            if (id.isEmpty() || full.isEmpty() || t == null || d.optLong("file_size") > CAP) continue;
            p.items.add(new Item(whName(id, full), t.optString("small"), full, null, d.optLong("file_size"),
                    d.optInt("dimension_x"), d.optInt("dimension_y")));
        }
        return p;
    }

    /**
     * The closest of the colours Wallhaven can search by, as it wants it ("66cccc"). A colour with any colour to it
     * goes to the nearest hue, not to a grey: a theme's muted accent should find teal pictures, not grey ones.
     */
    static String nearestColor(int rgb) {
        float[] a = hsv(rgb);
        boolean grey = a[1] < 0.15f || a[2] < 0.12f;
        int best = COLORS[0];
        float least = Float.MAX_VALUE;
        for (int i = 0; i < COLORS.length; i++) {
            if (i >= COLORS.length - GREYS != grey) continue;
            float[] b = hsv(COLORS[i]);
            float turn = Math.abs(a[0] - b[0]), hue = grey ? 0 : Math.min(turn, 360 - turn) / 180f;
            float sat = grey ? 0 : a[1] - b[1], val = a[2] - b[2];
            float d = grey ? val * val : 10 * hue * hue + 0.3f * (sat * sat + val * val); // the hue first: its list is uneven in the rest
            if (d < least) {
                least = d;
                best = COLORS[i];
            }
        }
        return String.format(Locale.ROOT, "%06x", best);
    }

    /** Hue in degrees, then saturation and value from 0 to 1. */
    private static float[] hsv(int rgb) {
        float r = ((rgb >> 16) & 255) / 255f, g = ((rgb >> 8) & 255) / 255f, b = (rgb & 255) / 255f;
        float max = Math.max(r, Math.max(g, b)), span = max - Math.min(r, Math.min(g, b));
        float h = span == 0 ? 0 : max == r ? (g - b) / span % 6 : max == g ? (b - r) / span + 2 : (r - g) / span + 4;
        return new float[]{(h * 60 + 360) % 360, max == 0 ? 0 : span / max, max};
    }

    // ---- dharmx/walls -------------------------------------------------------------------------------------------

    static final class Folder {
        final String name;
        final List<Item> items = new ArrayList<>();

        Folder(String name) {
            this.name = name;
        }
    }

    /**
     * The collection's own list of everything in it (one file, kept for a day in {@code cache}) as folders, with only
     * the pictures that suit the screen.
     */
    static List<Folder> folders(File cache, int sw, int sh) throws Exception {
        if (!cache.exists() || System.currentTimeMillis() - cache.lastModified() > 86_400_000L) {
            try {
                download(raw + "/" + REPO + "/main/docs/manifest.json", cache, 8 << 20, 0, p -> {
                });
            } catch (Exception e) {
                if (!cache.exists()) throw new Exception("github " + e.getMessage()); // else: yesterday's list will do
            }
        }
        JSONObject o;
        try {
            o = new JSONObject(read(new FileInputStream(cache), 8 << 20));
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            cache.delete();
            throw new Exception("couldn't read the list of pictures");
        }
        Map<String, Folder> by = new LinkedHashMap<>();
        JSONArray cats = o.optJSONArray("categories"), files = o.optJSONArray("files");
        for (int i = 0; cats != null && i < cats.length(); i++) {
            String slug = cats.getJSONObject(i).optString("slug");
            if (!slug.isEmpty()) by.put(slug, new Folder(slug));
        }
        List<String> kinds = Arrays.asList("jpg", "jpeg", "png", "webp");
        for (int i = 0; files != null && i < files.length(); i++) {
            JSONObject f = files.getJSONObject(i);
            String path = f.optString("path"), cat = f.optString("category");
            int w = f.optInt("width"), h = f.optInt("height");
            if (path.isEmpty() || cat.isEmpty() || !"image".equals(f.optString("type")) || !kinds.contains(ext(path))
                    || !fits(w, h, sw, sh) || f.optLong("bytes") > CAP) continue;
            by.computeIfAbsent(cat, Folder::new).items.add(new Item(ghName(path), thumbUrl(path), rawUrl(path), null, f.optLong("bytes"), w, h));
        }
        List<Folder> out = new ArrayList<>();
        for (Folder f : by.values()) if (!f.items.isEmpty()) out.add(f);
        return out;
    }

    /** Landscape and no smaller than the screen (full HD is enough on a larger one); an unknown size is let through. */
    static boolean fits(int w, int h, int sw, int sh) {
        if (w <= 0 || h <= 0) return true;
        return w >= Math.min(sw, 1920) && h >= Math.min(sh, 1080) && w * 10 >= h * 13;
    }

    static String rawUrl(String path) {
        StringBuilder s = new StringBuilder(raw).append('/').append(REPO).append("/main");
        for (String part : path.split("/")) s.append('/').append(enc(part));
        return s.toString();
    }

    /** walls has no thumbnails of its own; like its gallery site, ask an image proxy for a small copy. */
    static String thumbUrl(String path) {
        return proxy + "/?url=" + enc(rawUrl(path).replaceFirst("^https?://", "")) + "&w=400&h=225&fit=cover&output=jpg";
    }

    // ---- the collection on the TV -------------------------------------------------------------------------------

    static String whName(String id, String url) {
        return "wh-" + id.replaceAll("[^A-Za-z0-9]", "") + "." + ext(url);
    }

    static String ghName(String path) {
        String file = path.substring(path.lastIndexOf('/') + 1);
        int dot = file.lastIndexOf('.');
        String stem = (dot > 0 ? file.substring(0, dot) : file).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        if (stem.length() > 40) stem = stem.substring(0, 40);
        return "gh-" + Integer.toHexString(path.hashCode()) + (stem.isEmpty() ? "" : "-" + stem) + "." + ext(path);
    }

    private static String ext(String path) {
        String e = path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        return e.matches("[a-z0-9]{2,5}") ? e : "jpg";
    }

    /** The collection's files, newest first. */
    static File[] files(File dir) {
        File[] fs = dir.listFiles(f -> f.isFile() && !f.getName().endsWith(".part"));
        if (fs == null) return new File[0];
        long[] at = new long[fs.length];
        Integer[] order = new Integer[fs.length];
        for (int i = 0; i < fs.length; i++) {
            at[i] = fs[i].lastModified();
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> at[a] != at[b] ? Long.compare(at[b], at[a]) : fs[a].getName().compareTo(fs[b].getName()));
        File[] out = new File[fs.length];
        for (int i = 0; i < fs.length; i++) out[i] = fs[order[i]];
        return out;
    }

    /** The same, with each picture's size (only its first bytes are read for that). */
    static List<Item> list(File dir) {
        List<Item> out = new ArrayList<>();
        for (File f : files(dir)) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), o);
            out.add(new Item(f.getName(), null, null, f, f.length(), o.outWidth, o.outHeight));
        }
        return out;
    }

    /** Moves a downloaded picture into the collection: a rename, not a second copy, when both are on the same disk. */
    static File install(File from, File dir, String name) throws Exception {
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File to = new File(dir, name);
        if (!from.renameTo(to)) {
            try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
                byte[] buf = new byte[32768];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            }
            //noinspection ResultOfMethodCallIgnored
            from.delete();
        }
        //noinspection ResultOfMethodCallIgnored
        to.setLastModified(System.currentTimeMillis());
        return to;
    }

    static void delete(File dir, String name) {
        //noinspection ResultOfMethodCallIgnored
        new File(dir, name).delete();
        //noinspection ResultOfMethodCallIgnored
        thumbFile(dir, name).delete();
    }

    private static File thumbFile(File dir, String name) {
        return new File(new File(dir, "thumbs"), name + ".jpg");
    }

    /**
     * A picture's thumbnail. One in the collection has a small JPEG beside it, made the first time it's asked for.
     * An online one comes from its address; for walls that is the image proxy, and if the proxy fails the original
     * is fetched into {@code found} and shrunk here.
     */
    static Bitmap thumb(Item it, File dir, File found, int w, int h) {
        try {
            if (it.file != null) {
                File t = thumbFile(dir, it.name);
                Bitmap b = t.exists() ? decode(read(t), w, h) : null;
                if (b != null) return b;
                b = cover(it.file, w, h);
                if (b == null) return null;
                //noinspection ResultOfMethodCallIgnored
                t.getParentFile().mkdirs();
                try (OutputStream out = new FileOutputStream(t)) {
                    b.compress(Bitmap.CompressFormat.JPEG, 85, out);
                }
                return b;
            }
            boolean walls = it.name.startsWith("gh-");
            Bitmap b = walls && proxyFails >= 3 ? null : picture(it.thumb, w, h);
            if (!walls) return b;
            if (b != null) {
                proxyFails = 0;
                return b;
            }
            proxyFails++;
            File f = new File(found, it.name);
            if (!f.exists()) download(it.full, f, CAP, it.bytes, p -> {
            });
            return cover(f, w, h);
        } catch (Throwable e) { // out of memory included: a thumbnail isn't worth more than an empty cell
            return null;
        }
    }

    /** The picture decoded no larger than it needs to be and centre-cropped to exactly w×h; null when it isn't one. */
    static Bitmap cover(File f, int w, int h) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        o.inSampleSize = 1;
        while (o.outWidth / (o.inSampleSize * 2) >= w && o.outHeight / (o.inSampleSize * 2) >= h) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap src = BitmapFactory.decodeFile(f.getPath(), o);
        if (src == null) return null;
        float k = Math.max(w / (float) src.getWidth(), h / (float) src.getHeight());
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
        Canvas cv = new Canvas(out);
        cv.translate((w - src.getWidth() * k) / 2f, (h - src.getHeight() * k) / 2f);
        cv.scale(k, k);
        cv.drawBitmap(src, 0, 0, new Paint(Paint.FILTER_BITMAP_FLAG));
        src.recycle();
        return out;
    }

    // ---- changing on its own ------------------------------------------------------------------------------------

    /** Whether it's time for another picture: "day" once per calendar day, "wake" when the TV has just woken. */
    static boolean due(String mode, long lastDay, long today, boolean woke) {
        return "day".equals(mode) ? today != lastDay : "wake".equals(mode) && woke;
    }

    /** Which of {@code count} pictures comes next: any but the current one; -1 when there's nothing to change to. */
    static int next(int count, int current, long seed) {
        boolean in = current >= 0 && current < count;
        int others = count - (in ? 1 : 0);
        if (others < 1) return -1;
        int i = (int) Math.floorMod(seed, (long) others);
        return in && i >= current ? i + 1 : i;
    }

    /** The day number where the TV is, for "once a day". */
    static long day(long now, long zoneOffset) {
        return Math.floorDiv(now + zoneOffset, 86_400_000L);
    }

    // ---- the net ------------------------------------------------------------------------------------------------

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", "ksar");
        return c;
    }

    private static String text(String url, String who) throws Exception {
        HttpURLConnection c = open(url);
        try {
            int code = c.getResponseCode();
            if (code == 429) throw new Exception(who + " is busy: try again in a minute");
            if (code != 200) throw new Exception(who + " answered " + code);
            return read(c.getInputStream(), 4 << 20);
        } finally {
            c.disconnect();
        }
    }

    /**
     * Downloads to {@code to} (through a .part file beside it), reporting whole percents; {@code expect} is the size
     * to go by when the server doesn't say. Anything over {@code cap} is refused.
     */
    static void download(String url, File to, long cap, long expect, IntConsumer pct) throws Exception {
        HttpURLConnection c = open(url);
        File part = new File(to.getPath() + "." + Long.toHexString(System.nanoTime()) + ".part");
        try {
            if (c.getResponseCode() != 200) throw new Exception("answered " + c.getResponseCode());
            long total = c.getContentLengthLong() > 0 ? c.getContentLengthLong() : expect, got = 0;
            if (total > cap) throw new Exception("that picture is too big");
            File dir = to.getParentFile();
            if (dir != null) //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            int last = -1;
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(part)) {
                byte[] buf = new byte[32768];
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                    if ((got += n) > cap) throw new Exception("that picture is too big");
                    int p = total > 0 ? (int) Math.min(100, got * 100 / total) : 0;
                    if (p != last) pct.accept(last = p);
                }
            }
            if (got == 0 || !part.renameTo(to)) throw new Exception("couldn't keep the download");
        } finally {
            c.disconnect();
            //noinspection ResultOfMethodCallIgnored
            part.delete();
        }
    }

    /** A small picture from the net, decoded to cover w×h; null when it can't be had. */
    private static Bitmap picture(String url, int w, int h) {
        try {
            HttpURLConnection c = open(url);
            try {
                if (c.getResponseCode() != 200) return null;
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[16384];
                    for (int n; (n = in.read(buf)) > 0 && bytes.size() <= 4 << 20; ) bytes.write(buf, 0, n);
                }
                return bytes.size() > 4 << 20 ? null : decode(bytes.toByteArray(), w, h);
            } finally {
                c.disconnect();
            }
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    private static Bitmap decode(byte[] data, int w, int h) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        o.inSampleSize = 1;
        while (o.outWidth / (o.inSampleSize * 2) >= w && o.outHeight / (o.inSampleSize * 2) >= h) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        o.inPreferredConfig = Bitmap.Config.RGB_565; // photographs: half the memory, no visible loss at this size
        return BitmapFactory.decodeByteArray(data, 0, data.length, o);
    }

    private static byte[] read(File f) throws java.io.IOException {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static String read(InputStream in, int cap) throws java.io.IOException {
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int n; (n = s.read(buf)) > 0 && out.size() <= cap; ) out.write(buf, 0, n);
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
