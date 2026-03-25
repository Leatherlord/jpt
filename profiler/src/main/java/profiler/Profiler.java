package profiler;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class Profiler {

    private static final ThreadLocal<Deque<long[]>> STACK =
            ThreadLocal.withInitial(ArrayDeque::new);

    private static final ConcurrentHashMap<String, long[]> STATS =
            new ConcurrentHashMap<>();

    private Profiler() {}

    public static void enter(String name) {
        STACK.get().push(new long[]{System.nanoTime(), 0L});
    }

    public static void exit(String name) {
        Deque<long[]> stack = STACK.get();
        if (stack.isEmpty()) {
            return;
        }

        long[] frame = stack.pop();
        long inclusiveNs = System.nanoTime() - frame[0];
        long selfNs = inclusiveNs - frame[1];

        if (!stack.isEmpty()) {
            stack.peek()[1] += inclusiveNs;
        }

        long capturedInclusive = inclusiveNs;
        long capturedSelf = selfNs;
        STATS.merge(name, new long[]{1L, capturedInclusive, capturedSelf},
                (existing, update) -> new long[]{
                        existing[0] + update[0],
                        existing[1] + update[1],
                        existing[2] + update[2]
                });
    }

    public static Map<String, long[]> snapshot() {
        return new HashMap<>(STATS);
    }
}
