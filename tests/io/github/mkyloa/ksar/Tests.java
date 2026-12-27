package io.github.mkyloa.ksar;

import java.util.Arrays;
import java.util.List;

/**
 * Plain-JVM checks of ksar's pure logic (no device, no test library): run with tools/test.sh. Only functions that
 * never touch Android belong here; android.jar is on the classpath just so the classes load.
 */
public final class Tests {
    private static int run, failed;

    private static void eq(String what, Object want, Object got) {
        run++;
        if (want == null ? got == null : want.equals(got)) return;
        failed++;
        System.out.println("FAIL " + what + "\n  want: " + want + "\n  got:  " + got);
    }

    public static void main(String[] a) {
        // updates: which release counts as newer than what's installed
        eq("patch", true, Updater.newer("1.0.1", "1.0.0"));
        eq("minor beats patch", true, Updater.newer("1.10.0", "1.9.9"));
        eq("same", false, Updater.newer("1.1.0", "1.1.0"));
        eq("older", false, Updater.newer("1.0.0", "1.0.1"));
        eq("dev build is older than its release", true, Updater.newer("0.0.0", "0.0.0-dev"));
        eq("any release beats a dev build", true, Updater.newer("1.0.0", "0.0.0-dev"));
        eq("a prerelease isn't newer than its release", false, Updater.newer("1.2.0-beta", "1.2.0"));
        eq("v prefix and short versions", true, Updater.newer("2", "1.9.9"));

        // release notes as semantic-release writes them
        String notes = "# 1.2.0 (2026-12-20)\n\n### Features\n\n"
                + "* **update:** install releases from ⚙ ([abc1234](https://github.com/x/y/commit/abc))\n"
                + "* number keys jump to [rows](https://x) ([#3](https://x/3))\n\n### Bug Fixes\n\n- Fix THE clock\n";
        eq("note bullets, links and bold gone", Arrays.asList("update: install releases from ⚙", "number keys jump to rows", "fix the clock"),
                HomeActivity.noteLines(notes, 10));
        eq("note limit", 1, HomeActivity.noteLines(notes, 1).size());
        eq("no bullets", List.of(), HomeActivity.noteLines("just text\n## heading", 5));

        // the lights row's name, and how a long menu scrolls
        eq("row name: lights and switches", "lights", HomeActivity.lightsName(Arrays.asList("light.desk", "switch.fan", "scene.night")));
        eq("row name: with a thermostat", "devices", HomeActivity.lightsName(Arrays.asList("light.desk", "climate.living")));
        int[] tops = {0, 20, 70, 120, 170, 220, 270, 290, 340, 390}; // a heading (20 high), 5 lines of 50, a heading, 3 lines; 440 in all
        eq("menu: a line in view leaves the list alone", 0, HomeActivity.sheetScrollTo(tops, 3, 170, false, 0, 250, 440, 10));
        eq("menu: down stops on a line's top edge", 70, HomeActivity.sheetScrollTo(tops, 5, 270, false, 0, 250, 440, 10));
        eq("menu: the last line goes to the end", 190, HomeActivity.sheetScrollTo(tops, 9, 440, false, 0, 250, 440, 10));
        eq("menu: up to a section's first line shows its heading", 0, HomeActivity.sheetScrollTo(tops, 1, 70, true, 120, 250, 440, 10));
        eq("menu: up stops on a line's top edge", 70, HomeActivity.sheetScrollTo(tops, 3, 170, false, 170, 250, 440, 10));

        // top bar
        List<String> st = Arrays.asList("inside 20.3°", "out 3.4° partly cloudy", "humidity 40%");
        eq("status: all fit", 3, HomeActivity.fitCount(st, 100, String::length));
        eq("status: whole readings only", 1, HomeActivity.fitCount(st, 30, String::length));
        eq("status: two with their gap", 2, HomeActivity.fitCount(st, 37, String::length));
        eq("status: the first one stays even when too wide", 1, HomeActivity.fitCount(st, 5, String::length));
        eq("status: none", 0, HomeActivity.fitCount(List.of(), 50, String::length));
        eq("hint: a white-spectrum light", "◀ ▶ brightness · ▲ ▼ warmth · OK done · hold OK to move the tile", HomeActivity.adjustHint("light", "warmth"));
        eq("hint: a speaker", "◀ ▶ volume · OK done · hold OK to move the tile", HomeActivity.adjustHint("media_player", null));
        // a light's whites and colours
        int[] whites = Tone.stops(true, false, 2200, 6500), both = Tone.stops(true, true, 2000, 6500);
        eq("tones: whites start at the warmest", 2200, whites[0]);
        eq("tones: whites end at the coolest", 6500, whites[whites.length - 1]);
        eq("tones: about ten whites", 11, whites.length);
        eq("tones: a plain dimmer has none", 0, Tone.stops(false, false, 2000, 6500).length);
        eq("tones: twelve colours", 12, Tone.stops(false, true, 2000, 6500).length);
        eq("tones: colours follow the whites", -1, both[both.length - 12]);
        eq("tones: nearest white", 2, Tone.nearest(whites, 3000, -1));
        eq("tones: nearest colour, round the wheel", both.length - 12, Tone.nearest(both, -1, 350));
        eq("tones: blue", both.length - 4, Tone.nearest(both, -1, 236));
        eq("tones: nothing known", -1, Tone.nearest(both, -1, -1));
        eq("tones: unknown starts mid-white", 5, Tone.next(whites, -1, 1));
        eq("tones: up from the coolest white is red", "red", Tone.name(both[Tone.next(both, both.length - 13, 1)]));
        eq("tones: the ends hold", 0, Tone.next(whites, 0, -1));
        eq("tones: names", "3000k", Tone.name(3000));
        eq("tones: blue's name", "blue", Tone.name(-241));
        eq("tones: 6500 K is about white", true, Tone.luma(Tone.kelvinRgb(6500)) > 0.95f);
        eq("tones: 2200 K is amber", true, (Tone.kelvinRgb(2200) & 255) < 90 && (Tone.kelvinRgb(2200) >> 16) == 255);
        eq("tones: pure blue", 0x0000ff, Tone.hsv(240, 1, 1));
        eq("tones: a colour's hue", 240, Math.round(Tone.hueOf(0x0000ff)));
        eq("tones: magenta's hue", 300, Math.round(Tone.hueOf(0xff00ff)));
        eq("tones: grey has no hue", -1, Math.round(Tone.hueOf(0x808080)));
        eq("tones: a deep blue is lifted on a dark theme", true, Tone.luma(Tone.legible(0x0000ff, true)) > 0.4f);
        eq("tones: white is darkened on a light theme", true, Tone.luma(Tone.legible(0xffffff, false)) < 0.6f);
        eq("tones: amber is left alone", 0xffa040, Tone.legible(0xffa040, true));
        eq("weather word", "partly cloudy", HomeActivity.weather("partlycloudy"));
        eq("weather dash", "snowy rainy", HomeActivity.weather("snowy-rainy"));
        eq("weather night", "clear", HomeActivity.weather("clear-night"));
        eq("number rounding", "23.1", HomeActivity.num("23.06"));
        eq("number whole", "40", HomeActivity.num("40.0"));
        eq("no minus zero", "0", HomeActivity.num(-0.04));
        eq("text stays text", "unknown", HomeActivity.num("unknown"));
        eq("minutes", "45 min", HomeActivity.mins(45));
        eq("hours", "1 h 30 min", HomeActivity.mins(90));
        eq("whole hours", "2 h", HomeActivity.mins(120));

        // what the sleep timer asks Home Assistant to do, per domain
        eq("scene", "turn_on", SleepReceiver.service("scene"));
        eq("script", "turn_on", SleepReceiver.service("script"));
        eq("button", "press", SleepReceiver.service("input_button"));
        eq("cover", "close_cover", SleepReceiver.service("cover"));
        eq("lock", "lock", SleepReceiver.service("lock"));
        eq("speaker", "media_pause", SleepReceiver.service("media_player"));
        eq("light", "turn_off", SleepReceiver.service("light"));

        // door, window and motion sensors in words
        eq("door open", "open", HomeActivity.sensorWord("door", true));
        eq("window closed", "closed", HomeActivity.sensorWord("window", false));
        eq("motion", "detected", HomeActivity.sensorWord("motion", true));
        eq("leak", "wet", HomeActivity.sensorWord("moisture", true));
        eq("no class", "off", HomeActivity.sensorWord("", false));

        // the "new" mark: installed after ksar, in the last 3 days
        long day = 24 * 3600_000L, now = 100 * day;
        eq("new app", "true", String.valueOf(HomeActivity.newApp(now - day, 10 * day, now)));
        eq("old app", "false", String.valueOf(HomeActivity.newApp(now - 4 * day, 10 * day, now)));
        eq("there before ksar", "false", String.valueOf(HomeActivity.newApp(now - day, now - day / 2, now)));

        // wallpapers: what Wallhaven is asked
        eq("top list", "https://wallhaven.cc/api/v1/search?categories=110&purity=100&ratios=16x9&atleast=1920x1080&sorting=toplist&topRange=1M&page=1",
                Walls.searchUrl("https://wallhaven.cc", "toplist", "", "", "", 1, 1920, 1080));
        eq("a topic, page 3", "http://x/api/v1/search?categories=110&purity=100&ratios=16x9&atleast=3840x2160&sorting=favorites&q=pixel%20art&page=3",
                Walls.searchUrl("http://x", "favorites", "pixel art", "", "", 3, 3840, 2160));
        eq("random keeps its seed, a colour", "http://x/api/v1/search?categories=110&purity=100&ratios=16x9&atleast=1920x1080&sorting=random&colors=66cccc&seed=t504xV&page=2",
                Walls.searchUrl("http://x", "random", "", "66cccc", "t504xV", 2, 1920, 1080));
        eq("gruvbox's accent", "66cccc", Walls.nearestColor(0xff7daea3));
        eq("near black", "000000", Walls.nearestColor(0xff0a0a0a));
        eq("a colour it has", "ea4c88", Walls.nearestColor(0xea4c88));
        eq("a light grey", "cccccc", Walls.nearestColor(0xd0d0d4));
        eq("tokyo night's blue", "0066cc", Walls.nearestColor(0x7aa2f7));
        eq("just under a megabyte", "1.0 MB", Walls.size(999_900));

        // wallpapers: the walls collection on GitHub
        eq("full hd fits", true, Walls.fits(1920, 1080, 1920, 1080));
        eq("too small", false, Walls.fits(1600, 900, 1920, 1080));
        eq("portrait", false, Walls.fits(2160, 3840, 1920, 1080));
        eq("full hd is enough on a 4k screen", true, Walls.fits(1920, 1080, 3840, 2160));
        eq("ultrawide", true, Walls.fits(3440, 1440, 1920, 1080));
        eq("unknown size", true, Walls.fits(0, 0, 1920, 1080));
        eq("raw address", "https://raw.githubusercontent.com/dharmx/walls/main/m-26.jp/a%20b%231.png", Walls.rawUrl("m-26.jp/a b#1.png"));
        eq("thumbnail through the proxy", "https://images.weserv.nl/?url=raw.githubusercontent.com%2Fdharmx%2Fwalls%2Fmain%2Fnord%2Fa.png&w=400&h=225&fit=cover&output=jpg",
                Walls.thumbUrl("nord/a.png"));

        // wallpapers: names in the collection, sizes
        eq("wallhaven name", "wh-6l7zpl.jpg", Walls.whName("6l7zpl", "https://w.wallhaven.cc/full/6l/wallhaven-6l7zpl.jpg"));
        eq("walls name", "gh-" + Integer.toHexString("nord/Some Pic_(1).PNG".hashCode()) + "-some-pic-1.png", Walls.ghName("nord/Some Pic_(1).PNG"));
        eq("same file name, other folder", false, Walls.ghName("nord/a.png").equals(Walls.ghName("gruvbox/a.png")));
        eq("megabytes", "2.2 MB", Walls.size(2_202_010));
        eq("many megabytes", "46 MB", Walls.size(46_397_113));
        eq("kilobytes", "399 KB", Walls.size(399_164));
        eq("label", "3840×2160 · 2.2 MB", new Walls.Item("x", null, null, null, 2_202_010, 3840, 2160).label());
        eq("label without a size", "399 KB", new Walls.Item("x", null, null, null, 399_164, 0, 0).label());

        // wallpapers: changing on their own
        eq("never", false, Walls.due("", 1, 2, true));
        eq("a new day", true, Walls.due("day", 1, 2, false));
        eq("same day", false, Walls.due("day", 2, 2, true));
        eq("woke", true, Walls.due("wake", 2, 2, true));
        eq("didn't wake", false, Walls.due("wake", 1, 2, false));
        eq("only one picture", -1, Walls.next(1, 0, 7));
        eq("nothing at all", -1, Walls.next(0, -1, 7));
        eq("one picture, another in use", 0, Walls.next(1, -1, 7));
        boolean other = true, all = true;
        boolean[] seen = new boolean[5];
        for (long s = -20; s < 20; s++) {
            int n = Walls.next(5, 2, s);
            other &= n >= 0 && n < 5 && n != 2;
            if (n >= 0 && n < 5) seen[n] = true;
        }
        for (int i = 0; i < 5; i++) all &= seen[i] == (i != 2);
        eq("never the current one", true, other);
        eq("every other one comes up", true, all);
        eq("days follow the clock where the tv is", 1L, Walls.day(23 * 3600_000L, 2 * 3600_000L));
        eq("before 1970, west of greenwich", -1L, Walls.day(3600_000L, -2 * 3600_000L));

        System.out.println(failed == 0 ? "ok · " + run + " checks" : failed + " of " + run + " checks failed");
        System.exit(failed == 0 ? 0 : 1);
    }
}
