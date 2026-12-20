package app.revanced.bilibili.clean;

public final class PlaybackGateTest {
    private static void check(boolean value, String name) {
        if (!value) throw new AssertionError(name);
    }

    public static void main(String[] args) {
        PlaybackGate gate = new PlaybackGate();
        check(gate.ready(0), "initially ready");
        check(!gate.advancing(true, 1000), "first sample");
        check(gate.advancing(true, 1200), "normal progress");
        check(!gate.advancing(false, 1300), "paused");
        check(!gate.advancing(true, 1300), "resume with stale position");
        check(!gate.advancing(true, 1300), "stuck media clock");
        check(gate.advancing(true, 1500), "recovered");
        gate.outputRemoved(900);
        check(!gate.ready(1899), "route changing");
        gate.outputRemoved(1800);
        gate.interrupted();
        check(!gate.ready(2799), "new removal extends delay across rebind");
        check(gate.ready(2800), "route settled");
        check(!gate.advancing(true, 1600), "old samples discarded");
        check(gate.advancing(true, 1700), "resumed progression");
        check(!gate.advancing(true, 900), "rewind");
        check(!gate.advancing(true, 9000), "seek");
        gate.interrupted();
        check(!gate.advancing(true, 9200), "no cross-activity progress");
        check(!gate.advancing(true, -1), "invalid clock");
        check(!gate.advancing(true, 9600), "clock reset");
        gate.sleep(10000);
        check(gate.idle(), "rest on paused player");
        check(!gate.wake(10200, false), "ignore final clock after pause");
        check(gate.wake(10200, true), "state notification triggers prompt recheck");
        check(!gate.wake(10201, true), "deduplicate duplicate wake callbacks");
        gate.sleep(11000);
        check(gate.wake(13000, false), "new clock after pause");
        check(!gate.advancing(true, 12000), "ignore stale position after resume");
        gate.sleep(14000);
        gate.resume();
        check(!gate.idle() && !gate.wake(14001, true), "lifecycle rebind does not need another signal");
        System.out.println("PlaybackGateTest: 24 passed");
    }
}
