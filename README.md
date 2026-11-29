# Realmshift

A Paper plugin (26.2 and 26.3) that adds five realms to a server, each one a dimension of its own. Players don't need to install anything.

| Realm | What it is |
|---|---|
| **The Farlands** | The classic walls around the centre, then the lands behind them: the Flowery Plains, the Red Plains, the Wavy Lands, the Midnight Forest, the Rainbow Forest, the Ravager Desert, then the Far Lands breaking apart: Spikes, Floating islands, Sand, Chunks, the Fabric, Decay, the Furtherlands and the Void. Neighbouring zones blend over about 50 blocks. On 26.3 the zones are rings around the centre (each 700 blocks wide after the first 1500), on 26.2 big regions in the same order; players always arrive in the classic Far Lands |
| **The Great Sea** | An endless ocean with islands and archipelagos, deep oceans, monuments and shipwrecks |
| **The Amplified** | Mountains up to the build limit and deep valleys |
| **The Mist** | Frozen land under a fog so thick you see 36 blocks, with snowy biomes only, and it always snows |
| **The Underworld** | Huge deepslate caverns under a bedrock roof, with lava seas, sculk and no daylight |

## Installing

Put `Realmshift.jar` into `plugins/` and restart. The realms are generated the first time someone goes there, and the main world stays as it is.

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
| `/realmshift reload` | admin | Reloads the config |

Realm names, messages, the cooldown and which realms are open are set in `config.yml`.

## License

All rights reserved.
