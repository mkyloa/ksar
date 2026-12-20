package io.github.mkyloa.ksar;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.admin.DevicePolicyManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * The sleep timer (⚙ › sleep timer). Two alarms, nothing running in between: a minute before, a short note on screen;
 * at the time, config "sleep" entities in Home Assistant (scenes and scripts run, buttons are pressed, the rest is
 * turned off), then the TV goes to sleep if {@link SleepAdmin} was granted.
 */
public class SleepReceiver extends BroadcastReceiver {
    static final String WARN = "io.github.mkyloa.ksar.SLEEP_WARN", SLEEP = "io.github.mkyloa.ksar.SLEEP";

    /** Sets the timer {@code ms} from now, or cancels it with 0. */
    static void set(Context c, long ms) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        SharedPreferences p = c.getSharedPreferences("home", Context.MODE_PRIVATE);
        PendingIntent warn = pi(c, WARN), sleep = pi(c, SLEEP);
        am.cancel(warn);
        am.cancel(sleep);
        if (ms <= 0) {
            p.edit().remove("sleep_at").apply();
            return;
        }
        // Inexact (exact alarms need a permission a launcher shouldn't ask for), and Android may batch two inexact
        // alarms together: so the note comes first and only then is the sleep itself set, a minute later.
        boolean note = ms > 90_000;
        am.setWindow(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + (note ? ms - 60_000 : ms), 30_000,
                note ? warn : sleep);
        p.edit().putLong("sleep_at", System.currentTimeMillis() + ms).putInt("sleep_boot", boot(c)).apply();
    }

    /** Minutes left, or -1 when no timer is set (or it was lost to a reboot). */
    static long minutesLeft(Context c) {
        SharedPreferences p = c.getSharedPreferences("home", Context.MODE_PRIVATE);
        long at = p.getLong("sleep_at", 0), left = at - System.currentTimeMillis();
        if (at == 0) return -1;
        if (left < -120_000 || p.getInt("sleep_boot", -1) != boot(c)) { // long past, or the alarm went with a reboot
            p.edit().remove("sleep_at").apply();
            return -1;
        }
        return Math.max(0, (left + 59_999) / 60_000);
    }

    private static int boot(Context c) {
        return android.provider.Settings.Global.getInt(c.getContentResolver(), android.provider.Settings.Global.BOOT_COUNT, 0);
    }

    static boolean canSleep(Context c) {
        DevicePolicyManager dpm = c.getSystemService(DevicePolicyManager.class);
        return dpm != null && dpm.isAdminActive(new ComponentName(c, SleepAdmin.class));
    }

    private static PendingIntent pi(Context c, String action) {
        return PendingIntent.getBroadcast(c, action.hashCode(), new Intent(action).setClass(c, SleepReceiver.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    @Override
    public void onReceive(Context c, Intent i) {
        if (WARN.equals(i.getAction())) {
            Toast.makeText(c.getApplicationContext(), "ksar · sleeping in a minute · ⚙ › sleep timer to stop it", Toast.LENGTH_LONG).show();
            c.getSystemService(AlarmManager.class).setWindow(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + 60_000, 15_000, pi(c, SLEEP));
            return;
        }
        if (!SLEEP.equals(i.getAction())) return;
        SharedPreferences p = c.getSharedPreferences("home", Context.MODE_PRIVATE);
        p.edit().remove("sleep_at").apply();
        PendingResult done = goAsync();
        new Thread(() -> {
            try {
                runHa(p);
            } finally {
                if (canSleep(c)) try {
                    c.getSystemService(DevicePolicyManager.class).lockNow();
                } catch (Exception ignored) {
                }
                done.finish();
            }
        }, "sleep").start();
    }

    /** Config "sleep": ["script.goodnight", "light.ceiling", …], over Home Assistant's REST API. */
    private static void runHa(SharedPreferences p) {
        String base = p.getString("ha", null), token = p.getString("token", null);
        JSONArray ids;
        try {
            ids = new JSONObject(p.getString("config", "{}")).optJSONArray("sleep");
        } catch (Exception e) {
            return;
        }
        if (base == null || token == null || ids == null) return;
        for (int n = 0; n < ids.length(); n++) {
            String id = ids.optString(n, "");
            int dot = id.indexOf('.');
            if (dot <= 0) continue;
            String d = id.substring(0, dot);
            String service = d.equals("scene") || d.equals("script") ? "turn_on" : d.endsWith("button") ? "press" : "turn_off";
            try {
                HttpURLConnection h = (HttpURLConnection) new URL(base + "/api/services/" + d + "/" + service).openConnection();
                h.setConnectTimeout(3000);
                h.setReadTimeout(5000);
                h.setRequestMethod("POST");
                h.setDoOutput(true);
                h.setRequestProperty("Authorization", "Bearer " + token);
                h.setRequestProperty("Content-Type", "application/json");
                h.getOutputStream().write(new JSONObject().put("entity_id", id).toString().getBytes(StandardCharsets.UTF_8));
                h.getResponseCode();
                h.disconnect();
            } catch (Exception ignored) {
            }
        }
    }
}
