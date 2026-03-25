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
2. Run `arthas monitor` on the top-5 computational methods identified by our profiler (excluding `Pokemon#attack` whose self-time is dominated by `Thread.sleep`).
3. Capture Arthas output and verify call counts and average times are consistent with our profiler's `report.csv`.
4. Extend `tasks/profiler-comparison.md` with a new **Custom vs. Arthas** section.
5. Add a short analysis paragraph comparing: instrumentation mechanism (Javassist vs. Byte Buddy/ASM), overhead model, ergonomics (agent flag vs. interactive attach).

---

## Non-Goals

- No changes to `ProfilerAgent`, `ProfilerTransformer`, or any existing profiler source.
- No changes to Pokemon source code.
- No use of Arthas `trace`, `profiler`, or other commands — only `monitor`.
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
├── arthas-commands.txt         # Arthas command batch fed via stdin
├── arthas-output.txt           # Captured Arthas session output (generated, not committed)
└── tasks/
    └── profiler-comparison.md  # Extended with new Arthas section
```

`arthas-output.txt` and `arthas-boot.jar` are gitignored (generated artefacts).

---

## Script Design: `compare-arthas.sh`

```
compare-arthas.sh
│
├─ Step 1: Check / download arthas-boot.jar
│   curl -o arthas-boot.jar https://arthas.aliyun.com/arthas-boot.jar
│
├─ Step 2: Build & compile (guard: skip if already built)
│   mvn clean package -pl profiler -q
│   javac --release 21 -cp Pokemon/lib/Pokemon.jar \
│         -d Pokemon/target/classes Pokemon/src/*.java
│
├─ Step 3: Start Pokemon battle in background WITHOUT agent
│   java -cp Pokemon/lib/Pokemon.jar:Pokemon/target/classes Main &
│   BATTLE_PID=$!
│
├─ Step 4: Sleep 2s (JVM warm-up, classes loaded)
│
├─ Step 5: Attach Arthas to BATTLE_PID, feed arthas-commands.txt via stdin
│   java -jar arthas-boot.jar $BATTLE_PID < arthas-commands.txt \
│        > arthas-output.txt 2>&1
│
├─ Step 6: Wait for battle to finish
│   wait $BATTLE_PID
│
└─ Step 7: Print summary
    echo "[compare-arthas] Done. Output in arthas-output.txt"
```

---

## Arthas Command File: `arthas-commands.txt`

```
monitor -c 8 ru.ifmo.se.pokemon.DamageMove attack
monitor -c 8 ru.ifmo.se.pokemon.Pokemon setMod
monitor -c 8 ru.ifmo.se.pokemon.StatusMove attack
monitor -c 8 ru.ifmo.se.pokemon.Pokemon getStat
monitor -c 8 ru.ifmo.se.pokemon.DamageMove applyOppDamage
stop
```

The `-c 8` flag sets an 8-second collection window (safely within the 12-second battle). The `stop` command gracefully detaches Arthas.

---

## `profiler-comparison.md` Extension

A new section is appended after the existing JFR section:

```markdown
## Comparison 2: Custom Instrumentation vs. Arthas `monitor`

### Top-5 Computational Methods

| Method | Our Profiler (calls / avg ms) | Arthas monitor (calls / avg ms) |
|--------|-------------------------------|----------------------------------|
| DamageMove#attack      | 9 / 2.71  | … / … |
| Pokemon#setMod         | 324 / 0.04 | … / … |
| StatusMove#attack      | 3 / 2.81  | … / … |
| Pokemon#getStat        | 984 / 0.00 | … / … |
| DamageMove#applyOppDamage | 188 / 0.03 | … / … |

### Analysis
[3–5 sentences covering: same instrumentation mechanism; numbers should match within measurement noise;
Javassist vs. Byte Buddy/ASM trade-offs; zero-setup agent vs. interactive attach ergonomics.]
```

---

## Key Validation Expectation

Because both tools use **bytecode instrumentation** (enter/exit hooks), call counts must match exactly. Average times may differ slightly due to:
- Arthas's own instrumentation overhead being included in its own measurements
- Different timer resolution (our profiler: `System.nanoTime()`, Arthas: internal)
- The 8s vs. full-battle window for `monitor`

If call counts differ, it indicates a methodname/class matching issue worth documenting.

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
| Which Arthas command? | `monitor` — output (calls + avg rt) maps directly to our CSV columns |
| Which methods to monitor? | Top-5 computational (non-sleep) from `report.csv` |
| How long to monitor? | `-c 8` (8-second window within 12-second battle) |
| How to attach Arthas? | Script-driven: `java -jar arthas-boot.jar <pid> < commands.txt` |
| Where to document results? | New section in `tasks/profiler-comparison.md` |
| Commit artefacts? | No — `arthas-boot.jar` and `arthas-output.txt` are gitignored |
