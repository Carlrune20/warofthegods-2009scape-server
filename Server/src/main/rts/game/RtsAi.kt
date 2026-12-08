package rts.game

import core.game.world.map.Location

/**
 * A simple computer opponent, so one person can play the whole loop.
 *
 * Every few seconds it keeps a handful of workers, puts up a barracks, an archery range, a wizard tower,
 * a fortress and houses round its town center, researches Watch towers so its towers shoot, keeps its
 * military buildings training, defends its base, and sends
 * its army at the nearest enemy town center in waves that grow each time.
 */
class RtsAi(private val game: RtsGame, private val team: Team) {
    private var nextThink = 10
    private var waveSize = FIRST_WAVE
    private var attacking = false

    private val buildOrder = listOf(
        BuildingKind.BARRACKS, BuildingKind.HOUSE, BuildingKind.ARCHERY_RANGE, BuildingKind.HOUSE, BuildingKind.WIZARD_TOWER,
        BuildingKind.HOUSE, BuildingKind.FORTRESS,
    )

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
        val sites = team.buildings.filter { it.alive && !it.complete }
        // Idle workers (new ones, or ones whose builders died) finish the sites first.
        if (sites.isNotEmpty()) for (w in idleWorkers) w.order(RtsUnit.Order.Build(sites.minBy { it.distanceTo(w.location) }))
        if (sites.isEmpty() && idleWorkers.isNotEmpty()) {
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
            if (next != null && !tryBuild(next, tc.centre, idleWorkers) && next != BuildingKind.HOUSE &&
                team.populationCap(game.settings.unitCap) - team.population() < 4
            ) tryBuild(BuildingKind.HOUSE, tc.centre, idleWorkers) // no room for it yet: don't let housing stall

        }

        // Research: get the towers shooting once the barracks is up.
        if (Research.WATCH_TOWERS !in team.researched && team.researching(Research.WATCH_TOWERS) == null &&
            team.buildings.any { it.alive && it.complete && it.kind == BuildingKind.BARRACKS }
        ) {
            team.buildings.firstOrNull { it.alive && it.complete && it.kind == Research.WATCH_TOWERS.at && it.research == null }
                ?.startResearch(Research.WATCH_TOWERS)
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
        if (attacking && (army.size < 2 || army.none { it.order !is RtsUnit.Order.Idle } && !nearEnemyBuilding(idleArmy))) {
            // The wave is spent, or everyone is back home with nothing to do: the next wave may go.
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

    private fun nearEnemyBuilding(units: List<RtsUnit>): Boolean {
        val u = units.firstOrNull() ?: return false
        return game.teams.any { t -> t !== team && !t.defeated && t.buildings.any { it.alive && it.distanceTo(u.location) <= 30 } }
    }

    /** Finds a spot for [kind] in rings round [near] and sends up to three [workers] to build it. */
    private fun tryBuild(kind: BuildingKind, near: Location, workers: List<RtsUnit>): Boolean {
        if (workers.isEmpty()) return false
        if (!team.canAfford(kind.cost, game.settings.deathmatch)) return false
        val t = BuildingTemplates.get(kind, team.god)
        for (r in 10..60 step 3) {
            for (step in 0 until 16) {
                val a = Math.PI * 2 * step / 16 + r
                val cx = near.x + (Math.cos(a) * r).toInt()
                val cy = near.y + (Math.sin(a) * r).toInt()
                val origin = Location.create(cx - t.width / 2, cy - t.height / 2, near.z)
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
    }
}
