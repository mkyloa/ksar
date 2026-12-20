package io.github.mkyloa.ksar;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Keeps the last crash: when, which version, and the stack trace, in files/crash.txt (and a copy next to
 * settings.json for `adb pull`). ⚙ › about shows it. Then Android's own handling goes on as usual.
 */
final class CrashLog implements Thread.UncaughtExceptionHandler {
    private final Context app;
    private final Thread.UncaughtExceptionHandler next;

    private CrashLog(Context app, Thread.UncaughtExceptionHandler next) {
        this.app = app;
        this.next = next;
    }

    static void install(Context c) {
        Thread.UncaughtExceptionHandler cur = Thread.getDefaultUncaughtExceptionHandler();
        if (!(cur instanceof CrashLog)) Thread.setDefaultUncaughtExceptionHandler(new CrashLog(c.getApplicationContext(), cur));
    }

    @Override
    public void uncaughtException(Thread t, Throwable e) {
        try {
            StringWriter w = new StringWriter();
            e.printStackTrace(new PrintWriter(w));
            String trace = w.toString();
            String text = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(new Date()) + " · ksar "
                    + Updater.installedVersion(app) + " · thread " + t.getName() + "\n"
                    + (trace.length() > 16000 ? trace.substring(0, 16000) : trace);
            byte[] b = text.getBytes(StandardCharsets.UTF_8);
            for (File dir : new File[]{app.getFilesDir(), app.getExternalFilesDir(null)}) {
                if (dir == null) continue;
                try (FileOutputStream out = new FileOutputStream(new File(dir, "crash.txt"))) {
                    out.write(b);
                }
            }
        } catch (Throwable ignored) { // never make a crash worse
        }
        if (next != null) next.uncaughtException(t, e);
    }

    /** The saved crash, or null. */
    static String last(Context c) {
        File f = new File(c.getFilesDir(), "crash.txt");
        if (!f.exists() || f.length() == 0) return null;
        try {
            return new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    static void clear(Context c) {
        for (File dir : new File[]{c.getFilesDir(), c.getExternalFilesDir(null)})
            if (dir != null) //noinspection ResultOfMethodCallIgnored
                new File(dir, "crash.txt").delete();
    }
}
