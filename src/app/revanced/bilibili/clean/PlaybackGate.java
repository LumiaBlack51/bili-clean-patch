package app.revanced.bilibili.clean;

/** Main-thread state. A reported PLAYING state alone can survive an audio route change. */
final class PlaybackGate {
    private long settleUntil;
    private long previous = -1;
    private boolean idle;
    private long nextClock;

    boolean idle() { return idle; }

    /** No timer reads the player while paused. Only a new host event can wake it. */
    void sleep(long now) {
        interrupted();
        idle = true;
        nextClock = now + 800;
    }

    boolean wake(long now, boolean stateChange) {
        if (!idle || (!stateChange && now < nextClock)) return false;
        idle = false;
        return true;
    }

    void resume() { idle = false; interrupted(); }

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
