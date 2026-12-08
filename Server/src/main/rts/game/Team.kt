package rts.game

import core.game.node.entity.player.Player
import core.game.world.map.Location

/**
 * One side of a game. Players are kept by username so a player who relogs stays on their team.
 */
class Team(val index: Int, val god: God) {
    val name: String get() = god.displayName + if (sameGodIndex > 0) " ${sameGodIndex + 1}" else ""

    /** 0 for the first team of this god in the game, 1 for the second and so on. */
    var sameGodIndex = 0

    val players = LinkedHashSet<String>()

    /** The computer plays this team. */
    var ai = false

    var food = 200
    var wood = 200
    var gold = 100
    var favor = 0

    /** The team's age: 1 is Age I. Advancing happens at a town center ([Building.startAgeUp]); every building's look follows it ([BuildingLooks]). */
    var age = 1

    /** The town center the team started on. */
    lateinit var start: Location

    var defeated = false

    /** Game tick at which the team is defeated unless it has a town center again, or -1. */
    var noTownCenterDeadline = -1

    /** Research the team has finished. */
    val researched = HashSet<Research>()

    val units = ArrayList<RtsUnit>()
    val buildings = ArrayList<Building>()

    val coloured: String get() = "<col=${god.chatColour}>$name</col>"

    fun townCenters(): List<Building> = buildings.filter { it.kind == BuildingKind.TOWN_CENTER && it.alive }

    /** The building where [research] is under way, or null. */
    fun researching(research: Research): Building? = buildings.firstOrNull { it.alive && it.research == research }

    /** Population room: town centers and houses that are finished, up to the game's unit cap. */
    fun populationCap(unitCap: Int): Int = buildings.filter { it.alive && it.complete }.sumOf { it.kind.population }.coerceAtMost(unitCap)

    /** Units alive plus units being trained (a unit in training already takes its room). */
    fun population(): Int = units.count { it.alive } + buildings.count { it.alive && it.training != null }

    fun canAfford(cost: Cost, infinite: Boolean): Boolean =
        infinite || (food >= cost.food && wood >= cost.wood && gold >= cost.gold && favor >= cost.favor)

    fun pay(cost: Cost, infinite: Boolean): Boolean {
        if (!canAfford(cost, infinite)) return false
        if (!infinite) {
            food -= cost.food
            wood -= cost.wood
            gold -= cost.gold
            favor -= cost.favor
        }
        return true
    }

    fun refund(cost: Cost, infinite: Boolean) {
        if (infinite) return
        food += cost.food
        wood += cost.wood
        gold += cost.gold
        favor += cost.favor
    }

    fun add(resource: Resource, amount: Int) {
        when (resource) {
            Resource.FOOD -> food += amount
            Resource.WOOD -> wood += amount
            Resource.GOLD -> gold += amount
        }
    }

    fun amount(resource: Resource): Int = when (resource) {
        Resource.FOOD -> food
        Resource.WOOD -> wood
        Resource.GOLD -> gold
    }

    fun has(player: Player): Boolean = player.username.lowercase() in players

    fun resourcesText(infinite: Boolean): String =
        if (infinite) "unlimited resources" else "$food food, $wood wood, $gold gold, $favor favor"
}
