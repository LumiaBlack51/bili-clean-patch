package app.revanced.bilibili.clean;

import java.io.File;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Ask ART to collect unreachable objects only during sustained, low-numbered FD pressure. */
final class PlaybackPressure {
    private static final int RANGE = 1024, RESERVE = 32;
    static final int LIMIT = RANGE - 64;
    private static final int SEVERE = RANGE - RESERVE, CRITICAL = RANGE - 16;
    private volatile long nextPausedProbe;
    private volatile long nextCleanup;
    private boolean retryingRead;

    private volatile long limitedUntil;
    private volatile long stopUntil;
    private long lastSevere = -1;
    private long nextActiveCleanup;

    // Only the Story selector reads this on its hot path. Never wait for a worker here.
    int preloadWindow(long now) {
        if (now < stopUntil) return 0;
        return now < limitedUntil ? 1 : 2;
    }

    enum Probe { COMPLETE, CANCELLED, UNAVAILABLE, DENIED }

    // Called only by the single active probe worker. Retry an occasional failed read
    // promptly, but don't poll restricted procfs at 1 Hz until the next successful read.
    long nextProbeAt(long started, Probe result) {
        if (result == Probe.CANCELLED) return started + 1000;
        if (result != Probe.COMPLETE) {
            boolean quickRetry = result == Probe.UNAVAILABLE && !retryingRead;
            retryingRead = true;
            return started + (quickRetry ? 1000 : 8000);
        }
        retryingRead = false;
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
        long previous = lastSevere;
        boolean sustained = previous >= 0 && now - previous >= 5000 && now - previous <= 20000;
        boolean cleanup = (low > CRITICAL || (low > SEVERE && sustained)) &&
                now >= nextCleanup && now >= nextActiveCleanup;
        // Commit the window and pressure history together, even during a cleanup
        // cooldown, but only after the final validity check.
        if (low < 0 || !current.getAsBoolean()) return false;
        if (low > LIMIT) limitedUntil = now + 30000;
        if (low <= SEVERE) {
            lastSevere = -1;
            return false;
        }
        stopUntil = now + 12000;
        if (previous < 0 || now - previous >= 5000) lastSevere = now;
        if (!cleanup) return false;
        nextCleanup = now + 60000;
        nextActiveCleanup = now + 120000;
        collect.run();
        return true;
    }

    boolean ready(long now) { return now >= nextPausedProbe && now >= nextCleanup; }

    boolean check(long now, BooleanSupplier current) {
        return check(now, current, new File("/proc/self/fd")::list, Runtime.getRuntime()::gc);
    }

    // Worker only. Never acquire this monitor from the UI or call back into the player here.
    synchronized boolean check(long now, BooleanSupplier current, Supplier<String[]> read, Runnable collect) {
        if (!ready(now) || !current.getAsBoolean()) return false;
        nextPausedProbe = now + 5000;
        try {
            if (!crowded(read.get())) return false;
            Thread.sleep(300);
            if (!current.getAsBoolean() || !crowded(read.get()) || !current.getAsBoolean()) return false;
            nextCleanup = now + 60000;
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
