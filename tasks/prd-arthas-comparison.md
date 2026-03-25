# PRD: Arthas Instrumentation Comparison

---

## 1. Introduction / Overview

This document describes a correctness-validation exercise that compares the custom Javassist-based profiler against **Arthas** — Alibaba's open-source Java diagnostic tool. Arthas's `monitor` command instruments target methods at runtime using Byte Buddy + ASM, the same general mechanism as our profiler, making it an ideal peer for a like-for-like comparison.

**Problem it solves:** The existing comparison (JFR sampling) demonstrated the difference between sampling and instrumentation. This feature validates whether the *numbers* our profiler produces are correct by cross-referencing them against a well-known instrumentation tool on the same workload.

**Goal:** Automate attaching Arthas to a live Pokemon battle, collect `monitor` data for the top-5 computational methods, and extend the profiler comparison document with a new section and analysis.

---

## 2. Goals

1. Download Arthas's single boot JAR on demand (no install step).
2. Automate: start battle → attach Arthas → run `monitor` commands → capture output — via a single shell script.
3. Collect Arthas `monitor` data for 5 specific methods during an 8-second window of the battle.
4. Extend `tasks/profiler-comparison.md` with a side-by-side table (our profiler vs. Arthas) and an analysis paragraph.
5. Add `arthas-boot.jar` and `arthas-output.txt` to `.gitignore`.

---

## 3. User Stories

- **As a student**, I want to run one shell script that handles the full Arthas comparison so I don't need to manually time attaching a diagnostic tool to a short-lived JVM process.
- **As a student**, I want a side-by-side table of call counts and avg times from both tools so I can verify our profiler's correctness at a glance.
- **As a student**, I want a written analysis paragraph explaining how Arthas's instrumentation mechanism differs from ours so I can include it in my lab report.

---

## 4. Functional Requirements

### Script (`compare-arthas.sh`)
1. The script **must** be executable (`chmod +x`) and located at the repo root.
2. If `arthas-boot.jar` is not present in the working directory, the script **must** download it with:
   `curl -fsSL -o arthas-boot.jar https://arthas.aliyun.com/arthas-boot.jar`
3. The script **must** compile the Pokemon sources if `Pokemon/target/classes/Main.class` does not exist:
   `javac --release 21 -cp Pokemon/lib/Pokemon.jar -d Pokemon/target/classes Pokemon/src/*.java`
4. The script **must** start the Pokemon battle **without** the custom agent in the background and capture its PID.
5. The script **must** sleep 2 seconds after starting the battle to allow JVM and class loading to complete.
6. The script **must** attach Arthas to the battle PID and feed `arthas-commands.txt` via stdin, redirecting all output to `arthas-output.txt`:
   `java -jar arthas-boot.jar <PID> < arthas-commands.txt > arthas-output.txt 2>&1`
7. The script **must** wait for the battle process to finish before exiting.
8. The script **must** print `[compare-arthas] Done. Results in arthas-output.txt` on completion.
9. The script **must** print an error and exit with code 1 if the battle PID is not found (battle already finished before attachment).

### Arthas Command File (`arthas-commands.txt`)
10. The file **must** contain `monitor -c 8` commands for exactly these 5 methods (class name then method name, space-separated):
    - `ru.ifmo.se.pokemon.DamageMove attack`
    - `ru.ifmo.se.pokemon.Pokemon setMod`
    - `ru.ifmo.se.pokemon.StatusMove attack`
    - `ru.ifmo.se.pokemon.Pokemon getStat`
    - `ru.ifmo.se.pokemon.DamageMove applyOppDamage`
11. The file **must** end with a `stop` command to gracefully detach Arthas.

### Documentation (`tasks/profiler-comparison.md`)
12. A new section **must** be appended titled `## Comparison 2: Custom Instrumentation vs. Arthas monitor`.
13. The section **must** contain a table with columns: `Method | Our Profiler (calls / avg ms) | Arthas monitor (calls / avg ms)`. Pre-fill the "Our Profiler" column from `report.csv`. Fill the Arthas column from `arthas-output.txt` after running the script.
14. The section **must** contain a 3–5 sentence analysis paragraph covering:
    - Why call counts should match exactly (same enter/exit mechanism)
    - Why avg times may differ slightly (overhead from Arthas's own bookkeeping, 8s vs. full-battle window)
    - Javassist vs. Byte Buddy/ASM: trade-offs (API simplicity vs. robustness)
    - Developer ergonomics: zero-setup agent flag vs. interactive/scripted attach

### `.gitignore`
15. `arthas-boot.jar`, `arthas-output.txt`, and `arthas-logs/` **must** be added to `.gitignore`.

---

## 5. Non-Goals

- No changes to any existing profiler Java source files.
- No changes to Pokemon source code.
- No use of Arthas `trace`, `watch`, `profiler`, or any command other than `monitor` and `stop`.
- No automated parsing of Arthas output — the developer reads `arthas-output.txt` and fills the table manually.
- No persistent Arthas installation or PATH changes.

---

## 6. Design Considerations

### Timing Constraint
The Pokemon battle runs for approximately 12 seconds (21 `Thread.sleep(~0.5s)` calls in `Pokemon#attack`). The script must attach Arthas within the first ~4 seconds to get a full 8-second `monitor` window. A 2-second post-start sleep provides this margin.

### Arthas Attachment Mechanism
Arthas uses the JVM Attach API (`com.sun.tools.attach`) to inject itself into a running JVM — the same mechanism as `-javaagent` but done post-startup. The `arthas-boot.jar` handles discovery and attachment automatically when given a PID.

### Method Name Format
Arthas `monitor` takes `<fully-qualified-class-name> <method-name>` as two separate arguments, not the `ClassName#method` format our profiler uses. The command file uses the Arthas format.

### Output Format of `arthas monitor`
Arthas prints a table every `-c` seconds:
```
 timestamp            class                method  total  success  fail  avg-rt(ms)  fail-rate
 2026-03-25 ...  DamageMove  attack         9        9       0     2.65       0.00%
```
The relevant columns are `total` (= calls) and `avg-rt(ms)`.

---

## 7. Technical Considerations

- **Java requirement:** `java` must be on PATH and support the Attach API (standard in OpenJDK 11+).
- **curl requirement:** Must be available on the system for the download step.
- **Network access:** Required once to download `arthas-boot.jar` (~10 MB).
- **Arthas version:** Downloads the latest stable from `https://arthas.aliyun.com/arthas-boot.jar`. No version pinning needed for a lab exercise.
- **Script portability:** Written for bash (Linux/macOS). Uses `$!` for background PID capture, `kill -0` to check if PID is still alive.

---

## 8. Success Metrics

- `compare-arthas.sh` runs without errors on a machine with Java and curl.
- `arthas-output.txt` is created and contains `monitor` output rows for all 5 methods.
- Call counts in Arthas output match our profiler's `report.csv` exactly (or a documented discrepancy explains the difference).
- Avg times in Arthas output are within 2× of our profiler's values (accounting for instrumentation overhead differences).
- `tasks/profiler-comparison.md` contains the filled comparison table and analysis paragraph.

---

## 9. Open Questions

*(None — all design decisions resolved. See spec.)*
