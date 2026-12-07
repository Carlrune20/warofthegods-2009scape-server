package rts.map

import core.game.node.entity.npc.NPC
import core.game.world.map.Location

/**
 * A generated map made of [regionsX] x [regionsY] adjacent regions, starting at region
 * ([baseRegionX], [baseRegionY]).
 */
class GeneratedMap(
    val seed: Long,
    val baseRegionX: Int,
    val baseRegionY: Int,
    val regionsX: Int,
    val regionsY: Int,
    val regions: List<GeneratedRegion>,
    /** Spawn tile, local to the map (0 until regionsX * 64). */
    val spawnX: Int,
    val spawnY: Int,
    val npcSpawns: List<NpcSpawn>,
) {
    /** An NPC to place on the map, at map-local coordinates. */
    data class NpcSpawn(val npcId: Int, val x: Int, val y: Int, val walkRadius: Int)

    val baseX: Int get() = baseRegionX shl 6
    val baseY: Int get() = baseRegionY shl 6
    val widthTiles: Int get() = regionsX * 64
    val heightTiles: Int get() = regionsY * 64

    /** NPCs currently spawned on this map. */
    val npcs = ArrayList<NPC>()

    fun toWorld(x: Int, y: Int): Location = Location.create(baseX + x, baseY + y, 0)

    val spawnLocation: Location get() = toWorld(spawnX, spawnY)
}
