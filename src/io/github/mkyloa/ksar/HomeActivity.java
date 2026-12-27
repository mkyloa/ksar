package io.github.mkyloa.ksar;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.ComponentCallbacks2;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;

/**
 * The whole launcher: an Omarchy-style top bar, then rows (now playing, lights, favourites, your own rows, apps, inputs).
 * Everything is plain framework views; tiles carry a {@link Tile} tag and all OK / long-OK handling goes through
 * {@link #dispatchKeyEvent}.
 */
public class HomeActivity extends Activity implements Ha.Listener {
    private static final int GAP = 10, SIDE = 40; // dp
    private static final String[] ROWS = {"now playing", "lights", "continue watching", "recently added", "favourites", "recent", "apps", "inputs"};
    private static final String[] SIZES = {"small", "medium", "large"};
    private static final String CONFIG_PATH = "/local/ksar/config.json";
    private static final float ZOOM = 1.04f; // focused tile

    /** Tag on every focusable tile. */
    private static final class Tile {
        final String key;
        final Runnable click, hold;
        boolean bare; // no fill and no border until it's focused

        Tile(String key, Runnable click, Runnable hold) {
            this.key = key;
            this.click = click;
            this.hold = hold;
        }
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> new Thread(r, "home-io"));
    private SharedPreferences prefs;
    private float density;
    private Theme theme;
    private Typeface mono;

    // views
    private FrameLayout root, overlay;
    private LinearLayout content;
    private ScrollView scroll;
    private TextView clock, haInfo, statusTv, nowTitle, nowSub, nowTime, netTv, updTv;
    private Updater.Release update;                 // a newer release on GitHub, or null
    private ImageView nowArt;
    private View nowBar, nowRest, nowTrack;
    private String nowArtKey;                       // which picture the art view holds, so it isn't redrawn every second
    private final Runnable nowTick = this::updateNowProgress;
    private String net = "";                        // "eth", "wifi ▂▄▆█" or "offline"
    private android.net.ConnectivityManager.NetworkCallback netCb;
    private final List<View> rows = new ArrayList<>();       // focusable rows top to bottom; the markers follow them
    private final List<TextView> markers = new ArrayList<>();
    private final List<String> rowNames = new ArrayList<>();    // the section each of {@link #rows} belongs to
    private final Map<String, String> lastInRow = new HashMap<>(); // section -> the tile focused there last
    private boolean built, started;

    // apps
    private List<Apps.App> apps = new ArrayList<>();
    private String appsPrint = "";
    private final Map<String, Bitmap> art = new HashMap<>();      // pkg -> banner, "i:"+pkg -> icon
    private final Map<String, AppTile> appTiles = new HashMap<>();
    private final List<AppTile> twinTiles = new ArrayList<>(); // the same app a second time (recent + favourites)
    private int cols = 6, tileW = 135, tileH = 76;  // dp; the "app size" setting
    private String tiles = "banners";               // banners | icons | text | pack:<icon pack package>
    private int favCols;                            // favourites wrap after this many (0 = one row that scrolls sideways)
    private boolean borders = true, centred;        // a thin border on every tile (or only the focused one); rows in the middle
    private float fontScale = 1f;                   // ⚙ › text size
    private static final String[] FONTS = {"small", "normal", "large", "extra large"};
    private static final float[] FONT_SCALES = {0.88f, 1f, 1.15f, 1.3f};
    private boolean showMarkers = true;             // the logo and the row numbers in the top-left corner
    private boolean pinApps, spaced;                // when everything fits on one screen, the app rows sit at its bottom
    private List<Apps.App> sheetApps;               // set just before sheet(): its lines get these apps' icons
    private int orderGrab = -1;                     // the line picked up in ⚙ › row order
    private int settingsAt;                         // where ⚙ was left, to come back to it from a sub-menu
    private int tileFill = 100;                     // how solid the app tiles' own background is, in percent (0 = just the icon)
    private JSONObject icons = new JSONObject();    // pictures picked on the TV: app package or "input:<id>" -> source
    private String iconFor;                         // the tile a file is being picked for
    private android.widget.GridView picker;         // the icon pack browser, while it's open
    private IntConsumer pickerPick;
    private int sheetSeq;
    private final Map<String, Bitmap> thumbs = new HashMap<>();
    private final Set<String> rowsOff = new HashSet<>();
    private long autoAt;                            // when the TV booted or woke, for the "at power-on" setting
    private String lastExport = "";
    private static final String[] BACKUP_KEYS = {"favs", "cats", "hidden", "rows_off", "theme", "size", "tiles", "auto", "phone", "fav_cols", "icons", "wall", "wall_dim", "tile_bg", "lights_order", "borders", "align", "lights_own", "rows_order", "pin", "markers", "font", "walls", "wall_change"};
    private long stoppedAt;
    private boolean frontAtSleep;
    private boolean forceConfig;
    /** Arms "at power-on" when the TV wakes, but only if the home screen was in front when it went to sleep. */
    private final android.content.BroadcastReceiver screenOn = new android.content.BroadcastReceiver() {
        @Override
        public void onReceive(android.content.Context c, Intent i) {
            long now = android.os.SystemClock.elapsedRealtime();
            if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) {
                frontAtSleep = started || now - stoppedAt < 2000; // the activity may stop just before the screen does
                return;
            }
            wallWoke = true;
            if (started) changeWall();
            if (!frontAtSleep) return;
            frontAtSleep = false;
            autoAt = now;
            if (started) ui.postDelayed(HomeActivity.this::runAuto, 300);
        }
    };
    /** An app was installed, updated or removed while ksar is running. */
    private final android.content.BroadcastReceiver packages = new android.content.BroadcastReceiver() {
        @Override
        public void onReceive(android.content.Context c, Intent i) {
            appsPrint = null; // even with the same name, its banner or activity may have changed
            installedAt.clear(); // a reinstall has a new install time
            if (!started || !built) return;
            dismissSheet();
            endModes();
            refreshApps();
            render(focusKey());
        }
    };
    private final Object exportToken = new Object();
    private final SharedPreferences.OnSharedPreferenceChangeListener exportOnChange = (p, key) -> {
        if (key == null || !Arrays.asList(BACKUP_KEYS).contains(key)) return;
        ui.removeCallbacksAndMessages(exportToken);
        ui.postDelayed(this::exportSettings, exportToken, 1000);
    };
    private int artGen;                             // bumps when the cached art no longer fits (size or style changed)
    private final Set<String> loading = new HashSet<>();
    private final List<String> favs = new ArrayList<>();
    private List<String> recent = new ArrayList<>();    // the "recent" row, most recent first
    private boolean usageAllowed;                       // Android's usage stats were granted (else: ksar's own launches)
    private final Set<String> hidden = new LinkedHashSet<>();
    private final Map<String, List<String>> cats = new LinkedHashMap<>(); // the user's own rows: name -> apps, in order
    private static final String[] CAT_NAMES = {"streaming", "music", "games", "tools", "kids", "tv"};

    // lights
    private JSONObject config = new JSONObject();
    private Ha ha;
    private String haStatus = "";
    private final Map<String, LightTile> lightTiles = new LinkedHashMap<>();
    /** Domains that are simply on/off: they count in "n on", "all off" turns them off. */
    private static final Set<String> SWITCHY = new HashSet<>(Arrays.asList("light", "switch", "fan", "input_boolean"));

    // now playing (needs the notification-listener grant, see README) and TV inputs
    private MediaSessionManager msm;
    private MediaController media;
    private boolean mediaAllowed, nowShown;
    private List<TvInputInfo> inputs = new ArrayList<>();

    // continue watching: config "jellyfin" is the server; ⚙ › jellyfin signs in with Quick Connect
    private List<Jellyfin.Item> watching = new ArrayList<>(), added = new ArrayList<>(); // continue watching, recently added
    private String watchNote = "", watchPrint = "";  // the note stands in for the tiles when something is wrong
    private boolean redrawPending;                  // recent or continue watching changed while it couldn't be redrawn
    private final Map<String, Bitmap> stills = new HashMap<>();
    private final Map<String, ImageView> stillViews = new HashMap<>();
    private final Set<String> stillsLoading = new HashSet<>();

    // wallpaper
    private String wallKey = "";
    private Bitmap wall;
    private Bitmap wallBefore;                      // what to go back to while another picture is being tried on
    private boolean wallTrying, wallWoke;           // a picture is being tried on; the TV woke since the last change
    private boolean sheetDocked;                    // set just before sheet(): a small panel in the corner, nothing dimmed
    private java.util.concurrent.ThreadPoolExecutor pics; // pictures from the net: a slow one mustn't hold up home-io
    private TextView gridTitle;                     // the open grid's heading, for a download's progress
    private List<Walls.Folder> wallFolders;         // the walls collection's folders, once they've been fetched
    private int wallAt, findAt, folderAt;           // where those sheets were left
    private final Set<String> wallsTried = new HashSet<>(); // pictures a restore already asked for, found or not
    private static final String[] CHANGES = {"", "day", "wake"}, CHANGE_NAMES = {"never", "every day", "when the tv wakes"};

    // modes
    private LightTile adjusting, heldLight;
    private String moving;                          // an app's package, or "light:<entity>"
    private boolean sheetOpen, centerDown, longFired, swallow;
    private Runnable sheetBack;
    private String sheetReturnKey;
    private LinearLayout sheetList;                 // the open sheet's lines, for wrapping round at its ends
    private ScrollView sheetScroll;
    private TextView hintTv, statusTv2;             // the line at the bottom of the screen; status that didn't fit left of the clock
    private String noteText;                        // a passing remark on that line ("hidden · …")
    private long noteUntil;
    private final List<View> rowHeads = new ArrayList<>(); // the heading above each of {@link #rows}: the page scrolls to these
    private LinearLayout body;                      // the page under the top bar
    private int sheetMark = -1;                     // set just before sheet(): this line is the choice in use, and gets a dot
    private int adjustW;                            // the adjusted tile's width when adjusting began: it keeps it
    private final List<String> statusParts = new ArrayList<>();

    // ---- lifecycle --------------------------------------------------------------------------------------------

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        CrashLog.install(this);
        prefs = getSharedPreferences("home", MODE_PRIVATE);
        density = getResources().getDisplayMetrics().density;
        mono = font("fonts/mono.ttf", Typeface.MONOSPACE);
        getExternalFilesDir(null); // creates Android/data/<pkg>/files for the adb setup push
        loadList("favs", favs);
        loadCats();
        List<String> h = new ArrayList<>();
        loadList("hidden", h);
        hidden.addAll(h);
        try {
            config = new JSONObject(prefs.getString("config", "{}"));
        } catch (Exception e) {
            config = new JSONObject();
        }
        theme = Theme.get(this, prefs.getString("theme", config.optString("theme", Theme.DEFAULT)));
        Walls.hosts(config.optString("wallpaper_mock", ""));
        adoptOldWall();
        if (prefs.getInt("art_v", 0) != 2) { // the pixel cache changed shape (see-through banners): start it over
            File[] old = new File(getCacheDir(), "art").listFiles();
            if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
                f.delete();
            prefs.edit().putInt("art_v", 2).apply();
        }
        applyLook();
        root = new FrameLayout(this);
        setContentView(root);
        root.getViewTreeObserver().addOnGlobalFocusChangeListener((oldF, newF) -> onFocusMoved(newF));
        prefs.registerOnSharedPreferenceChangeListener(exportOnChange);
        ui.postDelayed(this::exportSettings, exportToken, 3000); // so the backup file exists before any change
        android.content.IntentFilter screen = new android.content.IntentFilter(Intent.ACTION_SCREEN_ON);
        screen.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(screenOn, screen);
        android.content.IntentFilter pk = new android.content.IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        pk.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pk.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pk.addDataScheme("package");
        registerReceiver(packages, pk);
        int boot = Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, 0);
        if (boot != prefs.getInt("boot", -1)) { // first start since the TV booted
            prefs.edit().putInt("boot", boot).apply();
            wallWoke = true;
            if (android.os.SystemClock.elapsedRealtime() < 180_000) autoAt = android.os.SystemClock.elapsedRealtime();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        unregisterReceiver(screenOn);
        unregisterReceiver(packages);
        prefs.unregisterOnSharedPreferenceChangeListener(exportOnChange);
        ui.removeCallbacksAndMessages(null);
        stopHa();
        io.shutdown();
        if (pics != null) pics.shutdownNow();
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        importSetup();
        if (importRestore()) built = false;
        boolean appsChanged = refreshApps() | refreshInputs();
        refreshRecent();
        startMedia();
        startNet();
        if (!built || appsChanged || redrawPending) render(built ? focusKey() : null);
        ui.post(tick);
        fetchConfig();
        fetchWatching();
        checkUpdate(false);
        ui.postDelayed(this::whatsNew, 600);
        startHa();
        changeWall();
        loadWallpaper();
        refetchWalls();
        if (autoAt != 0) ui.postDelayed(this::runAuto, 300);
    }

    @Override
    protected void onStop() {
        super.onStop();
        started = false;
        stoppedAt = android.os.SystemClock.elapsedRealtime();
        ui.removeCallbacks(tick);
        ui.removeCallbacks(nowTick);
        dismissSheet(); // also undoes an unsaved theme preview
        endModes();
        stopHa();
        stopMedia();
        stopNet();
        File[] found = foundDir().listFiles(); // pictures fetched to be looked at and not kept
        if (found != null && found.length > 0) io.execute(() -> {
            for (File f : found) //noinspection ResultOfMethodCallIgnored
                f.delete();
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // Home pressed while already home: back to the start position.
        if (importSetup()) { stopHa(); fetchConfig(); startHa(); } // push-token.sh while Home is on screen
        if (importRestore()) { // settings.sh restore while Home is on screen
            refreshApps();
            render(null);
        }
        endModes();
        dismissSheet();
        if (scroll != null) scroll.smoothScrollTo(0, 0);
        View v = defaultTile();
        if (v != null) v.requestFocus();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        // In the background and the system wants memory back: drop the views and bitmaps, rebuild on return.
        if (!started && level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            root.removeAllViews();
            art.clear();
            appTiles.clear();
            twinTiles.clear();
            lightTiles.clear();
            loading.clear();
            stills.clear();
            stillsLoading.clear();
            wall = null;
            wallKey = "";
            built = false;
        }
    }

    // ---- setup push + config ----------------------------------------------------------------------------------

    /** adb push setup.json {"ha": "http://…:8123", "token": "…"} into Android/data/<pkg>/files once; moved to private prefs. */
    private boolean importSetup() {
        File dir = getExternalFilesDir(null);
        File f = dir == null ? null : new File(dir, "setup.json");
        if (f == null || !f.exists()) return false;
        try {
            JSONObject o = new JSONObject(read(new FileInputStream(f)));
            SharedPreferences.Editor e = prefs.edit();
            if (o.has("ha")) {
                String ha = o.getString("ha").trim().replaceAll("/+$", "");
                e.putString("ha", ha.matches("(?i)^https?://.*") ? ha : "http://" + ha);
            }
            if (o.has("token")) e.putString("token", o.getString("token"));
            if (o.has("jellyfin_token")) { // a token from elsewhere, for servers with Quick Connect turned off
                e.putString("jf_token", o.getString("jellyfin_token")).remove("jf_uid").remove("jf_name");
                if (o.has("jellyfin_user_id")) e.putString("jf_uid", o.getString("jellyfin_user_id"));
                watchPrint = "";
            }
            e.apply();
            return true;
        } catch (Exception ignored) {
            return false;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    // ---- settings backup --------------------------------------------------------------------------------------

    /** Backed-up settings that are lists (stored as JSON text in prefs, written as real JSON lists). */
    private static final Set<String> LIST_KEYS = new HashSet<>(Arrays.asList(
            "favs", "cats", "hidden", "rows_off", "lights_order", "lights_own", "rows_order"));

    /** Favourites, rows, hidden apps and the look as JSON. Never the Home Assistant or Jellyfin token. */
    private JSONObject settingsJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("ksar_settings", 1);
            Map<String, ?> all = prefs.getAll();
            for (String k : BACKUP_KEYS) {
                Object v = all.get(k);
                if (v == null) continue;
                if (LIST_KEYS.contains(k)) v = new JSONArray((String) v);
                else if (k.equals("walls")) v = wallSources(); // readable in the file: name -> address
                o.put(k, v);
            }
        } catch (Exception e) {
            return null;
        }
        return o;
    }

    /**
     * The settings as one file next to where setup.json is pushed: it follows every change, so `adb pull` always
     * gets the current state.
     */
    private void exportSettings() {
        JSONObject o = settingsJson();
        if (o == null) return;
        String s = o.toString();
        if (s.equals(lastExport)) return;
        lastExport = s;
        File dir = getExternalFilesDir(null);
        if (dir == null) return;
        io.execute(() -> {
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(new File(dir, "settings.json"))) {
                out.write(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } catch (Exception ignored) {
            }
        });
    }

    /** adb push a saved settings.json back as restore.json: it replaces the settings above, once. */
    private boolean importRestore() {
        File dir = getExternalFilesDir(null);
        File f = dir == null ? null : new File(dir, "restore.json");
        if (f == null || !f.exists()) return false;
        try {
            return applyRestore(new JSONObject(read(new FileInputStream(f))));
        } catch (Exception ignored) {
            return false;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    /** Replaces the backed-up settings with the ones in {@code o}; false if it isn't a ksar backup. */
    private boolean applyRestore(JSONObject o) {
        if (o.optInt("ksar_settings") != 1) return false;
        SharedPreferences.Editor e = prefs.edit();
        for (String k : BACKUP_KEYS) { // each key only in the type the app reads it as; anything else is dropped
            e.remove(k);
            Object v = o.opt(k);
            if (k.equals("phone")) {
                if (v instanceof Boolean) e.putBoolean(k, (Boolean) v);
            } else if (LIST_KEYS.contains(k)) {
                if (v instanceof JSONArray) e.putString(k, v.toString());
                else if (v instanceof String && ((String) v).startsWith("[")) e.putString(k, (String) v); // older backups
                else if (k.equals("favs")) e.putString(k, "[]"); // keeps the config from seeding favourites again
            } else if (v instanceof String) e.putString(k, (String) v);
            else if (k.equals("walls") && v instanceof JSONObject) e.putString(k, v.toString());
        }
        e.commit();
        loadList("favs", favs);
        loadCats();
        List<String> h = new ArrayList<>();
        loadList("hidden", h);
        hidden.clear();
        hidden.addAll(h);
        theme = Theme.get(this, prefs.getString("theme", config.optString("theme", Theme.DEFAULT)));
        applyLook();
        appsPrint = null; // "phone apps" may have changed
        wallsTried.clear();
        loadWallpaper();
        refetchWalls();
        return true;
    }

    /** ⚙ › backup: a copy in the TV's Downloads folder (it outlives uninstalling ksar), or restore one. */
    private void backupSheet() {
        String name = "ksar-settings-" + new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date()) + ".json";
        sheet("backup", Arrays.asList("save to downloads · " + name, "restore from a file…"), 0, i -> {
            if (i == 1) {
                Intent pick = new Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
                // Android TV answers this with a stand-in that only says "you don't have an app", and the photo picker
                // passes anything that isn't a photo on to that stand-in: leave both out
                List<ComponentName> real = new ArrayList<>(), stubs = new ArrayList<>();
                for (android.content.pm.ResolveInfo ri : getPackageManager().queryIntentActivities(pick, PackageManager.MATCH_DEFAULT_ONLY)) {
                    ComponentName cn = new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name);
                    boolean stub = ri.activityInfo.packageName.contains("frameworkpackagestubs")
                            || ri.activityInfo.name.toLowerCase(Locale.ROOT).contains("photopicker");
                    (stub ? stubs : real).add(cn);
                }
                if (real.isEmpty()) {
                    sheet("backup", Arrays.asList("this tv has no file picker: install a file manager (material files, "
                            + "cx file explorer…) and try again, or restore with tools/settings.sh"), 0, x -> backupSheet(), null, this::backupSheet);
                    return;
                }
                closeSheet();
                try {
                    if (real.size() == 1) startActivityForResult(pick.setComponent(real.get(0)), 9);
                    else startActivityForResult(Intent.createChooser(pick, null)
                            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, stubs.toArray(new ComponentName[0])), 9);
                } catch (Exception ignored) {
                }
                return;
            }
            JSONObject o = settingsJson();
            String msg;
            try {
                android.content.ContentValues v = new android.content.ContentValues();
                v.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name);
                v.put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/json");
                v.put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS);
                Uri u = getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (o == null || u == null) throw new Exception("couldn't save");
                try (java.io.OutputStream out = getContentResolver().openOutputStream(u)) {
                    out.write(o.toString(2).getBytes(StandardCharsets.UTF_8));
                }
                msg = "saved to download/" + name;
            } catch (Exception ex) {
                msg = "couldn't save: " + ex.getMessage();
            }
            sheet("backup", Arrays.asList(msg), 0, x -> settings(), null, this::settings);
        }, null, this::settings);
    }

    /** A backup picked in the file picker (⚙ › backup › restore). */
    private void restorePicked(Uri uri) {
        io.execute(() -> {
            JSONObject o = null;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                for (int n; in != null && (n = in.read(buf)) > 0 && b.size() < 1 << 20; ) b.write(buf, 0, n);
                o = new JSONObject(b.toString(StandardCharsets.UTF_8.name()));
            } catch (Exception ignored) {
            }
            JSONObject got = o;
            ui.post(() -> {
                boolean ok = got != null && applyRestore(got);
                if (ok) {
                    refreshApps();
                    render(null);
                    stopHa(); // its lights may differ
                    startHa();
                }
                sheet("backup", Arrays.asList(ok ? "restored" : "that file isn't a ksar backup"), 0, x -> closeSheet(), null, this::closeSheet);
            });
        });
    }

    // ---- at power-on ------------------------------------------------------------------------------------------

    private boolean isHome() {
        android.content.pm.ResolveInfo ri = getPackageManager().resolveActivity(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
        return ri != null && ri.activityInfo != null && getPackageName().equals(ri.activityInfo.packageName);
    }

    /** Right after the TV boots, or wakes with the home screen in front: open the chosen app or input. */
    private void runAuto() {
        long at = autoAt;
        autoAt = 0;
        String auto = prefs.getString("auto", "");
        if (at == 0 || !started || auto.isEmpty() || android.os.SystemClock.elapsedRealtime() - at > 5000 || !isHome()) return;
        dismissSheet();
        if (auto.startsWith("app:")) {
            Apps.App a = app(auto.substring(4));
            if (a != null && !hidden.contains(a.pkg)) launch(a);
        } else if (auto.startsWith("input:")) openInput(auto.substring(6));
    }

    private String inputName(TvInputInfo i) {
        CharSequence custom = i.loadCustomLabel(this);
        return (custom == null || custom.toString().trim().isEmpty() ? String.valueOf(i.loadLabel(this)) : custom.toString())
                .toLowerCase(Locale.ROOT);
    }

    private String autoName(String auto) {
        if (auto.startsWith("app:")) {
            Apps.App a = app(auto.substring(4));
            if (a != null && !hidden.contains(a.pkg)) return a.label.toLowerCase(Locale.ROOT);
        } else if (auto.startsWith("input:")) {
            for (TvInputInfo i : inputs) if (i.getId().equals(auto.substring(6))) return inputName(i);
        }
        return "home screen";
    }

    private void autoSheet() {
        List<String> values = new ArrayList<>(), items = new ArrayList<>();
        values.add("");
        for (TvInputInfo i : inputs) values.add("input:" + i.getId());
        for (Apps.App a : apps) if (!hidden.contains(a.pkg)) values.add("app:" + a.pkg);
        for (String v : values) items.add(autoName(v));
        String title = isHome() ? "at power-on, open" : "at power-on, open (once ksar is home)";
        sheet(title, items, Math.max(0, values.indexOf(prefs.getString("auto", ""))), i -> {
            prefs.edit().putString("auto", values.get(i)).apply();
            settings();
        }, null, this::settings);
    }

    // ---- per-app name and banner from the config ---------------------------------------------------------------

    private JSONObject override(String pkg) {
        JSONObject o = config.optJSONObject("apps");
        return o == null ? null : o.optJSONObject(pkg);
    }

    /** A config path ("/local/ksar/x.png", served by Home Assistant) or a full URL. */
    private String url(String w) {
        if (w == null || w.isEmpty()) return "";
        return w.startsWith("http") ? w : prefs.getString("ha", "") + (w.startsWith("/") ? "" : "/") + w;
    }

    private void fetchConfig() {
        String base = prefs.getString("ha", null);
        if (base == null) return;
        io.execute(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(base + CONFIG_PATH + "?t=" + System.currentTimeMillis()).openConnection();
                c.setConnectTimeout(4000);
                c.setReadTimeout(4000);
                c.setUseCaches(false);
                if (c.getResponseCode() == 200) {
                    String s = read(c.getInputStream());
                    new JSONObject(s); // valid?
                    ui.post(() -> applyConfig(s));
                }
                c.disconnect();
            } catch (Exception ignored) {
            }
        });
    }

    private void applyConfig(String s) {
        if (!forceConfig && s.equals(prefs.getString("config", null)) && built) return;
        forceConfig = false;
        try {
            config = new JSONObject(s);
        } catch (Exception e) {
            return;
        }
        prefs.edit().putString("config", s).apply();
        Walls.hosts(config.optString("wallpaper_mock", ""));
        boolean firstConfig = !prefs.contains("favs");
        if (firstConfig) {
            JSONArray f = config.optJSONArray("favorites");
            favs.clear();
            if (f != null) for (int i = 0; i < f.length(); i++) favs.add(f.optString(i));
            saveList("favs", favs);
        }
        if (!prefs.contains("theme")) theme = Theme.get(this, config.optString("theme", Theme.DEFAULT));
        dismissSheet();
        endModes();
        applyLook();
        refreshApps(); // per-app names and banners may have changed
        refreshInputs();
        stopHa();
        startHa();
        stopMedia();
        startMedia();
        loadWallpaper();
        fetchWatching();
        render(firstConfig ? defaultKey() : focusKey()); // first run: favourites just appeared, start on the first one
    }

    /** Tile size, tile style and hidden rows: the TV's own settings win over the config file's defaults. */
    private void applyLook() {
        String size = prefs.getString("size", config.optString("app_size", "medium"));
        int c = size.equals("small") ? 7 : size.equals("large") ? 5 : 6;
        String t = prefs.getString("tiles", config.optString("tiles", "banners"));
        int fc = 0;
        try {
            fc = Integer.parseInt(prefs.getString("fav_cols", String.valueOf(config.optInt("favourites_per_row", 0))));
        } catch (Exception ignored) {
        }
        if (fc < 2) fc = 0;
        if (c != cols || !t.equals(tiles)) dropArt();
        cols = c;
        tileW = c == 7 ? 115 : c == 5 ? 160 : 135;
        tileH = c == 7 ? 65 : c == 5 ? 90 : 76;
        favCols = Math.min(fc, c); // no more than fit on the screen
        borders = !prefs.getString("borders", config.optString("tile_borders", "always")).equals("focused");
        int font = Arrays.asList(FONTS).indexOf(prefs.getString("font", config.optString("text_size", "normal")));
        fontScale = font < 0 ? 1f : FONT_SCALES[font];
        showMarkers = prefs.getString("markers", config.optBoolean("markers", true) ? "shown" : "hidden").equals("shown");
        pinApps = prefs.getString("pin", config.optBoolean("pin_apps", false) ? "bottom" : "top").equals("bottom");
        centred = prefs.getString("align", config.optString("align", "left")).startsWith("cent");
        String bg = prefs.getString("tile_bg", config.optString("tile_background", "100"));
        try {
            tileFill = bg.equals("clear") ? 0 : bg.equals("solid") ? 100 : Math.max(0, Math.min(100, Integer.parseInt(bg)));
        } catch (Exception e) {
            tileFill = 100;
        }
        tiles = t;
        try {
            icons = new JSONObject(prefs.getString("icons", "{}"));
        } catch (Exception e) {
            icons = new JSONObject();
        }
        List<String> off = new ArrayList<>();
        loadList("rows_off", off);
        rowsOff.clear();
        rowsOff.addAll(off);
    }

    private boolean phoneApps() {
        return prefs.getBoolean("phone", config.optBoolean("phone_apps", false));
    }

    private String sizeName() {
        return cols == 7 ? "small" : cols == 5 ? "large" : "medium";
    }

    private String packTag() {
        return tiles.startsWith("pack:") ? Apps.packTag(tiles.substring(5)) : null;
    }

    private static String inputArt(String id) {
        return "input_" + Integer.toHexString(id.hashCode());
    }

    /** Deletes cached pixels nothing can use any more: removed apps, other tile sizes, other icon packs. */
    private void sweepArt() {
        Set<String> pkgs = new HashSet<>();
        for (Apps.App a : apps) pkgs.add(a.pkg);
        for (TvInputInfo i : inputs) pkgs.add(inputArt(i.getId()));
        List<String> ends = new ArrayList<>();
        for (int[] wh : new int[][]{{tileW, tileH}}) {
            String s = "-" + dp(wh[0]) + "x" + dp(wh[1]);
            ends.addAll(Arrays.asList(s + ".565", s + ".8888", s + ".none", "-" + dp(wh[1] * 0.52f) + ".8888"));
        }
        String tag = packTag();
        File dir = new File(getCacheDir(), "art");
        io.execute(() -> {
            File[] all = dir.listFiles();
            if (all == null) return;
            for (File f : all) {
                String n = f.getName();
                int dash = n.indexOf('-');
                boolean sized = false;
                for (String e : ends) sized |= n.endsWith(e);
                boolean otherPack = n.contains("-k") && (tag == null || !n.contains("-" + tag));
                if (dash <= 0 || !pkgs.contains(n.substring(0, dash)) || !sized || otherPack) //noinspection ResultOfMethodCallIgnored
                    f.delete();
            }
        });
    }

    private void dropArt() {
        art.clear();
        loading.clear();
        artGen++;
    }

    private boolean shown(String row) {
        return !rowsOff.contains(row);
    }

    /** Sensors / weather shown in the top bar: config "status": [{"id": "sensor.x", "name": "study"}]. */
    private List<String> statusIds() {
        List<String> ids = new ArrayList<>();
        JSONArray st = config.optJSONArray("status");
        if (st != null) for (int i = 0; i < st.length(); i++) {
            String id = st.optJSONObject(i) == null ? null : st.optJSONObject(i).optString("id", null);
            if (id != null && id.indexOf('.') > 0) ids.add(id);
        }
        return ids;
    }

    /** Everything we subscribe to. */
    private List<String> entityIds() {
        LinkedHashSet<String> all = new LinkedHashSet<>(lightIds());
        all.addAll(statusIds());
        return new ArrayList<>(all);
    }

    /** Entity tiles in the rooms (lights, switches, scenes, scripts, vacuum…). */
    private List<String> lightIds() {
        List<String> ids = new ArrayList<>();
        for (String[] d : lightDefs()) ids.add(d[0]);
        return ids;
    }

    /**
     * What the lights row shows, as {entity, room, name}: the list picked on the TV (⚙ › lights) once there is one,
     * otherwise the config's "rooms".
     */
    private List<String[]> lightDefs() {
        List<String[]> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String own = prefs.getString("lights_own", null);
        if (own != null) try {
            JSONArray a = new JSONArray(own);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                String id = o.optString("id", "");
                if (id.indexOf('.') > 0 && seen.add(id)) out.add(new String[]{id, o.optString("room", ""), o.optString("name", id)});
            }
            return out;
        } catch (Exception ignored) {
            out.clear();
            seen.clear();
        }
        JSONArray rooms = config.optJSONArray("rooms");
        if (rooms != null) for (int i = 0; i < rooms.length(); i++) {
            JSONObject room = rooms.optJSONObject(i);
            JSONArray ls = room == null ? null : room.optJSONArray("lights");
            if (ls != null) for (int j = 0; j < ls.length(); j++) {
                JSONObject l = ls.optJSONObject(j);
                String id = l == null ? "" : l.optString("id", "");
                if (id.indexOf('.') > 0 && seen.add(id)) out.add(new String[]{id, room.optString("name", ""), l.optString("name", id)});
            }
        }
        return out;
    }

    // ---- Home Assistant ---------------------------------------------------------------------------------------

    private void startHa() {
        String base = prefs.getString("ha", null), token = prefs.getString("token", null);
        List<String> ids = entityIds();
        if (!started || ha != null || base == null || token == null || ids.isEmpty()) {
            updateHaInfo();
            return;
        }
        try {
            ha = new Ha(base, token, ids, this, ui);
        } catch (RuntimeException e) { // an address that isn't a URL
            haStatus = "bad address";
            updateHaInfo();
            return;
        }
        haStatus = "connecting…";
        ha.start();
        updateHaInfo();
    }

    private void stopHa() {
        if (ha != null) ha.stop();
        ha = null;
        haStatus = "";
    }

    @Override
    public void onEntity(String id) {
        LightTile t = lightTiles.get(id);
        if (t != null) t.update();
        updateHaInfo();
        updateStatus();
    }

    @Override
    public void onCallFailed(String id, String error) {
        LightTile t = lightTiles.get(id);
        if (t != null) t.flash("failed");
    }

    @Override
    public void onStatus(String status) {
        if (ha == null) return;
        haStatus = status;
        updateHaInfo();
        if (!"connected".equals(status)) for (LightTile t : lightTiles.values()) t.update();
        updateStatus();
    }

    private Ha.Ent ent(String id) {
        return ha == null || !"connected".equals(haStatus) ? null : ha.ents.get(id);
    }

    private TextView allCount, allLabel;  // on the "turn all off" tile
    private List<String[]> undoAll;       // what "turn all off" turned off: {id, brightness %, kelvin, rgb}
    private long undoUntil;               // the tile offers "undo" until then
    private View allBar, allRest;

    private void updateHaInfo() {
        int on = 0, of = 0;
        for (String id : lightIds()) {
            if (!SWITCHY.contains(domain(id))) continue;
            of++;
            Ha.Ent e = ha == null ? null : ha.ents.get(id);
            if (e != null && e.on()) on++;
        }
        boolean live = "connected".equals(haStatus);
        if (allCount != null) {
            boolean undo = undoAll != null && System.currentTimeMillis() < undoUntil;
            allLabel.setText(undo ? "undo all off" : "turn all off");
            allLabel.setTextColor(undo ? theme.accent : theme.dimFg);
            allCount.setText(!live ? "—" : on > 0 ? on + " on" : "none on");
            allCount.setTextColor(live && on > 0 ? theme.yellow : theme.fg);
            ((LinearLayout.LayoutParams) allBar.getLayoutParams()).weight = live && of > 0 ? on * 100 / of : 0;
            ((LinearLayout.LayoutParams) allRest.getLayoutParams()).weight = 100 - (live && of > 0 ? on * 100 / of : 0);
            allBar.requestLayout();
        }
        if (haInfo == null) return;
        if (prefs.getString("token", null) == null) {
            haInfo.setText("ha · no token");
            haInfo.setTextColor(theme.dimFg);
        } else if (entityIds().isEmpty()) {
            haInfo.setText("ha · no lights");
            haInfo.setTextColor(theme.dimFg);
        } else if (!"connected".equals(haStatus)) {
            haInfo.setText("ha · " + (haStatus.isEmpty() ? "offline" : haStatus));
            // red once it has failed at least once (reconnecting) or refuses us; not while it's first connecting
            haInfo.setTextColor("token rejected".equals(haStatus) || haStatus.startsWith("reconnect") ? theme.red : theme.dimFg);
        } else {
            // with the lights row on screen its last tile says how many are on; the top bar only steps in without it
            haInfo.setText(shown("lights") ? "" : on > 0 ? "● " + on + " on" : "○ all off");
            haInfo.setTextColor(on > 0 ? theme.yellow : theme.dimFg);
        }
    }

    private static String domain(String id) {
        return id.substring(0, id.indexOf('.'));
    }

    /** OK on an entity tile: toggle, run, or start/dock depending on the domain. */
    private void act(LightTile t) {
        if (ha == null) return;
        String id = t.id, d = domain(id);
        Ha.Ent e = ent(id);
        switch (d) {
            case "scene":
                ha.call("scene", "turn_on", json("entity_id", id), id);
                break;
            case "script":
                ha.call("script", e != null && e.on() ? "turn_off" : "turn_on", json("entity_id", id), id);
                break;
            case "button":
            case "input_button":
                ha.call(d, "press", json("entity_id", id), id);
                break;
            case "vacuum":
                boolean busy = e != null && ("cleaning".equals(e.state) || "returning".equals(e.state));
                ha.call("vacuum", busy ? "return_to_base" : "start", json("entity_id", id), id);
                break;
            case "climate": // off and back on (to the mode it had)
                ha.call("climate", e != null && !"off".equals(e.state) ? "turn_off" : "turn_on", json("entity_id", id), id);
                break;
            case "media_player":
                boolean asleep = e == null || "off".equals(e.state) || "standby".equals(e.state);
                ha.call("media_player", asleep ? "turn_on" : "media_play_pause", json("entity_id", id), id);
                break;
            case "lock": // OK only locks: unlocking a door takes a long press and a second OK
                if (e != null && ("locked".equals(e.state) || "locking".equals(e.state))) {
                    t.flash("hold ok to unlock");
                    return;
                }
                ha.call("lock", "lock", json("entity_id", id), id);
                break;
            case "binary_sensor":
            case "sensor":
                return; // nothing to do: they only show what they read
            default: // light, switch, fan, input_boolean, cover (open / close)
                ha.call(d, "toggle", json("entity_id", id), id);
        }
        t.expect();
    }

    /** Long press on a lock: unlock (or lock), or move the tile. Moving comes first, so a stray OK never unlocks. */
    private void lockMenu(LightTile t) {
        Ha.Ent e = ent(t.id);
        boolean locked = e != null && ("locked".equals(e.state) || "locking".equals(e.state));
        sheet(t.name.toLowerCase(Locale.ROOT) + " · " + (e == null ? "…" : e.state), Arrays.asList("move tile", locked ? "unlock" : "lock"), 0, i -> {
            closeSheet();
            if (i == 0) startMove("light:" + t.id);
            else if (ha != null) {
                ha.call("lock", locked ? "unlock" : "lock", json("entity_id", t.id), t.id);
                t.expect();
            }
        }, null, this::closeSheet);
    }

    /** Tiles with something to set with left/right after a long press: brightness, target, position, volume. */
    private boolean adjustable(String id) {
        String d = domain(id);
        if (d.equals("light")) { // one that only goes on and off has nothing to set: OK already does all it can
            Ha.Ent e = ent(id);
            return e == null || e.dim || tones(e).length > 1;
        }
        return d.equals("climate") || d.equals("cover") || d.equals("media_player");
    }

    /**
     * Left/right in adjust mode, one stop at a time. Light: off, 1%, 5%, 10% … 100%. Thermostat: the target, in the
     * device's own steps (0.5° by default). Blinds: the position in 10% steps. Speaker: the volume in 2% steps.
     */
    private void step(LightTile t, int dir) {
        Ha.Ent e = ent(t.id);
        if (e == null || ha == null) return;
        long now = System.currentTimeMillis();
        // while keys repeat, count from what was last asked for: HA's report of it arrives a moment later
        boolean recent = now - t.askedAt < 2500;
        double cur, next;
        switch (domain(t.id)) {
            case "climate": {
                double st = e.stepT > 0 ? e.stepT : 0.5;
                if (!recent && Double.isNaN(e.temperature)) return; // off, or a mode without a single target
                cur = recent ? t.asked : e.temperature;
                next = Math.max(e.minT, Math.min(e.maxT, Math.round((cur + dir * st) / st) * st));
                if (next == cur) return;
                ha.call("climate", "set_temperature", json("entity_id", t.id, "temperature", next), t.id);
                break;
            }
            case "cover": {
                if (!recent && e.position < 0) return; // a cover without set_position: OK still opens and closes it
                cur = recent ? t.asked : e.position;
                next = Math.max(0, Math.min(100, (Math.round(cur / 10) + dir) * 10));
                if (next == cur) return;
                ha.call("cover", "set_cover_position", json("entity_id", t.id, "position", (int) next), t.id);
                break;
            }
            case "media_player": {
                if (!recent && e.volume < 0) return;
                cur = recent ? t.asked : Math.round(e.volume * 100);
                next = Math.max(0, Math.min(100, (Math.round(cur / 2) + dir) * 2));
                if (next == cur) return;
                ha.call("media_player", "volume_set", json("entity_id", t.id, "volume_level", next / 100.0), t.id);
                break;
            }
            default: {
                if (!e.dim) { // only its tone can be set: right turns it on, left off
                    if (e.on() == dir > 0) return;
                    ha.call("light", dir > 0 ? "turn_on" : "turn_off", json("entity_id", t.id), t.id);
                    return;
                }
                int c = recent ? (int) t.asked : e.on() ? Math.max(1, e.pct()) : 0;
                int n = dir > 0 ? (c < 1 ? 1 : c < 5 ? 5 : Math.min(100, (c / 5 + 1) * 5))
                        : (c > 5 ? ((c + 4) / 5 - 1) * 5 : c > 1 ? 1 : 0);
                if (n == c) return;
                cur = c;
                next = n;
                if (n == 0) ha.call("light", "turn_off", json("entity_id", t.id), t.id);
                else ha.call("light", "turn_on", json("entity_id", t.id, "brightness_pct", n), t.id);
            }
        }
        t.asked = next;
        t.askedAt = now;
        t.update();
    }

    /** The whites and colours a light can be set to with Up and Down (see Tone); none for a plain dimmer. */
    private static int[] tones(Ha.Ent e) {
        return Tone.stops(e.ct, e.colour, e.minK, e.maxK);
    }

    /** A light's hue now: what HA says, or worked out from its colour when it gives only that; -1 = none. */
    private static float hueOf(Ha.Ent e) {
        return e.hue >= 0 ? e.hue : e.rgb >= 0 ? Tone.hueOf(e.rgb) : -1;
    }

    private boolean tunable(LightTile t) {
        Ha.Ent e = ent(t.id);
        return e != null && "light".equals(domain(t.id)) && tones(e).length > 1;
    }

    /** What Up and Down change on this light, for the hint line: null when they change nothing. */
    private String toneWord(LightTile t) {
        Ha.Ent e = ent(t.id);
        if (e == null || !tunable(t)) return null;
        return e.ct && e.colour ? "warmth, then colours" : e.colour ? "colour" : "warmth";
    }

    /** One stop up (cooler whites, then round the colours) or down; it turns the light on if it was off. */
    private void tone(LightTile t, int dir) {
        Ha.Ent e = ent(t.id);
        if (e == null || ha == null) return;
        int[] stops = tones(e);
        long now = System.currentTimeMillis();
        int at = -1;
        if (now - t.askedToneAt < 2500) { // while keys repeat, count from what was last asked for
            for (int i = 0; i < stops.length; i++) if (stops[i] == t.askedTone) at = i;
        } else if (e.on()) at = Tone.nearest(stops, e.kelvin, hueOf(e));
        int next = Tone.next(stops, at, dir);
        if (next < 0 || next == at) return;
        t.askedTone = stops[next];
        t.askedToneAt = now;
        if (Tone.white(stops[next])) ha.call("light", "turn_on", json("entity_id", t.id, "color_temp_kelvin", stops[next]), t.id);
        else ha.call("light", "turn_on", json("entity_id", t.id, "hs_color", new JSONArray().put(Tone.hue(stops[next])).put(100)), t.id);
        t.update();
    }

    /** OK on the last tile: everything off, or (for 10 s after that) everything back as it was. */
    private void allOffOrUndo() {
        if (undoAll != null && System.currentTimeMillis() < undoUntil) undoAllOff();
        else allOff();
    }

    private void allOff() {
        if (ha == null) return;
        Map<String, JSONArray> byDomain = new LinkedHashMap<>();
        List<String[]> was = new ArrayList<>();
        for (String id : lightIds()) {
            if (!SWITCHY.contains(domain(id))) continue;
            Ha.Ent e = ent(id);
            if (e != null && e.on()) was.add(new String[]{id, String.valueOf(e.pct()), String.valueOf(e.kelvin), String.valueOf(e.rgb)});
            JSONArray a = byDomain.get(domain(id));
            if (a == null) byDomain.put(domain(id), a = new JSONArray());
            a.put(id);
        }
        for (Map.Entry<String, JSONArray> e : byDomain.entrySet())
            ha.call(e.getKey(), "turn_off", json("entity_id", e.getValue()), null);
        if (was.isEmpty()) return;
        undoAll = was;
        undoUntil = System.currentTimeMillis() + 10_000;
        updateHaInfo();
        ui.postDelayed(this::updateHaInfo, 10_050); // the offer goes away
    }

    /** Each one back on, lights at the brightness and white or colour they had. */
    private void undoAllOff() {
        List<String[]> was = undoAll;
        undoAll = null;
        updateHaInfo();
        if (ha == null || was == null) return;
        for (String[] w : was) {
            String d = domain(w[0]);
            JSONObject data = json("entity_id", w[0]);
            try {
                if (d.equals("light")) {
                    int pct = Integer.parseInt(w[1]), k = Integer.parseInt(w[2]), rgb = Integer.parseInt(w[3]);
                    if (pct > 0) data.put("brightness_pct", pct);
                    if (k > 0) data.put("color_temp_kelvin", k);
                    else if (rgb >= 0) data.put("rgb_color", new JSONArray().put(rgb >> 16 & 255).put(rgb >> 8 & 255).put(rgb & 255));
                }
            } catch (Exception ignored) {
            }
            ha.call(d, "turn_on", data, w[0]);
        }
    }

    // ---- apps -------------------------------------------------------------------------------------------------

    /** @return true when the installed TV apps changed since last time */
    private boolean refreshApps() {
        List<Apps.App> now = new ArrayList<>();
        StringBuilder custom = new StringBuilder();
        boolean phone = phoneApps();
        Set<String> tv = new HashSet<>();
        if (!phone) for (Apps.App a : Apps.query(getPackageManager(), getPackageName(), false)) tv.add(a.pkg);
        for (Apps.App a : Apps.query(getPackageManager(), getPackageName(), true)) {
            // a phone app shows when "phone apps" is on, or once it was put in favourites or a row (⚙ › all apps)
            if (!phone && !tv.contains(a.pkg) && listOf(a.pkg) == null) continue;
            JSONObject o = override(a.pkg);
            String name = o == null ? "" : o.optString("name", "").trim();
            now.add(name.isEmpty() ? a : new Apps.App(a.pkg, name, a.cn));
            if (o != null) custom.append(a.pkg).append('=').append(o.optString("banner", "")).append(';');
        }
        now.sort((a, b) -> a.label.toLowerCase(Locale.ROOT).compareTo(b.label.toLowerCase(Locale.ROOT)));
        String print = Apps.fingerprint(now) + custom;
        if (print.equals(appsPrint)) return false;
        apps = now;
        appsPrint = print;
        dropArt();
        sweepArt();
        return true;
    }

    private Apps.App app(String pkg) {
        for (Apps.App a : apps) if (a.pkg.equals(pkg)) return a;
        return null;
    }

    private void launch(Apps.App a) {
        try {
            startActivity(Apps.launchIntent(getPackageManager(), a));
            remember(a.pkg);
            seenNew(a.pkg);
        } catch (Exception ignored) {
        }
    }

    /** ksar's own list of what it opened, for the "recent" row when Android's usage stats aren't granted. */
    private void remember(String pkg) {
        List<String> l = new ArrayList<>();
        loadList("launched", l);
        l.remove(pkg);
        l.add(0, pkg);
        while (l.size() > 20) l.remove(l.size() - 1);
        saveList("launched", l);
    }

    /**
     * The apps used most recently, newest first, as many as fit on one line: from Android's usage stats when ksar
     * may read them, otherwise the ones opened from ksar. Never ksar, another launcher, favourites or hidden apps. Worked out
     * off the UI thread (usage stats can be slow on a TV); the row is redrawn only if it changed.
     */
    private void refreshRecent() {
        List<String> launched = new ArrayList<>();
        loadList("launched", launched);
        Set<String> skip = new HashSet<>(hidden), have = new HashSet<>();
        skip.addAll(favs); // they're one row up already: recent shows the other apps you use
        for (Apps.App a : apps) have.add(a.pkg);
        int max = cols;
        String me = getPackageName();
        PackageManager pm = getPackageManager();
        io.execute(() -> {
            List<String> order = new ArrayList<>();
            android.app.AppOpsManager ops = getSystemService(android.app.AppOpsManager.class);
            boolean allowed = ops != null && ops.unsafeCheckOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(), me) == android.app.AppOpsManager.MODE_ALLOWED;
            if (allowed) try {
                long now = System.currentTimeMillis();
                List<android.app.usage.UsageStats> st = getSystemService(android.app.usage.UsageStatsManager.class)
                        .queryUsageStats(android.app.usage.UsageStatsManager.INTERVAL_BEST, now - 14L * 86_400_000, now);
                Map<String, Long> last = new HashMap<>();
                if (st != null) for (android.app.usage.UsageStats u : st) {
                    long t = Math.max(u.getLastTimeVisible(), u.getLastTimeUsed());
                    if (u.getTotalTimeVisible() > 0 && t > last.getOrDefault(u.getPackageName(), 0L)) last.put(u.getPackageName(), t);
                }
                order.addAll(last.keySet());
                order.sort((a, b) -> Long.compare(last.get(b), last.get(a)));
            } catch (Exception e) {
                allowed = false;
            }
            if (!allowed) order = launched;
            Set<String> homes = new HashSet<>();
            for (android.content.pm.ResolveInfo ri : pm.queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0))
                if (ri.priority >= 0) homes.add(ri.activityInfo.packageName); // not TV Settings' fallback home (-1000)
            List<String> out = new ArrayList<>();
            for (String p : order) {
                if (out.size() >= max) break;
                if (!p.equals(me) && !homes.contains(p) && !skip.contains(p) && have.contains(p)) out.add(p);
            }
            boolean ok = allowed;
            ui.post(() -> {
                usageAllowed = ok;
                if (out.equals(recent)) return;
                recent = out;
                if (!built || !started || sheetOpen || adjusting != null || moving != null) redrawPending = true;
                else render(focusKey());
            });
        });
    }

    /** The ordered list (favourites or one of the user's rows) this app sits in, or null when it's in "apps". */
    private List<String> listOf(String pkg) {
        if (favs.contains(pkg)) return favs;
        for (List<String> l : cats.values()) if (l.contains(pkg)) return l;
        return null;
    }

    private String catOf(String pkg) {
        for (Map.Entry<String, List<String>> e : cats.entrySet()) if (e.getValue().contains(pkg)) return e.getKey();
        return null;
    }

    private String keyOf(String pkg) {
        if (pkg.startsWith("light:")) return pkg;
        return (favs.contains(pkg) ? "fav:" : catOf(pkg) != null ? "cat:" : "app:") + pkg;
    }

    /** Takes the app out of favourites and every row (an app lives in one place), then puts it in {@code to}. */
    private void place(String pkg, List<String> to) {
        favs.remove(pkg);
        for (List<String> l : cats.values()) l.remove(pkg);
        if (to != null) to.add(pkg);
        if (to == favs) recent.remove(pkg); // recent shows the other apps: it's one row up now
        cats.values().removeIf(List::isEmpty); // a row exists while it has apps
        saveList("favs", favs);
        saveCats();
        refreshApps(); // a phone app comes and goes with its place in a row
    }

    private void loadCats() {
        cats.clear();
        try {
            JSONArray a = new JSONArray(prefs.getString("cats", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                List<String> l = new ArrayList<>();
                JSONArray ap = o.optJSONArray("apps");
                if (ap != null) for (int j = 0; j < ap.length(); j++) l.add(ap.getString(j));
                if (!l.isEmpty()) cats.put(o.getString("name"), l);
            }
        } catch (Exception ignored) {
        }
    }

    private void saveCats() {
        JSONArray a = new JSONArray();
        for (Map.Entry<String, List<String>> e : cats.entrySet())
            a.put(json("name", e.getKey(), "apps", new JSONArray(e.getValue())));
        prefs.edit().putString("cats", a.toString()).apply();
    }

    /** @param recent held on a tile in the recent row: "move" would move it in its own row, so it's left out */
    private void appMenu(Apps.App a, boolean recent) {
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        boolean isFav = favs.contains(a.pkg);
        String cat = catOf(a.pkg);
        if ((isFav || cat != null) && !recent) {
            items.add("move");
            acts.add(() -> {
                startMove(a.pkg);
            });
        }
        if (isFav || cat != null) {
            items.add("remove from " + (isFav ? "favourites" : cat));
            acts.add(() -> {
                place(a.pkg, null);
                render("app:" + a.pkg);
            });
        }
        if (!isFav) {
            items.add("add to favourites");
            acts.add(() -> {
                place(a.pkg, favs);
                render("fav:" + a.pkg);
            });
        }
        items.add("put in row…");
        acts.add(() -> rowPicker(a, cat));
        items.add("change icon…");
        acts.add(() -> iconMenu(a.pkg, a.label.toLowerCase(Locale.ROOT)));
        items.add("hide");
        acts.add(() -> {
            place(a.pkg, null);
            hidden.add(a.pkg);
            saveList("hidden", new ArrayList<>(hidden));
            render(null);
            note(a.label.toLowerCase(Locale.ROOT) + " is hidden · ⚙ › hidden apps brings it back");
        });
        items.add("app info");
        acts.add(() -> {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.pkg))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ignored) {
            }
        });
        items.add("uninstall…");
        acts.add(() -> uninstall(a.pkg));
        sheet(a.label.toLowerCase(Locale.ROOT), items, 0, i -> {
            closeSheet();
            acts.get(i).run();
        }, null, this::closeSheet);
    }

    /** Existing rows first, then names for a new one: the built-in ones plus config "categories". */
    private void rowPicker(Apps.App a, String current) {
        List<String> names = new ArrayList<>(cats.keySet());
        JSONArray extra = config.optJSONArray("categories");
        if (extra != null) for (int i = 0; i < extra.length(); i++) {
            String n = extra.optString(i, "").trim().toLowerCase(Locale.ROOT);
            if (!n.isEmpty() && !names.contains(n)) names.add(n);
        }
        for (String n : CAT_NAMES) if (!names.contains(n)) names.add(n);
        names.remove(current);
        List<String> items = new ArrayList<>();
        for (String n : names) items.add(cats.containsKey(n) ? n : "new · " + n);
        sheet("put " + a.label.toLowerCase(Locale.ROOT) + " in", items, 0, i -> {
            closeSheet();
            place(a.pkg, cats.computeIfAbsent(names.get(i), k -> new ArrayList<>()));
            render("cat:" + a.pkg);
        }, null, this::closeSheet);
    }

    /** The light tiles in the order they were arranged on the TV; ones not arranged yet follow in the config's order. */
    private List<String> lightOrder() {
        List<String> saved = new ArrayList<>(), ids = lightIds(), out = new ArrayList<>();
        loadList("lights_order", saved);
        for (String id : saved) if (ids.contains(id) && !out.contains(id)) out.add(id);
        for (String id : ids) if (!out.contains(id)) out.add(id);
        return out;
    }

    private void moveTile(int dir) {
        if (moving.startsWith("light:")) {
            List<String> order = lightOrder();
            int i = order.indexOf(moving.substring(6)), j = i + dir;
            if (i < 0 || j < 0 || j >= order.size()) return;
            order.set(i, order.get(j));
            order.set(j, moving.substring(6));
            saveList("lights_order", order);
            render(moving);
            return;
        }
        List<String> l = listOf(moving);
        if (l == null) return;
        int i = l.indexOf(moving), j = i + dir;
        while (j >= 0 && j < l.size() && (app(l.get(j)) == null || hidden.contains(l.get(j)))) j += dir; // skip unseen ones
        if (j < 0 || j >= l.size()) return;
        l.set(i, l.get(j));
        l.set(j, moving);
        saveList("favs", favs);
        saveCats();
        render(keyOf(moving));
    }

    // ---- rendering --------------------------------------------------------------------------------------------

    private void render(String focus) {
        root.removeAllViews();
        appTiles.clear();
        twinTiles.clear();
        allCount = null;
        lightTiles.clear();
        stillViews.clear();
        rows.clear();
        rowNames.clear();
        nowTitle = nowSub = nowTime = null;
        nowArt = null;
        nowArtKey = null;
        redrawPending = false;
        applyBackground();

        rowHeads.clear();
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, 0, 0, dp(40));
        nowShown = nowVisible();
        spaced = false;
        for (String r : rowOrder()) {
            if (r.startsWith("cat:")) {
                List<String> pkgs = cats.get(r.substring(4));
                View v = pkgs == null ? null : tilesRow(pkgs, "cat", null);
                if (v != null) section(body, r.substring(4), v); // null: all of its apps are hidden or gone
            } else if (r.equals("now playing")) {
                if (nowShown) section(body, r, nowRow());
            } else if (!shown(r)) continue;
            else if (r.equals("lights")) section(body, r, lightsRow());
            else if (r.equals("continue watching")) {
                if (!watching.isEmpty() || !watchNote.isEmpty()) section(body, r, watchRow(watching, "watch", true));
            } else if (r.equals("recently added")) { // the note shows here only when continue watching is hidden
                if (!added.isEmpty() || !watchNote.isEmpty() && !shown("continue watching"))
                    section(body, r, watchRow(added, "new", true));
            }
            else if (r.equals("favourites")) section(body, r, favsRow());
            else if (r.equals("recent")) {
                View v = tilesRow(recent, "recent", null);
                if (v != null) section(body, r, v);
            }
            else if (r.equals("apps")) section(body, r, appsGrid());
            else if (r.equals("inputs") && !inputs.isEmpty()) section(body, r, inputsRow());
        }

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.addView(topBar());

        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipToPadding(false);
        scroll.setFillViewport(true); // lets that spare room exist when the rows are shorter than the screen
        scroll.setFocusable(false); // with every row hidden it would take the focus away from ⚙
        scroll.addView(body);
        content.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(content, new FrameLayout.LayoutParams(-1, -1));
        noClip(body); // a zoomed tile may draw a few px past its row; the scroll views still clip
        hintTv = text("", 12, theme.fg);
        hintTv.setBackgroundColor(theme.darkBg);
        hintTv.setPadding(dp(12), dp(5), dp(12), dp(6));
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hp.bottomMargin = dp(16);
        root.addView(hintTv, hp);
        overlay = new FrameLayout(this);
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        built = true;
        updateHint();

        if (adjusting != null) { // the tile being dimmed was just rebuilt
            adjusting = lightTiles.get(adjusting.id);
            if (adjusting != null) {
                adjusting.update();
                restyle(adjusting.v);
            }
        }
        updateClock();
        updateNet();
        updateBadge();
        updateHaInfo();
        updateStatus();
        updateNow();
        loadArt();
        View v = focus == null ? null : findNear(focus);
        if (v == null) v = defaultTile();
        if (v != null) v.requestFocus();
        onFocusMoved(v);
    }

    /** Where focus starts: the first favourite or app; if their rows are hidden, the first tile there is, or ⚙. */
    private View defaultTile() {
        View v = findTile(defaultKey());
        if (v == null && scroll != null) v = firstTile(scroll);
        return v != null ? v : findTile("settings");
    }

    private static View firstTile(View v) {
        if (v.getTag() instanceof Tile) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = firstTile(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    /** Left: the logo and row markers (if wanted), then temperatures and weather. Middle: date and time. Right: HA state, ⚙. */
    private View topBar() {
        FrameLayout bar = new FrameLayout(this);
        bar.setPadding(dp(SIDE), dp(12), dp(SIDE), dp(4));
        LinearLayout left = new LinearLayout(this), right = new LinearLayout(this);
        left.setGravity(Gravity.CENTER_VERTICAL);
        right.setGravity(Gravity.CENTER_VERTICAL);

        markers.clear();
        if (showMarkers) {
            ImageView logo = new ImageView(this); // the ksar wall, in the theme's accent
            logo.setImageResource(R.drawable.mark);
            logo.setColorFilter(theme.accent);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(20), dp(20));
            lp.rightMargin = dp(10);
            left.addView(logo, lp);
            for (int i = 0; i < rows.size(); i++) {
                TextView m = text(String.valueOf(i + 1), 13, theme.muted);
                m.setPadding(dp(5), 0, dp(5), 0);
                markers.add(m);
                left.addView(m);
            }
        }
        statusTv = text("", 12, theme.fg);
        statusTv.setSingleLine(true);
        statusTv.setEllipsize(TextUtils.TruncateAt.END);
        statusTv.setMaxWidth(dp(showMarkers ? 250 : 340)); // narrowed below to end where the clock starts
        statusTv.setPadding(dp(showMarkers ? 14 : 0), 0, 0, 0);
        left.addView(statusTv);
        clock = text("", 13, theme.fg);
        updTv = text("", 12, theme.accent); // "↑ 1.2.0": an update is waiting in ⚙
        updTv.setPadding(0, 0, dp(14), 0);
        right.addView(updTv);
        netTv = text("", 12, theme.dimFg);
        netTv.setPadding(0, 0, dp(14), 0);
        right.addView(netTv);
        haInfo = text("", 12, theme.dimFg);
        haInfo.setPadding(0, 0, dp(12), 0);
        right.addView(haInfo);
        TextView gear = text("⚙", 14, theme.fg);
        gear.setGravity(Gravity.CENTER);
        gear.setPadding(dp(8), dp(1), dp(8), dp(1));
        tile(gear, new Tile("settings", this::settings, this::settings), false);
        right.addView(gear);
        bar.addView(left, new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.CENTER_VERTICAL));
        bar.addView(clock, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        bar.addView(right, new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.CENTER_VERTICAL));
        statusTv2 = text("", 12, theme.fg); // what didn't fit before the clock goes after it
        statusTv2.setSingleLine(true);
        statusTv2.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(statusTv2, new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.CENTER_VERTICAL));
        // the status line ends a little before the clock, however many row markers sit in front of it
        bar.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> statusTv.post(this::layoutStatus));
        return bar;
    }

    /** A section title. It sits on a panel as solid as the tiles are (⚙ › tile background), so it reads on a wallpaper too. */
    private View heading(String name) {
        SpannableString sp = new SpannableString("> " + name);
        sp.setSpan(new ForegroundColorSpan(theme.accent), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView t = text("", 13, theme.dimFg);
        t.setText(sp);
        if (tileFill > 0) {
            t.setBackgroundColor(Theme.alpha(theme.lighterBg, tileFill / 100f));
            t.setPadding(dp(7), dp(3), dp(7), dp(3));
        }
        LinearLayout wrap = new LinearLayout(this); // its left padding is what section() moves when rows are centred
        wrap.setPadding(dp(SIDE), dp(tileFill > 0 ? 11 : 14), dp(SIDE), dp(tileFill > 0 ? 5 : 6));
        wrap.addView(t);
        return wrap;
    }

    /**
     * The sections top to bottom: the built-in ones, and your own rows as "cat:<name>". The order arranged on the TV
     * wins; anything it doesn't mention yet goes after its usual neighbour (your own rows follow favourites).
     */
    private List<String> rowOrder() {
        List<String> usual = new ArrayList<>(Arrays.asList("now playing", "lights", "continue watching", "recently added", "favourites", "recent"));
        for (String c : cats.keySet()) usual.add("cat:" + c);
        usual.addAll(Arrays.asList("apps", "inputs"));
        List<String> saved = new ArrayList<>(), out = new ArrayList<>();
        loadList("rows_order", saved);
        for (String r : saved) if (usual.contains(r) && !out.contains(r)) out.add(r);
        for (int i = 0; i < usual.size(); i++) {
            if (out.contains(usual.get(i))) continue;
            int after = i == 0 ? -1 : out.indexOf(usual.get(i - 1));
            out.add(i == 0 ? 0 : after < 0 ? out.size() : after + 1, usual.get(i));
        }
        return out;
    }

    /** ⚙ › row order: OK picks a line up, Up/Down carries it, OK puts it down. */
    private void orderSheet(int at) {
        List<String> order = rowOrder(), items = new ArrayList<>();
        for (int i = 0; i < order.size(); i++) {
            String r = order.get(i), name = rowLabel(r);
            items.add((i == orderGrab ? "↕ " : "") + name + (i == orderGrab ? " · up / down moves it" : ""));
        }
        sheet(orderGrab < 0 ? "row order · OK picks a row up" : "row order · OK puts it down", items, at, i -> {
            orderGrab = orderGrab == i ? -1 : i;
            orderSheet(i);
        }, null, () -> {
            orderGrab = -1;
            settings();
        });
    }

    private void carryRow(int dir) {
        List<String> order = rowOrder();
        int j = orderGrab + dir;
        if (orderGrab < 0 || j < 0 || j >= order.size()) return;
        order.add(j, order.remove(orderGrab));
        saveList("rows_order", order);
        orderGrab = j;
        render(sheetReturnKey);
        orderSheet(j);
    }

    /** A heading and its row. With centred rows the heading starts where the row's first tile does. */
    private void section(LinearLayout body, String name, View r) {
        if (pinApps && !spaced && !name.equals("lights") && !name.equals("now playing") && !name.equals("continue watching")
                && !name.equals("recently added")) {
            spaced = true; // the first row of apps: whatever room is left on the screen goes above it
            body.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1));
        }
        View h = heading(name.equals("lights") ? lightsName() : name);
        body.addView(h);
        body.addView(row(r));
        rowHeads.add(h);
        rowNames.add(name);
        if (centred) r.addOnLayoutChangeListener((v, l, t, rr, b, ol, ot, or, ob) -> {
            View f = firstTile(r);
            if (f == null && r instanceof ViewGroup && ((ViewGroup) r).getChildCount() > 0) { // an empty row's hint
                f = ((ViewGroup) r).getChildAt(0);
                if (f instanceof ViewGroup && ((ViewGroup) f).getChildCount() > 0) f = ((ViewGroup) f).getChildAt(0);
            }
            if (f == null) return;
            int x = 0;
            for (View p = f; p != r && p != null; p = p.getParent() instanceof View ? (View) p.getParent() : null) x += p.getLeft();
            final int left = x;
            if (left != h.getPaddingLeft()) h.post(() -> h.setPadding(left, h.getPaddingTop(), h.getPaddingRight(), h.getPaddingBottom()));
        });
    }

    private HorizontalScrollView hrow(LinearLayout inner) {
        HorizontalScrollView h = new HorizontalScrollView(this);
        h.setHorizontalScrollBarEnabled(false);
        h.setFocusable(false); // an empty row (no tiles yet) must not swallow the focus
        h.setOverScrollMode(View.OVER_SCROLL_NEVER);
        h.setClipToPadding(false);
        h.setPadding(dp(SIDE), dp(4), dp(SIDE), dp(4)); // room for the focus zoom
        inner.setClipToPadding(false);
        if (centred) h.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { // a row narrower than the screen sits in the middle
            int tilesW = inner.getWidth() - inner.getPaddingLeft() - dp(GAP); // without the last tile's gap
            int pad = Math.max(0, (h.getWidth() - h.getPaddingLeft() - h.getPaddingRight() - tilesW) / 2);
            if (inner.getChildCount() > 0 && pad != inner.getPaddingLeft()) inner.post(() -> inner.setPadding(pad, 0, 0, 0));
        });
        h.addView(inner);
        return h;
    }

    /** "lights" while the row holds only lights and switches; with a thermostat, blinds or a lock in it, "devices". */
    private String lightsName() {
        List<String> ids = new ArrayList<>();
        for (String[] d : lightDefs()) ids.add(d[0]);
        return lightsName(ids);
    }

    static String lightsName(List<String> ids) {
        for (String id : ids) {
            String d = domain(id);
            if (!SWITCHY.contains(d) && !d.equals("scene") && !d.equals("script")) return "devices";
        }
        return "lights";
    }

    private String rowLabel(String r) {
        return r.startsWith("cat:") ? r.substring(4) : r.equals("lights") ? lightsName() : r;
    }

    /** No Home Assistant yet: what to do about it, with this TV's address for the adb command. */
    private void haHelp() {
        String ip = "<tv-ip>";
        try {
            android.net.ConnectivityManager cm = getSystemService(android.net.ConnectivityManager.class);
            android.net.LinkProperties lp = cm.getLinkProperties(cm.getActiveNetwork());
            if (lp != null) for (android.net.LinkAddress a : lp.getLinkAddresses())
                if (a.getAddress() instanceof java.net.Inet4Address) ip = a.getAddress().getHostAddress();
        } catch (Exception ignored) {
        }
        List<String> items = Arrays.asList(
                "in home assistant, create a token: profile › security › long-lived access tokens",
                "copy it, then on a computer with adb, in ksar's folder:",
                "./tools/push-token.sh " + ip + ":5555 http://<home-assistant>:8123",
                "the README has the rest (the config file that lists your lights)",
                "hide this row");
        sheet("home assistant · this tv is " + ip, items, 0, i -> {
            if (i < items.size() - 1) return;
            rowsOff.add("lights");
            saveList("rows_off", new ArrayList<>(rowsOff));
            closeSheet();
            render(null);
            note("row hidden · ⚙ › rows brings it back");
        }, null, this::closeSheet);
    }

    private View lightsRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Map<String, LightTile> made = new HashMap<>();
        for (String[] d : lightDefs()) made.put(d[0], new LightTile(d[0], d[1], d[2]));
        for (String id : lightOrder()) {
            LightTile t = made.get(id);
            if (t == null) continue;
            lightTiles.put(id, t);
            row.addView(t.v, gapParams(-2, -2));
            t.update();
        }
        if (lightTiles.isEmpty() && prefs.getString("ha", null) == null) { // a note you can act on, like jellyfin's
            LinearLayout b = box();
            b.addView(text("no home assistant yet · OK shows how to connect", 12, theme.fg));
            tile(b, new Tile("light:setup", this::haHelp, null), true);
            row.addView(b, gapParams(-2, -2));
        } else if (lightTiles.isEmpty()) {
            TextView t = text("nothing here yet · ⚙ › lights picks what to show", 12, theme.dimFg);
            t.setPadding(0, dp(6), 0, dp(6));
            row.addView(t);
        } else {
            LinearLayout off = box();
            off.addView(allLabel = text("turn all off", 11, theme.dimFg)); // what OK does; below it, how many are on now
            off.addView(allCount = text("", 14, theme.fg));
            LinearLayout track = new LinearLayout(this); // the share of them that is on
            track.setOrientation(LinearLayout.HORIZONTAL);
            track.setBackgroundColor(Theme.alpha(theme.fg, 0.10f));
            track.addView(allBar = new View(this), new LinearLayout.LayoutParams(0, -1, 0));
            track.addView(allRest = new View(this), new LinearLayout.LayoutParams(0, -1, 100));
            allBar.setBackgroundColor(theme.yellow);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, dp(4));
            tp.topMargin = dp(6);
            off.addView(track, tp);
            off.setMinimumWidth(dp(110));
            tile(off, new Tile("alloff", this::allOffOrUndo, null), true);
            row.addView(off, gapParams(-2, -2));
        }
        return hrow(row);
    }

    private View favsRow() {
        return tilesRow(favs, "fav", "long-press OK on an app › add to favourites");
    }

    /** One horizontal row of app tiles; with nothing to show it's the hint, or null when there's no hint. */
    private View tilesRow(List<String> pkgs, String kind, String emptyHint) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (String pkg : pkgs) {
            Apps.App a = app(pkg);
            if (a == null || hidden.contains(pkg)) continue;
            row.addView(appTile(a, kind, tileH), gapParams(dp(tileW), dp(tileH)));
        }
        if (kind.equals("fav") && favCols > 0 && row.getChildCount() > favCols) { // wrap onto more lines, like the apps
            List<View> all = new ArrayList<>();
            for (int i = 0; i < row.getChildCount(); i++) all.add(row.getChildAt(i));
            row.removeAllViews();
            return grid(all, favCols);
        }
        if (row.getChildCount() == 0) {
            if (emptyHint == null) return null;
            TextView t = text(emptyHint, 12, theme.dimFg);
            t.setPadding(0, dp(6), 0, dp(6));
            row.addView(t);
        }
        return hrow(row);
    }

    private View appsGrid() {
        List<View> all = new ArrayList<>();
        for (Apps.App a : apps)
            if (listOf(a.pkg) == null && !hidden.contains(a.pkg)) all.add(appTile(a, "app", tileH));
        return grid(all, cols);
    }

    /** Tiles in lines of {@code n}. */
    private View grid(List<View> tiles, int n) {
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(SIDE), dp(2), dp(SIDE), 0);
        grid.setClipToPadding(false); // or the first column's focus zoom is cut on the left
        LinearLayout line = null, block = grid;
        if (centred) { // the lines stay flush with each other; the block as a whole sits in the middle
            block = new LinearLayout(this);
            block.setOrientation(LinearLayout.VERTICAL);
            block.setPadding(dp(GAP), 0, 0, 0);
            block.setClipToPadding(false); // or the first column's focus zoom is cut
            grid.setGravity(Gravity.CENTER_HORIZONTAL);
            grid.addView(block, new LinearLayout.LayoutParams(-2, -2));
        }
        for (int i = 0; i < tiles.size(); i++) {
            if (i % n == 0) {
                line = new LinearLayout(this);
                line.setOrientation(LinearLayout.HORIZONTAL);
                block.addView(line);
            }
            LinearLayout.LayoutParams lp = gapParams(dp(tileW), dp(tileH));
            lp.bottomMargin = dp(GAP);
            line.addView(tiles.get(i), lp);
        }
        return grid;
    }

    private LinearLayout.LayoutParams gapParams(int w, int h) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        lp.rightMargin = dp(GAP);
        return lp;
    }

    private static void noClip(View v) {
        if (!(v instanceof ViewGroup)) return;
        ViewGroup g = (ViewGroup) v;
        if (!(g instanceof ScrollView)) g.setClipChildren(false); // only the page scroll must clip (under the top bar)
        for (int i = 0; i < g.getChildCount(); i++) noClip(g.getChildAt(i));
    }

    /** Registers a focusable row (for the workspace markers) and returns it. */
    private View row(View v) {
        rows.add(v);
        return v;
    }

    // ---- status line (top bar) --------------------------------------------------------------------------------

    private void updateStatus() {
        if (statusTv == null) return;
        JSONArray st = config.optJSONArray("status");
        List<String> parts = new ArrayList<>();
        if (st != null && ha != null && "connected".equals(haStatus)) for (int i = 0; i < st.length(); i++) {
            JSONObject o = st.optJSONObject(i);
            String id = o == null ? null : o.optString("id", null);
            Ha.Ent e = id == null ? null : ha.ents.get(id);
            if (e == null || !e.available()) continue;
            String v;
            if (id.startsWith("weather.")) v = (Double.isNaN(e.temperature) ? "" : num(e.temperature) + "° ") + weather(e.state);
            else {
                String u = e.unit.startsWith("°") ? "°" : e.unit.equals("%") ? "%" : e.unit.isEmpty() ? "" : " " + e.unit;
                v = num(e.state) + u;
            }
            String name = o.optString("name", "");
            parts.add((name.isEmpty() ? "" : name.toLowerCase(Locale.ROOT) + " ") + v);
        }
        statusParts.clear();
        statusParts.addAll(parts);
        layoutStatus();
    }

    /**
     * Whole readings only: as many as fit between the row markers and the clock, the rest after the clock. Nothing is
     * cut mid-word unless a single reading is wider than the room there is.
     */
    private void layoutStatus() {
        if (statusTv == null || statusTv2 == null || clock == null) return;
        View left = (View) statusTv.getParent(), right = (View) haInfo.getParent();
        boolean laid = clock.getWidth() > 0;
        int room = clock.getLeft() - left.getLeft() - statusTv.getLeft() - statusTv.getPaddingLeft() - dp(24);
        int room2 = right.getLeft() - clock.getRight() - dp(48);
        int n = laid ? fitCount(statusParts, room, x -> statusTv.getPaint().measureText(x)) : statusParts.size();
        String a = String.join("   ", statusParts.subList(0, n)), b = String.join("   ", statusParts.subList(n, statusParts.size()));
        if (laid && room > 0 && statusTv.getMaxWidth() != room + statusTv.getPaddingLeft()) statusTv.setMaxWidth(room + statusTv.getPaddingLeft());
        if (!a.contentEquals(statusTv.getText())) statusTv.setText(a);
        if (!b.contentEquals(statusTv2.getText())) statusTv2.setText(b);
        if (laid) {
            statusTv2.setTranslationX(clock.getRight() + dp(24) - statusTv2.getLeft());
            if (room2 > 0 && statusTv2.getMaxWidth() != room2) statusTv2.setMaxWidth(room2);
            statusTv2.setVisibility(b.isEmpty() || room2 < dp(40) ? View.INVISIBLE : View.VISIBLE);
        }
    }

    /** How many of the parts, joined by three spaces, fit in {@code room}: at least one when there are any. */
    static int fitCount(List<String> parts, float room, java.util.function.ToDoubleFunction<String> width) {
        int n = 0;
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            sb.append(n == 0 ? "" : "   ").append(p);
            if (n > 0 && width.applyAsDouble(sb.toString()) > room) break;
            n++;
        }
        return n;
    }

    /** Home Assistant's weather states in words: "partlycloudy" -> "partly cloudy", "snowy-rainy" -> "snowy rainy". */
    static String weather(String state) {
        switch (state) {
            case "partlycloudy": return "partly cloudy";
            case "clear-night": return "clear";
            case "windy-variant": return "windy";
            case "lightning-rainy": return "thunderstorm";
            case "exceptional": return "warning";
            default: return state.replace('-', ' ');
        }
    }

    /** "23.06" -> "23.1", "40.0" -> "40", text stays text. */
    static String num(Object x) {
        try {
            double d = x instanceof Double ? (Double) x : Double.parseDouble(String.valueOf(x));
            double r = Math.round(d * 10) / 10.0;
            if (r == 0) r = 0; // no "-0"
            return r == Math.rint(r) ? String.valueOf((long) r) : String.valueOf(r);
        } catch (Exception e) {
            return String.valueOf(x);
        }
    }

    // ---- now playing --------------------------------------------------------------------------------------------

    private final MediaController.Callback mediaCb = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            nowChanged();
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            nowChanged();
        }

        @Override
        public void onSessionDestroyed() {
            pickSession(null);
        }
    };
    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsCb = this::pickSession;

    private void startMedia() {
        if (!config.optBoolean("now_playing", true)) return;
        msm = getSystemService(MediaSessionManager.class);
        if (msm == null) return;
        try {
            ComponentName cn = new ComponentName(this, MediaListener.class);
            msm.addOnActiveSessionsChangedListener(sessionsCb, cn, ui);
            mediaAllowed = true;
            pickSession(msm.getActiveSessions(cn));
        } catch (SecurityException e) {
            mediaAllowed = false; // not granted: no row, no cost
        }
    }

    private void stopMedia() {
        if (msm != null) try {
            msm.removeOnActiveSessionsChangedListener(sessionsCb);
        } catch (Exception ignored) {
        }
        setMedia(null);
    }

    /** The playing session wins; otherwise a paused one that still has a title. */
    private void pickSession(List<MediaController> list) {
        if (list == null) {
            if (msm == null || !mediaAllowed) return;
            try {
                list = msm.getActiveSessions(new ComponentName(this, MediaListener.class));
            } catch (Exception e) {
                return;
            }
        }
        MediaController best = null;
        for (MediaController c : list) {
            if (c.getPackageName().equals(getPackageName())) continue;
            PlaybackState ps = c.getPlaybackState();
            int st = ps == null ? 0 : ps.getState();
            if (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING) {
                best = c;
                break;
            }
            if (best == null && st == PlaybackState.STATE_PAUSED && title(c) != null) best = c;
        }
        setMedia(best);
    }

    private void setMedia(MediaController c) {
        if (media != null && c != null && media.getSessionToken().equals(c.getSessionToken())) {
            nowChanged();
            return;
        }
        if (media != null) media.unregisterCallback(mediaCb);
        media = c;
        if (media != null) media.registerCallback(mediaCb, ui);
        nowChanged();
    }

    private static String title(MediaController c) {
        MediaMetadata m = c == null ? null : c.getMetadata();
        CharSequence t = m == null ? null : m.getText(MediaMetadata.METADATA_KEY_TITLE);
        if (t == null && m != null) t = m.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        return t == null || t.toString().trim().isEmpty() ? null : t.toString().trim();
    }

    private boolean nowVisible() {
        if (!shown("now playing") || media == null || title(media) == null) return false;
        PlaybackState ps = media.getPlaybackState();
        int st = ps == null ? 0 : ps.getState();
        return st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_PAUSED || st == PlaybackState.STATE_BUFFERING;
    }

    /** Row appears/disappears with a re-render (never while a sheet is open); otherwise just the text changes. */
    private void nowChanged() {
        if (!built || !started) return;
        if (nowVisible() != nowShown) {
            if (!sheetOpen) render(focusKey());
        } else updateNow();
    }

    private void updateNow() {
        if (nowTitle == null || media == null) return;
        PlaybackState ps = media.getPlaybackState();
        boolean playing = ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
        String t = title(media);
        nowTitle.setText((playing ? "▶ " : "❚❚ ") + (t == null ? "" : t.toLowerCase(Locale.ROOT)));
        nowTitle.setTextColor(playing ? theme.accent : theme.fg);
        MediaMetadata m = media.getMetadata();
        CharSequence who = m == null ? null : m.getText(MediaMetadata.METADATA_KEY_ARTIST);
        if (who == null && m != null) who = m.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
        Apps.App a = app(media.getPackageName());
        String src = a == null ? media.getPackageName() : a.label;
        nowSub.setText(((who == null || who.length() == 0 ? "" : who + " · ") + src).toLowerCase(Locale.ROOT));
        // the cover: whatever picture the player put in its metadata, else the app's own icon
        Bitmap art = null;
        if (m != null) for (String key : new String[]{MediaMetadata.METADATA_KEY_ART, MediaMetadata.METADATA_KEY_ALBUM_ART,
                MediaMetadata.METADATA_KEY_DISPLAY_ICON}) {
            art = m.getBitmap(key);
            if (art != null) break;
        }
        String artKey = art != null ? "m:" + System.identityHashCode(art) : "i:" + media.getPackageName();
        if (nowArt != null && !artKey.equals(nowArtKey)) {
            nowArtKey = artKey;
            if (art != null) {
                int px = dp(56);
                float k = Math.min(1f, px * 2f / Math.max(art.getWidth(), art.getHeight())); // keep only what's drawn
                nowArt.setImageBitmap(k < 1f ? Bitmap.createScaledBitmap(art, Math.round(art.getWidth() * k),
                        Math.round(art.getHeight() * k), true) : art);
                nowArt.setPadding(0, 0, 0, 0);
            } else {
                try {
                    nowArt.setImageDrawable(getPackageManager().getApplicationIcon(media.getPackageName()));
                } catch (Exception e) {
                    nowArt.setImageDrawable(null);
                }
                nowArt.setPadding(dp(8), dp(8), dp(8), dp(8));
            }
        }
        updateNowProgress();
    }

    /** The bar and "12 min left": counted on from the player's last report while it plays, once a second. */
    private void updateNowProgress() {
        ui.removeCallbacks(nowTick);
        if (nowTime == null || media == null) return;
        PlaybackState ps = media.getPlaybackState();
        MediaMetadata m = media.getMetadata();
        long dur = m == null ? 0 : m.getLong(MediaMetadata.METADATA_KEY_DURATION);
        long pos = ps == null ? -1 : ps.getPosition();
        boolean playing = ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
        if (playing && pos >= 0 && ps.getLastPositionUpdateTime() > 0)
            pos += (long) ((android.os.SystemClock.elapsedRealtime() - ps.getLastPositionUpdateTime()) * ps.getPlaybackSpeed());
        boolean known = dur > 0 && pos >= 0;
        nowTrack.setVisibility(known ? View.VISIBLE : View.GONE);
        nowTime.setVisibility(known ? View.VISIBLE : View.GONE);
        if (!known) return;
        pos = Math.min(pos, dur);
        int pct = (int) (pos * 100 / dur);
        ((LinearLayout.LayoutParams) nowBar.getLayoutParams()).weight = pct;
        ((LinearLayout.LayoutParams) nowRest.getLayoutParams()).weight = 100 - pct;
        nowTrack.requestLayout();
        long left = (dur - pos) / 1000;
        nowTime.setText(left >= 3600 ? left / 3600 + " h " + left % 3600 / 60 + " min left"
                : left >= 60 ? left / 60 + " min left" : left + " s left");
        if (playing && started) ui.postDelayed(nowTick, 1000);
    }

    private View nowRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout b = box();
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER_VERTICAL);
        nowArt = new ImageView(this);
        nowArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        nowArt.setBackgroundColor(Theme.alpha(theme.fg, 0.08f));
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(dp(56), dp(56));
        ap.rightMargin = dp(10);
        b.addView(nowArt, ap);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        nowTitle = text("", 14, theme.fg);
        nowTitle.setSingleLine(true);
        nowTitle.setEllipsize(TextUtils.TruncateAt.END);
        nowSub = text("", 11, theme.dimFg);
        nowSub.setSingleLine(true);
        nowSub.setEllipsize(TextUtils.TruncateAt.END);
        nowSub.setPadding(0, dp(4), 0, 0);
        col.addView(nowTitle);
        col.addView(nowSub);
        LinearLayout track = new LinearLayout(this);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setBackgroundColor(Theme.alpha(theme.fg, 0.10f));
        track.addView(nowBar = new View(this), new LinearLayout.LayoutParams(0, -1, 0));
        track.addView(nowRest = new View(this), new LinearLayout.LayoutParams(0, -1, 100));
        nowBar.setBackgroundColor(theme.accent);
        nowTrack = track;
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, dp(3));
        tp.topMargin = dp(6);
        col.addView(track, tp);
        nowTime = text("", 10, theme.dimFg);
        nowTime.setPadding(0, dp(3), 0, 0);
        col.addView(nowTime);
        b.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
        tile(b, new Tile("now", this::openNow, this::playPause), true);
        row.addView(b, gapParams(dp(Math.max(tileW * 3 + GAP * 2, 380)), -2));
        return hrow(row);
    }

    /** OK: back to the app that's playing. */
    private void openNow() {
        if (media == null) return;
        PendingIntent pi = media.getSessionActivity();
        if (pi != null) try {
            ActivityOptions o = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
            pi.send(this, 0, null, null, null, null, o.toBundle());
            return;
        } catch (Exception ignored) {
        }
        Apps.App a = app(media.getPackageName());
        if (a != null) launch(a);
    }

    /** Long-press OK: play / pause. */
    private void playPause() {
        if (media == null) return;
        PlaybackState ps = media.getPlaybackState();
        if (ps != null && ps.getState() == PlaybackState.STATE_PLAYING) media.getTransportControls().pause();
        else media.getTransportControls().play();
    }

    // ---- continue watching (Jellyfin) ------------------------------------------------------------------------------

    /** The server from config "jellyfin", with the token from ⚙ › jellyfin; null when there's no server. */
    private Jellyfin jellyfin(boolean signedIn) {
        String base = config.optString("jellyfin", "").trim();
        if (base.isEmpty()) return null;
        String dev = prefs.getString("jf_device", null);
        if (dev == null) prefs.edit().putString("jf_device", dev = java.util.UUID.randomUUID().toString().replace("-", "")).apply();
        return new Jellyfin(base, signedIn ? prefs.getString("jf_token", null) : null, dev);
    }

    private String jellyfinState() {
        if (config.optString("jellyfin", "").trim().isEmpty()) return "not set up";
        if (prefs.getString("jf_token", null) == null) return "not signed in";
        return prefs.getString("jf_name", "signed in").toLowerCase(Locale.ROOT);
    }

    /** Asks Jellyfin what's half-watched and what's new (each time the home screen comes up); the rows follow. */
    private void fetchWatching() {
        Jellyfin jf = jellyfin(true);
        boolean cw = shown("continue watching"), ra = shown("recently added");
        if (jf == null || !cw && !ra) {
            setWatching(new ArrayList<>(), new ArrayList<>(), "");
            return;
        }
        if (prefs.getString("jf_token", null) == null) {
            setWatching(new ArrayList<>(), new ArrayList<>(), "not signed in to jellyfin · OK signs in");
            return;
        }
        String uid = prefs.getString("jf_uid", null);
        int w = Math.max(dp(watchW()), 320);
        io.execute(() -> {
            List<Jellyfin.Item> got = null, added = null;
            String note = "";
            try {
                String u = uid;
                if (u == null || u.isEmpty()) {
                    String me = jf.me();
                    ui.post(() -> prefs.edit().putString("jf_uid", me).apply());
                    u = me;
                }
                got = cw ? jf.continueWatching(u, 12, w) : new ArrayList<>();
                Set<String> there = new HashSet<>();
                for (Jellyfin.Item i : got) there.add(i.id);
                added = ra ? jf.latest(u, 12, w, there) : new ArrayList<>(); // nothing twice
            } catch (Jellyfin.Failed f) {
                // a refused sign-in won't fix itself: say so instead of showing the old tiles
                if (f.auth) got = added = new ArrayList<>();
                note = f.auth ? "jellyfin refused the sign-in · OK signs in again" : "jellyfin didn't answer · OK tries again";
            }
            List<Jellyfin.Item> list = got, fresh = added;
            String n = note;
            ui.post(() -> setWatching(list, fresh, n));
        });
    }

    /** A null list keeps what's there (the server just didn't answer this time). */
    private void setWatching(List<Jellyfin.Item> list, List<Jellyfin.Item> fresh, String note) {
        if (list == null) list = watching;
        if (fresh == null) fresh = added;
        if (!list.isEmpty() || !fresh.isEmpty()) note = ""; // tiles (even last time's) beat a passing error
        StringBuilder p = new StringBuilder(note);
        Set<String> keep = new HashSet<>();
        for (List<Jellyfin.Item> l : Arrays.asList(list, fresh)) {
            p.append('#');
            for (Jellyfin.Item i : l) {
                p.append('|').append(i.id).append(' ').append(i.pct).append(i.sub).append(i.image);
                keep.add(i.id + i.image);
            }
        }
        stills.keySet().retainAll(keep);
        if (p.toString().equals(watchPrint)) return;
        watchPrint = p.toString();
        watching = list;
        added = fresh;
        watchNote = note;
        // redrawn when the sheet closes, the home screen returns, or a tile stops being adjusted or moved
        if (!built || !started || sheetOpen || adjusting != null || moving != null) redrawPending = true;
        else render(focusKey());
    }

    /** Stills say more than banners: these tiles are a third wider than the app tiles, and 16:9. */
    private int watchW() {
        return tileW * 4 / 3;
    }

    private int watchH() {
        return watchW() * 9 / 16;
    }

    private View watchRow(List<Jellyfin.Item> items, String kind, boolean note) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        if (items.isEmpty() && note) { // a note you can act on: OK signs in, or asks again
            LinearLayout b = box();
            b.addView(text(watchNote, 12, theme.fg));
            boolean signIn = prefs.getString("jf_token", null) == null || watchNote.contains("sign");
            tile(b, new Tile(kind + ":note", signIn ? this::jellyfinSheet : () -> {
                watchPrint = "";
                fetchWatching();
            }, null), true);
            row.addView(b, gapParams(-2, -2));
        }
        for (Jellyfin.Item it : items) row.addView(watchTile(it, kind), gapParams(dp(watchW()), dp(watchH())));
        return hrow(row);
    }

    /** A still from the film or episode, its name on a dark band at the bottom, and how far in you are. */
    private View watchTile(Jellyfin.Item it, String kind) {
        FrameLayout v = new FrameLayout(this);
        boolean pics = !tiles.equals("text");
        if (pics) {
            ImageView img = new ImageView(this);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            v.addView(img, new FrameLayout.LayoutParams(-1, -1));
            String key = it.id + it.image;
            stillViews.put(key, img);
            Bitmap b = stills.get(key);
            if (b != null) img.setImageBitmap(b);
            else loadStill(it, key);
        }
        LinearLayout cap = new LinearLayout(this);
        cap.setOrientation(LinearLayout.VERTICAL);
        cap.setPadding(dp(7), dp(pics ? 12 : 6), dp(7), dp(7));
        if (pics) cap.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Theme.alpha(theme.darkerBg, 0.55f), Theme.alpha(theme.darkerBg, 0.92f)})); // stills often have a logo here
        TextView t = text(it.title, 11, theme.brightFg);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        cap.addView(t);
        if (!it.sub.isEmpty()) {
            TextView s = text(it.sub, 9, theme.fg);
            s.setSingleLine(true);
            s.setEllipsize(TextUtils.TruncateAt.END);
            cap.addView(s);
        }
        v.addView(cap, new FrameLayout.LayoutParams(-1, -2, pics ? Gravity.BOTTOM : Gravity.CENTER_VERTICAL));
        if (it.pct > 0) {
            LinearLayout track = new LinearLayout(this);
            track.setOrientation(LinearLayout.HORIZONTAL);
            track.setBackgroundColor(Theme.alpha(theme.fg, 0.25f));
            View bar = new View(this);
            bar.setBackgroundColor(theme.accent);
            track.addView(bar, new LinearLayout.LayoutParams(0, -1, it.pct));
            track.addView(new View(this), new LinearLayout.LayoutParams(0, -1, 100 - it.pct));
            v.addView(track, new FrameLayout.LayoutParams(-1, dp(3), Gravity.BOTTOM));
        }
        tile(v, new Tile(kind + ":" + it.id, () -> openWatch(it), () -> watchMenu(it, kind)), true);
        return v;
    }

    private void loadStill(Jellyfin.Item it, String key) {
        Jellyfin jf = jellyfin(true);
        if (jf == null || it.image.isEmpty() || !stillsLoading.add(key)) return;
        int w = dp(watchW()), h = dp(watchH());
        io.execute(() -> {
            Bitmap b = null;
            try {
                byte[] data = jf.bytes(it.image);
                if (data != null) b = toHardware(Apps.decode(data, w, h));
            } catch (Throwable ignored) {
            }
            Bitmap fb = b;
            ui.post(() -> {
                stillsLoading.remove(key);
                if (fb == null) return;
                stills.put(key, fb);
                ImageView iv = stillViews.get(key);
                if (iv != null) iv.setImageBitmap(fb);
            });
        });
    }

    /** The Jellyfin app the tiles open: config "jellyfin_app", or Erg, or the official Jellyfin app. */
    private String watchApp() {
        String own = config.optString("jellyfin_app", "").trim();
        PackageManager pm = getPackageManager();
        for (String p : own.isEmpty() ? new String[]{"dev.erg.tv", "dev.erg.tv.debug", "org.jellyfin.androidtv"} : new String[]{own})
            if (pm.getLeanbackLaunchIntentForPackage(p) != null || pm.getLaunchIntentForPackage(p) != null) return p;
        return null;
    }

    /**
     * OK: the item's page in Erg (or Jellyfin), where Resume is the first button. A plain intent to its start
     * activity with "ItemId", like the app's own home-screen channels use: a MAIN/launcher intent would only bring
     * the app back to where it was.
     */
    private void openWatch(Jellyfin.Item it) {
        String pkg = watchApp();
        if (pkg == null) return;
        PackageManager pm = getPackageManager();
        Intent l = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (l == null) l = pm.getLaunchIntentForPackage(pkg);
        if (l == null || l.getComponent() == null) return;
        try {
            startActivity(new Intent().setComponent(l.getComponent()).putExtra("ItemId", it.id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {
        }
    }

    private void watchMenu(Jellyfin.Item it, String kind) {
        String pkg = watchApp();
        Apps.App a = pkg == null ? null : app(pkg);
        List<String> items = Arrays.asList(
                "open in " + (a != null ? a.label.toLowerCase(Locale.ROOT) : pkg != null ? pkg : "… (no jellyfin app installed)"),
                "refresh the list", "hide this row");
        sheet(it.title, items, 0, i -> {
            closeSheet();
            if (i == 0) openWatch(it);
            else if (i == 1) {
                watchPrint = "";
                fetchWatching();
            } else {
                rowsOff.add(kind.equals("new") ? "recently added" : "continue watching");
                saveList("rows_off", new ArrayList<>(rowsOff));
                render(null);
            }
        }, null, this::closeSheet);
    }

    /** ⚙ › jellyfin: sign in with Quick Connect (a code you approve in Jellyfin), or sign out. */
    private void jellyfinSheet() {
        if (jellyfin(false) == null) {
            sheet("jellyfin", Arrays.asList("no server yet", "add \"jellyfin\": \"http://<server>:8096\" to the config"), 0,
                    i -> settings(), null, this::settings);
            return;
        }
        boolean in = prefs.getString("jf_token", null) != null;
        List<String> items = new ArrayList<>();
        items.add(in ? "sign in again with quick connect…" : "sign in with quick connect…");
        if (in) items.add("sign out");
        sheet("jellyfin · " + jellyfinState(), items, 0, i -> {
            if (i == 0) quickConnect();
            else {
                Jellyfin jf = jellyfin(true);
                if (jf != null) io.execute(() -> { // best effort: the server may be off
                    try {
                        jf.logout();
                    } catch (Jellyfin.Failed ignored) {
                    }
                });
                prefs.edit().remove("jf_token").remove("jf_uid").remove("jf_name").apply();
                watchPrint = "";
                fetchWatching();
                settings();
            }
        }, null, this::settings);
    }

    private void quickConnect() {
        Jellyfin jf = jellyfin(false);
        if (jf == null) return;
        sheet("jellyfin · quick connect", Arrays.asList("asking jellyfin for a code…"), 0, i -> {
        }, null, this::jellyfinSheet);
        int seq = sheetSeq;
        io.execute(() -> {
            try {
                String[] sc = jf.quickConnectStart();
                ui.post(() -> {
                    if (!sheetOpen || seq != sheetSeq) return;
                    String code = sc[1].length() == 6 ? sc[1].substring(0, 3) + " " + sc[1].substring(3) : sc[1];
                    sheet("quick connect · " + code, Arrays.asList("your code · " + code,
                            "in jellyfin · profile › quick connect", "waiting for the ok…"), 0, i -> {
                    }, null, this::jellyfinSheet);
                    pollQuickConnect(jf, sc[0], sheetSeq, System.currentTimeMillis() + 5 * 60_000);
                });
            } catch (Jellyfin.Failed f) {
                ui.post(() -> quickConnectFailed(seq, f.getMessage()));
            }
        });
    }

    /** Every 3 s while the code is on screen, for up to 5 minutes. */
    private void pollQuickConnect(Jellyfin jf, String secret, int seq, long until) {
        ui.postDelayed(() -> {
            if (!sheetOpen || seq != sheetSeq) return; // closed: stop asking
            io.execute(() -> {
                try {
                    String[] r = jf.quickConnectPoll(secret);
                    ui.post(() -> {
                        if (!sheetOpen || seq != sheetSeq) return;
                        if (r == null) {
                            if (System.currentTimeMillis() < until) pollQuickConnect(jf, secret, seq, until);
                            else quickConnectFailed(seq, "the code ran out · try again");
                            return;
                        }
                        prefs.edit().putString("jf_token", r[0]).putString("jf_uid", r[1]).putString("jf_name", r[2]).apply();
                        watchPrint = "";
                        fetchWatching();
                        sheet("jellyfin", Arrays.asList("signed in as " + r[2].toLowerCase(Locale.ROOT)), 0,
                                i -> settings(), null, this::settings);
                    });
                } catch (Jellyfin.Failed f) {
                    ui.post(() -> quickConnectFailed(seq, f.getMessage()));
                }
            });
        }, 3000);
    }

    private void quickConnectFailed(int seq, String why) {
        if (!sheetOpen || seq != sheetSeq) return;
        sheet("jellyfin · quick connect", Arrays.asList(why), 0, i -> jellyfinSheet(), null, this::jellyfinSheet);
    }

    // ---- TV inputs ----------------------------------------------------------------------------------------------

    /** HDMI etc. (pass-through inputs the TV hasn't hidden); config "inputs": false turns the row off. */
    private boolean refreshInputs() {
        List<TvInputInfo> now = new ArrayList<>();
        TvInputManager tim = config.optBoolean("inputs", true) ? getSystemService(TvInputManager.class) : null;
        if (tim != null) try {
            for (TvInputInfo i : tim.getTvInputList())
                if (i.isPassthroughInput() && i.getParentId() == null && !i.isHidden(this)) now.add(i);
        } catch (Exception ignored) {
        }
        now.sort((a, b) -> String.valueOf(a.loadLabel(this)).compareToIgnoreCase(String.valueOf(b.loadLabel(this))));
        boolean changed = now.size() != inputs.size();
        for (int i = 0; !changed && i < now.size(); i++) changed = !now.get(i).getId().equals(inputs.get(i).getId());
        inputs = now;
        return changed;
    }

    private View inputsRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        boolean anyIcon = false; // one input with a picture makes its tile taller: the plain ones then match it
        if (!tiles.equals("text")) for (TvInputInfo i : inputs) anyIcon |= icons.has("input:" + i.getId());
        for (TvInputInfo i : inputs) {
            String label = String.valueOf(i.loadLabel(this)).toLowerCase(Locale.ROOT);
            String name = inputName(i);
            String id = i.getId();
            Runnable menu = () -> iconMenu("input:" + id, name);
            if (icons.has("input:" + id) && !tiles.equals("text")) { // a picture was picked for it: a tile like the apps'
                AppTile t = new AppTile("input:" + id, name, new Tile("input:" + id, () -> openInput(id), menu), tileH);
                appTiles.put("input:" + id, t);
                row.addView(t.v, gapParams(dp(tileW), dp(tileH)));
                continue;
            }
            LinearLayout b = box();
            b.setMinimumWidth(dp(110));
            b.addView(text(name.equals(label) ? "input" : label, 11, theme.dimFg));
            b.addView(text(name, 14, theme.fg));
            tile(b, new Tile("input:" + id, () -> openInput(id), menu), true);
            b.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(b, gapParams(-2, anyIcon ? dp(tileH) : -2));
        }
        return hrow(row);
    }

    /** Switch source through the TV's own (system) live-TV app; the type matters, and other apps also claim it. */
    private void openInput(String id) {
        Intent i = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(TvContract.buildChannelUriForPassthroughInput(id), TvContract.Channels.CONTENT_ITEM_TYPE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        for (android.content.pm.ResolveInfo ri : getPackageManager().queryIntentActivities(i, 0))
            if ((ri.activityInfo.applicationInfo.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0) {
                i.setClassName(ri.activityInfo.packageName, ri.activityInfo.name);
                break;
            }
        try {
            startActivity(i);
        } catch (Exception ignored) {
        }
    }

    // ---- background / wallpaper ----------------------------------------------------------------------------------

    /** Theme colour, or config "wallpaper" (a URL, or a path on HA like /local/ksar/wall.jpg) under a theme-coloured veil. */
    private void applyBackground() {
        Drawable bg = new ColorDrawable(theme.bg);
        if (wall != null) {
            float dim = wallDim();
            bg = new LayerDrawable(new Drawable[]{new BitmapDrawable(getResources(), wall),
                    new ColorDrawable(Theme.alpha(theme.bg, Math.max(0f, Math.min(1f, dim))))});
        }
        root.setBackground(bg);
        getWindow().setBackgroundDrawable(new ColorDrawable(theme.bg));
    }

    private float wallDim() {
        try {
            return Float.parseFloat(prefs.getString("wall_dim", ""));
        } catch (Exception e) {
            return (float) config.optDouble("wallpaper_dim", 0.78);
        }
    }

    /** ⚙ › wallpaper: "" follows the config, "none" turns it off, "file:<path>" is a picture from the collection. */
    private void loadWallpaper() {
        String own = prefs.getString("wall", "");
        boolean file = own.startsWith("file:");
        String url = own.equals("none") ? "" : file ? own : url(config.optString("wallpaper", ""));
        if (url.equals(wallKey)) return;
        wallKey = url;
        if (url.isEmpty()) {
            wall = null;
            if (built) applyBackground();
            return;
        }
        int sw = getResources().getDisplayMetrics().widthPixels, sh = getResources().getDisplayMetrics().heightPixels;
        File cache = file ? new File(own.substring(5)) : new File(getCacheDir(), "wall-" + Integer.toHexString(url.hashCode()));
        io.execute(() -> {
            boolean ok = false;
            try {
                File[] old = getCacheDir().listFiles((d, n) -> n.startsWith("wall-") && !n.equals(cache.getName()));
                if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
                    f.delete();
                if (file && !cache.exists()) return;
                if (!cache.exists()) {
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(5000);
                    c.setReadTimeout(15000);
                    if (c.getResponseCode() != 200) return;
                    File tmp = new File(cache.getPath() + ".part");
                    try (InputStream in = c.getInputStream(); java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                        byte[] buf = new byte[16384];
                        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                    }
                    //noinspection ResultOfMethodCallIgnored
                    tmp.renameTo(cache);
                }
                Bitmap out = Walls.cover(cache, sw, sh); // centre-cropped to the screen
                if (out == null) {
                    //noinspection ResultOfMethodCallIgnored
                    cache.delete(); // not an image: fetch it again next time
                    return;
                }
                Bitmap hw = toHardware(out);
                ok = true;
                ui.post(() -> {
                    if (!url.equals(wallKey)) return;
                    if (wallTrying) { // another picture is being tried on: this one is what Back returns to
                        wallBefore = hw;
                        return;
                    }
                    wall = hw;
                    if (built) applyBackground();
                });
            } catch (Throwable ignored) {
            } finally {
                if (!ok) ui.post(() -> {
                    if (url.equals(wallKey)) wallKey = ""; // try again the next time the home screen comes up
                });
            }
        });
    }

    // ---- tiles ------------------------------------------------------------------------------------------------

    /** Hyprland-style frame: square, thin muted border, accent border when focused (yellow while moving/adjusting). */
    private void tile(View v, Tile t, boolean filled) {
        v.setTag(t);
        v.setFocusable(true);
        v.setClickable(false);
        if (filled) { // every tile follows ⚙ › tile background: apps, lights, inputs, now playing
            t.bare = tileFill == 0;
            v.setBackgroundColor(Theme.alpha(theme.lighterBg, tileFill / 100f));
        }
        v.setForeground(border(t.bare || !borders ? 0 : theme.muted, 1));
        v.setOnFocusChangeListener((x, has) -> {
            restyle(x);
            if (filled) x.animate().scaleX(has ? ZOOM : 1f).scaleY(has ? ZOOM : 1f).setDuration(110).start();
        });
    }

    private void restyle(View v) {
        if (v == null || !(v.getTag() instanceof Tile)) return;
        Tile t = (Tile) v.getTag();
        boolean special = (moving != null && t.key.equals(keyOf(moving)))
                || (adjusting != null && t.key.equals("light:" + adjusting.id));
        boolean f = v.hasFocus() || v.isFocused();
        v.setForeground(border(special ? theme.yellow : f ? (borders ? theme.accent : theme.muted) : t.bare || !borders ? 0 : theme.muted, f || special ? 2 : 1));
    }

    private GradientDrawable border(int color, float widthDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(0);
        g.setStroke(dp(widthDp), color);
        return g;
    }

    private LinearLayout box() {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setPadding(dp(10), dp(7), dp(10), dp(8));
        return b;
    }

    private final class AppTile {
        final String key;
        final FrameLayout v;
        final ImageView image;
        final TextView label;
        final int h; // dp

        AppTile(String key, String name, Tile t, int h) {
            this.key = key;
            this.h = h;
            v = new FrameLayout(HomeActivity.this);
            image = new ImageView(HomeActivity.this);
            image.setScaleType(ImageView.ScaleType.FIT_XY);
            v.addView(image, new FrameLayout.LayoutParams(-1, -1));
            boolean textOnly = tiles.equals("text");
            label = text(name, textOnly ? 12 : 11, theme.fg);
            label.setGravity(Gravity.CENTER);
            label.setMaxLines(textOnly ? 2 : 1);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setPadding(dp(8), 0, dp(8), textOnly ? 0 : dp(h * 0.1f));
            v.addView(label, new FrameLayout.LayoutParams(-1, -2, textOnly ? Gravity.CENTER : Gravity.BOTTOM));
            tile(v, t, true);
            show(key);
        }

        void show(String key) {
            if (tiles.equals("text")) {
                image.setVisibility(View.GONE);
                return;
            }
            Bitmap b = art.get(key);
            if (b != null) {
                image.setScaleType(ImageView.ScaleType.FIT_XY);
                image.setPadding(0, 0, 0, 0);
                image.setImageBitmap(b);
                label.setVisibility(View.GONE);
                return;
            }
            Bitmap i = art.get("i:" + key);
            if (i != null) {
                image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                image.setPadding(0, dp(h * 0.12f), 0, dp(h * 0.36f));
                image.setImageBitmap(i);
            }
            label.setVisibility(View.VISIBLE);
        }
    }

    private View appTile(Apps.App a, String kind, int h) {
        AppTile t = new AppTile(a.pkg, a.label.toLowerCase(Locale.ROOT),
                new Tile(kind + ":" + a.pkg, () -> launch(a), () -> appMenu(a, kind.equals("recent"))), h);
        AppTile prev = appTiles.put(a.pkg, t);
        if (prev != null) twinTiles.add(prev);
        if (isNew(a.pkg)) {
            TextView b = text("new", 10, theme.bg);
            b.setBackgroundColor(theme.accent);
            b.setPadding(dp(5), 0, dp(5), dp(1));
            b.setTag("new");
            t.v.addView(b, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END));
        }
        return t.v;
    }

    private final Map<String, Long> installedAt = new HashMap<>(); // package → first install time, 0 = unknown
    private static final long NEW_FOR = 3 * 24 * 3600_000L;

    /** Installed in the last 3 days, after ksar itself, and not opened from ksar yet. */
    private boolean isNew(String pkg) {
        Long at = installedAt.get(pkg);
        if (at == null) {
            try {
                at = getPackageManager().getPackageInfo(pkg, 0).firstInstallTime;
            } catch (Exception e) {
                at = 0L;
            }
            installedAt.put(pkg, at);
        }
        Long own = installedAt.get(getPackageName());
        if (own == null) {
            try {
                own = getPackageManager().getPackageInfo(getPackageName(), 0).firstInstallTime;
            } catch (Exception e) {
                own = 0L;
            }
            installedAt.put(getPackageName(), own);
        }
        return newApp(at, own, System.currentTimeMillis()) && !prefs.getStringSet("opened_new", Collections.emptySet()).contains(pkg);
    }

    static boolean newApp(long installed, long ksarInstalled, long now) {
        return installed > ksarInstalled && now - installed < NEW_FOR;
    }

    /** Opened once: the mark goes, from every tile of the app. */
    private void seenNew(String pkg) {
        if (!isNew(pkg)) return;
        Set<String> s = new HashSet<>();
        long now = System.currentTimeMillis();
        for (String p : prefs.getStringSet("opened_new", Collections.emptySet())) { // keep only marks that still matter
            Long at = installedAt.get(p);
            if (at != null && now - at < NEW_FOR) s.add(p);
        }
        s.add(pkg);
        prefs.edit().putStringSet("opened_new", s).apply();
        List<AppTile> all = new ArrayList<>(twinTiles);
        if (appTiles.get(pkg) != null) all.add(appTiles.get(pkg));
        for (AppTile t : all) {
            if (!t.key.equals(pkg)) continue;
            View b = t.v.findViewWithTag("new");
            if (b != null) t.v.removeView(b);
        }
    }

    private interface Art {
        Bitmap[] load() throws Exception;
    }

    /** Decode missing banners or icons off the UI thread, one by one. The "text" style needs none. */
    private void loadArt() {
        if (tiles.equals("text")) return;
        boolean icons = tiles.equals("icons");
        String pack = tiles.startsWith("pack:") ? tiles.substring(5) : null;
        File dir = new File(getCacheDir(), "art");
        List<Apps.App> all = apps;
        PackageManager pm = getPackageManager();
        boolean queued = false;
        for (Apps.App a : apps) {
            int w = dp(tileW), h = dp(tileH), icon = dp(tileH * 0.52f);
            JSONObject o = override(a.pkg);
            String custom = o == null ? "" : url(o.optString("banner", ""));
            String own = this.icons.optString(a.pkg, "");
            queued |= queueArt(a.pkg, () -> {
                if (!icons) return Apps.art(pm, a, all, dir, w, h, icon, own, custom, pack);
                Bitmap[] r = own.isEmpty() ? null : Apps.chosen(pm, a.pkg, Apps.base(pm, a.pkg), dir, w, h, icon, own, false);
                return r != null ? r : new Bitmap[]{null, Apps.iconArt(pm, a, dir, icon)};
            });
        }
        for (TvInputInfo in : inputs) {
            String key = "input:" + in.getId(), own = this.icons.optString(key, ""), name = inputArt(in.getId());
            int w = dp(tileW), h = dp(tileH), icon = dp(tileH * 0.52f);
            if (!own.isEmpty()) queueArt(key, () -> Apps.chosen(pm, name, name + "-0", dir, w, h, icon, own, false));
        }
        if (queued && pack != null) io.execute(Apps::forgetPack); // the pack's index is only needed while drawing
    }

    private boolean queueArt(String key, Art from) {
        if (!appTiles.containsKey(key) || art.containsKey(key) || art.containsKey("i:" + key) || !loading.add(key)) return false;
        int gen = artGen;
        io.execute(() -> {
            Bitmap b = null, i = null;
            try {
                Bitmap[] r = from.load();
                if (r != null) {
                    b = toHardware(r[0]);
                    i = toHardware(r[1]);
                }
            } catch (Throwable t) { // out of memory, or the app went away meanwhile: the tile keeps its name
                b = i = null;
            }
            final Bitmap fb = b, fi = i;
            ui.post(() -> {
                if (gen != artGen) return; // size or style changed meanwhile
                loading.remove(key);
                if (fb != null) art.put(key, fb);
                else if (fi != null) art.put("i:" + key, fi);
                AppTile t = appTiles.get(key);
                if (t != null) t.show(key);
                for (AppTile tw : twinTiles) if (tw.key.equals(key)) tw.show(key);
            });
        });
        return true;
    }

    /** Pixels live only in the GPU buffer, not also in our heap (the GPU needs its copy for drawing anyway). */
    private static Bitmap toHardware(Bitmap b) {
        if (b == null) return null;
        Bitmap h = b.copy(Bitmap.Config.HARDWARE, false);
        if (h == null) return b;
        b.recycle();
        return h;
    }

    private final class LightTile {
        final String id, room, name;
        private long expectAt, flashUntil, askedAt;
        private double asked; // what was last asked for while adjusting: brightness, target, position or volume
        private int askedTone; // the white or colour last asked for (a Tone stop)
        private long askedToneAt;
        private String flash;
        final LinearLayout v;
        final TextView roomTv, stateTv, nameTv;
        final View bar, rest;
        final Swatches swatches;

        LightTile(String id, String room, String name) {
            this.id = id;
            this.room = room;
            this.name = name;
            v = box();
            v.setMinimumWidth(dp(150));
            LinearLayout top = new LinearLayout(HomeActivity.this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            roomTv = text(room.toLowerCase(Locale.ROOT), 11, theme.dimFg);
            top.addView(roomTv, new LinearLayout.LayoutParams(0, -2, 1));
            stateTv = text("", 11, theme.dimFg);
            stateTv.setPadding(dp(10), 0, 0, 0);
            top.addView(stateTv);
            v.addView(top, new LinearLayout.LayoutParams(-1, -2));
            nameTv = text(name.toLowerCase(Locale.ROOT), 14, theme.fg);
            nameTv.setSingleLine(true);
            v.addView(nameTv);
            LinearLayout track = new LinearLayout(HomeActivity.this);
            track.setOrientation(LinearLayout.HORIZONTAL);
            track.setBackgroundColor(Theme.alpha(theme.fg, 0.10f));
            bar = new View(HomeActivity.this);
            rest = new View(HomeActivity.this);
            track.addView(bar, new LinearLayout.LayoutParams(0, -1, 0));
            track.addView(rest, new LinearLayout.LayoutParams(0, -1, 100));
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, dp(4));
            tp.topMargin = dp(6);
            v.addView(track, tp);
            swatches = new Swatches(); // the light's whites and colours, shown while it is being adjusted
            swatches.setVisibility(View.GONE);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, dp(6));
            sp.topMargin = dp(4);
            v.addView(swatches, sp);
            // long-press: adjust it (hold OK once more to move the tile); what has nothing to adjust goes straight to moving
            tile(v, new Tile("light:" + id, () -> act(this), domain(id).equals("lock") ? () -> lockMenu(this) : () -> {
                if (adjustable(id)) startAdjust(this);
                else startMove("light:" + id);
            }), true);
        }

        /** After OK: if HA hasn't reported any change within 6 s, say so on the tile. */
        void expect() {
            final long at = System.currentTimeMillis();
            expectAt = at;
            ui.postDelayed(() -> {
                Ha.Ent e = ent(id);
                if (expectAt == at && e != null && e.changedAt < at) flash("no response");
            }, 6000);
        }

        void flash(String msg) {
            flash = msg;
            final long until = System.currentTimeMillis() + 4000;
            flashUntil = until;
            update();
            ui.postDelayed(() -> {
                if (flashUntil == until) {
                    flash = null;
                    update();
                }
            }, 4000);
        }

        void update() {
            Ha.Ent e = ent(id);
            boolean adj = adjusting == this, recent = adj && System.currentTimeMillis() - askedAt < 2500;
            String d = domain(id), st, adjVal = null;
            int pct = 0, lit = theme.yellow; // lit: a light's own colour, for the bar, the figures and the tile's tint
            int[] stops = {};
            int stopAt = -1;
            boolean on = false;
            if (prefs.getString("token", null) == null) st = "—";
            else if (e == null) st = "…";
            else if (!e.available()) st = "offline";
            else if (SWITCHY.contains(d)) {
                if (e.on()) {
                    on = true;
                    pct = e.pct() < 0 ? 100 : e.pct();
                    st = e.pct() < 0 ? "on" : e.pct() + "%";
                } else st = "off";
                if (recent) { // show the stop just asked for, not HA's lagging report
                    on = asked > 0;
                    pct = (int) asked;
                }
                adjVal = !on ? "off" : e.dim ? pct + "%" : "on";
                if (d.equals("light")) {
                    stops = tones(e);
                    boolean asking = adj && System.currentTimeMillis() - askedToneAt < 2500;
                    int c = !on ? -1 : e.rgb >= 0 ? e.rgb : e.kelvin > 0 ? Tone.kelvinRgb(e.kelvin) : -1;
                    String tone = !on ? "—" : e.kelvin > 0 ? e.kelvin + "k" : hueOf(e) >= 0 ? Tone.name(-1 - Math.round(hueOf(e))) : "—";
                    if (on) stopAt = Tone.nearest(stops, e.kelvin, hueOf(e));
                    if (asking) { // show the stop just asked for, not HA's lagging report
                        for (int i = 0; i < stops.length; i++) if (stops[i] == askedTone) stopAt = i;
                        c = Tone.rgb(askedTone);
                        tone = Tone.name(askedTone);
                        on = true;
                        if (adjVal.equals("off")) adjVal = "on";
                    }
                    if (c >= 0) lit = 0xff000000 | Tone.legible(c, theme.dark);
                    if (stops.length > 1) adjVal += " · " + tone; // up/down changes it: say where it is
                }
            } else if (d.equals("scene") || d.endsWith("button")) st = "run";
            else if (d.equals("script")) st = (on = e.on()) ? "running" : "run";
            else if (d.equals("vacuum")) {
                on = "cleaning".equals(e.state) || "returning".equals(e.state);
                st = e.state.replace('_', ' ');
            } else if (d.equals("climate")) { // "21.5° → 22°": the room now, then what it's set to
                on = !"off".equals(e.state);
                double target = recent ? asked : e.temperature;
                String now = Double.isNaN(e.current) ? "" : num(e.current) + "°";
                st = !on ? (now.isEmpty() ? "off" : now + " · off") : Double.isNaN(target) ? now + " " + e.state
                        : (now.isEmpty() ? "" : now + " → ") + num(target) + "°";
                if (!Double.isNaN(target) && e.maxT > e.minT)
                    pct = (int) Math.round((target - e.minT) * 100 / (e.maxT - e.minT));
                adjVal = Double.isNaN(target) ? "—" : num(target) + "°";
            } else if (d.equals("cover")) { // the bar is how far open it is
                on = !"closed".equals(e.state);
                int p = recent ? (int) asked : e.position;
                pct = p >= 0 ? p : on ? 100 : 0;
                st = e.state.endsWith("ing") || p < 0 ? e.state : p == 0 ? "closed" : p + "% open";
                adjVal = p >= 0 ? p + "%" : e.state;
            } else if (d.equals("media_player")) { // the bar is the volume
                on = "playing".equals(e.state);
                int vol = recent ? (int) asked : e.volume < 0 ? -1 : (int) Math.round(e.volume * 100);
                pct = Math.max(0, vol);
                st = (on ? "▶ " : "") + e.state.replace('_', ' ') + (vol >= 0 && !"off".equals(e.state) ? " · " + vol + "%" : "");
                adjVal = vol >= 0 ? "vol " + vol + "%" : "no volume";
            } else if (d.equals("lock")) { // unlocked or jammed is what needs noticing
                on = !"locked".equals(e.state);
                st = e.state;
            } else if (d.equals("binary_sensor")) {
                on = e.on();
                st = sensorWord(e.deviceClass, on);
            } else st = e.state + (e.unit.isEmpty() ? "" : " " + e.unit);
            if (adj) st = "◀ " + (adjVal == null ? "" : adjVal) + " ▶";
            // the longer text takes the room's place, so the tile keeps its width and its neighbours stay put
            roomTv.setVisibility(adj ? View.GONE : View.VISIBLE);
            v.setMinimumWidth(adj && adjustW > 0 ? adjustW : dp(150));
            boolean bad = flash != null && !adj;
            if (bad) st = flash;
            stateTv.setText(st);
            // a light that's on shows its own colour (HA gives one for white lights too: warm whites come out amber):
            // in the bar as it is, and in the words nudged towards the text colour so a deep blue still reads
            int ink = on ? 0xff000000 | Tone.mix(lit, theme.brightFg, 0.25f) : theme.yellow;
            stateTv.setTextColor(bad ? theme.red : adj || on ? ink : theme.dimFg);
            nameTv.setTextColor(on ? ink : theme.fg);
            v.setAlpha(e != null && !e.available() ? 0.45f : 1f);
            bar.setBackgroundColor(lit);
            // what "turn all off" would turn off stands out from the rest of the row: the tile takes a little of the colour
            boolean tinted = on && SWITCHY.contains(d);
            if (v.getTag() instanceof Tile && !((Tile) v.getTag()).bare)
                v.setBackgroundColor(Theme.alpha(tinted ? Tone.mix(theme.lighterBg, lit, 0.14f) : theme.lighterBg, tileFill / 100f));
            boolean picking = adj && stops.length > 1;
            swatches.show(picking ? stops : null, stopAt);
            // the blocks hang below the row, into the gap before the next one, so the page under it doesn't jump
            if (v.getLayoutParams() instanceof LinearLayout.LayoutParams)
                ((LinearLayout.LayoutParams) v.getLayoutParams()).bottomMargin = picking ? -dp(10) : 0;
            boolean scaled = SWITCHY.contains(d) || d.equals("climate") || d.equals("cover") || d.equals("media_player");
            if (!scaled) pct = on ? 100 : 0;
            pct = Math.max(0, Math.min(100, pct));
            boolean full = on || d.equals("cover") || d.equals("media_player"); // a closed blind or a paused speaker still has a level
            ((LinearLayout.LayoutParams) bar.getLayoutParams()).weight = full ? pct : 0;
            ((LinearLayout.LayoutParams) rest.getLayoutParams()).weight = full ? 100 - pct : 100;
            bar.requestLayout();
        }
    }

    /** A light's whites and colours as a row of small blocks; the one it is at stands taller. */
    private final class Swatches extends View {
        private final android.graphics.Paint paint = new android.graphics.Paint();
        private int[] stops = {};
        private int at = -1;

        Swatches() {
            super(HomeActivity.this);
        }

        void show(int[] s, int at) {
            setVisibility(s == null ? View.GONE : View.VISIBLE);
            if (s == null) return;
            stops = s;
            this.at = at;
            invalidate();
        }

        @Override
        protected void onDraw(android.graphics.Canvas c) {
            int n = stops.length;
            if (n == 0) return;
            float gap = dp(1), each = (getWidth() - gap * (n - 1)) / n, h = getHeight();
            for (int i = 0; i < n; i++) {
                paint.setColor(0xff000000 | Tone.legible(Tone.rgb(stops[i]), theme.dark));
                float x = i * (each + gap);
                c.drawRect(x, i == at ? 0 : h * 0.5f, x + each, h, paint);
            }
        }
    }

    /** A binary sensor's state in words: a door is open or closed, motion is detected or clear. */
    static String sensorWord(String cls, boolean on) {
        switch (cls) {
            case "door": case "garage_door": case "window": case "opening":
                return on ? "open" : "closed";
            case "motion": case "occupancy": case "presence": case "moving": case "sound": case "vibration":
                return on ? "detected" : "clear";
            case "moisture":
                return on ? "wet" : "dry";
            case "lock":
                return on ? "unlocked" : "locked";
            case "smoke": case "gas": case "carbon_monoxide": case "safety": case "problem": case "tamper":
                return on ? "alert" : "ok";
            default:
                return on ? "on" : "off";
        }
    }

    private void startAdjust(LightTile t) {
        if (ent(t.id) == null) return;
        adjusting = t;
        adjustW = t.v.getWidth();
        t.update();
        restyle(t.v);
        updateHint();
    }

    private void startMove(String what) {
        moving = what;
        restyle(findTile(keyOf(what)));
        updateHint();
    }

    /**
     * The line at the bottom of the screen: which keys do what while a tile is being adjusted or moved (the yellow
     * border alone doesn't say), or a remark that passes after a few seconds.
     */
    private void updateHint() {
        if (hintTv == null) return;
        String s = null;
        boolean mode = adjusting != null || moving != null;
        if (adjusting != null) s = adjustHint(domain(adjusting.id), toneWord(adjusting));
        else if (moving != null) s = "◀ ▶ move · OK done";
        else if (noteText != null && System.currentTimeMillis() < noteUntil) s = noteText;
        hintTv.setVisibility(s == null ? View.GONE : View.VISIBLE);
        if (s == null) return;
        hintTv.setText(s);
        hintTv.setForeground(border(mode ? theme.yellow : theme.muted, 1));
    }

    static String adjustHint(String domain, String upDown) {
        String what = domain.equals("climate") ? "target" : domain.equals("cover") ? "position"
                : domain.equals("media_player") ? "volume" : "brightness";
        return "◀ ▶ " + what + (upDown == null ? "" : " · ▲ ▼ " + upDown) + " · OK done · hold OK to move the tile";
    }

    /** Says something at the bottom of the screen for a few seconds. */
    private void note(String s) {
        noteText = s;
        final long until = noteUntil = System.currentTimeMillis() + 5000;
        updateHint();
        ui.postDelayed(() -> {
            if (noteUntil == until) {
                noteText = null;
                updateHint();
            }
        }, 5000);
    }

    private void endModes() {
        LightTile a = adjusting;
        String m = moving;
        adjusting = null;
        moving = null;
        if (a != null) {
            a.update();
            restyle(a.v);
        }
        if (m != null) restyle(findTile(keyOf(m)));
        updateHint();
        if (redrawPending && built && started && !sheetOpen) render(focusKey()); // a list that came in meanwhile
    }

    // ---- settings sheets --------------------------------------------------------------------------------------

    /** ⚙: sections of "name · value" lines. Sub-menus come back here (Back, or after a pick), so several things can be set in one go. */
    private void settings() {
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        java.util.function.BiConsumer<String, Runnable> add = (name, act) -> {
            items.add(name);
            acts.add(act);
        };
        add.accept("# look", null);
        add.accept("theme · " + theme.name, this::themes);
        add.accept("wallpaper · " + wallName(), this::wallSheet);
        add.accept("text size · " + FONTS[fontAt()], () -> {
            sheetMark = fontAt();
            sheet("text size", Arrays.asList(FONTS), fontAt(), i -> {
                prefs.edit().putString("font", FONTS[i]).apply();
                relook();
            }, null, this::settings);
        });
        add.accept("app size · " + sizeName(), this::sizes);
        add.accept("tiles · " + tilesName(tiles), this::tileStyles);
        add.accept("tile background · " + (tileFill == 0 ? "none" : tileFill + "%"), this::tileFills);
        add.accept("tile borders · " + (borders ? "always" : "focused only"), () -> {
            prefs.edit().putString("borders", borders ? "focused" : "always").apply();
            relook();
        });
        add.accept("# home screen", null);
        add.accept("favourites · " + (favCols == 0 ? "one row" : favCols + " per row"), this::favSizes);
        add.accept("apps on a short page · " + (pinApps ? "at the bottom" : "under the rows above"), () -> {
            prefs.edit().putString("pin", pinApps ? "top" : "bottom").apply();
            relook();
        });
        add.accept("row markers · " + (showMarkers ? "shown" : "hidden"), () -> {
            prefs.edit().putString("markers", showMarkers ? "hidden" : "shown").apply();
            relook();
        });
        add.accept("alignment · " + (centred ? "centre" : "left"), () -> {
            prefs.edit().putString("align", centred ? "left" : "centre").apply();
            relook();
        });
        add.accept(lightsName() + " · " + lightDefs().size() + " shown", this::lightsSheet);
        add.accept("jellyfin · " + jellyfinState(), this::jellyfinSheet);
        add.accept("rows · " + (ROWS.length - rowsOff.size()) + " of " + ROWS.length, () -> rowsSheet(0));
        add.accept("row order", () -> orderSheet(0));
        add.accept("all apps", () -> allApps(0));
        add.accept("hidden apps · " + hidden.size(), this::hiddenApps);
        add.accept("phone apps · " + (phoneApps() ? "shown" : "not shown"), () -> {
            prefs.edit().putBoolean("phone", !phoneApps()).apply();
            closeSheet();
            if (refreshApps()) render("settings");
            settings();
        });
        add.accept("at power-on · " + autoName(prefs.getString("auto", "")), this::autoSheet);
        add.accept("home button · " + (HomeButton.on(this) ? "opens ksar" : "android decides"), this::homeButtonSheet);
        long left = SleepReceiver.minutesLeft(this);
        add.accept("sleep timer · " + (left < 0 ? "off" : "in " + mins(left)), this::sleepSheet);
        add.accept("# system", null);
        add.accept("update · " + (update != null ? update.version + " available" : "v" + Updater.installedVersion(this)), this::updateSheet);
        add.accept("backup · save or restore", this::backupSheet);
        add.accept("reload config", () -> {
            closeSheet();
            File[] art = new File(getCacheDir(), "art").listFiles((d, n) -> n.contains("-u")); // downloaded banners
            File[] walls = getCacheDir().listFiles((d, n) -> n.startsWith("wall-"));
            io.execute(() -> {
                for (File[] fs : new File[][]{art, walls})
                    if (fs != null) for (File f : fs) //noinspection ResultOfMethodCallIgnored
                        f.delete();
                Apps.retryDownloads();
            });
            appsPrint = null;
            wallKey = "";
            forceConfig = true; // apply it even if the file itself is unchanged: the images may be new
            fetchConfig();
        });
        add.accept("android settings", () -> {
            closeSheet();
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ignored) {
            }
        });
        add.accept("about", this::about);
        if (settingsAt <= 0 || settingsAt >= items.size()) settingsAt = 1;
        sheet("settings", items, settingsAt, i -> {
            settingsAt = i;
            acts.get(i).run();
        }, null, this::closeSheet);
    }

    // ---- what the lights row shows ----------------------------------------------------------------------------

    private List<String[]> lightCands = new ArrayList<>(); // {entity, room, name}: the row's own first, then the rest of HA
    private boolean lightsDirty;
    private static final String SENSORS = "'door','garage_door','window','opening','motion','occupancy','moisture','smoke','gas','carbon_monoxide'";
    private static final String PICKABLE = "'light','switch','fan','input_boolean','scene','script','button','input_button','vacuum','climate','cover','media_player','lock'";

    /** ⚙ › lights: asks Home Assistant what there is (one small request), then a tick list. */
    private void lightsSheet() {
        String base = prefs.getString("ha", null), token = prefs.getString("token", null);
        sheet(lightsName(), Arrays.asList("asking home assistant…"), 0, i -> {
        }, null, this::settings);
        int seq = sheetSeq;
        Set<String> never = new HashSet<>();
        JSONArray nv = config.optJSONArray("never");
        if (nv != null) for (int i = 0; i < nv.length(); i++) never.add(nv.optString(i));
        io.execute(() -> {
            List<String[]> found = new ArrayList<>();
            boolean ok = false;
            if (base != null && token != null) try {
                HttpURLConnection c = (HttpURLConnection) new URL(base + "/api/template").openConnection();
                c.setConnectTimeout(4000);
                c.setReadTimeout(8000);
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Authorization", "Bearer " + token);
                c.setRequestProperty("Content-Type", "application/json");
                String tpl = "{% for s in states if s.domain in [" + PICKABLE + "] or s.domain == 'binary_sensor' and s.attributes.get('device_class') in [" + SENSORS + "] %}{{ s.entity_id }}\t{{ area_name(s.entity_id) or '' }}\t{{ s.name }}\n{% endfor %}";
                c.getOutputStream().write(json("template", tpl).toString().getBytes(StandardCharsets.UTF_8));
                if (c.getResponseCode() == 200) {
                    for (String line : read(c.getInputStream()).split("\n")) {
                        String[] f = line.split("\t", 3);
                        if (f.length == 3 && f[0].trim().indexOf('.') > 0 && !never.contains(f[0].trim()))
                            found.add(new String[]{f[0].trim(), f[1].trim().toLowerCase(Locale.ROOT), f[2].trim().toLowerCase(Locale.ROOT)});
                    }
                    ok = true;
                }
                c.disconnect();
            } catch (Exception ignored) {
            }
            found.sort((x, y) -> { // by room (the ones without a room last), then by name
                int r = (x[1].isEmpty() ? "~" : x[1]).compareTo(y[1].isEmpty() ? "~" : y[1]);
                return r != 0 ? r : x[2].compareTo(y[2]);
            });
            boolean reached = ok;
            ui.post(() -> {
                if (!sheetOpen || seq != sheetSeq) return;
                List<String[]> all = new ArrayList<>(lightDefs());
                Set<String> have = new HashSet<>(lightIds());
                for (String[] f : found) if (!have.contains(f[0])) all.add(f);
                lightCands = all;
                lightPicker(0, reached);
            });
        });
    }

    private void lightPicker(int at, boolean reached) {
        Set<String> on = new HashSet<>(lightIds());
        List<String> items = new ArrayList<>();
        for (String[] c : lightCands)
            items.add((on.contains(c[0]) ? "[x] " : "[ ] ") + c[2] + " · " + (c[1].isEmpty() ? domain(c[0]) : c[1]));
        boolean canReset = prefs.contains("lights_own");
        if (canReset) items.add("back to the config's list");
        if (items.isEmpty()) items.add("nothing to pick");
        sheet(reached ? lightsName() : lightsName() + " (home assistant didn't answer)", items, Math.min(at, items.size() - 1), i -> {
            if (i >= lightCands.size()) {
                if (!canReset) return;
                prefs.edit().remove("lights_own").apply();
            } else {
                List<String[]> defs = lightDefs();
                String[] c = lightCands.get(i);
                if (!defs.removeIf(d -> d[0].equals(c[0]))) defs.add(c);
                JSONArray a = new JSONArray();
                for (String[] d : defs) a.put(json("id", d[0], "room", d[1], "name", d[2]));
                prefs.edit().putString("lights_own", a.toString()).apply();
            }
            lightsDirty = true;
            render(sheetReturnKey);
            lightPicker(i, reached);
        }, null, () -> {
            if (lightsDirty) { // subscribe to the new set
                lightsDirty = false;
                stopHa();
                startHa();
            }
            settings();
        });
    }

    // ---- every app on the TV ----------------------------------------------------------------------------------

    /** ⚙ › all apps: everything that can be opened, TV apps and phone apps alike, hidden ones included. */
    private void allApps(int at) {
        List<Apps.App> all = Apps.query(getPackageManager(), getPackageName(), true);
        if (all.isEmpty()) {
            sheet("all apps", Arrays.asList("no apps"), 0, i -> settings(), null, this::settings);
            return;
        }
        List<String> items = new ArrayList<>();
        for (Apps.App a : all) {
            String cat = catOf(a.pkg);
            String where = hidden.contains(a.pkg) ? "hidden" : favs.contains(a.pkg) ? "favourite" : cat != null ? cat : "";
            items.add(a.label.toLowerCase(Locale.ROOT) + (where.isEmpty() ? "" : " · " + where));
        }
        sheetApps = all;
        sheet("all apps · " + all.size(), items, Math.min(at, all.size() - 1), i -> oneApp(all.get(i), i), null, this::settings);
    }

    private void oneApp(Apps.App a, int at) {
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        boolean isFav = favs.contains(a.pkg), isHidden = hidden.contains(a.pkg);
        items.add("open");
        acts.add(() -> {
            closeSheet();
            launch(a);
        });
        items.add(isFav ? "remove from favourites" : "add to favourites");
        acts.add(() -> {
            if (!isFav && hidden.remove(a.pkg)) saveList("hidden", new ArrayList<>(hidden));
            place(a.pkg, isFav ? null : favs);
            render(sheetReturnKey);
            allApps(at);
        });
        items.add(isHidden ? "show on the home screen" : "hide from the home screen");
        acts.add(() -> {
            if (isHidden) hidden.remove(a.pkg);
            else {
                place(a.pkg, null);
                hidden.add(a.pkg);
            }
            saveList("hidden", new ArrayList<>(hidden));
            render(sheetReturnKey);
            allApps(at);
        });
        items.add("app info");
        acts.add(() -> {
            closeSheet();
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.pkg))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ignored) {
            }
        });
        items.add("uninstall…");
        acts.add(() -> {
            closeSheet();
            uninstall(a.pkg);
        });
        sheet(a.label.toLowerCase(Locale.ROOT), items, 0, i -> acts.get(i).run(), null, () -> allApps(at));
    }

    /** Hands over to Android's own "uninstall this app?" question; nothing is removed unless it's confirmed there. */
    private void uninstall(String pkg) {
        try {
            startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {
        }
    }

    /** ⚙ › home button: what the opt-in service does, and the way to Android's switch for it. */
    private void homeButtonSheet() {
        boolean on = HomeButton.on(this);
        List<String> items = new ArrayList<>(Arrays.asList(
                on ? "on: the remote's home opens ksar; a long press works as before"
                        : "off: on google tv the remote's home opens google's own home, even with ksar as the home screen",
                (on ? "switch it off" : "switch it on") + " in android's accessibility settings › ksar · home button…",
                "it only learns when google tv's own home comes to the front, and reads nothing on screen"));
        sheet("home button", items, 1, i -> {
            if (i != 1) return;
            closeSheet();
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ignored) {
            }
        }, null, this::settings);
    }

    static String mins(long m) {
        return m >= 60 ? m / 60 + " h" + (m % 60 == 0 ? "" : " " + m % 60 + " min") : m + " min";
    }

    /** ⚙ › sleep timer: how long until the TV sleeps (and config "sleep" runs in Home Assistant), or off. */
    private void sleepSheet() {
        int[] minutes = {0, 15, 30, 45, 60, 90, 120};
        boolean tv = SleepReceiver.canSleep(this), haDo = config.optJSONArray("sleep") != null;
        List<String> items = new ArrayList<>();
        for (int m : minutes) items.add(m == 0 ? "off" : "in " + mins(m));
        items.add(tv ? "then · " + (haDo ? "\"sleep\" list, tv sleeps" : "the tv sleeps")
                : haDo ? "then · \"sleep\" list (tv: adb grant)"
                : "then · nothing yet (see README)");
        if (tv) items.add("give back the tv-sleep permission"); // adb can't take it away again: only ksar itself can
        long left = SleepReceiver.minutesLeft(this);
        int at = 0;
        if (left >= 0) for (int i = 1; i < minutes.length; i++) if (Math.abs(minutes[i] - left) < Math.abs(minutes[at] - left)) at = i;
        sheet("sleep timer" + (left < 0 ? "" : " · " + mins(left) + " left"), items, at, i -> {
            if (i < minutes.length) {
                SleepReceiver.set(this, minutes[i] * 60_000L);
                updateClock();
            } else if (tv && i == items.size() - 1) {
                try {
                    getSystemService(android.app.admin.DevicePolicyManager.class)
                            .removeActiveAdmin(new ComponentName(this, SleepAdmin.class));
                } catch (Exception ignored) {
                }
                ui.postDelayed(this::sleepSheet, 300); // Android drops it a moment later
                return;
            }
            settings();
        }, null, this::settings);
    }

    private int fontAt() {
        for (int i = 0; i < FONT_SCALES.length; i++) if (FONT_SCALES[i] == fontScale) return i;
        return 1;
    }

    private void tileFills() {
        int[] levels = {100, 85, 70, 55, 40, 25, 10, 0};
        List<String> names = new ArrayList<>();
        int at = 0;
        for (int i = 0; i < levels.length; i++) {
            names.add(levels[i] == 100 ? "100% · solid" : levels[i] == 0 ? "none · just the icon" : levels[i] + "%");
            if (Math.abs(levels[i] - tileFill) < Math.abs(levels[at] - tileFill)) at = i;
        }
        sheetMark = at;
        sheet("tile background", names, at, i -> {
            prefs.edit().putString("tile_bg", String.valueOf(levels[i])).apply();
            relook();
        }, null, this::settings);
    }

    private void sizes() {
        List<String> items = new ArrayList<>();
        for (String z : SIZES) items.add(z + " · " + (z.equals("small") ? 7 : z.equals("large") ? 5 : 6) + " per row");
        sheetMark = Arrays.asList(SIZES).indexOf(sizeName());
        sheet("app size", items, sheetMark, i -> {
            prefs.edit().putString("size", SIZES[i]).apply();
            relook();
        }, null, this::settings);
    }

    private void favSizes() {
        List<String> items = new ArrayList<>(Arrays.asList("one row · scrolls sideways"));
        for (int n = 2; n <= cols; n++) items.add(n + " per row · then a new line");
        sheetMark = favCols == 0 ? 0 : favCols - 1;
        sheet("favourites", items, sheetMark, i -> {
            prefs.edit().putString("fav_cols", String.valueOf(i == 0 ? 0 : i + 1)).apply();
            relook();
        }, null, this::settings);
    }

    private String wallName() {
        String own = prefs.getString("wall", "");
        if (!own.startsWith("file:")) return own.equals("none") || config.optString("wallpaper", "").isEmpty() ? "none" : "from config";
        int n = Walls.files(wallDir()).length;
        return n < 2 ? "your picture" : "one of your " + n;
    }

    private File wallDir() {
        return new File(getFilesDir(), "walls");
    }

    /** Pictures fetched to be looked at; the ones that are kept move from here into the collection. */
    private File foundDir() {
        return new File(getCacheDir(), "found");
    }

    /** A few threads of their own for pictures from the net; they end when there's been nothing to fetch for a while. */
    private java.util.concurrent.Executor pics() {
        if (pics == null) {
            pics = new java.util.concurrent.ThreadPoolExecutor(3, 3, 20, java.util.concurrent.TimeUnit.SECONDS,
                    new java.util.concurrent.LinkedBlockingQueue<>(), r -> new Thread(r, "home-pics"));
            pics.allowCoreThreadTimeOut(true);
        }
        return pics;
    }

    /** For what was just asked for (a picture to try on, the next page): it doesn't queue behind the thumbnails. */
    private void fetchNow(Runnable r) {
        new Thread(r, "home-fetch").start();
    }

    private static String why(Exception e) {
        return e instanceof java.io.IOException ? "no answer: is the tv online?"
                : e instanceof org.json.JSONException ? "the answer made no sense" : String.valueOf(e.getMessage());
    }

    private long today() {
        long now = System.currentTimeMillis();
        return Walls.day(now, java.util.TimeZone.getDefault().getOffset(now));
    }

    /** Where the collection's pictures from the net came from (file name -> address): it's what a backup carries. */
    private JSONObject wallSources() {
        try {
            return new JSONObject(prefs.getString("walls", "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /** ⚙ › wallpaper: the collection, where to find more, whether it changes on its own, and how much it is dimmed. */
    private void wallSheet() {
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        String own = prefs.getString("wall", "");
        File[] have = Walls.files(wallDir());
        long bytes = 0;
        for (File f : have) bytes += f.length();
        items.add("collection · " + (have.length == 0 ? "empty" : have.length + (have.length == 1 ? " picture · " : " pictures · ") + Walls.size(bytes)));
        acts.add(() -> collection(0));
        items.add("find new…");
        acts.add(this::findSheet);
        items.add("add a file from the tv…");
        acts.add(() -> {
            closeSheet();
            pickImage(8);
        });
        int change = Math.max(0, Arrays.asList(CHANGES).indexOf(prefs.getString("wall_change", "")));
        items.add("change · " + CHANGE_NAMES[change]);
        acts.add(() -> sheet(have.length < 2 ? "change, once there are two pictures" : "change to another picture",
                Arrays.asList(CHANGE_NAMES), change, i -> {
                    wallWoke = false; // from now on, not for the last time the TV woke
                    prefs.edit().putString("wall_change", CHANGES[i]).putLong("wall_day", today()).apply();
                    wallSheet();
                }, null, this::wallSheet));
        int[] dims = {0, 30, 50, 65, 78, 90};
        int now = Math.round(wallDim() * 100);
        items.add("dim · " + now + "%");
        acts.add(() -> {
            List<String> levels = new ArrayList<>();
            int at = 0;
            for (int i = 0; i < dims.length; i++) {
                levels.add(dims[i] + "%" + (dims[i] == 0 ? " · the picture as it is" : dims[i] == 78 ? " · default" : ""));
                if (Math.abs(dims[i] - now) < Math.abs(dims[at] - now)) at = i;
            }
            sheet("wallpaper dim", levels, at, i -> {
                prefs.edit().putString("wall_dim", String.valueOf(dims[i] / 100f)).apply();
                applyBackground();
                wallSheet();
            }, null, this::wallSheet);
        });
        if (!config.optString("wallpaper", "").isEmpty() && !own.isEmpty()) {
            items.add("the one from the config");
            acts.add(() -> {
                setWall("");
                settings();
            });
        }
        if (wall != null || !wallKey.isEmpty()) {
            items.add("no wallpaper");
            acts.add(() -> {
                setWall("none");
                settings();
            });
        }
        sheet("wallpaper", items, wallAt, i -> {
            wallAt = i;
            acts.get(i).run();
        }, null, this::settings);
    }

    /** The pictures stay in the collection whatever is chosen here: only "delete" in the collection removes one. */
    private void setWall(String v) {
        prefs.edit().putString("wall", v).apply();
        closeSheet();
        loadWallpaper();
    }

    /** Before there was a collection, the one picked picture lived on its own: it becomes the collection's first. */
    private void adoptOldWall() {
        File[] parts = wallDir().listFiles((d, n) -> n.endsWith(".part")); // a restore that was cut short
        if (parts != null) for (File f : parts) //noinspection ResultOfMethodCallIgnored
            f.delete();
        File[] old = getFilesDir().listFiles((d, n) -> n.startsWith("wall-"));
        if (old == null || old.length == 0) return;
        File dir = wallDir();
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        String own = prefs.getString("wall", "");
        for (File f : old) {
            File to = new File(dir, "tv-" + f.getName().substring(5));
            if (f.renameTo(to) && own.equals("file:" + f.getAbsolutePath()))
                prefs.edit().putString("wall", "file:" + to.getAbsolutePath()).apply();
        }
    }

    /** ⚙ › wallpaper › change: another picture from the collection, once a day or when the TV wakes. */
    private void changeWall() {
        if (wallTrying) return; // not under a picture being tried on: the next time, then
        String own = prefs.getString("wall", "");
        long today = today();
        boolean woke = wallWoke;
        wallWoke = false;
        if (!own.startsWith("file:") || !Walls.due(prefs.getString("wall_change", ""), prefs.getLong("wall_day", 0), today, woke)) return;
        File[] fs = Walls.files(wallDir());
        int current = -1;
        for (int i = 0; i < fs.length; i++) if (own.equals("file:" + fs[i].getAbsolutePath())) current = i;
        int next = Walls.next(fs.length, current, System.nanoTime());
        SharedPreferences.Editor e = prefs.edit().putLong("wall_day", today);
        if (next >= 0) e.putString("wall", "file:" + fs[next].getAbsolutePath());
        e.apply();
        if (next >= 0) loadWallpaper();
    }

    /**
     * After a restore or a reinstall: the collection's pictures that came from the net are fetched again from where
     * the backup says they were. Each is asked for once per run of the app.
     */
    private void refetchWalls() {
        JSONObject from = wallSources();
        File dir = wallDir();
        List<String[]> gone = new ArrayList<>();
        for (java.util.Iterator<String> k = from.keys(); k.hasNext() && gone.size() < 200; ) {
            String name = k.next(), url = from.optString(name);
            // the list may come from a backup file: only plain file names, only web addresses
            if (!name.matches("[A-Za-z0-9][A-Za-z0-9._-]*") || !url.matches("(?i)https?://.+")) continue;
            if (!new File(dir, name).exists() && wallsTried.add(name)) gone.add(new String[]{name, url});
        }
        if (gone.isEmpty()) return;
        String own = prefs.getString("wall", "");
        pics().execute(() -> {
            boolean current = false;
            for (String[] g : gone) {
                try {
                    File to = new File(dir, g[0]); // straight into the collection, through a .part file beside it
                    Walls.download(g[1], to, Walls.CAP, 0, p -> {
                    });
                    current |= own.equals("file:" + to.getAbsolutePath());
                } catch (Exception ignored) {
                }
            }
            if (current) ui.post(this::loadWallpaper); // the wallpaper itself is back
        });
    }

    // ---- finding wallpapers, and the collection -----------------------------------------------------------------

    /** One list of pictures being looked through: a Wallhaven search, a folder of walls, or the collection. */
    private static final class Browse {
        final String title;
        final Runnable back;
        final List<Walls.Item> items = new ArrayList<>();
        String shown;                                       // the grid's heading, without a note after it
        String sorting, query = "", color = "", seed = ""; // a Wallhaven search, when there is a sorting
        int page, last = 1, at;
        boolean mine, loading, busy; // the collection; a page is on its way; a picture is being fetched or decoded

        Browse(String title, Runnable back) {
            this.title = title;
            this.back = back;
        }
    }

    /** ⚙ › wallpaper › find new: Wallhaven's lists and topics, and the folders of the walls collection on GitHub. */
    private void findSheet() {
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        java.util.function.BiConsumer<String, Runnable> add = (name, act) -> {
            items.add(name);
            acts.add(act);
        };
        add.accept("# wallhaven", null);
        add.accept("top this month", () -> wallhaven("top this month", "toplist", "", "", this::findSheet));
        add.accept("newest", () -> wallhaven("newest", "date_added", "", "", this::findSheet));
        add.accept("random", () -> wallhaven("random", "random", "", "", this::findSheet));
        add.accept("close to my theme · " + theme.name,
                () -> wallhaven("close to " + theme.name, "favorites", "", Walls.nearestColor(theme.accent), this::findSheet));
        add.accept("topics…", this::topicsSheet);
        add.accept("# walls · github.com/" + Walls.REPO, null);
        add.accept(wallFolders == null ? "folders…" : "folders… · " + wallFolders.size(), this::foldersSheet);
        Walls.Folder mine = themeFolder();
        if (mine != null) add.accept(mine.name + " · " + mine.items.size(), () -> browse(folder(mine, this::findSheet)));
        if (findAt <= 0 || findAt >= items.size()) findAt = 1;
        sheet("find wallpapers", items, findAt, i -> acts.get(i).run(), i -> findAt = i, this::wallSheet);
        if (wallFolders == null) { // fetched now for the folder named like the theme; "folders…" needs it anyway
            int seq = sheetSeq;
            loadFolders(() -> {
                if (sheetOpen && seq == sheetSeq) findSheet();
            }, null);
        }
    }

    private void topicsSheet() {
        List<String> topics = new ArrayList<>(Arrays.asList(Walls.TOPICS));
        JSONArray own = config.optJSONArray("wallpaper_topics");
        for (int i = 0; own != null && i < own.length(); i++) {
            String t = own.optString(i).trim().toLowerCase(Locale.ROOT);
            if (!t.isEmpty() && !topics.contains(t)) topics.add(i < topics.size() ? i : topics.size(), t); // yours first
        }
        sheet("wallhaven · topics", topics, 0, i -> wallhaven(topics.get(i), "favorites", topics.get(i), "", this::topicsSheet),
                null, this::findSheet);
    }

    /** The folder of walls named like the theme (gruvbox, nord…), or like the first word of its name. */
    private Walls.Folder themeFolder() {
        if (wallFolders == null) return null;
        String head = theme.name.contains("-") ? theme.name.substring(0, theme.name.indexOf('-')) : theme.name;
        for (Walls.Folder f : wallFolders) if (f.name.equals(theme.name)) return f;
        for (Walls.Folder f : wallFolders) if (f.name.equals(head)) return f;
        return null;
    }

    private void loadFolders(Runnable then, java.util.function.Consumer<String> failed) {
        int sw = getResources().getDisplayMetrics().widthPixels, sh = getResources().getDisplayMetrics().heightPixels;
        File cache = new File(getCacheDir(), "walls.json");
        pics().execute(() -> {
            List<Walls.Folder> got = null;
            String why = "";
            try {
                got = Walls.folders(cache, sw, sh);
            } catch (Exception e) {
                why = why(e);
            }
            List<Walls.Folder> fs = got;
            String w = why;
            ui.post(() -> {
                if (fs != null) {
                    wallFolders = fs;
                    then.run();
                } else if (failed != null) failed.accept(w);
            });
        });
    }

    private void foldersSheet() {
        if (wallFolders == null) {
            sheet("walls", Arrays.asList("asking github…"), 0, i -> {
            }, null, this::findSheet);
            int seq = sheetSeq;
            loadFolders(() -> {
                if (sheetOpen && seq == sheetSeq) foldersSheet();
            }, why -> {
                if (sheetOpen && seq == sheetSeq) sheet("walls", Arrays.asList(why), 0, i -> findSheet(), null, this::findSheet);
            });
            return;
        }
        List<Walls.Folder> fs = new ArrayList<>(wallFolders);
        Walls.Folder mine = themeFolder();
        if (mine != null && fs.remove(mine)) fs.add(0, mine);
        List<String> items = new ArrayList<>();
        for (Walls.Folder f : fs) items.add(f.name + " · " + f.items.size());
        sheet("walls · folders", items, Math.min(folderAt, items.size() - 1), i -> {
            folderAt = i;
            browse(folder(fs.get(i), this::foldersSheet));
        }, null, this::findSheet);
    }

    private Browse folder(Walls.Folder f, Runnable back) {
        Walls.proxyFails = 0; // the thumbnail proxy gets another go with every folder
        Browse b = new Browse("walls · " + f.name, back);
        b.items.addAll(f.items);
        return b;
    }

    /** A Wallhaven search: its first page opens the grid, the next ones come as the last row is reached. */
    private void wallhaven(String title, String sorting, String query, String color, Runnable back) {
        Browse b = new Browse("wallhaven · " + title, back);
        b.sorting = sorting;
        b.query = query;
        b.color = color;
        sheet(b.title, Arrays.asList("asking wallhaven…"), 0, i -> {
        }, null, back);
        page(b, 1);
    }

    private void page(Browse b, int page) {
        if (b.loading) return;
        b.loading = true;
        int seq = sheetSeq, sw = getResources().getDisplayMetrics().widthPixels, sh = getResources().getDisplayMetrics().heightPixels;
        fetchNow(() -> {
            Walls.Page got = null;
            String why = "";
            try {
                got = Walls.search(b.sorting, b.query, b.color, b.seed, page, sw, sh);
            } catch (Exception e) {
                why = why(e);
            }
            Walls.Page p = got;
            String w = why;
            ui.post(() -> {
                b.loading = false;
                if (!sheetOpen || seq != sheetSeq) return; // left meanwhile; it is asked for again when it's needed
                if (p == null || page == 1 && p.items.isEmpty()) {
                    if (page == 1) sheet(b.title, Arrays.asList(p == null ? w : "nothing found"), 0, i -> b.back.run(), null, b.back);
                    else gridNote(b.shown + "  ·  " + w);
                    return;
                }
                Set<String> have = new HashSet<>();
                for (Walls.Item it : b.items) have.add(it.name);
                for (Walls.Item it : p.items) if (have.add(it.name)) b.items.add(it); // a page can repeat the one before
                b.page = page;
                b.last = p.last;
                b.seed = p.seed;
                if (page == 1) browse(b);
                else if (picker != null) {
                    ((android.widget.BaseAdapter) picker.getAdapter()).notifyDataSetChanged();
                    gridNote(b.shown = shown(b));
                }
            });
        });
    }

    /** ⚙ › wallpaper › collection: every picture kept on the TV, newest first. */
    private void collection(int at) {
        sheet("collection", Arrays.asList("looking…"), 0, i -> {
        }, null, this::wallSheet);
        int seq = sheetSeq;
        File dir = wallDir();
        io.execute(() -> {
            List<Walls.Item> all = Walls.list(dir);
            ui.post(() -> {
                if (!sheetOpen || seq != sheetSeq) return;
                Browse b = new Browse("collection", this::wallSheet);
                b.mine = true;
                b.items.addAll(all);
                b.at = at;
                browse(b);
            });
        });
    }

    /** A grid's heading: what it lists and how many; "+" while Wallhaven has more pages, the room taken for the collection. */
    private static String shown(Browse b) {
        long bytes = 0;
        for (Walls.Item it : b.items) bytes += it.bytes;
        return b.title + "  (" + b.items.size() + (b.mine ? " · " + Walls.size(bytes) : b.sorting != null && b.page < b.last ? "+" : "") + ")";
    }

    private void gridNote(String s) {
        if (gridTitle != null) gridTitle.setText("> " + s);
    }

    /** The grid for a list of pictures. OK on one tries it on (see {@link #tryWall}). */
    private void browse(Browse b) {
        if (b.items.isEmpty()) {
            sheet(b.title, Arrays.asList(b.mine ? "nothing here yet: find some…" : "nothing here suits this screen"), 0, i -> {
                if (b.mine) findSheet();
                else b.back.run();
            }, null, b.back);
            return;
        }
        File dir = wallDir(), found = foundDir();
        String current = prefs.getString("wall", "");
        Set<String> have = new HashSet<>();
        String[] names = dir.list();
        if (names != null) have.addAll(Arrays.asList(names));
        b.shown = shown(b);
        grid(b.shown, new Cells<Walls.Item>() {
            @Override
            public int count() {
                return b.items.size();
            }

            @Override
            public Walls.Item at(int i) {
                return b.items.get(i);
            }

            @Override
            public String key(Walls.Item it) {
                return it.name;
            }

            @Override
            public String label(Walls.Item it) { // ● the wallpaper now, ✓ one you already have
                return (current.equals("file:" + new File(dir, it.name).getAbsolutePath()) ? "● " : !b.mine && have.contains(it.name) ? "✓ " : "")
                        + it.label();
            }

            @Override
            public Bitmap thumb(Walls.Item it, int w, int h) {
                return Walls.thumb(it, dir, found, w, h);
            }
        }, 4, 176, 99, ImageView.ScaleType.CENTER_CROP, pics(), b.at, i -> pickWall(b, i), i -> {
            b.at = i;
            if (b.sorting != null && b.page < b.last && i >= b.items.size() - 8) page(b, b.page + 1);
        }, b.back);
    }

    /** OK on a picture: fetch it if it isn't on the TV yet (the title counts the percents), then try it on. */
    private void pickWall(Browse b, int i) {
        if (b.busy || i < 0 || i >= b.items.size()) return;
        Walls.Item it = b.items.get(i);
        b.at = i;
        File mine = it.file != null ? it.file : new File(wallDir(), it.name), got = new File(foundDir(), it.name);
        if (mine.exists() || got.exists()) {
            tryWall(b, it, mine.exists() ? mine : got);
            return;
        }
        b.busy = true;
        int seq = sheetSeq;
        String title = b.shown;
        gridNote(title + "  ·  fetching…");
        fetchNow(() -> {
            String why = null;
            try {
                Walls.download(it.full, got, Walls.CAP, it.bytes, p -> ui.post(() -> {
                    if (seq == sheetSeq) gridNote(title + "  ·  fetching " + p + "%");
                }));
            } catch (Exception e) {
                why = why(e);
            }
            String w = why;
            ui.post(() -> {
                b.busy = false;
                if (!sheetOpen || seq != sheetSeq) return;
                if (w == null) tryWall(b, it, got);
                else gridNote(title + "  ·  " + w);
            });
        });
    }

    /**
     * Tries a picture on: the home screen as it will be with it, and a small sheet in the corner to keep it or not.
     * Back, or leaving the home screen, puts the wallpaper back as it was, like a theme that was only being looked at.
     */
    private void tryWall(Browse b, Walls.Item it, File f) {
        b.busy = true;
        int seq = sheetSeq, sw = getResources().getDisplayMetrics().widthPixels, sh = getResources().getDisplayMetrics().heightPixels;
        io.execute(() -> {
            Bitmap decoded = null;
            try {
                decoded = toHardware(Walls.cover(f, sw, sh));
            } catch (Throwable ignored) { // out of memory included
            }
            Bitmap bmp = decoded;
            ui.post(() -> {
                b.busy = false;
                if (!sheetOpen || seq != sheetSeq) return;
                if (bmp == null) {
                    gridNote(b.shown + "  ·  that one can't be shown");
                    return;
                }
                if (!wallTrying) wallBefore = wall;
                wallTrying = true;
                wall = bmp;
                applyBackground();
                boolean have = wallDir().equals(f.getParentFile()), current = prefs.getString("wall", "").equals("file:" + f.getAbsolutePath());
                Runnable back = () -> {
                    endTry();
                    browse(b);
                };
                List<String> items = new ArrayList<>();
                List<Runnable> acts = new ArrayList<>();
                if (!current) {
                    items.add("use it");
                    acts.add(() -> {
                        File kept = keep(it, f);
                        if (kept == null) {
                            back.run();
                            return;
                        }
                        wallTrying = false; // what is on screen stays
                        wallBefore = null;
                        wallKey = "file:" + kept.getAbsolutePath();
                        prefs.edit().putString("wall", wallKey).putLong("wall_day", today()).apply();
                        closeSheet();
                    });
                }
                if (!have) {
                    items.add("add to the collection");
                    acts.add(() -> {
                        keep(it, f);
                        back.run();
                    });
                } else {
                    items.add("delete · " + Walls.size(f.length()));
                    acts.add(() -> {
                        Walls.delete(wallDir(), f.getName());
                        JSONObject from = wallSources();
                        from.remove(f.getName());
                        prefs.edit().putString("walls", from.toString()).apply();
                        thumbs.remove(f.getName());
                        if (b.mine) b.items.remove(it);
                        endTry();
                        if (current) { // back to the config's wallpaper, or to none
                            prefs.edit().putString("wall", "").apply();
                            loadWallpaper();
                        }
                        browse(b);
                    });
                }
                items.add("back to the pictures");
                acts.add(back);
                sheetDocked = true;
                // on the wallpaper in use it starts on "back", so that pressing OK twice doesn't delete it
                sheet(current ? "the wallpaper now" : it.label(), items, current ? items.size() - 1 : 0, i -> acts.get(i).run(), null, back);
            });
        });
    }

    private void endTry() {
        if (!wallTrying) return;
        wallTrying = false;
        wall = wallBefore;
        wallBefore = null;
        if (built) applyBackground();
    }

    /** Moves a fetched picture into the collection (it may be there already) and notes its address for the backup. */
    private File keep(Walls.Item it, File f) {
        File dir = wallDir();
        if (dir.equals(f.getParentFile())) return f;
        try {
            File to = Walls.install(f, dir, it.name); // a rename: the cache and the collection are on the same disk
            if (it.full != null) prefs.edit().putString("walls", wallSources().put(it.name, it.full).toString()).apply();
            return to;
        } catch (Exception e) {
            return null;
        }
    }

    private void pickImage(int request) {
        try {
            startActivityForResult(Intent.createChooser(new Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
                    .addCategory(Intent.CATEGORY_OPENABLE), null), request);
        } catch (Exception ignored) {
        }
    }

    // ---- your own picture on a tile ---------------------------------------------------------------------------

    /** Long-press › change icon: from an installed icon pack, from a file, or back to what it was. */
    private void iconMenu(String key, String name) {
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        PackageManager pm = getPackageManager();
        for (String pack : Apps.packs(pm)) {
            String label = pack;
            try {
                label = pm.getApplicationLabel(pm.getApplicationInfo(pack, 0)).toString().toLowerCase(Locale.ROOT);
            } catch (Exception ignored) {
            }
            items.add("from " + label + "…");
            acts.add(() -> packPicker(key, name, pack));
        }
        items.add("from a file…");
        acts.add(() -> {
            closeSheet();
            iconFor = key;
            pickImage(7);
        });
        if (icons.has(key)) {
            items.add("back to default");
            acts.add(() -> setIcon(key, null));
        }
        sheet(name + " · icon", items, 0, i -> acts.get(i).run(), null, this::closeSheet);
    }

    private void setIcon(String key, String src) {
        String old = icons.optString(key, "");
        if (old.startsWith("file:") && !old.equals(src)) //noinspection ResultOfMethodCallIgnored
            new File(old.substring(5)).delete();
        try {
            if (src == null) icons.remove(key);
            else icons.put(key, src);
        } catch (Exception ignored) {
        }
        prefs.edit().putString("icons", icons.toString()).apply();
        art.remove(key);
        art.remove("i:" + key);
        loading.remove(key);
        closeSheet();
        render(sheetReturnKey);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        String key = iconFor;
        iconFor = null;
        Uri uri = data == null ? null : data.getData();
        if (result != RESULT_OK || uri == null) return;
        if (request == 9) {
            restorePicked(uri);
            return;
        }
        if (request == 8) { // a wallpaper: our own copy of the file, as it is, in the collection
            File f = new File(wallDir(), "tv-" + Long.toHexString(System.currentTimeMillis()));
            io.execute(() -> {
                boolean ok = false;
                //noinspection ResultOfMethodCallIgnored
                wallDir().mkdirs();
                try (InputStream in = getContentResolver().openInputStream(uri);
                     java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
                    byte[] buf = new byte[16384];
                    long total = 0;
                    for (int n; in != null && (n = in.read(buf)) > 0 && (total += n) <= 64 << 20; ) out.write(buf, 0, n);
                    ok = total > 0 && total <= 64 << 20;
                } catch (Exception ignored) {
                }
                if (ok) ui.post(() -> setWall("file:" + f.getAbsolutePath()));
                else //noinspection ResultOfMethodCallIgnored
                    f.delete();
            });
            return;
        }
        if (request != 7 || key == null) return;
        File dir = new File(getFilesDir(), "icons");
        io.execute(() -> { // keep our own small copy: the file may move, and the permission to read it doesn't last
            File f = new File(dir, Integer.toHexString(key.hashCode()) + "-" + Long.toHexString(System.currentTimeMillis()) + ".png");
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                for (int n; in != null && (n = in.read(buf)) > 0 && bytes.size() <= 16 << 20; ) bytes.write(buf, 0, n);
                Bitmap b = bytes.size() > 16 << 20 ? null : Apps.decode(bytes.toByteArray(), 640, 360);
                if (b == null) return;
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
                    b.compress(Bitmap.CompressFormat.PNG, 100, out);
                }
                ui.post(() -> setIcon(key, "file:" + f.getAbsolutePath()));
            } catch (Exception | OutOfMemoryError ignored) {
            }
        });
    }

    /** A grid of everything in the icon pack; the ones named like the app come first. */
    private void packPicker(String key, String name, String pack) {
        sheet(name + " · icon", Arrays.asList("reading the pack…"), 0, i -> {
        }, null, this::closeSheet);
        int seq = sheetSeq;
        PackageManager pm = getPackageManager();
        io.execute(() -> {
            List<String> names = Apps.packIcons(pm, pack, name);
            ui.post(() -> {
                if (!sheetOpen || seq != sheetSeq) return; // closed meanwhile
                if (names.isEmpty()) {
                    sheet(name + " · icon", Arrays.asList("nothing to pick in this pack"), 0, i -> closeSheet(), null, this::closeSheet);
                    return;
                }
                grid(name + " · icon  (" + names.size() + ")", new Cells<String>() {
                    @Override
                    public int count() {
                        return names.size();
                    }

                    @Override
                    public String at(int i) {
                        return names.get(i);
                    }

                    @Override
                    public String key(String n) {
                        return n;
                    }

                    @Override
                    public String label(String n) {
                        return n.replace('_', ' ');
                    }

                    @Override
                    public Bitmap thumb(String n, int w, int h) {
                        return Apps.thumb(pm, pack, n, w, h);
                    }
                }, 5, 120, 68, ImageView.ScaleType.FIT_CENTER, io, 0, i -> setIcon(key, "pack:" + pack + "/" + names.get(i)), null, this::closeSheet);
            });
        });
    }

    /** What a {@link #grid} shows: {@code at} is asked on the UI thread, {@code thumb} off it. */
    private interface Cells<T> {
        int count();

        T at(int i);

        String key(T t); // names its picture in the thumbnail cache

        String label(T t);

        Bitmap thumb(T t, int w, int h);
    }

    /**
     * A panel of thumbnails over the home screen (cells of w×h dp, a line of text under each), moved through with
     * the arrows; OK picks (see {@link #dispatchKeyEvent}). Thumbnails are made on {@code on} as their cells show up.
     */
    private <T> void grid(String title, Cells<T> cells, int columns, int w, int h, ImageView.ScaleType scale,
                          java.util.concurrent.Executor on, int at, IntConsumer pick, IntConsumer moved, Runnable back) {
        if (!sheetOpen) sheetReturnKey = focusKey();
        sheetOpen = true;
        sheetBack = back;
        int seq = ++sheetSeq, tw = dp(w), th = dp(h), keep = tw * th > 50_000 ? 48 : 150; // fewer of the large ones
        overlay.removeAllViews();
        overlay.setBackgroundColor(Theme.alpha(theme.darkerBg, 0.6f));
        content.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(theme.darkBg);
        panel.setForeground(border(theme.accent, 2));
        panel.setPadding(dp(4), dp(4), dp(4), dp(8));
        TextView ht = text("> " + title, 14, theme.brightFg);
        ht.setSingleLine(true);
        ht.setEllipsize(TextUtils.TruncateAt.END);
        ht.setPadding(dp(14), dp(10), dp(14), dp(8));
        panel.addView(ht);
        android.widget.GridView g = new android.widget.GridView(this);
        g.setNumColumns(columns);
        g.setHorizontalSpacing(dp(8));
        g.setVerticalSpacing(dp(8));
        g.setPadding(dp(12), dp(4), dp(12), dp(4));
        g.setClipToPadding(false);
        g.setVerticalScrollBarEnabled(false);
        g.setSelector(border(theme.accent, 2));
        g.setDrawSelectorOnTop(true);
        g.setAdapter(new android.widget.BaseAdapter() {
            @Override
            public int getCount() {
                return cells.count();
            }

            @Override
            public Object getItem(int i) {
                return cells.at(i);
            }

            @Override
            public long getItemId(int i) {
                return i;
            }

            @Override
            public View getView(int i, View old, ViewGroup parent) {
                LinearLayout cell = (LinearLayout) old;
                if (cell == null) {
                    cell = new LinearLayout(HomeActivity.this);
                    cell.setOrientation(LinearLayout.VERTICAL);
                    cell.setBackgroundColor(theme.lighterBg);
                    ImageView iv = new ImageView(HomeActivity.this);
                    iv.setScaleType(scale);
                    cell.addView(iv, new LinearLayout.LayoutParams(-1, th));
                    TextView t = text("", 9, theme.dimFg);
                    t.setSingleLine(true);
                    t.setEllipsize(TextUtils.TruncateAt.END);
                    t.setGravity(Gravity.CENTER);
                    t.setPadding(dp(4), dp(2), dp(4), dp(4));
                    cell.addView(t, new LinearLayout.LayoutParams(-1, -2));
                }
                T item = cells.at(i);
                String k = cells.key(item);
                ImageView iv = (ImageView) cell.getChildAt(0);
                ((TextView) cell.getChildAt(1)).setText(cells.label(item));
                iv.setTag(k);
                Bitmap have = thumbs.get(k);
                iv.setImageBitmap(have);
                if (have == null) on.execute(() -> {
                    if (seq != sheetSeq || !k.equals(iv.getTag())) return; // closed, or scrolled away before its turn came
                    Bitmap b = cells.thumb(item, tw, th);
                    ui.post(() -> {
                        if (seq != sheetSeq || b == null) return;
                        if (thumbs.size() > keep) thumbs.clear();
                        thumbs.put(k, b);
                        if (k.equals(iv.getTag())) iv.setImageBitmap(b);
                    });
                });
                return cell;
            }
        });
        if (moved != null) g.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View v, int i, long id) {
                moved.accept(i);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {
            }
        });
        TextView line = text("x", 9, theme.dimFg); // a cell's line of text, to know how tall a row is
        line.setPadding(dp(4), dp(2), dp(4), dp(4));
        line.measure(0, 0);
        int rowsHere = (cells.count() + columns - 1) / columns;
        int maxH = Math.min(dp(380), getResources().getDisplayMetrics().heightPixels - dp(120));
        int allH = rowsHere * (th + line.getMeasuredHeight()) + (rowsHere - 1) * dp(8) + dp(8);
        panel.addView(g, new LinearLayout.LayoutParams(-1, Math.min(maxH, allH)));
        overlay.addView(panel, new FrameLayout.LayoutParams(dp(columns * w + (columns - 1) * 8 + 32), -2, Gravity.CENTER));
        picker = g;
        pickerPick = pick;
        gridTitle = ht;
        g.requestFocus();
        g.setSelection(Math.max(0, Math.min(at, cells.count() - 1)));
    }

    private String tilesName(String t) {
        if (!t.startsWith("pack:")) return t;
        try {
            PackageManager pm = getPackageManager();
            return "pack · " + pm.getApplicationLabel(pm.getApplicationInfo(t.substring(5), 0)).toString().toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return "icons";
        }
    }

    /** The built-in tile styles, then one entry per installed icon pack. */
    private void tileStyles() {
        List<String> values = new ArrayList<>(Arrays.asList("banners", "icons", "text"));
        for (String p : Apps.packs(getPackageManager())) values.add("pack:" + p);
        List<String> items = new ArrayList<>();
        for (String v : values) items.add(tilesName(v));
        if (values.size() == 3) items.add("no icon packs installed");
        sheetMark = Math.max(0, values.indexOf(tiles));
        sheet("tiles", items, sheetMark, i -> {
            if (i < values.size()) prefs.edit().putString("tiles", values.get(i)).apply();
            relook();
        }, null, this::settings);
    }

    private void relook() {
        closeSheet();
        applyLook();
        sweepArt();
        render(sheetReturnKey);
        settings();
    }

    /** Tick rows on and off; the home screen behind the sheet follows. */
    private void rowsSheet(int at) {
        List<String> items = new ArrayList<>();
        for (String r : ROWS) items.add((shown(r) ? "[x] " : "[ ] ") + rowLabel(r));
        sheet("rows", items, at, i -> {
            if (!rowsOff.remove(ROWS[i])) rowsOff.add(ROWS[i]);
            saveList("rows_off", new ArrayList<>(rowsOff));
            if ((ROWS[i].equals("continue watching") || ROWS[i].equals("recently added")) && shown(ROWS[i])) { // empty while hidden: ask again
                watchPrint = "";
                fetchWatching();
            }
            render(sheetReturnKey);
            rowsSheet(i);
        }, null, this::settings);
    }

    private void themes() {
        List<String> names = Theme.names(this);
        String saved = prefs.getString("theme", theme.name);
        int at = Math.max(0, names.indexOf(theme.name));
        final IntConsumer[] preview = new IntConsumer[1];
        preview[0] = i -> {
            if (names.get(i).equals(theme.name)) return;
            theme = Theme.get(this, names.get(i));
            render(sheetReturnKey);
            sheetMark = names.indexOf(saved); // the dot stays on the saved theme while others are tried
            sheet("theme", names, i, pick -> {
                prefs.edit().putString("theme", names.get(pick)).apply();
                settings();
            }, preview[0], () -> {
                theme = Theme.get(this, saved);
                render(sheetReturnKey);
                settings();
            });
        };
        sheetMark = names.indexOf(saved);
        sheet("theme", names, at, pick -> {
            prefs.edit().putString("theme", names.get(pick)).apply();
            settings();
        }, preview[0], this::settings);
    }

    private void hiddenApps() {
        List<String> pkgs = new ArrayList<>(hidden);
        if (pkgs.isEmpty()) {
            sheet("hidden apps", Arrays.asList("nothing is hidden"), 0, i -> settings(), null, this::settings);
            return;
        }
        List<String> labels = new ArrayList<>();
        for (String p : pkgs) {
            Apps.App a = app(p);
            labels.add("show " + (a == null ? p : a.label.toLowerCase(Locale.ROOT)));
        }
        sheet("hidden apps", labels, 0, i -> {
            hidden.remove(pkgs.get(i));
            saveList("hidden", new ArrayList<>(hidden));
            closeSheet();
            render(keyOf(pkgs.get(i)));
        }, null, this::settings);
    }

    private void about() {
        List<String> lines = new ArrayList<>();
        String crash = CrashLog.last(this);
        if (crash != null) { // first, so it's seen: when, and what went wrong
            String[] c = crash.split("\n");
            lines.add("last crash · " + c[0].split(" · ")[0] + " · " + (c.length > 1 ? c[1] : "").replaceAll("^[\\w.$]+\\.", ""));
        }
        lines.add("ksar " + Updater.installedVersion(this) + ", a small and fast android tv launcher");
        lines.add("theme colours: omarchy (basecamp/omarchy), mit");
        lines.add("font: jetbrains mono, sil ofl 1.1");
        lines.add("theme in use: " + theme.name);
        lines.add("config: " + prefs.getString("ha", "—") + CONFIG_PATH);
        lines.add("settings backup: Android/data/" + getPackageName() + "/files/settings.json");
        lines.add("now playing: " + (mediaAllowed ? "on" : "off (needs the notification-listener grant, see README)"));
        lines.add("recent: " + (usageAllowed ? "android's usage stats" : "apps opened from ksar (usage-stats grant: see README)"));
        sheet("about", lines, 0, i -> {
            if (crash != null && i == 0) crashSheet(crash);
            else settings();
        }, null, this::settings);
    }

    /** The saved crash's first lines (enough to say where it happened), and a way to clear it. */
    private void crashSheet(String crash) {
        List<String> lines = new ArrayList<>();
        for (String l : crash.split("\n")) {
            if (lines.size() >= 14) break;
            l = l.trim().replace("io.github.mkyloa.ksar.", "");
            if (!l.isEmpty()) lines.add(l);
        }
        lines.add("clear it");
        sheet("last crash", lines, lines.size() - 1, i -> {
            if (i == lines.size() - 1) CrashLog.clear(this);
            about();
        }, null, this::about);
    }

    /** A centred list panel over the home screen; the rows behind it can't take focus while it is open. */
    private void sheet(String title, List<String> items, int initial, IntConsumer pick, IntConsumer onFocus, Runnable back) {
        if (!sheetOpen) sheetReturnKey = focusKey();
        sheetOpen = true;
        sheetBack = back;
        sheetSeq++;
        picker = null;
        gridTitle = null;
        boolean docked = sheetDocked; // in the corner, with the home screen left as it is: a wallpaper being tried on
        sheetDocked = false;
        overlay.removeAllViews();
        overlay.setBackgroundColor(docked ? 0 : Theme.alpha(theme.darkerBg, 0.6f));
        content.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(theme.darkBg);
        panel.setForeground(border(theme.accent, 2));
        panel.setPadding(dp(4), dp(4), dp(4), dp(8));
        SpannableString h = new SpannableString("> " + title);
        h.setSpan(new ForegroundColorSpan(theme.accent), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView ht = text("", 14, theme.brightFg);
        ht.setText(h);
        ht.setPadding(dp(14), dp(10), dp(14), dp(8));
        panel.addView(ht);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        View first = null;
        List<Apps.App> withIcons = sheetApps;
        sheetApps = null;
        int mark = sheetMark;
        sheetMark = -1;
        int seq = sheetSeq, iconPx = dp(tileH * 0.52f);
        File artDir = new File(getCacheDir(), "art");
        for (int i = 0; i < items.size(); i++) {
            final int idx = i;
            String item = items.get(i);
            if (item.startsWith("# ")) { // a section heading
                TextView hd = text(item.substring(2), 10, theme.accent);
                hd.setPadding(dp(14), dp(i == 0 ? 2 : 12), dp(14), dp(3));
                list.addView(hd, new LinearLayout.LayoutParams(-1, -2));
                continue;
            }
            int dot = item.indexOf(" · "); // "name · value": the value sits on the right
            LinearLayout it = new LinearLayout(this);
            it.setOrientation(LinearLayout.HORIZONTAL);
            it.setPadding(dp(14), dp(7), dp(14), dp(7));
            it.setGravity(Gravity.CENTER_VERTICAL);
            if (withIcons != null && i < withIcons.size()) {
                ImageView iv = new ImageView(this);
                LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(22), dp(22));
                ip.rightMargin = dp(12);
                it.addView(iv, ip);
                Apps.App a = withIcons.get(i);
                io.execute(() -> {
                    if (seq != sheetSeq) return; // the list is gone already
                    Bitmap b;
                    try {
                        b = Apps.iconArt(getPackageManager(), a, artDir, iconPx); // the same cached icon the tiles use
                    } catch (Throwable t) {
                        return;
                    }
                    ui.post(() -> {
                        if (seq == sheetSeq) iv.setImageBitmap(b);
                    });
                });
            }
            TextView name = text(dot < 0 ? item : item.substring(0, dot), 13, theme.fg);
            TextView value = dot < 0 ? null : text(item.substring(dot + 3), 13, theme.dimFg);
            name.setEllipsize(TextUtils.TruncateAt.END);
            int room = dp(420 - 8 - 28 - 12) - (withIcons != null && i < withIcons.size() ? dp(34) : 0) - (i == mark ? dp(22) : 0);
            if (value != null && name.getPaint().measureText(name.getText().toString())
                    + value.getPaint().measureText(value.getText().toString()) > room) {
                // too long for one line: the value goes under the name instead of both being cut short
                LinearLayout col = new LinearLayout(this);
                col.setOrientation(LinearLayout.VERTICAL);
                name.setMaxLines(2);
                value.setMaxLines(2);
                value.setEllipsize(TextUtils.TruncateAt.END);
                value.setPadding(0, dp(2), 0, 0);
                col.addView(name);
                col.addView(value);
                it.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
            } else {
                if (dot < 0) name.setMaxLines(3); // a line without a value may wrap (release notes, messages)
                else name.setSingleLine(true);
                it.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
                if (value != null) {
                    value.setSingleLine(true);
                    value.setPadding(dp(12), 0, 0, 0);
                    it.addView(value);
                }
            }
            if (i == mark) { // the choice in use
                TextView m = text("●", 9, theme.accent);
                m.setPadding(dp(10), 0, 0, 0);
                it.addView(m);
            }
            it.setTag(new Tile("sheet:" + i, () -> pick.accept(idx), null));
            it.setFocusable(true);
            it.setOnFocusChangeListener((x, has) -> {
                x.setBackgroundColor(has ? theme.selection : 0);
                name.setTextColor(has ? theme.brightFg : theme.fg);
                if (value != null) value.setTextColor(has ? theme.fg : theme.dimFg);
                if (has && onFocus != null) onFocus.accept(idx);
                if (has) x.post(() -> sheetSnap(list, x));
            });
            list.addView(it, new LinearLayout.LayoutParams(-1, -2));
            if (i == initial) first = it;
        }
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setVerticalFadingEdgeEnabled(true); // lines fade out where the list is cut: there's more that way
        sv.setFadingEdgeLength(dp(26));
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.addView(list);
        sheetList = list;
        sheetScroll = sv;
        int maxH = Math.min(dp(380), getResources().getDisplayMetrics().heightPixels - dp(120));
        panel.addView(sv, new LinearLayout.LayoutParams(-1, -2));
        sv.getLayoutParams().height = items.size() > 10 ? maxH : -2;

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(docked ? 300 : 420), -2, docked ? Gravity.BOTTOM | Gravity.END : Gravity.CENTER);
        if (docked) lp.setMargins(0, 0, dp(SIDE), dp(28));
        overlay.addView(panel, lp);
        for (int i = 0; first == null && i < list.getChildCount(); i++) if (list.getChildAt(i).isFocusable()) first = list.getChildAt(i);
        if (first != null) first.requestFocus();
    }

    /**
     * A long list scrolls by whole lines: no line is left cut in half at the top, and the first line of a section
     * brings its heading into view with it.
     */
    private void sheetSnap(LinearLayout list, View x) {
        ScrollView s = sheetScroll;
        if (s == null || x.getParent() != list || s.getChildAt(0) != list || list.getHeight() <= s.getHeight()) return;
        int at = list.indexOfChild(x), n = list.getChildCount();
        int[] tops = new int[n];
        for (int i = 0; i < n; i++) tops[i] = list.getChildAt(i).getTop();
        boolean head = at > 0 && !list.getChildAt(at - 1).isFocusable();
        int f = sheetScrollTo(tops, at, x.getBottom(), head, s.getScrollY(), s.getHeight(), list.getHeight(), s.getVerticalFadingEdgeLength());
        if (f != s.getScrollY()) s.smoothScrollTo(0, f);
    }

    /**
     * Where a list scrolled to {@code y} should be so that line {@code at} shows: on a line's top edge.
     * @param tops every line's top; {@code bottom} is the focused line's; {@code head}: the line above is a heading
     */
    static int sheetScrollTo(int[] tops, int at, int bottom, boolean head, int y, int h, int total, int fade) {
        int top = tops[at], f = y;
        int lowEdge = bottom < total ? fade : 0, highEdge = top > 0 ? fade : 0;
        if (bottom > y + h - lowEdge) { // down: the first whole line at or past where Android would stop
            f = bottom - h + lowEdge;
            for (int t : tops) if (t >= f) { f = t; break; }
        } else if (top < y + highEdge) { // up: the line that would be cut becomes the top one
            f = top - highEdge;
            for (int i = tops.length - 1; i >= 0; i--) if (tops[i] <= f) { f = tops[i]; break; }
        } else { // nothing to bring into view, but a list left mid-line settles on one
            for (int i = tops.length - 1; i >= 0; i--) if (tops[i] <= f) { f = tops[i]; break; }
        }
        if (head && tops[at - 1] < f) f = tops[at - 1];
        if (at == 0 || head && at == 1) f = Math.min(f, tops[0]);
        return Math.max(0, Math.min(f, total - h));
    }

    private void closeSheet() {
        if (!sheetOpen) return;
        sheetOpen = false;
        sheetBack = null;
        sheetSeq++;
        orderGrab = -1;
        picker = null;
        pickerPick = null;
        gridTitle = null;
        sheetList = null;
        sheetScroll = null;
        thumbs.clear();
        endTry(); // a wallpaper that was only being tried on
        overlay.removeAllViews();
        overlay.setBackgroundColor(0);
        content.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        if (nowShown != nowVisible() || redrawPending) {
            render(sheetReturnKey);
            return;
        }
        View v = findNear(sheetReturnKey);
        if (v == null) v = defaultTile();
        if (v != null) v.requestFocus();
    }

    /** Closes any open sheet the way Back would, so a theme or a wallpaper that was only being tried is put back. */
    private void dismissSheet() {
        if (!sheetOpen) return;
        Runnable back = sheetBack;
        if (back != null) back.run();
        closeSheet();
    }

    // ---- keys -------------------------------------------------------------------------------------------------

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && e.getRepeatCount() == 0;
        boolean ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER
                || k == KeyEvent.KEYCODE_NUMPAD_ENTER || k == KeyEvent.KEYCODE_BUTTON_A;
        if (picker != null && k != KeyEvent.KEYCODE_BACK && k != KeyEvent.KEYCODE_ESCAPE) { // a grid of pictures (icon pack, wallpapers)
            if (!ok) return super.dispatchKeyEvent(e);
            if (first) centerDown = true;
            else if (!down && centerDown) {
                centerDown = false;
                int at = picker.getSelectedItemPosition();
                if (at >= 0 && pickerPick != null) pickerPick.accept(at);
            }
            return true;
        }

        if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER
                || k == KeyEvent.KEYCODE_NUMPAD_ENTER || k == KeyEvent.KEYCODE_BUTTON_A) {
            if (first) {
                centerDown = true;
                longFired = false;
                swallow = adjusting != null || moving != null;
                heldLight = adjusting;
                if (swallow) endModes();
            } else if (down) {
                if (centerDown && !longFired && heldLight != null) { // held again while dimming: move the tile instead
                    longFired = true;
                    startMove("light:" + heldLight.id);
                    heldLight = null;
                }
                if (centerDown && !longFired && !swallow) {
                    longFired = true;
                    Tile t = focusedTile();
                    if (t != null && t.hold != null) t.hold.run();
                }
            } else {
                if (centerDown && !longFired && !swallow) {
                    Tile t = focusedTile();
                    if (t != null && t.click != null) t.click.run();
                }
                centerDown = false;
            }
            return true;
        }
        int digit = k >= KeyEvent.KEYCODE_0 && k <= KeyEvent.KEYCODE_9 ? k - KeyEvent.KEYCODE_0
                : k >= KeyEvent.KEYCODE_NUMPAD_0 && k <= KeyEvent.KEYCODE_NUMPAD_9 ? k - KeyEvent.KEYCODE_NUMPAD_0 : -1;
        if (digit >= 0 && !sheetOpen) { // 1–9: the row with that marker in the top bar; 0: ⚙
            if (first) {
                endModes();
                View v = digit == 0 ? findTile("settings") : digit <= rows.size() ? firstTile(rows.get(digit - 1)) : null;
                if (v != null) {
                    if (digit == 1 && scroll != null) scroll.smoothScrollTo(0, 0);
                    v.requestFocus();
                }
            }
            return true;
        }
        if (k == KeyEvent.KEYCODE_MENU) { // the options key, where a remote has one, opens the same menu as long-press
            if (first && adjusting == null && moving == null) {
                Tile t = focusedTile();
                if (t != null && t.hold != null && !sheetOpen) t.hold.run();
            }
            return true;
        }
        if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) {
            if (first) {
                if (adjusting != null || moving != null) endModes();
                else if (sheetOpen && sheetBack != null) sheetBack.run();
            }
            return true; // Back never leaves Home
        }
        boolean lr = k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT;
        boolean ud = k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN;
        if (adjusting != null && (lr || ud)) {
            if (down && lr && e.getRepeatCount() % 3 == 0) step(adjusting, k == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
            if (ud && tunable(adjusting)) { // up is cooler and on into the colours, down is back and warmer
                if (down && e.getRepeatCount() % 3 == 0) tone(adjusting, k == KeyEvent.KEYCODE_DPAD_UP ? 1 : -1);
            } else if (first && ud) endModes();
            return true;
        }
        if (sheetOpen && orderGrab >= 0 && (lr || ud)) { // carrying a row in ⚙ › row order
            if (down && ud) carryRow(k == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1);
            return true;
        }
        if (moving != null && (lr || ud)) {
            if (first && lr) moveTile(k == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
            if (first && ud) endModes();
            return true;
        }
        if (ud && sheetOpen && first && sheetList != null && sheetList.hasFocus()) { // a list wraps round at its ends
            int at = sheetList.indexOfChild(sheetList.getFocusedChild()), dir = k == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1, i = at + dir;
            while (i >= 0 && i < sheetList.getChildCount() && !sheetList.getChildAt(i).isFocusable()) i += dir;
            if (at >= 0 && (i < 0 || i >= sheetList.getChildCount())) { // nothing further that way
                i = dir > 0 ? 0 : sheetList.getChildCount() - 1;
                while (i != at && !sheetList.getChildAt(i).isFocusable()) i += dir;
                if (i != at) sheetList.getChildAt(i).requestFocus();
                return true;
            }
        }
        if (ud && !sheetOpen && down) { // into another row: back to the tile you had there, not the nearest one
            View to = rowReturn(k == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : View.FOCUS_DOWN);
            if (to != null) {
                to.requestFocus();
                return true;
            }
        }
        if (first && (lr || ud) && focusedTile() == null) { // focus got lost somehow: any arrow brings it back
            View v = defaultTile();
            if (v != null) v.requestFocus();
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    private Tile focusedTile() {
        View v = getCurrentFocus();
        while (v != null) {
            if (v.getTag() instanceof Tile) return (Tile) v.getTag();
            ViewParent p = v.getParent();
            v = p instanceof View ? (View) p : null;
        }
        return null;
    }

    private String focusKey() {
        Tile t = focusedTile();
        return t == null || t.key.startsWith("sheet:") ? sheetReturnKey : t.key;
    }

    private String defaultKey() {
        for (String p : favs) if (app(p) != null && !hidden.contains(p)) return "fav:" + p;
        for (Apps.App a : apps) if (!hidden.contains(a.pkg)) return "app:" + a.pkg;
        return lightTiles.isEmpty() ? "settings" : "light:" + lightTiles.keySet().iterator().next();
    }

    private View findTile(String key) {
        return key == null || content == null ? null : find(content, key);
    }

    /** The tile, or when it's gone (signed in: the note became films; an app was hidden) the first one of its row. */
    private View findNear(String key) {
        View v = findTile(key);
        int c = key == null ? -1 : key.indexOf(':');
        return v != null || c < 0 || content == null ? v : findStart(content, key.substring(0, c + 1));
    }

    private static View findStart(View v, String start) {
        if (v.getTag() instanceof Tile && ((Tile) v.getTag()).key.startsWith(start)) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findStart(g.getChildAt(i), start);
                if (r != null) return r;
            }
        }
        return null;
    }

    private static View find(View v, String key) {
        if (v.getTag() instanceof Tile && key.equals(((Tile) v.getTag()).key)) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = find(g.getChildAt(i), key);
                if (r != null) return r;
            }
        }
        return null;
    }

    private int rowOf(View v) {
        for (int i = 0; i < rows.size(); i++) if (within(v, rows.get(i))) return i;
        return -1;
    }

    /**
     * Where Up/Down should land: Android's own pick, unless that's in another row where a different tile was focused
     * last time. Into a grid, or with nothing remembered, Android's pick stands (null).
     */
    private View rowReturn(int dir) {
        View cur = getCurrentFocus();
        if (cur == null || root == null) return null;
        View next = android.view.FocusFinder.getInstance().findNextFocus(root, cur, dir);
        int from = rowOf(cur), to = next == null ? -1 : rowOf(next);
        // only single-line rows: arriving in the apps grid from above, its top line is where you'd look
        if (to < 0 || to == from || to >= rowNames.size() || !(rows.get(to) instanceof HorizontalScrollView)) return null;
        View back = findTile(lastInRow.get(rowNames.get(to)));
        return back != null && back != next && within(back, rows.get(to)) && back.isShown() ? back : null;
    }

    /** Waybar-style workspace markers follow the focused row; the top row also scrolls the page back to the top. */
    private void onFocusMoved(View v) {
        int row = rowOf(v);
        if (row >= 0 && row < rowNames.size() && v != null && v.getTag() instanceof Tile)
            lastInRow.put(rowNames.get(row), ((Tile) v.getTag()).key);
        for (int i = 0; i < markers.size(); i++) markers.get(i).setTextColor(i == row ? theme.accent : theme.muted);
        snapPage(v, row, true);
        keepMargin(v);
    }

    /**
     * The page stops with a section heading at its top edge, never with a slice of a row under the top bar: the
     * topmost section from which the focused tile is still on screen. A section taller than the screen (a long apps
     * grid) scrolls as Android would.
     */
    private void snapPage(View v, int row, boolean retry) {
        if (scroll == null || body == null || v == null || row < 0 || row >= rowHeads.size()) return;
        if (!v.isLaidOut() || scroll.getHeight() == 0) { // just rendered: once it has been measured
            if (retry) scroll.post(() -> snapPage(v, row, false));
            return;
        }
        int h = scroll.getHeight(), total = body.getHeight();
        if (total <= h) return;
        int bottom = v.getBottom() + dp(16);
        for (ViewParent p = v.getParent(); p != body && p instanceof View; p = p.getParent()) bottom += ((View) p).getTop();
        int target = snapTop(rowHeads, row, bottom, h);
        if (target < 0) return;
        final ScrollView sc = scroll;
        if (target > total - h) { // the last rows: room below them, so their heading can reach the top
            body.setPadding(0, 0, 0, body.getPaddingBottom() + target - (total - h));
            sc.post(() -> sc.smoothScrollTo(0, target));
        } else sc.smoothScrollTo(0, target);
    }

    private static int snapTop(List<View> heads, int row, int bottom, int h) {
        for (int i = 0; i <= row; i++) {
            int top = i == 0 ? 0 : heads.get(i).getTop();
            if (bottom - top <= h) return top;
        }
        return -1;
    }

    /** A horizontal row only scrolls a focused tile just into view; keep the side margin around it too. */
    private void keepMargin(View v) {
        if (v == null) return;
        View c = v;
        ViewParent p = v.getParent();
        while (p instanceof View && !(p instanceof HorizontalScrollView)) {
            c = (View) p;
            p = p.getParent();
        }
        if (!(p instanceof HorizontalScrollView)) return;
        HorizontalScrollView h = (HorizontalScrollView) p;
        int left = v.getLeft(), right = v.getRight();
        for (View x = (View) v.getParent(); x != c && x != null; x = (View) x.getParent()) {
            left += x.getLeft();
            right += x.getLeft();
        }
        int m = dp(SIDE), x = h.getScrollX(), w = h.getWidth();
        // child coordinates start after the row's left padding
        left += h.getPaddingLeft();
        right += h.getPaddingLeft();
        if (right + m > x + w) h.smoothScrollTo(right + m - w, 0);
        else if (left - m < x) h.smoothScrollTo(Math.max(0, left - m), 0);
    }

    private static boolean within(View v, View parent) {
        while (v != null && parent != null) {
            if (v == parent) return true;
            ViewParent p = v.getParent();
            v = p instanceof View ? (View) p : null;
        }
        return false;
    }

    // ---- updates from GitHub releases ------------------------------------------------------------------------

    private String updateRepo() {
        return config.optString("update_repo", Updater.REPO);
    }

    /** Once a day at most (or now, from ⚙ › update), and never with config "updates": false. */
    private void checkUpdate(boolean now) {
        long last = prefs.getLong("upd_at", 0);
        if (!now && (!config.optBoolean("updates", true) || System.currentTimeMillis() - last < 86_400_000L)) {
            if (update == null && prefs.contains("upd_ver")) { // what the last check found
                Updater.Release r = new Updater.Release(prefs.getString("upd_ver", ""), prefs.getString("upd_url", ""),
                        prefs.getLong("upd_size", 0), prefs.getString("upd_notes", ""));
                if (Updater.newer(r.version, Updater.installedVersion(this))) update = r;
                updateBadge();
            }
            return;
        }
        String repo = updateRepo();
        io.execute(() -> {
            Updater.Release r;
            try {
                r = Updater.latest(repo);
            } catch (Exception e) {
                r = null;
            }
            Updater.Release got = r;
            ui.post(() -> {
                prefs.edit().putLong("upd_at", System.currentTimeMillis()).apply();
                if (got == null) return;
                prefs.edit().putString("upd_ver", got.version).putString("upd_url", got.url).putLong("upd_size", got.size)
                        .putString("upd_notes", got.notes).apply();
                update = Updater.newer(got.version, Updater.installedVersion(this)) ? got : null;
                updateBadge();
            });
        });
    }

    private void updateBadge() {
        if (updTv == null) return;
        updTv.setVisibility(update == null ? View.GONE : View.VISIBLE);
        if (update != null) updTv.setText("↑ " + update.version);
    }

    /** ⚙ › update: install the newer release, read what's in it, or look again now. */
    private void updateSheet() {
        String have = Updater.installedVersion(this);
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        if (update != null) {
            Updater.Release r = update;
            items.add("install " + r.version + " · " + Math.max(1, r.size / 1024) + " kb");
            acts.add(() -> installUpdate(r));
            for (String l : noteLines(r.notes, 7)) {
                items.add("– " + l);
                acts.add(() -> installUpdate(r));
            }
        }
        items.add("check now");
        acts.add(() -> {
            sheet("update", Arrays.asList("asking github…"), 0, i -> {
            }, null, this::settings);
            int seq = sheetSeq;
            checkUpdate(true);
            ui.postDelayed(() -> {
                if (sheetOpen && seq == sheetSeq) updateSheet();
            }, 2500);
        });
        sheet("update · installed " + have, items, 0, i -> acts.get(i).run(), null, this::settings);
    }

    /** A release's notes as plain lines: its bullets, without the commit links. */
    static List<String> noteLines(String notes, int max) {
        List<String> out = new ArrayList<>();
        for (String line : notes.split("\n")) {
            if (!line.trim().matches("^[*-] .*") || out.size() >= max) continue;
            String l = line.trim().substring(2).replaceAll("\\s*\\(\\[[^]]*]\\([^)]*\\)\\)", "")
                    .replaceAll("\\[([^]]*)]\\([^)]*\\)", "$1").replace("**", "").trim();
            if (!l.isEmpty()) out.add(l.toLowerCase(Locale.ROOT));
        }
        return out;
    }

    /** Once after an update: what the new version brought (its release notes, from the update check). */
    private void whatsNew() {
        String v = Updater.installedVersion(this), seen = prefs.getString("seen_ver", null);
        if (v.equals(seen) || !started || !built) return; // not on screen yet: next time
        prefs.edit().putString("seen_ver", v).apply();
        if (seen == null || !v.equals(prefs.getString("upd_ver", "")) || sheetOpen) return; // a fresh install: nothing to tell
        update = null;
        updateBadge();
        List<String> lines = noteLines(prefs.getString("upd_notes", ""), 10);
        if (lines.isEmpty()) return;
        sheet("updated to " + v, lines, 0, i -> closeSheet(), null, this::closeSheet);
    }

    private void installUpdate(Updater.Release r) {
        sheet("update · " + r.version, Arrays.asList("downloading…"), 0, i -> {
        }, null, this::updateSheet);
        int seq = sheetSeq;
        File apk = new File(getCacheDir(), "update.apk");
        io.execute(() -> {
            String err = null;
            try {
                Updater.download(r, apk, pct -> ui.post(() -> {
                    if (sheetOpen && seq == sheetSeq && overlay.getChildCount() > 0) {
                        TextView t = findText(overlay, "downloading");
                        if (t != null) t.setText("downloading… " + pct + "%");
                    }
                }));
                Updater.check(this, apk);
                Updater.install(this, apk);
            } catch (Exception e) {
                err = e.getMessage() == null ? "it didn't work" : e.getMessage();
            }
            String why = err;
            ui.post(() -> {
                if (!sheetOpen || seq != sheetSeq) return;
                sheet("update · " + r.version, Arrays.asList(why == null ? "android asks to confirm: ksar restarts after" : why), 0,
                        i -> settings(), null, this::settings);
            });
        });
    }

    private static TextView findText(View v, String start) {
        if (v instanceof TextView && ((TextView) v).getText().toString().startsWith(start)) return (TextView) v;
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
            TextView t = findText(((ViewGroup) v).getChildAt(i), start);
            if (t != null) return t;
        }
        return null;
    }

    // ---- network (top bar) --------------------------------------------------------------------------------------

    /** Follows the default network while the home screen is up; config "network": false hides the mark. */
    private void startNet() {
        if (netCb != null || !config.optBoolean("network", true)) return;
        android.net.ConnectivityManager cm = getSystemService(android.net.ConnectivityManager.class);
        if (cm == null) return;
        net = cm.getActiveNetwork() == null ? "offline" : net;
        netCb = new android.net.ConnectivityManager.NetworkCallback() {
            @Override
            public void onCapabilitiesChanged(android.net.Network n, android.net.NetworkCapabilities c) {
                String s;
                if (c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) s = "eth";
                else if (c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) {
                    int dbm = c.getSignalStrength(); // Integer.MIN_VALUE when unknown
                    int bars = dbm == Integer.MIN_VALUE ? 4 : dbm >= -55 ? 4 : dbm >= -67 ? 3 : dbm >= -75 ? 2 : 1;
                    s = "wifi " + "▂▄▆█".substring(0, bars);
                } else s = "net";
                if (!c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) s += " · no internet";
                setNet(s);
            }

            @Override
            public void onLost(android.net.Network n) {
                setNet("offline");
            }
        };
        try {
            cm.registerDefaultNetworkCallback(netCb, ui);
        } catch (Exception e) {
            netCb = null;
        }
        updateNet();
    }

    private void stopNet() {
        android.net.ConnectivityManager cm = getSystemService(android.net.ConnectivityManager.class);
        if (netCb != null && cm != null) try {
            cm.unregisterNetworkCallback(netCb);
        } catch (Exception ignored) {
        }
        netCb = null;
    }

    private void setNet(String s) {
        if (s.equals(net)) return;
        net = s;
        updateNet();
    }

    private void updateNet() {
        if (netTv == null) return;
        boolean off = !config.optBoolean("network", true);
        netTv.setVisibility(off || net.isEmpty() ? View.GONE : View.VISIBLE);
        netTv.setText(net);
        // only trouble gets colour; a normal connection stays quiet
        netTv.setTextColor(net.equals("offline") || net.endsWith("no internet") ? theme.red
                : net.startsWith("wifi ") && net.length() <= "wifi ▂".length() ? theme.yellow : theme.dimFg);
    }

    // ---- clock ------------------------------------------------------------------------------------------------

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            updateClock();
            if (!sheetOpen) changeWall();
            ui.postDelayed(this, 60_000 - System.currentTimeMillis() % 60_000 + 50);
        }
    };

    private void updateClock() {
        if (clock == null) return;
        Date d = new Date();
        String date = new SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(d);
        String time = new SimpleDateFormat(DateFormat.is24HourFormat(this) ? "HH:mm" : "h:mm a", Locale.getDefault()).format(d);
        long sleep = SleepReceiver.minutesLeft(this);
        clock.setText((date + "   " + time + (sleep < 0 ? "" : "   ☾ " + mins(sleep))).toLowerCase(Locale.getDefault()));
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * fontScale);
        t.setTextColor(color);
        t.setTypeface(mono);
        t.setIncludeFontPadding(false);
        return t;
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private Typeface font(String asset, Typeface fallback) {
        try {
            return Typeface.createFromAsset(getAssets(), asset);
        } catch (Exception e) {
            return fallback;
        }
    }

    private void loadList(String key, List<String> into) {
        into.clear();
        try {
            JSONArray a = new JSONArray(prefs.getString(key, "[]"));
            for (int i = 0; i < a.length(); i++) into.add(a.getString(i));
        } catch (Exception ignored) {
        }
    }

    private void saveList(String key, List<String> list) {
        prefs.edit().putString(key, new JSONArray(list).toString()).apply();
    }

    private static JSONObject json(Object... kv) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i + 1 < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]);
        } catch (Exception ignored) {
        }
        return o;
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
