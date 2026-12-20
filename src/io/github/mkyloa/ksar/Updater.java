package io.github.mkyloa.ksar;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;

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
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.IntConsumer;

/**
 * Updates from the project's GitHub releases: the latest release's ksar.apk, checked against this install (same
 * package, same signing key, newer version) and handed to Android's installer, which asks before replacing anything.
 * Blocking calls: run them off the UI thread.
 */
public class Updater extends BroadcastReceiver {
    static final String REPO = "mkyloa/ksar";

    /** The newest release: its version ("1.2.0"), the APK's address and size, and the first lines of its notes. */
    static final class Release {
        final String version, url, notes;
        final long size;

        Release(String version, String url, long size, String notes) {
            this.version = version;
            this.url = url;
            this.size = size;
            this.notes = notes;
        }
    }

    static Release latest(String repo) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("https://api.github.com/repos/" + repo + "/releases/latest").openConnection();
        try {
            c.setConnectTimeout(5000);
            c.setReadTimeout(8000);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            c.setRequestProperty("User-Agent", "ksar");
            if (c.getResponseCode() != 200) throw new Exception("github answered " + c.getResponseCode());
            JSONObject r = new JSONObject(read(c.getInputStream()));
            JSONArray assets = r.optJSONArray("assets");
            for (int i = 0; assets != null && i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                if (a.optString("name").endsWith(".apk"))
                    return new Release(r.optString("tag_name").replaceFirst("^v", ""), a.optString("browser_download_url"),
                            a.optLong("size"), r.optString("body", ""));
            }
            throw new Exception("the latest release has no apk");
        } finally {
            c.disconnect();
        }
    }

    /** "1.10.0" > "1.9.2"; anything after a "-" (as in "0.0.0-dev") makes it older than the plain version. */
    static boolean newer(String candidate, String installed) {
        int[] a = parts(candidate), b = parts(installed);
        for (int i = 0; i < 3; i++) if (a[i] != b[i]) return a[i] > b[i];
        return !candidate.contains("-") && installed.contains("-");
    }

    private static int[] parts(String v) {
        int[] p = new int[3];
        String[] s = v.split("-")[0].split("\\.");
        for (int i = 0; i < 3 && i < s.length; i++) try {
            p[i] = Integer.parseInt(s[i].replaceAll("\\D", ""));
        } catch (NumberFormatException ignored) {
        }
        return p;
    }

    static String installedVersion(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0.0.0";
        }
    }

    /** Downloads the APK to {@code to}, reporting whole percents. */
    static void download(Release r, File to, IntConsumer pct) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(r.url).openConnection(); // github redirects to its file host
        try {
            c.setConnectTimeout(5000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", "ksar");
            if (c.getResponseCode() != 200) throw new Exception("download failed (" + c.getResponseCode() + ")");
            long total = c.getContentLengthLong() > 0 ? c.getContentLengthLong() : r.size, got = 0;
            int last = -1;
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(to)) {
                byte[] buf = new byte[32768];
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                    got += n;
                    if (got > 64L << 20) throw new Exception("that's not a ksar apk (too big)");
                    int p = total > 0 ? (int) (got * 100 / total) : 0;
                    if (p != last) pct.accept(last = p);
                }
            }
        } finally {
            c.disconnect();
        }
    }

    /** The downloaded file must be ksar, signed with the key this install was signed with, and newer. */
    static void check(Context c, File apk) throws Exception {
        PackageManager pm = c.getPackageManager();
        PackageInfo got = pm.getPackageArchiveInfo(apk.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
        PackageInfo me = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
        if (got == null || !c.getPackageName().equals(got.packageName)) throw new Exception("that's not a ksar apk");
        if (got.signingInfo == null || !Arrays.equals(signers(got), signers(me)))
            throw new Exception("signed with another key: uninstall ksar once, then install this release by hand");
        if (got.getLongVersionCode() <= me.getLongVersionCode()) throw new Exception("not newer than what's installed");
    }

    private static Signature[] signers(PackageInfo p) {
        return p.signingInfo.hasMultipleSigners() ? p.signingInfo.getApkContentsSigners() : p.signingInfo.getSigningCertificateHistory();
    }

    /** Hands the APK to Android's installer; it asks the user (and, the first time, to allow installs from ksar). */
    static void install(Context c, File apk) throws Exception {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(c.getPackageName());
        int id = pi.createSession(p);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = s.openWrite("ksar.apk", 0, apk.length())) {
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                s.fsync(out);
            }
            // the installer fills in the result, so the intent must stay mutable
            PendingIntent done = PendingIntent.getBroadcast(c, id, new Intent(c, Updater.class),
                    PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            s.commit(done.getIntentSender());
        }
    }

    /** The installer's answer: show its confirmation screen when it wants one; anything else needs nothing from us. */
    @Override
    public void onReceive(Context c, Intent i) {
        if (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -99) != PackageInstaller.STATUS_PENDING_USER_ACTION) return;
        Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
        if (confirm != null) c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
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
