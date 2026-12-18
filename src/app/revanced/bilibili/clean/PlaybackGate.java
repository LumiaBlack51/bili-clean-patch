package app.revanced.bilibili.clean;

/** Main-thread state. A reported PLAYING state alone can survive an audio route change. */
final class PlaybackGate {
    private long settleUntil;
    private long previous = -1;

    void outputRemoved(long now) {
        settleUntil = now + 1000;
        interrupted();
    }

    boolean ready(long now) { return now >= settleUntil; }

    void interrupted() { previous = -1; }

    boolean advancing(boolean playing, long position) {
        long last = previous;
        previous = playing && position >= 0 ? position : -1;
        return last >= 0 && previous > last && previous - last <= 1500;
    }
}
