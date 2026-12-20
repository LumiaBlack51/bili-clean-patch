package app.revanced.bilibili.clean;

/** Protect only the sponsor interval the viewer sought into, including late model results.
 * Driven by the host seek callback and native bar state, never by normal playback speed. */
final class ReplayGate {
    private static final long LEAD_MS = 1500;
    private static final long SETTLE_MS = 1200;
    private long target = -1, settlingUntil;
    private boolean wasPressed, seekDuringPress;

    private String video = "";
    private long part, forgetAfter = Long.MAX_VALUE;

    // The host may destroy the portrait Activity before it binds the original
    // player again. Hold just the seek position across that short handoff.
    void unbind(long now) {
        wasPressed = seekDuringPress = false;
        forgetAfter = now + 15000;
    }

    void bind(String bvid, long cid, long now) {
        if (!video.equals(bvid) || part != cid || now > forgetAfter) reset();
        video = bvid;
        part = cid;
        forgetAfter = Long.MAX_VALUE;
    }

    void reset() {
        target = -1;
        settlingUntil = 0;
        wasPressed = seekDuringPress = false;
    }

    void userSeek(long destination, long now) {
        if (destination < 0) return;
        target = destination;
        settlingUntil = now + SETTLE_MS;
        seekDuringPress = true;
    }

    /** Don't fight an in-progress drag. Some timelines only publish the new clock on release. */
    boolean hold(boolean pressed, long position, long now) {
        if (pressed) {
            wasPressed = true;
            return true;
        }
        if (wasPressed && !seekDuringPress) userSeek(position, now);
        wasPressed = seekDuringPress = false;
        return now < settlingUntil;
    }

    boolean protects(SkipEngine.Segment s) {
        return target >= 0 && "sponsor".equals(s.category) &&
                target >= s.start - LEAD_MS && target < s.end;
    }

    void advanced(long position, long now, java.util.List<SkipEngine.Segment> marks) {
        if (target < 0 || now < settlingUntil || marks.isEmpty()) return;
        for (SkipEngine.Segment s : marks) if (protects(s) && position < s.end) return;
        target = -1;
    }
}
