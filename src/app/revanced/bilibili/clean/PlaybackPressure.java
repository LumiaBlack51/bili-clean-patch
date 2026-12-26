package app.revanced.bilibili.clean;

import java.io.File;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Ask ART to collect unreachable objects only during sustained, low-numbered FD pressure. */
final class PlaybackPressure {
    private static final int RANGE = 1024, RESERVE = 32;
    static final int LIMIT = RANGE - 64;
    private static final int SEVERE = RANGE - RESERVE, CRITICAL = RANGE - 16;
    private volatile long nextCheck;

    private volatile long limitedUntil;
    private volatile long stopUntil;
    private long lastSevere = -1;
    private long nextActiveCleanup;

    // Only the Story selector reads this on its hot path. Never wait for a worker here.
    int preloadWindow(long now) {
        if (now < stopUntil) return 0;
        return now < limitedUntil ? 1 : 2;
    }

    // Only a completed probe earns the full interval. A swipe during the confirmation
    // read should leave the next player's callbacks eligible after a short backoff.
    long nextProbeAt(long started, boolean cancelled) {
        if (cancelled) return started + 1000;
        return started + (started < limitedUntil ? 6000 : 8000);
    }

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
        return low > SEVERE;
    }

    // Do not depend on a second playback interval if BOTH reads are already critical.
    // Even then the shared pause and active collection cooldowns apply.
    synchronized boolean playing(long now, int first, int second, BooleanSupplier current, Runnable collect) {
        if (!current.getAsBoolean()) return false;
        int low = Math.min(first, second);
        if (low > LIMIT) limitedUntil = now + 30000;
        if (low <= SEVERE) {
            lastSevere = -1;
            return false;
        }
        stopUntil = now + 12000;
        long previous = lastSevere;
        boolean sustained = previous >= 0 && now - previous >= 5000 && now - previous <= 20000;
        if (previous < 0 || now - previous >= 5000) lastSevere = now;
        if (low <= CRITICAL && !sustained) return false;
        if (!ready(now) || now < nextActiveCleanup || !current.getAsBoolean()) return false;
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
