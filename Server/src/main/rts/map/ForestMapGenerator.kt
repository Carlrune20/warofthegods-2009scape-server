package rts.map

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Generates a hilly, water-free woodland map in the style of the forest west of Lumbridge:
 * grass with dirt patches, winding dirt paths, clusters of normal trees and oaks, a few dead trees,
 * bushes, ferns, flowers and the odd rock, plus clearings. The map can span several regions; noise is
 * sampled in map coordinates so terrain flows seamlessly across region borders. The ground rolls in
 * natural hills ([HillTerrain]); clearings and points of interest are levelled so they are good
 * places to build.
 *
 * The outer edge is a dense tree line on blocked tiles, so nobody can walk off the map.
 * Goblins, spiders and the occasional mugger are placed as [GeneratedMap.NpcSpawn]s.
 */
object ForestMapGenerator {
    // Underlays (map-file values = definition id + 1)
    private const val UNDER_GRASS = 48
    private const val UNDER_GRASS_LIGHT = 50
    private const val UNDER_GRASS_DRY = 49
    private const val UNDER_DIRT = 63
    private const val UNDER_DIRT_LIGHT = 64

    // Overlays
    private const val OVER_PATH = 172
    private const val OVER_STONE = 56 // grey cobbled floor (definition 55)

    private const val SETTING_BLOCKED = 1

    // Scenery
    private val TREES = intArrayOf(1276, 1278) // "Tree", 2x2
    private const val OAK = 1281 // 3x3
    private val DEAD_TREES = intArrayOf(1286, 1289) // 1x1
    private val BIG_DEAD_TREES = intArrayOf(1282, 1283) // 2x2
    private val BUSHES = intArrayOf(1124, 1125) // 1x1, blocking
    private val ROCKS = intArrayOf(2581, 2582) // 1x1
    private val GROUND_DECOR = intArrayOf(1189, 1192, 1193, 1195, 1298, 1299, 1300) // daisies, flowers, ferns

    // Features
    private const val WELL = 884 // 2x2
    private val RUIN_WALLS = intArrayOf(4068, 4079, 24749, 11844, 12737) // broken / crumbling wall pieces, 1x1
    private val RUIN_PILLARS = intArrayOf(36696, 36697, 36699, 36701, 36702) // ruined pillars, 1x1
    private val RUBBLE = intArrayOf(2508, 2509) // 1x1
    private const val RUBBLE_PILE = 12749 // 2x2
    private const val BROKEN_CART = 23055 // 2x3
    private const val MINE_CART = 637 // 1x1

    // Map icons are invisible ground-decoration locs: id = MAP_FUNCTION_BASE + map function.
    // The client shows them on the minimap and on the generated world map.
    private const val MAP_FUNCTION_BASE = 2733
    private const val ICON_MINING_SITE = 8
    private const val ICON_WATER_SOURCE = 38
    /** Mining rocks, weighted: copper and tin common, then iron, coal and clay, rarely gold and mithril. */
    private val MINE_ROCKS = intArrayOf(2090, 2091, 2090, 2091, 2094, 2095, 2094, 2095, 2092, 2093, 2092, 2096, 2097, 2108, 2109, 2098, 2102)

    // NPCs
    private val GOBLINS = intArrayOf(100, 101) // level 2 and 5
    private val SPIDERS = intArrayOf(59, 61) // giant spider (2), spider (1)
    private const val MUGGER = 175 // level 6

    private const val EDGE_BLOCKED = 2 // outermost tiles that are always blocked
    private const val EDGE_FOREST = 7 // dense tree line inside the blocked edge
    private const val SPAWN_CLEARING = 9

    /** Monsters keep this far from the edge of a team base clearing. */
    private const val BASE_MONSTER_MARGIN = 24

    /**
     * @param bases RTS team bases (map-local x, y, radius): kept clear of trees and scenery, levelled, and
     *   free of monsters within [BASE_MONSTER_MARGIN] tiles of their edge.
     */
    fun generate(seed: Long, baseRegionX: Int, baseRegionY: Int, regionsX: Int, regionsY: Int, bases: List<IntArray> = emptyList()): GeneratedMap {
        val w = regionsX * 64
        val h = regionsY * 64
        val rnd = Random(seed)
        val terrainSeed = rnd.nextLong()
        val forestNoise = ValueNoise(rnd.nextLong())
        val moistureNoise = ValueNoise(rnd.nextLong())
        val dirtNoise = ValueNoise(rnd.nextLong())

        val height = HillTerrain.generate(terrainSeed, w, h)
        // Relative height (0 = lowest valley, 1 = highest hilltop) for grass colour.
        var hMin = Double.MAX_VALUE
        var hMax = -Double.MAX_VALUE
        for (col in height) for (z in col) { hMin = min(hMin, z); hMax = max(hMax, z) }
        val underlay = Array(w) { IntArray(h) }
        val overlay = Array(w) { IntArray(h) }
        val blocked = Array(w) { BooleanArray(h) }
        val forest = Array(w) { DoubleArray(h) }
        val occupied = Array(w) { BooleanArray(h) }
        val solid = Array(w) { BooleanArray(h) } // covered by blocking scenery

        val cx = w / 2
        val cy = h / 2

        // Clearings: the spawn plus a few scattered ones, where goblin camps go.
        val clearings = ArrayList<IntArray>() // x, y, radius
        clearings += intArrayOf(cx, cy, SPAWN_CLEARING)
        val extraClearings = max(2, (regionsX * regionsY) / 3)
        repeat(extraClearings) {
            clearings += intArrayOf(
                rnd.nextInt(EDGE_FOREST + 10, w - EDGE_FOREST - 10),
                rnd.nextInt(EDGE_FOREST + 10, h - EDGE_FOREST - 10),
                rnd.nextInt(5, 10),
            )
        }

        // Level the clearings: the spawn and the goblin camps sit on flat ground.
        for ((i, c) in clearings.withIndex()) {
            HillTerrain.flatten(height, c[0], c[1], c[2] + 1, if (i == 0) 14 else 10)
        }
        // Level team bases too, so buildings stand straight, easing back into the hills around them.
        for (b in bases) HillTerrain.flatten(height, b[0], b[1], b[2], 10)

        val campClearings = clearings.size // goblin camps only go in these
        clearings += bases

        for (x in 0 until w) for (y in 0 until h) {
            // Hilltops are a touch drier, valleys a touch lusher.
            val rel = (height[x][y] - hMin) / (hMax - hMin)
            val m = moistureNoise.fbm(x / 20.0, y / 20.0, 3) - (rel - 0.45) * 0.3
            val dirt = dirtNoise.fbm(x / 9.0, y / 9.0, 2)
            underlay[x][y] = when {
                dirt > 0.76 -> UNDER_DIRT
                dirt > 0.71 -> UNDER_DIRT_LIGHT
                m < 0.38 -> UNDER_GRASS_DRY
                m > 0.62 -> UNDER_GRASS_LIGHT
                else -> UNDER_GRASS
            }
            var f = forestNoise.fbm(x / 28.0, y / 28.0, 4)
            f = (f - 0.42) * 2.2 // most of the map is woodland, with open meadows between
            val edge = min(min(x, y), min(w - 1 - x, h - 1 - y))
            if (edge < EDGE_FOREST) f = 2.0
            for (c in clearings) {
                val dx = x - c[0]
                val dy = y - c[1]
                if (dx * dx + dy * dy <= c[2] * c[2]) f = -1.0
            }
            forest[x][y] = f
            if (edge < EDGE_BLOCKED) {
                blocked[x][y] = true
                occupied[x][y] = true
            }
        }

        // Winding dirt paths: a network joining every clearing (each to its nearest already-joined
        // point, starting from the spawn) plus a few exits towards the map edges.
        val nodes = ArrayList<IntArray>()
        for (i in 1 until clearings.size) nodes += intArrayOf(clearings[i][0], clearings[i][1])
        repeat(2 + regionsX / 2) {
            when (rnd.nextInt(4)) {
                0 -> nodes += intArrayOf(EDGE_FOREST + 2, rnd.nextInt(EDGE_FOREST, h - EDGE_FOREST))
                1 -> nodes += intArrayOf(w - EDGE_FOREST - 3, rnd.nextInt(EDGE_FOREST, h - EDGE_FOREST))
                2 -> nodes += intArrayOf(rnd.nextInt(EDGE_FOREST, w - EDGE_FOREST), EDGE_FOREST + 2)
                else -> nodes += intArrayOf(rnd.nextInt(EDGE_FOREST, w - EDGE_FOREST), h - EDGE_FOREST - 3)
            }
        }
        val joined = arrayListOf(intArrayOf(cx, cy))
        val segments = ArrayList<IntArray>() // x0, y0, x1, y1
        val pending = ArrayList(nodes)
        while (pending.isNotEmpty()) {
            var best = 0
            var bestFrom = 0
            var bestDist = Long.MAX_VALUE
            for (i in pending.indices) for (j in joined.indices) {
                val dx = (pending[i][0] - joined[j][0]).toLong()
                val dy = (pending[i][1] - joined[j][1]).toLong()
                val d = dx * dx + dy * dy
                if (d < bestDist) { bestDist = d; best = i; bestFrom = j }
            }
            val node = pending.removeAt(best)
            segments += intArrayOf(joined[bestFrom][0], joined[bestFrom][1], node[0], node[1])
            joined += node
        }
        val pathTiles = Array(w) { BooleanArray(h) }
        for (seg in segments) {
            carvePath(rnd, pathTiles, seg[0], seg[1], seg[2], seg[3], w, h)
        }
        for (x in 0 until w) for (y in 0 until h) {
            if (pathTiles[x][y] && !blocked[x][y]) {
                overlay[x][y] = OVER_PATH
                occupied[x][y] = true
            }
        }
        // Keep clearings free of scenery.
        for (c in clearings) {
            for (x in max(0, c[0] - c[2])..min(w - 1, c[0] + c[2])) for (y in max(0, c[1] - c[2])..min(h - 1, c[1] + c[2])) {
                val dx = x - c[0]
                val dy = y - c[1]
                if (dx * dx + dy * dy <= c[2] * c[2]) occupied[x][y] = true
            }
        }

        val locs = ArrayList<MapFileEncoder.Loc>()
        fun fits(x: Int, y: Int, size: Int): Boolean {
            if (x < 0 || y < 0 || x + size > w || y + size > h) return false
            // Keep each location inside one region so server and client clip it identically.
            if ((x and 63) + size > 64 || (y and 63) + size > 64) return false
            for (i in x until x + size) for (j in y until y + size) if (occupied[i][j]) return false
            return true
        }
        fun place(id: Int, x: Int, y: Int, size: Int, type: Int = 10, blocks: Boolean = true) {
            for (i in x until x + size) for (j in y until y + size) {
                occupied[i][j] = true
                if (blocks) solid[i][j] = true
            }
            locs += MapFileEncoder.Loc(id, x, y, 0, type, rnd.nextInt(4))
        }
        fun mapIcon(function: Int, x: Int, y: Int) {
            locs += MapFileEncoder.Loc(MAP_FUNCTION_BASE + function, x, y, 0, 22, 0)
        }

        // Points of interest: wells, small ruins and mines. Each reserves its area so trees stay out.
        val features = ArrayList<IntArray>() // x, y, radius
        fun areaFree(x0: Int, y0: Int, x1: Int, y1: Int): Boolean {
            if (x0 < EDGE_FOREST + 2 || y0 < EDGE_FOREST + 2 || x1 >= w - EDGE_FOREST - 2 || y1 >= h - EDGE_FOREST - 2) return false
            for (i in x0..x1) for (j in y0..y1) if (occupied[i][j] || pathTiles[i][j]) return false
            for (f in features) {
                val mx = (x0 + x1) / 2 - f[0]
                val my = (y0 + y1) / 2 - f[1]
                if (mx * mx + my * my < (f[2] + 12) * (f[2] + 12)) return false
            }
            for (c in clearings) {
                val mx = (x0 + x1) / 2 - c[0]
                val my = (y0 + y1) / 2 - c[1]
                if (mx * mx + my * my < (c[2] + 4) * (c[2] + 4)) return false
            }
            return true
        }
        fun clearAround(cx0: Int, cy0: Int, r: Int) {
            for (i in max(0, cx0 - r)..min(w - 1, cx0 + r)) for (j in max(0, cy0 - r)..min(h - 1, cy0 + r)) {
                if (forest[i][j] > -0.3) forest[i][j] = -0.3 // open ground: no trees, a few flowers
            }
        }
        fun findSite(size: Int): IntArray? {
            repeat(200) {
                val x = rnd.nextInt(w - size)
                val y = rnd.nextInt(h - size)
                if (areaFree(x - 2, y - 2, x + size + 1, y + size + 1)) return intArrayOf(x, y)
            }
            return null
        }
        val regionTotal = regionsX * regionsY

        // Wells, about one per two regions.
        repeat(max(1, regionTotal / 2)) {
            val site = findSite(2) ?: return@repeat
            if (fits(site[0], site[1], 2)) {
                HillTerrain.flatten(height, site[0] + 1, site[1] + 1, 3, 6)
                place(WELL, site[0], site[1], 2)
                mapIcon(ICON_WATER_SOURCE, site[0], site[1])
                for (i in site[0] - 1..site[0] + 2) for (j in site[1] - 1..site[1] + 2) occupied[i][j] = true
                clearAround(site[0], site[1], 4)
                features += intArrayOf(site[0], site[1], 3)
            }
        }

        // Small ruins: a broken square of walls with ruined pillars at the corners and rubble inside.
        repeat(max(1, regionTotal / 3)) {
            val size = rnd.nextInt(5, 9)
            val site = findSite(size) ?: return@repeat
            val (x0, y0) = site[0] to site[1]
            val x1 = x0 + size - 1
            val y1 = y0 + size - 1
            HillTerrain.flatten(height, (x0 + x1) / 2, (y0 + y1) / 2, size / 2 + 2, 8)
            for (i in x0..x1) for (j in y0..y1) {
                underlay[i][j] = if (rnd.nextDouble() < 0.6) UNDER_DIRT else UNDER_DIRT_LIGHT
                // What is left of the old stone floor, with grass and dirt showing through the gaps.
                if (rnd.nextDouble() < 0.7) overlay[i][j] = OVER_STONE
            }
            for (i in x0..x1) for (j in y0..y1) {
                val corner = (i == x0 || i == x1) && (j == y0 || j == y1)
                val perimeter = i == x0 || i == x1 || j == y0 || j == y1
                when {
                    corner && fits(i, j, 1) -> place(RUIN_PILLARS[rnd.nextInt(RUIN_PILLARS.size)], i, j, 1)
                    perimeter && rnd.nextDouble() < 0.75 && fits(i, j, 1) -> place(RUIN_WALLS[rnd.nextInt(RUIN_WALLS.size)], i, j, 1)
                    !perimeter && rnd.nextDouble() < 0.08 && fits(i, j, 1) -> place(RUBBLE[rnd.nextInt(RUBBLE.size)], i, j, 1)
                }
            }
            // The occasional bigger rubble pile or broken cart just outside.
            when (rnd.nextInt(3)) {
                0 -> if (fits(x1 + 2, y0, 2)) place(RUBBLE_PILE, x1 + 2, y0, 2)
                1 -> if (fits(x0, y1 + 2, 2)) place(BROKEN_CART, x0, y1 + 2, 2)
            }
            for (i in x0 - 1..x1 + 1) for (j in y0 - 1..y1 + 1) occupied[i][j] = true
            clearAround((x0 + x1) / 2, (y0 + y1) / 2, size / 2 + 4)
            features += intArrayOf((x0 + x1) / 2, (y0 + y1) / 2, size / 2 + 2)
        }

        // Mines: a raised, rocky patch with a cluster of mining rocks and a mine cart.
        repeat(max(1, regionTotal / 4)) {
            val radius = rnd.nextInt(5, 9)
            val site = findSite(radius * 2) ?: return@repeat
            val mx = site[0] + radius
            val my = site[1] + radius
            HillTerrain.flatten(height, mx, my, radius + 3, 6)
            for (i in mx - radius - 3..mx + radius + 3) for (j in my - radius - 3..my + radius + 3) {
                val d = sqrt(((i - mx) * (i - mx) + (j - my) * (j - my)).toDouble())
                if (d <= radius + 3) {
                    val t = 1 - d / (radius + 3)
                    height[i][j] += t * t * (3 - 2 * t) * 16 // a small, rounded rise
                }
                if (d <= radius) underlay[i][j] = if (rnd.nextDouble() < 0.7) UNDER_DIRT else UNDER_DIRT_LIGHT
            }
            val rocks = rnd.nextInt(8, 17)
            var placed = 0
            repeat(rocks * 6) {
                if (placed >= rocks) return@repeat
                val rx = mx + rnd.nextInt(-radius + 1, radius)
                val ry = my + rnd.nextInt(-radius + 1, radius)
                // No two rocks side by side, so every rock can be reached.
                var neighbour = false
                for (i in rx - 1..rx + 1) for (j in ry - 1..ry + 1) if (solid[i][j]) neighbour = true
                if (!neighbour && fits(rx, ry, 1)) {
                    place(MINE_ROCKS[rnd.nextInt(MINE_ROCKS.size)], rx, ry, 1)
                    placed++
                }
            }
            if (fits(mx + radius, my, 1)) place(MINE_CART, mx + radius, my, 1)
            mapIcon(ICON_MINING_SITE, mx, my)
            for (i in mx - radius - 1..mx + radius + 1) for (j in my - radius - 1..my + radius + 1) occupied[i][j] = true
            clearAround(mx, my, radius + 3)
            features += intArrayOf(mx, my, radius + 1)
        }

        // The tree line on the edge: as dense as it gets.
        for (x in 0 until w step 2) for (y in 0 until h step 2) {
            val edge = min(min(x, y), min(w - 1 - x, h - 1 - y))
            if (edge in EDGE_BLOCKED until EDGE_FOREST && fits(x, y, 2) && rnd.nextDouble() < 0.85) {
                place(TREES[rnd.nextInt(TREES.size)], x, y, 2)
            }
        }

        // Woodland scenery, scaled with the map area.
        val attempts = w * h
        repeat(attempts) {
            val x = rnd.nextInt(w)
            val y = rnd.nextInt(h)
            val f = forest[x][y]
            val r = rnd.nextDouble()
            when {
                f > 0.25 && r < 0.02 * f && fits(x, y, 3) -> place(OAK, x, y, 3)
                f > 0.1 && r < 0.3 * f && fits(x, y, 2) -> place(TREES[rnd.nextInt(TREES.size)], x, y, 2)
                f > 0.0 && r < 0.006 && fits(x, y, 2) -> place(BIG_DEAD_TREES[rnd.nextInt(BIG_DEAD_TREES.size)], x, y, 2)
                f > -0.2 && r < 0.008 && fits(x, y, 1) -> place(DEAD_TREES[rnd.nextInt(DEAD_TREES.size)], x, y, 1)
                f > 0.0 && r < 0.025 && fits(x, y, 1) -> place(BUSHES[rnd.nextInt(BUSHES.size)], x, y, 1)
                r < 0.0025 && fits(x, y, 1) -> place(ROCKS[rnd.nextInt(ROCKS.size)], x, y, 1)
                f > -0.5 && r < 0.03 && fits(x, y, 1) -> place(GROUND_DECOR[rnd.nextInt(GROUND_DECOR.size)], x, y, 1, type = 22, blocks = false)
            }
        }

        // NPCs.
        val npcs = ArrayList<GeneratedMap.NpcSpawn>()
        val npcTaken = HashSet<Int>()
        fun walkable(x: Int, y: Int): Boolean {
            if (x < EDGE_FOREST || y < EDGE_FOREST || x >= w - EDGE_FOREST || y >= h - EDGE_FOREST) return false
            if (blocked[x][y]) return false
            return !solid[x][y] && npcTaken.add((x shl 16) or y)
        }
        fun spawnNear(id: Int, x: Int, y: Int, spread: Int, radius: Int) {
            repeat(20) {
                val sx = x + rnd.nextInt(-spread, spread + 1)
                val sy = y + rnd.nextInt(-spread, spread + 1)
                if (walkable(sx, sy)) {
                    npcs += GeneratedMap.NpcSpawn(id, sx, sy, radius)
                    return
                }
            }
        }
        // Goblin camps in the clearings (not the spawn clearing or team bases).
        for (i in 1 until campClearings) {
            val c = clearings[i]
            repeat(rnd.nextInt(3, 6)) { spawnNear(GOBLINS[rnd.nextInt(GOBLINS.size)], c[0], c[1], c[2], 6) }
        }
        // Spiders and lone goblins in the woods; the occasional mugger by a path.
        val regionCount = regionsX * regionsY
        repeat(regionCount * 6) {
            spawnNear(SPIDERS[rnd.nextInt(SPIDERS.size)], rnd.nextInt(w), rnd.nextInt(h), 0, 4)
        }
        repeat(regionCount * 4) {
            spawnNear(GOBLINS[rnd.nextInt(GOBLINS.size)], rnd.nextInt(w), rnd.nextInt(h), 0, 6)
        }
        val pathList = ArrayList<IntArray>()
        for (x in 0 until w) for (y in 0 until h) if (overlay[x][y] == OVER_PATH) pathList += intArrayOf(x, y)
        repeat(max(1, regionCount)) {
            if (pathList.isNotEmpty()) {
                val p = pathList[rnd.nextInt(pathList.size)]
                spawnNear(MUGGER, p[0], p[1], 3, 8)
            }
        }
        // Never right on top of the player, nor near a team base.
        npcs.removeAll { abs(it.x - cx) <= SPAWN_CLEARING && abs(it.y - cy) <= SPAWN_CLEARING }
        npcs.removeAll { n -> bases.any { b -> (n.x - b[0]) * (n.x - b[0]) + (n.y - b[1]) * (n.y - b[1]) <= (b[2] + BASE_MONSTER_MARGIN) * (b[2] + BASE_MONSTER_MARGIN) } }

        // Slice into regions and encode.
        val regions = ArrayList<GeneratedRegion>()
        val locsByRegion = locs.groupBy { (it.x shr 6) * regionsY + (it.y shr 6) }
        for (rx in 0 until regionsX) for (ry in 0 until regionsY) {
            val tiles = Array(64) { lx ->
                Array(64) { ly ->
                    val x = rx * 64 + lx
                    val y = ry * 64 + ly
                    MapFileEncoder.Tile().also { t ->
                        t.height = HillTerrain.toFileHeight(height[x][y])
                        t.underlay = underlay[x][y]
                        t.overlay = overlay[x][y]
                        t.settings = if (blocked[x][y]) SETTING_BLOCKED else 0
                    }
                }
            }
            val regionLocs = (locsByRegion[rx * regionsY + ry] ?: emptyList()).map {
                it.copy(x = it.x and 63, y = it.y and 63)
            }
            val regionId = ((baseRegionX + rx) shl 8) or (baseRegionY + ry)
            regions += GeneratedRegion(
                regionId = regionId,
                seed = seed,
                terrain = MapFileEncoder.encodeTerrain(tiles),
                locs = MapFileEncoder.encodeLocs(regionLocs),
                spawnLocalX = -1,
                spawnLocalY = -1,
            )
        }

        return GeneratedMap(seed, baseRegionX, baseRegionY, regionsX, regionsY, regions, cx, cy + 2, npcs)
    }

    /** Draws a wobbly, two-tile-wide path from (x0, y0) towards (x1, y1). */
    private fun carvePath(rnd: Random, path: Array<BooleanArray>, x0: Int, y0: Int, x1: Int, y1: Int, w: Int, h: Int) {
        var x = x0.toDouble()
        var y = y0.toDouble()
        var angle = Math.atan2((y1 - y0).toDouble(), (x1 - x0).toDouble())
        var steps = 0
        while (steps++ < (w + h) * 3) {
            val dx = x1 - x
            val dy = y1 - y
            if (sqrt(dx * dx + dy * dy) < 2) break
            val target = Math.atan2(dy, dx)
            var diff = target - angle
            while (diff > Math.PI) diff -= 2 * Math.PI
            while (diff < -Math.PI) diff += 2 * Math.PI
            angle += diff * 0.15 + (rnd.nextDouble() - 0.5) * 0.6
            x += Math.cos(angle)
            y += Math.sin(angle)
            val ix = floor(x).toInt()
            val iy = floor(y).toInt()
            for (i in ix..ix + 1) for (j in iy..iy + 1) {
                if (i in 0 until w && j in 0 until h) path[i][j] = true
            }
        }
    }

    /** Small seeded 2D value noise, values roughly in [0, 1]. */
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
