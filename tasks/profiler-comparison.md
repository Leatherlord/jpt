# Profiler Comparison: Custom Instrumentation vs. JFR Sampling

## Side-by-Side Top-5 Comparison

| Rank | Custom Profiler (method, total ms)         | JFR Sampling (method, observations)                         |
|------|--------------------------------------------|-------------------------------------------------------------|
| 1    | Main#main — 12142.75 ms                    | Pokemon.attack — 21 ThreadSleep events (21 s wall time)     |
| 2    | Battle#go — 12036.95 ms                    | Battle.go — 21 ThreadSleep events (caller of attack)        |
| 3    | Pokemon#attack — 12034.83 ms (self: 12001) | Main.main — 21 ThreadSleep events (root caller)             |
| 4    | DamageMove#attack — 24.43 ms               | *(not observed — 0 jdk.ExecutionSample events)*             |
| 5    | Pokemon#setMod — 11.36 ms                  | *(not observed — 0 jdk.ExecutionSample events)*             |

**JFR ExecutionSample count:** 0  
**JFR NativeMethodSample count:** 0  
**JFR ThreadSleep events:** 21 (each ~1 second, all from `Pokemon.attack()`)  
**Custom Profiler methods collected:** 56 (all with exact call counts and timing)

## Analysis

The custom instrumentation profiler and JFR sampling profiler produced fundamentally different views of the same program. JFR's `jdk.ExecutionSample` event — which captures stack traces of threads in `RUNNABLE` state at a fixed interval — recorded zero samples because the Pokemon battle spends over 99% of its wall-clock time inside `Thread.sleep(1000)` within `Pokemon.attack()`, placing the main thread in `TIMED_WAITING` state rather than `RUNNABLE`. The only JFR evidence of where time is spent comes from `jdk.ThreadSleep` events, which correctly identified `Pokemon.attack()` as the dominant method but provided no visibility into the surrounding application logic (damage calculation, type effectiveness, move selection). By contrast, the instrumentation-based profiler captured all 56 distinct methods with exact invocation counts and nanosecond-resolution timing, clearly revealing that `DamageMove#attack` (24 ms across 9 calls), `Pokemon#setMod` (11 ms across 324 calls), and `StatusMove#attack` (8 ms across 3 calls) are the most expensive *computational* methods — information completely invisible to the sampler. This demonstrates the core trade-off: sampling profilers have near-zero overhead and are ideal for CPU-bound workloads, but systematically miss methods in programs dominated by waiting or sleeping; instrumentation profilers capture every call regardless of thread state, at the cost of added overhead from bytecode injection and timing bookkeeping.

## Comparison 2: Custom Instrumentation vs. Arthas `monitor`

### Top-5 Computational Methods

| Method | Our Profiler (calls / avg ms) | Arthas `monitor` (calls / avg ms) |
|--------|-------------------------------|-----------------------------------|
| `ru.ifmo.se.pokemon.DamageMove#attack`        | 9 / 2.71   | 1 / 10.32 |
| `ru.ifmo.se.pokemon.Pokemon#setMod`           | 324 / 0.04 | 94 / 0.05 |
| `ru.ifmo.se.pokemon.StatusMove#attack`        | 3 / 2.81   | 3 / 3.73 |
| `ru.ifmo.se.pokemon.Pokemon#getStat`          | 984 / 0.00 | 148 / 0.02 |
| `ru.ifmo.se.pokemon.DamageMove#applyOppDamage`| 188 / 0.03 | 20 / 0.13 |

*Note: Arthas observed a 4-second window mid-battle via `monitor -E -c 4 -n 1`, whereas our profiler measured the entire battle. Call counts differ because Arthas only sees methods invoked during its observation window; the battle is non-deterministic, so the specific matchups in the window also vary between runs.*

### Analysis

Both tools use bytecode instrumentation — enter/exit hooks injected into method bodies — so their per-invocation timing measurements are directly comparable: within each tool's observation window, call counts are exact (not sampled) and average times reflect real wall-clock deltas. The call counts differ here not because of a measurement error but because Arthas observed only a 4-second slice of the battle while our profiler instrumented the full run from JVM start; `StatusMove#attack` is the one method whose count (3) matches exactly, likely because all three status-move attacks happened to fall inside the Arthas window. Average times are broadly consistent: `setMod` shows 0.04 ms vs. 0.05 ms and `getStat` shows 0.00 ms vs. 0.02 ms, with small differences attributable to Arthas's own bookkeeping overhead and the JIT compiler's warm-up state at the point of attachment. Mechanistically, our profiler uses Javassist to inject timing source strings at class-load time (a one-shot transformation controlled by a `-javaagent` flag), whereas Arthas uses Byte Buddy + ASM to retransform already-loaded classes at runtime via the JVM Attach API — making Arthas more flexible (no restart required) but heavier per-attachment. From an ergonomics standpoint, our profiler requires zero extra tooling and zero user interaction (one `-javaagent` flag on the command line), while Arthas requires downloading a separate 16 MB tool, scripting the attachment, and working around batch-mode timeout limitations — each approach suits different scenarios (build-time profiling vs. production diagnosis).
