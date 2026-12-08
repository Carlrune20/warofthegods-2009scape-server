package rts

import TestUtils
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import rts.game.BuildingKind
import rts.game.BuildingTemplates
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

    @Test fun everyBuildingHasALook() {
        for (kind in BuildingKind.values()) for (god in God.values()) {
            val t = BuildingTemplates.get(kind, god)
            println("$kind $god: ${t.width}x${t.height}, ${t.parts.size} objects (${t.parts.groupingBy { it.stage }.eachCount()})")
            Assertions.assertTrue(t.parts.count { it.stage == 0 } >= 8, "$kind for $god has too few walls")
        }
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
        val t = BuildingTemplates.get(kind, team.god)
        for (r in 10..70) for (dx in -r..r) for (dy in listOf(-r, r)) {
            val o = near.transform(dx - t.width / 2, dy - t.height / 2, 0)
            if (game.placementProblem(team, kind, o) == null) return o
        }
        error("no spot for $kind")
    }
}
