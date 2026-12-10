package rts.game

import core.game.node.entity.Entity
import core.game.node.entity.npc.NPC
import core.game.node.entity.player.Player
import core.game.world.map.Location
import core.game.world.repository.Repository
import core.net.packet.IoBuffer
import core.net.packet.PacketHeader
import java.nio.ByteBuffer

/**
 * The RTS protocol between the War of the Gods client and server.
 *
 * Client -> server, opcode [CLIENT_ORDER] (variable short length): one order from the RTS view. The first
 * byte is the action; unit lists are a u16 count followed by u16 NPC indices.
 *
 * | Action | Body |
 * |---|---|
 * | 1 move | u8 attackMove, u16 x, u16 y (absolute tile), units |
 * | 2 attack entity | u8 isPlayer, u16 index, units |
 * | 3 building | u16 building id, units: attack it if it's an enemy's; workers build ours if unfinished, repair it if damaged, farm a farm |
 * | 4 place | u8 building kind, u16 x, u16 y (south-west corner), units (workers to build it), u8 rotation (quarter turns clockwise; may be left out) |
 * | 5 train | u16 building id, u8 unit kind, u8 count |
 * | 6 cancel | u16 building id (last queued unit, full refund) |
 * | 7 rally | u16 building id, u16 x, u16 y (x = 0xFFFF clears it) |
 * | 8 stop | units |
 * | 9 lobby | nothing: asks for a [MSG_LOBBY] |
 * | 10 train at several | u8 unit kind, u8 count, u16 n, n x u16 building id: [count] units spread over them, shortest queue first |
 * | 11 research | u16 building id, u8 research ([Research] ordinal; 255 cancels the research under way there) |
 * | 12 work | u16 x, u16 y, u16 npc index (0xFFFF none), units: workers hunt, carve, chop, mine, farm or move ([RtsGame.workAt]) |
 * | 13 age up | u16 town center id: advance to the next age |
 * | 14 repair | u16 building id, units (workers) |
 * | 15 wall | u16 x1, u16 y1, u16 x2, u16 y2, units (workers): lays a wall from one tile to the other |
 *
 * Server -> client, opcode [SERVER_STATE] (variable short length): the first byte is the message type.
 * [MSG_STATE] is sent every [STATE_TICKS] ticks to everyone in a game, [MSG_LOBBY] when asked and when
 * the lobby changes. Each building record ends with u16 rally x, u16 rally y (0xFFFF none), u8 rotation and u8 look
 * (0 finished, 1..3 build stage, 4..6 damage stage). Kind numbers are the `ordinal`s of [UnitKind], [BuildingKind], [God] and [Research].
 *
 * A state message ends with the research table: u8 count, then for each research its cost (3 x u16), u8 the
 * building kind it is researched at, u8 status (0 not started, 1 under way, 2 done), u8 percent done, and
 * u16 the building researching it (0xFFFF when none). Then the economy: u8 my age, u8 n and n x u8 the age each
 * building kind needs, u16 the town center advancing (0xFFFF none), u8 percent done, u8 the next age (0 none) and its
 * cost (3 x u16), u16 n carriers and for each u16 npc index, u8 [Resource] ordinal, u8 amount carried.
 */
object RtsNet {
    const val CLIENT_ORDER = 251
    const val SERVER_STATE = 251

    const val MSG_STATE = 1
    const val MSG_LOBBY = 2
    const val MSG_NO_GAME = 3
    /** Objects on upper floors: u16 count, then u8 plane, u16 x, u16 y, u16 id (0xFFFF removes), u8 type, u8 rotation. */
    const val MSG_LOCS = 4
    /**
     * NPC type overrides made in the editor ([RtsContent.npcs]): u8 flags (1 = forget earlier overrides first), u16 count,
     * then per NPC u16 id, u16 length and that many bytes of NPC type opcodes (ending with 0), which the client decodes
     * on top of the cache's type. Sent on login; long lists are split over several messages.
     */
    const val MSG_NPC_TYPES = 5

    const val STATE_TICKS = 2
    private const val NONE = 255

    // ---- orders ----

    fun handleOrder(player: Player, data: ByteArray) {
        val buf = ByteBuffer.wrap(data)
        val action = buf.u8()
        if (action == 9) {
            sendLobby(player)
            return
        }
        val game = RtsGames.current ?: return
        val team = game.teamOf(player) ?: return
        if (team.defeated || game.state != RtsGame.State.RUNNING) return
        fun units(): List<RtsUnit> {
            val n = buf.u16()
            val out = ArrayList<RtsUnit>(n)
            repeat(n) {
                if (buf.remaining() < 2) return out
                val npc = Repository.npcs.get(buf.u16()) ?: return@repeat
                val u = game.unitOf(npc) ?: return@repeat
                if (u.team === team && u.alive) out += u
            }
            return out
        }
        fun loc(x: Int, y: Int) = Location.create(x, y, player.location.z)
        when (action) {
            1 -> {
                val attack = buf.u8() == 1
                val dest = loc(buf.u16(), buf.u16())
                val us = units()
                if (us.isNotEmpty()) game.orderGroup(us, dest, attack)
            }
            2 -> {
                val isPlayer = buf.u8() == 1
                val index = buf.u16()
                val target: Entity? = if (isPlayer) Repository.players.get(index) else Repository.npcs.get(index)
                val us = units()
                if (target == null || !game.isEnemy(team, target)) return
                for (u in us) if (!u.kind.worker) u.order(RtsUnit.Order.Attack(RtsUnit.Target.OfEntity(target)))
            }
            3 -> {
                val b = game.building(buf.u16()) ?: return
                val us = units()
                if (b.team === team) {
                    val workers = us.filter { it.kind.worker }
                    if (workers.isNotEmpty()) game.workOn(workers, b)
                } else {
                    for (u in us) if (!u.kind.worker) u.order(RtsUnit.Order.Attack(RtsUnit.Target.OfBuilding(b)))
                }
            }
            4 -> {
                val kind = BuildingKind.values().getOrNull(buf.u8()) ?: return
                val origin = loc(buf.u16(), buf.u16())
                val us = units()
                val rotation = buf.u8() and 3
                val problem = game.placementProblem(team, kind, origin, rotation)
                if (problem != null) {
                    player.sendMessage(problem)
                    return
                }
                if (!team.pay(kind.cost, game.settings.deathmatch)) {
                    player.sendMessage("Not enough resources: ${kind.displayName.lowercase()} costs ${kind.cost}.")
                    return
                }
                val b = game.placeBuilding(team, kind, origin, rotation = rotation) ?: return
                val workers = us.filter { it.kind.worker }.ifEmpty {
                    team.units.filter { it.alive && it.kind.worker && it.order !is RtsUnit.Order.Build }
                        .sortedBy { RtsGame.maxDist(it.location, origin) }.take(3)
                }
                for (w in workers) w.order(RtsUnit.Order.Build(b))
            }
            5 -> {
                val b = game.building(buf.u16()) ?: return
                val kind = UnitKind.values().getOrNull(buf.u8()) ?: return
                val count = buf.u8()
                if (b.team !== team) return
                queueAt(listOf(b), kind, count)?.let { player.sendMessage(it) }
            }
            10 -> {
                val kind = UnitKind.values().getOrNull(buf.u8()) ?: return
                val count = buf.u8()
                val n = buf.u16()
                val bs = ArrayList<Building>(n)
                repeat(n) {
                    if (buf.remaining() < 2) return@repeat
                    game.building(buf.u16())?.takeIf { it.team === team && it !in bs }?.let { bs += it }
                }
                queueAt(bs, kind, count)?.let { player.sendMessage(it) }
            }
            6 -> game.building(buf.u16())?.takeIf { it.team === team }?.let { it.cancelLast() || it.cancelAgeUp() }
            7 -> {
                val b = game.building(buf.u16())?.takeIf { it.team === team } ?: return
                val x = buf.u16()
                val y = buf.u16()
                b.rally = if (x == 0xFFFF) null else loc(x, y)
            }
            8 -> for (u in units()) u.order(RtsUnit.Order.Idle)
            11 -> {
                val b = game.building(buf.u16())?.takeIf { it.team === team } ?: return
                val which = buf.u8()
                if (which == NONE) {
                    b.cancelResearch()
                    return
                }
                val research = Research.values().getOrNull(which) ?: return
                b.startResearch(research)?.let { player.sendMessage(it) }
            }
            12 -> {
                val tile = loc(buf.u16(), buf.u16())
                val npcIndex = buf.u16()
                val npc = if (npcIndex == 0xFFFF) null else Repository.npcs.get(npcIndex)
                val workers = units().filter { it.kind.worker }
                game.workAt(workers, tile, npc)
            }
            13 -> {
                val b = game.building(buf.u16())?.takeIf { it.team === team } ?: return
                b.startAgeUp()?.let { player.sendMessage(it) }
            }
            14 -> {
                val b = game.building(buf.u16())?.takeIf { it.team === team } ?: return
                val us = units()
                if (!b.damaged) return
                for (u in us) if (u.kind.worker) u.order(RtsUnit.Order.Repair(b))
            }
            15 -> {
                val from = loc(buf.u16(), buf.u16())
                val to = loc(buf.u16(), buf.u16())
                val us = units()
                var broke = false
                val pieces = game.placeWall(team, from, to) { cost ->
                    team.pay(cost, game.settings.deathmatch).also { if (!it) broke = true }
                }
                if (broke) player.sendMessage("Not enough resources for the whole wall: each piece costs ${BuildingKind.WALL.cost}.")
                if (pieces.isEmpty()) {
                    if (!broke) player.sendMessage("There's no room for a wall there.")
                    return
                }
                val workers = us.filter { it.kind.worker }.ifEmpty {
                    team.units.filter { it.alive && it.kind.worker && it.order !is RtsUnit.Order.Build }
                        .sortedBy { RtsGame.maxDist(it.location, from) }.take(3)
                }
                // Everyone starts at the first piece; they move on along the wall as pieces finish.
                for (w in workers) w.order(RtsUnit.Order.Build(pieces.first()))
            }
        }
    }

    /**
     * Queues [count] units of [kind] over [buildings], each unit at whichever building has the shortest queue
     * then. Buildings that can't train [kind] are skipped. Returns the first problem to tell the player (once,
     * however many buildings hit it), or null.
     */
    fun queueAt(buildings: List<Building>, kind: UnitKind, count: Int): String? {
        val open = buildings.filter { kind in it.kind.trains }.distinct().toMutableList()
        if (open.isEmpty()) {
            return buildings.firstOrNull()?.let { "${it.kind.displayName} can't train ${kind.displayName.lowercase()}s." }
        }
        var problem: String? = null
        repeat(count.coerceIn(1, Building.MAX_QUEUE * open.size)) {
            while (true) {
                val b = open.minByOrNull { it.queue.size + (if (it.training != null) 1 else 0) } ?: return problem
                val err = b.enqueue(kind) ?: break
                if (problem == null) problem = err
                if (err.startsWith("Not enough")) return problem
                open.remove(b)
            }
        }
        return problem
    }

    // ---- state ----

    /** Sends the game state to everyone who plays or watches the game. Called by the game every [STATE_TICKS]. */
    fun broadcastState(game: RtsGame) {
        val names = game.teams.flatMap { it.players }.toSet()
        for (p in Repository.players) {
            if (p == null || !p.isActive) continue
            if (p.username.lowercase() in names || game.inMap(p.location)) sendState(p, game)
        }
    }

    fun sendState(player: Player, game: RtsGame) {
        val team = game.teamOf(player)
        val b = IoBuffer(SERVER_STATE, PacketHeader.SHORT)
        b.put(MSG_STATE)
        b.put(team?.index ?: NONE)
        b.put(if (game.state == RtsGame.State.RUNNING) 1 else 2)
        b.put(if (game.settings.deathmatch) 1 else 0)
        b.put(game.winner?.index ?: NONE)
        b.putInt(team?.food ?: 0)
        b.putInt(team?.wood ?: 0)
        b.putInt(team?.gold ?: 0)
        b.putInt(team?.favor ?: 0)
        b.putShort(team?.population() ?: 0)
        b.putShort(team?.populationCap(game.settings.unitCap) ?: 0)
        b.putShort(game.map.baseX)
        b.putShort(game.map.baseY)
        b.putShort(game.map.widthTiles)
        b.putShort(game.map.heightTiles)
        b.put(game.teams.size)
        for (t in game.teams) {
            b.put(t.god.ordinal)
            b.put(if (t.defeated) 1 else 0)
            b.put(if (t.ai) 1 else 0)
            b.putShort(if (t.noTownCenterDeadline < 0) 0xFFFF else ((t.noTownCenterDeadline - game.tick).coerceAtLeast(0) * 3 / 5))
        }
        val units = game.teams.flatMap { t -> t.units.filter { it.alive } }
        b.putShort(units.size)
        for (u in units) {
            b.putShort(u.npc.index)
            b.put(u.team.index)
            b.put(u.kind.ordinal)
            b.put((u.npc.skills.lifepoints * 100 / u.npc.skills.maximumLifepoints.coerceAtLeast(1)).coerceIn(0, 100))
            b.putShort(u.location.x)
            b.putShort(u.location.y)
            b.putShort(if (u.from < 0) 0xFFFF else u.from)
        }
        val buildings = game.teams.flatMap { t -> t.buildings.filter { it.alive } }
        b.putShort(buildings.size)
        for (bd in buildings) {
            b.putShort(bd.id)
            b.put(bd.team.index)
            b.put(bd.kind.ordinal)
            b.putShort(bd.origin.x)
            b.putShort(bd.origin.y)
            b.put(bd.width)
            b.put(bd.height)
            b.put(bd.health * 100 / bd.maxHealth)
            b.put(bd.progress * 100 / bd.kind.buildTicks)
            b.put(bd.queue.size)
            b.put(bd.training?.ordinal ?: NONE)
            b.put(bd.training?.let { 100 - bd.trainTicksLeft * 100 / it.trainTicks } ?: 0)
            b.putShort(bd.rally?.x ?: 0xFFFF)
            b.putShort(bd.rally?.y ?: 0xFFFF)
            b.put(bd.rotation)
            b.put(lookCode(bd.lookState))
        }
        // Footprints at rotation 0 (for the placement ghost; the same for every god and age) and prices.
        b.put(BuildingKind.values().size)
        for (k in BuildingKind.values()) {
            val (w, h) = BuildingLooks.size(k)
            b.put(w)
            b.put(h)
            putCost(b, k.cost)
        }
        b.put(UnitKind.values().size)
        for (k in UnitKind.values()) putCost(b, k.cost)
        b.put(Research.values().size)
        for (r in Research.values()) {
            putCost(b, r.cost)
            b.put(r.at.ordinal)
            val at = team?.researching(r)
            b.put(if (team != null && r in team.researched) 2 else if (at != null) 1 else 0)
            b.put(if (at != null) 100 - at.researchTicksLeft * 100 / r.ticks else 0)
            b.putShort(at?.id ?: 0xFFFF)
        }
        // Economy: my age, the age each building needs, an age advance under way, the next age's price, and
        // what my workers carry.
        b.put(team?.age ?: 1)
        b.put(BuildingKind.values().size)
        for (k in BuildingKind.values()) b.put(k.minAge)
        val advancing = team?.buildings?.firstOrNull { it.alive && it.ageUp != null }
        b.putShort(advancing?.id ?: 0xFFFF)
        b.put(advancing?.let { a -> 100 - a.ageUpTicksLeft * 100 / a.ageUp!!.ticks } ?: 0)
        val next = team?.let { AgeStep.after(it.age) }
        b.put(next?.age ?: 0)
        putCost(b, next?.cost ?: Cost())
        val carriers = team?.units?.filter { it.alive && it.carried > 0 } ?: emptyList()
        b.putShort(carriers.size)
        for (u in carriers) {
            b.putShort(u.npc.index)
            b.put(u.carrying!!.ordinal)
            b.put(u.carried.coerceAtMost(255))
        }
        write(player, b)
    }

    /** 0 finished, 1..3 build stage, 4..6 damage 1..3. */
    private fun lookCode(s: BuildingLooks.State): Int = when {
        s.stage > 0 -> s.stage
        s.damage > 0 -> 3 + s.damage
        else -> 0
    }

    private fun putCost(b: IoBuffer, c: Cost) {
        b.putShort(c.food)
        b.putShort(c.wood)
        b.putShort(c.gold)
    }

    /** Tells a client there is no game (it hides the RTS HUD). */
    fun sendNoGame(player: Player) {
        val b = IoBuffer(SERVER_STATE, PacketHeader.SHORT)
        b.put(MSG_NO_GAME)
        write(player, b)
    }

    fun sendLobby(player: Player) {
        val s = RtsGames.settings
        val game = RtsGames.current
        val b = IoBuffer(SERVER_STATE, PacketHeader.SHORT)
        b.put(MSG_LOBBY)
        b.put(if (RtsGames.lobbyOpen) 1 else 0)
        b.put(if (game == null) 0 else if (game.state == RtsGame.State.RUNNING) 1 else 2)
        b.putShort(s.mapSize)
        b.put(if (s.deathmatch) 1 else 0)
        b.putShort(s.unitCap)
        b.put(s.picks[player.username.lowercase()] ?: NONE)
        b.put(s.teams.size)
        for ((i, t) in s.teams.withIndex()) {
            b.put(t.god.ordinal)
            b.put(if (t.ai) 1 else 0)
            val members = s.picks.filterValues { it == i }.keys.toList()
            b.put(members.size)
            for (m in members) b.putString(m)
        }
        write(player, b)
    }

    /** Sends every NPC type override to [player] (see [MSG_NPC_TYPES]). */
    fun sendNpcTypes(player: Player) {
        val entries = RtsContent.npcOverrides().map { (id, o) -> id to o.encode() }
        var i = 0
        var first = true
        while (first || i < entries.size) {
            var size = 0
            var n = 0
            while (i + n < entries.size && size + entries[i + n].second.size + 4 < 30000) {
                size += entries[i + n].second.size + 4
                n++
            }
            if (n == 0 && i < entries.size) n = 1
            val b = IoBuffer(SERVER_STATE, PacketHeader.SHORT)
            b.put(MSG_NPC_TYPES)
            b.put(if (first) 1 else 0)
            b.putShort(n)
            for ((id, bytes) in entries.subList(i, i + n)) {
                b.putShort(id)
                b.putShort(bytes.size)
                b.putBytes(bytes, 0, bytes.size)
            }
            write(player, b)
            i += n
            first = false
        }
    }

    fun broadcastLobby() {
        for (p in Repository.players) if (p != null && p.isActive) sendLobby(p)
    }

    fun write(player: Player, buffer: IoBuffer) {
        if (player.isArtificial) return
        val session = player.session ?: return
        val isaac = session.isaacPair ?: return
        buffer.cypherOpcode(isaac.output)
        session.write(buffer)
    }

    private fun ByteBuffer.u8(): Int = if (hasRemaining()) get().toInt() and 0xFF else 0
    private fun ByteBuffer.u16(): Int = if (remaining() >= 2) short.toInt() and 0xFFFF else 0
}
