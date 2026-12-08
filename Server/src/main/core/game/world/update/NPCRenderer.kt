package core.game.world.update

import core.game.node.entity.npc.NPC
import core.game.node.entity.player.Player
import core.game.world.map.RegionManager
import core.net.packet.IoBuffer
import core.net.packet.PacketHeader
import core.game.world.GameWorld
import core.game.world.map.MapDistance
import rts.view.RtsView
import java.nio.ByteBuffer
import java.util.*

/**
 * The NPC renderer.
 * @author Emperor
 */
object NPCRenderer {
    /**
     * Handles the NPC rendering for a player.
     * @param player The player.
     */
    @JvmStatic
    fun render(player: Player) {
        val buffer = IoBuffer(32, PacketHeader.SHORT)
        val info = player.renderInfo
        val localNPCs = info.localNPCs
        val maskBuffer = IoBuffer(-1, PacketHeader.NORMAL, ByteBuffer.allocate(1 shl 16))
        // RTS fork: NPCs are sent around the RTS camera when it is on, over a wider area, and the
        // count and offsets use more bits than the 530 protocol. See rts.view.RtsView.
        val view = RtsView.npcView(player)
        buffer.setBitAccess()
        buffer.putBits(RtsView.NPC_COUNT_BITS, localNPCs.size)
        val toRemove: MutableSet<NPC> = HashSet()
        val it: Iterator<NPC> = localNPCs.iterator()
        while (it.hasNext()) {
            val npc = it.next()
            val withinDistance = view.contains(npc.location)
            if (npc.isHidden(player) || !withinDistance || npc.properties.isTeleporting) {
                buffer.putBits(1, 1).putBits(2, 3)
                toRemove.add(npc)
                if (npc.aggressiveHandler != null && !player.location.withinMaxnormDistance(npc.location, MapDistance.RENDERING.distance)) {
                    npc.aggressiveHandler.removeTolerance(player.index)
                }
            } else if (npc.walkingQueue.runDir != -1) {
                // Running: the client reads a 1 bit (two steps) before the two directions.
                buffer.putBits(1, 1).putBits(2, 2).putBits(1, 1).putBits(3, npc.walkingQueue.walkDir).putBits(3, npc.walkingQueue.runDir)
                flagMaskUpdate(player, buffer, maskBuffer, npc, false)
            } else if (npc.walkingQueue.walkDir != -1) {
                buffer.putBits(1, 1).putBits(2, 1).putBits(3, npc.walkingQueue.walkDir)
                flagMaskUpdate(player, buffer, maskBuffer, npc, false)
            } else if (npc.updateMasks.isUpdateRequired) {
                buffer.putBits(1, 1).putBits(2, 0)
                writeMaskUpdates(player, maskBuffer, npc, false)
            } else {
                buffer.putBits(1, 0)
            }
        }
        localNPCs.removeAll(toRemove)
        val known: MutableSet<NPC> = HashSet(localNPCs)
        val offsetMask = (1 shl RtsView.NPC_OFFSET_BITS) - 1
        var added = 0
        for (npc in view.candidates()) {
            if (localNPCs.size >= RtsView.MAX_LOCAL_NPCS || added >= RtsView.MAX_NEW_NPCS_PER_TICK) {
                break
            }
            if (known.contains(npc) || npc.isHidden(player)) {
                continue
            }
            buffer.putBits(15, npc.index).putBits(1, if (npc.properties.isTeleporting) 1 else 0).putBits(3, npc.direction.ordinal)
            flagMaskUpdate(player, buffer, maskBuffer, npc, true)
            val offsetX = (npc.location.x - player.location.x) and offsetMask
            val offsetY = (npc.location.y - player.location.y) and offsetMask
            buffer.putBits(RtsView.NPC_OFFSET_BITS, offsetY)
            buffer.putBits(14, npc.id)
            buffer.putBits(RtsView.NPC_OFFSET_BITS, offsetX)
            if (npc.aggressiveHandler != null) {
                npc.aggressiveHandler.playerTolerance[player.index] = GameWorld.ticks
            }
            localNPCs.add(npc)
            known.add(npc)
            added++
        }
        val masks = maskBuffer.toByteBuffer()
        masks.flip()
        if (masks.hasRemaining()) {
            buffer.putBits(15, 32767)
            buffer.setByteAccess()
            buffer.put(masks)
        } else {
            buffer.setByteAccess()
        }
        player.session.write(buffer)
    }

    /**
     * Sets the mask update flag.
     * @param buffer The buffer to write on.
     * @param npc The NPC.
     */
    private fun flagMaskUpdate(player: Player, buffer: IoBuffer, maskBuffer: IoBuffer, npc: NPC, sync: Boolean) {
        if (npc.updateMasks.isUpdateRequired) {
            buffer.putBits(1, 1)
            writeMaskUpdates(player, maskBuffer, npc, sync)
        } else {
            buffer.putBits(1, 0)
        }
    }

    /**
     * Writes the mask updates.
     * @param maskBuffer The mask buffer to write on.
     * @param npc The NPC to update.
     * @param sync If called upon synchronization.
     */
    fun writeMaskUpdates(player: Player?, maskBuffer: IoBuffer?, npc: NPC, sync: Boolean) {
        if (sync) {
            npc.updateMasks.writeSynced(player, npc, maskBuffer!!, true)
        } else {
            npc.updateMasks.write(player, npc, maskBuffer!!)
        }
    }
}