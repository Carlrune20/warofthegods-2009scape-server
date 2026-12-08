package rts.game

import core.api.log
import core.cache.Cache
import core.cache.def.impl.SceneryDefinition
import core.cache.misc.buffer.ByteBufferUtils
import core.game.system.config.XteaParser
import core.tools.Log
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * Building looks, copied from real buildings on the RuneScape map.
 *
 * A [TemplateSource] names a rectangle of the map (the building's walls). Every wall, wall decoration
 * and roof inside it, on every floor, plus the furniture on the ground floor, becomes a [Template]: a
 * list of objects at offsets from the building's south-west corner. Roof pieces that overhang the
 * walls by a tile are kept too. Things that make no sense in a copy (ladders and stairs that lead
 * nowhere, bank booths, trees and plants growing in a corner of the rectangle) are left out.
 *
 * The objects are read straight from the cache's landscape files, so loading a template does not touch
 * the live world's regions.
 */
object BuildingTemplates {
    /** One object of a template: offsets from the south-west corner, the plane, the object type and rotation. */
    data class Part(val id: Int, val dx: Int, val dy: Int, val z: Int, val type: Int, val rotation: Int) {
        /** Build order: ground-floor walls first, then what stands inside, then upper floors, roofs last. */
        val stage: Int get() = when {
            type in 12..21 -> 3
            z > 0 -> 2
            type in 0..3 || type == 9 -> 0
            else -> 1
        }
    }

    class Template(val width: Int, val height: Int, val parts: List<Part>)

    private val EXCLUDED_NAMES = listOf(
        "ladder", "stair", "trapdoor", "bank", "booth", "deposit", "tree", "oak", "bush", "fern", "daisies",
        "flower", "thistle", "nettle", "dock leaf", "plant", "stump", "sunflower", "cabbage", "onion", "wheat",
        "counter", "notice",
    )

    /** Kept in a [TemplateSource.keepCrops] copy, such as a farm field. */
    private val CROP_NAMES = listOf("cabbage", "wheat", "potato", "onion", "plant")

    private val cache = ConcurrentHashMap<TemplateSource, Template>()

    fun get(source: TemplateSource): Template = cache.getOrPut(source) { load(source) }

    fun get(kind: BuildingKind, god: God): Template = get(kind.sources.getValue(god))

    private fun load(src: TemplateSource): Template {
        val parts = ArrayList<Part>()
        val minX = src.x - 1
        val minY = src.y - 1
        val maxX = src.x + src.width
        val maxY = src.y + src.height
        val regions = HashSet<Int>()
        for (x in minX..maxX step 8) for (y in minY..maxY step 8) regions += ((x shr 6) shl 8) or (y shr 6)
        regions += ((maxX shr 6) shl 8) or (maxY shr 6)
        for (regionId in regions) {
            for (obj in readObjects(regionId)) {
                if (obj.x !in minX..maxX || obj.y !in minY..maxY) continue
                val inside = obj.x in src.x until src.x + src.width && obj.y in src.y until src.y + src.height
                val structural = obj.type in 0..9 || obj.type in 12..21
                if (!inside && obj.type !in 12..21) continue // only overhanging roof pieces outside the walls
                if (obj.z > 0 && !structural) continue // furniture upstairs can't be seen
                val name = SceneryDefinition.forId(obj.id)?.name?.lowercase() ?: continue
                if (obj.type == 22 && name == "null") continue // floor decoration such as rugs
                if (EXCLUDED_NAMES.any { name.contains(it) } && !(src.keepCrops && CROP_NAMES.any { name.contains(it) })) continue
                parts += Part(obj.id, obj.x - src.x, obj.y - src.y, obj.z, obj.type, obj.rotation)
            }
        }
        if (parts.isEmpty()) log(this::class.java, Log.WARN, "Building template at ${src.x},${src.y} is empty.")
        parts.sortWith(compareBy({ it.stage }, { it.dy }, { it.dx }))
        return Template(src.width, src.height, parts)
    }

    private class RawObject(val id: Int, val x: Int, val y: Int, val z: Int, val type: Int, val rotation: Int)

    /** Decodes a region's landscape (`l` file): object ids and smart-encoded positions. */
    private fun readObjects(regionId: Int): List<RawObject> {
        val rx = regionId shr 8
        val ry = regionId and 0xFF
        val index = Cache.getIndexes()[5]
        val archive = index.getArchiveId("l${rx}_$ry")
        if (archive < 0) return emptyList()
        val data = index.getFileData(archive, 0, XteaParser.getRegionXTEA(regionId)) ?: return emptyList()
        val buffer = ByteBuffer.wrap(data)
        val out = ArrayList<RawObject>()
        var id = -1
        while (true) {
            val idOffset = ByteBufferUtils.getSmart(buffer)
            if (idOffset == 0) break
            id += idOffset
            var location = 0
            while (true) {
                val offset = ByteBufferUtils.getSmart(buffer)
                if (offset == 0) break
                location += offset - 1
                val localY = location and 0x3f
                val localX = (location shr 6) and 0x3f
                val z = location shr 12
                val config = buffer.get().toInt() and 0xFF
                out += RawObject(id, (rx shl 6) + localX, (ry shl 6) + localY, z, config shr 2, config and 3)
            }
        }
        return out
    }
}
