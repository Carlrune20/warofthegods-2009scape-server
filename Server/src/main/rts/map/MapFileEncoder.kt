package rts.map

import java.io.ByteArrayOutputStream

/**
 * Encodes terrain and location data in the 530 cache map format, matching
 * `core.game.world.map.build.MapscapeParser` / `LandscapeParser` on the server and
 * `SceneGraph.readTile` / `SceneGraph.readLocs` in the client.
 *
 * Floor ids here are the values stored in the map file, i.e. definition id + 1 (0 = none).
 */
object MapFileEncoder {
    const val SIZE = 64
    const val PLANES = 4

    /** One tile on plane 0. */
    class Tile {
        /** Height value as stored in the file. The client renders it as -height * 8. Never 1 (it means 0). */
        var height = 0
        var underlay = 0
        var overlay = 0
        var overlayShape = 0
        var overlayRotation = 0
        /** Tile settings: 1 = blocked (water, cliffs), 2 = bridge, 4 = roof/hide upper levels... */
        var settings = 0
    }

    /** A location (scenery) placement. [type] 10 = centrepiece, 22 = ground decoration. */
    data class Loc(val id: Int, val x: Int, val y: Int, val plane: Int, val type: Int, val rotation: Int)

    /** Encodes plane 0 from [tiles] (indexed [x][y]); planes 1-3 are left empty. */
    fun encodeTerrain(tiles: Array<Array<Tile>>): ByteArray {
        val out = ByteArrayOutputStream(SIZE * SIZE * 8)
        for (plane in 0 until PLANES) {
            for (x in 0 until SIZE) {
                for (y in 0 until SIZE) {
                    if (plane != 0) {
                        out.write(0) // height derived from the level below
                        continue
                    }
                    val t = tiles[x][y]
                    if (t.overlay > 0) {
                        out.write(2 + (t.overlayShape shl 2) + (t.overlayRotation and 3))
                        out.write(t.overlay and 0xFF)
                    }
                    if (t.settings > 0) {
                        out.write(49 + t.settings)
                    }
                    if (t.underlay > 0) {
                        require(t.underlay <= 255 - 81) { "underlay id too large: ${t.underlay}" }
                        out.write(81 + t.underlay)
                    }
                    out.write(1)
                    out.write(if (t.height == 1) 2 else t.height.coerceIn(0, 255))
                }
            }
        }
        return out.toByteArray()
    }

    /** Encodes [locs] into an (unencrypted) location file. */
    fun encodeLocs(locs: List<Loc>): ByteArray {
        val out = ByteArrayOutputStream(locs.size * 4 + 16)
        val sorted = locs.sortedWith(compareBy({ it.id }, { packPos(it) }))
        var lastId = -1
        var i = 0
        while (i < sorted.size) {
            val id = sorted[i].id
            writeBigSmart(out, id - lastId)
            lastId = id
            var lastPos = 0
            while (i < sorted.size && sorted[i].id == id) {
                val loc = sorted[i]
                val pos = packPos(loc)
                writeSmart(out, pos - lastPos + 1)
                lastPos = pos
                out.write((loc.type shl 2) or (loc.rotation and 3))
                i++
            }
            writeSmart(out, 0)
        }
        writeSmart(out, 0)
        return out.toByteArray()
    }

    private fun packPos(l: Loc) = (l.plane shl 12) or (l.x shl 6) or l.y

    private fun writeSmart(out: ByteArrayOutputStream, value: Int) {
        require(value in 0..32767) { "smart out of range: $value" }
        if (value < 128) {
            out.write(value)
        } else {
            val v = value + 32768
            out.write(v shr 8)
            out.write(v and 0xFF)
        }
    }

    private fun writeBigSmart(out: ByteArrayOutputStream, value: Int) {
        var remaining = value
        while (remaining >= 32767) {
            writeSmart(out, 32767)
            remaining -= 32767
        }
        writeSmart(out, remaining)
    }
}
