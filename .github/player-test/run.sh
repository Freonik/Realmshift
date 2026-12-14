#!/usr/bin/env bash
# Sets up a real Paper server (a normal world with the Realmshift datapack, offline mode) with the freshly built
# Realmshift.jar plus ViaVersion and ViaBackwards (test server only: they let the mineflayer clients, which speak an
# older protocol, join 26.3), then hands over to harness.js, which starts the server, connects scripted players and
# plays the scenarios against the server rules.
#
# Run from the repository root with target/Realmshift.jar built.
set -euo pipefail

MC_VERSION="${MC_VERSION:-26.3}"
HERE="$(cd "$(dirname "$0")" && pwd)"
JAR="$PWD/target/Realmshift.jar"
ROOT="$PWD/target/player-test"
rm -rf "$ROOT"
mkdir -p "$ROOT/plugins"
cp "$JAR" "$ROOT/plugins/"

URL=$(curl -fsSL "https://fill.papermc.io/v3/projects/paper/versions/$MC_VERSION/builds/latest" \
        | jq -r '.downloads."server:default".url // empty')
[ -n "$URL" ] || { echo "::error::No Paper build found for $MC_VERSION"; exit 1; }
curl -fsSL -o "$ROOT/paper.jar" "$URL"
echo "Paper: $URL"

# The newest ViaVersion / ViaBackwards build that declares support for $MC_VERSION: Hangar (releases and snapshots)
# first, then the ViaVersion Jenkins dev builds, which run ahead of Hangar for new Minecraft versions.
via() {
  local project="$1" out="$ROOT/plugins/$1.jar" name url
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

# The plugin writes its default config on the first start; the harness reads the rules it tests from there.
cd "$ROOT"
echo "eula=true" > eula.txt
cat > server.properties <<'P'
view-distance=4
simulation-distance=4
spawn-protection=0
online-mode=false
enforce-secure-profile=false
server-port=25599
level-seed=20261129
difficulty=normal
white-list=false
enforce-whitelist=false
P

cd "$HERE"
npm ci --no-audit --no-fund --loglevel=error
ROOT="$ROOT" node harness.js
