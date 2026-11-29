# Realmshift

A Paper 26.3 plugin that adds five realms to a server, each one a dimension of its own. Players don't need to install anything.

| Realm | What it is |
|---|---|
| **The Farlands** | The overworld with colossal winding walls and towers rising from the ground to y 300, cut through by horizontal gaps |
| **The Great Sea** | An endless ocean with islands and archipelagos, deep oceans, monuments and shipwrecks |
| **The Amplified** | Mountains up to the build limit and deep valleys |
| **The Mist** | Grey land under a thick fog, with pale oaks, creaking hearts and silence |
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
| `/realmshift preview <realm> [radius]` | admin | Renders a map and a side cut of the realm into `plugins/Realmshift/previews/` |
| `/realmshift reload` | admin | Reloads the config |

Realm names, messages, the cooldown and which realms are open are set in `config.yml`.

## License

All rights reserved.
