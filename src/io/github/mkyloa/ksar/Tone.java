package io.github.mkyloa.ksar;

/**
 * A light's tone: the stops Up and Down walk through while a light is being adjusted. Whites come first, from the
 * light's warmest to its coolest, then twelve colours round the wheel. A white stop is its kelvin (a positive
 * number); a colour stop is -1 - hue, so red (0°) is -1 and rose (330°) is -331. Plain maths only, so the tests
 * can run it without a device.
 */
final class Tone {
    static final String[] HUES = {"red", "orange", "yellow", "lime", "green", "mint", "cyan", "azure", "blue", "violet", "magenta", "rose"};

    private Tone() {
    }

    /** The stops a light has: about ten whites when it can do colour temperature, twelve colours when it can do colour. */
    static int[] stops(boolean ct, boolean colour, int minK, int maxK) {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        if (ct && maxK > minK) {
            int st = Math.max(50, Math.round((maxK - minK) / 10f / 50) * 50);
            for (int k = minK; k < maxK - st / 2; k += st) out.add(k);
            out.add(maxK);
        }
        if (colour) for (int i = 0; i < HUES.length; i++) out.add(-1 - i * 30);
        int[] a = new int[out.size()];
        for (int i = 0; i < a.length; i++) a[i] = out.get(i);
        return a;
    }

    static boolean white(int tone) {
        return tone > 0;
    }

    static int hue(int tone) {
        return -1 - tone;
    }

    /**
     * Where the light is now among its stops: the nearest white when it reports a kelvin, else the nearest colour
     * when it reports a hue, else -1 (off, or in a mode that says neither).
     */
    static int nearest(int[] stops, int kelvin, float hue) {
        int best = -1;
        float bestD = Float.MAX_VALUE;
        boolean wantWhite = kelvin > 0;
        if (!wantWhite && hue < 0) return -1;
        for (int i = 0; i < stops.length; i++) {
            if (white(stops[i]) != wantWhite) continue;
            float d;
            if (wantWhite) d = Math.abs(stops[i] - kelvin);
            else {
                d = Math.abs(hue(stops[i]) - hue) % 360;
                if (d > 180) d = 360 - d;
            }
            if (d < bestD) {
                bestD = d;
                best = i;
            }
        }
        return best;
    }

    /** The stop one step up (cooler, then on into the colours) or down from where the light is; the ends hold. */
    static int next(int[] stops, int at, int dir) {
        if (stops.length == 0) return -1;
        if (at < 0) { // nothing known: start in the middle of the whites, or at the first colour
            int whites = 0;
            for (int s : stops) if (white(s)) whites++;
            return whites > 0 ? whites / 2 : 0;
        }
        return Math.max(0, Math.min(stops.length - 1, at + dir));
    }

    static String name(int tone) {
        return white(tone) ? tone + "k" : HUES[Math.round(hue(tone) / 30f) % HUES.length];
    }

    /** What a stop looks like, as 0xRRGGBB. */
    static int rgb(int tone) {
        return white(tone) ? kelvinRgb(tone) : hsv(hue(tone), 1f, 1f);
    }

    /** A white's colour on screen (Tanner Helland's fit of the black-body curve): 2700 K is amber, 6500 K is white. */
    static int kelvinRgb(int kelvin) {
        double t = Math.max(1000, Math.min(12000, kelvin)) / 100.0, r, g, b;
        if (t <= 66) {
            r = 255;
            g = 99.4708025861 * Math.log(t) - 161.1195681661;
            b = t <= 19 ? 0 : 138.5177312231 * Math.log(t - 10) - 305.0447927307;
        } else {
            r = 329.698727446 * Math.pow(t - 60, -0.1332047592);
            g = 288.1221695283 * Math.pow(t - 60, -0.0755148492);
            b = 255;
        }
        return clamp(r) << 16 | clamp(g) << 8 | clamp(b);
    }

    private static int clamp(double v) {
        return (int) Math.max(0, Math.min(255, Math.round(v)));
    }

    /** h in degrees, s and v 0..1. */
    static int hsv(float h, float s, float v) {
        h = ((h % 360) + 360) % 360;
        float c = v * s, x = c * (1 - Math.abs(h / 60 % 2 - 1)), m = v - c, r, g, b;
        switch ((int) (h / 60)) {
            case 0: r = c; g = x; b = 0; break;
            case 1: r = x; g = c; b = 0; break;
            case 2: r = 0; g = c; b = x; break;
            case 3: r = 0; g = x; b = c; break;
            case 4: r = x; g = 0; b = c; break;
            default: r = c; g = 0; b = x; break;
        }
        return clamp((r + m) * 255) << 16 | clamp((g + m) * 255) << 8 | clamp((b + m) * 255);
    }

    /** A colour's hue in degrees, or -1 for a grey, which has none. */
    static float hueOf(int rgb) {
        float r = (rgb >> 16 & 255) / 255f, g = (rgb >> 8 & 255) / 255f, b = (rgb & 255) / 255f;
        float max = Math.max(r, Math.max(g, b)), d = max - Math.min(r, Math.min(g, b));
        if (d < 0.02f) return -1;
        float h = max == r ? (g - b) / d % 6 : max == g ? (b - r) / d + 2 : (r - g) / d + 4;
        return (h * 60 + 360) % 360;
    }

    /** a moved towards b by t (0 = a, 1 = b); the top byte is left clear. */
    static int mix(int a, int b, float t) {
        int r = Math.round((a >> 16 & 255) * (1 - t) + (b >> 16 & 255) * t);
        int g = Math.round((a >> 8 & 255) * (1 - t) + (b >> 8 & 255) * t);
        int bl = Math.round((a & 255) * (1 - t) + (b & 255) * t);
        return r << 16 | g << 8 | bl;
    }

    /** How bright a colour looks, 0..1. */
    static float luma(int rgb) {
        return ((rgb >> 16 & 255) * 0.299f + (rgb >> 8 & 255) * 0.587f + (rgb & 255) * 0.114f) / 255f;
    }

    /**
     * A light's colour made readable on the theme: on a dark theme a deep blue is lifted, on a light one a near-white
     * is darkened, so the bar and the figures never vanish into the tile.
     */
    static int legible(int rgb, boolean dark) {
        float l = luma(rgb);
        if (dark) return l >= 0.45f ? rgb : mix(rgb, 0xffffff, Math.min(0.6f, (0.45f - l) / (1f - l)));
        return l <= 0.55f ? rgb : mix(rgb, 0x000000, Math.min(0.6f, (l - 0.55f) / l));
    }
}
