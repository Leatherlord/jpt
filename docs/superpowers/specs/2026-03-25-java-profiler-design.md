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
5. Optionally export all method data to a CSV file.
6. Validate correctness against the Pokemon test program.
7. Compare results with JFR (Java Flight Recorder, CPU sampling mode) and document findings.

---

## Non-Goals

- No GUI or live monitoring — report is produced only at shutdown.
- No heap/memory profiling, only CPU time.
- No instrumentation of JDK bootstrap classes.
- No support for class retransformation after initial load.
- No multi-JVM or distributed tracing.

---

## Module Structure

```
jpt/
├── pom.xml                          # Parent Maven POM
├── profiler/                        # Agent module
│   ├── pom.xml                      # See Build section for required config
│   └── src/
│       └── main/
│           └── java/profiler/
│               ├── ProfilerAgent.java
│               ├── ProfilerTransformer.java
│               ├── Profiler.java
│               ├── MethodStats.java
│               └── ProfilerReport.java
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

`premain(String agentArgs, Instrumentation inst)` parses the agent args string and registers the transformer and shutdown hook.

**Supported args** (key=value pairs, comma-separated):

| Arg | Type | Default | Description |
|-----|------|---------|-------------|
| `packages` | String | `""` | Semicolon-separated class name prefixes to instrument. Use `DEFAULT_PKG` as the literal token to match classes with no package. |
| `topN` | int | `20` | How many methods to show in the report. |
| `sortBy` | String | `total` | Sort key: `total` (inclusive time), `self`, or `avg`. |
| `csv` | String | `""` | If set, path to a CSV file that receives **all** collected method data. |

**Agent args example:**
```
packages=ru.ifmo.se.pokemon;DEFAULT_PKG,topN=15,sortBy=total,csv=report.csv
```

`DEFAULT_PKG` matches classes with no package declaration (binary names containing no `/`, such as `Main`, `Florges`, `Ninjask`).

Registers a JVM shutdown hook: `Runtime.getRuntime().addShutdownHook(new Thread(() -> ProfilerReport.print(...)))`.

---

### `ProfilerTransformer` (Javassist instrumentation)

Implements `ClassFileTransformer`. The `transform()` method:

1. Derive the canonical class name from the binary name (`binaryName.replace('/', '.')`).
2. **Filter by package:** For each configured prefix:
   - If prefix is `DEFAULT_PKG`: match if canonical name contains no `.`
   - Otherwise: match if `canonicalName.startsWith(prefix)`
   - If no prefix matches, return `null` (skip this class).
3. **Always skip:** any class whose canonical name starts with `profiler.` (prevents infinite recursion).
4. **Wrap entire transform in try-catch:** catch `NotFoundException`, `CannotCompileException`, `IOException` — log a warning to `System.err` and return `null` to skip the class safely.
5. Create a new `ClassPool(true)` per invocation (thread-safe; `true` = append system classpath).
6. Call `classPool.makeClass(new ByteArrayInputStream(classfileBuffer))` to load the class.
7. Iterate `ctClass.getDeclaredMethods()`.
8. For each method, skip if:
   - `method.isEmpty()` (abstract or native)
   - `method.getName().equals("<clinit>")` (static initializer — runs once, can cause ClassPool issues)
   - `method.getName().equals("<init>")` (constructor — `insertAfter(asFinally=true)` is unreliable before `super()` completes; skip to avoid `CannotCompileException`)
9. Build the fully-qualified method name:
   ```java
   String fqn = ctClass.getName() + "#" + method.getName();
   ```
10. Inject entry hook:
    ```java
    method.insertBefore("profiler.Profiler.enter(\"" + fqn + "\");");
    ```
11. Inject exit hook (wrapped in finally — called on both normal return and exception):
    ```java
    method.insertAfter("profiler.Profiler.exit(\"" + fqn + "\");", true);
    ```
12. Convert to bytecode:
    ```java
    byte[] result = ctClass.toBytecode();
    ctClass.detach(); // release from ClassPool to prevent memory growth
    return result;
    ```

---

### `Profiler` (statistics registry)

```java
// Per-thread call stack: each frame is long[]{ startNanos, childNanos }
private static final ThreadLocal<Deque<long[]>> STACK =
    ThreadLocal.withInitial(ArrayDeque::new);

// Global stats: long[]{ calls, totalInclusiveNs, totalSelfNs }
private static final ConcurrentHashMap<String, long[]> STATS =
    new ConcurrentHashMap<>();

public static void enter(String name) {
    STACK.get().push(new long[]{ System.nanoTime(), 0L });
}

public static void exit(String name) {
    Deque<long[]> stack = STACK.get();
    if (stack.isEmpty()) return; // guard against unmatched exit
    long[] frame = stack.pop();
    long inclusiveNs = System.nanoTime() - frame[0];
    long selfNs = inclusiveNs - frame[1];

    // Add inclusive time to parent frame's child accumulator
    if (!stack.isEmpty()) {
        stack.peek()[1] += inclusiveNs;
    }

    // Atomically merge into global stats using only captured locals
    long capturedInclusive = inclusiveNs;
    long capturedSelf = selfNs;
    STATS.merge(name, new long[]{ 1L, capturedInclusive, capturedSelf },
        (existing, update) -> new long[]{
            existing[0] + update[0],
            existing[1] + update[1],
            existing[2] + update[2]
        });
}

// Called by ProfilerReport at shutdown (after all app threads terminated — safe to copy then).
public static Map<String, long[]> snapshot() {
    return new HashMap<>(STATS);
}
```

---

### `MethodStats` (data record)

```java
record MethodStats(
    String name,
    long calls,
    long totalInclusiveNs,
    long totalSelfNs
) {
    double totalInclusiveMs() { return totalInclusiveNs / 1_000_000.0; }
    double avgInclusiveMs()   { return calls == 0 ? 0 : totalInclusiveMs() / calls; }
    double totalSelfMs()      { return totalSelfNs / 1_000_000.0; }
    double avgSelfMs()        { return calls == 0 ? 0 : totalSelfMs() / calls; }
}
```

---

### `ProfilerReport` (output)

Reads `Profiler.snapshot()`, converts to `List<MethodStats>`, sorts descending by the configured key, takes top N, prints a formatted table.

**Table format:**
```
=== Profiler Report (top 10, sorted by: total inclusive time) ===
Method                                          | Calls |  Total ms | Avg ms  | Self ms | Avg Self ms
------------------------------------------------+-------+-----------+---------+---------+------------
ru.ifmo.se.pokemon.Battle#go                    |     1 |   452.310 | 452.310 |  12.004 |     12.004
ru.ifmo.se.pokemon.Pokemon#attack               |   124 |   231.440 |   1.866 |   8.234 |      0.066
```

Sort options: `total` → `totalInclusiveMs()`, `self` → `totalSelfMs()`, `avg` → `avgInclusiveMs()`.

**CSV output** (when `csv=<path>` is set): writes **all** collected methods (not just top N) with header:
```
method,calls,total_ms,avg_ms,self_ms,avg_self_ms
```

---

## Threading Model

- Each thread has its own `Deque<long[]>` — no cross-thread contention on the stack.
- Each `transform()` call uses a fresh `new ClassPool(true)` — no shared mutable state in the transformer.
- `ConcurrentHashMap.merge()` provides atomic updates to global stats without explicit locks.
- The shutdown hook runs after all application threads have terminated.

---

## Build Configuration

### `profiler/pom.xml` — key sections

```xml
<build>
  <plugins>
    <!-- Compile the profiler agent itself to Java 21 bytecode so Javassist
         can parse any classes it instruments (Javassist 3.30.2 targets v65/Java 21).
         Upgrade both this target and the Javassist version if Java 24 support is confirmed. -->
    <plugin>
      <groupId>org.apache.maven.plugins</groupId>
      <artifactId>maven-compiler-plugin</artifactId>
      <configuration>
        <release>21</release>
      </configuration>
    </plugin>
  </plugins>
</build>

<dependencies>
  <dependency>
    <groupId>org.javassist</groupId>
    <artifactId>javassist</artifactId>
    <!-- Minimum version confirmed to support Java 21+ class file versions.
         Verify against Java 24 (class file version 68) before pinning. -->
    <version>3.30.2-GA</version>
  </dependency>
</dependencies>

<build>
  <plugins>
    <!-- Fat JAR: shade Javassist into the agent to avoid classpath conflicts -->
    <plugin>
      <groupId>org.apache.maven.plugins</groupId>
      <artifactId>maven-shade-plugin</artifactId>
      <executions>
        <execution>
          <phase>package</phase>
          <goals><goal>shade</goal></goals>
          <configuration>
            <shadedArtifactAttached>false</shadedArtifactAttached>
            <relocations>
              <relocation>
                <pattern>javassist</pattern>
                <shadedPattern>profiler.shaded.javassist</shadedPattern>
              </relocation>
            </relocations>
            <transformers>
              <transformer implementation=
                "org.apache.maven.plugins.shade.resource.ManifestResourceTransformer">
                <manifestEntries>
                  <Premain-Class>profiler.ProfilerAgent</Premain-Class>
                  <Can-Redefine-Classes>false</Can-Redefine-Classes>
                  <Can-Retransform-Classes>false</Can-Retransform-Classes>
                </manifestEntries>
              </transformer>
            </transformers>
          </configuration>
        </execution>
      </executions>
    </plugin>
  </plugins>
</build>
```

> **Java 24 compatibility note:** Javassist 3.30.2-GA targets class file version 65 (Java 21). Java 24 uses class file version 68. Compile the Pokemon classes with `--release 21` (or match the version of `Pokemon.jar`) to stay within the range Javassist can parse. Verify compatibility early and upgrade Javassist if needed.

---

## Build & Run

**Build agent:**
```bash
mvn clean package -pl profiler
```

**Compile Pokemon sources** (using `--release 21` to match `Pokemon.jar`; adjust if needed):
```bash
javac --release 21 \
  -cp Pokemon/lib/Pokemon.jar \
  -d Pokemon/target/classes \
  Pokemon/src/*.java
```

**Run Pokemon with agent** (quote the `-javaagent` arg — semicolons are shell command separators in bash):
```bash
java \
  "-javaagent:profiler/target/profiler-agent.jar=packages=ru.ifmo.se.pokemon;DEFAULT_PKG,topN=15,sortBy=total,csv=report.csv" \
  -cp Pokemon/lib/Pokemon.jar:Pokemon/target/classes \
  Main
```

---

## Comparison with JFR (Java Flight Recorder)

1. Run the Pokemon battle **without** the agent but with JFR enabled:
   ```bash
   java -XX:StartFlightRecording=duration=60s,filename=pokemon.jfr \
        -cp Pokemon/lib/Pokemon.jar:Pokemon/target/classes Main
   ```
2. Extract hot methods from the recording: `jfr print --events jdk.ExecutionSample pokemon.jfr` and aggregate by method name.
3. Run again with the custom agent → note top-5 from the report.
4. Document differences: JFR sampling may miss short-lived methods; instrumentation adds overhead but captures every invocation.

---

## Success Criteria

- `mvn clean package -pl profiler` completes without errors.
- Pokemon battle runs to completion with agent attached (exit code 0, report printed).
- Report shows at least 10 rows with non-zero call counts and times.
- Nested calls show correct self-time (self < inclusive for `Battle#go`).
- Top-N and sort key change output correctly.
- CSV file is produced and parseable when `csv=` is set; it contains **all** methods, not just top N.
- Comparison table with JFR is documented in lab report.

---

## Resolved Design Decisions

| Question | Decision |
|----------|----------|
| Include `<clinit>`? | No — skip static initializers. |
| Include `<init>`? | No — skip constructors to avoid `CannotCompileException` with `insertAfter(asFinally=true)`. |
| `packages` separator | Semicolon. Use `DEFAULT_PKG` token for the default (unnamed) package. |
| CSV scope | All methods (not just top N) — enables full post-processing. |
| Startup banner | Print one line to stderr: `[Profiler] Attached. Packages: <...>` |
