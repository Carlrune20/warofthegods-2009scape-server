package rts.map

import core.cache.Cache
import core.game.node.entity.npc.NPC
import core.game.node.entity.player.Player
import core.game.world.map.Location
import core.game.world.map.RegionManager
import core.net.packet.IoBuffer
import core.net.packet.PacketHeader
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPOutputStream

/**
 * Registry of generated regions, plus streaming them to clients.
 *
 * Server side, `core.game.world.map.Region.load` asks [get] before reading a region from the
 * cache, so clipping comes from the generated files. Client side, the RTS client keeps the files
 * it receives through [OPCODE] and uses them instead of fetching the region over JS5.
 */
object GeneratedMaps {
    /** Server -> client packet carrying generated map files. Unused by the stock 530 protocol. */
    const val OPCODE = 250

    private const val ACTION_CLEAR = 1
    private const val ACTION_DATA_GZIP = 2
    private const val FILE_TERRAIN = 0
    private const val FILE_LOCS = 1
    private const val CHUNK_SIZE = 4000

    /** Largest map side, in regions (8 = 512x512 tiles). */
    const val MAX_REGIONS = 8

    private val regions = ConcurrentHashMap<Int, GeneratedRegion>()

    /** Region ids already handed out this server run. Never reused, because old clipping would linger. */
    private val used = HashSet<Int>()

    /** Maps generated this run; only the newest keeps its NPCs. */
    private val maps = ArrayList<GeneratedMap>()

    @JvmStatic
    fun get(regionId: Int): GeneratedRegion? = regions[regionId]

    @JvmStatic
    fun isGenerated(regionId: Int): Boolean = regions.containsKey(regionId)

    private fun isFree(rx: Int, ry: Int): Boolean {
        if (rx !in 1..254 || ry !in 1..254) return false
        val id = (rx shl 8) or ry
        if (id in used) return false
        val cache = Cache.getIndexes()[5]
        if (cache.getArchiveId("m${rx}_$ry") >= 0 || cache.getArchiveId("l${rx}_$ry") >= 0) return false
        val region = RegionManager.regionCache[id]
        return region == null || !region.isLoaded
    }

    /**
     * Finds [sizeX] x [sizeY] adjacent free regions in an empty part of the world, with a free
     * one-region margin around them so no real map is drawn next to the generated one.
     * Returns the bottom-left region (x, y).
     */
    @Synchronized
    fun allocateBlock(sizeX: Int, sizeY: Int): IntArray {
        var bx = 2
        while (bx + sizeX + 1 < 255) {
            var by = 2
            while (by + sizeY + 1 < 255) {
                var ok = true
                loop@ for (rx in bx - 1..bx + sizeX) for (ry in by - 1..by + sizeY) {
                    if (!isFree(rx, ry)) { ok = false; break@loop }
                }
                if (ok) {
                    for (rx in bx - 1..bx + sizeX) for (ry in by - 1..by + sizeY) used += (rx shl 8) or ry
                    return intArrayOf(bx, by)
                }
                by += sizeY + 2
            }
            bx += sizeX + 2
        }
        throw IllegalStateException("No free space left for a ${sizeX}x$sizeY-region map; restart the server.")
    }

    /** Generates a single 64x64 island region from [seed] (the first prototype). */
    @Synchronized
    fun generateIsland(seed: Long): GeneratedRegion {
        val block = allocateBlock(1, 1)
        val region = RegionGenerator.generate((block[0] shl 8) or block[1], seed)
        regions[region.regionId] = region
        return region
    }

    /**
     * Generates a forest map of [sizeRegions] x [sizeRegions] regions, registers it with the server
     * and spawns its NPCs. NPCs of previously generated maps are removed.
     * [bases] are open, level clearings (map-local x, y, radius) for RTS team bases, with no monsters nearby.
     */
    @Synchronized
    fun generateForest(seed: Long, sizeRegions: Int, bases: List<IntArray> = emptyList()): GeneratedMap {
        val size = sizeRegions.coerceIn(1, MAX_REGIONS)
        val block = allocateBlock(size, size)
        val map = ForestMapGenerator.generate(seed, block[0], block[1], size, size, bases)
        for (region in map.regions) regions[region.regionId] = region
        for (old in maps) {
            for (npc in old.npcs) npc.clear()
            old.npcs.clear()
        }
        maps += map
        for (spawn in map.npcSpawns) {
            val npc = NPC.create(spawn.npcId, map.toWorld(spawn.x, spawn.y))
            npc.isWalks = true
            npc.walkRadius = spawn.walkRadius
            npc.setRespawn(true)
            npc.init()
            map.npcs += npc
        }
        return map
    }

    /** Sends the region's files to [player]. Must happen before the player's map is rebuilt there. */
    fun streamTo(player: Player, region: GeneratedRegion) {
        sendFile(player, region.regionId, FILE_TERRAIN, gzip(region.terrain))
        sendFile(player, region.regionId, FILE_LOCS, gzip(region.locs))
    }

    /** Tells the client to forget every generated region it holds. */
    fun clearClient(player: Player) {
        val buffer = IoBuffer(OPCODE, PacketHeader.SHORT)
        buffer.put(ACTION_CLEAR)
        write(player, buffer)
    }

    /** Streams [region] to [player] and moves them onto its spawn tile. */
    fun sendPlayer(player: Player, region: GeneratedRegion) {
        streamTo(player, region)
        player.properties.teleportLocation = Location.create(region.baseX + region.spawnLocalX, region.baseY + region.spawnLocalY, 0)
    }

    /** Streams every region of [map] to [player] and moves them onto its spawn tile. */
    fun sendPlayer(player: Player, map: GeneratedMap) {
        clearClient(player)
        for (region in map.regions) streamTo(player, region)
        player.properties.teleportLocation = map.spawnLocation
    }

    private fun gzip(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size / 4 + 64)
        GZIPOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }

    private fun sendFile(player: Player, regionId: Int, fileType: Int, gzipped: ByteArray) {
        var offset = 0
        do {
            val len = minOf(CHUNK_SIZE, gzipped.size - offset)
            val buffer = IoBuffer(OPCODE, PacketHeader.SHORT)
            buffer.put(ACTION_DATA_GZIP)
            buffer.putShort(regionId)
            buffer.put(fileType)
            buffer.putInt(gzipped.size)
            buffer.putInt(offset)
            buffer.putShort(len)
            for (i in offset until offset + len) buffer.put(gzipped[i].toInt()) // IoBuffer.putBytes treats len as an end index
            write(player, buffer)
            offset += len
        } while (offset < gzipped.size)
    }

    private fun write(player: Player, buffer: IoBuffer) {
        val session = player.session ?: return
        // Bot players have a session without a cipher; they have no client to send to.
        val isaac = session.isaacPair ?: return
        buffer.cypherOpcode(isaac.output)
        session.write(buffer)
    }
}
