package app.revanced.bilibili.clean;

import java.util.Collections;

public class LocalAnalysisGateTest {
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        AirborneSources.Result empty = new AirborneSources.Result("test", Collections.emptyList());
        AirborneSources.Result marked = new AirborneSources.Result("test", Collections.singletonList(
            new SkipEngine.Segment("intro", 0, 100, "intro", "skip")));
        check(LocalAnalysisGate.eligible(true,empty));
        check(!LocalAnalysisGate.eligible(true,marked));
        check(!LocalAnalysisGate.eligible(true,null));
        check(!LocalAnalysisGate.eligible(false,empty));
        check(LocalAnalysisGate.automatic(SkipEngine.Mode.ONCE));
        check(LocalAnalysisGate.automatic(SkipEngine.Mode.ALWAYS));
        for (SkipEngine.Mode mode : new SkipEngine.Mode[]{SkipEngine.Mode.MANUAL, SkipEngine.Mode.SHOW, SkipEngine.Mode.DISABLED})
            check(!LocalAnalysisGate.automatic(mode));
        check(LocalAnalysisGate.confirmedEmpty(AirborneSources.AUTO, empty, () -> true,
            host -> {throw new AssertionError("auto source already verified");}));
        for (String source : new String[]{AirborneSources.PRIMARY,AirborneSources.BACKUP,AirborneSources.LEGACY}) {
            AirborneSources.Result manual = new AirborneSources.Result(source, Collections.emptyList());
            check(!LocalAnalysisGate.confirmedEmpty(source,manual,()->true,host->marked.segments));
            check(LocalAnalysisGate.confirmedEmpty(source,manual,()->true,host->{
                check(!source.equals(host));
                return Collections.emptyList();
            }));
            check(!LocalAnalysisGate.confirmedEmpty(source,manual,()->false,host->{throw new AssertionError();}));
            try {
                LocalAnalysisGate.confirmedEmpty(source,manual,()->true,host->{throw new java.io.IOException();});
                throw new AssertionError("failed mirror must veto detection");
            } catch (java.io.IOException expected) {}
        }

        LocalAnalysisGate a = new LocalAnalysisGate();
        check(a.beginAttempt());
        a.reset();
        check(a.beginAttempt());
        a.reset();
        check(!a.beginAttempt());
        a.newVideo();
        check(a.beginAttempt());
        PlaybackGate player = new PlaybackGate();
        check(!a.active(0));
        for (int i=0;i<=14;i++) {
            a.update(i*200,player.advancing(true,i*200));
            check(a.stable(i*200)==(i==14));
        }
        check(!a.active(3600)); // a busy main loop does not keep the worker alive
        a.update(3700,player.advancing(true,3700));
        check(!a.stable(3700));
        a.update(3900,player.advancing(true,3700));
        check(!a.active(3900)); // buffering
        a.update(4100,player.advancing(true,30000));
        check(!a.active(4100)); // seek
        a.update(4300,player.advancing(false,30000));
        check(!a.release(13899) && a.release(13900));
        a.update(14100,true);
        check(!a.release(14100) && !a.stable(14100));
        a.reset();
        check(!a.active(14101) && !a.stable(14101));
        System.out.println("PASS: empty-only SSN fallback, startup delay, stall, stale heartbeat, seek, pause and release");
    }
}
