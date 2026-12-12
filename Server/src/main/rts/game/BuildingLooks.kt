package rts.game

import core.cache.def.impl.SceneryDefinition
import core.game.world.map.RegionChunk
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * What a building looks like, at every point of its life.
 *
 * Every building kind has one footprint ([size]) that all its looks share, whatever the god or age, so
 * a look can be swapped for another in place: when a team advances an age, when a site goes up a stage,
 * or when the building takes damage. A look is a list of [LookPart]s, real cache objects at offsets
 * from the footprint's south-west corner.
 *
 * The finished look of a kind, god and age is composed by hand ([Designs]): real RuneScape houses copied
 * from the map (thatch in Age I, timber in Age II, stone in Age III; Saradomin builds light, Zamorak
 * dark), set in a yard with fences, lit posts, a campfire, woodpiles, dummies or targets. Kinds without
 * a design (for example kinds added later) use their [BuildingKind.sources] template in every age.
 *
 * From the finished look the other variants are worked out, after the Minecraft mod's generator:
 * - **Stage 1** (site, 0-33%): scaffold posts every few tiles round the walls, piles of logs and stone.
 * - **Stage 2** (33-66%): half the ground-floor walls, with the scaffolds and materials.
 * - **Stage 3** (66-100%): all walls, what stands inside and the upper floors, no roof, scaffolds.
 * - **Damage 1/2/3** (below 75/50/25% health): a seeded share of objects is gone, roof first, then the
 *   upper floors, then walls; decorations go faster. Rubble lies about, and from damage 2 fires burn on
 *   the roof and in the yard, more of them at damage 3.
 * - **Ruin** (destroyed): some of the ground-floor walls and a lot of rubble.
 *
 * A look can be turned a quarter at a time ([rotate]); the footprint's width and height swap on odd turns.
 */
object BuildingLooks {
    enum class Role {
        /** Ground-floor walls: they go up first and are the last to fall. */
        WALL,

        /** What stands inside on the ground floor. */
        INSIDE,

        /** Walls and objects of upper floors. */
        UPPER,
        ROOF,

        /** Fences, posts, torches, fires, piles: part of the finished yard. */
        YARD,

        /** Only on a building site. */
        SCAFFOLD,

        /** Only on a damaged building or a ruin. */
        RUBBLE,
        FIRE,
    }

    data class LookPart(val id: Int, val dx: Int, val dy: Int, val z: Int, val type: Int, val rotation: Int, val role: Role) {
        /** Objects of one layer can't share a tile: walls, wall decorations, scenery (and roofs), ground decorations. */
        val layer: Int get() = when (type) {
            in 0..3 -> 0
            in 4..8 -> 1
            22 -> 3
            else -> 2
        }
    }

    /** One look of a building, at rotation 0. */
    class Look(val width: Int, val height: Int, val parts: List<LookPart>)

    /**
     * Which variant to show. [stage] is 1..3 for a site and 0 when finished; [damage] is 0..3; [ruin] after it fell.
     */
    data class State(val stage: Int, val damage: Int, val ruin: Boolean = false) {
        companion object {
            val FINISHED = State(0, 0)

            fun of(complete: Boolean, progress: Double, health: Double): State = when {
                !complete -> State(minOf(3, 1 + (progress * 3).toInt()), 0)
                health < 0.25 -> State(0, 3)
                health < 0.50 -> State(0, 2)
                health < 0.75 -> State(0, 1)
                else -> FINISHED
            }
        }

        override fun toString(): String = when {
            ruin -> "ruin"
            stage > 0 -> "stage $stage"
            damage > 0 -> "damage $damage"
            else -> "finished"
        }
    }

    /** Footprint at rotation 0, the same for every god and age. */
    fun size(kind: BuildingKind): Pair<Int, Int> = Designs.footprint(kind)

    /** Footprint at [rotation] (quarter turns clockwise). */
    fun size(kind: BuildingKind, rotation: Int): Pair<Int, Int> {
        val (w, h) = size(kind)
        return if (rotation and 1 == 1) h to w else w to h
    }

    private data class Key(val kind: BuildingKind, val god: God, val age: Int, val rotation: Int, val state: State, val variant: Int)

    private val finishedCache = ConcurrentHashMap<Triple<BuildingKind, God, Int>, Look>()
    private val cache = ConcurrentHashMap<Key, List<LookPart>>()

    /** The finished look of [kind] for [god] at [age], at rotation 0. */
    fun finished(kind: BuildingKind, god: God, age: Int): Look =
        finishedCache.getOrPut(Triple(kind, god, age.coerceIn(1, Designs.AGES))) {
            val a = age.coerceIn(1, Designs.AGES)
            fit(RtsContent.look(kind, god, a) ?: Designs.compose(kind, god, a), size(kind))
        }

    /** [look] on a footprint of [size]: parts that no longer fit are dropped (the footprint was edited smaller). */
    fun fit(look: Look, size: Pair<Int, Int>): Look {
        if (look.width == size.first && look.height == size.second) return look
        return Look(size.first, size.second, look.parts.filter { it.dx < size.first && it.dy < size.second })
    }

    /** Forgets every look, after the editor's content was reloaded. */
    fun clearCaches() {
        finishedCache.clear()
        cache.clear()
    }

    /**
     * The objects to show for [kind] of [god] at [age], turned [rotation] quarters, in [state]. [variant] varies the
     * seeded choices (fires, rubble, what falls first) from building to building.
     */
    fun parts(kind: BuildingKind, god: God, age: Int, rotation: Int, state: State, variant: Int = 0): List<LookPart> =
        cache.getOrPut(Key(kind, god, age, rotation and 3, state, variant and 7)) {
            variantParts(finished(kind, god, age), rotation, state, variant)
        }

    /** The parts of [look] in [state], turned [rotation] quarters (what [parts] does, for any look). */
    fun variantParts(look: Look, rotation: Int, state: State, variant: Int = 0): List<LookPart> {
        val parts = when {
            state.ruin -> ruin(look, variant)
            state.stage > 0 -> site(look, state.stage, variant)
            state.damage > 0 -> damaged(look, state.damage, variant)
            else -> look.parts
        }
        return rotate(parts, look.width, look.height, rotation and 3)
    }

    /** Turns [parts] of a [width] x [height] look [rotation] quarter turns clockwise. */
    fun rotate(parts: List<LookPart>, width: Int, height: Int, rotation: Int): List<LookPart> {
        if (rotation == 0) return parts
        return parts.map { p ->
            var x = p.dx
            var y = p.dy
            var w = width
            var h = height
            var rot = p.rotation
            val def = SceneryDefinition.forId(p.id)
            val sx = def?.sizeX ?: 1
            val sy = def?.sizeY ?: 1
            repeat(rotation) {
                val pos = rotatedPosition(x, y, sx, sy, rot, w)
                x = pos[0]
                y = pos[1]
                rot = (rot + 1) and 3
                val t = w
                w = h
                h = t
            }
            p.copy(dx = x, dy = y, rotation = rot)
        }
    }

    /** One quarter turn clockwise inside a look [width] wide: the same sum the server uses for rotated map chunks. */
    private fun rotatedPosition(x: Int, y: Int, sizeX: Int, sizeY: Int, rotation: Int, width: Int): IntArray {
        // RegionChunk turns an 8x8 chunk; with the look's width as the chunk size it turns the look.
        val p = RegionChunk.getRotatedPosition(x, y, sizeX, sizeY, rotation, 1)
        return intArrayOf(p[0], p[1] - RegionChunk.SIZE + width)
    }

    // ---- variants ----

    /** The bounds of the ground-floor walls (the house itself, without the yard). */
    private class Bounds(val x0: Int, val y0: Int, val x1: Int, val y1: Int)

    private fun wallBounds(look: Look, filter: (LookPart) -> Boolean = { it.role == Role.WALL }): List<Bounds> {
        // Each house of a compound is one group of walls; group by touching tiles.
        val walls = look.parts.filter(filter)
        val groups = ArrayList<MutableList<LookPart>>()
        for (w in walls) {
            val near = groups.filter { g -> g.any { maxOf(kotlin.math.abs(it.dx - w.dx), kotlin.math.abs(it.dy - w.dy)) <= 1 } }
            if (near.isEmpty()) {
                groups += arrayListOf(w)
            } else {
                val first = near.first()
                first += w
                for (other in near.drop(1)) {
                    first += other
                    groups.remove(other)
                }
            }
        }
        return groups.filter { it.size >= 4 }.map { g -> Bounds(g.minOf { it.dx }, g.minOf { it.dy }, g.maxOf { it.dx }, g.maxOf { it.dy }) }
    }

    private fun site(look: Look, stage: Int, variant: Int): List<LookPart> {
        val rnd = Random(look.parts.size * 31 + stage * 7 + variant)
        val out = ArrayList<LookPart>()
        val walls = look.parts.filter { it.role == Role.WALL }
        when (stage) {
            1 -> {}
            2 -> {
                // The walls go up from the south-west corner round; half of them stand.
                out += walls.sortedWith(compareBy({ it.dy + it.dx }, { it.dx })).take((walls.size + 1) / 2)
            }
            else -> {
                out += walls
                out += look.parts.filter { it.role == Role.INSIDE || it.role == Role.UPPER }
            }
        }
        val occupied = HashSet<Long>()
        for (p in out) occupied += tileKey(p.dx, p.dy, p.layer)
        val houses = wallBounds(look).ifEmpty { listOf(Bounds(1, 1, look.width - 2, look.height - 2)) }
        for (b in houses) {
            // Scaffold posts round the outside of the walls, every third tile.
            var i = 0
            for (x in b.x0 - 1..b.x1 + 1) for (y in b.y0 - 1..b.y1 + 1) {
                val edge = x == b.x0 - 1 || x == b.x1 + 1 || y == b.y0 - 1 || y == b.y1 + 1
                if (!edge || x !in 0 until look.width || y !in 0 until look.height) continue
                val corner = (x == b.x0 - 1 || x == b.x1 + 1) && (y == b.y0 - 1 || y == b.y1 + 1)
                if (corner || i++ % 3 == 0) addFree(out, occupied, LookPart(Pieces.SCAFFOLD, x, y, 0, 10, if (x == b.x0 - 1 || x == b.x1 + 1) 0 else 1, Role.SCAFFOLD))
            }
            // Building materials inside the walls (until the walls are up).
            if (stage < 3) {
                val materials = listOf(Pieces.LOG_PILE, Pieces.STONE_PILE, Pieces.CRATES, Pieces.LOG_PILE, Pieces.PLANKS)
                val count = 2 + (b.x1 - b.x0 + 1) * (b.y1 - b.y0 + 1) / 16
                repeat(count) {
                    val x = b.x0 + 1 + rnd.nextInt(maxOf(1, b.x1 - b.x0 - 1))
                    val y = b.y0 + 1 + rnd.nextInt(maxOf(1, b.y1 - b.y0 - 1))
                    addFree(out, occupied, LookPart(materials[rnd.nextInt(materials.size)], x, y, 0, 10, rnd.nextInt(4), Role.SCAFFOLD))
                }
            }
        }
        return out
    }

    private val ROOF_SHARE = doubleArrayOf(0.0, 0.2, 0.55, 1.0)
    private val UPPER_SHARE = doubleArrayOf(0.0, 0.05, 0.2, 0.55)
    private val WALL_SHARE = doubleArrayOf(0.0, 0.0, 0.06, 0.25)
    private val INSIDE_SHARE = doubleArrayOf(0.0, 0.05, 0.25, 0.6)
    private val YARD_SHARE = doubleArrayOf(0.0, 0.12, 0.35, 0.6)
    private val RUBBLE_COUNT = intArrayOf(0, 2, 5, 9)
    private val FIRE_COUNT = intArrayOf(0, 0, 3, 8)

    private fun damaged(look: Look, damage: Int, variant: Int): List<LookPart> {
        val rnd = Random(look.parts.size * 17 + variant * 101)
        // One seeded order per role: what falls at damage 1 has also fallen at 2 and 3.
        val gone = HashSet<LookPart>()
        fun lose(role: Role, share: Double) {
            val of = look.parts.filter { it.role == role }.shuffled(Random(look.parts.size + role.ordinal * 13 + variant))
            gone += of.take((of.size * share).toInt())
        }
        lose(Role.ROOF, ROOF_SHARE[damage])
        lose(Role.UPPER, UPPER_SHARE[damage])
        lose(Role.WALL, WALL_SHARE[damage])
        lose(Role.INSIDE, INSIDE_SHARE[damage])
        lose(Role.YARD, YARD_SHARE[damage])
        val out = ArrayList(look.parts.filter { it !in gone })
        val occupied = HashSet<Long>()
        for (p in out) occupied += tileKey(p.dx, p.dy, p.layer) + p.z * 1_000_000_000L
        // Rubble on the ground, inside the walls first.
        val houses = wallBounds(look)
        val spots = ArrayList<Pair<Int, Int>>()
        for (b in houses) for (x in b.x0..b.x1) for (y in b.y0..b.y1) spots += x to y
        for (x in 0 until look.width) for (y in 0 until look.height) if (rnd.nextInt(3) == 0) spots += x to y
        spots.shuffle(rnd)
        var rubble = RUBBLE_COUNT[damage]
        for ((x, y) in spots) {
            if (rubble <= 0) break
            if (addFree(out, occupied, LookPart(Pieces.RUBBLE[rnd.nextInt(Pieces.RUBBLE.size)], x, y, 0, 10, rnd.nextInt(4), Role.RUBBLE))) rubble--
        }
        // Fires: on what is left of the roof, then on the ground inside.
        var fires = FIRE_COUNT[damage]
        val roofs = out.filter { it.role == Role.ROOF }.shuffled(rnd)
        for (r in roofs.take(fires / 2 + 1)) {
            if (fires <= 0) break
            if (addFree(out, occupied, LookPart(Pieces.FIRE, r.dx, r.dy, r.z, 10, 0, Role.FIRE), r.z)) fires--
        }
        for ((x, y) in spots) {
            if (fires <= 0) break
            if (addFree(out, occupied, LookPart(Pieces.FIRE, x, y, 0, 10, 0, Role.FIRE))) fires--
        }
        return out
    }

    private fun ruin(look: Look, variant: Int): List<LookPart> {
        val rnd = Random(look.parts.size * 7 + variant)
        val walls = look.parts.filter { it.role == Role.WALL }.shuffled(rnd)
        val out = ArrayList(walls.take(walls.size * 2 / 5))
        val occupied = HashSet<Long>()
        for (p in out) occupied += tileKey(p.dx, p.dy, p.layer)
        val houses = wallBounds(look)
        var rubble = 4 + houses.sumOf { (it.x1 - it.x0 + 1) * (it.y1 - it.y0 + 1) } / 6
        val spots = houses.flatMap { b -> (b.x0..b.x1).flatMap { x -> (b.y0..b.y1).map { y -> x to y } } }.shuffled(rnd)
        for ((x, y) in spots) {
            if (rubble <= 0) break
            if (addFree(out, occupied, LookPart(Pieces.RUBBLE[rnd.nextInt(Pieces.RUBBLE.size)], x, y, 0, 10, rnd.nextInt(4), Role.RUBBLE))) rubble--
        }
        return out
    }

    private fun tileKey(x: Int, y: Int, layer: Int): Long = (x.toLong() shl 24) or (y.toLong() shl 4) or layer.toLong()

    /** Adds [p] if nothing of its layer stands on its tiles. Returns true if added. */
    private fun addFree(out: MutableList<LookPart>, occupied: MutableSet<Long>, p: LookPart, z: Int = 0): Boolean {
        val def = SceneryDefinition.forId(p.id)
        val sx = if (p.rotation and 1 == 1) def?.sizeY ?: 1 else def?.sizeX ?: 1
        val sy = if (p.rotation and 1 == 1) def?.sizeX ?: 1 else def?.sizeY ?: 1
        val keys = ArrayList<Long>()
        for (x in 0 until sx) for (y in 0 until sy) keys += tileKey(p.dx + x, p.dy + y, p.layer) + z * 1_000_000_000L
        if (keys.any { it in occupied }) return false
        occupied += keys
        out += p
        return true
    }
}

/** Cache objects the looks are made of. Ids are from the 530 cache, as used on the real map. */
object Pieces {
    /** Lumbridge cow field fence (wall type: one tile edge). */
    const val WOOD_FENCE = 23848
    /** Barbarian Village standing torch. */
    const val STANDING_TORCH = 11606
    /** The ordinary fire. */
    const val FIRE = 2732
    const val SCAFFOLD = 1612
    const val LOG_PILE = 309
    const val STONE_PILE = 14556
    const val CRATES = 357
    const val PLANKS = 5582
    const val BARREL = 362
    const val CRATE = 355
    const val SACKS = 365
    const val HAY_BALES = 299
    const val DUMMY = 2038
    const val ARCHERY_TARGET = 37095
    const val WEAPON_RACK = 6066
    val RUBBLE = intArrayOf(2508, 2509, 38183, 38184)

    /** A one-tile wall block: wooden barricade (Age I), then stone pillars. */
    fun wallPiece(age: Int): Int = when (age) {
        1 -> 40316
        2 -> 28654
        else -> 25152
    }
}
