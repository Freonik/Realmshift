#!/usr/bin/env bash
# Starts real Paper servers with the freshly built Realmshift.jar and checks the generated worlds:
#   1. an existing world: made by a server without the plugin, then started with it (does the corruption reach
#      worlds that already exist?) - the answer is logged, it doesn't fail the build;
#   2. a new world: every ring of the overworld, the Underworld below the nether, the server rules.
# The rendered previews end up in target/previews/<version>. Used by the GitHub Actions build, which runs the parts
# side by side (PART=existing, rings-near, rings-far or nether; all of them one after another without PART).
set -euo pipefail

PART="${PART:-all}"
part() { [ "$PART" = all ] || [[ " $* " == *" $PART "* ]]; }

MC_VERSION="${MC_VERSION:-26.3}"
JAR="$PWD/target/Realmshift.jar"
ROOT="$PWD/target/smoke-$MC_VERSION"
OUT="$PWD/target/previews/$MC_VERSION"

rm -rf "$ROOT"
mkdir -p "$ROOT" "$OUT"
URL=$(curl -fsSL "https://fill.papermc.io/v3/projects/paper/versions/$MC_VERSION/builds/latest" \
        | jq -r '.downloads."server:default".url // empty')
if [ -z "$URL" ]; then
  echo "::error::No Paper build found for $MC_VERSION"
  exit 1
fi
echo "Paper: $URL"
curl -fsSL -o "$ROOT/paper.jar" "$URL"

FAILED=0
# (to stderr and into a file, so a failure inside $(...) counts too)
fail() { echo "::error::$1" >&2; FAILED=1; touch "$ROOT/failed"; }

PID=
LOG=
start_server() {   # start_server <dir>: starts a server there (console on fd 3)
  local dir=$1
  mkdir -p "$dir"
  cd "$dir"
  echo "eula=true" > eula.txt
  cat > server.properties <<'EOF'
view-distance=3
simulation-distance=3
spawn-protection=0
online-mode=false
server-port=25599
level-seed=20261129
EOF
  LOG="$dir/console.log"
  rm -f console.in
  mkfifo console.in
  java -Xms2G -Xmx3G -jar "$ROOT/paper.jar" --nogui < console.in >> "$LOG" 2>&1 &
  PID=$!
  exec 3> console.in
}
stop_server() {
  echo "stop" >&3 2>/dev/null || true
  for _ in $(seq 1 120); do kill -0 "$PID" 2>/dev/null || break; sleep 1; done
  kill -9 "$PID" 2>/dev/null || true
  exec 3>&-
}
wait_for() {   # wait_for <pattern> <seconds>
  for _ in $(seq 1 "$2"); do
    if grep -q -- "$1" "$LOG"; then return 0; fi
    if ! kill -0 "$PID" 2>/dev/null; then return 1; fi
    sleep 1
  done
  return 1
}
cmd() { echo "$1" >&3; }

# preview <world> <radius> <x> <z> -> renders it and waits; the numbers are read with st
preview() {
  local t0=$SECONDS
  cmd "realmshift preview $1 $2 $3 $4"
  local line="Preview of $1 written"
  { [ "$3" = 0 ] && [ "$4" = 0 ]; } || line="Preview of $1 at $3 $4 written"
  wait_for "$line" 900 || fail "the preview of the $1 at $3 $4 wasn't written"
  echo "TIME: preview of the $1 at $3 $4 (radius $2): $((SECONDS - t0)) s" | tee -a "$ROOT/times"
}
# previews <world> <radius> "<x> <z>"...: renders them all at once (the server generates their chunks side by side)
previews() {
  local world=$1 radius=$2 p t0=$SECONDS
  shift 2
  for p in "$@"; do cmd "realmshift preview $world $radius $p"; done
  for p in "$@"; do
    wait_for "Preview of $world at $p written" 900 || fail "the preview of the $world at $p wasn't written"
  done
  echo "TIME: $# previews of the $world at once (radius $radius, from $1): $((SECONDS - t0)) s" | tee -a "$ROOT/times"
}
# st <world> <x> <z> <name> -> the number after "<name> " in that preview's line
st() {
  local line="Preview of $1 written: "
  { [ "$2" = 0 ] && [ "$3" = 0 ]; } || line="Preview of $1 at $2 $3 written: "
  grep -o "$line.*" "$LOG" | tail -1 | grep -oE "$4 -?[0-9]+" | grep -oE -- '-?[0-9]+$' || echo -1
}
# check <dimension> <x> <y> <z> <biome or #tag> <label>: is that biome there (the chunk is force-loaded first)
check_biome() {
  cmd "execute in $1 run forceload add $2 $4"
  sleep 3
  cmd "execute in $1 if biome $2 $3 $4 $5 run say BIOME_OK_$6"
  wait_for "BIOME_OK_$6" 30
  local ok=$?
  cmd "execute in $1 run forceload remove $2 $4"
  return $ok
}

# ---------------------------------------------------------------- 1. an existing world

EXISTING="$ROOT/existing"
if part existing; then
start_server "$EXISTING"
if wait_for 'Done (' 900; then
  stop_server
  mkdir -p "$EXISTING/plugins"
  cp "$JAR" "$EXISTING/plugins/"
  mv "$EXISTING/console.log" "$EXISTING/console-vanilla.log"
  start_server "$EXISTING"
  if wait_for 'Done (' 900; then
    sleep 2
    R1=no; R2=no
    check_biome minecraft:overworld 119500 100 0 realmshift:red_plains existing_red && R1=yes
    check_biome minecraft:the_nether 0 -60 0 '#realmshift:underworld' existing_under && R2=yes
    preview overworld 32 202500 0
    echo "EXISTING WORLD: overworld biomes $R1, underworld biome $R2, void ring $(st overworld 202500 0 void)% void $(st overworld 202500 0 water)% water"
    echo "::notice::Existing world: corrupted biomes $R1, Underworld $R2, Void ring $(st overworld 202500 0 void)% empty"
    grep -n 'Realmshift\|realmshift' "$LOG" | tail -20 || true
  else
    fail "the existing world didn't start with Realmshift"
  fi
  stop_server
else
  fail "the vanilla server didn't start"
  stop_server
fi
cp "$EXISTING/console.log" "$OUT/console-existing.log" 2>/dev/null || true
fi

# ---------------------------------------------------------------- 2. a new world

DIR="$ROOT/new"
LOG="$DIR/console.log"
if part rings-near rings-far nether; then
mkdir -p "$DIR/plugins"
cp "$JAR" "$DIR/plugins/"
start_server "$DIR"

# middle of every ring (x, at z 0)
# where each ring is tested: x (and z: the Mist lies north, the Great Sea south of 0 0)
declare -A MID=(
  [amplified]=35000 [mist]=0 [great_sea]=0 [classic]=105000 [flowery_plains]=112500 [red_plains]=119500
  [wavy_lands]=126500 [midnight_forest]=133500 [rainbow_forest]=140500 [ravager_desert]=147500 [spikes]=154500 [floating]=161500
  [sand]=168500 [chunks]=175500 [fabric]=182500 [decay]=190000 [furtherlands]=197500 [voidlands]=202500)
declare -A ZP=([mist]=-65000 [great_sea]=65000)
NEAR="amplified mist great_sea classic flowery_plains red_plains wavy_lands midnight_forest rainbow_forest"
FAR="ravager_desert spikes floating sand chunks fabric decay furtherlands voidlands"
r() { st overworld "${MID[$1]}" "${ZP[$1]:-0}" "$2"; }

if ! wait_for 'Done (' 900; then
  fail "The server didn't start"
else
  grep -q '\[Realmshift\] Corrupted rings from 30000 blocks, the Void from 200000; the Underworld below the nether (y -368 to 0)' "$LOG" \
    || fail "Realmshift didn't report the rings and the Underworld"
  grep -q 'F3 coordinates hidden in the Far Lands and the Underworld: ready' "$LOG" || fail "the F3 coordinates can't be hidden on this server"
  wait_for 'Mob caps in force: world 5/2' 20 || fail "the mob caps weren't applied after the server loaded"
  grep -q 'Underworld ruins: 35 loaded, 0 unknown blocks' "$LOG" || fail "the Underworld's ruins didn't all load"
  cmd "datapack list enabled"
  wait_for 'enabled.*realmshift' 20 || fail "the Realmshift datapack isn't enabled"


  if part rings-near; then
  # the normal world around the spawn
  preview overworld 64 0 0
  [ $(( $(st overworld 0 0 land) + $(st overworld 0 0 water) )) -ge 90 ] || fail "the world around 0 0 isn't normal land and sea"
  for v in 25000 50000 85000; do
    check_biome minecraft:overworld $v 70 0 '#minecraft:is_overworld' vanilla_$v || fail "not vanilla at $v"
  done

    # (the Amplified a bigger piece: its peaks are few and far between)
    cmd "realmshift preview overworld 64 ${MID[amplified]} 0"
    pts=(); for z in $NEAR; do [ "$z" = amplified ] || pts+=("${MID[$z]} ${ZP[$z]:-0}"); done
    previews overworld 48 "${pts[@]}"
    wait_for "Preview of overworld at ${MID[amplified]} 0 written" 900 || fail "the preview of the Amplified wasn't written"
  [ "$(r amplified max)" -ge 170 ] || fail "the Amplified isn't amplified (max $(r amplified max))"
  [ "$(r amplified water)" -le 45 ] || fail "the Amplified is mostly water ($(r amplified water)%)"
  [ "$(r mist snow)" -ge 50 ] || fail "the Mist isn't snowy ($(r mist snow)% snow and ice)"
  # the Great Sea, a bigger piece: deep water, only small sandy islands
  preview overworld 128 0 65000
  [ "$(r great_sea water)" -ge 95 ] || fail "the Great Sea isn't sea ($(r great_sea water)% water)"
  [ "$(r great_sea max)" -le 70 ] || fail "the Great Sea has high islands (max $(r great_sea max))"
  echo "GREAT SEA: $(grep -o 'Preview of overworld at 0 65000 written: .*' "$LOG" | tail -1)"
  cmd "execute in minecraft:overworld run forceload add -64 64936 64 65064"
  sleep 5
  for o in "0 0" "60 60" "-60 -60" "60 -60" "-60 60"; do
    read -r ox oz <<< "$o"
    cmd "execute in minecraft:overworld if block $ox 0 $((65000 + oz)) minecraft:water run say DEEP_SEA_OK"
  done
  wait_for 'DEEP_SEA_OK' 30 || fail "the Great Sea isn't deep (no water at y 0)"
  [ "$(r classic max)" -ge 300 ] || fail "the Far Lands wall doesn't reach the top (max $(r classic max))"
  [ "$(r wavy_lands max)" -ge 200 ] || fail "the Wavy Lands have no waves up high (max $(r wavy_lands max))"
    for z in classic flowery_plains red_plains wavy_lands; do
      [ "$(r $z water)" -le 3 ] || fail "the $z ring is flooded ($(r $z water)% water)"
    done
    check_biome minecraft:overworld 35000 100 0 '#minecraft:is_overworld' amplified || fail "no vanilla biome in the Amplified"
    check_biome minecraft:overworld 0 100 -65000 '#realmshift:mist' mist || fail "no Mist biome in the Mist (north)"
    check_biome minecraft:overworld 0 40 65000 '#minecraft:is_overworld' great_sea || fail "no vanilla biome in the Great Sea (south)"
    check_biome minecraft:overworld 65000 40 -3000 '#realmshift:mist' mist_east || fail "no Mist north of the axis in the east"
    check_biome minecraft:overworld 105000 100 0 realmshift:far_lands classic || fail "no Far Lands biome in the Far Lands"
    for z in flowery_plains red_plains wavy_lands midnight_forest rainbow_forest; do
      check_biome minecraft:overworld "${MID[$z]}" 100 0 "realmshift:$z" "$z" || fail "no $z at ${MID[$z]}"
    done
  fi

  if part rings-far; then
    pts=("116000 0"); for z in $FAR; do pts+=("${MID[$z]} ${ZP[$z]:-0}"); done
    previews overworld 48 "${pts[@]}"
    previews overworld 32 "100100 0" "185400 0" "194800 0"
  # the Far Lands between two far rings
  [ "$(st overworld 116000 0 max)" -ge 300 ] || fail "no Far Lands between the Flowery and the Red Plains (max $(st overworld 116000 0 max))"
  check_biome minecraft:overworld 116000 100 0 realmshift:far_lands gap_far_lands || fail "no Far Lands biome at 116000"
  # from the Far Lands on the rings are squares: Far Lands on the diagonal at 100,500 x and z, vanilla at 75,000
  # (further than 100,000 from 0 0, but inside the square)
  check_biome minecraft:overworld 100500 100 100500 realmshift:far_lands square_far_lands || fail "the Far Lands aren't a square (none at 100500 100500)"
  check_biome minecraft:overworld 75000 70 75000 '#minecraft:is_overworld' square_vanilla || fail "not vanilla at 75000 75000"
  # the rings' biomes hold at every height and spot (no vanilla biome - trees, animals - leaking in)
  for p in "105000 -50 0" "105000 60 1500" "105000 200 -2500" "105000 300 700" "103500 -20 3300" "100200 120 -900"; do
    read -r bx by bz <<< "$p"
    check_biome minecraft:overworld $bx $by $bz realmshift:far_lands "fl_${bx}_${by}_${bz}" || fail "not the Far Lands biome at $p"
  done
  for p in "112500 -50 0" "112500 250 2100" "112500 100 -3700"; do
    read -r bx by bz <<< "$p"
    check_biome minecraft:overworld $bx $by $bz realmshift:flowery_plains "fp_${bx}_${by}_${bz}" || fail "not the Flowery Plains biome at $p"
  done
  # no shore: the wall stands right at the Far Lands' border
  [ "$(st overworld 100100 0 max)" -ge 300 ] || fail "the Far Lands wall doesn't rise right at 100000 (max $(st overworld 100100 0 max))"
  [ "$(r spikes max)" -ge 240 ] || fail "the Spikes don't rise (max $(r spikes max))"
  [ "$(r spikes snow)" -ge 30 ] || fail "no snow on the Spikes ($(r spikes snow)%)"
  [ "$(r floating max)" -ge 140 ] || fail "no floating islands (max $(r floating max))"
  [ "$(r sand max)" -ge 200 ] || fail "the Sand Far Lands have no walls (max $(r sand max))"
  [ "$(r chunks void)" -ge 10 ] || fail "no chunks are missing in the Chunks ($(r chunks void)% void)"
  [ "$(r chunks land)" -ge 30 ] || fail "the Chunks are all gone ($(r chunks land)% land)"
  [ "$(r decay land)" -ge 30 ] || fail "the Decay is gone in its middle ($(r decay land)% land)"
  [ "$(r decay max)" -ge 200 ] || fail "the Decay isn't Far Lands (max $(r decay max))"
  # like the Unstable SMP's: whole Far Lands wall at its start, half gone in the middle
  [ "$(st overworld 185400 0 max)" -ge 300 ] || fail "the Decay doesn't start as the Far Lands wall (max $(st overworld 185400 0 max))"
  [ "$(st overworld 185400 0 solid-in-cut)" -ge 40 ] || fail "the Decay falls apart right at its start ($(st overworld 185400 0 solid-in-cut)% solid)"
  [ "$(st overworld 190000 0 solid-in-cut)" -le 45 ] || fail "the Decay is still whole in its middle ($(st overworld 190000 0 solid-in-cut)% solid)"
  # near its end: only the shallow sea at the bottom of the world and nothing above it
  [ "$(st overworld 194800 0 solid-in-cut)" -le 36 ] || fail "the Decay doesn't fall apart near its end ($(st overworld 194800 0 solid-in-cut)% solid)"
  [ "$(st overworld 194800 0 water)" -ge 90 ] || fail "no sea under the end of the Decay ($(st overworld 194800 0 water)% water)"
  [ "$(r furtherlands max)" -ge 180 ] || fail "no high columns in the Furtherlands (max $(r furtherlands max))"
  [ "$(r furtherlands min)" -le 30 ] || fail "the Furtherlands have no low floor between their columns (min $(r furtherlands min))"
  [ "$(r furtherlands avg)" -le 110 ] || fail "the Furtherlands' columns stand too close (avg height $(r furtherlands avg))"
  [ "$(r furtherlands void)" -le 5 ] || fail "the Furtherlands' floor has holes into the void ($(r furtherlands void)% void)"
  [ "$(r voidlands void)" -ge 85 ] || fail "the Void isn't empty ($(r voidlands void)% void)"
  [ "$(st overworld 202500 0 lava)" -le 1 ] || fail "lava at the bottom of the Void ($(st overworld 202500 0 lava)%)"
    for z in chunks fabric decay furtherlands voidlands; do
      [ "$(r $z water)" -le 3 ] || fail "the $z ring is flooded ($(r $z water)% water)"
    done
    # the Floating Islands carry vanilla's land biomes (not one of ours, no ocean), dry
    for p in "161500 150 0" "161500 150 2500" "161500 150 -2500" "160000 150 1200"; do
      read -r bx by bz <<< "$p"
      check_biome minecraft:overworld $bx $by $bz '#minecraft:is_overworld' "fi_${bx}_${bz}" || fail "no vanilla biome on the Floating Islands at $p"
    done
    cmd "execute in minecraft:overworld if biome 161500 150 0 #minecraft:is_ocean run say FLOATING_OCEAN"
    sleep 2
    grep -q FLOATING_OCEAN "$LOG" && fail "an ocean biome on the Floating Islands"
    [ "$(r floating water)" -le 1 ] || fail "water on the Floating Islands ($(r floating water)%)"
    for z in ravager_desert spikes sand chunks fabric decay furtherlands voidlands; do
      check_biome minecraft:overworld "${MID[$z]}" 100 0 "realmshift:$z" "$z" || fail "no $z at ${MID[$z]}"
    done
  fi

  if part nether; then
  # the first border: vanilla blending into the Amplified
  preview overworld 64 30000 0

  # trial chambers lose their vaults when their chunks load
  cmd "execute in minecraft:overworld run locate structure minecraft:trial_chambers"
  if wait_for "nearest minecraft:trial_chambers is at" 180; then
    read -r TX TZ < <(grep -o "nearest minecraft:trial_chambers is at \[-\?[0-9]*, [^,]*, -\?[0-9]*\]" "$LOG" | tail -1 | sed -E 's/.*\[(-?[0-9]+), [^,]*, (-?[0-9]+)\]/\1 \2/')
    cmd "execute in minecraft:overworld run forceload add $((TX - 48)) $((TZ - 48)) $((TX + 48)) $((TZ + 48))"
    wait_for "Removed [0-9]* vault(s) in chunk" 180 || fail "no vaults were removed around the trial chambers at $TX $TZ"
  else
    fail "no trial chambers found to test the vault removal"
  fi
  # the nether: vanilla above, the Underworld below its floor
  preview nether 96 0 0
  [ "$(st nether 0 0 lava)" -ge 3 ] || fail "the nether lost its lava sea ($(st nether 0 0 lava)% lava)"
  preview underworld 96 0 0
  [ "$(st underworld 0 0 lava)" -le 30 ] || fail "lava floods the Underworld ($(st underworld 0 0 lava)%)"
  [ "$(st underworld 0 0 void)" -le 50 ] || fail "the Underworld has no caverns ($(st underworld 0 0 void)% without a floor)"
  [ "$(st underworld 0 0 max)" -le -10 ] || fail "the Underworld's floors reach the nether ($(st underworld 0 0 max))"
  [ "$(st underworld 0 0 avg)" -le -305 ] || fail "the Underworld's floor isn't 325 blocks down (avg $(st underworld 0 0 avg))"
  # from the middle out: plain, maze, the Frost and the Fire in quadrants (maze between), maze, breaking apart, void
  uw() {   # uw <x> <z> <biome> <label>: the biome is there; renders it
    check_biome minecraft:the_nether "$1" -315 "$2" "realmshift:$3" "$4" || fail "no $3 at $1 $2 in the Underworld"
    preview underworld 64 "$1" "$2"
    echo "$4 at $1 $2: $(grep -o "Preview of underworld at $1 $2 written: .*" "$LOG" | tail -1)"
  }
  uw 5000 0 underworld uw_plain
  uw 11500 0 underworld_maze uw_maze_in
  uw 9000 9000 underworld_frost uw_frost_se
  uw -9000 -9000 underworld_frost uw_frost_nw
  uw 9000 -9000 underworld_fire uw_fire_ne
  uw -9000 9000 underworld_fire uw_fire_sw
  uw 13000 0 underworld_maze uw_maze_axis
  uw 0 -14500 underworld_maze uw_maze_out
  [ "$(st underworld 11500 0 max)" -ge -270 ] || fail "the maze walls are low (max $(st underworld 11500 0 max))"
  [ "$(st underworld 9000 9000 snow)" -ge 20 ] || fail "no snow in the Frost ($(st underworld 9000 9000 snow)%)"
  preview underworld 64 17500 0
  [ "$(st underworld 17500 0 void)" -ge 10 ] || fail "the Underworld doesn't break apart at 17500 ($(st underworld 17500 0 void)% void)"
  preview underworld 32 21000 0
  [ "$(st underworld 21000 0 void)" -ge 95 ] || fail "the Underworld goes on past 20000 ($(st underworld 21000 0 void)% void)"
  # the ground under the floor (and under the walls, the ruins, the crystals) is at most 10 blocks thick, with the
  # void below it: the plain, the maze, the Frost, the Fire (its lakes' lava stays on the ground) and the Rift
  for p in "0 0 8" "5000 0 8" "11500 0 8" "13000 0 8" "0 -14500 8" "9000 9000 8" "-9000 -9000 8" "9000 -9000 8" \
           "-9000 9000 8" "17500 0 5"; do
    read -r gx gz thick <<< "$p"
    depth=$(st underworld "$gx" "$gz" ground-depth)
    { [ "$depth" -le 10 ] && [ "$depth" -ge "$thick" ]; } \
      || fail "the Underworld's ground at $gx $gz isn't $thick to 10 blocks thick ($depth)"
    [ "$(st underworld "$gx" "$gz" lowest)" -gt -360 ] \
      || fail "the Underworld's ground at $gx $gz reaches the bottom of the world (lowest block $(st underworld "$gx" "$gz" lowest))"
  done
  # ... and its surface is where it was with the ground solid down to the bottom of the world (the numbers of 8392177;
  # the trap ravines are shallower now - the average of the plain - and the Fire's red crystals are smaller)
  for p in "11500 0 -334 -310 -246" "13000 0 -337 -313 -247" "0 -14500 -332 -314 -245" "9000 9000 -337 -324 -292" \
           "-9000 -9000 -336 -326 -297" "0 0 -368 - -307" "5000 0 -368 - -307" "17500 0 -368 - -321"; do
    read -r gx gz smin savg smax <<< "$p"
    now="$(st underworld "$gx" "$gz" min) $(st underworld "$gx" "$gz" avg) $(st underworld "$gx" "$gz" max)"
    [ "$savg" = - ] && savg=$(st underworld "$gx" "$gz" avg)
    [ "$now" = "$smin $savg $smax" ] || fail "the Underworld's surface at $gx $gz moved (min avg max: $now, was $smin $savg $smax)"
  done
  for p in "9000 -9000 3" "-9000 9000 14"; do
    read -r gx gz lava <<< "$p"
    [ "$(st underworld "$gx" "$gz" lava)" -ge $((lava - 2)) ] \
      || fail "the Fire at $gx $gz lost its lava lakes ($(st underworld "$gx" "$gz" lava)% lava, was $lava%)"
  done
  check_biome minecraft:the_nether 0 -315 0 realmshift:underworld plain_0 || fail "not the plain at 0 0"
  check_biome minecraft:the_nether 0 -60 0 '#realmshift:underworld' underworld || fail "the Underworld biome isn't there"
  check_biome minecraft:the_nether 0 64 0 '#minecraft:is_nether' nether || fail "no nether biome above the Underworld"
  cmd "execute in minecraft:the_nether if block 0 0 0 minecraft:bedrock if block 0 -60 0 minecraft:air if block 0 -200 0 minecraft:air run say BEDROCK_OK"
  wait_for 'BEDROCK_OK' 20 || fail "the nether's bedrock floor, the air below it or the Underworld's open bottom is wrong"
  # the Underworld can't be changed (all in chunk 0 0): a powered piston doesn't push, water put there by a command doesn't flow
  cmd "execute in minecraft:the_nether run forceload add 0 0"
  sleep 3
  cmd "execute in minecraft:the_nether run fill 0 -62 0 8 -58 2 minecraft:air"
  cmd "execute in minecraft:the_nether run setblock 0 -60 0 minecraft:piston[facing=east]"
  cmd "execute in minecraft:the_nether run setblock 1 -60 0 minecraft:stone"
  cmd "execute in minecraft:the_nether run setblock 0 -60 1 minecraft:redstone_block"
  cmd "execute in minecraft:the_nether run setblock 6 -60 0 minecraft:water"
  # (and the same up in the nether, where both work: the test itself works)
  cmd "execute in minecraft:the_nether run fill 0 98 0 8 102 2 minecraft:air"
  cmd "execute in minecraft:the_nether run setblock 0 100 0 minecraft:piston[facing=east]"
  cmd "execute in minecraft:the_nether run setblock 1 100 0 minecraft:stone"
  cmd "execute in minecraft:the_nether run setblock 0 100 1 minecraft:redstone_block"
  cmd "execute in minecraft:the_nether run setblock 6 100 0 minecraft:water"
  sleep 4
  cmd "execute in minecraft:the_nether if block 1 -60 0 minecraft:stone if block 2 -60 0 minecraft:air if block 0 -60 0 minecraft:piston[extended=false] run say PISTON_LOCKED"
  cmd "execute in minecraft:the_nether if block 6 -61 0 minecraft:air if block 7 -60 0 minecraft:air if block 5 -60 0 minecraft:air run say WATER_LOCKED"
  cmd "execute in minecraft:the_nether if block 2 100 0 minecraft:stone if block 0 100 0 minecraft:piston[extended=true] run say PISTON_WORKS"
  cmd "execute in minecraft:the_nether if block 6 99 0 minecraft:water run say WATER_WORKS"
  wait_for 'PISTON_LOCKED' 20 || fail "a piston pushed blocks in the Underworld"
  wait_for 'WATER_LOCKED' 20 || fail "water flowed in the Underworld"
  wait_for 'PISTON_WORKS' 20 || fail "the piston test is broken: a piston didn't push in the nether above the Underworld"
  wait_for 'WATER_WORKS' 20 || fail "the water test is broken: water didn't flow in the nether above the Underworld"
  cmd "execute in minecraft:the_nether run forceload remove 0 0"
  if grep -q "Tried to load a.*block entity" "$LOG"; then fail "features placed block entities outside the world"; fi

  grep -q '\[Realmshift\] SMP rules on: 2 lives, ban 48 h, mob caps 5/2, no vaults, chat within 52 blocks, deaths nearby only, hidden advancements, no private messages' "$LOG" || fail "the SMP rules aren't on"
  fi
fi
stop_server
fi

for f in "$EXISTING/console.log" "$LOG"; do
  [ -f "$f" ] || continue
  if grep -nE 'at .*cz\.realmshift\.' "$f"; then
    fail "An exception went through Realmshift's code"
  fi
  if grep -nE '(WARN|ERROR)\]: \[Realmshift\]' "$f"; then
    fail "Realmshift logged warnings or errors"
  fi
  if grep -n "unsafe terrain read.*realmshift" "$f" | head -3; then
    fail "A Realmshift feature reads terrain outside its chunk (Paper logs it as an error)"
  fi
  if grep -niE 'Errors in currently selected datapacks|Failed to (load|parse).*realmshift|realmshift.*(Failed to|No key|Unknown registry|missing)' "$f"; then
    fail "The datapack has errors"
  fi
done

cp "$DIR"/plugins/Realmshift/previews/*.png "$OUT/" 2>/dev/null || true
[ -f "$LOG" ] && cp "$LOG" "$OUT/console-$PART.log"

echo "----- how long the previews took (generating their chunks and drawing them) -----"
cat "$ROOT/times" 2>/dev/null || true
for f in "$EXISTING/console.log" "$LOG"; do
  if [ -f "$f" ]; then grep -oE 'Preview of [a-z]+( at -?[0-9]+ -?[0-9]+)? written: .*' "$f" || true; fi
done
echo "----- Realmshift lines -----"
[ -f "$LOG" ] && { grep -n 'Realmshift\|realmshift' "$LOG" | head -80 || true; }
[ -f "$ROOT/failed" ] && FAILED=1
if [ "$FAILED" -ne 0 ]; then
  echo "----- full console (last 300 lines) -----"
  [ -f "$LOG" ] && tail -300 "$LOG"
  exit 1
fi
echo "Smoke test passed."
