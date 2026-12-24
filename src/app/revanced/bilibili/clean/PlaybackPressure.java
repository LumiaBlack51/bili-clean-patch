package app.revanced.bilibili.clean;

import java.io.File;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Ask ART to collect unreachable objects only during sustained, low-numbered FD pressure. */
final class PlaybackPressure {
    private static final int RANGE = 1024, RESERVE = 32;
    private volatile long nextCheck;

    static boolean crowded(String[] names) {
        if (names == null || names.length <= RANGE - RESERVE) return false;
        int low = 0;
        for (String name : names) {
            try {
                int n = Integer.parseInt(name);
                if (n < 0) return false;
                if (n < RANGE) low++;
            } catch (NumberFormatException malformed) {
                return false;
            }
        }
        // Directory enumeration can occupy one temporary slot.
        return low > RANGE - RESERVE;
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
