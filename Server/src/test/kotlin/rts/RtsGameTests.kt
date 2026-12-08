package rts

import TestUtils
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import rts.game.BuildingKind
import rts.game.BuildingLooks
import rts.game.Designs
import rts.game.God
import rts.game.RtsGame
import rts.game.RtsGames
import rts.game.Research
import rts.game.RtsUnit
import rts.game.Style
import rts.game.UnitKind

class RtsGameTests {
    companion object {
        init { TestUtils.preTestSetup() }
    }

    @Test fun everyBuildingHasALookInEveryAge() {
        for (kind in BuildingKind.values()) for (god in God.values()) for (age in 1..Designs.AGES) {
            val look = BuildingLooks.finished(kind, god, age)
            println("$kind $god age $age: ${look.width}x${look.height}, ${look.parts.size} objects (${look.parts.groupingBy { it.role }.eachCount()})")
            Assertions.assertEquals(BuildingLooks.size(kind), look.width to look.height, "every look of $kind shares one footprint")
            if (kind.isWall || !Designs.designed(kind)) continue
            Assertions.assertTrue(look.parts.count { it.role == BuildingLooks.Role.WALL } >= 8, "$kind for $god in age $age has too few walls")
            Assertions.assertTrue(look.parts.any { it.role == BuildingLooks.Role.ROOF }, "$kind for $god in age $age has no roof")
        }
    }

    @Test fun looksHaveStagesDamageAndRuins() {
        val kind = BuildingKind.TOWN_CENTER
        val god = God.SARADOMIN
        fun parts(s: BuildingLooks.State) = BuildingLooks.parts(kind, god, 1, 0, s)
        val finished = parts(BuildingLooks.State.FINISHED)
        val stages = (1..3).map { parts(BuildingLooks.State(it, 0)) }
        val damage = (1..3).map { parts(BuildingLooks.State(0, it)) }
        val roofs = { l: List<BuildingLooks.LookPart> -> l.count { it.role == BuildingLooks.Role.ROOF } }
        val walls = { l: List<BuildingLooks.LookPart> -> l.count { it.role == BuildingLooks.Role.WALL } }
        Assertions.assertTrue(stages.all { s -> s.any { it.role == BuildingLooks.Role.SCAFFOLD } }, "every stage has scaffolds")
        Assertions.assertTrue(walls(stages[0]) < walls(stages[1]) && walls(stages[1]) < walls(stages[2]), "walls go up stage by stage")
        Assertions.assertTrue(stages.all { roofs(it) == 0 }, "no roof before it's finished")
        Assertions.assertTrue(roofs(finished) > roofs(damage[0]) && roofs(damage[0]) > roofs(damage[1]) && roofs(damage[1]) >= roofs(damage[2]), "the roof goes first")
        Assertions.assertEquals(0, damage[0].count { it.role == BuildingLooks.Role.FIRE }, "no fire above half health")
        Assertions.assertTrue(damage[2].count { it.role == BuildingLooks.Role.FIRE } > damage[1].count { it.role == BuildingLooks.Role.FIRE }, "more fire the lower it gets")
        val ruin = parts(BuildingLooks.State(0, 0, ruin = true))
        Assertions.assertTrue(ruin.any { it.role == BuildingLooks.Role.RUBBLE } && walls(ruin) < walls(finished))
    }

    @Test fun lookTurnsWithTheBuilding() {
        val kind = BuildingKind.BARRACKS
        val (w, h) = BuildingLooks.size(kind)
        Assertions.assertEquals(h to w, BuildingLooks.size(kind, 1))
        for (rot in 0..3) {
            val parts = BuildingLooks.parts(kind, God.ZAMORAK, 2, rot, BuildingLooks.State.FINISHED)
            val (rw, rh) = BuildingLooks.size(kind, rot)
            Assertions.assertTrue(parts.all { it.dx in 0 until rw && it.dy in 0 until rh }, "rotation $rot stays in its footprint")
        }
        // Four quarter turns are a whole turn.
        val base = BuildingLooks.finished(kind, God.ZAMORAK, 2)
        val once = BuildingLooks.rotate(base.parts, base.width, base.height, 1)
        val back = BuildingLooks.rotate(once, base.height, base.width, 3)
        Assertions.assertEquals(base.parts.toSet(), back.toSet())
    }

    @Test fun damagedBuildingIsRepairedAndChangesLook() {
        val game = newGame(seed = 15, ai = false)
        val team = game.teams[0]
        val tc = team.townCenters().first()
        tc.damage(tc.maxHealth * 8 / 10, null)
        Assertions.assertEquals(3, tc.lookState.damage, "below a quarter health it shows damage 3")
        for (w in team.units.filter { it.kind.worker }) w.order(RtsUnit.Order.Repair(tc))
        TestUtils.advanceTicks(60, false)
        Assertions.assertTrue(tc.lookState.damage < 3, "repairs mend the look (health ${tc.health}/${tc.maxHealth})")
        RtsGames.end()
    }

    @Test fun wallLineIsAStaircaseWithoutGaps() {
        val game = newGame(seed = 16, ai = false)
        val a = core.game.world.map.Location.create(100, 100, 0)
        for (to in listOf(a.transform(10, 0, 0), a.transform(0, -7, 0), a.transform(6, 9, 0), a.transform(-8, -3, 0))) {
            val line = game.wallLine(a, to)
            Assertions.assertEquals(to, line.last())
            for (i in 1 until line.size) {
                val d = kotlin.math.abs(line[i].x - line[i - 1].x) + kotlin.math.abs(line[i].y - line[i - 1].y)
                Assertions.assertEquals(1, d, "each piece touches the last along an edge: $line")
            }
        }
        RtsGames.end()
    }


    @Test fun twoUnitsFightToTheDeath() {
        val game = newGame(seed = 11, ai = false)
        val sara = game.teams[0]
        val zam = game.teams[1]
        val spot = sara.townCenters().first().perimeter(ring = 6).first()
        val a = game.spawnUnit(sara, UnitKind.WARRIOR, spot)
        val b = game.spawnUnit(zam, UnitKind.WARRIOR, spot.transform(3, 0, 0))
        a.order(RtsUnit.Order.Attack(RtsUnit.Target.OfEntity(b.npc)))
        TestUtils.advanceTicks(80, false)
        Assertions.assertTrue(!a.alive || !b.alive, "one warrior should be dead after 80 ticks (a=${a.npc.skills.lifepoints}, b=${b.npc.skills.lifepoints})")
        RtsGames.end()
    }

    @Test fun stackedUnitsSpreadOut() {
        val game = newGame(seed = 14, ai = false)
        val team = game.teams[0]
        val spot = team.townCenters().first().perimeter(ring = 6).first()
        val units = (0 until 5).map { game.spawnUnit(team, UnitKind.WARRIOR, spot) }
        TestUtils.advanceTicks(10, false)
        val tiles = units.map { it.location.x to it.location.y }
        println("Stacked warriors now at $tiles")
        Assertions.assertEquals(units.size, tiles.toSet().size, "every warrior should have its own tile: $tiles")
        Assertions.assertTrue(units.all { it.location.withinMaxnormDistance(spot, RtsGame.SPREAD_RADIUS) }, "they should stay close: $tiles")
        RtsGames.end()
    }

    @Test fun workersBuildAndBarracksTrains() {
        val game = newGame(seed = 12, ai = false)
        val team = game.teams[0]
        val tc = team.townCenters().first()
        val origin = findSpot(game, team, BuildingKind.BARRACKS, tc.centre)
        val b = game.placeBuilding(team, BuildingKind.BARRACKS, origin)!!
        for (w in team.units.filter { it.kind.worker }) w.order(RtsUnit.Order.Build(b))
        TestUtils.advanceTicks(120, false)
        Assertions.assertTrue(b.complete, "barracks should be finished (progress ${b.progress}/${b.kind.buildTicks})")
        Assertions.assertNull(b.enqueue(UnitKind.WARRIOR))
        TestUtils.advanceTicks(UnitKind.WARRIOR.trainTicks + 3, false)
        Assertions.assertEquals(1, team.units.count { it.kind == UnitKind.WARRIOR })
        RtsGames.end()
    }

    @Test fun combatTriangle() {
        Assertions.assertTrue(Style.MELEE.beats(Style.RANGED) && Style.RANGED.beats(Style.MAGIC) && Style.MAGIC.beats(Style.MELEE))
        Assertions.assertEquals(15, Style.MAGIC.damageAgainst(Style.MELEE, 10))
        Assertions.assertEquals(7, Style.MELEE.damageAgainst(Style.MAGIC, 10))
        Assertions.assertEquals(10, Style.MELEE.damageAgainst(Style.MELEE, 10))
        Assertions.assertEquals(10, Style.RANGED.damageAgainst(Style.NONE, 10))
        // Every fighting unit has a style, and each military building trains its own.
        Assertions.assertEquals(BuildingKind.BARRACKS, BuildingKind.trainerOf(UnitKind.WARRIOR))
        Assertions.assertEquals(BuildingKind.WIZARD_TOWER, BuildingKind.trainerOf(UnitKind.MAGE))
        Assertions.assertEquals(BuildingKind.FORTRESS, BuildingKind.trainerOf(UnitKind.KNIGHT))
    }

    @Test fun fortressAndWizardTowerTrain() {
        val game = newGame(seed = 17, ai = false)
        game.settings.deathmatch = true // about training, not prices
        for (team in game.teams) {
            val tc = team.townCenters().first()
            for ((kind, unit) in listOf(BuildingKind.FORTRESS to UnitKind.KNIGHT, BuildingKind.WIZARD_TOWER to UnitKind.MAGE)) {
                val b = game.placeBuilding(team, kind, findSpot(game, team, kind, tc.centre))!!
                b.completeNow()
                Assertions.assertNull(b.enqueue(unit))
            }
        }
        TestUtils.advanceTicks(UnitKind.KNIGHT.trainTicks + 3, false)
        for (team in game.teams) {
            Assertions.assertEquals(1, team.units.count { it.kind == UnitKind.KNIGHT }, "${team.name} knight")
            Assertions.assertEquals(1, team.units.count { it.kind == UnitKind.MAGE }, "${team.name} mage")
        }
        RtsGames.end()
    }

    @Test fun magesBeatWarriors() {
        val game = newGame(seed = 15, ai = false)
        val sara = game.teams[0]
        val zam = game.teams[1]
        val spot = sara.townCenters().first().perimeter(ring = 6).first()
        val mage = game.spawnUnit(sara, UnitKind.MAGE, spot)
        val warrior = game.spawnUnit(zam, UnitKind.WARRIOR, spot.transform(4, 0, 0))
        mage.order(RtsUnit.Order.Attack(RtsUnit.Target.OfEntity(warrior.npc)))
        TestUtils.advanceTicks(80, false)
        println("mage ${mage.npc.skills.lifepoints} hp, warrior ${warrior.npc.skills.lifepoints} hp")
        Assertions.assertTrue(mage.alive && !warrior.alive, "the mage should win against a warrior")
        RtsGames.end()
    }

    @Test fun everyTeamStartsWithFourTowers() {
        for (seed in 1L..12L) {
            val game = newGame(seed = seed, ai = false)
            for (team in game.teams) {
                Assertions.assertEquals(4, team.buildings.count { it.kind == BuildingKind.TOWER }, "seed $seed: ${team.name} should start with four towers")
            }
            RtsGames.end()
        }
    }

    @Test fun startingTowersShootOnceResearched() {
        val game = newGame(seed = 16, ai = false)
        for (team in game.teams) {
            val towers = team.buildings.filter { it.kind == BuildingKind.TOWER }
            Assertions.assertEquals(4, towers.size, "${team.name} should start with four towers")
            Assertions.assertTrue(towers.all { it.complete && !it.shoots })
        }
        val team = game.teams[0]
        val tower = team.buildings.first { it.kind == BuildingKind.TOWER }
        Assertions.assertNull(tower.startResearch(Research.WATCH_TOWERS))
        Assertions.assertNotNull(tower.startResearch(Research.WATCH_TOWERS), "can't research it twice at once")
        TestUtils.advanceTicks(Research.WATCH_TOWERS.ticks + 2, false)
        Assertions.assertTrue(Research.WATCH_TOWERS in team.researched)
        Assertions.assertTrue(team.buildings.filter { it.kind == BuildingKind.TOWER }.all { it.shoots })
        val enemy = game.spawnUnit(game.teams[1], UnitKind.WARRIOR, tower.perimeter(ring = 3).first())
        enemy.order(RtsUnit.Order.Move(enemy.location))
        TestUtils.advanceTicks(10, false)
        Assertions.assertTrue(enemy.npc.skills.lifepoints < UnitKind.WARRIOR.health, "the tower should have shot the warrior")
        RtsGames.end()
    }

    @Test fun trainingAtSeveralBuildingsSpreadsByShortestQueue() {
        val game = newGame(seed = 15, ai = false)
        game.settings.deathmatch = false
        val team = game.teams[0]
        val tc = team.townCenters().first()
        val a = game.placeBuilding(team, BuildingKind.BARRACKS, findSpot(game, team, BuildingKind.BARRACKS, tc.centre))!!
        val b = game.placeBuilding(team, BuildingKind.BARRACKS, findSpot(game, team, BuildingKind.BARRACKS, tc.centre))!!
        a.completeNow()
        b.completeNow()
        val cost = UnitKind.WARRIOR.cost
        team.food = 1000 * (cost.food + 1); team.wood = 1000 * (cost.wood + 1); team.gold = 1000 * (cost.gold + 1)
        // The town center can't train warriors: it is skipped, not an error.
        Assertions.assertNull(rts.game.RtsNet.queueAt(listOf(a, b, tc), UnitKind.WARRIOR, 4))
        Assertions.assertEquals(listOf(2, 2), listOf(a.queue.size, b.queue.size))
        Assertions.assertTrue(tc.queue.none { it == UnitKind.WARRIOR })

        // The emptier barracks fills up first, and running out of resources is reported once.
        a.queue.clear(); b.queue.clear()
        a.queue.addLast(UnitKind.WARRIOR); a.queue.addLast(UnitKind.WARRIOR)
        team.food = 3 * cost.food; team.wood = 3 * cost.wood; team.gold = 3 * cost.gold
        Assertions.assertNotNull(rts.game.RtsNet.queueAt(listOf(a, b), UnitKind.WARRIOR, 5))
        Assertions.assertEquals(listOf(3, 2), listOf(a.queue.size, b.queue.size))
        RtsGames.end()
    }

    @Test fun computerPlayersFightAWholeGame() {
        val game = newGame(seed = 13, ai = true)
        var ticks = 0
        while (game.state == RtsGame.State.RUNNING && ticks < 9000) {
            TestUtils.advanceTicks(100, false)
            ticks += 100
            if (ticks % 1000 == 0) {
                println("tick $ticks: " + game.teams.joinToString(" | ") { t ->
                    "${t.name} age ${t.age} ${t.food}F ${t.wood}W ${t.gold}G, ${t.units.count { it.alive }} units (" +
                        t.units.filter { it.alive }.groupingBy { u -> (u.order as? RtsUnit.Order.Gather)?.job?.let { j -> j::class.simpleName } ?: u.order::class.simpleName ?: "?" }.eachCount() + "), " + t.buildings.filter { it.alive }.joinToString { "${it.kind.name.lowercase()} ${it.health}/${it.maxHealth}" }
                })
            }
        }
        println("Game over after $ticks ticks, winner ${game.winner?.name}")
        Assertions.assertEquals(RtsGame.State.OVER, game.state, "an AI-vs-AI game should end within 9000 ticks")
        Assertions.assertNotNull(game.winner)
        RtsGames.end()
    }

    private fun newGame(seed: Long, ai: Boolean): RtsGame {
        val s = RtsGames.newLobby()
        s.seed = seed
        s.teams.forEach { it.ai = ai }
        return RtsGames.start(online = emptyList(), fillWithAi = ai)
    }

    private fun findSpot(game: RtsGame, team: rts.game.Team, kind: BuildingKind, near: core.game.world.map.Location): core.game.world.map.Location {
        val (tw, th) = BuildingLooks.size(kind)
        for (r in 10..70) for (dx in -r..r) for (dy in listOf(-r, r)) {
            val o = near.transform(dx - tw / 2, dy - th / 2, 0)
            if (game.placementProblem(team, kind, o) == null) return o
        }
        error("no spot for $kind")
    }
}
