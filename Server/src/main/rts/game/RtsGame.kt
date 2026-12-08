package rts.game

import core.api.sendMessage
import core.game.node.entity.Entity
import core.game.node.entity.npc.NPC
import core.game.node.entity.player.Player
import core.game.system.task.Pulse
import core.game.world.GameWorld
import core.game.world.map.Location
import core.game.world.map.RegionManager
import core.game.world.repository.Repository
import rts.map.GeneratedMap
import rts.map.GeneratedMaps
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** What a new game is set up with (the lobby edits this). */
class GameSettings {
    class TeamSetup(var god: God, var ai: Boolean = false)

    val teams = arrayListOf(TeamSetup(God.SARADOMIN), TeamSetup(God.ZAMORAK))

    /** Map side in tiles (whole 64-tile regions). Smaller than `/genmap`'s default: RTS units walk a tile a tick. */
    var mapSize = 256
    var seed: Long? = null

    /** Most units a team may have at once. */
    var unitCap = 100

    /** Nothing costs anything (`/rts deathmatch on`). Off by default: workers gather food, wood and gold. */
    var deathmatch = false

    /** Players picked a team in the lobby: username to team index. */
    val picks = LinkedHashMap<String, Int>()
}

/**
 * One running game: the map, the teams, their units and buildings, and the rules that tie them
 * together. Only one game runs at a time ([RtsGames.current]).
 *
 * The game ticks with the server (one [tick] per 600 ms game tick): units act, buildings build and
 * train, computer players think, and the win check runs.
 */
class RtsGame(val settings: GameSettings, val map: GeneratedMap, val teams: List<Team>) {
    enum class State { RUNNING, OVER }

    var state = State.RUNNING
        private set
    var tick = 0
        private set
    var winner: Team? = null
        private set

    val random = Random(map.seed xor 0x5EED)

    /** Trees, rocks, animals and sell chests. */
    val economy = Economy(this)

    private val unitsByNpc = HashMap<NPC, RtsUnit>()
    private val ais = HashMap<Team, RtsAi>()
    private val arrowSources = HashMap<Team, NPC>()
    private val selections = HashMap<String, MutableList<RtsUnit>>()

    private class PendingDamage(val due: Int, val building: Building, val amount: Int, val source: Entity)

    private val pendingDamage = ArrayList<PendingDamage>()
    private var pulse: Pulse? = null

    // ---- setup ----

    /** Places the town centers and starting workers, and starts ticking. */
    fun begin() {
        keepRegionsActive(true)
        for (team in teams) {
            val tc = placeBuilding(team, BuildingKind.TOWN_CENTER, townCenterOrigin(team), force = true)
                ?: error("Could not place ${team.name}'s town center")
            tc.completeNow()
            placeStartingTowers(team, tc)
            repeat(START_WORKERS) { i ->
                val spot = tc.perimeter(map.toWorld(map.widthTiles / 2, map.heightTiles / 2)).getOrNull(i * 2) ?: tc.origin
                spawnUnit(team, UnitKind.WORKER, spot)
            }
            arrowSources[team] = NPC.create(UnitKind.WORKER.npcId(team.god), tc.centre).also {
                it.isWalks = false
                it.setInvisible(true)
                it.behavior = RtsUnit.Behavior { null }
                it.init()
                it.setInvisible(true)
                it.isRespawn = false
            }
            if (team.ai) ais[team] = RtsAi(this, team)
        }
        economy.spawnAnimals()
        val p = object : Pulse(1) {
            override fun pulse(): Boolean {
                if (this@RtsGame !== RtsGames.current) return true
                try {
                    tick()
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                return false
            }
        }
        pulse = p
        GameWorld.Pulser.submit(p)
    }

    /**
     * Four finished towers, one off each corner of the town center ([START_TOWER_GAP] tiles out, or a little
     * further where the ground there doesn't fit). They don't shoot until the team researches Watch towers.
     */
    private fun placeStartingTowers(team: Team, tc: Building) {
        val (tw, th) = BuildingLooks.size(BuildingKind.TOWER)
        for (sx in intArrayOf(-1, 1)) for (sy in intArrayOf(-1, 1)) {
            for (extra in 0 until START_TOWER_TRIES) {
                val gap = START_TOWER_GAP + extra
                val x = if (sx < 0) tc.origin.x - gap - tw else tc.origin.x + tc.width + gap
                val y = if (sy < 0) tc.origin.y - gap - th else tc.origin.y + tc.height + gap
                val origin = Location.create(x, y, tc.origin.z)
                if (placementProblem(team, BuildingKind.TOWER, origin) != null) continue
                placeBuilding(team, BuildingKind.TOWER, origin)?.completeNow()
                break
            }
        }
        val placed = team.buildings.count { it.kind == BuildingKind.TOWER }
        if (placed < 4) core.api.log(this::class.java, core.tools.Log.WARN, "${team.name} got only $placed of 4 starting towers (ground not clear).")
    }

    private fun townCenterOrigin(team: Team): Location {
        val (w, h) = BuildingLooks.size(BuildingKind.TOWN_CENTER)
        return team.start.transform(-w / 2, -h / 2, 0)
    }

    /** Units only act while their region is active, so the game keeps its whole map active. */
    private fun keepRegionsActive(active: Boolean) {
        for (r in map.regions) {
            val region = RegionManager.forId(r.regionId)
            if (active) {
                region.incrementViewAmount(REGION_VIEWER)
                region.flagActive()
            } else {
                region.decrementViewAmount(REGION_VIEWER)
            }
        }
    }

    /** Streams the map to [player] and puts them next to their team's town center. */
    fun bringIn(player: Player) {
        GeneratedMaps.sendPlayer(player, map)
        val team = teamOf(player)
        val spot = team?.townCenters()?.firstOrNull()?.perimeter(map.toWorld(map.widthTiles / 2, map.heightTiles / 2), ring = 2)?.firstOrNull()
        if (spot != null) player.properties.teleportLocation = spot
        sendMessage(player, "War of the Gods: " + teams.joinToString(" vs ") { it.coloured } +
            (if (team != null) ". You fight for ${team.coloured}." else ". You are watching.") +
            " Type /rts help for commands.")
    }

    // ---- ticking ----

    fun tick() {
        tick++
        if (pendingDamage.isNotEmpty()) {
            val due = pendingDamage.filter { it.due <= tick }
            pendingDamage.removeAll(due)
            for (d in due) d.building.damage(d.amount, d.source)
        }
        for (team in teams) {
            for (unit in team.units.toList()) unit.tick()
            for (b in team.buildings.toList()) b.tick()
            team.units.removeAll { !it.alive && !it.npc.isActive }
        }
        spreadOut()
        if (state == State.RUNNING) {
            for (ai in ais.values) ai.tick()
            checkDefeats()
        }
        if (tick % RtsNet.STATE_TICKS == 0) RtsNet.broadcastState(this)
    }

    private fun checkDefeats() {
        for (team in teams) {
            if (team.defeated) continue
            if (team.townCenters().isNotEmpty()) {
                if (team.noTownCenterDeadline >= 0) {
                    team.noTownCenterDeadline = -1
                    broadcast("${team.coloured} has a town center again.")
                }
                continue
            }
            if (team.units.none { it.alive && it.kind.worker }) {
                defeat(team, "lost its last town center and has no workers left")
                continue
            }
            if (team.noTownCenterDeadline < 0) {
                team.noTownCenterDeadline = tick + REBUILD_TICKS
                broadcast("${team.coloured} has lost its last town center! It has 2 minutes to build a new one.")
            } else {
                val left = team.noTownCenterDeadline - tick
                when (left) {
                    100 -> broadcast("${team.coloured}: 1:00 left to build a town center.")
                    50 -> broadcast("${team.coloured}: 0:30 left to build a town center.")
                    17 -> broadcast("${team.coloured}: 0:10 left to build a town center.")
                }
                if (left <= 0) defeat(team, "did not raise a new town center in time")
            }
        }
        val standing = teams.filter { !it.defeated }
        if (teams.size > 1 && standing.size <= 1) {
            state = State.OVER
            winner = standing.firstOrNull()
            broadcast(if (winner != null) "${winner!!.coloured} has won the war! Type /rts newgame to set up another." else "The war is over: nobody is left standing.")
        }
    }

    fun defeat(team: Team, why: String) {
        if (team.defeated) return
        team.defeated = true
        team.noTownCenterDeadline = -1
        broadcast("${team.coloured} is defeated: it $why.")
        for (u in team.units.toList()) u.npc.clear()
        team.units.clear()
        for (b in team.buildings) b.destroy()
        ais.remove(team)
    }

    /** Ends the game and takes everything it put on the map off again. */
    fun end() {
        state = State.OVER
        pulse?.stop()
        for (team in teams) {
            for (u in team.units) u.npc.clear()
            team.units.clear()
            for (b in team.buildings) b.destroy()
        }
        for (npc in arrowSources.values) npc.clear()
        arrowSources.clear()
        economy.clear()
        unitsByNpc.clear()
        selections.clear()
        keepRegionsActive(false)
        for (p in Repository.players) if (p != null && p.isActive) RtsNet.sendNoGame(p)
    }

    // ---- units ----

    fun spawnUnit(team: Team, kind: UnitKind, at: Location): RtsUnit {
        val npc = NPC.create(kind.npcId(team.god), at)
        var unit: RtsUnit? = null
        npc.behavior = RtsUnit.Behavior { unit }
        npc.isWalks = false
        npc.walkRadius = 0
        npc.isRespawn = false
        npc.init()
        npc.isAggressive = false
        npc.aggressiveHandler = null
        npc.properties.isRetaliating = false
        npc.setAttribute("disable:drop", true)
        npc.isNeverWalks = true
        RtsUnit.setupStats(npc, kind)
        val u = RtsUnit(this, team, kind, npc)
        unit = u
        unitsByNpc[npc] = u
        team.units += u
        return u
    }

    fun building(id: Int): Building? = teams.firstNotNullOfOrNull { t -> t.buildings.firstOrNull { it.id == id && it.alive } }

    fun unitOf(entity: Entity?): RtsUnit? = if (entity is NPC) unitsByNpc[entity] else null

    fun onUnitDied(unit: RtsUnit, killer: Entity?) {
        unit.team.units.remove(unit)
        unitsByNpc.remove(unit.npc)
        for (sel in selections.values) sel.remove(unit)
    }

    fun teamOf(player: Player): Team? = teams.firstOrNull { it.has(player) }

    fun teamOf(entity: Entity): Team? = when (entity) {
        is Player -> teamOf(entity)
        is NPC -> unitOf(entity)?.team
        else -> null
    }

    /**
     * True when [entity] is fair game for [team]: another team's unit or player, or a wild monster.
     * Spectators (players on no team) are nobody's enemy.
     */
    fun isEnemy(team: Team, entity: Entity): Boolean = when (entity) {
        is Player -> teamOf(entity).let { it != null && it !== team && !it.defeated }
        is NPC -> {
            if (arrowSources.containsValue(entity)) false
            else unitOf(entity)?.team.let { it == null || it !== team }
        }
        else -> false
    }

    /**
     * The nearest enemy unit within [radius] of [from] (and passing [filter]). Wild monsters are not looked for, and
     * neither are players: a commander is not picked off by units on their own, only by a direct attack order.
     */
    fun nearestEnemy(team: Team, from: Location, radius: Int, filter: (Entity) -> Boolean = { true }): Entity? {
        var best: Entity? = null
        var bestDist = Int.MAX_VALUE
        for (other in teams) {
            if (other === team || other.defeated) continue
            for (u in other.units) {
                if (!u.alive) continue
                val d = maxDist(from, u.location)
                if (d <= radius && d < bestDist && filter(u.npc)) {
                    best = u.npc
                    bestDist = d
                }
            }
        }
        return best
    }

    /** Up to [count] enemy units within [radius] of [from] (and passing [filter]), nearest first. */
    fun nearestEnemies(team: Team, from: Location, radius: Int, count: Int, filter: (Entity) -> Boolean = { true }): List<Entity> {
        if (count <= 1) return listOfNotNull(nearestEnemy(team, from, radius, filter))
        return teams.asSequence().filter { it !== team && !it.defeated }.flatMap { it.units.asSequence() }
            .filter { it.alive && maxDist(from, it.location) <= radius && filter(it.npc) }
            .sortedBy { maxDist(from, it.location) }.take(count).map { it.npc as Entity }.toList()
    }

    /** The combat-triangle style of [entity]: a unit's own, nothing for players and everything else. */
    fun styleOf(entity: Entity): Style = unitOf(entity)?.kind?.style ?: Style.NONE

    /**
     * Where [player] comes back after dying: in front of their team's main town center (the oldest one
     * standing), or null when they are on no team or it has none. Called by the death code.
     */
    fun respawnSpot(player: Player): Location? {
        val team = teamOf(player) ?: return null
        val tc = team.townCenters().firstOrNull() ?: return null
        return tc.perimeter(map.toWorld(map.widthTiles / 2, map.heightTiles / 2), ring = 2).firstOrNull()
    }

    fun nearestEnemyBuilding(team: Team, from: Location, radius: Int): Building? =
        teams.filter { it !== team && !it.defeated }.flatMap { it.buildings }.filter { it.alive && it.distanceTo(from) <= radius }
            .minByOrNull { it.distanceTo(from) }

    fun unfinishedNear(team: Team, from: Location, radius: Int): Building? =
        team.buildings.filter { it.alive && !it.complete && it.distanceTo(from) <= radius }.minByOrNull { it.distanceTo(from) }

    /** The nearest finished, damaged building of [team] within [radius] of [from] (for workers repairing). */
    fun damagedNear(team: Team, from: Location, radius: Int): Building? =
        team.buildings.filter { it.damaged && it.distanceTo(from) <= radius }.minByOrNull { it.distanceTo(from) }

    /** Where the nearest enemy town center is, seen from [from] (units come out of buildings on that side). */
    fun enemyDirection(team: Team, from: Location): Location =
        teams.filter { it !== team }.flatMap { it.townCenters() }.minByOrNull { maxDist(from, it.centre) }?.centre
            ?: map.toWorld(map.widthTiles / 2, map.heightTiles / 2)

    fun arrowSource(team: Team): NPC = arrowSources.getValue(team)

    fun scheduleBuildingDamage(building: Building, amount: Int, source: Entity, delay: Int) {
        if (delay <= 0) building.damage(amount, source) else pendingDamage += PendingDamage(tick + delay, building, amount, source)
    }

    // ---- buildings ----

    /**
     * Why [kind] can't go at [origin] (its south-west corner) turned [rotation] quarters, or null if it fits: inside the
     * map, on open walkable ground, and at least [BUILDING_GAP] tiles from other buildings. Wall pieces may touch
     * each other and come within a tile of other buildings.
     */
    fun placementProblem(team: Team, kind: BuildingKind, origin: Location, rotation: Int = 0): String? {
        if (team.age < kind.minAge) return "${kind.displayName} needs ${AgeStep.name(kind.minAge)}: advance at your town center."
        val (w, h) = BuildingLooks.size(kind, rotation)
        val mapMinX = map.baseX + MAP_MARGIN
        val mapMinY = map.baseY + MAP_MARGIN
        val mapMaxX = map.baseX + map.widthTiles - 1 - MAP_MARGIN
        val mapMaxY = map.baseY + map.heightTiles - 1 - MAP_MARGIN
        if (origin.x < mapMinX || origin.y < mapMinY || origin.x + w - 1 > mapMaxX || origin.y + h - 1 > mapMaxY) {
            return "That's too close to the edge of the map."
        }
        val wall = kind.isWall
        for (other in teams.flatMap { it.buildings }) {
            if (!other.alive) continue
            val need = when {
                wall && other.kind.isWall -> 0
                wall || other.kind.isWall -> 1
                else -> BUILDING_GAP
            }
            val gapX = max(other.origin.x - (origin.x + w), origin.x - (other.origin.x + other.width))
            val gapY = max(other.origin.y - (origin.y + h), origin.y - (other.origin.y + other.height))
            if (gapX < need && gapY < need) return "That's too close to the $other."
        }
        var blocked = 0
        for (x in 0 until w) for (y in 0 until h) {
            if (!walkable(origin.x + x, origin.y + y, origin.z)) blocked++
        }
        if (blocked > 0) return "The ground there isn't clear ($blocked blocked tiles: trees, rocks or scenery)."
        return null
    }

    /** Puts down a building site for [team]. With [force], skips the placement checks (starting town centers). */
    fun placeBuilding(team: Team, kind: BuildingKind, origin: Location, force: Boolean = false, rotation: Int = 0): Building? {
        if (!force && placementProblem(team, kind, origin, rotation) != null) return null
        val b = Building(this, team, kind, origin, rotation and 3)
        team.buildings += b
        // Nobody may stand inside the footprint once it is blocked.
        for (u in teams.flatMap { it.units }) {
            if (b.contains(u.location.x, u.location.y)) b.perimeter(u.location).firstOrNull()?.let { u.npc.teleport(it) }
        }
        b.place()
        return b
    }

    /**
     * Lays a wall from [from] to [to]: one piece per tile, in a straight line along a row or column, or as a staircase
     * on a slant (so it has no diagonal gaps). Tiles where a piece can't go are skipped, so a wall can run up to
     * a building or close a gap between walls. At most [MAX_WALL_PIECES] pieces. Returns the sites, in order
     * from [from]; the caller pays.
     */
    fun wallLine(from: Location, to: Location): List<Location> {
        val out = ArrayList<Location>()
        var x = from.x
        var y = from.y
        val dx = abs(to.x - x)
        val dy = abs(to.y - y)
        val sx = Integer.signum(to.x - x)
        val sy = Integer.signum(to.y - y)
        var err = dx - dy
        out += Location.create(x, y, from.z)
        while ((x != to.x || y != to.y) && out.size < MAX_WALL_PIECES) {
            // Step along one axis at a time: a slanting wall becomes a staircase without corner gaps.
            if (y == to.y || (x != to.x && 2 * err > -dy)) {
                err -= dy
                x += sx
            } else {
                err += dx
                y += sy
            }
            out += Location.create(x, y, from.z)
        }
        return out
    }

    /** Puts down wall sites for [team] along [wallLine], where they fit. */
    fun placeWall(team: Team, from: Location, to: Location, pay: (Cost) -> Boolean): List<Building> {
        val kind = BuildingKind.WALL
        val out = ArrayList<Building>()
        for (spot in wallLine(from, to)) {
            if (placementProblem(team, kind, spot) != null) continue
            if (!pay(kind.cost)) break
            placeBuilding(team, kind, spot)?.let { out += it }
        }
        return out
    }

    fun onBuildingComplete(b: Building) {
        messageTeam(b.team, "${b.kind.displayName} finished.")
    }

    private var lastAttackWarning = HashMap<Team, Int>()

    fun onBuildingAttacked(b: Building, attacker: Entity?) {
        val last = lastAttackWarning[b.team] ?: -1000
        if (tick - last > 50) {
            lastAttackWarning[b.team] = tick
            messageTeam(b.team, "Your ${b.kind.displayName.lowercase()} is under attack!")
        }
    }

    fun onBuildingDestroyed(b: Building, attacker: Entity?) {
        broadcast("${b.team.coloured}'s ${b.kind.displayName.lowercase()} has been destroyed.")
    }

    // ---- selection (used by commands and, later, the client's RTS view) ----

    fun selection(player: Player): MutableList<RtsUnit> {
        val sel = selections.getOrPut(player.username.lowercase()) { ArrayList() }
        sel.removeAll { !it.alive }
        return sel
    }

    /**
     * Orders [units] to [dest] in a loose square formation, so they don't all pile onto one tile.
     * With [attack], they attack-move.
     */
    fun orderGroup(units: List<RtsUnit>, dest: Location, attack: Boolean) {
        val offsets = formation(units.size)
        // Nearest unit takes the nearest slot, roughly: sort both by distance to the destination.
        val sorted = units.sortedBy { maxDist(it.location, dest) }
        for ((i, u) in sorted.withIndex()) {
            val o = offsets[i]
            var spot = dest.transform(o.first, o.second, 0)
            if (!walkable(spot.x, spot.y, spot.z)) spot = dest
            u.order(if (attack && !u.kind.worker) RtsUnit.Order.AttackMove(spot) else RtsUnit.Order.Move(spot))
        }
    }

    /**
     * Right-click with workers: the job depends on what is there. An animal (or [npc]) is hunted, a carcass carved,
     * a tree or rock gathered; an own building is built if unfinished, farmed if a farm, or gets what they carry.
     * Anything else is a plain move. Returns what the workers were set to do, for messages and tests.
     */
    fun workAt(workers: List<RtsUnit>, tile: Location, npc: NPC? = null): String {
        if (workers.isEmpty()) return "nothing"
        val team = workers.first().team
        if (npc != null && economy.isAnimal(npc)) {
            for (w in workers) w.order(RtsUnit.Order.Gather(RtsUnit.Job.Hunt(npc)))
            return "hunt"
        }
        val carcass = economy.carcasses.filter { !it.empty && maxDist(it.location, tile) <= 1 }.minByOrNull { maxDist(it.location, tile) }
        if (carcass != null) {
            for (w in workers) w.order(RtsUnit.Order.Gather(RtsUnit.Job.Carve(carcass)))
            return "carve"
        }
        val node = economy.nodeAt(tile.x, tile.y, tile.z)
        if (node != null) {
            val resource = Yields.forScenery(node.id)!!.resource
            for (w in workers) w.order(RtsUnit.Order.Gather(RtsUnit.Job.Node(node.location, node.id, resource)))
            return resource.displayName
        }
        val b = team.buildings.firstOrNull { it.alive && it.contains(tile.x, tile.y) }
        if (b != null) return workOn(workers, b)
        orderGroup(workers, tile, attack = false)
        return "move"
    }

    /** Workers sent to their own building [b]: build it, farm it (one worker; the rest go home) or drop off there. */
    fun workOn(workers: List<RtsUnit>, b: Building): String {
        if (!b.complete) {
            for (w in workers) w.order(RtsUnit.Order.Build(b))
            return "build"
        }
        if (b.damaged) {
            for (w in workers) w.order(RtsUnit.Order.Repair(b))
            return "repair"
        }
        if (b.kind.farm) {
            val farmer = workers.minByOrNull { b.distanceTo(it.location) }!!
            farmer.order(RtsUnit.Order.Gather(RtsUnit.Job.Farm(b)))
            return "farm"
        }
        val spot = b.perimeter(workers.first().location).firstOrNull() ?: b.centre
        orderGroup(workers, spot, attack = false)
        return "move"
    }

    // ---- messages ----

    /**
     * Units standing on another unit's tile step onto the nearest free tile from which they can still do
     * their job (fight their target, build their site, guard their spot). The unit that got there first
     * stays; units that are walking are left alone until they stop.
     */
    fun spreadOut() {
        val all = teams.flatMap { t -> t.units.filter { it.alive && it.npc.isActive } }
        if (all.size < 2) return
        val occupied = HashSet<Long>()
        for (u in all) for (t in u.tiles()) occupied += key(t)
        val claimed = HashSet<Long>()
        for (u in all.sortedBy { it.npc.index }) {
            if (!u.settled) continue
            val tiles = u.tiles().map(::key)
            if (tiles.none { it in claimed }) {
                claimed += tiles
                continue
            }
            val spot = freeSpotNear(u, occupied, claimed) ?: continue
            val spotTiles = u.tiles(spot).map(::key)
            claimed += spotTiles
            occupied += spotTiles
            u.sidestepTo(spot)
        }
    }

    private fun freeSpotNear(u: RtsUnit, occupied: Set<Long>, claimed: Set<Long>): Location? {
        val from = u.location
        for (r in 1..SPREAD_RADIUS) {
            var best: Location? = null
            var bestD = Int.MAX_VALUE
            for (dx in -r..r) for (dy in -r..r) {
                if (max(abs(dx), abs(dy)) != r) continue
                val spot = from.transform(dx, dy, 0)
                if (!inMap(spot)) continue
                val tiles = u.tiles(spot)
                if (tiles.any { key(it) in claimed || key(it) in occupied || !walkable(it.x, it.y, it.z) }) continue
                if (!u.canStandAt(spot)) continue
                val d = dx * dx + dy * dy
                if (d < bestD) { best = spot; bestD = d }
            }
            if (best != null) return best
        }
        return null
    }

    private fun key(l: Location): Long = (l.x.toLong() shl 32) or (l.y.toLong() and 0xFFFFFFFFL)

    fun messageTeam(team: Team, message: String) {
        for (name in team.players) Repository.getPlayerByName(name)?.let { sendMessage(it, message) }
    }

    fun broadcast(message: String) {
        val names = teams.flatMap { it.players }.toSet()
        for (p in Repository.players) {
            if (p != null && (p.username.lowercase() in names || inMap(p.location))) sendMessage(p, message)
        }
    }

    fun inMap(loc: Location): Boolean =
        loc.x >= map.baseX && loc.y >= map.baseY && loc.x < map.baseX + map.widthTiles && loc.y < map.baseY + map.heightTiles

    companion object {
        const val START_WORKERS = 3
        /** Tiles between the town center and each starting tower, and how many tiles further out to try. */
        const val START_TOWER_GAP = 2
        const val START_TOWER_TRIES = 6
        const val REBUILD_TICKS = 200 // 2 minutes
        const val BUILDING_GAP = 2
        const val MAX_WALL_PIECES = 64
        const val MAP_MARGIN = 10
        const val BASE_RADIUS = 32
        private const val REGION_VIEWER = "rts:game"

        /** Ground a unit can stand on (no wall, object, water or other block). */
        /** How far a stacked unit looks for a free tile. */
        const val SPREAD_RADIUS = 4

        fun walkable(x: Int, y: Int, z: Int): Boolean {
            val flag = RegionManager.getClippingFlag(z, x, y)
            return flag != -1 && flag and 0x1280100 == 0
        }

        fun maxDist(a: Location, b: Location): Int = max(abs(a.x - b.x), abs(a.y - b.y))

        /** Slot offsets for a square formation of [n] units, centre first, one tile apart. */
        fun formation(n: Int): List<Pair<Int, Int>> {
            val out = ArrayList<Pair<Int, Int>>()
            var ring = 0
            while (out.size < n) {
                if (ring == 0) out += 0 to 0
                else for (dx in -ring..ring) for (dy in -ring..ring) {
                    if (max(abs(dx), abs(dy)) == ring) out += dx to dy
                }
                ring++
            }
            return out.take(n)
        }

        /** Team base centres (map-local) evenly round a circle, the first team in the west. */
        fun basePositions(teams: Int, size: Int): List<IntArray> {
            val c = size / 2.0
            val r = size * 0.34
            return (0 until teams).map { i ->
                val a = PI + 2 * PI * i / teams
                intArrayOf((c + r * cos(a)).roundToInt(), (c + r * sin(a)).roundToInt(), BASE_RADIUS)
            }
        }
    }
}
