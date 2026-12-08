package rts.game

/**
 * The team's buildings. Each god's buildings are real RuneScape buildings copied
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
    /** Arrows per volley, each at a different enemy (the nearest first). */
    val arrowVolley: Int = 1,
    /** Ticks between volleys. */
    val arrowTicks: Int = 3,
    /** Shoots only once the team has this research. */
    val arrowsNeed: Research? = null,
    /** Where each god's look is copied from: the south-west corner and size of the building on the real map. */
    val sources: Map<God, TemplateSource>,
    /** Workers bring what they gather here, and it has a sell chest for logs and ores. */
    val dropOff: Boolean = false,
    /** The age a team needs before it can build this. */
    val minAge: Int = 1,
    /** One worker works it for endless food. */
    val farm: Boolean = false,
) {
    TOWN_CENTER(
        "Town center", Cost(wood = 300, gold = 200), health = 3000, buildTicks = 100, population = 10,
        trains = listOf(UnitKind.WORKER), arrowRange = 8, dropOff = true,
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
    /** Trains mages. Saradomin's is the Wizards' Tower, Zamorak's the chaos temple. */
    WIZARD_TOWER(
        "Wizard tower", Cost(wood = 100, gold = 150), health = 1800, buildTicks = 50, trains = listOf(UnitKind.MAGE),
        sources = mapOf(
            God.SARADOMIN to TemplateSource(3101, 3153, 16, 15), // Draynor: the Wizards' Tower
            God.ZAMORAK to TemplateSource(2929, 3511, 14, 9), // Asgarnia: the chaos temple by Goblin Village
        ),
    ),
    /** Trains knights and shoots volleys of arrows. */
    FORTRESS(
        "Fortress", Cost(wood = 300, gold = 400), health = 8000, buildTicks = 150, trains = listOf(UnitKind.KNIGHT),
        arrowRange = 10, arrowVolley = 4, arrowTicks = 2,
        sources = mapOf(
            God.SARADOMIN to TemplateSource(2957, 3337, 14, 18), // Falador: the north-west keep of the White Knights' castle
            God.ZAMORAK to TemplateSource(3020, 3503, 14, 17), // the Black Knights' (Kinshra) fortress, its main keep
        ),
    ),
    /** A defensive tower. Each team starts with four round its town center; they shoot once Watch towers is researched. */
    TOWER(
        "Tower", Cost(wood = 50, gold = 100), health = 1800, buildTicks = 42,
        arrowRange = 8, arrowTicks = 2, arrowsNeed = Research.WATCH_TOWERS,
        sources = mapOf(
            God.SARADOMIN to TemplateSource(2698, 3401, 10, 9), // Seers' Village: the sorcerer's tower
            God.ZAMORAK to TemplateSource(2904, 3330, 10, 10), // west of Falador: the Dark Wizards' Tower
        ),
    ),
    STOREHOUSE(
        "Storehouse", Cost(wood = 100), health = 900, buildTicks = 33, dropOff = true,
        sources = mapOf(
            God.SARADOMIN to TemplateSource(2949, 3384, 13, 8), // Falador: general store
            God.ZAMORAK to TemplateSource(3213, 3410, 9, 12), // Varrock: general store
        ),
    ),
    FARM(
        "Farm", Cost(wood = 75), health = 250, buildTicks = 25, minAge = 2, farm = true,
        sources = mapOf(
            // A corner of the cabbage field by Falador farm, west fence and crops.
            God.SARADOMIN to TemplateSource(3041, 3287, 12, 11, keepCrops = true),
            God.ZAMORAK to TemplateSource(3041, 3287, 12, 11, keepCrops = true),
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

/** A team-wide upgrade, researched at a finished [at] building. */
enum class Research(val displayName: String, val cost: Cost, val ticks: Int) {
    /** Every tower of the team starts shooting arrows. */
    WATCH_TOWERS("Watch towers", Cost(wood = 100, gold = 100), ticks = 50);

    /** A getter, not a constructor argument: [BuildingKind] refers back to [Research], so one of them must wait. */
    val at: BuildingKind get() = when (this) {
        WATCH_TOWERS -> BuildingKind.TOWER
    }

    companion object {
        fun parse(text: String): Research? {
            val t = text.uppercase().replace(' ', '_')
            return values().firstOrNull { it.name.startsWith(t) }
        }
    }
}

/** A rectangle of the real RuneScape map that a building's look is copied from (plane 0 and the floors above). */
data class TemplateSource(val x: Int, val y: Int, val width: Int, val height: Int, val keepCrops: Boolean = false)

/** Advancing to an age: what it costs and how long the town center takes. */
class AgeStep(val age: Int, val cost: Cost, val ticks: Int) {
    companion object {
        val STEPS = listOf(
            AgeStep(2, Cost(food = 400), 100), // 60 s
            AgeStep(3, Cost(food = 800, gold = 500), 125), // 75 s
        )

        /** The next step after [age], or null at the last age. */
        fun after(age: Int): AgeStep? = STEPS.firstOrNull { it.age == age + 1 }

        fun name(age: Int): String = "Age " + when (age) { 1 -> "I"; 2 -> "II"; 3 -> "III"; 4 -> "IV"; else -> age.toString() }
    }
}
