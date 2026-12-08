package rts.game

/**
 * The buildings of the first playable loop. Each god's buildings are real RuneScape buildings copied
 * from the game map (see [BuildingTemplates]): Saradomin builds like Falador, Zamorak like Varrock.
 *
 * Health is on the same scale as [UnitKind.buildingDamage]. [buildTicks] is the time for one worker;
 * more workers build faster.
 */
enum class BuildingKind(
    val displayName: String,
    val cost: Cost,
    val health: Int,
    val buildTicks: Int,
    val population: Int = 0,
    val trains: List<UnitKind> = emptyList(),
    /** Tiles within which it shoots arrows at enemies, or 0. */
    val arrowRange: Int = 0,
    /** Where each god's look is copied from: the south-west corner and size of the building on the real map. */
    val sources: Map<God, TemplateSource>,
) {
    TOWN_CENTER(
        "Town center", Cost(wood = 300, gold = 200), health = 3000, buildTicks = 100, population = 10,
        trains = listOf(UnitKind.WORKER), arrowRange = 8,
        sources = mapOf(
            God.SARADOMIN to TemplateSource(2952, 3365, 11, 15), // Falador: the Rising Sun inn
            God.ZAMORAK to TemplateSource(3254, 3392, 10, 13), // Varrock: south-east house
        ),
    ),
    HOUSE(
        "House", Cost(wood = 60), health = 400, buildTicks = 20, population = 5,
        sources = mapOf(
            God.SARADOMIN to TemplateSource(3025, 3351, 8, 6), // Falador: east house
            God.ZAMORAK to TemplateSource(3252, 3458, 7, 9), // Varrock: north-east house
        ),
    ),
    BARRACKS(
        "Barracks", Cost(wood = 150, gold = 50), health = 1200, buildTicks = 42, trains = listOf(UnitKind.WARRIOR),
        sources = mapOf(
            God.SARADOMIN to TemplateSource(2969, 3367, 10, 11), // Falador: smithy
            God.ZAMORAK to TemplateSource(3247, 3430, 15, 13), // Varrock: hall with training dummies
        ),
    ),
    ARCHERY_RANGE(
        "Archery range", Cost(wood = 150), health = 1000, buildTicks = 42, trains = listOf(UnitKind.ARCHER),
        sources = mapOf(
            God.SARADOMIN to TemplateSource(3033, 3360, 10, 9), // Falador: house with bow cabinets
            God.ZAMORAK to TemplateSource(3122, 3482, 12, 9), // Edgeville: house
        ),
    ),
    STABLES(
        "Stables", Cost(wood = 175, gold = 50), health = 1200, buildTicks = 50, trains = listOf(UnitKind.CAVALRY),
        sources = mapOf(
            God.SARADOMIN to TemplateSource(2962, 3202, 10, 16), // Rimmington: house
            God.ZAMORAK to TemplateSource(3073, 3435, 13, 14), // Barbarian Village: longhall
        ),
    ),
    /**
     * One tile of wall. Walls are laid as a line of pieces ([RtsGame.placeWall]) and built one after another; their
     * look is a wooden barricade in Age I and stone after ([BuildingLooks]).
     */
    WALL(
        "Wall", Cost(gold = 10), health = 600, buildTicks = 17,
        sources = mapOf(
            God.SARADOMIN to TemplateSource(0, 0, 1, 1), // not used: walls have their own look
            God.ZAMORAK to TemplateSource(0, 0, 1, 1),
        ),
    );

    val isWall: Boolean get() = this == WALL

    companion object {
        fun parse(text: String): BuildingKind? {
            val t = text.uppercase().replace(' ', '_')
            return values().firstOrNull { it.name == t } ?: values().firstOrNull { it.name.startsWith(t) || it.name.replace("_", "").startsWith(t) }
        }

        fun trainerOf(kind: UnitKind): BuildingKind? = values().firstOrNull { kind in it.trains }
    }
}

/** A rectangle of the real RuneScape map that a building's look is copied from (plane 0 and the floors above). */
data class TemplateSource(val x: Int, val y: Int, val width: Int, val height: Int)
