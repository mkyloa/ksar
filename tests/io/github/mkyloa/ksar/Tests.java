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

        // top bar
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

        System.out.println(failed == 0 ? "ok · " + run + " checks" : failed + " of " + run + " checks failed");
        System.exit(failed == 0 ? 0 : 1);
    }
}
