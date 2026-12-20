package io.github.mkyloa.ksar;

import android.content.Context;
import android.graphics.Color;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** One Omarchy theme (themes/<name>/colors.toml from basecamp/omarchy, MIT), read from assets/themes.json. */
final class Theme {
    static final String DEFAULT = "gruvbox"; // matches Erg
    private static JSONObject all;

    final String name;
    final boolean dark;
    final int bg, darkBg, darkerBg, lighterBg;
    final int fg, dimFg, brightFg;
    final int accent, selection, muted;
    final int yellow, red, green;

    private Theme(String name, JSONObject c) {
        this.name = name;
        dark = !"light".equals(c.optString("mode", "dark"));
        bg = col(c, "background", 0xff282828);
        darkBg = col(c, "dark_background", bg);
        darkerBg = col(c, "darker_background", darkBg);
        lighterBg = col(c, "lighter_background", bg);
        fg = col(c, "foreground", 0xffa9b1d6);
        dimFg = col(c, "dark_foreground", fg);
        brightFg = col(c, "bright_foreground", fg);
        accent = col(c, "accent", 0xff7daea3);
        selection = col(c, "selection", lighterBg);
        muted = col(c, "muted", dimFg);
        yellow = col(c, "yellow", 0xffe0af68);
        red = col(c, "red", 0xfff7768e);
        green = col(c, "green", 0xff9ece6a);
    }

    private static int col(JSONObject c, String k, int fallback) {
        try {
            return Color.parseColor(c.getString(k));
        } catch (Exception e) {
            return fallback;
        }
    }

    private static synchronized JSONObject all(Context ctx) {
        if (all == null) {
            try (InputStream in = ctx.getAssets().open("themes.json")) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                all = new JSONObject(out.toString(StandardCharsets.UTF_8.name()));
            } catch (Exception e) {
                all = new JSONObject();
            }
        }
        return all;
    }

    static List<String> names(Context ctx) {
        List<String> out = new ArrayList<>();
        JSONArray order = all(ctx).optJSONArray("order");
        if (order != null) for (int i = 0; i < order.length(); i++) out.add(order.optString(i));
        if (out.isEmpty()) out.add(DEFAULT);
        return out;
    }

    static Theme get(Context ctx, String name) {
        JSONObject themes = all(ctx).optJSONObject("themes");
        JSONObject c = themes == null ? null : themes.optJSONObject(name);
        if (c == null && themes != null) {
            name = DEFAULT;
            c = themes.optJSONObject(DEFAULT);
        }
        return new Theme(name, c == null ? new JSONObject() : c);
    }

    /** a with alpha 0..1 */
    static int alpha(int color, float a) {
        return (color & 0x00ffffff) | (Math.round(a * 255) << 24);
    }
}
