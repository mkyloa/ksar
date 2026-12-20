package io.github.mkyloa.ksar;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** The TV apps (LEANBACK_LAUNCHER activities), one entry per package, A–Z. */
final class Apps {
    static final class App {
        final String pkg;
        final String label;
        final ComponentName cn;

        App(String pkg, String label, ComponentName cn) {
            this.pkg = pkg;
            this.label = label;
            this.cn = cn;
        }
    }

    private Apps() {
    }

    /** TV apps; with {@code phone}, also apps that only have a phone launcher entry (sideloaded ones, mostly). */
    static List<App> query(PackageManager pm, String self, boolean phone) {
        List<App> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String[] categories = phone ? new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}
                : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER};
        for (String category : categories) {
            for (ResolveInfo ri : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(category), 0)) {
                ActivityInfo ai = ri.activityInfo;
                if (ai == null || ai.packageName.equals(self) || !seen.add(ai.packageName)) continue;
                CharSequence l = ri.loadLabel(pm);
                out.add(new App(ai.packageName, l == null ? ai.packageName : l.toString().trim(),
                        new ComponentName(ai.packageName, ai.name)));
            }
        }
        Collections.sort(out, (a, b) -> a.label.toLowerCase(Locale.ROOT).compareTo(b.label.toLowerCase(Locale.ROOT)));
        return out;
    }

    /** Same list as a cheap fingerprint, to skip re-rendering when nothing changed. */
    static String fingerprint(List<App> apps) {
        StringBuilder sb = new StringBuilder();
        for (App a : apps) sb.append(a.pkg).append('/').append(a.label).append(';');
        return sb.toString();
    }

    /** The app's TV banner, or null when it has none. */
    static Drawable banner(PackageManager pm, App a) {
        Drawable d = null;
        try {
            d = pm.getActivityInfo(a.cn, 0).loadBanner(pm);
        } catch (Exception ignored) {
        }
        if (d == null) {
            try {
                d = pm.getApplicationBanner(a.pkg);
            } catch (Exception ignored) {
            }
        }
        return d;
    }

    /**
     * {@code d} over the whole tile, centre-cropped. Art with see-through parts keeps them, so the tile's own colour
     * shows behind a logo; fully opaque art is stored as RGB_565 (half the memory).
     */
    static Bitmap tileBitmap(Drawable d, int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        int iw = d.getIntrinsicWidth(), ih = d.getIntrinsicHeight();
        if (iw > 0 && ih > 0) {
            float k = Math.max(w / (float) iw, h / (float) ih);
            int dw = Math.round(iw * k), dh = Math.round(ih * k);
            d.setBounds((w - dw) / 2, (h - dh) / 2, (w - dw) / 2 + dw, (h - dh) / 2 + dh);
        } else d.setBounds(0, 0, w, h);
        d.setFilterBitmap(true);
        d.draw(new Canvas(b));
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int p : px) if ((p >>> 24) < 250) return b;
        Bitmap o = b.copy(Bitmap.Config.RGB_565, false);
        if (o == null) return b;
        b.recycle();
        return o;
    }

    /** {@code d} fitted into a w×h see-through bitmap, keeping its shape. */
    static Bitmap fit(Drawable d, int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        int iw = d.getIntrinsicWidth(), ih = d.getIntrinsicHeight();
        if (iw > 0 && ih > 0) {
            float k = Math.min(w / (float) iw, h / (float) ih);
            int dw = Math.round(iw * k), dh = Math.round(ih * k);
            d.setBounds((w - dw) / 2, (h - dh) / 2, (w - dw) / 2 + dw, (h - dh) / 2 + dh);
        } else d.setBounds(0, 0, w, h);
        d.setFilterBitmap(true);
        d.draw(new Canvas(b));
        return b;
    }

    /** Small square icon: the app's own. */
    static Bitmap icon(PackageManager pm, App a, int size) {
        Drawable d;
        try {
            d = pm.getActivityIcon(a.cn);
        } catch (Exception e) {
            d = pm.getDefaultActivityIcon();
        }
        return fit(d, size, size);
    }

    private static boolean wide(Drawable d) {
        return d.getIntrinsicHeight() > 0 && d.getIntrinsicWidth() > d.getIntrinsicHeight() * 1.3f;
    }

    // ---- icon packs (the ADW / Nova format phone launchers use) ------------------------------------------------

    private static final String[] PACK_ACTIONS = {"org.adw.launcher.THEMES", "com.novalauncher.THEME", "com.gau.go.launcherex.theme"};
    /** TV package -> the phone package icon packs know it by. */
    private static final String[][] ALIASES = {
            {"com.google.android.youtube.tv", "com.google.android.youtube"},
            {"com.google.android.youtube.tvmusic", "com.google.android.apps.youtube.music"},
            {"com.google.android.youtube.tvkids", "com.google.android.apps.youtube.kids"},
            {"com.netflix.ninja", "com.netflix.mediaclient"},
            {"com.spotify.tv.android", "com.spotify.music"},
            {"com.amazon.amazonvideo.livingroom", "com.amazon.avod.thirdpartyclient"},
            {"org.jellyfin.androidtv", "org.jellyfin.mobile"},
    };
    private static String packOf;
    private static android.content.res.Resources packRes;
    private static java.util.Map<String, String> packMap; // app package -> drawable name in the pack

    /** Installed icon packs (package names), A–Z. */
    static List<String> packs(PackageManager pm) {
        java.util.TreeSet<String> out = new java.util.TreeSet<>();
        for (String action : PACK_ACTIONS)
            for (ResolveInfo ri : pm.queryIntentActivities(new Intent(action), 0))
                if (ri.activityInfo != null) out.add(ri.activityInfo.packageName);
        return new ArrayList<>(out);
    }

    /** Names the pack might know this app's package by: itself, a known phone twin, or with the TV suffix dropped. */
    private static List<String> names(String pkg) {
        List<String> out = new ArrayList<>();
        out.add(pkg);
        for (String[] al : ALIASES) if (al[0].equals(pkg)) out.add(al[1]);
        for (String suffix : new String[]{".androidtv", ".android.tv", ".tv", ".firetv", ".leanback"})
            if (pkg.endsWith(suffix)) out.add(pkg.substring(0, pkg.length() - suffix.length()));
        return out;
    }

    /**
     * Reads the pack's appfilter.xml once, keeping only the entries for installed apps (packs list thousands).
     * An exact activity match wins over a match on the package alone.
     */
    private static synchronized Drawable packDrawable(PackageManager pm, String pack, App a, List<App> all) {
        if (!pack.equals(packOf)) {
            packOf = pack;
            packRes = null;
            packMap = new java.util.HashMap<>();
            try {
                android.content.res.Resources res = pm.getResourcesForApplication(pack);
                java.util.Map<String, List<String>> wanted = new java.util.HashMap<>(); // name -> app packages
                Set<String> exact = new HashSet<>();
                for (App x : all) {
                    exact.add(x.cn.getPackageName() + "/" + x.cn.getClassName());
                    for (String n : names(x.pkg)) wanted.computeIfAbsent(n, k -> new ArrayList<>()).add(x.pkg);
                }
                Set<String> pinned = new HashSet<>();
                int id = res.getIdentifier("appfilter", "xml", pack);
                org.xmlpull.v1.XmlPullParser p;
                java.io.InputStream in = null;
                if (id != 0) p = res.getXml(id);
                else {
                    p = android.util.Xml.newPullParser();
                    p.setInput(in = res.getAssets().open("appfilter.xml"), null);
                }
                for (int ev = p.getEventType(); ev != org.xmlpull.v1.XmlPullParser.END_DOCUMENT; ev = p.next()) {
                    if (ev != org.xmlpull.v1.XmlPullParser.START_TAG || !"item".equals(p.getName())) continue;
                    String comp = p.getAttributeValue(null, "component"), dr = p.getAttributeValue(null, "drawable");
                    if (comp == null || dr == null || !comp.startsWith("ComponentInfo{") || !comp.endsWith("}")) continue;
                    comp = comp.substring(14, comp.length() - 1);
                    int slash = comp.indexOf('/');
                    if (slash <= 0) continue;
                    String cp = comp.substring(0, slash);
                    List<String> to = wanted.get(cp);
                    if (to == null) continue;
                    String cls = comp.substring(slash + 1);
                    if (cls.startsWith(".")) cls = cp + cls;
                    boolean isExact = exact.contains(cp + "/" + cls);
                    for (String appPkg : to) {
                        if (isExact && appPkg.equals(cp) && pinned.add(appPkg)) packMap.put(appPkg, dr);
                        else packMap.putIfAbsent(appPkg, dr);
                    }
                }
                if (in != null) in.close();
                packRes = res;
            } catch (Exception ignored) {
            }
        }
        String name = packMap.get(a.pkg);
        if (name == null || packRes == null) return null;
        try {
            int id = packRes.getIdentifier(name, "drawable", pack);
            return id == 0 ? null : packRes.getDrawable(id, null);
        } catch (Exception e) {
            return null;
        }
    }

    /** Marks a pack's files in the pixel cache. */
    static String packTag(String pack) {
        return "k" + Integer.toHexString(pack.hashCode()) + "_"; // "p" was the square-only format of older builds
    }

    static synchronized void forgetPack() {
        packOf = null;
        packRes = null;
        packMap = null;
    }

    /** The app's own icon, through the pixel cache. */
    static Bitmap iconArt(PackageManager pm, App a, java.io.File dir, int size) {
        String base = base(pm, a.pkg);
        java.io.File f = new java.io.File(dir, base + "-" + size + ".8888");
        Bitmap i = readRaw(f, size, size, Bitmap.Config.ARGB_8888);
        if (i == null) {
            i = icon(pm, a, size);
            writeRaw(dir, a.pkg, base, f, i);
        }
        return i;
    }

    static String base(PackageManager pm, String pkg) {
        long stamp = 0;
        try {
            stamp = pm.getPackageInfo(pkg, 0).lastUpdateTime;
        } catch (Exception ignored) {
        }
        return pkg + "-" + Long.toHexString(stamp);
    }

    /** A cached tile-sized picture: opaque ones are .565 files, see-through ones .8888. */
    private static Bitmap readTile(java.io.File dir, String stem, int w, int h) {
        Bitmap b = readRaw(new java.io.File(dir, stem + ".565"), w, h, Bitmap.Config.RGB_565);
        return b != null ? b : readRaw(new java.io.File(dir, stem + ".8888"), w, h, Bitmap.Config.ARGB_8888);
    }

    private static void writeTile(java.io.File dir, String name, String base, String stem, Bitmap b) {
        writeRaw(dir, name, base, new java.io.File(dir, stem + (b.getConfig() == Bitmap.Config.RGB_565 ? ".565" : ".8888")), b);
    }

    /**
     * A picture someone chose for a tile, through the pixel cache: "pack:&lt;icon pack&gt;/&lt;drawable&gt;", "file:&lt;path&gt;"
     * or a URL. Wide pictures (and everything when {@code cover}) fill the tile, others become the small icon.
     * Returns {banner, icon} with one of them set, or null when the picture can't be had.
     * {@code name} is the cache prefix (a package, or a made-up one for a TV input) and {@code base} name + version.
     */
    static Bitmap[] chosen(PackageManager pm, String name, String base, java.io.File dir, int w, int h, int icon,
                           String src, boolean cover) {
        String stem = base + "-u" + Integer.toHexString(src.hashCode()) + "-";
        Bitmap b = readTile(dir, stem + w + "x" + h, w, h);
        if (b != null) return new Bitmap[]{b, null};
        java.io.File inf = new java.io.File(dir, stem + icon + ".8888");
        Bitmap i = readRaw(inf, icon, icon, Bitmap.Config.ARGB_8888);
        if (i != null) return new Bitmap[]{null, i};
        Drawable d = source(pm, src, w, h);
        if (d == null) return null;
        if (cover || wide(d)) {
            b = tileBitmap(d, w, h);
            writeTile(dir, name, base, stem + w + "x" + h, b);
            return new Bitmap[]{b, null};
        }
        i = fit(d, icon, icon);
        writeRaw(dir, name, base, inf, i);
        return new Bitmap[]{null, i};
    }

    private static Drawable source(PackageManager pm, String src, int w, int h) {
        try {
            if (src.startsWith("pack:")) {
                int slash = src.indexOf('/');
                String pack = src.substring(5, slash);
                android.content.res.Resources res = pm.getResourcesForApplication(pack);
                int id = res.getIdentifier(src.substring(slash + 1), "drawable", pack);
                return id == 0 ? null : res.getDrawable(id, null);
            }
            Bitmap b;
            if (src.startsWith("file:")) {
                java.io.File f = new java.io.File(src.substring(5));
                if (f.length() == 0 || f.length() > 8 << 20) return null;
                byte[] data = new byte[(int) f.length()];
                try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.FileInputStream(f))) {
                    in.readFully(data);
                }
                b = decode(data, w, h);
            } else b = download(src, w, h);
            return b == null ? null : new android.graphics.drawable.BitmapDrawable(android.content.res.Resources.getSystem(), b);
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    /** Decodes an image no larger than it needs to be to cover w×h. */
    static Bitmap decode(byte[] data, int w, int h) {
        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeByteArray(data, 0, data.length, o);
        o.inSampleSize = 1;
        while (o.outWidth / (o.inSampleSize * 2) >= w && o.outHeight / (o.inSampleSize * 2) >= h) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        return android.graphics.BitmapFactory.decodeByteArray(data, 0, data.length, o);
    }

    /**
     * Banner/icon through a raw pixel cache in {@code dir}: after the first time, the tile comes straight from a small
     * file and the app's own APK resources are never opened (which is where most of the launcher's native memory went).
     * In order: the picture picked on the TV ({@code own}), the config's banner URL ({@code custom}), the icon pack,
     * the app's banner, the app's icon. Returns {banner, icon}; exactly one is non-null.
     */
    static Bitmap[] art(PackageManager pm, App a, List<App> all, java.io.File dir, int w, int h, int icon,
                        String own, String custom, String pack) {
        String base = base(pm, a.pkg);
        Bitmap[] r;
        if (own != null && !own.isEmpty() && (r = chosen(pm, a.pkg, base, dir, w, h, icon, own, false)) != null) return r;
        if (custom != null && !custom.isEmpty() && (r = chosen(pm, a.pkg, base, dir, w, h, icon, custom, true)) != null) return r;
        if (pack != null) { // the pack's art: a wide one fills the tile like a banner, a square one sits above the name
            long packStamp = 0;
            try {
                packStamp = pm.getPackageInfo(pack, 0).lastUpdateTime;
            } catch (Exception ignored) {
            }
            String from = base + "-" + packTag(pack) + Long.toHexString(packStamp) + "-";
            java.io.File pi = new java.io.File(dir, from + icon + ".8888");
            java.io.File pn = new java.io.File(dir, from + w + "x" + h + ".none");
            Bitmap b = readTile(dir, from + w + "x" + h, w, h);
            if (b != null) return new Bitmap[]{b, null};
            Bitmap i = readRaw(pi, icon, icon, Bitmap.Config.ARGB_8888);
            if (i != null) return new Bitmap[]{null, i};
            if (!pn.exists()) {
                Drawable d = packDrawable(pm, pack, a, all);
                if (d != null && wide(d)) {
                    b = tileBitmap(d, w, h);
                    writeTile(dir, a.pkg, base, from + w + "x" + h, b);
                    return new Bitmap[]{b, null};
                }
                if (d != null) {
                    i = fit(d, icon, icon);
                    writeRaw(dir, a.pkg, base, pi, i);
                    return new Bitmap[]{null, i};
                }
                writeRaw(dir, a.pkg, base, pn, null); // not in the pack: the app's own banner, below
            }
        }
        java.io.File nf = new java.io.File(dir, base + "-" + w + "x" + h + ".none");
        Bitmap b = readTile(dir, base + "-" + w + "x" + h, w, h);
        if (b != null) return new Bitmap[]{b, null};
        if (!nf.exists()) {
            Drawable d = banner(pm, a);
            if (d != null) {
                b = tileBitmap(d, w, h);
                writeTile(dir, a.pkg, base, base + "-" + w + "x" + h, b);
                return new Bitmap[]{b, null};
            }
            writeRaw(dir, a.pkg, base, nf, null);
        }
        return new Bitmap[]{null, iconArt(pm, a, dir, icon)};
    }

    private static final String LIBRARY_ART =
            "(abc|mtrl|m3|design|common|googleg|notification|notify|ic|btn|tooltip|exo|mr|lb|quantum|muzei|splash|avd|test)_.*";

    /** Every drawable an icon pack offers, the ones whose name resembles {@code like} first, then A–Z. */
    static List<String> packIcons(PackageManager pm, String pack, String like) {
        java.util.TreeSet<String> names = new java.util.TreeSet<>();
        try {
            android.content.res.Resources res = pm.getResourcesForApplication(pack);
            for (String xml : new String[]{"drawable", "appfilter"}) {
                org.xmlpull.v1.XmlPullParser p;
                java.io.InputStream in = null;
                int id = res.getIdentifier(xml, "xml", pack);
                try {
                    if (id != 0) p = res.getXml(id);
                    else {
                        p = android.util.Xml.newPullParser();
                        p.setInput(in = res.getAssets().open(xml + ".xml"), null);
                    }
                    for (int ev = p.getEventType(); ev != org.xmlpull.v1.XmlPullParser.END_DOCUMENT; ev = p.next()) {
                        if (ev != org.xmlpull.v1.XmlPullParser.START_TAG || !"item".equals(p.getName())) continue;
                        String dr = p.getAttributeValue(null, "drawable");
                        if (dr != null && !dr.isEmpty() && res.getIdentifier(dr, "drawable", pack) != 0) names.add(dr);
                    }
                } catch (Exception ignored) { // a pack may have only one of the two lists
                } finally {
                    if (in != null) in.close();
                }
            }
            // Packs also carry art no app is mapped to (consoles, inputs…): every picture among the pack's drawables,
            // except what the pack's own app and its libraries draw themselves with.
            int type = 0;
            for (int t = 1; t < 64 && type == 0; t++)
                try {
                    if ("drawable".equals(res.getResourceTypeName(0x7f000000 | t << 16))) type = t;
                } catch (Exception ignored) {
                }
            android.util.TypedValue tv = new android.util.TypedValue();
            for (int e = 0, missed = 0; type != 0 && e < 0xffff && missed < 64; e++)
                try {
                    int id = 0x7f000000 | type << 16 | e;
                    String n = res.getResourceEntryName(id);
                    missed = 0;
                    if (names.contains(n) || n.matches(LIBRARY_ART)) continue;
                    res.getValue(id, tv, true);
                    String file = tv.string == null ? "" : tv.string.toString();
                    if (file.endsWith(".png") || file.endsWith(".webp") || file.endsWith(".jpg")) names.add(n);
                } catch (Exception ex) {
                    missed++;
                }
        } catch (Exception ignored) {
        }
        List<String> first = new ArrayList<>(), rest = new ArrayList<>();
        String[] words = like.toLowerCase(java.util.Locale.ROOT).split("[^a-z0-9]+");
        for (String n : names) {
            boolean hit = false;
            for (String w : words) hit |= w.length() > 2 && n.contains(w);
            (hit ? first : rest).add(n);
        }
        first.addAll(rest);
        return first;
    }

    /** One of the pack's drawables as a small preview. */
    static Bitmap thumb(PackageManager pm, String pack, String name, int w, int h) {
        try {
            android.content.res.Resources res = pm.getResourcesForApplication(pack);
            int id = res.getIdentifier(name, "drawable", pack);
            return id == 0 ? null : fit(res.getDrawable(id, null), w, h);
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    private static final Set<String> failed = Collections.synchronizedSet(new HashSet<>());

    /** "reload config" gives failed banner downloads another go. */
    static void retryDownloads() {
        failed.clear();
    }

    /**
     * An image from the network. Null when it can't be fetched or decoded; that URL is then left alone until the
     * app restarts or the config is reloaded, so a dead link can't hold up the other tiles.
     */
    private static Bitmap download(String url, int w, int h) {
        if (failed.contains(url)) return null;
        Bitmap b = null;
        try {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(3000);
            c.setReadTimeout(5000);
            try {
                if (c.getResponseCode() == 200) {
                    java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                    try (java.io.InputStream in = c.getInputStream()) {
                        byte[] buf = new byte[16384];
                        for (int n; (n = in.read(buf)) > 0 && bytes.size() <= 4 << 20; ) bytes.write(buf, 0, n);
                    }
                    if (bytes.size() <= 4 << 20) b = decode(bytes.toByteArray(), w, h); // 4 MB is plenty for a banner
                }
            } finally {
                c.disconnect();
            }
        } catch (Exception | OutOfMemoryError e) {
            b = null;
        }
        if (b == null) failed.add(url);
        return b;
    }

    private static Bitmap readRaw(java.io.File f, int w, int h, Bitmap.Config cfg) {
        int bpp = cfg == Bitmap.Config.RGB_565 ? 2 : 4;
        if (f.length() != (long) w * h * bpp) return null;
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(w * h * bpp);
            in.getChannel().read(buf);
            buf.rewind();
            Bitmap b = Bitmap.createBitmap(w, h, cfg);
            b.copyPixelsFromBuffer(buf);
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    /** Writes the pixels (or an empty marker when b is null) and drops older files of the same package. */
    private static void writeRaw(java.io.File dir, String pkg, String base, java.io.File f, Bitmap b) {
        try {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            java.io.File[] old = dir.listFiles((d, n) -> n.startsWith(pkg + "-") && !n.startsWith(base + "-"));
            if (old != null) for (java.io.File o : old) //noinspection ResultOfMethodCallIgnored
                o.delete();
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
                if (b != null) {
                    java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(b.getByteCount());
                    b.copyPixelsToBuffer(buf);
                    out.write(buf.array());
                }
            }
        } catch (Exception ignored) {
        }
    }

    static Intent launchIntent(PackageManager pm, App a) {
        Intent i = pm.getLeanbackLaunchIntentForPackage(a.pkg);
        if (i == null) i = pm.getLaunchIntentForPackage(a.pkg);
        if (i == null) i = new Intent(Intent.ACTION_MAIN).setComponent(a.cn);
        return i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
}
