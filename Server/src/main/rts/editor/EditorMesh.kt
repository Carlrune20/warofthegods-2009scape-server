package rts.editor

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Triangles for the browser preview, in a compact binary form (little endian):
 *
 * `u32 n`, `f32[n * 9]` corner positions, `u16[n]` HSL colours, `i16[n]` texture ids (-1 none), `u16[n]` part index
 * (0xFFFF none), `u8[n]` alpha (0 opaque, 255 invisible).
 *
 * Positions are in game units with the y axis turned up (the game's models point y down) and north along -z, so the
 * page can use them in three.js as they are. One tile is 128 units, one floor 240.
 */
class EditorMesh {
    private val pos = ArrayList<Float>()
    private val colors = ArrayList<Int>()
    private val textures = ArrayList<Int>()
    private val partIds = ArrayList<Int>()
    private val alphas = ArrayList<Int>()

    val triangles: Int get() = colors.size

    /** Adds [m] with its origin at game position ([x], [y] up, [north]); [part] tags its triangles for picking. */
    fun add(m: EditorModel, x: Int, up: Int, north: Int, part: Int = 0xFFFF) {
        for (t in 0 until m.triangleCount) {
            if (!m.visible(t)) continue
            for (v in intArrayOf(m.ta[t], m.tb[t], m.tc[t])) {
                if (v !in 0 until m.vertexCount) return
                pos += (x + m.vx[v]).toFloat()
                pos += (up - m.vy[v]).toFloat()
                pos += -(north + m.vz[v]).toFloat()
            }
            colors += m.colors[t].toInt() and 0xFFFF
            textures += m.textures?.get(t)?.toInt() ?: -1
            partIds += part
            alphas += (m.alpha?.get(t)?.toInt() ?: 0) and 0xFF
        }
    }

    fun toBytes(): ByteArray {
        val n = colors.size
        val buf = ByteBuffer.allocate(4 + n * 36 + n * 2 * 3 + n).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(n)
        for (f in pos) buf.putFloat(f)
        for (c in colors) buf.putShort(c.toShort())
        for (t in textures) buf.putShort(t.toShort())
        for (p in partIds) buf.putShort(p.toShort())
        for (a in alphas) buf.put(a.toByte())
        return buf.array()
    }

    companion object {
        private val WALL_DECO_X = intArrayOf(1, 0, -1, 0)
        private val WALL_DECO_Y = intArrayOf(0, -1, 0, 1)
        private val DIAG_X = intArrayOf(1, -1, -1, 1)
        private val DIAG_Y = intArrayOf(-1, -1, 1, 1)

        /**
         * Adds loc [id] of [type] turned [rotation], standing on tile ([tileX], [tileY]) of [plane], placed the way the
         * client's scene does it (`SceneGraph.addLoc`). [wallOffset] is how far the wall on the same tile pushes wall
         * decorations out (16 when there is none).
         */
        fun addLoc(mesh: EditorMesh, id: Int, type: Int, rotation: Int, tileX: Int, tileY: Int, plane: Int, wallOffset: Int = 16, part: Int = 0xFFFF): Boolean {
            val def = LocDef.load(id)?.resolved() ?: return false
            val r = rotation and 3
            val up = plane * 240
            val cx = tileX * 128 + 64
            val cy = tileY * 128 + 64
            var added = false
            fun put(m: EditorModel?, x: Int = cx, y: Int = cy) {
                if (m == null) return
                mesh.add(m, x, up, y, part)
                added = true
            }
            when (type) {
                0, 1, 3, 9 -> put(def.model(type, r))
                2 -> {
                    put(def.model(2, r + 4))
                    put(def.model(2, (r + 1) and 3))
                }
                4 -> put(def.model(4, r))
                5 -> put(def.model(4, r), cx + wallOffset * WALL_DECO_X[r], cy + wallOffset * WALL_DECO_Y[r])
                6 -> put(def.model(4, r + 4), cx + wallOffset / 2 * DIAG_X[r], cy + wallOffset / 2 * DIAG_Y[r])
                7 -> put(def.model(4, ((r + 2) and 3) + 4))
                8 -> {
                    put(def.model(4, r + 4), cx + wallOffset / 2 * DIAG_X[r], cy + wallOffset / 2 * DIAG_Y[r])
                    put(def.model(4, ((r + 2) and 3) + 4))
                }
                10, 11 -> {
                    val w = if (r and 1 == 1) def.length else def.width
                    val l = if (r and 1 == 1) def.width else def.length
                    put(def.model(10, r), tileX * 128 + w * 64, tileY * 128 + l * 64)
                }
                in 12..21 -> put(def.model(type, r))
                22 -> put(def.model(22, r))
            }
            return added
        }
    }
}
