package rts.game

/**
 * The unit roster. Numbers are on the RuneScape scale (lifepoints, ticks of 600 ms, tiles), not the
 * Minecraft one: players hit for up to ~30-40, so units have more health than in the original game to keep
 * them from being one-shot, while a commander joining a fight still matters.
 *
 * Every blow lands (no accuracy roll) and does [minHit]..[maxHit], so fights are much less random than
 * stock RuneScape combat. On top of that the RuneScape combat triangle applies (see [Style]): melee beats
 * ranged, ranged beats magic and magic beats melee.
 *
 * @property npcIds the cache NPC used for each god. These are real NPCs, so they look like their
 *   faction (White Knights against Black Knights, and so on).
 * @property range attack range in tiles; 1 is melee.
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
    val style: Style,
    val runs: Boolean = false,
    val worker: Boolean = false,
    /** NPC graphics for this unit's projectile, or -1 for none. Mages pick a [Spell] instead. */
    val projectile: Int = -1,
) {
    WORKER(
        "Worker", mapOf(God.SARADOMIN to 7, God.ZAMORAK to 6371), Cost(food = 50),
        health = 25, minHit = 0, maxHit = 0, attackTicks = 5, range = 1, buildingDamage = 0, trainTicks = 9, style = Style.NONE, worker = true,
    ),
    /** Plain warriors from the barracks: a Saradomin spiritual warrior, a Zamorak warrior. */
    WARRIOR(
        "Warrior", mapOf(God.SARADOMIN to 6255, God.ZAMORAK to 6363), Cost(food = 50, gold = 20),
        health = 50, minHit = 6, maxHit = 9, attackTicks = 4, range = 1, buildingDamage = 10, trainTicks = 9, style = Style.MELEE,
    ),
    ARCHER(
        "Archer", mapOf(God.SARADOMIN to 6256, God.ZAMORAK to 6365), Cost(food = 40, wood = 40),
        health = 40, minHit = 5, maxHit = 8, attackTicks = 5, range = 7, buildingDamage = 5, trainTicks = 9, style = Style.RANGED, projectile = 10,
    ),
    /**
     * Blue wizards (Saradomin) and dark wizards (Zamorak) from the wizard tower. Each cast is a random strike
     * spell, air to fire, that hits for that spell's damage ([Spell]); [minHit]..[maxHit] is that range.
     */
    MAGE(
        "Mage", mapOf(God.SARADOMIN to 13, God.ZAMORAK to 172), Cost(food = 60, gold = 50),
        health = 40, minHit = 5, maxHit = 8, attackTicks = 5, range = 7, buildingDamage = 4, trainTicks = 9, style = Style.MAGIC,
    ),
    /** White and Black Knights, trained only at the fortress: twice a warrior's health, 3 more damage, twice the training time. */
    KNIGHT(
        "Knight", mapOf(God.SARADOMIN to 19, God.ZAMORAK to 178), Cost(food = 60, gold = 75),
        health = 100, minHit = 9, maxHit = 12, attackTicks = 4, range = 1, buildingDamage = 12, trainTicks = 18, style = Style.MELEE,
    );

    /** The NPC this unit is for [god]: the editor's choice ([RtsContent]) if there is one, else the built-in one. */
    fun npcId(god: God): Int = RtsContent.unitNpc(this, god) ?: npcIds.getValue(god)

    /** How far an idle unit looks for enemies. */
    val sight: Int get() = if (range > 1) range + 1 else 6

    companion object {
        fun parse(text: String): UnitKind? = values().firstOrNull { it.name.startsWith(text.uppercase()) || it.displayName.equals(text, true) }
    }
}

/**
 * The combat triangle: melee beats ranged, ranged beats magic, magic beats melee. A blow against the style it
 * beats does [STRONG] times its damage, against the style that beats it [WEAK] times. Workers, players and
 * buildings have no style.
 */
enum class Style {
    NONE, MELEE, RANGED, MAGIC;

    fun beats(other: Style): Boolean = when (this) {
        MELEE -> other == RANGED
        RANGED -> other == MAGIC
        MAGIC -> other == MELEE
        NONE -> false
    }

    /** [damage] adjusted for attacking a target of [defender]'s style. */
    fun damageAgainst(defender: Style, damage: Int): Int = when {
        beats(defender) -> (damage * STRONG).toInt()
        defender.beats(this) -> maxOf(1, (damage * WEAK).toInt())
        else -> damage
    }

    companion object {
        const val STRONG = 1.5
        const val WEAK = 0.75
    }
}

/** The strike spells a mage casts (graphics are the standard spellbook's): damage climbs from air to fire. */
enum class Spell(val damage: Int, val startGfx: Int, val projectile: Int, val endGfx: Int) {
    AIR(5, 90, 91, 92),
    WATER(6, 93, 94, 95),
    EARTH(7, 96, 97, 98),
    FIRE(8, 99, 100, 101),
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
