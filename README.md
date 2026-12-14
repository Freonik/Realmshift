# Realmshift

A Paper 26.3 plugin that changes the normal worlds of a server. Players don't need to install anything.

## The overworld corrupts

From the spawn outwards, in every direction. Up to the Mist and the Great Sea the rings are circles (distance from 0 0); from the Far Lands on they are squares with straight walls, like the original Far Lands (the bigger of |x| and |z| counts, so in the corners they lie further out):

| From | To | |
|---|---|---|
| 0 | 10 000 | the normal world |
| 10 000 | 15 000 | **The Amplified**: mountains up to the build limit and deep valleys |
| 15 000 | 17 000 | the normal world |
| 17 000 | 22 000 | north half (z < 0): **The Mist**, frozen land under a thick white fog, and it always snows; south half (z > 0): **The Great Sea**, an ocean about 90 blocks deep; only along the middle of the ring, far apart, a small round island of sand and a bit of grass, rarely with a tree |
| 22 000 | 27 000 | the normal world |
| 27 000 | 37 000 | **The Far Lands**: the iconic wall, rising sheer right at the border: from the bottom of the world to the top, full of holes and ledges; no water, lava, ores, plants, trees or structures |
| 37 000 | 42 000 | **The Flowery Plains** |
| 42 000 | 44 000 | Far Lands |
| 44 000 | 49 000 | **The Red Plains**: bright red grass under a forest of tall white trees |
| 49 000 | 51 000 | Far Lands |
| 51 000 | 56 000 | **The Wavy Lands**: waves of grass and dirt from the top of the world down to the void |
| 56 000 | 58 000 | Far Lands |
| 58 000 | 63 000 | **The Midnight Forest**: a black fog, you see only a few blocks |
| 63 000 | 65 000 | Far Lands |
| 65 000 | 70 000 | **The Rainbow Forest** |
| 70 000 | 72 000 | Far Lands |
| 72 000 | 77 000 | **The Ravager Desert**: big trees, and ravagers |
| 77 000 | 79 000 | Far Lands |
| 79 000 | 84 000 | **The Spikes**: thin stone spikes up to the top of the world, snow |
| 84 000 | 86 000 | Far Lands |
| 86 000 | 91 000 | **The Floating islands**: from the top of the world down to the void, carrying every vanilla land biome (no oceans, no water or lava) |
| 91 000 | 93 000 | Far Lands |
| 93 000 | 98 000 | **The Sand Far Lands** |
| 98 000 | 100 000 | Far Lands |
| 100 000 | 105 000 | **The Chunks**: whole chunks missing, down to the void |
| 105 000 | 107 000 | Far Lands |
| 107 000 | 112 000 | **The Fabric**: a black fog, you see only a few blocks |
| 112 000 | 122 000 | **The Decay**: like the Unstable SMP's - the Far Lands' bare stone wall, the same chunk after chunk along the way out, falling apart block by block: ever more blocks gone, until single blocks hang over a shallow sea (4 blocks, among the bedrock at the bottom of the world) in its outer part (bare stone; in every third row a dungeon with a spawner and chests, in one row in 500 a huge old tree on top - both repeating along their row) |
| 122 000 | 127 000 | **The Furtherlands**: like the Unstable SMP's - a broken landscape of separate columns of land rising from a much lower floor (about y 5) up to y 80-300, with steep islands floating between them |
| 127 000 | | **The Void**: forever; in about one chunk in 50 a small floating island with a tree |

Neighbouring rings blend into each other over about 50 blocks, along borders that wobble; from the end of the Far Lands on every ring is cut off sheer, straight down. From the Far Lands outwards there are no animals at all; everywhere else new chunks come with a tenth of the usual herds. Past the first Far Lands (37 000) and in the Underworld firework rockets no longer boost an elytra. In the Far Lands (and everything past them) and in the Underworld the F3 screen shows no coordinates.

## The Underworld

Below the nether's bedrock floor the nether now goes on down to y -368: the Underworld. Under the bedrock there are about 325 blocks of open air down to a floor mostly of mud (with deepslate, tuff, packed mud and patches of soul soil) with gentle hills, under a dark teal fog, cut by ravines: some are traps, some go down into the void (there is no bedrock at the bottom). From 0 0 outwards: the plain; a ring of maze (11 000 – 12 000) with walls 75 blocks high; the Frost (snow, boulders, spruces and powder snow that leads into the void) and the Fire (lava lakes, volcanoes, red crystals) in alternating quadrants (12 000 – 14 000), with strips of maze between them along the axes; another ring of maze (14 000 – 15 000); then the ground breaks apart: cracks lit with magenta and blue glass over veins of froglights open up, the pieces float apart as ever thinner slabs and the fog turns from violet to red, and from 20 000 there is only the void. The Frost and the Fire are walled in: the maze is the only way to them. Here and there green crystals grow; very rarely there is a ruin (35 built ones: small ones, camps, walls and bigger ruins, turned any way). Its blocks can't be broken or placed and nothing spawns there.

## Installing

Put `Realmshift.jar` into `plugins/` and restart. The plugin brings the terrain itself (a datapack it turns on).

Only land that hasn't been generated yet gets the new terrain: chunks that already exist stay as they are. In an existing nether there is no Underworld under the chunks that were already explored.

## Server rules (Unstable SMP style)

Set in the `smp` section of `config.yml`:

- **Lives:** every death costs a life (2 by default, so the first death is free). Losing the last one bans you for 48 hours, and after the ban you come back with full lives.
- **Deaths are heard:** players within 52 blocks hear the wither when someone dies.
- **Few mobs:** mob caps of 5 monsters and 2 animals per player (vanilla: 70 and 10).
- **No vaults:** trial chambers lose their vaults when their chunks load.
- **Proximity chat:** only players within 52 blocks in the same world read what you write (`realmshift.chat.spy` reads everything). Death messages reach only that far too. "Joined / left the game" reaches only players within 224 blocks (14 chunks, the view distance) of where it happened.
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
| `/realmshift mobs` | The world's mob caps, the monsters and animals within 64 blocks, and how many natural spawns the area limit let through / stopped |
| `/realmshift goto <ring>` | Takes you into a ring (east of 0 0) |
| `/realmshift preview <overworld\|nether\|underworld> [radius] [x z]` | Renders a map and a side cut (around x z) into `plugins/Realmshift/previews/` |
| `/realmshift lives <player> [n]` | Shows or sets a player's lives |
| `/realmshift unban <player>` | Lifts a death ban and gives full lives back |
| `/realmshift reload` | Reloads the config |

All of them are for admins (`realmshift.admin`). `realmshift.underworld.bypass` lets someone build in the Underworld (nobody has it by default). Messages and rules are set in `config.yml`.

## License

All rights reserved.
