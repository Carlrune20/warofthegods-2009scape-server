package rts.game

/**
 * The unit roster for the first playable loop. Numbers are on the RuneScape scale (lifepoints, ticks of
 * 600 ms, tiles), not the Minecraft one: players hit for up to ~30-40, so units have more health than in
 * the original game to keep them from being one-shot, while a commander joining a fight still matters.
 *
 * Every blow lands (no accuracy roll) and does [minHit]..[maxHit], so fights are much less random than
 * stock RuneScape combat.
 *
 * Cavalry are placeholders until there are mounted models: a unicorn for Saradomin, a hellhound for Zamorak.
 *
 * @property npcIds the cache NPC used for each god. These are real NPCs, so they look like their
 *   faction (White Knights against Black Knights, and so on).
 * @property range attack range in tiles; 1 is melee.
 * @property runs cavalry runs (two tiles a tick), everyone else walks (one tile a tick).
 * @property buildingDamage damage per hit against buildings.
 */
enum class UnitKind(
    val displayName: String,
    val npcIds: Map<God, Int>,
    val cost: Cost,
    val health: Int,
    val minHit: Int,
    val maxHit: Int,
    val attackTicks: Int,
    val range: Int,
    val buildingDamage: Int,
    val trainTicks: Int,
    val runs: Boolean = false,
    val worker: Boolean = false,
    /** NPC graphics for this unit's projectile, or -1 for none. */
    val projectile: Int = -1,
) {
    WORKER(
        "Worker", mapOf(God.SARADOMIN to 7, God.ZAMORAK to 6371), Cost(food = 50),
        health = 25, minHit = 0, maxHit = 0, attackTicks = 5, range = 1, buildingDamage = 0, trainTicks = 9, worker = true,
    ),
    WARRIOR(
        "Warrior", mapOf(God.SARADOMIN to 19, God.ZAMORAK to 178), Cost(food = 50, gold = 20),
        health = 50, minHit = 6, maxHit = 9, attackTicks = 4, range = 1, buildingDamage = 10, trainTicks = 9,
    ),
    ARCHER(
        "Archer", mapOf(God.SARADOMIN to 6256, God.ZAMORAK to 6365), Cost(food = 40, wood = 40),
        health = 40, minHit = 5, maxHit = 8, attackTicks = 5, range = 7, buildingDamage = 5, trainTicks = 9, projectile = 10,
    ),
    CAVALRY(
        "Cavalry", mapOf(God.SARADOMIN to 89, God.ZAMORAK to 49), Cost(food = 80, gold = 60),
        health = 80, minHit = 8, maxHit = 11, attackTicks = 4, range = 1, buildingDamage = 10, trainTicks = 17, runs = true,
    );

    fun npcId(god: God): Int = npcIds.getValue(god)

    /** How far an idle unit looks for enemies. */
    val sight: Int get() = if (range > 1) range + 1 else 6

    companion object {
        fun parse(text: String): UnitKind? = values().firstOrNull { it.name.startsWith(text.uppercase()) || it.displayName.equals(text, true) }
    }
}

/** A price in the four resources. */
data class Cost(val food: Int = 0, val wood: Int = 0, val gold: Int = 0, val favor: Int = 0) {
    override fun toString(): String = listOfNotNull(
        food.takeIf { it > 0 }?.let { "$it food" },
        wood.takeIf { it > 0 }?.let { "$it wood" },
        gold.takeIf { it > 0 }?.let { "$it gold" },
        favor.takeIf { it > 0 }?.let { "$it favor" },
    ).joinToString(", ").ifEmpty { "free" }
}
