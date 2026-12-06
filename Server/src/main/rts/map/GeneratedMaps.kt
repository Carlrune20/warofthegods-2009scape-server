package rts.map

import core.cache.Cache
import core.game.node.entity.player.Player
import core.game.world.map.Location
import core.game.world.map.RegionManager
import core.net.packet.IoBuffer
import core.net.packet.PacketHeader
import java.util.concurrent.ConcurrentHashMap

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

    private const val ACTION_DATA = 0
    private const val ACTION_CLEAR = 1
    private const val FILE_TERRAIN = 0
    private const val FILE_LOCS = 1
    private const val CHUNK_SIZE = 4000

    private val regions = ConcurrentHashMap<Int, GeneratedRegion>()

    /** Region ids already handed out this server run. Never reused, because old clipping would linger. */
    private val used = HashSet<Int>()

    @JvmStatic
    fun get(regionId: Int): GeneratedRegion? = regions[regionId]

    @JvmStatic
    fun isGenerated(regionId: Int): Boolean = regions.containsKey(regionId)

    /**
     * Picks a free region in an empty part of the world (no map in the cache, not yet used),
     * spaced two regions apart so a player standing in one never loads another.
     */
    @Synchronized
    fun allocateRegionId(): Int {
        val maps = Cache.getIndexes()[5]
        for (rx in 10..40 step 2) {
            for (ry in 10..40 step 2) {
                val id = (rx shl 8) or ry
                if (id in used) continue
                if (maps.getArchiveId("m${rx}_$ry") >= 0 || maps.getArchiveId("l${rx}_$ry") >= 0) continue
                val region = RegionManager.regionCache[id]
                if (region != null && region.isLoaded) continue
                used += id
                return id
            }
        }
        throw IllegalStateException("No free region left for generated maps; restart the server.")
    }

    /** Generates a fresh region from [seed] and registers it for the server. */
    fun generate(seed: Long): GeneratedRegion {
        val region = RegionGenerator.generate(allocateRegionId(), seed)
        regions[region.regionId] = region
        return region
    }

    /** Sends the region's files to [player]. Must happen before the player's map is rebuilt there. */
    fun streamTo(player: Player, region: GeneratedRegion) {
        sendFile(player, region.regionId, FILE_TERRAIN, region.terrain)
        sendFile(player, region.regionId, FILE_LOCS, region.locs)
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

    private fun sendFile(player: Player, regionId: Int, fileType: Int, data: ByteArray) {
        var offset = 0
        do {
            val len = minOf(CHUNK_SIZE, data.size - offset)
            val buffer = IoBuffer(OPCODE, PacketHeader.SHORT)
            buffer.put(ACTION_DATA)
            buffer.putShort(regionId)
            buffer.put(fileType)
            buffer.putInt(data.size)
            buffer.putInt(offset)
            buffer.putShort(len)
            for (i in offset until offset + len) buffer.put(data[i].toInt()) // IoBuffer.putBytes treats len as an end index
            write(player, buffer)
            offset += len
        } while (offset < data.size)
    }

    private fun write(player: Player, buffer: IoBuffer) {
        val session = player.session ?: return
        buffer.cypherOpcode(session.isaacPair.output)
        session.write(buffer)
    }
}
