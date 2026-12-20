package io.github.mkyloa.ksar;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.view.accessibility.AccessibilityEvent;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Opt-in (Android's accessibility settings): on Google TV the remote's Home button opens Google's own home whatever
 * the default launcher is. This watches which screen comes to the front (the app and screen name only, never what's
 * on it) and, when that's Google's or Android TV's home screen, opens ksar instead. Everything else is left alone,
 * long-pressing Home included (its panel belongs to TV Settings).
 */
public class HomeButton extends AccessibilityService {
    /** The stock home screens, as "package/activity". */
    private static final Set<String> STOCK = new HashSet<>(Arrays.asList(
            "com.google.android.apps.tv.launcherx/com.google.android.apps.tv.launcherx.home.HomeActivity",
            "com.google.android.tvlauncher/com.google.android.tvlauncher.MainActivity",
            "com.google.android.leanbacklauncher/com.google.android.leanbacklauncher.MainActivity"));

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || e.getPackageName() == null || e.getClassName() == null)
            return;
        if (!STOCK.contains(e.getPackageName() + "/" + e.getClassName())) return;
        try {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setClass(this, HomeActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onInterrupt() {
    }

    /** Whether it's switched on in Android's settings. */
    static boolean on(android.content.Context c) {
        String list = android.provider.Settings.Secure.getString(c.getContentResolver(),
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return list != null && list.contains(c.getPackageName() + "/");
    }
}
