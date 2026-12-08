package rts

import TestUtils
import core.game.node.item.Item
import core.game.node.scenery.Scenery
import core.game.world.map.Location
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.rs09.consts.Items
import rts.game.AgeStep
import rts.game.BuildingKind
import rts.game.BuildingTemplates
import rts.game.Carcass
import rts.game.Economy
import rts.game.Resource
import rts.game.RtsGame
import rts.game.RtsGames
import rts.game.RtsUnit
import rts.game.Team
import rts.game.UnitKind
import rts.game.Yields

class RtsEconomyTests {
    companion object {
        init { TestUtils.preTestSetup() }
    }

    @Test fun logsAndOresAddUpToWhatAWorkerGets() {
        val normal = Yields.forItem(Items.LOGS_1511)!!
        Assertions.assertEquals(5, normal.items)
        Assertions.assertEquals(30, normal.value)
        Assertions.assertEquals(150, normal.total)
        Assertions.assertEquals(normal, Yields.forScenery(1276), "a normal tree gives normal logs")
        Assertions.assertEquals(Yields.forItem(Items.OAK_LOGS_1521), Yields.forScenery(1281))
        for (list in listOf(Yields.LOGS, Yields.ORES)) {
            for ((a, b) in list.zip(list.drop(1))) {
                Assertions.assertTrue(b.value >= a.value && b.total >= a.total, "better tiers are worth more: ${a.item} then ${b.item}")
            }
        }
        Assertions.assertEquals(Resource.GOLD, Yields.forScenery(2090)!!.resource, "copper rocks give gold")
        Assertions.assertNotNull(Yields.forItem(Yields.noted(Items.LOGS_1511)), "noted logs sell too")
    }

    @Test fun workersChopATreeUntilItIsGoneForGood() {
        val game = newGame(seed = 21)
        val team = game.teams[0]
        val tc = team.townCenters().first()
        val tree = game.economy.nearestNode(Resource.WOOD, tc.centre, 60)!!
        Assertions.assertEquals(150, game.economy.left(tree))
        val workers = team.units.filter { it.kind.worker }
        val woodBefore = team.wood
        Assertions.assertEquals("wood", game.workAt(workers, tree.location))
        runUntil(1500) { game.economy.nodeAt(tree.location, tree.id) == null }
        Assertions.assertNull(game.economy.nodeAt(tree.location, tree.id), "the tree should be chopped down")
        Assertions.assertNull(core.game.world.map.RegionManager.getObject(tree.location), "no stump is left")
        TestUtils.advanceTicks(150, false)
        println("Team wood ${team.wood} (was $woodBefore), workers ${workers.map { it.order }}")
        Assertions.assertTrue(team.wood - woodBefore >= 140, "the tree's wood should be in the stock (${team.wood - woodBefore})")
        Assertions.assertTrue(workers.any { (it.order as? RtsUnit.Order.Gather)?.job is RtsUnit.Job.Node }, "workers move on to the next tree")
        RtsGames.end()
    }

    @Test fun workersMineARockAndCarryGoldToAStorehouse() {
        val game = newGame(seed = 22)
        val team = game.teams[0]
        val rock = game.economy.nearestNode(Resource.GOLD, team.start, 200)!!
        val store = game.placeBuilding(team, BuildingKind.STOREHOUSE, findSpot(game, team, BuildingKind.STOREHOUSE, rock.location))!!
        store.completeNow()
        Assertions.assertNotNull(store.chest, "a storehouse has a sell chest")
        val spot = RtsUnit.ring(rock.location, rock.sizeX, rock.sizeY, rock.location).first()
        val workers = (0 until 3).map { game.spawnUnit(team, UnitKind.WORKER, spot) }
        val total = game.economy.left(rock)
        val goldBefore = team.gold
        game.workAt(workers, rock.location)
        runUntil(1500) { game.economy.nodeAt(rock.location, rock.id) == null }
        Assertions.assertNull(game.economy.nodeAt(rock.location, rock.id), "the rock should be mined out")
        TestUtils.advanceTicks(120, false)
        println("Rock held $total; team gold ${team.gold} (was $goldBefore)")
        Assertions.assertTrue(team.gold - goldBefore >= total - 3 * RtsUnit.CARRY, "most of the rock's gold should be in the stock")
        RtsGames.end()
    }

    @Test fun workersHuntAnimalsByTheTownCenter() {
        val game = newGame(seed = 23)
        val team = game.teams[0]
        val tc = team.townCenters().first()
        val near = game.economy.animals.keys.filter { RtsGame.maxDist(it.location, tc.centre) < 30 }
        Assertions.assertTrue(near.size >= 10, "chickens and cows graze by the town center (${near.size})")
        val workers = team.units.filter { it.kind.worker }
        val animal = near.minByOrNull { RtsGame.maxDist(it.location, tc.centre) }!!
        val foodBefore = team.food
        Assertions.assertEquals("hunt", game.workAt(workers, animal.location, animal))
        TestUtils.advanceTicks(400, false)
        println("Food ${team.food} (was $foodBefore); carcasses ${game.economy.carcasses.map { "${it.kind} ${it.food}" }}")
        Assertions.assertFalse(animal.isActive && game.economy.isAnimal(animal), "the animal should be dead")
        Assertions.assertTrue(team.food - foodBefore >= 60, "hunting should bring in food (${team.food - foodBefore})")
        RtsGames.end()
    }

    @Test fun farmsNeedAgeTwoAndOneWorkerFarmsForever() {
        val game = newGame(seed = 24)
        val team = game.teams[0]
        val tc = team.townCenters().first()
        val farmSpot = findSpot(game, team, BuildingKind.FARM, tc.centre, ignoreAge = true)
        Assertions.assertTrue(game.placementProblem(team, BuildingKind.FARM, farmSpot)!!.contains("Age II"))
        team.food = 300
        Assertions.assertNotNull(tc.startAgeUp(), "Age II costs 400 food")
        team.food = 400
        Assertions.assertNull(tc.startAgeUp())
        Assertions.assertEquals(0, team.food)
        TestUtils.advanceTicks(AgeStep.after(1)!!.ticks + 2, false)
        Assertions.assertEquals(2, team.age)
        Assertions.assertNull(game.placementProblem(team, BuildingKind.FARM, farmSpot))
        val farm = game.placeBuilding(team, BuildingKind.FARM, farmSpot)!!
        val workers = team.units.filter { it.kind.worker }
        game.workOn(workers, farm)
        runUntil(300) { farm.complete }
        Assertions.assertTrue(farm.complete)
        TestUtils.advanceTicks(20, false)
        val farmers = workers.filter { (it.order as? RtsUnit.Order.Gather)?.job is RtsUnit.Job.Farm }
        Assertions.assertEquals(1, farmers.size, "one builder stays to farm: ${workers.map { it.order }}")
        val food = team.food
        TestUtils.advanceTicks(80, false)
        Assertions.assertEquals(food + 10 * RtsUnit.FARM_AMOUNT, team.food, "5 food every 8 ticks")
        RtsGames.end()
    }

    @Test fun playersCutFiveLogsAndSellThemForTheTree() {
        val game = newGame(seed = 25)
        val team = game.teams[0]
        val tree = game.economy.nearestNode(Resource.WOOD, team.start, 60)!!
        Assertions.assertEquals(1511, game.economy.let { Yields.forScenery(tree.id)!!.item })
        repeat(4) { Assertions.assertEquals(false, game.economy.playerHarvested(tree, Items.LOGS_1511)) }
        Assertions.assertEquals(true, game.economy.playerHarvested(tree, Items.LOGS_1511), "the fifth log fells it")
        Assertions.assertNull(game.economy.nodeAt(tree.location, tree.id))

        val player = TestUtils.getMockPlayer("rtsseller")
        team.players += player.username.lowercase()
        player.inventory.add(Item(Items.LOGS_1511, 5))
        player.inventory.add(Item(Items.IRON_ORE_440, 2))
        val wood = team.wood
        val gold = team.gold
        game.economy.sell(player, team)
        Assertions.assertEquals(wood + 150, team.wood)
        Assertions.assertEquals(gold + 2 * Yields.forItem(Items.IRON_ORE_440)!!.value, team.gold)
        Assertions.assertEquals(0, player.inventory.getAmount(Items.LOGS_1511))
        val chest = team.townCenters().first().chest!!
        Assertions.assertEquals(Economy.CHEST_ID, chest.id)
        Assertions.assertSame(team.townCenters().first(), game.economy.chestOwner(chest.location))
        RtsGames.end()
    }

    private fun runUntil(maxTicks: Int, done: () -> Boolean) {
        var t = 0
        while (t < maxTicks && !done()) {
            TestUtils.advanceTicks(10, false)
            t += 10
        }
    }

    private fun newGame(seed: Long): RtsGame {
        val s = RtsGames.newLobby()
        s.seed = seed
        s.teams.forEach { it.ai = false }
        return RtsGames.start(online = emptyList(), fillWithAi = false)
    }

    private fun findSpot(game: RtsGame, team: Team, kind: BuildingKind, near: Location, ignoreAge: Boolean = false): Location {
        val t = BuildingTemplates.get(kind, team.god)
        val age = team.age
        if (ignoreAge) team.age = 9
        try {
            for (r in 4..60) for (dx in -r..r) for (dy in listOf(-r, r)) {
                val o = near.transform(dx - t.width / 2, dy - t.height / 2, 0)
                if (game.placementProblem(team, kind, o) == null) return o
            }
        } finally {
            team.age = age
        }
        error("no spot for $kind")
    }
}
