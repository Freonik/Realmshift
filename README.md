# Realmshift

A Paper plugin (26.2 and 26.3) that adds six realms to a server, each one a dimension of its own. Players don't need to install anything.

| Realm | What it is |
|---|---|
| **The Farlands** | Zones that get stranger the further you go (on 26.2 they are big regions instead of rings): the classic walls (to 1500 blocks from the centre), then Spikes, floating cherry islands, Sand Farlands, Chunks, Decay, the Furtherlands and the Void (from 7500) |
| **The Great Sea** | An endless ocean with islands and archipelagos, deep oceans, monuments and shipwrecks |
| **The Amplified** | Mountains up to the build limit and deep valleys |
| **The Mist** | Frozen land under a fog so thick you see 36 blocks, with snowy biomes only, and it always snows |
| **The Underworld** | Huge deepslate caverns under a bedrock roof, with lava seas, sculk and no daylight |
| **The Spokelands** | Bands from the centre: the Flowery Plains, the Red Plains (crimson nylium), the Wavy Lands (stacked grass waves), the Midnight Forest and the Fabric (where the light dies), the Rainbow Forest and the Ravager Desert |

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
