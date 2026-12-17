import app.revanced.bilibili.clean.AirborneSources;
import app.revanced.bilibili.clean.SkipEngine;
import java.io.IOException;
import java.util.*;
import static app.revanced.bilibili.clean.AirborneSources.*;

public class AirborneSourcesTest {
    static void check(boolean pass) { if (!pass) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        List<String> seen = new ArrayList<>();
        List<SkipEngine.Segment> data = Collections.singletonList(new SkipEngine.Segment("a", 1, 2));
        Result first = query(AUTO, () -> true, host -> { seen.add(host); return data; });
        check(first.segments == data && seen.equals(List.of(PRIMARY)));
        for (boolean fail : new boolean[]{true, false}) {
            seen.clear();
            Result next = query(AUTO, () -> true, host -> {
                seen.add(host);
                if (host.equals(BACKUP)) return data;
                if (fail) throw new IOException();
                return List.of();
            });
            check(next.host.equals(BACKUP) && next.segments == data && seen.equals(List.of(PRIMARY, BACKUP)));
        }
        for (String key : List.of(PRIMARY, BACKUP, LEGACY)) {
            seen.clear();
            check(query(key, () -> true, host -> { seen.add(host); return List.of(); }).segments.isEmpty());
            check(seen.equals(List.of(key)));
        }
        check(query("unknown", () -> true, host -> { check(!host.equals("unknown")); return data; }).host.equals(PRIMARY));
        check(query(AUTO, () -> true, host -> List.of()).segments.isEmpty());
        for (boolean both : new boolean[]{false,true}) {
            try {
                query(AUTO, () -> true, host -> {
                    if (both || host.equals(BACKUP)) throw new IOException();
                    return List.of();
                });
                throw new AssertionError();
            } catch (IOException expected) {}
        }
        seen.clear();
        check(query(AUTO, () -> false, host -> { throw new AssertionError(); }) == null);
        check(query(AUTO, seen::isEmpty, host -> { seen.add(host); return data; }) == null);
        seen.clear();
        check(query(AUTO, seen::isEmpty, host -> { seen.add(host); throw new IOException(); }) == null);
        check(seen.equals(List.of(PRIMARY)));
        System.out.println("PASS: source ordering, single source, no duplicates, empty, failure, stale, allowlist");
    }
}
