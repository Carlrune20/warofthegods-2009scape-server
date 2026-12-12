package rts.editor

import core.cache.Cache

/**
 * A 530 model (cache index 7), decoded the way the client's `RawModel` does it, keeping only what the editor's
 * preview needs: vertices, triangles, colours, textures and transparency. Transforms match the client's, so a loc or
 * NPC assembled here lines up with the game.
 */
class EditorModel private constructor(
    var vertexCount: Int,
    var triangleCount: Int,
    var vx: IntArray,
    var vy: IntArray,
    var vz: IntArray,
    var ta: IntArray,
    var tb: IntArray,
    var tc: IntArray,
    var colors: ShortArray,
    var textures: ShortArray?,
    var alpha: ByteArray?,
    var info: ByteArray?,
) {
    fun copy(): EditorModel = EditorModel(
        vertexCount, triangleCount, vx.copyOf(), vy.copyOf(), vz.copyOf(), ta.copyOf(), tb.copyOf(), tc.copyOf(),
        colors.copyOf(), textures?.copyOf(), alpha?.copyOf(), info?.copyOf(),
    )

    fun translate(x: Int, y: Int, z: Int) {
        for (v in 0 until vertexCount) {
            vx[v] += x; vy[v] += y; vz[v] += z
        }
    }

    fun resize(x: Int, y: Int, z: Int) {
        for (v in 0 until vertexCount) {
            vx[v] = vx[v] * x / 128; vy[v] = vy[v] * y / 128; vz[v] = vz[v] * z / 128
        }
    }

    /** Rotation 1 of a loc. */
    fun swapXz() {
        for (v in 0 until vertexCount) {
            val t = vx[v]; vx[v] = vz[v]; vz[v] = -t
        }
    }

    /** Rotation 2 of a loc. */
    fun negateXz() {
        for (v in 0 until vertexCount) {
            vx[v] = -vx[v]; vz[v] = -vz[v]
        }
    }

    /** Rotation 3 of a loc. */
    fun rotateCounterClockwise() {
        for (v in 0 until vertexCount) {
            val t = vz[v]; vz[v] = vx[v]; vx[v] = -t
        }
    }

    /** An eighth turn, for diagonal wall decorations. */
    fun rotate45() {
        val sin = (65536.0 * Math.sin(Math.PI / 4)).toInt()
        val cos = (65536.0 * Math.cos(Math.PI / 4)).toInt()
        for (v in 0 until vertexCount) {
            val x = vz[v] * sin + vx[v] * cos shr 16
            vz[v] = vz[v] * cos - vx[v] * sin shr 16
            vx[v] = x
        }
    }

    fun mirror() {
        for (v in 0 until vertexCount) vz[v] = -vz[v]
        for (t in 0 until triangleCount) {
            val a = ta[t]; ta[t] = tc[t]; tc[t] = a
        }
    }

    fun recolor(src: Int, dst: Int) {
        for (t in 0 until triangleCount) if (colors[t].toInt() and 0xFFFF == src and 0xFFFF) colors[t] = dst.toShort()
    }

    fun retexture(src: Int, dst: Int) {
        val tex = textures ?: return
        for (t in 0 until triangleCount) if (tex[t].toInt() == src.toShort().toInt()) tex[t] = dst.toShort()
    }

    /** True if triangle [t] is drawn at all. */
    fun visible(t: Int): Boolean {
        val a = alpha?.get(t)?.toInt() ?: 0
        if (a == -1) return false
        val i = info?.get(t)?.toInt() ?: 0
        return i and 3 != 2
    }

    /** The distinct colours of the triangles, most used first (for recolouring: a recolour changes textured faces too). */
    fun palette(): List<Pair<Int, Int>> {
        val counts = HashMap<Int, Int>()
        for (t in 0 until triangleCount) {
            if (!visible(t)) continue
            val c = colors[t].toInt() and 0xFFFF
            counts[c] = (counts[c] ?: 0) + 1
        }
        return counts.entries.sortedByDescending { it.value }.map { it.key to it.value }
    }

    /** The distinct textures, most used first. */
    fun textureIds(): List<Pair<Int, Int>> {
        val tex = textures ?: return emptyList()
        val counts = HashMap<Int, Int>()
        for (t in 0 until triangleCount) {
            if (!visible(t)) continue
            val id = tex[t].toInt()
            if (id != -1) counts[id] = (counts[id] ?: 0) + 1
        }
        return counts.entries.sortedByDescending { it.value }.map { it.key to it.value }
    }

    companion object {
        private val cache = HashMap<Int, EditorModel?>()

        /** Model [id] from the cache, or null if there is none. Returns a copy that may be changed. */
        @Synchronized
        fun load(id: Int): EditorModel? {
            if (id < 0) return null
            val m = cache.getOrPut(id) {
                val data = try {
                    Cache.getIndexes()[7].getFileData(id, 0)
                } catch (e: Exception) {
                    null
                }
                if (data == null || data.size < 18) null else try {
                    decode(data)
                } catch (e: Exception) {
                    null
                }
            }
            return m?.copy()
        }

        /** The models merged into one, like the client's `RawModel(RawModel[], int)`. */
        fun merge(models: List<EditorModel>): EditorModel {
            val vc = models.sumOf { it.vertexCount }
            val tcn = models.sumOf { it.triangleCount }
            val out = EditorModel(
                vc, tcn, IntArray(vc), IntArray(vc), IntArray(vc), IntArray(tcn), IntArray(tcn), IntArray(tcn), ShortArray(tcn),
                if (models.any { it.textures != null }) ShortArray(tcn) { -1 } else null,
                if (models.any { it.alpha != null }) ByteArray(tcn) else null,
                if (models.any { it.info != null }) ByteArray(tcn) else null,
            )
            var vo = 0
            var to = 0
            for (m in models) {
                System.arraycopy(m.vx, 0, out.vx, vo, m.vertexCount)
                System.arraycopy(m.vy, 0, out.vy, vo, m.vertexCount)
                System.arraycopy(m.vz, 0, out.vz, vo, m.vertexCount)
                for (t in 0 until m.triangleCount) {
                    out.ta[to + t] = m.ta[t] + vo
                    out.tb[to + t] = m.tb[t] + vo
                    out.tc[to + t] = m.tc[t] + vo
                    out.colors[to + t] = m.colors[t]
                    m.textures?.let { out.textures!![to + t] = it[t] }
                    m.alpha?.let { out.alpha!![to + t] = it[t] }
                    m.info?.let { out.info!![to + t] = it[t] }
                }
                vo += m.vertexCount
                to += m.triangleCount
            }
            return out
        }

        private class Buf(val data: ByteArray, var pos: Int = 0) {
            fun g1(): Int = data[pos++].toInt() and 0xFF
            fun g1b(): Byte = data[pos++]
            fun g2(): Int = (g1() shl 8) or g1()
            fun smart(): Int {
                val v = data[pos].toInt() and 0xFF
                return if (v < 128) g1() - 64 else g2() - 0xC000
            }
        }

        fun decode(src: ByteArray): EditorModel =
            if (src[src.size - 1].toInt() == -1 && src[src.size - 2].toInt() == -1) decodeNew(src) else decodeOld(src)

        private fun readVertices(n: Int, flags: Buf, bx: Buf, by: Buf, bz: Buf): Triple<IntArray, IntArray, IntArray> {
            val x = IntArray(n)
            val y = IntArray(n)
            val z = IntArray(n)
            var px = 0
            var py = 0
            var pz = 0
            for (v in 0 until n) {
                val f = flags.g1()
                val dx = if (f and 1 != 0) bx.smart() else 0
                val dy = if (f and 2 != 0) by.smart() else 0
                val dz = if (f and 4 != 0) bz.smart() else 0
                px += dx; py += dy; pz += dz
                x[v] = px; y[v] = py; z[v] = pz
            }
            return Triple(x, y, z)
        }

        private fun readTriangles(n: Int, idx: Buf, types: Buf, a: IntArray, b: IntArray, c: IntArray) {
            var va = 0
            var vb = 0
            var vc = 0
            var last = 0
            for (t in 0 until n) {
                when (types.g1()) {
                    1 -> {
                        va = idx.smart() + last; vb = idx.smart() + va; vc = idx.smart() + vb; last = vc
                    }
                    2 -> {
                        vb = vc; vc = idx.smart() + last; last = vc
                    }
                    3 -> {
                        va = vc; vc = idx.smart() + last; last = vc
                    }
                    4 -> {
                        val b0 = va; va = vb; vb = b0; vc = idx.smart() + last; last = vc
                    }
                }
                a[t] = va; b[t] = vb; c[t] = vc
            }
        }

        private fun decodeNew(src: ByteArray): EditorModel {
            val h = Buf(src, src.size - 23)
            val vertexCount = h.g2()
            val triangleCount = h.g2()
            val texturedCount = h.g1()
            val hasInfo = h.g1() and 1 == 1
            val priority = h.g1()
            val hasAlpha = h.g1()
            val hasTriBones = h.g1()
            val hasTextures = h.g1()
            val hasVertexBones = h.g1()
            val dxLen = h.g2()
            val dyLen = h.g2()
            val dzLen = h.g2()
            val idxLen = h.g2()
            val texIdxLen = h.g2()

            val types = Buf(src, 0)
            for (i in 0 until texturedCount) types.g1()
            var off = texturedCount + vertexCount
            val infoOff = off
            if (hasInfo) off += triangleCount
            val typeOff = off
            off += triangleCount
            if (priority == 255) off += triangleCount
            if (hasTriBones == 1) off += triangleCount
            if (hasVertexBones == 1) off += vertexCount
            val alphaOff = off
            if (hasAlpha == 1) off += triangleCount
            val idxOff = off
            off += idxLen
            val texOff = off
            if (hasTextures == 1) off += triangleCount * 2
            off += texIdxLen
            val colorOff = off
            off += triangleCount * 2
            val dxOff = off
            off += dxLen
            val dyOff = off
            off += dyLen
            val dzOff = off

            val (x, y, z) = readVertices(vertexCount, Buf(src, texturedCount), Buf(src, dxOff), Buf(src, dyOff), Buf(src, dzOff))
            val colors = ShortArray(triangleCount)
            val info = if (hasInfo) ByteArray(triangleCount) else null
            val alpha = if (hasAlpha == 1) ByteArray(triangleCount) else null
            val textures = if (hasTextures == 1) ShortArray(triangleCount) else null
            val cb = Buf(src, colorOff)
            val ib = Buf(src, infoOff)
            val ab = Buf(src, alphaOff)
            val tb = Buf(src, texOff)
            for (t in 0 until triangleCount) {
                colors[t] = cb.g2().toShort()
                if (info != null) info[t] = ib.g1b()
                if (alpha != null) alpha[t] = ab.g1b()
                if (textures != null) textures[t] = (tb.g2() - 1).toShort()
            }
            val a = IntArray(triangleCount)
            val b = IntArray(triangleCount)
            val c = IntArray(triangleCount)
            readTriangles(triangleCount, Buf(src, idxOff), Buf(src, typeOff), a, b, c)
            return EditorModel(vertexCount, triangleCount, x, y, z, a, b, c, colors, textures, alpha, info)
        }

        private fun decodeOld(src: ByteArray): EditorModel {
            val h = Buf(src, src.size - 18)
            val vertexCount = h.g2()
            val triangleCount = h.g2()
            val texturedCount = h.g1()
            val hasInfo = h.g1()
            val hasPriorities = h.g1()
            val hasAlpha = h.g1()
            val hasTriBones = h.g1()
            val hasVertexBones = h.g1()
            val dxLen = h.g2()
            val dyLen = h.g2()
            h.g2()
            val idxLen = h.g2()

            var off = vertexCount
            val typeOff = off
            off += triangleCount
            if (hasPriorities == 255) off += triangleCount
            if (hasTriBones == 1) off += triangleCount
            val infoOff = off
            if (hasInfo == 1) off += triangleCount
            if (hasVertexBones == 1) off += vertexCount
            val alphaOff = off
            if (hasAlpha == 1) off += triangleCount
            val idxOff = off
            off += idxLen
            val colorOff = off
            off += triangleCount * 2
            off += texturedCount * 6
            val dxOff = off
            off += dxLen
            val dyOff = off
            off += dyLen
            val dzOff = off

            val (x, y, z) = readVertices(vertexCount, Buf(src, 0), Buf(src, dxOff), Buf(src, dyOff), Buf(src, dzOff))
            val colors = ShortArray(triangleCount)
            val info = if (hasInfo == 1) ByteArray(triangleCount) else null
            val textures = if (hasInfo == 1) ShortArray(triangleCount) { -1 } else null
            val alpha = if (hasAlpha == 1) ByteArray(triangleCount) else null
            val cb = Buf(src, colorOff)
            val ib = Buf(src, infoOff)
            val ab = Buf(src, alphaOff)
            for (t in 0 until triangleCount) {
                colors[t] = cb.g2().toShort()
                if (info != null) {
                    val f = ib.g1()
                    info[t] = (f and 1).toByte()
                    if (f and 2 == 2) {
                        textures!![t] = colors[t]
                        colors[t] = 127
                    }
                }
                if (alpha != null) alpha[t] = ab.g1b()
            }
            val a = IntArray(triangleCount)
            val b = IntArray(triangleCount)
            val c = IntArray(triangleCount)
            readTriangles(triangleCount, Buf(src, idxOff), Buf(src, typeOff), a, b, c)
            return EditorModel(vertexCount, triangleCount, x, y, z, a, b, c, colors, textures, alpha, info)
        }
    }
}
