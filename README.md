# JPT — Java Profiler TuneIT

A custom Java profiler built with Javassist bytecode instrumentation as a project for Software Testing and Vibe-Coding university courses. JPT attaches as a `-javaagent`, intercepts every method entry and exit at class-load time, and produces a detailed CSV report with call counts, total time, average time, and self-time for every instrumented method.

The profiler was validated against two established tools — JFR (sampling) and Arthas (instrumentation) — on a Pokemon battle simulation.

## Project Structure

```
jpt/
├── profiler/                  # Profiler agent (Maven module)
│   └── src/main/java/profiler/
│       ├── ProfilerAgent.java        # -javaagent entry point (premain)
│       ├── ProfilerTransformer.java  # Javassist class transformer
│       ├── Profiler.java             # Runtime call tracking (enter/exit)
│       ├── MethodStats.java          # Per-method statistics accumulator
│       └── ProfilerReport.java       # Shutdown-hook report printer
├── Pokemon/                   # Test workload (6v6 battle simulation)
│   ├── lib/Pokemon.jar
│   └── src/*.java
├── compare-arthas.sh          # Arthas comparison automation script
├── report.csv                 # Sample profiler output
└── tasks/
    └── profiler-comparison.md # Side-by-side results and analysis
```

## Prerequisites

- Java 21+ (OpenJDK)
- Maven 3.9+
- `curl` (for Arthas download, optional)

## Build

```bash
mvn clean package -pl profiler
```

This produces `profiler/target/profiler-agent.jar` — a fat JAR with Javassist shaded in.

## Usage

### Run with the profiler

```bash
# Compile the test workload
mkdir -p Pokemon/target/classes
javac --release 21 -cp Pokemon/lib/Pokemon.jar -d Pokemon/target/classes Pokemon/src/*.java

# Run with the profiler agent attached
java -javaagent:profiler/target/profiler-agent.jar=packages=ru.ifmo.se.pokemon,topN=20,sortBy=total,csv=report.csv \
  -cp Pokemon/lib/Pokemon.jar:Pokemon/target/classes Main
```

### Agent parameters

| Parameter  | Description                                      | Default  |
|------------|--------------------------------------------------|----------|
| `packages` | Semicolon-separated package prefixes to instrument | *(all)*  |
| `topN`     | Number of methods in the console report          | `20`     |
| `sortBy`   | Sort column: `total` or `avg`                    | `total`  |
| `csv`      | Path to write a full CSV report                  | *(none)* |

### Run the Arthas comparison

```bash
./compare-arthas.sh
```

Downloads Arthas on first run, starts a battle, attaches Arthas mid-flight, and writes monitor results to `arthas-output.txt`.

## Main Results

### Profiler output (top-5 by total time, excluding `Thread.sleep`)

| Method                         | Calls | Total ms | Avg ms |
|--------------------------------|------:|---------:|-------:|
| `DamageMove#attack`            |     9 |    24.43 |   2.71 |
| `Pokemon#setMod`               |   324 |    11.36 |   0.04 |
| `StatusMove#attack`            |     3 |     8.43 |   2.81 |
| `DamageMove#applyOppDamage`    |   188 |     6.41 |   0.03 |
| `Pokemon#getStat`              |   984 |     4.23 |   0.00 |

56 methods captured in total across a single battle run.

### Comparison: JPT vs. JFR vs. Arthas

| Aspect              | JPT (this project)             | JFR (sampling)                 | Arthas (instrumentation)        |
|---------------------|--------------------------------|--------------------------------|---------------------------------|
| Mechanism           | Javassist bytecode injection   | Periodic stack sampling        | Byte Buddy + ASM retransform    |
| Attachment          | `-javaagent` at startup        | `-XX:StartFlightRecording`     | Runtime attach via JVM Attach API |
| Methods captured    | 56 (all instrumented)          | 0 `ExecutionSample` events     | 7 (regex-matched subset)        |
| Overhead model      | Per-call `nanoTime()` deltas   | Near-zero (periodic sampling)  | Per-call bookkeeping            |
| Best for            | Full-coverage profiling        | CPU-bound production workloads | Live diagnosis without restart  |

JFR captured zero `ExecutionSample` events because the battle is dominated by `Thread.sleep` (`TIMED_WAITING` state). Both JPT and Arthas — being instrumentation-based — captured exact call counts and timing regardless of thread state. Average times between JPT and Arthas are consistent (e.g. `setMod`: 0.04 ms vs. 0.05 ms), confirming correctness.

Full analysis: [`tasks/profiler-comparison.md`](tasks/profiler-comparison.md)
