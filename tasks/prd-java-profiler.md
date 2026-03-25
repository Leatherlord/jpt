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
6. Export all collected method data as a CSV file when requested.
7. Validate against the Pokemon test program.
8. Compare profiler output with JFR (Java Flight Recorder) CPU sampling and document findings.

---

## 3. User Stories

- **As a student**, I want to run the Pokemon battle simulation with the profiler attached (just one extra JVM flag) so that I can see which methods consume the most CPU time without touching the Pokemon source code.
- **As a developer**, I want to configure which packages are instrumented so that JDK internals do not pollute the report.
- **As a developer**, I want to sort the report by total time, self time, or average time so that I can focus on different types of bottlenecks.
- **As a student**, I want to compare profiler results with JFR (Java Flight Recorder) so that I can understand the difference between instrumentation-based and sampling-based profiling.

---

## 4. Functional Requirements

### Agent & Configuration
1. The profiler **must** be packaged as a fat JAR (Javassist shaded in) with `Premain-Class: profiler.ProfilerAgent` in `MANIFEST.MF`, attachable via `-javaagent:profiler-agent.jar=<args>`.
2. Agent args are comma-separated key=value pairs. Supported keys:
   - `packages` — semicolon-separated class name prefixes. Use `DEFAULT_PKG` as the literal token to match classes in the default (unnamed) package (binary names with no `.`). Example: `packages=ru.ifmo.se.pokemon;DEFAULT_PKG`.
   - `topN` — integer, default **20**, how many methods to display in the report.
   - `sortBy` — `total` (default), `self`, or `avg`.
   - `csv` — file path; if set, write all method data to this CSV file.
3. On attach, the agent **must** print one line to stderr: `[Profiler] Attached. Packages: <value>`.

### Instrumentation
4. The transformer **must** filter classes using the `packages` argument. For each class, derive its canonical name from the binary name. Match against prefixes as follows:
   - If prefix is `DEFAULT_PKG`: match classes whose canonical name contains no `.`.
   - Otherwise: match if canonical name starts with the prefix.
   - If no prefix matches, skip (return `null` from `transform()`).
5. The transformer **must** always skip classes whose canonical name starts with `profiler.` to prevent instrumentation of the profiler itself.
6. The transformer **must** skip: native methods, abstract methods, static initializers (`<clinit>`), and constructors (`<init>`).
7. The transformer **must** inject `profiler.Profiler.enter("<fqn>")` at method entry using `CtMethod.insertBefore()`.
8. The transformer **must** inject `profiler.Profiler.exit("<fqn>")` as a finally-wrapped exit using `CtMethod.insertAfter(code, true)`, ensuring it is called on both normal return and exception.
9. The fully-qualified method name format **must** be `ClassName#methodName` (e.g., `ru.ifmo.se.pokemon.Battle#go`, `Main#main`).
10. The transformer **must** use a new `ClassPool(true)` instance per `transform()` invocation (thread-safe; avoids shared mutable state).
11. The transformer **must** call `ctClass.detach()` after `toBytecode()` to release memory.
12. If any Javassist exception (`NotFoundException`, `CannotCompileException`, `IOException`) occurs during transformation, the transformer **must** log a warning to `System.err` and return `null` to skip that class safely.

### Statistics Collection
13. The profiler **must** track per-method: `calls` (long), `totalInclusiveNs` (long), `totalSelfNs` (long).
14. Self-time **must** be calculated as `inclusiveTime - sum(direct callee inclusive times)` using a per-thread `ThreadLocal<Deque<long[]>>` call stack.
15. If `exit()` is called with an empty stack (e.g., due to a skipped constructor entry), it **must** silently return without throwing.
16. Statistics updates **must** be thread-safe via `ConcurrentHashMap.merge()`.

### Report
17. The report **must** be printed to stdout at JVM shutdown via a registered shutdown hook.
18. The report **must** display columns: `Method | Calls | Total ms | Avg ms | Self ms | Avg Self ms`, sorted descending by the chosen metric.
19. Only the top `topN` methods appear in the stdout report.
20. When a `csv=<path>` argument is provided, the profiler **must** write **all** collected methods (not just top N) to the CSV file with header `method,calls,total_ms,avg_ms,self_ms,avg_self_ms`.

### Build
21. The profiler **must** build with `mvn clean package -pl profiler` producing a shaded fat JAR.
22. `maven-shade-plugin` **must** relocate Javassist to `profiler.shaded.javassist` to avoid classpath conflicts with the target program.
23. The Pokemon test program **must** run successfully with the agent attached (battle completes, report prints, exit code 0).

---

## 5. Non-Goals (Out of Scope)

- No GUI or live monitoring dashboard.
- No heap/memory profiling — CPU time only.
- No instrumentation of JDK bootstrap classes (e.g., `java.lang.*`).
- No distributed tracing or multi-JVM support.
- No class retransformation after initial load.
- No warm-up exclusion or first-N-calls filtering.
- No instrumentation of constructors or static initializers.

---

## 6. Design Considerations

### Technology
- **Instrumentation library:** Javassist ≥ 3.30.2-GA (verify Java 24 class file version 68 compatibility before pinning; compile Pokemon sources with `--release 21` or matching the Pokemon.jar version to stay within verified range).
- **Build tool:** Maven (parent POM + `profiler` child module).
- **Java version:** 24 (JDK).
- **Key Javassist methods:** `CtMethod.insertBefore()`, `CtMethod.insertAfter(code, asFinally=true)`.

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

### Self-Time Algorithm
Each thread maintains a `Deque<long[]>` stack. Each frame is `long[]{ startNanos, childNanos }`.

On `enter`: push `{ System.nanoTime(), 0 }`.

On `exit`:
- Pop frame. `inclusive = now - frame[0]`, `self = inclusive - frame[1]`.
- Add `inclusive` to parent frame's `childNanos` (if stack not empty).
- Merge into global stats atomically.

### Run Command
```bash
# Quote the -javaagent arg — semicolons are shell command separators in bash
java \
  "-javaagent:profiler/target/profiler-agent.jar=packages=ru.ifmo.se.pokemon;DEFAULT_PKG,topN=15,sortBy=total,csv=report.csv" \
  -cp Pokemon/lib/Pokemon.jar:Pokemon/target/classes \
  Main
```

---

## 7. Technical Considerations

- **Fat JAR required:** Use `maven-shade-plugin` to include Javassist classes and set manifest entries (`Premain-Class`, `Can-Redefine-Classes: false`). Relocate Javassist to `profiler.shaded.javassist`.
- **Thread safety in transformer:** Use `new ClassPool(true)` per `transform()` call — never share a `ClassPool` instance across calls.
- **ClassPool memory:** Call `ctClass.detach()` after `toBytecode()`.
- **Java 24 + Javassist:** Javassist 3.30.2-GA supports class file version 65 (Java 21). Java 24 uses version 68. Compile Pokemon with `--release 21` to avoid parse errors. If Javassist is updated, re-verify.
- **Compile command for Pokemon:**
  ```bash
  javac --release 21 -cp Pokemon/lib/Pokemon.jar -d Pokemon/target/classes Pokemon/src/*.java
  ```
- **JFR comparison:** Use Java Flight Recorder (built into the JDK). Run the battle with `-XX:StartFlightRecording=duration=60s,filename=pokemon.jfr`, extract hot methods via `jfr print --events jdk.ExecutionSample`, and compare top-5 between JFR sampling and the custom profiler.

---

## 8. Success Metrics

- `mvn clean package -pl profiler` completes without errors.
- The Pokemon battle runs to completion with the agent attached (exit code 0, report printed).
- The report contains at least 10 rows with non-zero call counts and times.
- Nested calls (`Battle#go` → `Pokemon#attack` → move methods) show correct self-time (self < inclusive for parent callers).
- Top-N and sort key are changeable via agent args and reflected in output.
- CSV file is produced and parseable when `csv=` is set, containing **all** collected methods.
- A written comparison table between the custom profiler and JFR exists in the lab report.

---

## 9. Open Questions

*(All design questions have been resolved. See the Resolved Design Decisions table in the spec.)*

- No open questions remain. The implementation plan may proceed.
