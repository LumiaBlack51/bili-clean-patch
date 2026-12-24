package app.revanced.bilibili.clean;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

public final class PlaybackPressureTest {
    private static String[] range(int start, int count) {
        String[] names = new String[count];
        for (int i = 0; i < count; i++) names[i] = Integer.toString(start + i);
        return names;
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        String[] full = range(0, 1024);
        check(!PlaybackPressure.crowded(null), "procfs unavailable");
        check(!PlaybackPressure.crowded(range(0, 992)), "temporary descriptor");
        check(PlaybackPressure.crowded(range(0, 993)), "reserve boundary");
        check(!PlaybackPressure.crowded(range(1024, 1250)), "high numbers do not count");
        String[] bad = full.clone();
        bad[1000] = "unknown";
        check(!PlaybackPressure.crowded(bad), "malformed input");
        PlaybackPressure gate = new PlaybackPressure();
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger samples = new AtomicInteger();
        check(!gate.check(0, () -> false, () -> full, calls::incrementAndGet), "stale player");
        check(!gate.check(0, () -> true, () -> samples.incrementAndGet() == 1 ? full : null,
                calls::incrementAndGet), "transient pressure");
        check(!gate.ready(4999) && gate.ready(5000), "probe throttle");
        samples.set(0);
        check(!gate.check(5000, () -> samples.get() < 2, () -> {
            samples.incrementAndGet();
            return full;
        }, calls::incrementAndGet), "resumed during second read");
        check(!gate.check(10000, () -> true, () -> { throw new SecurityException(); },
                calls::incrementAndGet), "restricted procfs");
        check(gate.check(15000, () -> true, () -> full, calls::incrementAndGet), "sustained pressure");
        check(!gate.check(74999, () -> true, () -> full, calls::incrementAndGet), "cleanup throttle");
        check(calls.get() == 1 && gate.ready(75000), "cleanup count");
        for (String list : args) {
            String[] fds = list.split(",");
            check(new PlaybackPressure().check(0, () -> true, () -> fds, calls::incrementAndGet),
                    "replayed pressure");
            System.out.println("snapshot size=" + fds.length + " low=" +
                    Arrays.stream(fds).filter(x -> Integer.parseInt(x) < 1024).count());
        }
        System.out.println("PlaybackPressure tests passed");
    }
}
