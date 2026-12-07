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

- `/genmap [seed] [size]` generates a flat, water-free forest map in the style of the woods west of Lumbridge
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
