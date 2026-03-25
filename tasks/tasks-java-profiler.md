## Relevant Files

- `pom.xml` - Parent Maven POM declaring the `profiler` child module.
- `profiler/pom.xml` - Profiler module POM: Javassist dependency, `maven-shade-plugin` fat JAR config, `maven-compiler-plugin` set to release 21.
- `profiler/src/main/java/profiler/ProfilerAgent.java` - `premain` entry point; parses agent args, registers transformer and shutdown hook.
- `profiler/src/main/java/profiler/ProfilerTransformer.java` - `ClassFileTransformer` implementation using Javassist; instruments all matching non-constructor non-init methods.
- `profiler/src/main/java/profiler/Profiler.java` - Thread-safe statistics registry; `enter`/`exit` API; `ThreadLocal` call stack for self-time tracking.
- `profiler/src/main/java/profiler/MethodStats.java` - Immutable record: name, calls, totalInclusiveNs, totalSelfNs; computed `ms` helpers.
- `profiler/src/main/java/profiler/ProfilerReport.java` - Formats and prints the top-N table to stdout; optionally writes all methods to a CSV file.
- `Pokemon/target/classes/` - Compiled Pokemon class files (output of `javac`; directory created during task 6).
- `report.csv` - Example CSV output file produced by the agent (generated during task 6, not committed).

### Notes

- Build the agent JAR: `mvn clean package -pl profiler`
- Compile Pokemon sources: `javac --release 21 -cp Pokemon/lib/Pokemon.jar -d Pokemon/target/classes Pokemon/src/*.java`
- Run with agent (quote the `-javaagent` arg — `;` is a bash command separator):
  ```bash
  java "-javaagent:profiler/target/profiler-agent.jar=packages=ru.ifmo.se.pokemon;DEFAULT_PKG,topN=15,sortBy=total,csv=report.csv" \
       -cp Pokemon/lib/Pokemon.jar:Pokemon/target/classes Main
  ```
- Check off each sub-task as you complete it by changing `- [ ]` to `- [x]`.
- Update the file after completing each sub-task, not just after completing an entire parent task.

## Instructions for Completing Tasks

**IMPORTANT:** As you complete each task, you must check it off in this markdown file by changing `- [ ]` to `- [x]`. This helps track progress and ensures you don't skip any steps.

## Tasks

- [ ] 1.0 Set up Maven project structure
  - [ ] 1.1 Create `pom.xml` at the repo root as a parent POM with `<packaging>pom</packaging>` and a single `<module>profiler</module>` entry.
  - [ ] 1.2 Create `profiler/` directory and `profiler/pom.xml` with:
    - `<parent>` pointing to the root POM
    - Javassist dependency `org.javassist:javassist:3.30.2-GA`
    - `maven-compiler-plugin` with `<release>21</release>`
    - `maven-shade-plugin` configured to: produce a fat JAR, relocate `javassist` → `profiler.shaded.javassist`, and set manifest entries `Premain-Class: profiler.ProfilerAgent`, `Can-Redefine-Classes: false`, `Can-Retransform-Classes: false`
  - [ ] 1.3 Create the source directory `profiler/src/main/java/profiler/`.
  - [ ] 1.4 Run `mvn validate -pl profiler` and confirm it succeeds (no POM errors).

- [ ] 2.0 Implement `ProfilerAgent`
  - [ ] 2.1 Create `profiler/src/main/java/profiler/ProfilerAgent.java`.
  - [ ] 2.2 Implement `premain(String agentArgs, Instrumentation inst)`:
    - Parse the comma-separated `agentArgs` string into a `Map<String, String>` (split on `,`, then on `=`).
    - Extract: `packages` (default `""`), `topN` (default `20`), `sortBy` (default `"total"`), `csv` (default `""`).
    - Parse `packages` by splitting on `;` into a `List<String>`.
    - Print to stderr: `[Profiler] Attached. Packages: <packages value>`.
  - [ ] 2.3 Instantiate `ProfilerTransformer(packagePrefixes)` and register it with `inst.addTransformer(transformer)`.
  - [ ] 2.4 Register a JVM shutdown hook: `Runtime.getRuntime().addShutdownHook(new Thread(() -> ProfilerReport.print(topN, sortBy, csv)))`.

- [ ] 3.0 Implement `ProfilerTransformer`
  - [ ] 3.1 Create `profiler/src/main/java/profiler/ProfilerTransformer.java` implementing `ClassFileTransformer`.
  - [ ] 3.2 Store the `List<String>` of package prefixes as a constructor parameter.
  - [ ] 3.3 Implement the package filter in `transform()`:
    - Derive canonical name: `binaryName.replace('/', '.')`.
    - If canonical name starts with `profiler.` → return `null`.
    - For each prefix: if prefix equals `DEFAULT_PKG` match when canonical name contains no `.`; otherwise match with `canonicalName.startsWith(prefix)`.
    - If no prefix matches → return `null`.
  - [ ] 3.4 Wrap the entire transformation body in a `try-catch (Exception e)` block that logs `[Profiler] Skipping <name>: <message>` to `System.err` and returns `null` on any error.
  - [ ] 3.5 Inside the try block, create `new ClassPool(true)` and call `classPool.makeClass(new ByteArrayInputStream(classfileBuffer))`.
  - [ ] 3.6 Iterate `ctClass.getDeclaredMethods()`. For each method, skip if: `method.isEmpty()` (abstract/native) OR name is `<clinit>` OR name is `<init>`.
  - [ ] 3.7 Build the FQN string: `ctClass.getName() + "#" + method.getName()`.
  - [ ] 3.8 Inject entry hook: `method.insertBefore("profiler.Profiler.enter(\"" + fqn + "\");");`
  - [ ] 3.9 Inject exit hook: `method.insertAfter("profiler.Profiler.exit(\"" + fqn + "\");", true);`
  - [ ] 3.10 Return `ctClass.toBytecode()`, then call `ctClass.detach()`.

- [ ] 4.0 Implement `Profiler`
  - [ ] 4.1 Create `profiler/src/main/java/profiler/Profiler.java`.
  - [ ] 4.2 Declare a `ThreadLocal<Deque<long[]>> STACK` initialized to `ArrayDeque::new`. Each frame is `long[]{ startNanos, childNanos }`.
  - [ ] 4.3 Declare a `ConcurrentHashMap<String, long[]> STATS`. Each value is `long[]{ calls, totalInclusiveNs, totalSelfNs }`.
  - [ ] 4.4 Implement `public static void enter(String name)`: push `new long[]{ System.nanoTime(), 0L }` onto `STACK.get()`.
  - [ ] 4.5 Implement `public static void exit(String name)`:
    - If `STACK.get().isEmpty()`, return immediately (guard against unmatched exit).
    - Pop the frame. Compute `inclusiveNs = System.nanoTime() - frame[0]` and `selfNs = inclusiveNs - frame[1]`.
    - If the stack is not empty after popping, add `inclusiveNs` to `STACK.get().peek()[1]`.
    - Merge into `STATS` using `ConcurrentHashMap.merge` with lambda `(e, u) -> new long[]{ e[0]+u[0], e[1]+u[1], e[2]+u[2] }`.
  - [ ] 4.6 Implement `public static Map<String, long[]> snapshot()`: return `new HashMap<>(STATS)` (defensive copy, safe to call at shutdown).

- [ ] 5.0 Implement `MethodStats` and `ProfilerReport`
  - [ ] 5.1 Create `profiler/src/main/java/profiler/MethodStats.java` as a `record` with fields: `String name`, `long calls`, `long totalInclusiveNs`, `long totalSelfNs`. Add helper methods: `totalInclusiveMs()`, `avgInclusiveMs()`, `totalSelfMs()`, `avgSelfMs()` (guard against `calls == 0`).
  - [ ] 5.2 Create `profiler/src/main/java/profiler/ProfilerReport.java`.
  - [ ] 5.3 Implement `public static void print(int topN, String sortBy, String csvPath)`:
    - Call `Profiler.snapshot()` and convert each entry to a `MethodStats`.
    - Choose comparator based on `sortBy`: `"self"` → `totalSelfMs()`, `"avg"` → `avgInclusiveMs()`, default `"total"` → `totalInclusiveMs()`. Sort descending.
    - Print the header line: `=== Profiler Report (top N, sorted by: <label>) ===`
    - Print the column header: `Method | Calls | Total ms | Avg ms | Self ms | Avg Self ms`
    - Print a separator line of `-` and `+` characters aligned to the column widths.
    - Print each row for the top `topN` entries, right-aligned numbers, two decimal places for ms values.
  - [ ] 5.4 If `csvPath` is non-empty, write **all** collected `MethodStats` (not just top N) to that path with header `method,calls,total_ms,avg_ms,self_ms,avg_self_ms` using a `PrintWriter`.

- [ ] 6.0 Build fat JAR and validate against the Pokemon test program
  - [ ] 6.1 Run `mvn clean package -pl profiler` and confirm it produces `profiler/target/profiler-agent.jar` with no errors.
  - [ ] 6.2 Create `Pokemon/target/classes/` if it doesn't exist and compile Pokemon sources:
    ```bash
    javac --release 21 -cp Pokemon/lib/Pokemon.jar -d Pokemon/target/classes Pokemon/src/*.java
    ```
  - [ ] 6.3 Run the Pokemon battle with the agent attached and confirm the battle completes and the profiler report is printed:
    ```bash
    java "-javaagent:profiler/target/profiler-agent.jar=packages=ru.ifmo.se.pokemon;DEFAULT_PKG,topN=15,sortBy=total,csv=report.csv" \
         -cp Pokemon/lib/Pokemon.jar:Pokemon/target/classes Main
    ```
  - [ ] 6.4 Verify the report contains at least 10 rows with non-zero calls and times.
  - [ ] 6.5 Verify `report.csv` was created and contains all collected methods (more rows than the top-15 table).
  - [ ] 6.6 Re-run with `sortBy=self` and `sortBy=avg` and confirm the ordering changes correctly.
  - [ ] 6.7 Confirm that a parent method (e.g., `Battle#go`) shows a self time strictly less than its inclusive time, demonstrating correct nested call tracking.

- [ ] 7.0 Compare with VisualVM and document findings
  - [ ] 7.1 Ensure `jvisualvm` is available: run `$JAVA_HOME/bin/jvisualvm --version` or find it in the JDK bin directory.
  - [ ] 7.2 Launch VisualVM. Run the Pokemon battle **without** the agent. Attach VisualVM → Profiler tab → CPU → Start profiling → wait for battle to finish → Stop.
  - [ ] 7.3 Note the top-5 hotspot methods from VisualVM's CPU profiling output (method name and % or ms).
  - [ ] 7.4 Run the Pokemon battle **with** the agent (`sortBy=total`). Note the top-5 methods from the custom profiler's report.
  - [ ] 7.5 Create `tasks/profiler-comparison.md` with a side-by-side comparison table:
    ```
    | Rank | Custom Profiler (method, total ms) | VisualVM (method, time %) |
    |------|-------------------------------------|---------------------------|
    | 1    | ...                                 | ...                       |
    ```
  - [ ] 7.6 Add a short paragraph (3–5 sentences) explaining differences: sampling vs. instrumentation bias, overhead, methods missed by sampling, etc.
