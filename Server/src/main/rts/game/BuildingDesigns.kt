package rts.game

import core.cache.def.impl.SceneryDefinition
import rts.game.BuildingLooks.Look
import rts.game.BuildingLooks.LookPart
import rts.game.BuildingLooks.Role

/**
 * The finished look of each building kind, for each god and age, after the town hall schematics of the
 * Minecraft mod: a fenced yard with lit posts at the gaps, the god's houses in it, a campfire, woodpiles and
 * stores. The houses are real RuneScape houses copied from the map ([BuildingTemplates]):
 *
 * | | Saradomin | Zamorak |
 * |---|---|---|
 * | Age I | thatched cottages (Yanille) | Barbarian Village longhall, brown wood (Rimmington) |
 * | Age II | timber frame under thatch (Catherby, Seers' Village) | dark stone and slate (Burthorpe, Draynor) |
 * | Age III | pale stone, red tiles (Falador) | grey stone, slate (Varrock, Edgeville) |
 *
 * Single-storey houses work best: upper floors have no floor tiles in a copy, so you would see into them.
 *
 * Each design is drawn with its front (gate) to the south at rotation 0.
 */
object Designs {
    const val AGES = 3

    /** Kinds with a composed design. Others (wizard tower, fortress, tower, storehouse, farm) show their template in every age. */
    private val DESIGNED = setOf("TOWN_CENTER", "HOUSE", "BARRACKS", "ARCHERY_RANGE", "WALL")

    fun designed(kind: BuildingKind): Boolean = kind.name in DESIGNED

    /** The footprint of each kind. Kinds without a design keep their template's size. */
    fun footprint(kind: BuildingKind): Pair<Int, Int> = RtsContent.footprint(kind) ?: builtInFootprint(kind)

    /** The footprint of [kind] before any editing. */
    fun builtInFootprint(kind: BuildingKind): Pair<Int, Int> = when (kind.name) {
        "TOWN_CENTER" -> 20 to 18
        "HOUSE" -> 9 to 9
        "BARRACKS" -> 15 to 14
        "ARCHERY_RANGE" -> 15 to 13
        "WALL" -> 1 to 1
        else -> {
            val src = kind.sources.values.first()
            val t = BuildingTemplates.get(src)
            t.width to t.height
        }
    }

    private fun src(x: Int, y: Int, w: Int, h: Int) = TemplateSource(x, y, w, h)

    // Houses by style: [god][age - 1], picked from screenshots of every house of a suitable size in the towns.
    private val HALL = mapOf(
        God.SARADOMIN to listOf(src(2608, 3088, 10, 11), src(2814, 3438, 11, 8), src(3025, 3374, 8, 11)),
        God.ZAMORAK to listOf(src(3074, 3435, 10, 11), src(2916, 3555, 8, 8), src(3190, 3381, 7, 7)),
    )
    private val LODGE = mapOf(
        God.SARADOMIN to listOf(src(2548, 3097, 7, 7), src(2797, 3435, 5, 8), src(3010, 3343, 6, 6)),
        God.ZAMORAK to listOf(src(2960, 3194, 7, 6), src(3088, 3273, 5, 5), src(3103, 3497, 7, 7)),
    )
    private val COTTAGE = mapOf(
        God.SARADOMIN to listOf(src(2548, 3077, 4, 6), src(2599, 3285, 4, 5), src(2955, 3384, 7, 8)),
        God.ZAMORAK to listOf(src(2610, 3285, 6, 5), src(3096, 3255, 6, 5), src(3205, 3410, 5, 4)),
    )
    private val BARRACKS_HALL = mapOf(
        God.SARADOMIN to listOf(src(2548, 3097, 7, 7), src(2814, 3438, 11, 8), src(3011, 3330, 9, 7)),
        God.ZAMORAK to listOf(src(3074, 3435, 10, 11), src(3096, 3277, 5, 6), src(3103, 3497, 7, 7)),
    )
    private val RANGE_HOUSE = mapOf(
        God.SARADOMIN to listOf(src(2797, 3435, 5, 8), src(2817, 3447, 12, 4), src(2987, 3362, 9, 7)),
        God.ZAMORAK to listOf(src(2964, 3202, 8, 7), src(2929, 3534, 6, 6), src(3235, 3402, 7, 8)),
    )

    /** The built-in look of [kind] for [god] at [age], composed in code (on the built-in footprint). */
    fun compose(kind: BuildingKind, god: God, age: Int): Look {
        val (w, h) = builtInFootprint(kind)
        val c = Composer(w, h)
        val a = age - 1
        when (kind.name) {
            "TOWN_CENTER" -> townCenter(c, god, age)
            "HOUSE" -> {
                val house = c.house(COTTAGE.getValue(god)[a], align = Align.CENTRE, margin = 1)
                c.fence(age, gate = true)
                c.obj(Pieces.BARREL, house.x1 + 1, house.y0)
            }
            "BARRACKS" -> {
                val hall = c.house(BARRACKS_HALL.getValue(god)[a], align = Align.NORTH, margin = 1)
                c.fence(age, gate = true)
                // A training yard in front: dummies in a row, a weapon rack and hay.
                val y = 2
                for (x in 3 until w - 3 step 3) c.obj(Pieces.DUMMY, x, y, rotation = 1)
                c.obj(Pieces.WEAPON_RACK, 1, minOf(hall.y0 - 1, h - 2), rotation = 0)
                c.obj(Pieces.HAY_BALES, w - 3, hall.y0 - 2)
                c.torches(age)
            }
            "ARCHERY_RANGE" -> {
                val house = c.house(RANGE_HOUSE.getValue(god)[a], align = Align.NORTH_WEST, margin = 1)
                c.fence(age, gate = true)
                // Targets along the east side, facing the shooting line.
                for (y in 2 until h - 2 step 3) c.obj(Pieces.ARCHERY_TARGET, w - 2, y, rotation = 2)
                c.obj(Pieces.HAY_BALES, house.x1 + 2, house.y0)
                c.torches(age)
            }
            "WALL" -> c.wallPiece(god, age)
            else -> {
                // No design yet: the kind's own template, in the middle of its footprint, for every age.
                c.house(kind.sources[god] ?: kind.sources.values.first(), align = Align.CENTRE, margin = 0)
            }
        }
        return Look(w, h, c.parts)
    }

    /**
     * The town center: a fenced yard round a campfire, the hall at the back, a lodge beside it, stores at the front,
     * lit posts at the gate and the side gaps.
     */
    private fun townCenter(c: Composer, god: God, age: Int) {
        val a = age - 1
        val hall = c.house(HALL.getValue(god)[a], align = Align.NORTH_WEST, margin = 1)
        val lodgeSrc = LODGE.getValue(god)[a]
        // The lodge beside the hall if there is room, else at the front right of the yard.
        val besideX = c.w - 2 - lodgeSrc.width
        val beside = besideX >= hall.x1 + 2
        val lodge = if (beside) c.houseAt(lodgeSrc, besideX, c.h - 1 - lodgeSrc.height) else c.houseAt(lodgeSrc, besideX, 2)
        c.fence(age, gate = true, sideGaps = true)
        c.torches(age)
        // The campfire in the yard in front of the hall, ringed with stones and logs.
        val fx = c.w / 2
        val fy = ((hall.y0 + 1) / 2).coerceIn(3, c.h / 2)
        c.obj(Pieces.FIRE, fx, fy, role = Role.YARD)
        c.obj(Pieces.STONE_PILE, fx - 1, fy - 1)
        c.obj(Pieces.STONE_PILE, fx + 1, fy + 1)
        c.obj(Pieces.LOG_PILE, fx + 1, fy - 1)
        c.obj(Pieces.LOG_PILE, fx - 1, fy + 1)
        // A woodpile and stores at the front, sacks and barrels by the gate.
        val pileX = if (beside) c.w - 6 else 2
        for (x in pileX until pileX + 4) c.obj(Pieces.LOG_PILE, x, 2)
        c.obj(Pieces.CRATES, pileX + 3, 3)
        val storeX = if (beside) 2 else lodge.x0 - 3
        c.obj(Pieces.BARREL, storeX, 2)
        c.obj(Pieces.BARREL, storeX + 1, 2)
        c.obj(Pieces.SACKS, storeX, 3)
        if (age >= 2) c.obj(Pieces.HAY_BALES, 2, c.h / 2)
        if (age >= 3) c.obj(Pieces.WEAPON_RACK, c.w - 3, c.h / 2)
    }

    enum class Align { CENTRE, NORTH, NORTH_WEST }

    class Placed(val x0: Int, val y0: Int, val x1: Int, val y1: Int)

    /** Puts objects together into a look of [w] x [h] tiles. A tile holds one object per layer: the first one wins. */
    private class Composer(val w: Int, val h: Int) {
        val parts = ArrayList<LookPart>()
        private val taken = HashSet<Long>()
        private var gaps = HashSet<Pair<Int, Int>>()
        private val houses = ArrayList<Placed>()

        fun add(p: LookPart): Boolean {
            val def = SceneryDefinition.forId(p.id)
            val turned = p.rotation and 1 == 1
            val sx = if (p.type in 10..11) (if (turned) def?.sizeY else def?.sizeX) ?: 1 else 1
            val sy = if (p.type in 10..11) (if (turned) def?.sizeX else def?.sizeY) ?: 1 else 1
            if (p.dx < 0 || p.dy < 0 || p.dx + sx > w || p.dy + sy > h) return false
            val keys = ArrayList<Long>()
            for (x in 0 until sx) for (y in 0 until sy) {
                keys += ((p.dx + x).toLong() shl 32) or ((p.dy + y).toLong() shl 8) or (p.z.toLong() shl 4) or p.layer.toLong()
            }
            if (keys.any { it in taken }) return false
            // Nothing stands in a house's walls but the house itself.
            if (p.role == Role.YARD && p.z == 0 && houses.any { p.dx in it.x0..it.x1 && p.dy in it.y0..it.y1 }) return false
            taken += keys
            parts += p
            return true
        }

        fun obj(id: Int, x: Int, y: Int, type: Int = 10, rotation: Int = 0, role: Role = Role.YARD, z: Int = 0) {
            add(LookPart(id, x, y, z, type, rotation, role))
        }

        /** Copies a real house into the look, placed by [align] with [margin] tiles to the edge. */
        fun house(src: TemplateSource, align: Align, margin: Int): Placed {
            val x = when (align) {
                Align.CENTRE, Align.NORTH -> (w - src.width) / 2
                Align.NORTH_WEST -> margin
            }
            val y = when (align) {
                Align.CENTRE -> (h - src.height) / 2
                Align.NORTH, Align.NORTH_WEST -> h - margin - src.height
            }
            return houseAt(src, x, y)
        }

        fun houseAt(src: TemplateSource, x: Int, y: Int): Placed {
            val t = BuildingTemplates.get(src)
            // Walls by floor, to drop roof pieces that would float (an upper roof over a floor we don't copy).
            val walls = t.parts.filter { it.type in 0..3 || it.type == 9 }.map { Triple(it.dx, it.dy, it.z) }.toHashSet()
            fun supported(p: BuildingTemplates.Part): Boolean {
                if (p.z == 0) return true
                for (dx in -1..1) for (dy in -1..1) if (Triple(p.dx + dx, p.dy + dy, p.z - 1) in walls) return true
                return false
            }
            for (p in t.parts) {
                if (!supported(p)) continue
                val role = when {
                    p.type in 12..21 -> Role.ROOF
                    p.z > 0 -> Role.UPPER
                    p.type in 0..3 || p.type == 9 -> Role.WALL
                    else -> Role.INSIDE
                }
                add(LookPart(p.id, x + p.dx, y + p.dy, p.z, p.type, p.rotation, role))
            }
            return Placed(x, y, x + t.width - 1, y + t.height - 1).also { houses += it }
        }

        /** A fence round the edge, with a 3-tile gate in the middle of the south side (and of the others with [sideGaps]). */
        fun fence(age: Int, gate: Boolean, sideGaps: Boolean = false) {
            val mx = w / 2
            val my = h / 2
            fun gap(x: Int, y: Int): Boolean =
                (gate && y == 0 && x in mx - 1..mx + 1) ||
                    (sideGaps && (y == h - 1 && x in mx - 1..mx + 1 || (x == 0 || x == w - 1) && y in my - 1..my + 1))
            val id = Pieces.WOOD_FENCE
            for (x in 0 until w) for (y in 0 until h) {
                if (x != 0 && y != 0 && x != w - 1 && y != h - 1) continue
                if (gap(x, y)) {
                    gaps += x to y
                    continue
                }
                // Rotation of a wall: 0 west edge, 1 north, 2 east, 3 south.
                val rot = when {
                    y == 0 -> 3
                    y == h - 1 -> 1
                    x == 0 -> 0
                    else -> 2
                }
                add(LookPart(id, x, y, 0, 0, rot, Role.YARD))
                if (age >= 3 && (x == 0 || x == w - 1) && (y == 0 || y == h - 1)) {
                    // Age III: posts at the corners.
                    add(LookPart(Pieces.STANDING_TORCH, x, y, 0, 10, 0, Role.YARD))
                }
            }
        }

        /** Lit posts on both sides of each gap in the fence. */
        fun torches(age: Int) {
            for ((x, y) in gaps.toList()) {
                for ((nx, ny) in listOf(x - 1 to y, x + 1 to y, x to y - 1, x to y + 1)) {
                    if (nx !in 0 until w || ny !in 0 until h) continue
                    val edge = nx == 0 || ny == 0 || nx == w - 1 || ny == h - 1
                    if (!edge || (nx to ny) in gaps) continue
                    add(LookPart(Pieces.STANDING_TORCH, nx, ny, 0, 10, 0, Role.YARD))
                }
            }
            if (age >= 2) {
                for ((x, y) in listOf(0 to 0, w - 1 to 0, 0 to h - 1, w - 1 to h - 1)) add(LookPart(Pieces.STANDING_TORCH, x, y, 0, 10, 0, Role.YARD))
            }
        }

        /** One wall piece: a palisade of stakes in Age I, then stone. */
        fun wallPiece(god: God, age: Int) {
            add(LookPart(Pieces.wallPiece(age), 0, 0, 0, 10, 0, Role.WALL))
        }
    }
}
