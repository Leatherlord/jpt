# PRD: Arthas Instrumentation Comparison

---

## 1. Introduction / Overview

This document describes a correctness-validation exercise that compares the custom Javassist-based profiler against **Arthas** — Alibaba's open-source Java diagnostic tool. Arthas's `monitor` command instruments target methods at runtime using Byte Buddy + ASM, the same general mechanism as our profiler, making it an ideal peer for a like-for-like comparison.

**Problem it solves:** The existing comparison (JFR sampling) demonstrated the difference between sampling and instrumentation. This feature validates whether the *numbers* our profiler produces are correct by cross-referencing them against a well-known instrumentation tool on the same workload.

**Goal:** Automate attaching Arthas to a live Pokemon battle, collect `monitor` data for the top-5 computational methods, and extend the profiler comparison document with a new section and analysis.

---

## 2. Goals

1. Download Arthas's single boot JAR on demand (no install step) and pre-warm its distribution cache before the battle starts.
2. Automate: pre-download → start battle → attach Arthas (via `-f` flag) → run concurrent `monitor` commands → capture output — via a single shell script.
3. Collect Arthas `monitor` data for 5 specific methods during an 8-second window of the battle.
4. Extend `tasks/profiler-comparison.md` with a side-by-side table (our profiler vs. Arthas) and an analysis paragraph.
5. Add `arthas-boot.jar`, `arthas-output.txt`, and `arthas-logs/` to `.gitignore`.

---

## 3. User Stories

- **As a student**, I want to run one shell script that handles the full Arthas comparison so I don't need to manually time attaching a diagnostic tool to a short-lived JVM process.
- **As a student**, I want a side-by-side table of call counts and avg times from both tools so I can verify our profiler's correctness at a glance.
- **As a student**, I want a written analysis paragraph explaining how Arthas's instrumentation mechanism differs from ours so I can include it in my lab report.

---

## 4. Functional Requirements

### Script (`compare-arthas.sh`)
1. The script **must** be executable and located at the repo root.
2. If `arthas-boot.jar` is not present, the script **must** download it:
   `curl -fsSL -o arthas-boot.jar https://arthas.aliyun.com/arthas-boot.jar`
3. The script **must** pre-warm the Arthas distribution cache **before** starting the battle so the ~15–20 MB first-run download does not consume the battle time window. Check for the cache at `~/.arthas/lib/`; if absent, trigger the download:
   ```bash
   if [ ! -d "$HOME/.arthas/lib" ]; then
     echo "[compare-arthas] Pre-downloading Arthas distribution..."
     java -jar arthas-boot.jar --help > /dev/null 2>&1 || true
   fi
   ```
   If `--help` does not trigger the download on the installed Arthas version, the user **must** run `java -jar arthas-boot.jar --help` once manually before executing the script.
4. If `Pokemon/target/classes/Main.class` does not exist, the script **must** create the output directory and compile Pokemon sources:
   ```bash
   mkdir -p Pokemon/target/classes
   javac --release 21 -cp Pokemon/lib/Pokemon.jar -d Pokemon/target/classes Pokemon/src/*.java
   ```
5. The script **must** start the Pokemon battle **without** the custom agent in the background and capture its PID: `java -cp ... Main & BATTLE_PID=$!`
6. The script **must** sleep 2 seconds after starting the battle to allow JVM warm-up and class loading.
7. The script **must** check that the battle is still running before attaching: `kill -0 $BATTLE_PID 2>/dev/null || { echo "[compare-arthas] ERROR: battle ended before attach"; exit 1; }`
8. The script **must** attach Arthas using the `-f` flag (official batch mode), redirecting output to `arthas-output.txt`:
   `java -jar arthas-boot.jar $BATTLE_PID -f arthas-commands.txt > arthas-output.txt 2>&1`
9. The script **must** wait for the battle process to finish: `wait $BATTLE_PID`
10. The script **must** print `[compare-arthas] Done. Results in arthas-output.txt` on completion.

### Arthas Command File (`arthas-commands.txt`)
11. All five `monitor` commands **must** use `-c 8 -n 1` flags: `-c 8` sets the 8-second statistics cycle interval; `-n 1` limits output to exactly one cycle and returns, preventing the command from blocking indefinitely.
12. All five `monitor` commands **must** be started as concurrent background tasks using Arthas's `> &` async syntax so they all observe the same battle window simultaneously.
13. The file **must** contain a `sleep 9` line after the monitors to hold the session open until all 8-second cycles complete.
14. The file **must** end with `stop` to gracefully detach Arthas.
15. The complete file **must** be:
    ```
    monitor -c 8 -n 1 ru.ifmo.se.pokemon.DamageMove attack > &
    monitor -c 8 -n 1 ru.ifmo.se.pokemon.Pokemon setMod > &
    monitor -c 8 -n 1 ru.ifmo.se.pokemon.StatusMove attack > &
    monitor -c 8 -n 1 ru.ifmo.se.pokemon.Pokemon getStat > &
    monitor -c 8 -n 1 ru.ifmo.se.pokemon.DamageMove applyOppDamage > &
    sleep 9
    stop
    ```

### Documentation (`tasks/profiler-comparison.md`)
16. A new section **must** be appended titled `## Comparison 2: Custom Instrumentation vs. Arthas monitor`.
17. The section **must** contain a table with columns: `Method | Our Profiler (calls / avg ms) | Arthas monitor (calls / avg ms)`. Pre-fill the "Our Profiler" column from `report.csv`. Fill the Arthas column from `arthas-output.txt` and `arthas-logs/` after running the script.
18. The section **must** contain a 3–5 sentence analysis paragraph covering:
    - Why call counts should match exactly (same enter/exit bytecode instrumentation mechanism)
    - Why avg times may differ slightly (Arthas overhead, 8-second cycle vs. full-battle window)
    - Javassist vs. Byte Buddy/ASM: API simplicity vs. robustness trade-offs
    - Developer ergonomics: zero-setup agent flag vs. scripted-attach approach

### `.gitignore`
19. `arthas-boot.jar`, `arthas-output.txt`, and `arthas-logs/` **must** be added to `.gitignore`.

---

## 5. Non-Goals

- No changes to any existing profiler Java source files.
- No changes to Pokemon source code.
- No use of Arthas `trace`, `watch`, `profiler`, or any command other than `monitor`, `sleep`, and `stop`.
- No automated parsing of Arthas output — the developer reads `arthas-output.txt` and `arthas-logs/` and fills the table manually.
- No persistent Arthas installation or PATH changes.

---

## 6. Design Considerations

### Timing Constraint
The Pokemon battle runs for approximately 12 seconds. The script must:
1. Pre-warm the Arthas cache (before battle, no time pressure).
2. Attach within the first ~4 seconds of the battle (2-second sleep leaves ~10s for attachment + monitoring).
3. Run all 5 monitors concurrently (each 8-second cycle fits within the remaining window).

### Why `-n 1` is Required
`monitor -c 8` without `-n` loops indefinitely, printing a new row every 8 seconds. A script feeding multiple such commands would never advance past the first. `-n 1` limits each monitor to exactly one cycle (8 seconds) and then returns.

### Why `> &` is Required
Without Arthas's background task syntax, `monitor` commands are sequential and blocking. Five × 8 seconds = 40 seconds minimum — far exceeding the 12-second battle. The `> &` syntax starts each monitor as a background job within the Arthas session, so all five observe the same time window concurrently. Results go to `arthas-logs/` rather than stdout.

### Arthas Attachment Mechanism
Arthas uses the JVM Attach API to inject itself into a running JVM post-startup. `arthas-boot.jar` handles discovery when given a PID via CLI argument. The `-f` flag is the official documented batch mode.

### Output Format of `arthas monitor`
Arthas prints one table row per `-c` interval:
```
 timestamp            class        method   total  success  fail  avg-rt(ms)  fail-rate
 2026-03-25 ...  DamageMove  attack    9        9       0     2.65       0.00%
```
The `total` column = call count; `avg-rt(ms)` = average response time.

---

## 7. Technical Considerations

- **Java requirement:** `java` on PATH, supporting the Attach API (OpenJDK 11+).
- **curl requirement:** Must be available for the download step.
- **Network access:** Required once to download `arthas-boot.jar` (~100 KB) and the arthas distribution (~15–20 MB on first run). The pre-warm step (FR #3) ensures this happens before the battle window.
- **Arthas version:** Downloads the latest stable automatically. No pinning needed for a lab exercise.
- **Script portability:** Bash (Linux/macOS). Uses `$!`, `kill -0`, and `wait`.

---

## 8. Success Metrics

- `compare-arthas.sh` runs without errors and completes in under 30 seconds after the battle finishes.
- `arthas-output.txt` is created; `arthas-logs/` contains output for all 5 monitored methods.
- Call counts in Arthas output match our profiler's `report.csv` exactly (or a documented discrepancy explains the difference).
- Avg times in Arthas output are within 2× of our profiler's values.
- `tasks/profiler-comparison.md` contains the filled comparison table and analysis paragraph.

---

## 9. Open Questions

*(None — all design decisions resolved. See spec.)*
