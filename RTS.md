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

There is no gathering yet, so games start in **deathmatch** (everything is free); `/rts deathmatch off` makes things
cost food, wood and gold from the starting 200/200/100. Until the client's team menu (B) and RTS orders exist, the
game is set up and played with `/rts` commands (`/rts help` lists them):

- `/rts quickgame [size] [seed]`: Saradomin vs Zamorak straight away. Or `/rts newgame`, `/rts join <team>`,
  `/rts team add|remove|god|ai ...`, `/rts set size|seed|cap <n>`, then `/rts start`. `/rts end` ends the game.
- `/rts build <town center|house|barracks|archery range|stables>` puts a site centred where you stand; selected
  workers (or the 3 nearest) build it. `/rts train <worker|warrior|archer|cavalry> [count]`.
- `/rts sel all|army|workers|<unit> [radius]`, then `/rts move` or `/rts attack` (attack-move) to where you stand,
  or to `x y` map tiles. `/rts stop`, `/rts rally`, `/rts status`, `/rts surrender`.

| Unit | God's NPC (Saradomin / Zamorak) | Trained at | Cost | Health | Hit | Speed |
|---|---|---|---|---|---|---|
| Worker | Farmer / Zamorak crafter | Town center | 50 F | 25 | builds, never fights | walks |
| Warrior | White Knight / Black Knight | Barracks | 50 F 20 G | 50 | 6-9 every 4 ticks | walks |
| Archer | Spiritual ranger / Zamorak ranger | Archery range | 40 F 40 W | 40 | 5-8 every 5 ticks, range 7 | walks |
| Cavalry | Unicorn / Hellhound (placeholders) | Stables | 80 F 60 G | 80 | 8-11 every 4 ticks | runs (2 tiles a tick) |

Buildings are copies of real RuneScape buildings (walls, furniture, upper floors and roofs read from the cache's
landscape files): Saradomin builds like Falador, Zamorak like Varrock (`rts.game.BuildingKind` names the source
rectangles). A site rises in order, walls first and the roof last, and a badly damaged building loses its roof. The
town center shoots arrows at enemies within 8 tiles. Population: the town center houses 10, each house 5, up to the
unit cap (100).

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
campfire, woodpiles, barrels, training dummies and targets. `BuildingLooks.kt` turns a finished look into states:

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
