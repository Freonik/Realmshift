#!/usr/bin/env bash
# Starts a real Paper server with the freshly built Realmshift.jar, generates a piece of every realm, checks the
# terrain numbers and leaves the rendered previews in target/previews. Used by the GitHub Actions build.
set -euo pipefail

MC_VERSION="${MC_VERSION:-26.3}"
JAR="$PWD/target/Realmshift.jar"
DIR="$PWD/target/smoke"
LOG="$DIR/console.log"

rm -rf "$DIR"
mkdir -p "$DIR/plugins"
cp "$JAR" "$DIR/plugins/"
cd "$DIR"

URL=$(curl -fsSL "https://fill.papermc.io/v3/projects/paper/versions/$MC_VERSION/builds/latest" \
        | jq -r '.downloads."server:default".url // empty')
if [ -z "$URL" ]; then
  echo "::error::No Paper build found for $MC_VERSION"
  exit 1
fi
echo "Paper: $URL"
curl -fsSL -o paper.jar "$URL"

echo "eula=true" > eula.txt
cat > server.properties <<'EOF'
view-distance=3
simulation-distance=3
spawn-protection=0
online-mode=false
server-port=25599
level-seed=20261129
EOF

mkfifo console.in
java -Xms2G -Xmx3G -jar paper.jar --nogui < console.in > "$LOG" 2>&1 &
PID=$!
exec 3> console.in

wait_for() {   # wait_for <pattern> <seconds>
  for _ in $(seq 1 "$2"); do
    if grep -q -- "$1" "$LOG"; then return 0; fi
    if ! kill -0 "$PID" 2>/dev/null; then return 1; fi
    sleep 1
  done
  return 1
}

FAILED=0
fail() { echo "::error::$1"; FAILED=1; }

# stat <realm> <name> -> the number after "<name> " in that realm's preview line
stat() { grep -o "Preview of $1 written: .*" "$LOG" | tail -1 | grep -oE "$2 -?[0-9]+" | grep -oE -- '-?[0-9]+$'; }

REALMS="farlands great_sea amplified mist underworld"

if ! wait_for 'Done (' 900; then
  fail "The server didn't finish starting"
else
  grep -q '\[Realmshift\] Loaded 5/5 realms' "$LOG" || fail "Not all 5 realms are loaded"
  echo "datapack list enabled" >&3
  wait_for 'enabled.*realmshift' 20 || fail "the Realmshift datapack isn't enabled"
  echo "realm list" >&3
  sleep 2

  for r in $REALMS; do
    echo "realmshift preview $r 160" >&3
    if ! wait_for "Preview of $r written" 900; then
      fail "the preview of $r wasn't written"
      continue
    fi
    echo "realmshift arrival $r" >&3
    wait_for "Arrival point of $r set to -\?[0-9]* -\?[0-9]* -\?[0-9]*" 300 || fail "no arrival point found in $r"
    if grep -q "Arrival point of $r set to .*built a platform" "$LOG"; then
      fail "no safe ground near the centre of $r (a platform was built)"
    fi
  done

  # what each realm must look like
  [ "$(stat great_sea water)" -ge 55 ] || fail "the Great Sea isn't mostly sea ($(stat great_sea water)% water)"
  [ "$(stat great_sea land)" -ge 1 ] || fail "the Great Sea has no islands"
  [ "$(stat farlands max)" -ge 230 ] || fail "the Farlands walls don't rise high (max $(stat farlands max))"
  [ "$(stat amplified max)" -ge 200 ] || fail "the Amplified isn't amplified (max $(stat amplified max))"
  [ "$(stat amplified avg)" -ge 95 ] || fail "the Amplified is mostly lowland (average height $(stat amplified avg))"
  [ "$(stat amplified water)" -le 25 ] || fail "the Amplified is mostly water ($(stat amplified water)%)"
  [ "$(stat farlands land)" -ge 60 ] || fail "the Farlands are mostly water ($(stat farlands land)% land)"
  [ "$(stat mist land)" -ge 50 ] || fail "the Mist is mostly water ($(stat mist land)% land)"
  [ "$(stat underworld max)" -le 255 ] || fail "the Underworld floor is above its roof"
  if grep -q "Tried to load a.*block entity" "$LOG"; then fail "features placed block entities outside the world"; fi
  UC=$(stat underworld solid-in-cut)
  { [ "$UC" -ge 20 ] && [ "$UC" -le 92 ]; } || fail "the Underworld isn't a cave world ($UC% solid in the cut)"

  for r in mist underworld great_sea; do echo "execute in realmshift:$r run forceload add 0 0" >&3; done
  sleep 10
  echo "execute in realmshift:mist if biome 0 80 0 realmshift:the_mist run say MIST_BIOME_OK" >&3
  wait_for 'MIST_BIOME_OK' 20 || fail "the Mist biome isn't there"
  echo "execute in realmshift:underworld if biome 0 60 0 realmshift:underworld run say UNDERWORLD_BIOME_OK" >&3
  wait_for 'UNDERWORLD_BIOME_OK' 20 || fail "the Underworld biome isn't there"
  echo "execute in realmshift:great_sea if biome 0 40 0 #minecraft:is_overworld run say SEA_BIOME_OK" >&3
  wait_for 'SEA_BIOME_OK' 20 || fail "the Great Sea has no overworld biomes"
fi

echo "stop" >&3
for _ in $(seq 1 90); do kill -0 "$PID" 2>/dev/null || break; sleep 1; done
kill -9 "$PID" 2>/dev/null || true
exec 3>&-

if grep -nE 'at .*cz\.realmshift\.' "$LOG"; then
  fail "An exception went through Realmshift's code"
fi
if grep -nE '(WARN|ERROR)\]: \[Realmshift\]' "$LOG"; then
  fail "Realmshift logged warnings or errors"
fi
if grep -niE 'Errors in currently selected datapacks|Failed to (load|parse).*realmshift|realmshift.*(Failed to|No key|Unknown registry|missing)' "$LOG"; then
  fail "The datapack has errors"
fi

mkdir -p ../previews
cp plugins/Realmshift/previews/*.png ../previews/ 2>/dev/null || true
cp "$LOG" ../previews/console.log

echo "----- Realmshift lines -----"
grep -n 'Realmshift\|realmshift' "$LOG" | head -80 || true
if [ "$FAILED" -ne 0 ]; then
  echo "----- full console (last 300 lines) -----"
  tail -300 "$LOG"
  exit 1
fi
echo "Smoke test passed."
