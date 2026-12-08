package rts.game

import core.game.node.entity.player.Player
import core.game.node.scenery.Scenery
import core.game.node.scenery.SceneryBuilder
import core.game.system.task.Pulse
import core.game.world.GameWorld
import core.game.world.map.Location
import core.game.world.repository.Repository
import core.net.packet.IoBuffer
import core.net.packet.PacketHeader

/**
 * Objects the game puts on upper floors (roofs, upper walls) of its buildings.
 *
 * The 530 protocol only adds and removes objects on the plane the player stands on, so roofs and upper floors
 * placed with [SceneryBuilder] on plane 1 or higher never reach a player on the ground. The RTS client takes
 * them in its own message instead ([RtsNet.MSG_LOCS]): this keeps the set of upper-floor objects, sends
 * changes to everyone nearby every tick, and the whole set again whenever a player's map area moves (the
 * client forgets objects that leave its 104x104 scene).
 *
 * [add] and [remove] take any object: ground-floor ones still go through [SceneryBuilder] (they block walking).
 */
object UpperLocs {
    /** A placed object: on the ground floor, the server's [Scenery]; above it, only the key. */
    class Placed(val loc: Location, val id: Int, val type: Int, val rotation: Int, val scenery: Scenery?)

    private class Change(val loc: Location, val id: Int, val type: Int, val rotation: Int)

    private val locs = LinkedHashMap<Long, Placed>()
    private val pending = ArrayList<Change>()
    private val sentBase = HashMap<String, Location>()
    private var pulse: Pulse? = null

    private fun layer(type: Int): Int = when (type) {
        in 0..3 -> 0
        in 4..8 -> 1
        22 -> 3
        else -> 2
    }

    private fun key(loc: Location, type: Int): Long =
        (loc.x.toLong() shl 24) or (loc.y.toLong() shl 4) or (loc.z.toLong() shl 2) or layer(type).toLong()

    fun add(id: Int, loc: Location, type: Int, rotation: Int): Placed {
        if (loc.z == 0) return Placed(loc, id, type, rotation, SceneryBuilder.add(Scenery(id, loc, type, rotation)))
        val p = Placed(loc, id, type, rotation, null)
        locs[key(loc, type)] = p
        pending += Change(loc, id, type, rotation)
        start()
        return p
    }

    fun remove(p: Placed) {
        if (p.scenery != null) {
            SceneryBuilder.remove(p.scenery)
            return
        }
        val k = key(p.loc, p.type)
        if (locs[k] !== p) return
        locs.remove(k)
        pending += Change(p.loc, -1, p.type, p.rotation)
    }

    private fun start() {
        if (pulse != null) return
        val p = object : Pulse(1) {
            override fun pulse(): Boolean {
                try {
                    flush()
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                return false
            }
        }
        pulse = p
        GameWorld.Pulser.submit(p)
    }

    private fun flush() {
        val changes = ArrayList(pending)
        pending.clear()
        for (player in Repository.players) {
            if (player == null || !player.isActive || player.isArtificial) continue
            val base = player.playerFlags.lastSceneGraph ?: continue
            val name = player.username.lowercase()
            if (sentBase[name] != base) {
                sentBase[name] = base
                send(player, locs.values.filter { near(player, it.loc) }.map { Change(it.loc, it.id, it.type, it.rotation) })
            } else if (changes.isNotEmpty()) {
                send(player, changes.filter { near(player, it.loc) })
            }
        }
    }

    private fun near(player: Player, loc: Location): Boolean =
        Math.abs(loc.x - player.location.x) <= 60 && Math.abs(loc.y - player.location.y) <= 60

    private fun send(player: Player, changes: List<Change>) {
        for (batch in changes.chunked(BATCH)) {
            val b = IoBuffer(RtsNet.SERVER_STATE, PacketHeader.SHORT)
            b.put(RtsNet.MSG_LOCS)
            b.putShort(batch.size)
            for (c in batch) {
                b.put(c.loc.z)
                b.putShort(c.loc.x)
                b.putShort(c.loc.y)
                b.putShort(if (c.id < 0) 0xFFFF else c.id)
                b.put(c.type)
                b.put(c.rotation)
            }
            RtsNet.write(player, b)
        }
    }

    private const val BATCH = 3000
}
