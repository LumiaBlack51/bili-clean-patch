package app.revanced.bilibili.clean;

import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Mirrors share a dataset. Never concatenate their results or retry a stale video. */
public final class AirborneSources {
    private AirborneSources() {}

    public static final String AUTO = "auto";
    public static final String PRIMARY = "bsb.prts.cc";
    public static final String BACKUP = "bsb.mugendaimewtype.com";
    public static final String LEGACY = "www.bsbsb.top";

    public static String normalize(String key) {
        return PRIMARY.equals(key) || BACKUP.equals(key) || LEGACY.equals(key) ? key : AUTO;
    }

    public interface Reader {
        List<SkipEngine.Segment> read(String host) throws Exception;
    }

    public static final class Result {
        public final String host;
        public final List<SkipEngine.Segment> segments;
        Result(String host, List<SkipEngine.Segment> segments) {
            this.host = host;
            this.segments = segments;
        }
    }

    /** Null means cancelled. A valid empty reply is distinct from a failed request. */
    public static Result query(String key, BooleanSupplier current, Reader reader) throws Exception {
        String selected = normalize(key);
        String[] hosts = AUTO.equals(selected) ? new String[]{PRIMARY, BACKUP} : new String[]{selected};
        Exception failure = null;
        for (String host : hosts) {
            if (!current.getAsBoolean()) return null;
            try {
                List<SkipEngine.Segment> segments = reader.read(host);
                if (!current.getAsBoolean()) return null;
                if (!segments.isEmpty()) return new Result(host, segments);
            } catch (Exception e) {
                failure = e;
            }
        }
        if (!current.getAsBoolean()) return null;
        if (failure != null) throw failure;
        return new Result(selected, Collections.emptyList());
    }
}
