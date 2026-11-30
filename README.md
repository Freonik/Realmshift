# Realmshift

A Paper 26.3 plugin that changes the normal worlds of a server. Players don't need to install anything.

## The overworld corrupts

Up to 75 000 blocks from 0 0 the overworld is vanilla. Behind that it corrupts, ring after ring, in every direction:

| From | Ring |
|---|---|
| 75 000 | **The Amplified**: mountains up to the build limit and deep valleys |
| 76 000 | **The Mist**: frozen land under a fog so thick you see 36 blocks, and it always snows |
| 77 000 | **The Great Sea**: an ocean about 90 blocks deep, with only small sandy islands |
| 78 000 | **The Far Lands**: the classic walls and towers |
| 79 500 | **The Flowery Plains** |
| 80 500 | **The Red Plains** |
| 81 500 | **The Wavy Lands** |
| 82 500 | **The Midnight Forest** |
| 83 500 | **The Rainbow Forest** |
| 84 500 | **The Ravager Desert** |
| 85 500 | **The Spikes** |
| 86 500 | **The Floating islands** |
| 87 500 | **The Sand Far Lands** |
| 88 500 | **The Chunks** |
| 89 500 | **The Fabric** |
| 90 500 | **The Decay** |
| 91 500 | **The Furtherlands** |
| 92 500 | **The Void**, forever |

Neighbouring rings blend into each other over about 50 blocks. From the Far Lands outwards no animals spawn.

## The Underworld

Below the nether's bedrock floor the nether now goes on down to y -128: the Underworld. Under the bedrock there are about 100 blocks of open air down to a floor of soul sand and soul soil with gentle hills, like plains, cut by ravines: some are traps, some go down into the void (there is no bedrock at the bottom). A maze with walls 50 blocks high leads into the Frost (snow, boulders, spruces and powder snow that leads into the void) and into the Fire (lava lakes and volcanoes, red crystals). In places the Underworld breaks apart: first holes, then floating pieces, then only the void. Its blocks can't be broken or placed and nothing spawns there.

## Installing

Put `Realmshift.jar` into `plugins/` and restart. The plugin brings the terrain itself (a datapack it turns on).

Only land that hasn't been generated yet gets the new terrain: chunks that already exist stay as they are. In an existing nether there is no Underworld under the chunks that were already explored.

## Server rules (Unstable SMP style)

Set in the `smp` section of `config.yml`:

- **Lives:** every death costs a life (2 by default, so the first death is free). Losing the last one bans you for 48 hours, and after the ban you come back with full lives.
- **Deaths are heard:** players within 52 blocks hear the wither when someone dies.
- **Few mobs:** mob caps of 5 monsters and 2 animals per player (vanilla: 70 and 10).
- **No vaults:** trial chambers lose their vaults when their chunks load.
- **Proximity chat:** only players within 52 blocks in the same world read what you write (`realmshift.chat.spy` reads everything). Death messages reach only that far too.
- **Hidden advancements:** nobody is told what others achieved.
- **No private messages:** `/msg`, `/tell` and `/w` (also as `minecraft:...`) are blocked; operators can still use them.

### Faster orbital TNT cannons

These are server settings, not part of the plugin:

- `spigot.yml` → `world-settings.default.max-tnt-per-tick: 1000` (default 100; more primed TNT per tick is delayed)
- `config/paper-world-defaults.yml` → `environment.optimize-explosions: true`
- `config/paper-global.yml` → `unsupported-settings.allow-piston-duplication: true` (TNT dupers in cannons only work with this)

## Commands

| Command | What it does |
|---|---|
| `/realmshift zone` | Which ring you are in |
| `/realmshift goto <ring>` | Takes you into a ring (east of 0 0) |
| `/realmshift preview <overworld\|nether\|underworld> [radius] [x z]` | Renders a map and a side cut (around x z) into `plugins/Realmshift/previews/` |
| `/realmshift lives <player> [n]` | Shows or sets a player's lives |
| `/realmshift unban <player>` | Lifts a death ban and gives full lives back |
| `/realmshift reload` | Reloads the config |

All of them are for admins (`realmshift.admin`). `realmshift.underworld.bypass` lets someone build in the Underworld (nobody has it by default). Messages and rules are set in `config.yml`.

## License

All rights reserved.
