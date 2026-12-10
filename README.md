[![AGPL-3.0 License][license-shield]][license-url]

# War of the Gods: 2009scape server

War of the Gods is a real-time strategy game built on top of the [2009scape](https://gitlab.com/2009scape/2009scape)
server. Teams fight for Saradomin or Zamorak on a freshly generated map: workers gather wood, gold and food and raise
buildings, buildings train an army, and the last team with a town center wins. You play it from a free RTS camera
in the matching client, [warofthegods-2009scape-client](https://github.com/carlrune20/warofthegods-2009scape-client),
and you can still walk around as your own hero and fight alongside your units.

**This is not 2009scape.** It is an independent fork and is not affiliated with or supported by the 2009scape team.
Please don't take bug reports or questions about War of the Gods to the 2009scape GitLab, Discord or forums.

## Credits

- **2009scape team**: the base server (everything outside `Server/src/main/rts/` and the small hooks into it) is the
  work of the [2009scape](https://gitlab.com/2009scape/2009scape) developers and contributors, who spent years
  building a faithful open source 530 server. War of the Gods would not exist without it. Thank you.
- **Cache**: the game cache is the one 2009scape distributes, fetched from their GitLab LFS store (see
  [Cache](#cache)).
- **All new code in this fork was written by AI.** Every addition on top of 2009scape (the RTS game, map
  generation, economy, buildings, units, the computer opponent, the RTS network protocol, testing cheats and these
  docs) was written by Claude, Anthropic's AI model, directed by the project owner.

RuneScape is a trademark of Jagex Ltd. This project is a non-commercial fan project and is not affiliated with Jagex.

## Features

- **Generated maps.** Forest maps in the style of the woods west of Lumbridge, on natural rolling hills, with trees,
  mines, wandering animals and a blocked tree line at the edge (`/genmap [seed] [size]`, up to 512x512 tiles). Maps
  are encoded in the 530 map format and streamed to the client, so server clipping matches what the client draws.
- **Teams and gods.** Saradomin against Zamorak, each starting with a town center, workers and four corner towers.
  A team nobody joins is played by the computer, so one person can play a whole game.
- **Economy.** Workers chop trees, mine rocks, hunt and carve animals and work farms, carrying loads back to a town
  center or storehouse. Trees and rocks hold a fixed amount and are gone for good when empty. Players can gather
  with the normal Woodcutting and Mining skills and sell logs and ores at the sell chest.
- **Ages.** Advance from Age I to Age III at the town center. Buildings change look with each age.
- **Buildings.** Town center, house, barracks, archery range, wizard tower, fortress, tower, storehouse, farm and
  walls. Buildings are composed from real RuneScape scenery, rise through build stages, show damage (falling roofs,
  rubble, fires), collapse into ruins, can be rotated before placing and repaired by workers. Walls are placed
  point to point.
- **Units.** Workers, warriors, archers, mages and knights, each a god-specific NPC, with a melee, ranged and magic
  combat triangle and far less random damage than RuneScape combat. Towers and the fortress shoot arrows.
- **Orders.** Move, attack-move, attack, build, gather, repair, rally points and research, sent from the client's
  RTS view or typed as `/rts` commands.
- **RTS view support.** NPC updates follow the client's RTS camera instead of the hero, with a wider view and more
  NPCs per update than the 530 protocol allows.
- **Testing helpers.** A 10,000-slot bank, `/bank` to fill it with every item, every quest counted as completed,
  and setting skill levels from the skills tab.

The full design notes, unit and building tables, commands and protocol details are in [RTS.md](RTS.md).

## Quick start

Requirements: JDK 11 (the Docker image uses OpenJDK 11), and the matching War of the Gods client.

1. Get the cache (see [Cache](#cache)).
2. Build and start the server:

   ```bash
   cd Server
   ./mvnw -DskipTests package
   java -jar target/server-1.0.0-jar-with-dependencies.jar
   ```

   No database is needed with the default `Server/worldprops/default.conf`.
3. In the client repository, run `./gradlew run`. Its `client/config.json` points at `127.0.0.1`.
4. Log in with any name and password (new accounts skip Tutorial Island), then:
   - `/rts quickgame` starts Saradomin against Zamorak straight away. Press **V** for the RTS view and **B** for the
     game menu.
   - `/genmap` generates a map to walk around on without starting a game.
   - `/rts help` lists every RTS command.

Server and client change the network protocol together (generated map packets, the wider NPC update, RTS orders and
state), so always run matching versions of both repositories.

### Cache

The Jagex cache (`Server/data/cache`) is not stored in this repository's Git history. It is a Git LFS object served
from the upstream 2009scape GitLab project (`.lfsconfig` points there). After cloning, either:

- run `git lfs pull`,
- run `java scripts/FetchCache.java` from the repository root, which downloads any missing cache file, or
- copy `Server/data/cache` from an upstream 2009scape checkout.

If the server starts without a real cache, it stops with a message saying so.

### Run scripts

On Linux and macOS, `./run` builds and starts the server (`./run -h` lists its options). On Windows, use
`run-server.bat`. If you build without these scripts or an IDE, run `mvn clean` first.

### Docker

With [Docker Engine](https://docs.docker.com/engine/install/) and the
[Docker Compose](https://docs.docker.com/compose/install/) plugin installed, from the repository root:

```bash
cp mysql.env.example mysql.env          # edit as needed
mkdir config
cp Server/worldprops/default.conf config/default.conf   # edit as needed
docker compose up --build
```

The container fetches any missing cache files on start, so you don't need git-lfs. The first build takes a while.
Follow the logs with `docker compose logs -f`, apply config changes with `docker compose restart server`, and stop
everything with `docker compose down`. Database files, build cache and config are kept on the host.

### Browser WebSocket transport

The upstream WebSocket listener is still available. Enable it in `Server/worldprops/default.conf`:

```properties
websocket_enabled = true
websocket_port = 0
```

With `websocket_port = 0` the listener uses `53594 + world_id` (53595 for world 1). Both `ws://` and `wss://` work;
for WSS point the server at a PKCS12 keystore:

```properties
websocket_tls_enabled = true
websocket_tls_keystore_path = "certs/dev-wss.p12"
websocket_tls_keystore_password = "<keystore-password>"
```

Leave the password blank for a keystore exported with an empty password.

## Code layout

War of the Gods code lives in its own package, `Server/src/main/rts/`, so merging upstream 2009scape changes stays
easy:

- `rts/map/`: map generation, hills, the 530 map file encoder and streaming to the client.
- `rts/game/`: teams, units, buildings and their looks, economy, the computer opponent (`RtsAi`) and the client
  protocol (`RtsNet`).
- `rts/view/`: NPC updates centred on the RTS camera.
- `rts/cheats/`, `RtsBank.kt`, `RtsAccounts.kt`: testing helpers.

Tests for the game loop are in `Server/src/test/kotlin/rts/`.

## License

This project is licensed under the GNU Affero General Public License v3.0, the same license as 2009scape (see
[LICENSE](LICENSE)). As the AGPL requires, the full source of this modified server, including every War of the Gods
change, is available in this repository, and anyone running a modified copy for others to play must offer its
source to them too. The 2009scape code keeps its original copyright and license.

[license-shield]: https://img.shields.io/badge/license-AGPL--3.0-informational
[license-url]: https://www.gnu.org/licenses/agpl-3.0.en.html
