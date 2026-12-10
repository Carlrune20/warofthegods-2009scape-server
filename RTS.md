# War of the Gods (RTS) fork of 2009scape

This repository is a fork of [2009scape](https://gitlab.com/2009scape/2009scape) (AGPL-3.0, see `LICENSE`).
RTS code lives in its own package, `Server/src/main/rts/`, so upstream merges stay easy.
The matching client is the `warofthegods-2009scape-client` fork of rt4-client.

## Cache

The Jagex cache (`Server/data/cache`) is not stored in this repository's Git history: it is a Git LFS
object served from the upstream GitLab project (`.lfsconfig` points there). After cloning run
`git lfs pull`, or copy `Server/data/cache` from an upstream 2009scape checkout.

With Docker you don't need git-lfs: on start the container runs `scripts/FetchCache.java`, which downloads any
cache file that is missing or only an LFS placeholder (checked against `scripts/cache-manifest.txt`) into the
mounted `Server/data/cache`. Run it by hand with `java scripts/FetchCache.java` from the repository root.
If the server starts without a real cache, it stops with a message saying so.

## Generated maps (prototype)

- `/genmap [seed] [size]` generates a water-free forest map in the style of the woods west of Lumbridge, on natural rolling hills
  (default 512x512 tiles, i.e. 8x8 regions; `size` is rounded to whole 64-tile regions, 64 to 512), with goblins,
  spiders and the odd mugger, streams it to your client and teleports you to the middle. The edge is a blocked
  tree line. Generating a new map removes the previous map's NPCs.
- `/genisland [seed]` is the first prototype: one 64x64 island region.

## Bank and quests

- The bank holds 10,000 slots (`rts.RtsBank.SIZE`, was 496). The client fork has the same number in its own
  `rts.RtsBank` and patches the bank inventory size and the bank scripts to it, so **server and client must be
  updated together**. A bank tab can show at most 1,023 items (the client keeps tab sizes in 10-bit varbits);
  the main tab has no limit. Large bank updates are split over several container packets.
- Every quest counts as completed (`rts.RtsAccounts.NO_QUEST_REQUIREMENTS`): quest requirement checks always
  pass, so Chivalry and Piety only need their Prayer and Defence levels, and on login every implemented quest is
  marked complete (new and existing accounts). Quest rewards (items, XP) are not handed out.

## Testing cheats

- `/bank` fills your bank with every item at 2,147,483,647 each (it **replaces** your bank), all on one page and
  sorted into tabs: weapons, armour, shields/capes/jewellery/gloves/boots, runes and ammo, potions, food, tools and
  skilling resources, with everything else in the main tab. `/bank rune` fills it with every item whose name
  contains "rune" instead.
- Right-click a skill in the skills tab and choose **Change** to type a new level (1-99); XP is set to match.
  The option is added by the client fork (`rts.ClientCheats`).

How it works:

- `rts.map.RegionGenerator` builds terrain (heights, underlays/overlays from existing cache floors, blocked water)
  and scenery (trees, rocks, flowers) and `rts.map.MapFileEncoder` encodes them in the 530 map file format
  (the same `m`/`l` files the cache holds).
- `rts.map.GeneratedMaps` registers the region at a free region id in an empty part of the world.
  `core.game.world.map.Region.load` uses those bytes instead of the cache, so server clipping comes from the
  same files the client renders.
- The files are sent to the client with server packet **250** (var-short, chunked, unencrypted). The client
  (`rts.GeneratedMaps` in the client fork) keeps them and `LoginManager.rebuildMap` uses them instead of a JS5
  fetch for that region. We did not reuse JS5 for this, because the client checks every JS5 group against the
  CRC table it downloaded at startup, so changed bytes under an existing group would be rejected.

Packet 250 layout: `u8 action` (0 = data, 1 = clear all, 2 = gzip-compressed data). Data: `u16 regionId, u8 file (0 terrain, 1 locs),
i32 totalLength, i32 offset, u16 chunkLength, bytes[chunkLength]`.

Known limits of the prototype:

- Region ids are never reused within a server run (old clipping would linger). Each map takes its regions plus a
  one-region margin from the empty western part of the world, so a server run fits roughly a dozen 512x512 maps;
  restart the server to reset.
- All regions are sent up front (about 0.2-0.3 MB compressed for 512x512), before the teleport.

## Playing a game (first loop)

Two teams, **Saradomin** against **Zamorak**, each starting with a town center and 3 workers in a levelled clearing
on a generated forest map (256x256 by default). Workers build, buildings train units, units move and fight, and a
team that loses its last town center has 2 minutes to raise a new one (at once if it has no workers left). The last
team standing wins. A team nobody joins is played by the computer, so one person can play the whole loop.

Games start with 200 food, 200 wood and 100 gold, and everything costs resources (`/rts deathmatch on` makes
everything free for testing). Until the client's team menu (B) and RTS orders exist, the game can also be set up and
played with `/rts` commands (`/rts help` lists them):

- `/rts quickgame [size] [seed]`: Saradomin vs Zamorak straight away. Or `/rts newgame`, `/rts join <team>`,
  `/rts team add|remove|god|ai ...`, `/rts set size|seed|cap <n>`, then `/rts start`. `/rts end` ends the game.
- `/rts build <town center|house|barracks|archery range|wizard tower|fortress|tower|storehouse|farm>` puts a site
  centred where you stand; selected workers (or the 3 nearest) build it. `/rts train <worker|warrior|archer|mage|knight> [count]`.
  `/rts research watch towers` (at a tower) makes every tower of the team shoot.
- `/rts gather` sends the selected workers (or every idle one) to the tree, rock or animal nearest to you, or to the
  spot you stand on. `/rts age` advances your team to the next age at your town center.
- `/rts sel all|army|workers|<unit> [radius]`, then `/rts move` or `/rts attack` (attack-move) to where you stand,
  or to `x y` map tiles. `/rts stop`, `/rts rally`, `/rts status`, `/rts surrender`.

| Unit | God's NPC (Saradomin / Zamorak) | Style | Trained at | Cost | Health | Hit | Range |
|---|---|---|---|---|---|---|---|
| Worker | Farmer / Zamorak crafter | - | Town center | 50 F | 25 | builds, never fights | |
| Warrior | Spiritual warrior / Zamorak warrior | melee | Barracks | 50 F 20 G | 50 | 6-9 every 4 ticks | 1 |
| Archer | Spiritual ranger / Zamorak ranger | ranged | Archery range | 40 F 40 W | 40 | 5-8 every 5 ticks | 7 |
| Mage | Wizard / Dark wizard | magic | Wizard tower | 60 F 50 G | 40 | air 5, water 6, earth 7 or fire 8 strike every 5 ticks | 7 |
| Knight | White Knight / Black Knight | melee | Fortress | 60 F 75 G | 100 | 9-12 every 4 ticks (trains in twice a warrior's time) | 1 |

The combat triangle applies (`rts.game.Style`): melee beats ranged, ranged beats magic, magic beats melee. A blow
against the style it beats does 1.5 times its damage, against the style that beats it 0.75 times. Tower and fortress
arrows count as ranged. Workers, players and buildings have no style.

| Building | Saradomin / Zamorak look | Cost | Health | Notes |
|---|---|---|---|---|
| Town center | Falador inn / Varrock house | 300 W 200 G | 3000 | Trains workers, houses 10, shoots arrows (8 tiles) |
| House | Falador / Varrock houses | 60 W | 400 | Houses 5 |
| Barracks | Falador smithy / Varrock hall | 150 W 50 G | 1200 | Trains warriors |
| Archery range | Falador / Edgeville houses | 150 W | 1000 | Trains archers |
| Wizard tower | Wizards' Tower / chaos temple | 100 W 150 G | 1800 | Trains mages |
| Fortress | White Knights' castle keep / Kinshra fortress keep | 300 W 400 G | 8000 | Trains knights, shoots volleys of 4 arrows (10 tiles) |
| Tower | Sorcerer's tower / Dark Wizards' Tower | 50 W 100 G | 1800 | Shoots (8 tiles) once Watch towers (100 W 100 G, 30 s) is researched |

Each team starts with four finished towers, one off each corner of its town center (team base clearings are 32
tiles in radius to make room). A player who dies during a game comes back in front of their team's main town center
(its oldest standing one; `RtsGames.respawnSpot`, called from `DeathTask`).

Buildings are copies of real RuneScape buildings (walls, furniture, upper floors and roofs read from the cache's
landscape files): Saradomin builds like Falador, Zamorak like Varrock (`rts.game.BuildingKind` names the source
rectangles). A site rises in order, walls first and the roof last, and a badly damaged building loses its roof. The
town center shoots arrows at enemies within 8 tiles. Population: the town center houses 10, each house 5, up to the
unit cap (100).

### Economy: wood, gold and food

- **Workers** gather by right-click in the RTS view (client order 10): an animal is hunted and then carved, a tree is
  chopped, a rock mined, a farm worked, an unfinished site built. They carry **20** at a time to the nearest town
  center or **storehouse** (100 wood), chop or mine 4 every 5 ticks and carve 6 every 5 ticks. When their tree, rock
  or animal runs out they move to the nearest one of the same kind within 15 tiles; one they can't reach for 60
  ticks is given up.
- **Trees and rocks hold a fixed amount and are gone for good** once empty: no stump, no regrowth (`rts.game.Economy`).
  A normal tree holds 150 wood. Players draw from the same pool with the stock Woodcutting and Mining skills: a
  normal tree gives **5 logs** to a player, and each log sells for **30 wood** at the **sell chest** that stands by every
  finished town center and storehouse ("Open" sells everything, or use one item on it). Better trees and rocks hold
  more and give a fixed number of more valuable logs or ores, so logs x value is always what a worker gets
  (`rts.game.Yields`):

  | Tree | Logs x wood | Rock | Ores x gold |
  |---|---|---|---|
  | Normal, dead | 5 x 30 = 150 | Clay | 5 x 20 = 100 |
  | Oak | 6 x 50 = 300 | Copper, tin | 5 x 30 = 150 |
  | Willow | 6 x 70 = 420 | Coal | 5 x 50 = 250 |
  | Teak | 6 x 80 = 480 | Iron | 5 x 60 = 300 |
  | Maple | 5 x 120 = 600 | Silver | 5 x 70 = 350 |
  | Mahogany | 5 x 150 = 750 | Gold | 6 x 100 = 600 |
  | Yew | 5 x 200 = 1000 | Mithril | 6 x 120 = 720 |
  | Magic | 4 x 400 = 1600 | Adamantite, runite | 6 x 150 = 900, 6 x 200 = 1200 |

  The generated forest has normal trees, oaks, dead trees and mines of copper, tin, iron, coal, clay, gold and mithril.
- **Animals** graze by every town center (8 chickens, 6 cows) and roam the map in herds of chickens, rams and cows,
  one herd per two regions. They don't respawn. A dead animal (killed by a worker or a player) leaves a carcass:
  chicken 100 food, ram 200, cow 300.
- **Ages:** the town center advances the team (client button, `/rts age`): Age II costs 400 food and takes 100 ticks,
  Age III 800 food and 500 gold, 125 ticks. Training waits meanwhile; cancelling or losing the town center refunds it.
- **Farm** (Age II, 75 wood): one worker works it for 5 food every 8 ticks, for ever. The worker that finishes
  building it stays on it; a second worker sent there looks for another free farm.
- Favor exists in the team stock but nothing grants it yet.

How it works (`Server/src/main/rts/game/`):

- Units are real cache NPCs (`RtsUnit`) whose stock AI is switched off by an `NPCBehavior`; the game drives them
  each tick with RTS orders (move, attack-move, attack, build, idle guard with a 12-tile leash). Combat is the game's
  own: every blow lands for a narrow damage range, with no accuracy roll and no hit immunity, so fights are far less
  random than RuneScape's. Friendly fire is blocked; enemy players are fair game for units and can fight units.
- Buildings (`Building`) are groups of scenery added with `SceneryBuilder`; the whole footprint is blocked for walking
  when the site is placed. The game keeps its map's regions active so units fight with nobody watching.
- `RtsGames` holds the lobby settings and the one running game; `RtsAi` is the computer opponent.
- Tests: `Server/src/test/kotlin/rts/RtsGameTests.kt` plays fights, a build-and-train and a whole AI-vs-AI game.

## Building looks, damage, repair and walls

Each building has a fixed footprint (town center 20x18, house 9x9, barracks 15x14, archery range 15x13, wall 1x1)
and a look per god and age, modelled on the mod's town hall schematics: Saradomin goes thatch and wood (Age I),
timber (Age II), white stone (Age III); Zamorak goes dark wood and grey stone. Looks are composed in
`BuildingDesigns.kt` from cache buildings (`TemplateSource` rectangles) plus a fenced yard, lit torch posts, a
campfire, woodpiles, barrels, training dummies and targets. The wizard tower, fortress, tower, storehouse and farm
have no composed design yet: they show their copied RuneScape building (`BuildingKind.sources`) in every age.
`BuildingLooks.kt` turns a finished look into states:

- **Build stages** (under 34%, 67%, 100% progress): scaffolding and material piles, then walls rising, then the roof.
- **Damage** under 75%, 50% and 25% health: roof pieces fall in, rubble spreads and fires start on the roof and in the
  yard (more as health drops). At 0 health the building collapses into a ruin for a minute.
- **Age**: a building switches look when its team's age (`Team.age`) changes.
- **Rotation**: R while placing in the client turns the building a quarter clockwise (the footprint turns too).

Workers repair (right-click your own damaged building): free, three times slower than building, and they go on to the
next damaged building nearby. The computer repairs with two idle workers per damaged building. **Walls** are placed
point to point (two clicks); the line is a staircase without corner gaps, up to 64 pieces, paid per piece.

Roofs and upper floors: the 530 client only applies dynamic scenery packets on the player's own floor, so anything on
z>0 never showed. `UpperLocs` now sends those pieces with RTS message 4 (`u8 plane, u16 x, u16 y, u16 id (0xFFFF
removes), u8 type, u8 rot` per entry) and the client applies them on any floor.

`/rts looks <building>|all [god] [age] [state]` builds looks next to you for checking (`/rts looks clear` removes
them, `/rts looks cam ...` points the camera); `/rts setage <1-3>` sets your team's age for testing.

## Content editor (NPCs, units and buildings)

`rts.editor.RtsEditor` is a local web app for editing what units and buildings look like, with 3D previews read
straight from the cache. Start it from `Server/` after building the server:

```
./mvnw -DskipTests package
java -cp target/server-1.0.0-jar-with-dependencies.jar rts.editor.RtsEditorKt [port] [worldprops file]
```

and open http://localhost:7070 (it tries to open the browser itself). It only listens on localhost.

- **Units and NPCs:** choose which NPC each unit is per god; search any NPC and edit its name, combat level, size,
  width and height scale, stand/walk set (render animation id), lighting, model parts (add or remove model ids) and
  colours (every colour of its models with a colour picker; a recolour changes every face of that colour) and textures.
  The preview updates as you type. The preview shows the model without animation.
- **Buildings:** pick a kind, god and age and edit its finished look in 3D: click a piece to select it, arrows move it
  (relative to the camera), R turns it, Page Up/Down change its floor, Delete removes, D duplicates, Ctrl+Z undoes. The
  inspector sets the scenery id, object type, rotation, tile, floor and role. Search the cache's scenery to place new
  pieces (Shift-click places several), or copy a real building from the map by its rectangle. The preview state switch
  shows build stages 1-3, damage 1-3 and the ruin, worked out from the edited look by `BuildingLooks` exactly as in a
  game; roles decide what goes up first and what falls first. The footprint of a kind can be changed too (it applies to
  every god and age of that kind; pieces outside it are dropped).

Saving writes JSON to `Server/data/rts/` ([`RtsContent`](Server/src/main/rts/game/RtsContent.kt)): `npcs.json` (NPC type
overrides, only the fields that differ from the cache), `units.json` (unit NPC choices that differ from the built-in
ones) and `buildings.json` (edited looks by `KIND/GOD/AGE`, and changed footprints). Commit these files to share edits.
Missing entries keep the built-in values, so deleting a file goes back to them.

The server reads the files on start (or `/rts content reload`, which also resends NPC changes to everyone). Edited
looks replace `Designs.compose`; unit choices replace `UnitKind.npcIds`; NPC names, sizes and combat levels go into the
server's NPC definitions. The rest of an NPC change is client-side, so the server sends every override on login with
RTS message **5** (`u8 flags (1 = forget earlier ones), u16 count`, then per NPC `u16 id, u16 length` and that many
bytes of NPC type opcodes ending in 0). The client fork (`rts.NpcOverrides`) decodes them on top of the cache's NPC
types, so **server and client must be updated together** for NPC edits to show. Building looks need no client change.

The page lives in `Server/src/main/resources/editor/` (three.js 0.160 under `lib/`, MIT). When the editor runs from
`Server/` it serves those files from the source tree, so page changes need no rebuild.

## Running locally

1. `cd Server && ./mvnw -DskipTests package`, then `java -jar target/server-1.0.0-jar-with-dependencies.jar`
   (from `Server/`). No database is needed with the default `worldprops/default.conf`.
2. In the client fork, `./gradlew run` (Gradle 7.4 needs JDK 17 or older). Its `client/config.json` points at
   `127.0.0.1`.
3. Log in with any name/password (new accounts skip tutorial island and start in Lumbridge), then type `/genmap`.

## RTS view and chat (client)

The War of the Gods client has a free RTS camera (V). While it is on, the client sends the tile the camera looks at
(client packet 250, size 5: x, y, flags), and NPC updates are centred on that tile instead of on the hero
(`rts.view.RtsView`). NPCs are only sent inside the client's 104x104 scene.

The NPC update packet is wider than in the 530 protocol, so this server needs the matching client:

- the local NPC count is 11 bits (up to 1000 NPCs, at most 100 new ones per tick), was 8 bits (255);
- a new NPC's offset from the hero is 8 bits per axis, was 5 bits (+-15 tiles);
- the view radius is 32 tiles around the hero in normal view (was 15) and 64 around the camera in RTS view.

Commands are typed as `/command` in the client, and `::message` is clan chat there. The client still sends commands
the old way, so nothing changed on the server for that except that command usage text now shows `/`.
