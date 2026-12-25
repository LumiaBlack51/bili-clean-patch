package app.revanced.bilibili.clean;

import java.io.File;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Ask ART to collect unreachable objects only during sustained, low-numbered FD pressure. */
final class PlaybackPressure {
    private static final int RANGE = 1024, RESERVE = 32;
    private volatile long nextCheck;

    private volatile long limitedUntil;
    private long lastSevere = -1;
    private long nextActiveCleanup;

    // Only the Story selector reads this on its hot path. Never wait for a worker here.
    int preloadWindow(long now) { return now < limitedUntil ? 1 : 2; }

    static int lowCount(String[] names) {
        if (names == null) return -1;
        int low = 0;
        for (String name : names) {
            try {
                int n = Integer.parseInt(name);
                if (n < 0) return -1;
                if (n < RANGE) low++;
            } catch (NumberFormatException malformed) {
                return -1;
            }
        }
        return low;
    }

    static boolean crowded(String[] names) {
        int low = lowCount(names);
        // Directory enumeration can occupy one temporary slot.
        return low > RANGE - RESERVE;
    }

    // Two reads in one probe must agree. First reduce future speculative work.
    // Require a second sustained observation before asking ART to run during playback.
    synchronized boolean playing(long now, int first, int second, BooleanSupplier current, Runnable collect) {
        if (!current.getAsBoolean()) return false;
        int low = Math.min(first, second);
        if (low > RANGE - 64) limitedUntil = now + 30000;
        if (low <= RANGE - RESERVE) {
            lastSevere = -1;
            return false;
        }
        long previous = lastSevere;
        lastSevere = now;
        if (previous < 0 || now - previous < 5000 || now - previous > 20000 ||
                !ready(now) || now < nextActiveCleanup || !current.getAsBoolean()) return false;
        nextCheck = now + 60000;
        nextActiveCleanup = now + 120000;
        collect.run();
        return true;
    }

    boolean ready(long now) { return now >= nextCheck; }

    boolean check(long now, BooleanSupplier current) {
        return check(now, current, new File("/proc/self/fd")::list, Runtime.getRuntime()::gc);
    }

    // Worker only. Never acquire this monitor from the UI or call back into the player here.
    synchronized boolean check(long now, BooleanSupplier current, Supplier<String[]> read, Runnable collect) {
        if (!ready(now) || !current.getAsBoolean()) return false;
        nextCheck = now + 5000;
        try {
            if (!crowded(read.get())) return false;
            Thread.sleep(300);
            if (!current.getAsBoolean() || !crowded(read.get()) || !current.getAsBoolean()) return false;
            nextCheck = now + 60000;
            collect.run();
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (SecurityException denied) {
            // Some builds restrict procfs. Keep the platform policy.
        }
        return false;
    }
}
