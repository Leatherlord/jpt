# Arthas Instrumentation Comparison — Design Specification

**Date:** 2026-03-25
**Status:** Approved
**Author:** AI + User collaboration

---

## Overview

Add a correctness-validation comparison between the custom Javassist-based profiler and **Arthas** — Alibaba's open-source Java diagnostic tool whose `monitor` command uses runtime bytecode instrumentation (Byte Buddy + ASM) to measure call counts and average response time per method.

The comparison attaches Arthas to the running Pokemon battle JVM via a shell script, collects `monitor` output for the top-5 computational methods, and extends `tasks/profiler-comparison.md` with a new section containing a side-by-side table and analysis paragraph.

---

## Goals

1. Download and attach Arthas to a live Pokemon battle JVM without modifying any source code.
2. Run `arthas monitor` concurrently on the top-5 computational methods identified by our profiler (excluding `Pokemon#attack` whose self-time is dominated by `Thread.sleep`).
3. Capture Arthas output and verify call counts and average times are consistent with our profiler's `report.csv`.
4. Extend `tasks/profiler-comparison.md` with a new **Custom vs. Arthas** section.
5. Add a short analysis paragraph comparing: instrumentation mechanism (Javassist vs. Byte Buddy/ASM), overhead model, ergonomics (agent flag vs. interactive attach).

---

## Non-Goals

- No changes to `ProfilerAgent`, `ProfilerTransformer`, or any existing profiler source.
- No changes to Pokemon source code.
- No use of Arthas `trace`, `profiler`, or other commands — only `monitor`, `sleep`, and `stop`.
- No persistent Arthas installation — download on demand, run once.
- No automated parsing/diffing of Arthas output programmatically — manual comparison is sufficient for a lab report.

---

## Top-5 Computational Methods (from `report.csv`)

These are the methods with non-trivial self-time excluding `Pokemon#attack` (self-time = `Thread.sleep`):

| Method | Calls | Our Avg ms |
|--------|-------|-----------|
| `ru.ifmo.se.pokemon.DamageMove#attack` | 9 | 2.71 |
| `ru.ifmo.se.pokemon.Pokemon#setMod` | 324 | 0.04 |
| `ru.ifmo.se.pokemon.StatusMove#attack` | 3 | 2.81 |
| `ru.ifmo.se.pokemon.Pokemon#getStat` | 984 | 0.00 |
| `ru.ifmo.se.pokemon.DamageMove#applyOppDamage` | 188 | 0.03 |

---

## Deliverables

```
jpt/
├── compare-arthas.sh           # Automation script (download, attach, monitor, capture)
├── arthas-commands.txt         # Arthas command batch fed via -f flag
├── arthas-output.txt           # Captured Arthas session output (generated, not committed)
└── tasks/
    └── profiler-comparison.md  # Extended with new Arthas section
```

`arthas-output.txt`, `arthas-boot.jar`, and `arthas-logs/` are gitignored (generated artefacts).

---

## Critical Arthas Behaviour Notes

### `monitor -c N` is a cycle interval, not a bounded window

`-c N` sets the *statistics cycle interval* — every N seconds a new table row is printed. Without `-n`, `monitor` runs indefinitely. **Always specify `-n 1`** to collect exactly one cycle and return.

### Batch mode must use `-f`, not stdin redirect

The official Arthas batch interface is the `-f <script>` flag:
```bash
java -jar arthas-boot.jar <PID> -f arthas-commands.txt
```
Stdin redirection (`< commands.txt`) is unreliable: the arthas-boot process may consume stdin for download prompts or JVM selection menus before forwarding to the session.

### All monitors must fire concurrently

`monitor` commands are blocking — without backgrounding, five sequential 8-second monitors require ~40 seconds, far exceeding the 12-second battle. Use Arthas's `> &` async syntax to start all monitors in the background simultaneously:
```
monitor -c 8 -n 1 ClassName method > &
```

### Pre-download is required before the battle starts

`arthas-boot.jar` is a bootstrapper that downloads the full Arthas distribution (~15–20 MB) on first run. This download happens inside the `java -jar` invocation and can take 5–30 seconds, consuming the entire battle window. The script must trigger a pre-download step **before** starting the battle so the local cache is warm.

---

## Script Design: `compare-arthas.sh`

```
compare-arthas.sh
│
├─ Step 1: Check / download arthas-boot.jar
│   if [ ! -f arthas-boot.jar ]; then
│     curl -fsSL -o arthas-boot.jar https://arthas.aliyun.com/arthas-boot.jar
│   fi
│
├─ Step 2: Pre-warm arthas distribution cache (first-run download)
│   Arthas downloads its full distribution (~15–20 MB) to ~/.arthas/lib/ on first attach.
│   This must happen before the battle starts to avoid consuming the battle time window.
│   Check the cache directory; if absent, trigger the download using --help (safe on all versions):
│
│   if [ ! -d "$HOME/.arthas/lib" ]; then
│     echo "[compare-arthas] Pre-downloading Arthas distribution..."
│     java -jar arthas-boot.jar --help > /dev/null 2>&1 || true
│     # If --help does not trigger the download on your version, run:
│     #   java -jar arthas-boot.jar --help
│     # once manually before running this script.
│   fi
│
├─ Step 3: Compile Pokemon sources if not already compiled
│   if [ ! -f Pokemon/target/classes/Main.class ]; then
│     mkdir -p Pokemon/target/classes
│     javac --release 21 -cp Pokemon/lib/Pokemon.jar \
│           -d Pokemon/target/classes Pokemon/src/*.java
│   fi
│
├─ Step 4: Start Pokemon battle in background WITHOUT agent
│   java -cp Pokemon/lib/Pokemon.jar:Pokemon/target/classes Main &
│   BATTLE_PID=$!
│
├─ Step 5: Sleep 2s (JVM warm-up, classes loaded)
│
├─ Step 6: Guard — verify battle is still running
│   kill -0 $BATTLE_PID 2>/dev/null || { echo "[compare-arthas] ERROR: battle ended before attach"; exit 1; }
│
├─ Step 7: Attach Arthas via -f flag, redirect output to arthas-output.txt
│   java -jar arthas-boot.jar $BATTLE_PID -f arthas-commands.txt > arthas-output.txt 2>&1
│
├─ Step 8: Wait for battle to finish
│   wait $BATTLE_PID
│
└─ Step 9: Print summary
    echo "[compare-arthas] Done. Results in arthas-output.txt"
```

---

## Arthas Command File: `arthas-commands.txt`

All five monitors are started concurrently as background tasks using `> &`. The `sleep 9` holds the session open until all 8-second cycles complete. `stop` gracefully detaches Arthas.

```
monitor -c 8 -n 1 ru.ifmo.se.pokemon.DamageMove attack > &
monitor -c 8 -n 1 ru.ifmo.se.pokemon.Pokemon setMod > &
monitor -c 8 -n 1 ru.ifmo.se.pokemon.StatusMove attack > &
monitor -c 8 -n 1 ru.ifmo.se.pokemon.Pokemon getStat > &
monitor -c 8 -n 1 ru.ifmo.se.pokemon.DamageMove applyOppDamage > &
sleep 9
stop
```

Results from backgrounded commands are written to the Arthas log directory (`arthas-logs/`). The script's `> arthas-output.txt` captures the session's own stdout (connection messages, table headers, and any foreground output). The developer should also check `arthas-logs/` for the background task results.

---

## `profiler-comparison.md` Extension

A new section is appended after the existing JFR section:

```markdown
## Comparison 2: Custom Instrumentation vs. Arthas `monitor`

### Top-5 Computational Methods

| Method | Our Profiler (calls / avg ms) | Arthas monitor (calls / avg ms) |
|--------|-------------------------------|----------------------------------|
| DamageMove#attack          | 9 / 2.71   | … / … |
| Pokemon#setMod             | 324 / 0.04 | … / … |
| StatusMove#attack          | 3 / 2.81   | … / … |
| Pokemon#getStat            | 984 / 0.00 | … / … |
| DamageMove#applyOppDamage  | 188 / 0.03 | … / … |

### Analysis
[3–5 sentences: same enter/exit mechanism → call counts should match exactly;
avg times may differ slightly (Arthas's own bookkeeping overhead, 8s cycle vs. full battle);
Javassist vs. Byte Buddy/ASM trade-offs; agent flag vs. scripted-attach ergonomics.]
```

---

## Key Validation Expectation

Because both tools use bytecode instrumentation (enter/exit hooks), call counts must match exactly. Average times may differ slightly due to:
- Arthas's own instrumentation overhead being included in its measurements
- 8-second cycle window capturing only a subset of the battle for some methods
- Arthas background task buffering vs. our `System.nanoTime()` direct measurement

If call counts differ, it indicates a class/method name matching issue worth documenting.

---

## `.gitignore` Additions

```
arthas-boot.jar
arthas-output.txt
arthas-logs/
```

---

## Resolved Design Decisions

| Question | Decision |
|----------|----------|
| Which Arthas command? | `monitor -c 8 -n 1` — one 8-second cycle, exactly one output row per method |
| Concurrent vs. sequential monitors? | Concurrent via `> &` async syntax |
| Batch invocation mechanism? | `-f arthas-commands.txt` flag (not stdin redirect) |
| Pre-download strategy? | Check `~/.arthas/lib/`; if absent run `java -jar arthas-boot.jar --help > /dev/null` before battle starts |
| Which methods to monitor? | Top-5 computational (non-sleep) from `report.csv` |
| Where are background task results? | Arthas log files in `arthas-logs/` |
| Where to document results? | New section in `tasks/profiler-comparison.md` |
| Commit artefacts? | No — `arthas-boot.jar`, `arthas-output.txt`, `arthas-logs/` are gitignored |
