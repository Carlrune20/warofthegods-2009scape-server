package rts.map

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Procedurally generates a single 64x64 region: an island of grass, dirt and sand surrounded
 * by water, with clusters of trees, scattered rocks and flowers. The outer ring is always water,
 * so nobody can walk off the generated map into the void.
 *
 * All ids are existing 2009 cache assets. Floor ids are map-file values (definition id + 1),
 * picked from what the stock world map uses most.
 */
object RegionGenerator {
    // Underlays (map-file values)
    private const val UNDER_GRASS = 48
    private const val UNDER_GRASS_LIGHT = 50
    private const val UNDER_GRASS_DRY = 49
    private const val UNDER_DIRT = 63
    private const val UNDER_SAND = 61

    // Overlays (map-file values)
    private const val OVER_WATER = 112 // the overlay used by almost every blocked sea/river tile
    private const val OVER_PATH = 172 // dirt road

    private const val SETTING_BLOCKED = 1

    private const val WATER_LEVEL = 0.30
    private const val SHORE_LEVEL = 0.35
    private const val WATER_HEIGHT = 10
    private const val BORDER = 3

    // Scenery (location) ids
    private val TREES = intArrayOf(1276, 1278) // "Tree", 2x2
    private const val OAK = 1281 // 3x3
    private const val WILLOW = 1308 // 2x2, near water
    private val DEAD_TREES = intArrayOf(1286, 1289) // 1x1
    private val ROCKS = intArrayOf(2581, 2582) // "Rock", 1x1
    private val BIG_ROCKS = intArrayOf(2277, 2278) // "Rock", 2x2
    private val FLOWERS = intArrayOf(1189, 1192, 1193, 1195, 1298, 1299, 1300) // daisies, flowers, ferns (no clipping)

    private const val SIZE = MapFileEncoder.SIZE
    private const val CLEARING_RADIUS = 6

    fun generate(regionId: Int, seed: Long): GeneratedRegion {
        val rnd = Random(seed)
        val elevationNoise = ValueNoise(rnd.nextLong())
        val moistureNoise = ValueNoise(rnd.nextLong())
        val center = SIZE / 2

        val elevation = Array(SIZE) { DoubleArray(SIZE) }
        val moisture = Array(SIZE) { DoubleArray(SIZE) }
        for (x in 0 until SIZE) for (y in 0 until SIZE) {
            val dx = (x - center + 0.5) / center
            val dy = (y - center + 0.5) / center
            val dist = sqrt(dx * dx + dy * dy)
            var e = elevationNoise.fbm(x / 16.0, y / 16.0, 4)
            e = (e - 0.5) * 1.6 + 0.62 - dist * dist * 0.6 // island falloff, with inland lakes
            if (dist < CLEARING_RADIUS / center.toDouble()) e = max(e, SHORE_LEVEL + 0.08) // dry spawn
            elevation[x][y] = e
            moisture[x][y] = moistureNoise.fbm(x / 10.0, y / 10.0, 3)
        }

        val tiles = Array(SIZE) { Array(SIZE) { MapFileEncoder.Tile() } }
        val water = Array(SIZE) { BooleanArray(SIZE) }
        for (x in 0 until SIZE) for (y in 0 until SIZE) {
            val t = tiles[x][y]
            val e = elevation[x][y]
            val border = x < BORDER || y < BORDER || x >= SIZE - BORDER || y >= SIZE - BORDER
            if (border || e < WATER_LEVEL) {
                water[x][y] = true
                t.underlay = UNDER_SAND
                t.overlay = OVER_WATER
                t.settings = SETTING_BLOCKED
                t.height = WATER_HEIGHT
                continue
            }
            t.height = WATER_HEIGHT + 4 + ((e - WATER_LEVEL) * 90).toInt()
            t.underlay = when {
                e < SHORE_LEVEL -> UNDER_SAND
                moisture[x][y] < 0.33 -> UNDER_DIRT
                moisture[x][y] < 0.45 -> UNDER_GRASS_DRY
                moisture[x][y] > 0.65 -> UNDER_GRASS_LIGHT
                else -> UNDER_GRASS
            }
        }

        // A dirt path from the spawn clearing towards the east and west shores.
        val pathY = center
        for (x in 0 until SIZE) {
            for (y in pathY - 1..pathY) {
                if (!water[x][y]) {
                    tiles[x][y].overlay = OVER_PATH
                }
            }
        }

        val occupied = Array(SIZE) { BooleanArray(SIZE) }
        for (x in 0 until SIZE) for (y in pathY - 1..pathY) occupied[x][y] = true
        for (x in 0 until SIZE) for (y in 0 until SIZE) {
            val dx = x - center
            val dy = y - center
            if (dx * dx + dy * dy <= CLEARING_RADIUS * CLEARING_RADIUS) occupied[x][y] = true
        }

        val locs = ArrayList<MapFileEncoder.Loc>()
        fun fits(x: Int, y: Int, size: Int): Boolean {
            if (x < 1 || y < 1 || x + size > SIZE - 1 || y + size > SIZE - 1) return false
            for (i in x until x + size) for (j in y until y + size) {
                if (occupied[i][j] || water[i][j]) return false
            }
            return true
        }
        fun place(id: Int, x: Int, y: Int, size: Int, type: Int = 10) {
            for (i in x until x + size) for (j in y until y + size) occupied[i][j] = true
            locs += MapFileEncoder.Loc(id, x, y, 0, type, rnd.nextInt(4))
        }
        fun nearWater(x: Int, y: Int): Boolean {
            for (i in max(0, x - 2)..min(SIZE - 1, x + 3)) for (j in max(0, y - 2)..min(SIZE - 1, y + 3)) {
                if (water[i][j]) return true
            }
            return false
        }

        // Large features first so they get room.
        for (attempt in 0 until 2500) {
            val x = rnd.nextInt(SIZE)
            val y = rnd.nextInt(SIZE)
            val m = moisture[x][y]
            val e = elevation[x][y]
            when {
                m > 0.58 && rnd.nextDouble() < 0.06 && fits(x, y, 3) -> place(OAK, x, y, 3)
                m > 0.56 && rnd.nextDouble() < 0.6 && fits(x, y, 2) ->
                    place(if (nearWater(x, y)) WILLOW else TREES[rnd.nextInt(TREES.size)], x, y, 2)
                e > 0.62 && rnd.nextDouble() < 0.10 && fits(x, y, 2) -> place(BIG_ROCKS[rnd.nextInt(BIG_ROCKS.size)], x, y, 2)
            }
        }
        for (attempt in 0 until 1500) {
            val x = rnd.nextInt(SIZE)
            val y = rnd.nextInt(SIZE)
            val m = moisture[x][y]
            val e = elevation[x][y]
            when {
                e > 0.5 && rnd.nextDouble() < 0.05 && fits(x, y, 1) -> place(ROCKS[rnd.nextInt(ROCKS.size)], x, y, 1)
                m < 0.35 && rnd.nextDouble() < 0.03 && fits(x, y, 1) -> place(DEAD_TREES[rnd.nextInt(DEAD_TREES.size)], x, y, 1)
                m > 0.4 && rnd.nextDouble() < 0.06 && fits(x, y, 1) -> place(FLOWERS[rnd.nextInt(FLOWERS.size)], x, y, 1, type = 22)
            }
        }

        return GeneratedRegion(
            regionId = regionId,
            seed = seed,
            terrain = MapFileEncoder.encodeTerrain(tiles),
            locs = MapFileEncoder.encodeLocs(locs),
            spawnLocalX = center,
            spawnLocalY = center + 2,
        )
    }

    /** Small seeded 2D value noise, returns values roughly in [0, 1]. */
    private class ValueNoise(seed: Long) {
        private val perm = IntArray(512)
        private val values = DoubleArray(256)

        init {
            val r = Random(seed)
            val p = IntArray(256) { it }
            for (i in 255 downTo 1) {
                val j = r.nextInt(i + 1)
                val tmp = p[i]; p[i] = p[j]; p[j] = tmp
            }
            for (i in 0 until 512) perm[i] = p[i and 255]
            for (i in 0 until 256) values[i] = r.nextDouble()
        }

        private fun lattice(x: Int, y: Int) = values[perm[(perm[x and 255] + y) and 511] and 255]

        private fun smooth(t: Double) = t * t * (3 - 2 * t)

        fun noise(x: Double, y: Double): Double {
            val x0 = floor(x).toInt()
            val y0 = floor(y).toInt()
            val fx = smooth(x - x0)
            val fy = smooth(y - y0)
            val a = lattice(x0, y0)
            val b = lattice(x0 + 1, y0)
            val c = lattice(x0, y0 + 1)
            val d = lattice(x0 + 1, y0 + 1)
            val top = a + (b - a) * fx
            val bottom = c + (d - c) * fx
            return top + (bottom - top) * fy
        }

        fun fbm(x: Double, y: Double, octaves: Int): Double {
            var sum = 0.0
            var amp = 1.0
            var freq = 1.0
            var norm = 0.0
            for (i in 0 until octaves) {
                sum += noise(x * freq, y * freq) * amp
                norm += amp
                amp *= 0.5
                freq *= 2.0
            }
            return sum / norm
        }
    }
}
