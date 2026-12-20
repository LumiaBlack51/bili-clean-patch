package app.revanced.bilibili.clean;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class ReplayGateTest {
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        ReplayGate gate = new ReplayGate();
        SkipEngine engine = new SkipEngine();
        SkipEngine.Segment sponsor = new SkipEngine.Segment("ssn16:1:sponsor:20000", 20000, 45000);
        SkipEngine.Segment next = new SkipEngine.Segment("b", 60000, 86000);
        SkipEngine.Segment intro = new SkipEngine.Segment("c", 20000, 45000, "intro", "skip");
        List<SkipEngine.Segment> marks = Arrays.asList(sponsor, next);
        long video = engine.select("video");
        check(!gate.protects(sponsor));
        check(gate.hold(true, 19000, 100));
        // Results can arrive long after the user has released a timeline.
        gate.userSeek(21000, 150);
        check(gate.hold(false, 19000, 200));
        check(!gate.hold(false, 23000, 2200));
        gate.advanced(23000, 2200, Collections.emptyList());
        check(engine.load(video, marks, 100000));
        gate.advanced(32000, 12000, engine.markers());
        check(gate.protects(sponsor) && !gate.protects(next) && !gate.protects(intro));
        for (SkipEngine.Mode policy : Arrays.asList(SkipEngine.Mode.ALWAYS, SkipEngine.Mode.ONCE)) {
            check(engine.at(32000, true, true, s -> gate.protects(s) ? SkipEngine.Mode.SHOW : policy) == null);
            check(engine.at(62000, true, true, s -> gate.protects(s) ? SkipEngine.Mode.SHOW : policy) == next);
        }
        // A pause or a change of orientation cannot consume this exemption.
        check(!gate.hold(false, 33000, 94000) && gate.protects(sponsor));
        gate.advanced(45000, 110000, marks);
        check(!gate.protects(sponsor));
        gate.userSeek(19000, 110500);
        check(gate.protects(sponsor));
        gate.userSeek(45000, 110700);
        check(!gate.protects(sponsor));
        gate.userSeek(23000, 110800);
        gate.reset();
        check(!gate.protects(sponsor) && !gate.hold(false, 23000, 110801));
        // Fallback when the native bar reports only a pressed state.
        check(gate.hold(true, 70000, 120000));
        check(gate.hold(false, 32000, 120100));
        check(gate.protects(sponsor));
        gate.bind("BV1", 11, 123000);
        gate.userSeek(32000, 123100);
        gate.unbind(128000);
        gate.bind("BV1", 11, 128600);
        gate.advanced(38000, 129000, marks);
        check(gate.protects(sponsor));
        gate.bind("BV1", 12, 129100);
        check(!gate.protects(sponsor));
        gate.userSeek(32000, 129300);
        gate.unbind(129500);
        gate.bind("BV1", 12, 159500);
        check(!gate.protects(sponsor));
        gate.userSeek(32000, 170000);
        gate.bind("BV2", 12, 170010);
        check(!gate.protects(sponsor));
        System.out.println("PASS: drag, late marks, pause, portrait handoff, part change, next ad, reset");
    }
}
