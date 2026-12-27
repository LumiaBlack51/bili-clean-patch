package app.revanced.bilibili.clean;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import app.revanced.bilibili.clean.PlaybackPressure.Probe;

public final class PlaybackPressureTest {
    private static String[] range(int start, int count) {
        String[] names = new String[count];
        for (int i = 0; i < count; i++) names[i] = Integer.toString(start + i);
        return names;
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }

    private static void activeStory() {
        PlaybackPressure gate = new PlaybackPressure();
        AtomicInteger calls = new AtomicInteger();
        Runnable gc = calls::incrementAndGet;
        check(gate.preloadWindow(0) == 2, "normal window");
        gate.playing(0, 1024, 960, () -> true, gc);
        gate.playing(8000, 1024, 1024, () -> false, gc);
        check(gate.preloadWindow(8000) == 2, "spike or obsolete player");
        gate.playing(16000, 961, 961, () -> true, gc);
        check(gate.preloadWindow(16000) == 1 && gate.preloadWindow(46000) == 2,
                "limit only future preloads for 30s");
        gate.playing(48000, 1008, 1008, () -> true, gc);
        gate.playing(56000, 1009, 992, () -> true, gc);
        gate.playing(64000, 1008, 1008, () -> true, gc);
        gate.playing(90000, 1008, 1008, () -> true, gc);
        check(calls.get() == 0, "stale observation and partial recovery");
        check(gate.playing(98000, 1008, 1008, () -> true, gc), "two severe samples");
        check(!gate.ready(157999) && gate.ready(158000), "shared cleanup cooldown");
        for (int t = 106000; t < 218000; t += 8000)
            check(!gate.playing(t, 1024, 1024, () -> true, gc), "active cleanup cooldown");
        check(gate.playing(218000, 1014, 1024, () -> true, gc) && calls.get() == 2,
                "sustained pressure after cooldown");
        AtomicInteger token = new AtomicInteger();
        gate = new PlaybackPressure();
        gate.playing(0, 1008, 1008, () -> true, gc);
        check(!gate.playing(8000, 1009, 1009, () -> token.getAndIncrement() == 0, gc),
                "cancellation before collection");
        check(gate.check(9000, () -> true, () -> range(0, 1009), gc), "pause cleanup");
        check(!gate.playing(16000, 1009, 1009, () -> true, gc) && calls.get() == 3,
                "paused cleanup also throttles active requests");
    }

    private static void rapidSwipes() {
        PlaybackPressure gate = new PlaybackPressure();
        AtomicInteger calls = new AtomicInteger();
        Runnable gc = calls::incrementAndGet;
        check(gate.nextProbeAt(0, Probe.COMPLETE) == 8000, "normal interval");
        check(gate.nextProbeAt(0, Probe.CANCELLED) == 1000, "cancelled confirmation can retry on next player");
        check(gate.nextProbeAt(0, Probe.UNAVAILABLE) == 1000, "transient procfs failure");
        check(gate.nextProbeAt(1000, Probe.UNAVAILABLE) == 9000, "persistent read failure");
        check(gate.nextProbeAt(9000, Probe.COMPLETE) == 17000, "normal interval after recovery");
        check(gate.nextProbeAt(17000, Probe.UNAVAILABLE) == 18000, "retry budget restored");
        check(new PlaybackPressure().nextProbeAt(0, Probe.DENIED) == 8000, "restricted procfs");
        check(!gate.playing(0, 1024, 1024, () -> false, gc) && gate.preloadWindow(0) == 2,
                "cancelled critical read must not change the queue");
        check(!gate.playing(1000, 1024, 992, () -> true, gc) && gate.preloadWindow(1000) == 1,
                "a single critical observation does not stop preloads");
        check(gate.nextProbeAt(1000, Probe.COMPLETE) == 7000, "limited interval");
        check(!gate.playing(7000, 1024, 1008, () -> true, gc) && gate.preloadWindow(7000) == 0,
                "severe but not critical on second read");
        check(gate.playing(8000, 1009, 1024, () -> true, gc), "first confirmed critical probe");
        check(gate.preloadWindow(19999) == 0 && gate.preloadWindow(20000) == 1 &&
                gate.preloadWindow(38000) == 2, "recover preload in stages");
        check(!gate.playing(127999, 1024, 1024, () -> true, gc) && gate.preloadWindow(127999) == 0,
                "still limit preloads during active cooldown");
        check(gate.playing(128000, 1024, 1024, () -> true, gc) && calls.get() == 2,
                "critical pressure respects the full cooldown");
    }

    private static void cancelledCommit() {
        for (int low : new int[]{961, 993, 1024}) {
            PlaybackPressure gate = new PlaybackPressure();
            AtomicInteger token = new AtomicInteger(), calls = new AtomicInteger();
            gate.playing(0, low, low, () -> token.getAndIncrement() == 0, calls::incrementAndGet);
            check(gate.preloadWindow(0) == 2 && gate.preloadWindow(12000) == 2,
                    "cancelled probe changed the preload window");
            gate.playing(7000, 993, 993, () -> true, calls::incrementAndGet);
            check(calls.get() == 0, "cancelled probe counted toward sustained pressure");
        }
    }

    private static void resumeAfterProbe() {
        for (String[] sample : new String[][] {range(0, 400), null, range(0, 1024)}) {
            PlaybackPressure gate = new PlaybackPressure();
            AtomicInteger token = new AtomicInteger(), calls = new AtomicInteger();
            check(!gate.check(0, () -> token.getAndIncrement() == 0, () -> sample, calls::incrementAndGet),
                    "unexpected pause cleanup");
            check(!gate.ready(1500), "pause reads should still be throttled");
            check(gate.playing(1500, 1024, 1024, () -> true, calls::incrementAndGet),
                    "pause probe without cleanup blocked critical playback cleanup");
            check(!gate.playing(7500, 1024, 1024, () -> true, calls::incrementAndGet) &&
                    !gate.ready(61499) && gate.ready(61500) && calls.get() == 1,
                    "cooldowns start on actual cleanup");
        }
    }

    public static void main(String[] args) {
        activeStory();
        rapidSwipes();
        cancelledCommit();
        resumeAfterProbe();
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
            int low = PlaybackPressure.lowCount(fds);
            PlaybackPressure active = new PlaybackPressure();
            boolean immediate = active.playing(0, low, low, () -> true, calls::incrementAndGet);
            check(active.preloadWindow(0) == 0 && immediate == (low > 1008),
                    "stop speculative work and prioritize confirmed critical samples");
            check(active.playing(6000, low, low, () -> true, calls::incrementAndGet) != immediate,
                    "exactly one cleanup across two probes");
            System.out.println("snapshot size=" + fds.length + " low=" +
                    Arrays.stream(fds).filter(x -> Integer.parseInt(x) < 1024).count());
        }
        System.out.println("PlaybackPressure tests passed");
    }
}
