# PRD: Java Method Profiler (Instrumentation-Based)

---

## 1. Introduction / Overview

This document describes a custom Java method profiler implemented as a `-javaagent` JAR using Javassist bytecode instrumentation. The profiler intercepts every method call in a configurable set of packages at class-load time, collects runtime statistics, and prints a ranked report when the JVM shuts down.

**Problem it solves:** Developers and students need a low-friction way to identify the most expensive methods in a Java program without modifying source code or using heavyweight commercial tools. This profiler attaches transparently via a single JVM flag.

**Goal:** Build a working Java profiler that measures call count, inclusive time, and self time per method, renders a configurable top-N report, and is validated against the existing Pokemon battle simulation program.

---

## 2. Goals

1. Instrument any Java program at class-load time without modifying its source code.
2. Collect the following per-method metrics: call count, total inclusive time (ms), average inclusive time (ms), total self time (ms), average self time (ms).
3. Correctly handle nested and recursive method calls without double-counting.
4. Print a sorted top-N report to stdout at JVM shutdown.
5. Support configurable top-N count and sort key (total time, self time, or average time).
6. Optionally export the report as a CSV file.
7. Validate against the Pokemon test program.
8. Compare profiler output with VisualVM CPU sampling and document findings.

---

## 3. User Stories

- **As a student**, I want to run the Pokemon battle simulation with the profiler attached (just one extra JVM flag) so that I can see which methods consume the most CPU time without touching the Pokemon source code.
- **As a developer**, I want to configure which packages are instrumented so that JDK internals do not pollute the report.
- **As a developer**, I want to sort the report by total time, self time, or average time so that I can focus on different types of bottlenecks.
- **As a student**, I want to compare profiler results with VisualVM so that I can understand the difference between instrumentation-based and sampling-based profiling.

---

## 4. Functional Requirements

### Agent & Instrumentation
1. The profiler **must** be packaged as a JAR with a valid `Premain-Class` manifest entry so it can be attached via `-javaagent:profiler.jar=<args>`.
2. The agent **must** accept a `packages` argument (semicolon-separated prefixes) to limit which classes are instrumented.
3. The transformer **must** skip classes in the `profiler.*` package to prevent infinite recursion.
4. The transformer **must** skip native and abstract methods.
5. The transformer **must** skip static initializers (`<clinit>`).
6. The transformer **must** inject `Profiler.enter(methodName)` at every method entry point.
7. The transformer **must** inject `Profiler.exit(methodName)` as a finally-wrapped exit so it is called on both normal return and exception throw.
8. The fully-qualified method name format **must** be `ClassName#methodName` (e.g., `ru.ifmo.se.pokemon.Battle#go`).

### Statistics Collection
9. The profiler **must** track per-method: `calls` (long), `totalInclusiveNs` (long), `totalSelfNs` (long).
10. Self-time **must** be calculated as `inclusiveTime - sum(direct callee inclusive times)` using a per-thread call stack.
11. Statistics updates **must** be thread-safe (use `ConcurrentHashMap.merge`).

### Report
12. The report **must** be printed to stdout at JVM shutdown via a shutdown hook.
13. The agent **must** accept a `topN` argument (integer, default 20) controlling how many methods appear in the report.
14. The agent **must** accept a `sortBy` argument with values `total` (default), `self`, or `avg`.
15. The report **must** display columns: `Method | Calls | Total ms | Avg ms | Self ms | Avg Self ms`.
16. The report **must** be sorted descending by the chosen metric.
17. When a `csv=<path>` argument is provided, the profiler **must** also write the full (unsorted/all methods) data to a CSV file with header `method,calls,total_ms,avg_ms,self_ms,avg_self_ms`.

### Build & Integration
18. The profiler **must** build with `mvn clean package` into a fat JAR (all Javassist classes included via `maven-shade-plugin` or `maven-assembly-plugin`).
19. The Pokemon test program **must** run successfully with the agent attached (no crashes, battle completes, report prints).

---

## 5. Non-Goals (Out of Scope)

- No GUI or live monitoring dashboard.
- No heap/memory profiling — CPU time only.
- No instrumentation of JDK bootstrap classes (e.g., `java.lang.*`).
- No distributed tracing or multi-JVM support.
- No class retransformation after initial load.
- No warm-up exclusion logic (skip first N invocations).

---

## 6. Design Considerations

### Technology
- **Instrumentation library:** Javassist (injects Java source strings, handles try-finally wrapping automatically)
- **Build tool:** Maven (parent POM + `profiler` child module)
- **Java version:** 24
- **Key Javassist methods:** `CtMethod.insertBefore()`, `CtMethod.insertAfter(..., asFinally=true)`

### Project Layout
```
jpt/
├── pom.xml                    # Parent POM
├── profiler/                  # Agent module → produces profiler-agent.jar
│   └── src/main/java/profiler/
│       ├── ProfilerAgent.java
│       ├── ProfilerTransformer.java
│       ├── Profiler.java
│       ├── MethodStats.java
│       └── ProfilerReport.java
└── Pokemon/                   # Existing, unchanged
```

### Self-Time Tracking
Each thread maintains a stack of `[startNanos, childNanos]` frames. On `exit`:
- `inclusive = now - startNanos`
- `self = inclusive - childNanos`
- Parent frame's `childNanos += inclusive`

### Run Command
```bash
java \
  -javaagent:profiler/target/profiler-agent.jar=packages=ru.ifmo.se.pokemon;.,topN=15,sortBy=total \
  -cp Pokemon/lib/Pokemon.jar:Pokemon/target/classes \
  Main
```

---

## 7. Technical Considerations

- **Fat JAR required:** The agent JAR must contain Javassist classes. Use `maven-shade-plugin` with `<shadedArtifactAttached>false</shadedArtifactAttached>` and relocate Javassist to avoid conflicts with the target application's classpath.
- **ClassPool bootstrap:** Use `ClassPool.getDefault()` and `classPool.appendSystemPath()` so Javassist can resolve superclass references.
- **Avoid ClassPool memory leak:** Call `ctClass.detach()` after `toBytecode()` to release the class from the pool.
- **Java 24 compatibility:** Javassist 3.30+ supports Java 24 bytecode. Pin this version in the POM.
- **VisualVM comparison:** Use `$JAVA_HOME/bin/jvisualvm` (ships with JDK). Attach to the Pokemon process, enable CPU sampling, run the battle, stop sampling, and note the top hot methods.

---

## 8. Success Metrics

- `mvn clean package` in the `profiler` module completes without errors.
- The Pokemon battle runs to completion with the agent attached (exit code 0, report printed).
- The report contains at least 10 rows with non-zero call counts and times.
- Nested calls (`Battle#go` → `Pokemon#attack` → move methods) show correct self-time (self < inclusive for parent callers).
- Top-N and sort key are changeable via agent args and reflected in the output.
- CSV file is produced when the `csv=` arg is set and is parseable.
- A written comparison table between the custom profiler and VisualVM exists in the lab report.

---

## 9. Open Questions

1. Should constructors (`<init>`) be included in profiling? (Proposed default: **yes**.)
2. Should the `packages` arg use semicolons or commas as separators? (Proposed: **semicolons**, to avoid conflict with other comma-separated args.)
3. Should the profiler suppress its own stdout output (e.g., `[Profiler] Attached...`) or print a banner? (Proposed: print a one-line banner on attach for clarity.)
4. Is there a requirement for the lab report to be a separate document, or is stdout output sufficient for submission?
