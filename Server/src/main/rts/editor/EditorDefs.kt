package rts.editor

import core.cache.Cache

/** A byte reader for cache definitions, with the client's names. */
class DefBuf(val data: ByteArray, var pos: Int = 0) {
    fun remaining(): Int = data.size - pos
    fun g1(): Int = data[pos++].toInt() and 0xFF
    fun g1b(): Int = data[pos++].toInt()
    fun g2(): Int = (g1() shl 8) or g1()
    fun g2b(): Int = g2().toShort().toInt()
    fun g3(): Int = (g1() shl 16) or g2()
    fun g4(): Int = (g2() shl 16) or g2()
    fun str(): String {
        val start = pos
        while (data[pos].toInt() != 0) pos++
        val s = String(data, start, pos - start, Charsets.ISO_8859_1)
        pos++
        return s
    }
}

/**
 * An NPC type as the 530 client reads it (`rt4.NpcType`), with the fields the editor shows. Decoding the same
 * opcodes on top of an existing type changes only what they name, which is how overrides reach the client.
 */
class NpcDef(val id: Int) {
    var name = "null"
    var models = IntArray(0)
    var headModels = IntArray(0)
    var size = 1
    var recolorFrom = IntArray(0)
    var recolorTo = IntArray(0)
    var retextureFrom = IntArray(0)
    var retextureTo = IntArray(0)
    var combatLevel = -1
    var resizeX = 128
    var resizeY = 128
    var ambient = 0
    var contrast = 0
    var renderAnim = -1
    var ops = arrayOfNulls<String>(5)
    var modelOffsets: Array<IntArray?>? = null
    var multiNpcs: IntArray? = null

    fun decode(b: DefBuf) {
        while (b.remaining() > 0) {
            val op = b.g1()
            if (op == 0) return
            decode(op, b)
        }
    }

    private fun decode(op: Int, b: DefBuf) {
        when (op) {
            1 -> models = IntArray(b.g1()) { b.g2().let { v -> if (v == 65535) -1 else v } }
            2 -> name = b.str()
            12 -> size = b.g1()
            in 30..34 -> ops[op - 30] = b.str()
            40 -> {
                val n = b.g1()
                recolorFrom = IntArray(n)
                recolorTo = IntArray(n)
                for (i in 0 until n) {
                    recolorFrom[i] = b.g2(); recolorTo[i] = b.g2()
                }
            }
            41 -> {
                val n = b.g1()
                retextureFrom = IntArray(n)
                retextureTo = IntArray(n)
                for (i in 0 until n) {
                    retextureFrom[i] = b.g2(); retextureTo[i] = b.g2()
                }
            }
            42 -> repeat(b.g1()) { b.g1() }
            60 -> headModels = IntArray(b.g1()) { b.g2() }
            93, 99, 107, 109, 111 -> {}
            95 -> combatLevel = b.g2()
            97 -> resizeX = b.g2()
            98 -> resizeY = b.g2()
            100 -> ambient = b.g1b()
            101 -> contrast = b.g1b() * 5
            102, 103, 122, 123, 137 -> b.g2()
            106, 118 -> {
                b.g2(); b.g2()
                val def = if (op == 118) b.g2().let { if (it == 65535) -1 else it } else -1
                val n = b.g1()
                val arr = IntArray(n + 2)
                for (i in 0..n) arr[i] = b.g2().let { if (it == 65535) -1 else it }
                arr[n + 1] = def
                multiNpcs = arr
            }
            113 -> { b.g2(); b.g2() }
            114, 115 -> { b.g1(); b.g1() }
            119, 125, 128 -> b.g1()
            121 -> {
                val offs = arrayOfNulls<IntArray>(models.size)
                repeat(b.g1()) {
                    val j = b.g1()
                    val o = intArrayOf(b.g1b(), b.g1b(), b.g1b())
                    if (j < offs.size) offs[j] = o
                }
                modelOffsets = offs
            }
            126 -> b.g2()
            127 -> renderAnim = b.g2()
            134 -> { b.g2(); b.g2(); b.g2(); b.g2(); b.g1() }
            135, 136 -> { b.g1(); b.g2() }
            249 -> repeat(b.g1()) {
                val string = b.g1() == 1
                b.g3()
                if (string) b.str() else b.g4()
            }
            else -> throw IllegalStateException("Unknown NPC opcode $op")
        }
    }

    /** The NPC's body, as the client builds it (no animation). */
    fun bodyModel(): EditorModel? {
        val parts = models.toList().mapIndexedNotNull { i, m ->
            EditorModel.load(m)?.also { model -> modelOffsets?.getOrNull(i)?.let { o -> model.translate(o[0], o[1], o[2]) } }
        }
        if (parts.isEmpty()) return null
        val m = EditorModel.merge(parts)
        for (i in recolorFrom.indices) m.recolor(recolorFrom[i], recolorTo[i])
        for (i in retextureFrom.indices) m.retexture(retextureFrom[i], retextureTo[i])
        if (resizeX != 128 || resizeY != 128) m.resize(resizeX, resizeY, resizeX)
        return m
    }

    companion object {
        fun raw(id: Int): ByteArray? = try {
            Cache.getIndexes()[18].getFileData(id ushr 7, id and 0x7F)
        } catch (e: Exception) {
            null
        }

        fun load(id: Int): NpcDef? {
            val data = raw(id) ?: return null
            return NpcDef(id).also { it.decode(DefBuf(data)) }
        }

        fun count(): Int = Cache.getNPCDefinitionsSize()
    }
}

/** A loc (scenery) type as the 530 client reads it (`rt4.LocType`), with what the preview needs. */
class LocDef(val id: Int) {
    var name = "null"
    var models: IntArray? = null
    var shapes: IntArray? = null
    var width = 1
    var length = 1
    var recolorFrom = IntArray(0)
    var recolorTo = IntArray(0)
    var retextureFrom = IntArray(0)
    var retextureTo = IntArray(0)
    var mirror = false
    var resizeX = 128
    var resizeY = 128
    var resizeZ = 128
    var xoff = 0
    var yoff = 0
    var zoff = 0
    var walloff = 16
    var multiLocs: IntArray? = null
    var ops = arrayOfNulls<String>(5)

    private fun decode(b: DefBuf) {
        while (b.remaining() > 0) {
            val op = b.g1()
            if (op == 0) return
            decode(op, b)
        }
    }

    private fun decode(op: Int, b: DefBuf) {
        when (op) {
            1 -> {
                val n = b.g1()
                if (n > 0) {
                    val m = IntArray(n)
                    val s = IntArray(n)
                    for (i in 0 until n) {
                        m[i] = b.g2(); s[i] = b.g1()
                    }
                    if (models == null) {
                        models = m; shapes = s
                    }
                }
            }
            2 -> name = b.str()
            5 -> {
                val n = b.g1()
                if (n > 0) {
                    val m = IntArray(n) { b.g2() }
                    if (models == null) {
                        models = m; shapes = null
                    }
                }
            }
            14 -> width = b.g1()
            15 -> length = b.g1()
            17, 18, 21, 22, 23, 27, 62, 64, 73, 74, 82, 88, 89, 90, 91, 94, 95, 96, 97, 98 -> if (op == 62) mirror = true
            19, 28, 29, 39, 75, 101 -> {
                val v = b.g1()
                if (op == 28) walloff = v
            }
            24, 60, 102 -> b.g2()
            in 30..34 -> ops[op - 30] = b.str()
            40 -> {
                val n = b.g1()
                recolorFrom = IntArray(n)
                recolorTo = IntArray(n)
                for (i in 0 until n) {
                    recolorFrom[i] = b.g2(); recolorTo[i] = b.g2()
                }
            }
            41 -> {
                val n = b.g1()
                retextureFrom = IntArray(n)
                retextureTo = IntArray(n)
                for (i in 0 until n) {
                    retextureFrom[i] = b.g2(); retextureTo[i] = b.g2()
                }
            }
            42 -> repeat(b.g1()) { b.g1() }
            65 -> resizeX = b.g2()
            66 -> resizeY = b.g2()
            67 -> resizeZ = b.g2()
            69 -> b.g1()
            70 -> xoff = b.g2b()
            71 -> yoff = b.g2b()
            72 -> zoff = b.g2b()
            77, 92 -> {
                b.g2(); b.g2()
                val def = if (op == 92) b.g2().let { if (it == 65535) -1 else it } else -1
                val n = b.g1()
                val arr = IntArray(n + 2)
                for (i in 0..n) arr[i] = b.g2().let { if (it == 65535) -1 else it }
                arr[n + 1] = def
                multiLocs = arr
            }
            78 -> { b.g2(); b.g1() }
            79 -> {
                b.g2(); b.g2(); b.g1()
                repeat(b.g1()) { b.g2() }
            }
            81 -> b.g1()
            93 -> b.g2()
            99, 100 -> { b.g1(); b.g2() }
            249 -> repeat(b.g1()) {
                val string = b.g1() == 1
                b.g3()
                if (string) b.str() else b.g4()
            }
            else -> throw IllegalStateException("Unknown loc opcode $op")
        }
    }

    /** The loc shown when it has variants (a multiloc): its default, else the first one there is. */
    fun resolved(): LocDef {
        val multi = multiLocs ?: return this
        val pick = multi.last().takeIf { it != -1 } ?: multi.firstOrNull { it != -1 } ?: return this
        return load(pick) ?: this
    }

    /**
     * The model for [shape] (the client's model shape: walls 0-3, wall decoration 4, diagonal wall 9, scenery 10,
     * roofs 12-21, ground decoration 22) at [rotation] (0-3, or 4-7 for the second model of a corner wall and diagonal
     * decorations), like `LocType.getRawModel`.
     */
    fun model(shape: Int, rotation: Int): EditorModel? {
        var mirrored = mirror
        if (shape == 2 && rotation > 3) mirrored = !mirrored
        val ms = models ?: return null
        val base: EditorModel
        val sh = shapes
        if (sh == null) {
            if (shape != 10) return null
            val parts = ms.toList().mapNotNull { EditorModel.load(it) }
            if (parts.isEmpty()) return null
            base = if (parts.size == 1) parts[0] else EditorModel.merge(parts)
        } else {
            val i = sh.indexOf(shape)
            if (i < 0) return null
            base = EditorModel.load(ms[i]) ?: return null
        }
        if (mirrored) base.mirror()
        if (shape == 4 && rotation > 3) {
            base.rotate45()
            base.translate(45, 0, -45)
        }
        when (rotation and 3) {
            1 -> base.swapXz()
            2 -> base.negateXz()
            3 -> base.rotateCounterClockwise()
        }
        for (i in recolorFrom.indices) base.recolor(recolorFrom[i], recolorTo[i])
        for (i in retextureFrom.indices) base.retexture(retextureFrom[i], retextureTo[i])
        if (resizeX != 128 || resizeY != 128 || resizeZ != 128) base.resize(resizeX, resizeY, resizeZ)
        if (xoff != 0 || yoff != 0 || zoff != 0) base.translate(xoff, yoff, zoff)
        return base
    }

    companion object {
        private val cache = HashMap<Int, LocDef?>()

        @Synchronized
        fun load(id: Int): LocDef? = cache.getOrPut(id) {
            val data = try {
                Cache.getIndexes()[16].getFileData(id ushr 8, id and 0xFF)
            } catch (e: Exception) {
                null
            }
            if (data == null) null else try {
                LocDef(id).also { it.decode(DefBuf(data)) }
            } catch (e: Exception) {
                null
            }
        }

        fun count(): Int = Cache.getObjectDefinitionsSize()
    }
}
