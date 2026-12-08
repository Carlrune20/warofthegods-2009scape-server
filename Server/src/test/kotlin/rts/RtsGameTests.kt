package rts

import TestUtils
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import rts.game.BuildingKind
import rts.game.BuildingTemplates
import rts.game.God
import rts.game.RtsGame
import rts.game.RtsGames
import rts.game.RtsUnit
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
                    "${t.name} ${t.units.count { it.alive }} units, " + t.buildings.filter { it.alive }.joinToString { "${it.kind.name.lowercase()} ${it.health}/${it.maxHealth}" }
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
        for (r in 10..40) for (dx in -r..r) for (dy in listOf(-r, r)) {
            val o = near.transform(dx - t.width / 2, dy - t.height / 2, 0)
            if (game.placementProblem(team, kind, o) == null) return o
        }
        error("no spot for $kind")
    }
}
