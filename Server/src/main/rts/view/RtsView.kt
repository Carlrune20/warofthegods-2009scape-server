package rts.view

import core.game.node.entity.npc.NPC
import core.game.node.entity.player.Player
import core.game.world.map.Location
import core.game.world.map.RegionManager

/**
 * What a player can see, for entity updates.
 *
 * The War of the Gods client has a free RTS camera (V) that is not tied to the hero. While it is on,
 * the client reports the tile the camera looks at (client packet 250), and NPC updates are centred
 * on that tile instead of on the hero. NPCs are only ever sent inside the client's 104x104 scene
 * (the 13x13 chunks around [core.game.world.update.flag.PlayerFlags.getLastSceneGraph]), because
 * the client can only place entities there.
 *
 * The NPC update packet is widened to match (see [core.game.world.update.NPCRenderer]): the local
 * NPC count is [NPC_COUNT_BITS] bits instead of 8, and a new NPC's offset from the hero is
 * [NPC_OFFSET_BITS] bits per axis instead of 5. The client must use the same values.
 */
object RtsView {
    /** Bits for the local NPC count. Must match rts.RtsProtocol on the client. */
    const val NPC_COUNT_BITS = 11

    /** Bits per axis for a new NPC's offset from the hero (two's complement). Must match the client. */
    const val NPC_OFFSET_BITS = 8

    /** Most NPCs one player is told about at once. Fits in [NPC_COUNT_BITS]. */
    const val MAX_LOCAL_NPCS = 1000

    /** Most NPCs added in one tick, so a camera jump doesn't build one huge packet. */
    const val MAX_NEW_NPCS_PER_TICK = 100

    /** NPC view radius around the hero in normal (third person) view. Was 15. */
    const val NORMAL_RADIUS = 32

    /** NPC view radius around the camera's look-at tile in RTS view. The scene bounds also apply. */
    const val RTS_RADIUS = 64

    /** Scene radius in chunks around the scene centre: the client scene is 13x13 chunks. */
    private const val SCENE_CHUNK_RADIUS = 6

    private const val ATTRIBUTE = "rts:view-camera"

    private class CameraState(@Volatile var x: Int, @Volatile var y: Int, @Volatile var active: Boolean)

    /** Called when the client reports its camera (packet 250). */
    @JvmStatic
    fun setCamera(player: Player, x: Int, y: Int, active: Boolean) {
        val state = player.getAttribute<CameraState?>(ATTRIBUTE, null)
        if (state == null) {
            player.setAttribute(ATTRIBUTE, CameraState(x, y, active))
        } else {
            state.x = x
            state.y = y
            state.active = active
        }
    }

    /** True while the player's client is in RTS view. */
    @JvmStatic
    fun isRtsActive(player: Player): Boolean = player.getAttribute<CameraState?>(ATTRIBUTE, null)?.active == true

    /** The area a player's NPC updates cover this tick. */
    class NpcView(
        private val plane: Int,
        val centerX: Int,
        val centerY: Int,
        private val minX: Int,
        private val minY: Int,
        private val maxX: Int,
        private val maxY: Int,
        val radius: Int,
    ) {
        fun contains(location: Location): Boolean {
            return location.z == plane && location.x in minX..maxX && location.y in minY..maxY
        }

        /** NPCs in view, nearest to the centre first. */
        fun candidates(): List<NPC> {
            val centre = Location.create(centerX, centerY, plane)
            return RegionManager.getLocalNPCs(centre, radius)
                .filter { contains(it.location) }
                .sortedBy { Math.max(Math.abs(it.location.x - centerX), Math.abs(it.location.y - centerY)) }
        }
    }

    @JvmStatic
    fun npcView(player: Player): NpcView {
        val loc = player.location
        // Scene bounds, in tiles: the 13x13 chunks around the last scene centre the client built.
        val anchor = player.playerFlags.lastSceneGraph ?: loc
        val sceneMinX = (anchor.chunkX() - SCENE_CHUNK_RADIUS) shl 3
        val sceneMinY = (anchor.chunkY() - SCENE_CHUNK_RADIUS) shl 3
        val sceneMaxX = ((anchor.chunkX() + SCENE_CHUNK_RADIUS + 1) shl 3) - 1
        val sceneMaxY = ((anchor.chunkY() + SCENE_CHUNK_RADIUS + 1) shl 3) - 1

        val camera = player.getAttribute<CameraState?>(ATTRIBUTE, null)
        val cx: Int
        val cy: Int
        val radius: Int
        if (camera != null && camera.active) {
            cx = camera.x.coerceIn(sceneMinX, sceneMaxX)
            cy = camera.y.coerceIn(sceneMinY, sceneMaxY)
            radius = RTS_RADIUS
        } else {
            cx = loc.x
            cy = loc.y
            radius = NORMAL_RADIUS
        }
        // Offsets from the hero must fit in NPC_OFFSET_BITS (two's complement).
        val maxOffset = (1 shl (NPC_OFFSET_BITS - 1)) - 1
        return NpcView(
            loc.z, cx, cy,
            maxOf(cx - radius, sceneMinX, loc.x - maxOffset),
            maxOf(cy - radius, sceneMinY, loc.y - maxOffset),
            minOf(cx + radius, sceneMaxX, loc.x + maxOffset),
            minOf(cy + radius, sceneMaxY, loc.y + maxOffset),
            radius,
        )
    }

    private fun Location.chunkX(): Int = x shr 3
    private fun Location.chunkY(): Int = y shr 3
}
