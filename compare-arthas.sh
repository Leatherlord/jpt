#!/usr/bin/env bash
set -euo pipefail

# Step 1: Download arthas-boot.jar if not present
if [ ! -f arthas-boot.jar ]; then
  echo "[compare-arthas] Downloading arthas-boot.jar..."
  curl -fsSL -o arthas-boot.jar https://arthas.aliyun.com/arthas-boot.jar
fi

# Step 2: Pre-warm Arthas distribution cache (~15-20 MB, first run only)
if [ ! -d "$HOME/.arthas/lib" ]; then
  echo "[compare-arthas] Pre-downloading Arthas distribution..."
  java -jar arthas-boot.jar --help > /dev/null 2>&1 || true
fi

# Step 3: Compile Pokemon sources if not already compiled
if [ ! -f Pokemon/target/classes/Main.class ]; then
  echo "[compare-arthas] Compiling Pokemon sources..."
  mkdir -p Pokemon/target/classes
  javac --release 21 \
    -cp Pokemon/lib/Pokemon.jar \
    -d Pokemon/target/classes \
    Pokemon/src/*.java
fi

# Step 4: Start Pokemon battle in background WITHOUT the custom agent
echo "[compare-arthas] Starting Pokemon battle (PID capture)..."
java -cp Pokemon/lib/Pokemon.jar:Pokemon/target/classes Main &
BATTLE_PID=$!

# Step 5: Wait for JVM warm-up and class loading
sleep 2

# Step 6: Guard — verify battle is still running
if ! kill -0 "$BATTLE_PID" 2>/dev/null; then
  echo "[compare-arthas] ERROR: battle ended before Arthas could attach. Exiting."
  exit 1
fi

# Step 7: Attach Arthas and monitor all 5 methods in one command via regex
echo "[compare-arthas] Attaching Arthas to PID $BATTLE_PID..."
java -jar arthas-boot.jar "$BATTLE_PID" \
  --session-timeout 300 \
  -c 'monitor -E -c 4 -n 1 ru.ifmo.se.pokemon.(DamageMove|Pokemon|StatusMove) (attack|setMod|getStat|applyOppDamage)' \
  > arthas-output.txt 2>&1 &
ARTHAS_PID=$!

# Wait for battle to finish, then give Arthas a moment to complete
wait "$BATTLE_PID" || true
sleep 2
kill "$ARTHAS_PID" 2>/dev/null || true

# Step 8: Wait for battle to finish
wait "$BATTLE_PID" || true

# Step 9: Done
echo "[compare-arthas] Done. Results in arthas-output.txt and arthas-logs/"
