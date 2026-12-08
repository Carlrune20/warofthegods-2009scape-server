package rts.game

import content.global.skill.gather.mining.MiningNode
import content.global.skill.gather.woodcutting.WoodcuttingNode
import core.cache.def.impl.ItemDefinition
import core.game.node.entity.Entity
import core.game.node.entity.combat.DeathTask
import core.game.node.entity.npc.NPC
import core.game.node.entity.npc.NPCBehavior
import core.game.node.entity.player.Player
import core.game.node.item.Item
import core.game.node.scenery.Layer
import core.game.node.scenery.Scenery
import core.game.node.scenery.SceneryBuilder
import core.game.world.map.Location
import core.game.world.map.RegionManager
import org.rs09.consts.Items
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** The gathered resources. Favor is granted, not gathered, so it has no place here. */
enum class Resource(val displayName: String) {
    FOOD("food"), WOOD("wood"), GOLD("gold");
}

/**
 * What one kind of tree or rock is worth.
 *
 * A player who cuts or mines it gets [items] of [item], and each sells at a chest shop for [value] of
 * [resource]. A worker gathers the same [total] straight from it. Both draw from one pool per tree or rock, so
 * what a player takes, a worker can't, and the other way round.
 */
class Yield(val resource: Resource, val item: Int, val items: Int, val value: Int) {
    val total: Int get() = items * value
}

object Yields {
    /** Logs: a normal tree is 5 logs of 30 wood. Better trees hold more, and each log is worth more. */
    val LOGS = listOf(
        Yield(Resource.WOOD, Items.LOGS_1511, 5, 30), // 150
        Yield(Resource.WOOD, Items.OAK_LOGS_1521, 6, 50), // 300
        Yield(Resource.WOOD, Items.WILLOW_LOGS_1519, 6, 70), // 420
        Yield(Resource.WOOD, Items.TEAK_LOGS_6333, 6, 80), // 480
        Yield(Resource.WOOD, Items.MAPLE_LOGS_1517, 5, 120), // 600
        Yield(Resource.WOOD, Items.MAHOGANY_LOGS_6332, 5, 150), // 750
        Yield(Resource.WOOD, Items.YEW_LOGS_1515, 5, 200), // 1000
        Yield(Resource.WOOD, Items.MAGIC_LOGS_1513, 4, 400), // 1600
    )

    /** Ores: copper and tin are 5 ores of 30 gold, like a normal tree. Better rocks hold more, worth more each. */
    val ORES = listOf(
        Yield(Resource.GOLD, Items.CLAY_434, 5, 20), // 100
        Yield(Resource.GOLD, Items.COPPER_ORE_436, 5, 30), // 150
        Yield(Resource.GOLD, Items.TIN_ORE_438, 5, 30), // 150
        Yield(Resource.GOLD, Items.COAL_453, 5, 50), // 250
        Yield(Resource.GOLD, Items.IRON_ORE_440, 5, 60), // 300
        Yield(Resource.GOLD, Items.SILVER_ORE_442, 5, 70), // 350
        Yield(Resource.GOLD, Items.GOLD_ORE_444, 6, 100), // 600
        Yield(Resource.GOLD, Items.MITHRIL_ORE_447, 6, 120), // 720
        Yield(Resource.GOLD, Items.ADAMANTITE_ORE_449, 6, 150), // 900
        Yield(Resource.GOLD, Items.RUNITE_ORE_451, 6, 200), // 1200
    )

    private val byItem: Map<Int, Yield> = (LOGS + ORES).associateBy { it.item }

    /** Sellable item ids, noted ones included. */
    val sellable: IntArray by lazy {
        (LOGS + ORES).flatMap { y -> listOf(y.item, noted(y.item)).filter { it > 0 } }.distinct().toIntArray()
    }

    fun noted(item: Int): Int = ItemDefinition.forId(item)?.noteId ?: -1

    /** The yield an item sells for, noted or not. */
    fun forItem(itemId: Int): Yield? = byItem[itemId] ?: byItem[Item(itemId).noteChange]

    /** The yield of a tree or rock, or null when it isn't one the game knows (those keep their stock behaviour). */
    fun forScenery(id: Int): Yield? {
        WoodcuttingNode.forId(id)?.let { return byItem[it.reward] }
        MiningNode.forId(id)?.let { return byItem[it.reward] }
        return null
    }
}

/** Huntable animals and how much food each one's carcass holds. */
enum class AnimalKind(val displayName: String, val npcId: Int, val food: Int) {
    CHICKEN("Chicken", 41, 100),
    RAM("Ram", 3672, 200),
    COW("Cow", 81, 300);

    companion object {
        fun forNpc(id: Int): AnimalKind? = values().firstOrNull { it.npcId == id }
    }
}

/** What an animal leaves behind: [food] left to carve, where it fell. */
class Carcass(val kind: AnimalKind, val location: Location, var food: Int) {
    val empty: Boolean get() = food <= 0
}

/**
 * One game's economy: what is left in each tree and rock, the animals and their carcasses, and the sell
 * chests. Trees and rocks hold a fixed amount (see [Yields]); when one is empty it is taken off the map for
 * good (no stump, no regrowth).
 */
class Economy(val game: RtsGame) {
    private val remaining = HashMap<Long, Int>()
    val animals = HashMap<NPC, AnimalKind>()
    val carcasses = ArrayList<Carcass>()
    private val carcassOf = HashMap<NPC, Carcass>()

    // ---- trees and rocks ----

    /** Amount left in [node] (a tree or rock this game knows), its full amount until first touched. */
    fun left(node: Scenery): Int {
        val y = Yields.forScenery(node.id) ?: return 0
        return remaining[key(node.location)] ?: y.total
    }

    /**
     * Takes up to [want] from [node]. When it runs out the node is removed for good. Returns what was taken.
     */
    fun take(node: Scenery, want: Int): Int {
        if (Yields.forScenery(node.id) == null || !node.isActive) return 0
        val k = key(node.location)
        val left = left(node)
        val taken = min(left, want)
        remaining[k] = left - taken
        if (left - taken <= 0) deplete(node)
        return taken
    }

    private fun deplete(node: Scenery) {
        remaining.remove(key(node.location))
        SceneryBuilder.remove(node)
        node.isActive = false
    }

    /** The tree or rock covering the tile ([x], [y]), if any. Big trees cover several tiles from their south-west corner. */
    fun nodeAt(x: Int, y: Int, z: Int): Scenery? {
        for (dx in 0..2) for (dy in 0..2) {
            val s = RegionManager.getObject(x - dx, y - dy, z, -1, Layer.GROUND) ?: continue
            if (Yields.forScenery(s.id) == null) continue
            if (dx < s.sizeX && dy < s.sizeY) return s
        }
        return null
    }

    /** The scenery at [loc] with [id], if it is still there. */
    fun nodeAt(loc: Location, id: Int): Scenery? =
        RegionManager.getObject(loc.x, loc.y, loc.z, id, Layer.GROUND)?.takeIf { it.isActive }

    /** The nearest tree or rock of [resource] within [radius] of [from]. */
    fun nearestNode(resource: Resource, from: Location, radius: Int, accept: (Scenery) -> Boolean = { true }): Scenery? {
        var best: Scenery? = null
        var bestD = Int.MAX_VALUE
        for (r in 0..radius) {
            for (dx in -r..r) for (dy in -r..r) {
                if (max(abs(dx), abs(dy)) != r) continue
                val s = RegionManager.getObject(from.x + dx, from.y + dy, from.z, -1, Layer.GROUND) ?: continue
                if (s.location.x != from.x + dx || s.location.y != from.y + dy) continue
                if (!game.inMap(s.location)) continue
                if (Yields.forScenery(s.id)?.resource != resource) continue
                if (!accept(s)) continue
                val d = dx * dx + dy * dy
                if (d < bestD) { best = s; bestD = d }
            }
            // Once something is found, finishing the next ring can only find something nearer by straight-line distance.
            if (best != null && r * r > bestD) break
        }
        return best
    }

    // ---- players cutting and mining ----

    /**
     * A player on the game map took one [item] from [node] (stock woodcutting or mining). Returns null when this is
     * not a game tree or rock (stock rules apply), otherwise whether the node is now used up.
     */
    fun playerHarvested(node: Scenery, item: Int): Boolean? {
        if (!game.inMap(node.location)) return null
        val y = Yields.forScenery(node.id) ?: return null
        if (y.item != item && Yields.forItem(item) == null) return null
        take(node, Yields.forItem(item)?.value ?: y.value)
        return !node.isActive
    }

    // ---- animals ----

    fun spawnAnimals() {
        val rnd = game.random
        // Grazing by every town center: chickens and cows.
        for (team in game.teams) {
            val tc = team.townCenters().firstOrNull() ?: continue
            herd(AnimalKind.CHICKEN, START_CHICKENS, tc.centre, minR = tc.width / 2 + 5, maxR = tc.width / 2 + 14)
            herd(AnimalKind.COW, START_COWS, tc.centre, minR = tc.width / 2 + 8, maxR = tc.width / 2 + 18)
        }
        // Wild herds roaming the rest of the map.
        val regions = game.map.regionsX * game.map.regionsY
        repeat(max(2, regions / 2)) {
            repeat(10) {
                val x = game.map.baseX + RtsGame.MAP_MARGIN + rnd.nextInt(game.map.widthTiles - 2 * RtsGame.MAP_MARGIN)
                val y = game.map.baseY + RtsGame.MAP_MARGIN + rnd.nextInt(game.map.heightTiles - 2 * RtsGame.MAP_MARGIN)
                val at = Location.create(x, y, 0)
                if (game.teams.any { t -> RtsGame.maxDist(t.start, at) < RtsGame.BASE_RADIUS + 10 }) return@repeat
                if (!RtsGame.walkable(x, y, 0)) return@repeat
                when (rnd.nextInt(3)) {
                    0 -> herd(AnimalKind.CHICKEN, 4 + rnd.nextInt(3), at, 0, 4)
                    1 -> herd(AnimalKind.RAM, 3 + rnd.nextInt(3), at, 0, 4)
                    else -> herd(AnimalKind.COW, 3 + rnd.nextInt(2), at, 0, 5)
                }
                return@repeat
            }
        }
    }

    private fun herd(kind: AnimalKind, count: Int, centre: Location, minR: Int, maxR: Int) {
        var placed = 0
        repeat(count * 10) {
            if (placed >= count) return
            val dx = game.random.nextInt(-maxR, maxR + 1)
            val dy = game.random.nextInt(-maxR, maxR + 1)
            if (max(abs(dx), abs(dy)) < minR) return@repeat
            val at = centre.transform(dx, dy, 0)
            if (!game.inMap(at) || !RtsGame.walkable(at.x, at.y, at.z) || !RtsGame.walkable(at.x + 1, at.y + 1, at.z)) return@repeat
            if (game.teams.any { t -> t.buildings.any { it.alive && it.distanceTo(at) <= 1 } }) return@repeat
            spawnAnimal(kind, at)
            placed++
        }
    }

    fun spawnAnimal(kind: AnimalKind, at: Location): NPC {
        val npc = NPC.create(kind.npcId, at)
        npc.behavior = AnimalBehavior { this }
        npc.isWalks = true
        npc.walkRadius = 4
        npc.isRespawn = false
        npc.init()
        npc.isRespawn = false
        animals[npc] = kind
        return npc
    }

    fun onAnimalDied(npc: NPC) {
        val kind = animals.remove(npc) ?: return
        if (game.state == RtsGame.State.OVER && game !== RtsGames.current) return
        val c = Carcass(kind, npc.location, kind.food)
        carcasses += c
        carcassOf[npc] = c
    }

    fun carcassOf(npc: NPC): Carcass? = carcassOf[npc]

    fun isAnimal(entity: Entity?): Boolean = entity is NPC && entity in animals

    /** The nearest live animal or carcass with food left within [radius] of [from]. */
    fun nearestFood(from: Location, radius: Int, accept: (Any) -> Boolean = { true }): Any? {
        val c = carcasses.filter { !it.empty && RtsGame.maxDist(it.location, from) <= radius && accept(it) }.minByOrNull { RtsGame.maxDist(it.location, from) }
        val a = animals.keys.filter { it.isActive && !DeathTask.isDead(it) && RtsGame.maxDist(it.location, from) <= radius && accept(it) }
            .minByOrNull { RtsGame.maxDist(it.location, from) }
        if (c == null) return a
        if (a == null) return c
        // Carve what's already down before killing more.
        return if (RtsGame.maxDist(c.location, from) <= RtsGame.maxDist(a.location, from) + 6) c else a
    }

    fun takeFood(c: Carcass, want: Int): Int {
        val taken = min(c.food, want)
        c.food -= taken
        if (c.empty) carcasses.remove(c)
        return taken
    }

    // ---- chest shops ----

    /** Sells every sellable item [player] carries (or only [onlyItem]) to [team]. */
    fun sell(player: Player, team: Team, onlyItem: Int? = null) {
        val earned = LinkedHashMap<Resource, Int>()
        var sold = 0
        for (y in Yields.LOGS + Yields.ORES) {
            for (id in listOf(y.item, Yields.noted(y.item))) {
                if (id <= 0) continue
                if (onlyItem != null && id != onlyItem) continue
                val n = player.inventory.getAmount(id)
                if (n <= 0) continue
                if (!player.inventory.remove(Item(id, n))) continue
                sold += n
                earned.merge(y.resource, n * y.value, Int::plus)
            }
        }
        if (sold == 0) {
            player.sendMessage(if (onlyItem != null) "The chest won't take that." else "You have nothing to sell. The chest buys logs for wood and ores for gold.")
            return
        }
        for ((r, amount) in earned) team.add(r, amount)
        player.sendMessage("You sell $sold item${if (sold == 1) "" else "s"} for " +
            earned.entries.joinToString(" and ") { "${it.value} ${it.key.displayName}" } + " for ${team.coloured}.")
    }

    /** The team building whose sell chest is at [loc]. */
    fun chestOwner(loc: Location): Building? =
        game.teams.flatMap { it.buildings }.firstOrNull { it.alive && it.chest?.location == loc }

    fun clear() {
        for (npc in animals.keys.toList()) npc.clear()
        animals.clear()
        carcasses.clear()
        carcassOf.clear()
        remaining.clear()
    }

    private fun key(l: Location): Long = (l.x.toLong() shl 32) or (l.y.toLong() and 0xFFFFFFFFL)

    /** Wild animals: stock AI (they wander and fight back), but they never respawn and they leave a carcass. */
    class AnimalBehavior(private val economy: () -> Economy?) : NPCBehavior() {
        constructor() : this({ null })

        override fun onDeathFinished(self: NPC, killer: Entity) {
            economy()?.onAnimalDied(self)
        }
    }

    companion object {
        /** The sell chest's object: a plain "Open" chest no other content uses. */
        const val CHEST_ID = 8988
        const val START_CHICKENS = 8
        const val START_COWS = 6

        /** The economy of the running game that covers [loc], if any. */
        fun at(loc: Location): Economy? = RtsGames.current?.takeIf { it.inMap(loc) }?.economy
    }
}
