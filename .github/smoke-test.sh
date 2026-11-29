#!/usr/bin/env bash
# Starts a real Paper server with the freshly built Realmshift.jar, generates a piece of every realm, checks the
# terrain numbers and leaves the rendered previews in target/previews/<version>. Used by the GitHub Actions build,
# once per supported Minecraft version (MC_VERSION). On 26.3 the Farlands and Spokelands zones are rings around
# the centre (checked at fixed distances); on 26.2 they are regions, found with /locate biome.
set -euo pipefail

MC_VERSION="${MC_VERSION:-26.3}"
JAR="$PWD/target/Realmshift.jar"
DIR="$PWD/target/smoke-$MC_VERSION"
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
# (to stderr and into a file, so a failure inside $(...) counts too)
fail() { echo "::error::$1" >&2; FAILED=1; touch "$DIR/failed"; }

# stat <realm> <name> -> the number after "<name> " in that realm's preview line
stat() { grep -o "Preview of $1 written: .*" "$LOG" | tail -1 | grep -oE "$2 -?[0-9]+" | grep -oE -- '-?[0-9]+$'; }
# rstat <realm> <x> <name> -> the same for a preview at x 0
rstat() { grep -o "Preview of $1 at $2 0 written: .*" "$LOG" | tail -1 | grep -oE "$3 -?[0-9]+" | grep -oE -- '-?[0-9]+$'; }
# ring <realm> <x> -> render a small preview at x 0 and wait for it
ring() {
  echo "realmshift preview $1 64 $2 0" >&3
  wait_for "Preview of $1 at $2 0 written" 600 || fail "the preview of $1 at $2 0 wasn't written"
}
# biome_at <realm> <x> <y> <biome> -> is that biome there (the chunk is force-loaded first)
biome_at() {
  echo "execute in realmshift:$1 run forceload add $2 0" >&3
  sleep 4
  echo "execute in realmshift:$1 if biome $2 $3 0 $4 run say BIOME_OK_$1_$2" >&3
  wait_for "BIOME_OK_$1_$2" 20 || fail "no $4 in $1 at $2 $3 0"
}
# find <realm> <biome> -> "x z" of the nearest such biome (empty when there is none), also checked
find_biome() {
  echo "execute in realmshift:$1 run locate biome $2" >&3
  if wait_for "nearest $2 is at" 120; then
    grep -o "nearest $2 is at \[-\?[0-9]*, [^,]*, -\?[0-9]*\]" "$LOG" | tail -1 | sed -E 's/.*\[(-?[0-9]+), [^,]*, (-?[0-9]+)\]/\1 \2/'
  else
    fail "no $2 in $1 (locate found nothing)"
  fi
}
# region <realm> <biome> -> preview around the nearest such biome; prints its x (rstat key) or nothing
region() {
  local xz x z
  xz=$(find_biome "$1" "$2")
  [ -n "$xz" ] || return 0
  read -r x z <<< "$xz"
  echo "realmshift preview $1 48 $x $z" >&3
  wait_for "Preview of $1 at $x $z written" 600 || fail "the preview of $1 at $x $z wasn't written"
  echo "$x $z"
}
# zstat <realm> <x> <z> <name>
zstat() { grep -o "Preview of $1 at $2 $3 written: .*" "$LOG" | tail -1 | grep -oE "$4 -?[0-9]+" | grep -oE -- '-?[0-9]+$'; }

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
  if [ "$MC_VERSION" != "26.2" ]; then
    [ "$(stat farlands max)" -ge 230 ] || fail "the Farlands walls don't rise high (max $(stat farlands max))"
  fi
  [ "$(stat amplified max)" -ge 200 ] || fail "the Amplified isn't amplified (max $(stat amplified max))"
  [ "$(stat amplified avg)" -ge 95 ] || fail "the Amplified is mostly lowland (average height $(stat amplified avg))"
  [ "$(stat amplified water)" -le 25 ] || fail "the Amplified is mostly water ($(stat amplified water)%)"
  [ "$(stat farlands land)" -ge 60 ] || fail "the Farlands are mostly water ($(stat farlands land)% land)"
  [ "$(stat mist land)" -ge 50 ] || fail "the Mist is mostly water ($(stat mist land)% land)"
  [ "$(stat mist snow)" -ge 50 ] || fail "the Mist isn't snowy ($(stat mist snow)% snow and ice)"
  if [ "$MC_VERSION" = "26.2" ]; then
    # zones are regions: find each one with a biome of its own, render some, check what they must look like
    for b in flowery_plains red_plains wavy_lands midnight_forest rainbow_forest ravager_desert fabric decay \
             furtherlands voidlands; do
      find_biome farlands realmshift:$b > /dev/null
    done
    find_biome farlands minecraft:cherry_grove > /dev/null
    find_biome farlands minecraft:meadow > /dev/null
    if xz=$(region farlands realmshift:voidlands) && [ -n "$xz" ]; then read -r x z <<< "$xz"
      [ "$(zstat farlands $x $z void)" -ge 15 ] || fail "the Voidlands aren't empty"; fi  # at the region's edge
    if xz=$(region farlands realmshift:furtherlands) && [ -n "$xz" ]; then read -r x z <<< "$xz"
      [ "$(zstat farlands $x $z max)" -ge 120 ] || fail "the Furtherlands have no columns"; fi
    if xz=$(region farlands minecraft:cherry_grove) && [ -n "$xz" ]; then read -r x z <<< "$xz"
      [ "$(zstat farlands $x $z max)" -ge 130 ] || fail "no floating islands"; fi
    if xz=$(region farlands realmshift:wavy_lands) && [ -n "$xz" ]; then read -r x z <<< "$xz"
      [ "$(zstat farlands $x $z max)" -ge 130 ] || fail "the Wavy Lands have no waves"; fi
    region farlands realmshift:red_plains > /dev/null
    region farlands realmshift:fabric > /dev/null
    region farlands realmshift:flowery_plains > /dev/null
  else
    # the zones are rings: 0-1500 classic, then 700 blocks each; check the middle of each ring
    for x in 1850 2550 3250 3950 4650 5350 6050 6750 7450 8150 8850 9550 10250 11800; do ring farlands $x; done
    [ "$(rstat farlands 3250 max)" -ge 150 ] || fail "the Wavy Lands have no waves (max $(rstat farlands 3250 max))"
    [ "$(rstat farlands 6050 max)" -ge 180 ] || fail "the Spikes don't rise (max $(rstat farlands 6050 max))"
    [ "$(rstat farlands 6750 max)" -ge 140 ] || fail "no floating islands (max $(rstat farlands 6750 max))"
    [ "$(rstat farlands 7450 max)" -ge 200 ] || fail "the Sand Farlands have no walls (max $(rstat farlands 7450 max))"
    [ "$(rstat farlands 8150 max)" -ge 110 ] || fail "the Chunks have no columns (max $(rstat farlands 8150 max))"
    [ "$(rstat farlands 9550 land)" -ge 50 ] || fail "the Decay is gone ($(rstat farlands 9550 land)% land)"
    [ "$(rstat farlands 10250 max)" -ge 140 ] || fail "the Furtherlands have no columns (max $(rstat farlands 10250 max))"
    [ "$(rstat farlands 11800 void)" -ge 50 ] || fail "the Voidlands aren't empty ($(rstat farlands 11800 void)% void)"
    biome_at farlands 1850 100 realmshift:flowery_plains
    biome_at farlands 2550 100 realmshift:red_plains
    biome_at farlands 3250 100 realmshift:wavy_lands
    biome_at farlands 3950 100 realmshift:midnight_forest
    biome_at farlands 4650 100 realmshift:rainbow_forest
    biome_at farlands 5350 100 realmshift:ravager_desert
    biome_at farlands 6050 100 realmshift:spikes
    biome_at farlands 6750 100 minecraft:cherry_grove
    biome_at farlands 7450 100 realmshift:sand
    biome_at farlands 8150 100 minecraft:meadow
    biome_at farlands 8850 100 realmshift:fabric
    biome_at farlands 9550 100 realmshift:decay
    biome_at farlands 10250 100 realmshift:furtherlands
    biome_at farlands 11800 100 realmshift:voidlands
    # a border: the classic walls blending into the Flowery Plains
    echo "realmshift preview farlands 96 1500 0" >&3
    wait_for "Preview of farlands at 1500 0 written" 600 || fail "the preview of the first border wasn't written"
  fi
  [ "$(stat underworld max)" -le 255 ] || fail "the Underworld floor is above its roof"
  if grep -q "Tried to load a.*block entity" "$LOG"; then fail "features placed block entities outside the world"; fi
  UC=$(stat underworld solid-in-cut)
  { [ "$UC" -ge 20 ] && [ "$UC" -le 92 ]; } || fail "the Underworld isn't a cave world ($UC% solid in the cut)"

  # players arrive in the classic Far Lands (on 26.2 the plugin looks for them, they are not always at 0,0)
  read -r AX AY AZ < <(grep -o "Arrival point of farlands set to -\?[0-9]* -\?[0-9]* -\?[0-9]*" "$LOG" | tail -1 | grep -oE -- '-?[0-9]+ -?[0-9]+ -?[0-9]+$')
  echo "execute in realmshift:farlands run forceload add $AX $AZ" >&3
  sleep 4
  echo "execute in realmshift:farlands if biome $AX $AY $AZ #realmshift:classic_farlands run say CLASSIC_ARRIVAL_OK" >&3
  wait_for 'CLASSIC_ARRIVAL_OK' 20 || fail "players don't arrive in the classic Far Lands ($AX $AY $AZ)"
  for r in underworld great_sea; do echo "execute in realmshift:$r run forceload add 0 0" >&3; done
  sleep 10
  echo "execute in realmshift:underworld if biome 0 60 0 realmshift:underworld run say UNDERWORLD_BIOME_OK" >&3
  wait_for 'UNDERWORLD_BIOME_OK' 20 || fail "the Underworld biome isn't there"
  echo "execute in realmshift:great_sea if biome 0 40 0 #minecraft:is_overworld run say SEA_BIOME_OK" >&3
  wait_for 'SEA_BIOME_OK' 20 || fail "the Great Sea has no overworld biomes"
fi

echo "stop" >&3 2>/dev/null || true
for _ in $(seq 1 90); do kill -0 "$PID" 2>/dev/null || break; sleep 1; done
kill -9 "$PID" 2>/dev/null || true
exec 3>&- 2>/dev/null || true

if grep -nE 'at .*cz\.realmshift\.' "$LOG"; then
  fail "An exception went through Realmshift's code"
fi
if grep -nE '(WARN|ERROR)\]: \[Realmshift\]' "$LOG"; then
  fail "Realmshift logged warnings or errors"
fi
if grep -n "unsafe terrain read.*realmshift" "$LOG" | head -3; then
  fail "A Realmshift feature reads terrain outside its chunk (Paper logs it as an error)"
fi
if grep -niE 'Errors in currently selected datapacks|Failed to (load|parse).*realmshift|realmshift.*(Failed to|No key|Unknown registry|missing)' "$LOG"; then
  fail "The datapack has errors"
fi

mkdir -p "../previews/$MC_VERSION"
cp plugins/Realmshift/previews/*.png "../previews/$MC_VERSION/" 2>/dev/null || true
cp "$LOG" "../previews/$MC_VERSION/console.log"

echo "----- Realmshift lines -----"
grep -n 'Realmshift\|realmshift' "$LOG" | head -80 || true
[ -f "$DIR/failed" ] && FAILED=1
if [ "$FAILED" -ne 0 ]; then
  echo "----- full console (last 300 lines) -----"
  tail -300 "$LOG"
  exit 1
fi
echo "Smoke test passed."
