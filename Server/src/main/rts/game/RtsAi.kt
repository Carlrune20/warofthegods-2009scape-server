package rts.game

import core.game.world.map.Location

/**
 * A simple computer opponent, so one person can play the whole loop.
 *
 * Every few seconds it keeps a handful of workers, puts up a barracks, an archery range, stables and
 * houses round its town center, keeps its military buildings training, defends its base, and sends
 * its army at the nearest enemy town center in waves that grow each time.
 */
class RtsAi(private val game: RtsGame, private val team: Team) {
    private var nextThink = 10
    private var waveSize = FIRST_WAVE
    private var attacking = false

    private val buildOrder = listOf(BuildingKind.BARRACKS, BuildingKind.HOUSE, BuildingKind.ARCHERY_RANGE, BuildingKind.HOUSE, BuildingKind.STABLES)

    fun tick() {
        if (game.tick < nextThink || team.defeated) return
        nextThink = game.tick + THINK_TICKS
        val tc = team.townCenters().firstOrNull()
        val workers = team.units.filter { it.alive && it.kind.worker }
        val army = team.units.filter { it.alive && !it.kind.worker }

        // Workers.
        if (tc != null && workers.size + tc.queue.size + (if (tc.training != null) 1 else 0) < WORKERS) tc.enqueue(UnitKind.WORKER)

        // Rebuild a town center first if it was lost.
        if (tc == null) {
            if (team.buildings.none { it.alive && it.kind == BuildingKind.TOWN_CENTER }) tryBuild(BuildingKind.TOWN_CENTER, team.start, workers)
            return
        }

        // Buildings: follow the build order, then add houses when housing runs short.
        val idleWorkers = workers.filter { it.order is RtsUnit.Order.Idle }
        val sites = team.buildings.count { it.alive && !it.complete }
        if (sites == 0 && idleWorkers.isNotEmpty()) {
            val have = team.buildings.filter { it.alive }.groupingBy { it.kind }.eachCount()
            val needed = HashMap<BuildingKind, Int>()
            var next: BuildingKind? = null
            for (k in buildOrder) {
                needed.merge(k, 1, Int::plus)
                if ((have[k] ?: 0) < needed.getValue(k)) { next = k; break }
            }
            if (next == null && team.populationCap(game.settings.unitCap) - team.population() < 4 &&
                team.populationCap(game.settings.unitCap) < game.settings.unitCap
            ) next = BuildingKind.HOUSE
            if (next != null) tryBuild(next, tc.centre, idleWorkers)
        }

        // Repairs: two idle workers per damaged building, at most six at once, and not while enemies are close.
        val repairing = workers.count { it.order is RtsUnit.Order.Repair }
        if (repairing < MAX_REPAIRERS) {
            val spare = workers.filter { it.order is RtsUnit.Order.Idle }.toMutableList()
            for (b in team.buildings.filter { it.damaged }) {
                if (spare.isEmpty() || workers.count { it.order is RtsUnit.Order.Repair } >= MAX_REPAIRERS) break
                if (game.nearestEnemy(team, b.centre, b.width / 2 + DEFEND_RADIUS) != null) continue
                val already = workers.count { (it.order as? RtsUnit.Order.Repair)?.building === b }
                repeat(2 - already) {
                    val w = spare.minByOrNull { b.distanceTo(it.location) } ?: return@repeat
                    spare.remove(w)
                    w.order(RtsUnit.Order.Repair(b))
                }
            }
        }

        // Training: keep two in every military queue.
        for (b in team.buildings) {
            if (!b.alive || !b.complete || b.kind == BuildingKind.TOWN_CENTER) continue
            val kind = b.kind.trains.firstOrNull() ?: continue
            if (b.queue.size < 2) b.enqueue(kind)
        }

        // Defence: anything hostile near our buildings draws the army.
        val threat = team.buildings.filter { it.alive }.firstNotNullOfOrNull { game.nearestEnemy(team, it.centre, it.width / 2 + DEFEND_RADIUS) }
        if (threat != null && !attacking) {
            game.orderGroup(army.filter { it.order is RtsUnit.Order.Idle }, threat.location, attack = true)
            return
        }

        // Attack in waves.
        val idleArmy = army.filter { it.order is RtsUnit.Order.Idle }
        if (attacking && army.size < 2) {
            attacking = false
        }
        // A few minutes of peace first, so a new player can get going.
        if (idleArmy.size >= waveSize && game.tick >= FIRST_ATTACK_TICK) {
            val target = game.teams.filter { it !== team && !it.defeated }.flatMap { it.buildings.filter { b -> b.alive } }
                .minByOrNull { b -> b.distanceTo(tc.centre) + if (b.kind == BuildingKind.TOWN_CENTER) 0 else 30 } ?: return
            game.orderGroup(idleArmy, target.perimeter(tc.centre, ring = 2).firstOrNull() ?: target.centre, attack = true)
            attacking = true
            waveSize = minOf(waveSize + 2, MAX_WAVE)
        } else if (attacking) {
            // Units that reached the target area with nothing left to fight push on to the next building.
            val target = game.teams.filter { it !== team && !it.defeated }.flatMap { it.buildings.filter { b -> b.alive } }
                .minByOrNull { b -> idleArmy.firstOrNull()?.let { u -> b.distanceTo(u.location) } ?: 0 }
            if (target != null && idleArmy.isNotEmpty() && idleArmy.first().location.withinMaxnormDistance(target.centre, 30)) {
                for (u in idleArmy) u.order(RtsUnit.Order.Attack(RtsUnit.Target.OfBuilding(target)))
            }
        }
    }

    /** Finds a spot for [kind] in rings round [near] and sends up to three [workers] to build it. */
    private fun tryBuild(kind: BuildingKind, near: Location, workers: List<RtsUnit>): Boolean {
        if (workers.isEmpty()) return false
        if (!team.canAfford(kind.cost, game.settings.deathmatch)) return false
        val (tw, th) = BuildingLooks.size(kind)
        for (r in 10..40 step 3) {
            for (step in 0 until 16) {
                val a = Math.PI * 2 * step / 16 + r
                val cx = near.x + (Math.cos(a) * r).toInt()
                val cy = near.y + (Math.sin(a) * r).toInt()
                val origin = Location.create(cx - tw / 2, cy - th / 2, near.z)
                if (game.placementProblem(team, kind, origin) != null) continue
                if (!team.pay(kind.cost, game.settings.deathmatch)) return false
                val b = game.placeBuilding(team, kind, origin) ?: return false
                for (w in workers.sortedBy { RtsGame.maxDist(it.location, origin) }.take(3)) w.order(RtsUnit.Order.Build(b))
                return true
            }
        }
        return false
    }

    companion object {
        const val THINK_TICKS = 5
        const val WORKERS = 5
        const val FIRST_WAVE = 6
        /** No attack waves before this (300 ticks is three minutes). */
        const val FIRST_ATTACK_TICK = 300
        const val MAX_WAVE = 20
        const val DEFEND_RADIUS = 14
        const val MAX_REPAIRERS = 6
    }
}
