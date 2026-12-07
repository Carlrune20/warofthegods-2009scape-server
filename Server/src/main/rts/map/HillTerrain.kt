package rts.map

import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Natural rolling terrain for generated maps, meant to read as a heavily upscaled stretch of the
 * countryside west of Lumbridge: broad rises and shallow basins across the whole map, rolling hills
 * on top, the odd long ridge, flatter valley floors, and small bumps so close-up ground is never
 * perfectly smooth. Everything stays gently sloped, so the whole map is walkable and buildable.
 *
 * Heights are in map-file units: the client renders a height of h as h * 8, and a tile is 128 wide,
 * so a slope of 1 unit per tile is about 3.6 degrees.
 */
object HillTerrain {
    /** Lowest valley floor. */
    const val BASE = 14.0

    /** Height difference between the lowest valley and the highest hilltop (before the edge rise). */
    const val RELIEF = 185.0

    /** Extra height the land gains towards the map edge, so the map sits in a shallow bowl of hills. */
    private const val EDGE_RISE = 34.0
    private const val EDGE_RISE_WIDTH = 56.0

    /**
     * Builds the height field for a [w] x [h] map. Noise is sampled in map coordinates, so the
     * result is seamless across region borders. Values are doubles so later steps can blend them.
     */
    fun generate(seed: Long, w: Int, h: Int): Array<DoubleArray> {
        val rnd = Random(seed)
        val warpX = GradientNoise(rnd.nextLong())
        val warpY = GradientNoise(rnd.nextLong())
        val broad = GradientNoise(rnd.nextLong())
        val hills = GradientNoise(rnd.nextLong())
        val ridges = GradientNoise(rnd.nextLong())
        val detail = GradientNoise(rnd.nextLong())

        // The noise wavelengths are fixed in tiles (not scaled with the map), so a 512 map has
        // a few broad rises, a couple of dozen hills, and a ridge or two.
        val raw = Array(w) { DoubleArray(h) }
        var lo = Double.MAX_VALUE
        var hi = -Double.MAX_VALUE
        for (x in 0 until w) for (y in 0 until h) {
            // Domain warp: bends the hills into irregular, organic shapes instead of round blobs.
            // Kept weak enough that the warp never folds the terrain over itself (no creases).
            val qx = x + 28 * warpX.fbm(x / 190.0, y / 190.0, 2)
            val qy = y + 28 * warpY.fbm(x / 190.0, y / 190.0, 2)
            val b = broad.fbm(qx / 330.0, qy / 330.0, 2)
            val r = hills.fbm(qx / 115.0, qy / 115.0, 4, gain = 0.45)
            // Ridged noise: long ridgelines where the noise crosses zero. A smoothed abs() rounds
            // the crest, so ridges are soft instead of knife-edged.
            val n = ridges.fbm(qx / 210.0, qy / 210.0, 2) * 1.6
            val ridge = (1 - sqrt(n * n + 0.012)).coerceAtLeast(0.0).pow(3)
            val v = b * 1.1 + r * 1.4 + ridge * 0.35
            raw[x][y] = v
            if (v < lo) lo = v
            if (v > hi) hi = v
        }

        val height = Array(w) { DoubleArray(h) }
        for (x in 0 until w) for (y in 0 until h) {
            var v = (raw[x][y] - lo) / (hi - lo)
            // Flatter valley floors and meadows, rounder hilltops.
            v = v.pow(1.35)
            var z = BASE + v * RELIEF
            // Small bumps (about +-3 units) so the ground has texture up close.
            z += detail.fbm(x / 16.0, y / 16.0, 2) * 7
            // A shallow rise towards the edges frames the map when it is seen from far away.
            val edge = min(min(x.toDouble(), y.toDouble()), min(w - 1 - x.toDouble(), h - 1 - y.toDouble()))
            if (edge < EDGE_RISE_WIDTH) {
                val t = 1 - edge / EDGE_RISE_WIDTH
                z += EDGE_RISE * t * t * (3 - 2 * t)
            }
            height[x][y] = z
        }
        return height
    }

    /**
     * Levels a round area of radius [r] to its average height, blending smoothly into the
     * surrounding terrain over [margin] tiles. Used for clearings and points of interest, so they
     * are good places to build.
     */
    fun flatten(height: Array<DoubleArray>, cx: Int, cy: Int, r: Int, margin: Int) {
        val w = height.size
        val h = height[0].size
        var sum = 0.0
        var n = 0
        for (x in max(0, cx - r)..min(w - 1, cx + r)) for (y in max(0, cy - r)..min(h - 1, cy + r)) {
            if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r) { sum += height[x][y]; n++ }
        }
        if (n == 0) return
        val target = sum / n
        val outer = r + margin
        for (x in max(0, cx - outer)..min(w - 1, cx + outer)) for (y in max(0, cy - outer)..min(h - 1, cy + outer)) {
            val d = sqrt(((x - cx) * (x - cx) + (y - cy) * (y - cy)).toDouble())
            if (d > outer) continue
            val t = if (d <= r) 1.0 else {
                val s = 1 - (d - r) / margin
                s * s * (3 - 2 * s)
            }
            height[x][y] += (target - height[x][y]) * t
        }
    }

    /** Converts to map-file heights (0..255; 1 is not allowed in the file, it means 0). */
    fun toFileHeight(z: Double): Int {
        val v = Math.round(z).toInt().coerceIn(0, 255)
        return if (v == 1) 2 else v
    }

    /** Seeded 2D gradient (Perlin) noise. [noise] is roughly in [-0.7, 0.7], smooth and isotropic. */
    private class GradientNoise(seed: Long) {
        private val perm = IntArray(512)
        private val gx = DoubleArray(256)
        private val gy = DoubleArray(256)

        init {
            val r = Random(seed)
            val p = IntArray(256) { it }
            for (i in 255 downTo 1) {
                val j = r.nextInt(i + 1)
                val tmp = p[i]; p[i] = p[j]; p[j] = tmp
            }
            for (i in 0 until 512) perm[i] = p[i and 255]
            for (i in 0 until 256) {
                val a = r.nextDouble() * 2 * Math.PI
                gx[i] = cos(a)
                gy[i] = sin(a)
            }
        }

        private fun fade(t: Double) = t * t * t * (t * (t * 6 - 15) + 10)

        private fun grad(ix: Int, iy: Int, dx: Double, dy: Double): Double {
            val g = perm[(perm[ix and 255] + iy) and 511] and 255
            return gx[g] * dx + gy[g] * dy
        }

        fun noise(x: Double, y: Double): Double {
            val x0 = floor(x).toInt()
            val y0 = floor(y).toInt()
            val fx = x - x0
            val fy = y - y0
            val u = fade(fx)
            val v = fade(fy)
            val a = grad(x0, y0, fx, fy)
            val b = grad(x0 + 1, y0, fx - 1, fy)
            val c = grad(x0, y0 + 1, fx, fy - 1)
            val d = grad(x0 + 1, y0 + 1, fx - 1, fy - 1)
            val top = a + (b - a) * u
            val bottom = c + (d - c) * u
            return top + (bottom - top) * v
        }

        /** Fractal sum of [octaves] layers. Each octave is rotated so the lattice never lines up. */
        fun fbm(x: Double, y: Double, octaves: Int, gain: Double = 0.5): Double {
            var sum = 0.0
            var amp = 1.0
            var norm = 0.0
            var px = x
            var py = y
            for (i in 0 until octaves) {
                sum += noise(px + i * 17.3, py - i * 9.1) * amp
                norm += amp
                amp *= gain
                // Rotate by about 37 degrees and double the frequency.
                val nx = (px * 0.8 - py * 0.6) * 2.0
                val ny = (px * 0.6 + py * 0.8) * 2.0
                px = nx
                py = ny
            }
            return sum / norm
        }
    }
}
