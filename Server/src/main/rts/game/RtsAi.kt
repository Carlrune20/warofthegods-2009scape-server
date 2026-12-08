package rts.game

import core.game.world.map.Location

/**
 * A simple computer opponent, so one person can play the whole loop.
 *
 * Every few seconds it keeps its workers gathering food, wood and gold, puts up a storehouse, a barracks, an
 * archery range, a wizard tower, a fortress and houses round its town center, advances to Age II and works two
 * farms, researches Watch towers so its towers shoot, keeps its military buildings training, defends its base, and sends
 * its army at the nearest enemy town center in waves that grow each time.
 */
class RtsAi(private val game: RtsGame, private val team: Team) {
    private var nextThink = 10
    private var waveSize = FIRST_WAVE
    private var attacking = false

    private val buildOrder = listOf(
        BuildingKind.STOREHOUSE, BuildingKind.BARRACKS, BuildingKind.HOUSE, BuildingKind.ARCHERY_RANGE, BuildingKind.HOUSE,
        BuildingKind.WIZARD_TOWER, BuildingKind.FARM, BuildingKind.FARM, BuildingKind.HOUSE, BuildingKind.FORTRESS,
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

        // Advance to the next age once there's food to spare.
        if (game.tick >= AGE_UP_TICK) tc.startAgeUp()

        // Buildings: follow the build order (skipping what needs a later age), then add houses when housing runs short.
        val idleWorkers = workers.filter { it.order is RtsUnit.Order.Idle }
        val sites = team.buildings.filter { it.alive && !it.complete }
        // Idle workers (new ones, or ones whose builders died) finish the sites first.
        if (sites.isNotEmpty()) for (w in idleWorkers) w.order(RtsUnit.Order.Build(sites.minBy { it.distanceTo(w.location) }))
        val builders = idleWorkers.ifEmpty { workers.filter { it.order is RtsUnit.Order.Gather && (it.order as RtsUnit.Order.Gather).job !is RtsUnit.Job.Farm }.take(2) }
        if (sites.isEmpty() && builders.isNotEmpty()) {
            val have = team.buildings.filter { it.alive }.groupingBy { it.kind }.eachCount()
            val cap = team.populationCap(game.settings.unitCap)
            var next: BuildingKind? = null
            if (cap - team.population() < 4 && cap < game.settings.unitCap && (have[BuildingKind.STOREHOUSE] ?: 0) > 0) {
                next = BuildingKind.HOUSE
            } else {
                // The first building of the order we haven't got and can pay for now.
                val needed = HashMap<BuildingKind, Int>()
                for (k in buildOrder) {
                    needed.merge(k, 1, Int::plus)
                    if (k.minAge > team.age || (have[k] ?: 0) >= needed.getValue(k)) continue
                    if (!team.canAfford(k.cost, game.settings.deathmatch)) continue
                    next = k
                    break
                }
            }
            if (next != null && !tryBuild(next, near(next, tc), builders) && next != BuildingKind.HOUSE &&
                cap - team.population() < 4 && cap < game.settings.unitCap
            ) tryBuild(BuildingKind.HOUSE, tc.centre, builders) // no room for it yet: don't let housing stall
        }

        // Research: get the towers shooting once the barracks is up.
        if (Research.WATCH_TOWERS !in team.researched && team.researching(Research.WATCH_TOWERS) == null &&
            team.buildings.any { it.alive && it.complete && it.kind == BuildingKind.BARRACKS }
        ) {
            team.buildings.firstOrNull { it.alive && it.complete && it.kind == Research.WATCH_TOWERS.at && it.research == null }
                ?.startResearch(Research.WATCH_TOWERS)
        }

        // Repairs: two workers (idle, or gathering but not farming) per damaged building, at most six at once, and
        // not while enemies are close.
        val repairing = workers.count { it.order is RtsUnit.Order.Repair }
        if (repairing < MAX_REPAIRERS) {
            val spare = workers.filter {
                val o = it.order
                o is RtsUnit.Order.Idle || o is RtsUnit.Order.Gather && o.job !is RtsUnit.Job.Farm
            }.toMutableList()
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

        // Everyone else gathers.
        for (w in workers.filter { it.order is RtsUnit.Order.Idle }) gather(w, workers)

        // Training: keep two in every military queue, except while saving food for the next age (every unit costs
        // food, and farms only come with Age II), unless the base is under attack.
        val nextAge = AgeStep.after(team.age)
        val saving = nextAge != null && game.tick >= AGE_UP_TICK && team.buildings.none { it.alive && it.ageUp != null } &&
            !team.canAfford(nextAge.cost, game.settings.deathmatch) &&
            team.buildings.none { it.alive && game.nearestEnemy(team, it.centre, it.width / 2 + DEFEND_RADIUS) != null }
        if (!saving) for (b in team.buildings) {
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

    /** Where to put [kind]: a storehouse goes by the nearest rocks, if they are far from the town center. */
    private fun near(kind: BuildingKind, tc: Building): Location =
        if (kind == BuildingKind.STOREHOUSE) {
            game.economy.nearestNode(Resource.GOLD, tc.centre, GOLD_SEARCH_RADIUS)?.location?.takeIf { RtsGame.maxDist(it, tc.centre) > 30 } ?: tc.centre
        } else tc.centre

    /** Sends idle worker [w] to the resource its team has fewest workers on (food and wood twice as many as gold). */
    private fun gather(w: RtsUnit, workers: List<RtsUnit>) {
        val on = workers.mapNotNull { (it.order as? RtsUnit.Order.Gather)?.job?.resource }.groupingBy { it }.eachCount()
        val weights = mapOf(Resource.FOOD to 2.0, Resource.WOOD to 2.0, Resource.GOLD to 1.0)
        for (r in Resource.values().sortedBy { (on[it] ?: 0) / weights.getValue(it) }) {
            val job: RtsUnit.Job? = when (r) {
                Resource.FOOD -> {
                    val farm = team.buildings.firstOrNull { it.alive && it.complete && it.kind.farm && (it.farmer == null || !it.farmer!!.alive) }
                    if (farm != null) RtsUnit.Job.Farm(farm)
                    else when (val f = game.economy.nearestFood(w.location, SEARCH_RADIUS)) {
                        is Carcass -> RtsUnit.Job.Carve(f)
                        is core.game.node.entity.npc.NPC -> RtsUnit.Job.Hunt(f)
                        else -> null
                    }
                }
                else -> game.economy.nearestNode(r, w.location, if (r == Resource.GOLD) GOLD_SEARCH_RADIUS else SEARCH_RADIUS)
                    ?.let { RtsUnit.Job.Node(it.location, it.id, r) }
            }
            if (job != null) {
                w.order(RtsUnit.Order.Gather(job))
                return
            }
        }
    }

    /** Finds a spot for [kind] in rings round [near] and sends up to three [workers] to build it. */
    private fun tryBuild(kind: BuildingKind, near: Location, workers: List<RtsUnit>): Boolean {
        if (workers.isEmpty()) return false
        if (!team.canAfford(kind.cost, game.settings.deathmatch)) return false
        val (tw, th) = BuildingLooks.size(kind)
        for (r in 10..60 step 3) {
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
        const val WORKERS = 12
        /** How far a computer worker looks for something to gather. */
        const val SEARCH_RADIUS = 40
        /** Rocks are few, in mines: look further for them. */
        const val GOLD_SEARCH_RADIUS = 100
        /** Not before a minute and a half in. */
        const val AGE_UP_TICK = 150
        const val FIRST_WAVE = 6
        /** No attack waves before this (300 ticks is three minutes). */
        const val FIRST_ATTACK_TICK = 300
        const val MAX_WAVE = 20
        const val DEFEND_RADIUS = 14
        const val MAX_REPAIRERS = 6
    }
}
