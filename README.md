# Realmshift

A Paper 26.3 plugin that adds five realms to a server, each one a dimension of its own. Players don't need to install anything.

| Realm | What it is |
|---|---|
| **The Farlands** | The classic walls around the centre, then the lands behind them: the Flowery Plains, the Red Plains, the Wavy Lands, the Midnight Forest, the Rainbow Forest, the Ravager Desert, then the Far Lands breaking apart: Spikes, Floating islands, Sand, Chunks, the Fabric, Decay, the Furtherlands and the Void. Neighbouring zones blend over about 50 blocks. The zones are rings around the centre: the classic walls up to 1500 blocks, then 700 blocks each, the Void from 10 600 |
| **The Great Sea** | An endless ocean with islands and archipelagos, deep oceans, monuments and shipwrecks |
| **The Amplified** | Mountains up to the build limit and deep valleys |
| **The Mist** | Frozen land under a fog so thick you see 36 blocks, with snowy biomes only, and it always snows |
| **The Underworld** | Huge deepslate caverns under a bedrock roof, with lava seas, sculk and no daylight |

## Installing

Put `Realmshift.jar` into `plugins/` and restart. The realms are generated the first time someone goes there, and the main world stays as it is.

## Server rules (Unstable SMP style)

Set in the `smp` section of `config.yml`:

- **Lives:** every death costs a life (2 by default, so the first death is free). Losing the last one bans you for 48 hours, and after the ban you come back with full lives.
- **Deaths are heard:** players within 52 blocks hear the wither when someone dies, and a harmless lightning flash marks the spot.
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

| Command | Who | What it does |
|---|---|---|
| `/realm` or `/realm list` | everyone | Lists the realms |
| `/realm <realm>` | everyone | Travels to a realm |
| `/realm back` | everyone | Returns you to where you were before |
| `/realmshift setspawn <realm>` | admin | Sets the arrival point to where you stand |
| `/realmshift resetspawn <realm>` | admin | Forgets the arrival point; the next trip finds a new one |
| `/realmshift arrival <realm>` | admin | Shows (or finds) the arrival point |
| `/realmshift send <player> <realm>` | admin | Sends a player to a realm |
| `/realmshift preview <realm> [radius] [x z]` | admin | Renders a map and a side cut of the realm (around x z) into `plugins/Realmshift/previews/` |
| `/realmshift lives <player> [n]` | admin | Shows or sets a player's lives |
| `/realmshift unban <player>` | admin | Lifts a death ban and gives full lives back |
| `/realmshift reload` | admin | Reloads the config |

Realm names, messages, the cooldown and which realms are open are set in `config.yml`.

## License

All rights reserved.
