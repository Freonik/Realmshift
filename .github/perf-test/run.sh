#!/usr/bin/env bash
# The performance test (CI only, see perf.js): prepares three Paper servers - plain vanilla, vanilla Amplified, and
# Realmshift with the AI plugin (its latest public release) - each with the PerfHelper probe plugin (built from
# .github/perf-test/helper) and ViaVersion + ViaBackwards (so the mineflayer client, which speaks an older protocol,
# can join), then runs perf.js, which drives them one after another.
#
# Run from the repository root with target/Realmshift.jar and .github/perf-test/helper/target/PerfHelper.jar built.
set -euo pipefail

MC_VERSION="${MC_VERSION:-26.3}"
HERE="$(cd "$(dirname "$0")" && pwd)"
OUT="$PWD/target/perf"
AI_JAR_URL="${AI_JAR_URL:-https://github.com/Freonik/AI/releases/latest/download/AI.jar}"
rm -rf "$OUT"
mkdir -p "$OUT/cache"

URL=$(curl -fsSL "https://fill.papermc.io/v3/projects/paper/versions/$MC_VERSION/builds/latest" \
        | jq -r '.downloads."server:default".url // empty')
[ -n "$URL" ] || { echo "::error::No Paper build found for $MC_VERSION"; exit 1; }
curl -fsSL -o "$OUT/cache/paper.jar" "$URL"
echo "Paper: $URL"
curl -fsSL -o "$OUT/cache/AI.jar" "$AI_JAR_URL"
echo "AI: $AI_JAR_URL ($(stat -c %s "$OUT/cache/AI.jar") bytes)"

# The newest ViaVersion / ViaBackwards build that declares support for $MC_VERSION (as .github/player-test/run.sh)
via() {
  local project="$1" out="$OUT/cache/$1.jar" name url
  name=$(curl -fsSL "https://hangar.papermc.io/api/v1/projects/$project/versions?limit=25&offset=0" \
    | jq -r --arg v "$MC_VERSION" '[.result[] | select((.platformDependencies.PAPER // []) | map(tostring) | join(",")
        | test("(^|[^0-9.])" + ($v | gsub("\\."; "\\.")) + "($|[^0-9])"))][0].name // empty' || true)
  if [ -n "$name" ]; then
    url="https://hangar.papermc.io/api/v1/projects/$project/versions/$(jq -rn --arg n "$name" '$n|@uri')/PAPER/download"
    if curl -fsSL -o "$out" "$url"; then
      echo "$project: Hangar $name"
      return 0
    fi
  fi
  for job in "$project-DEV" "$project"; do
    local base="https://ci.viaversion.com/job/$job/lastSuccessfulBuild"
    local art
    art=$(curl -fsSL "$base/api/json" | jq -r '[.artifacts[].relativePath | select(test("\\.jar$")
        and (test("sources|javadoc") | not))][0] // empty' || true)
    if [ -n "$art" ] && curl -fsSL -o "$out" "$base/artifact/$art"; then
      echo "$project: Jenkins $job $art"
      return 0
    fi
  done
  echo "::error::No $project build for $MC_VERSION found (Hangar, Jenkins)"
  return 1
}
via ViaVersion
via ViaBackwards

server() {   # server <name> <level-type> <plugin jars...>
  local dir="$OUT/$1" type="$2"
  shift 2
  mkdir -p "$dir/plugins"
  cp "$OUT/cache/paper.jar" "$dir/"
  cp "$OUT/cache/ViaVersion.jar" "$OUT/cache/ViaBackwards.jar" "$PWD/.github/perf-test/helper/target/PerfHelper.jar" "$@" "$dir/plugins/"
  echo "eula=true" > "$dir/eula.txt"
  cat > "$dir/server.properties" <<P
view-distance=8
simulation-distance=6
spawn-protection=0
online-mode=false
enforce-secure-profile=false
server-port=25599
level-seed=20261129
level-type=$type
difficulty=normal
white-list=false
enforce-whitelist=false
P
}
server vanilla minecraft\\:normal
server amplified minecraft\\:amplified
server realmshift minecraft\\:normal "$PWD/target/Realmshift.jar" "$OUT/cache/AI.jar"
server realmshift-noai minecraft\\:normal "$PWD/target/Realmshift.jar"

cd "$HERE/../player-test"
npm ci --no-audit --no-fund --loglevel=error
cd "$HERE"
OUT="$OUT" NODE_PATH="$HERE/../player-test/node_modules" node perf.js
