# Java Method Profiler — Design Specification

**Date:** 2026-03-25  
**Status:** Approved  
**Author:** AI + User collaboration

---

## Overview

A Java instrumentation-based profiler implemented as a `-javaagent` JAR. It intercepts every method call in configured packages at class-load time using Javassist bytecode injection, accumulates per-method statistics (call count, inclusive time, self time), and prints a sorted top-N report at JVM shutdown. No changes to the target program (Pokemon) are required.

---

## Goals

1. Instrument any Java program without source modification via `-javaagent`.
2. Collect per-method: call count, total inclusive time (ms), average inclusive time (ms), total self time (ms), average self time (ms).
3. Handle nested and recursive calls without double-counting using a thread-local call stack.
4. Print a configurable top-N report sorted by total inclusive time, self time, or average time.
5. Optionally export the report to a CSV file.
6. Validate correctness against the Pokemon test program.
7. Compare results with VisualVM (CPU sampling mode) and document findings.

---

## Non-Goals

- No support for multi-JVM or distributed tracing.
- No GUI or live monitoring — report is produced only at shutdown.
- No heap/memory profiling, only CPU time.
- No instrumentation of JDK bootstrap classes.
- No support for class retransformation after initial load.

---

## Module Structure

```
jpt/
├── pom.xml                          # Parent Maven POM
├── profiler/                        # Agent module
│   ├── pom.xml
│   └── src/
│       └── main/
│           ├── java/profiler/
│           │   ├── ProfilerAgent.java
│           │   ├── ProfilerTransformer.java
│           │   ├── Profiler.java
│           │   ├── MethodStats.java
│           │   └── ProfilerReport.java
│           └── resources/
│               └── META-INF/MANIFEST.MF
├── Pokemon/                         # Unchanged test target
│   ├── lib/Pokemon.jar
│   └── src/
│       └── *.java
└── tasks/
    └── prd-java-profiler.md
```

---

## Component Design

### `ProfilerAgent` (entry point)

- `premain(String agentArgs, Instrumentation inst)` parses agent args string.
- Supported args (key=value, comma-separated): `packages`, `topN`, `sortBy`, `csv`.
- Registers `ProfilerTransformer` with `inst`.
- Registers a JVM shutdown hook that calls `ProfilerReport.print(...)`.

**Agent args example:**
```
packages=ru.ifmo.se.pokemon;.,topN=15,sortBy=total,csv=report.csv
```

### `ProfilerTransformer` (Javassist instrumentation)

Implements `ClassFileTransformer`. For each class:

1. Check if the class name starts with any prefix from `packages`. If not, return `null` (skip).
2. Also skip `profiler.*` to prevent infinite recursion.
3. Load the class via Javassist `ClassPool.getDefault()`.
4. Iterate `ctClass.getDeclaredMethods()`.
5. Skip native and abstract methods.
6. Call `method.insertBefore("profiler.Profiler.enter(\"<fqn>\");")`.
7. Call `method.insertAfter("profiler.Profiler.exit(\"<fqn>\");", true)` — the `true` flag wraps in `try-finally`, ensuring exit is called even on exceptions.
8. Return `ctClass.toBytecode()`.

The fully-qualified method name format: `ClassName#methodName` (e.g., `ru.ifmo.se.pokemon.Battle#go`).

### `Profiler` (statistics registry)

```java
// Thread-local call stack for self-time tracking
private static final ThreadLocal<Deque<long[]>> STACK = ThreadLocal.withInitial(ArrayDeque::new);
// long[] = { startNanos, childNanos }

// Global stats map
private static final ConcurrentHashMap<String, long[]> STATS = new ConcurrentHashMap<>();
// long[] = { calls, totalInclusiveNs, totalSelfNs }

public static void enter(String name) {
    STACK.get().push(new long[]{ System.nanoTime(), 0L });
}

public static void exit(String name) {
    long[] frame = STACK.get().pop();
    long inclusiveNs = System.nanoTime() - frame[0];
    long selfNs = inclusiveNs - frame[1];

    // Add inclusive time to parent's child accumulator
    if (!STACK.get().isEmpty()) {
        STACK.get().peek()[1] += inclusiveNs;
    }

    // Atomically merge into global stats
    STATS.merge(name, new long[]{ 1, inclusiveNs, selfNs },
        (existing, update) -> new long[]{
            existing[0] + 1,
            existing[1] + inclusiveNs,
            existing[2] + selfNs
        });
}
```

### `MethodStats` (data record)

```java
record MethodStats(
    String name,
    long calls,
    long totalInclusiveNs,
    long totalSelfNs
) {
    double totalInclusiveMs() { return totalInclusiveNs / 1_000_000.0; }
    double avgInclusiveMs()   { return totalInclusiveMs() / calls; }
    double totalSelfMs()      { return totalSelfNs / 1_000_000.0; }
    double avgSelfMs()        { return totalSelfMs() / calls; }
}
```

### `ProfilerReport` (output)

Reads `STATS` from `Profiler`, converts to `List<MethodStats>`, sorts by the configured key, takes top N, and prints a formatted table.

**Output format:**
```
=== Profiler Report (top 10, sorted by: total inclusive time) ===
Method                                          | Calls |  Total ms | Avg ms  | Self ms | Avg Self ms
------------------------------------------------+-------+-----------+---------+---------+------------
ru.ifmo.se.pokemon.Battle#go                    |     1 |   452.310 | 452.310 |  12.004 |     12.004
ru.ifmo.se.pokemon.Pokemon#attack               |   124 |   231.440 |   1.866 |   8.234 |      0.066
...
```

Sort options: `total` (totalInclusiveMs), `self` (totalSelfMs), `avg` (avgInclusiveMs).

If `csv` arg is provided, also writes a CSV file with header:
```
method,calls,total_ms,avg_ms,self_ms,avg_self_ms
```

---

## Threading Model

- Each thread has its own `Deque<long[]>` stack — no cross-thread contention on the stack.
- `ConcurrentHashMap.merge()` provides atomic updates to global stats without locks.
- The shutdown hook runs in a single thread after all application threads have stopped.

---

## Build & Run

**Build:**
```bash
mvn clean package -pl profiler
```

**Run Pokemon with agent:**
```bash
java \
  -javaagent:profiler/target/profiler-agent.jar=packages=ru.ifmo.se.pokemon;.,topN=15,sortBy=total \
  -cp Pokemon/lib/Pokemon.jar:Pokemon/target/classes \
  Main
```

**Build Pokemon classes:**
```bash
javac -cp Pokemon/lib/Pokemon.jar -d Pokemon/target/classes Pokemon/src/*.java
```

---

## Comparison with VisualVM

1. Launch VisualVM (`jvisualvm`).
2. Run the Pokemon battle normally (no agent).
3. Attach VisualVM → Profiler tab → CPU sampling → Start.
4. Run the battle → Stop profiling → Export snapshot.
5. Run again with the custom agent.
6. Compare top-5 hotspot methods between both tools.
7. Document differences: sampling may miss short-lived methods; instrumentation adds overhead but catches every call.

---

## Success Criteria

- Agent JAR builds without errors via `mvn package`.
- Pokemon battle runs to completion with agent attached.
- Report prints at shutdown with correct call counts and non-zero times.
- Nested method calls (e.g., `Battle#go` → `Pokemon#attack` → `Move#apply`) show correct self-time separation.
- Top-N and sort key are configurable via agent args.
- CSV export produces a valid file when `csv=` arg is set.
- Comparison table with VisualVM is documented.

---

## Open Questions

- Should constructors (`<init>`) be included in profiling? (Current design: yes, they are methods.)
- Should static initializers (`<clinit>`) be included? (Current design: skip, they run once and can cause ClassPool issues.)
- Is there a need for a warm-up exclusion (skip first N calls per method)?
