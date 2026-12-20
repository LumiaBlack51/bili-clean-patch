package app.revanced.bilibili.clean;

import java.util.function.BooleanSupplier;

/** Playback heartbeat. One main-thread writer; one nonblocking read by the SSN worker. */
final class LocalAnalysisGate {
    private static final long STABLE_MS = 2500, STALE_MS = 800, RELEASE_MS = 10000;
    private static final int MAX_ATTEMPTS = 2;
    private long stableSince = -1;
    private volatile long lastAdvance = -1;
    private long interruptedAt = -1;
    private int attempts;

    static boolean eligible(boolean enabled, AirborneSources.Result result) {
        return enabled && result != null && result.segments.isEmpty();
    }

    static boolean automatic(SkipEngine.Mode mode) {
        return mode == SkipEngine.Mode.ONCE || mode == SkipEngine.Mode.ALWAYS;
    }

    // Manual source selection still controls community UI. A second source can veto
    // local inference but it must never supply extra markers to that UI.
    static boolean confirmedEmpty(String selected, AirborneSources.Result reply,
                                  BooleanSupplier current, AirborneSources.Reader reader) throws Exception {
        if (!eligible(true, reply) || !current.getAsBoolean()) return false;
        if (AirborneSources.AUTO.equals(AirborneSources.normalize(selected))) return true;
        AirborneSources.Result check = AirborneSources.query(AirborneSources.AUTO, current,
                host -> host.equals(reply.host) ? reply.segments : reader.read(host));
        return eligible(true, check);
    }

    void newVideo() {
        reset();
        attempts = 0;
    }

    boolean beginAttempt() {
        if (attempts >= MAX_ATTEMPTS) return false;
        attempts++;
        return true;
    }

    void reset() {
        stableSince = lastAdvance = interruptedAt = -1;
    }

    void update(long now, boolean advancing) {
        if (!advancing) {
            if (interruptedAt < 0) interruptedAt = now;
            stableSince = lastAdvance = -1;
            return;
        }
        if (lastAdvance < 0 || now - lastAdvance >= STALE_MS) stableSince = now;
        interruptedAt = -1;
        lastAdvance = now;
    }

    boolean stable(long now) {
        return stableSince >= 0 && now - stableSince >= STABLE_MS && active(now);
    }

    boolean active(long now) {
        long last = lastAdvance;
        return last >= 0 && now >= last && now - last < STALE_MS;
    }

    boolean release(long now) {
        return interruptedAt >= 0 && now - interruptedAt >= RELEASE_MS;
    }
}
