package rts.game

import core.ServerConstants
import org.json.simple.JSONArray
import org.json.simple.JSONObject
import org.json.simple.parser.JSONParser
import rts.game.BuildingLooks.Look
import rts.game.BuildingLooks.LookPart
import rts.game.BuildingLooks.Role
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Content made with the War of the Gods editor (`rts.editor.RtsEditor`), saved as JSON next to the cache in
 * `data/rts/`. The game uses it in place of the built-in values:
 *
 * - `npcs.json`: NPC type overrides (`{"<npc id>": {"name": ..., "models": [...], "recolors": [[from, to], ...], ...}}`).
 *   The server sends them to every client on login (RTS message [RtsNet.MSG_NPC_TYPES]), which applies them on top of
 *   the cache's types, so units look the way they were edited.
 * - `units.json`: which NPC each unit kind uses per god (`{"WARRIOR": {"SARADOMIN": 6255, ...}}`).
 * - `buildings.json`: building looks per kind, god and age (`{"looks": {"HOUSE/SARADOMIN/1": {"width": 9, "height": 9,
 *   "parts": [[id, dx, dy, z, type, rotation, "ROLE"], ...]}}, "footprints": {"HOUSE": [9, 9]}}`). Build stages, damage
 *   and ruins are worked out from an edited look the same way as from a built-in one.
 *
 * Every file is optional; a missing entry keeps the built-in value.
 */
object RtsContent {
    /** One NPC type override. Null fields keep the cache's value. */
    class NpcOverride(
        var name: String? = null,
        var models: IntArray? = null,
        var headModels: IntArray? = null,
        var size: Int? = null,
        var recolors: List<IntArray>? = null,
        var retextures: List<IntArray>? = null,
        var combatLevel: Int? = null,
        var resizeX: Int? = null,
        var resizeY: Int? = null,
        var renderAnim: Int? = null,
        var ambient: Int? = null,
        var contrast: Int? = null,
    ) {
        /** The override as NPC type opcodes (ending with 0), for the client to decode on top of the cache's type. */
        fun encode(): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            fun p1(v: Int) = out.write(v and 0xFF)
            fun p2(v: Int) {
                p1(v shr 8); p1(v)
            }
            models?.let { m ->
                p1(1); p1(m.size); m.forEach { p2(if (it < 0) 65535 else it) }
            }
            name?.let {
                p1(2); out.write(it.toByteArray(StandardCharsets.ISO_8859_1)); p1(0)
            }
            size?.let { p1(12); p1(it) }
            recolors?.let { r ->
                p1(40); p1(r.size); r.forEach { p2(it[0]); p2(it[1]) }
                // An empty palette list, so the client maps the new colours directly.
                p1(42); p1(0)
            }
            retextures?.let { r ->
                p1(41); p1(r.size); r.forEach { p2(it[0]); p2(it[1]) }
            }
            headModels?.let { m ->
                p1(60); p1(m.size); m.forEach { p2(it) }
            }
            combatLevel?.let { p1(95); p2(it) }
            resizeX?.let { p1(97); p2(it) }
            resizeY?.let { p1(98); p2(it) }
            ambient?.let { p1(100); p1(it) }
            contrast?.let { p1(101); p1(it / 5) }
            renderAnim?.let { p1(127); p2(it) }
            p1(0)
            return out.toByteArray()
        }

        fun toJson(): JSONObject {
            val o = JSONObject()
            name?.let { o["name"] = it }
            models?.let { o["models"] = ints(it) }
            headModels?.let { o["headModels"] = ints(it) }
            size?.let { o["size"] = it }
            recolors?.let { o["recolors"] = pairs(it) }
            retextures?.let { o["retextures"] = pairs(it) }
            combatLevel?.let { o["combatLevel"] = it }
            resizeX?.let { o["resizeX"] = it }
            resizeY?.let { o["resizeY"] = it }
            renderAnim?.let { o["renderAnim"] = it }
            ambient?.let { o["ambient"] = it }
            contrast?.let { o["contrast"] = it }
            return o
        }

        fun isEmpty(): Boolean = toJson().isEmpty()

        companion object {
            fun fromJson(o: JSONObject): NpcOverride = NpcOverride(
                name = o["name"] as? String,
                models = (o["models"] as? List<*>)?.let { toInts(it) },
                headModels = (o["headModels"] as? List<*>)?.let { toInts(it) },
                size = num(o["size"]),
                recolors = (o["recolors"] as? List<*>)?.map { toInts(it as List<*>) },
                retextures = (o["retextures"] as? List<*>)?.map { toInts(it as List<*>) },
                combatLevel = num(o["combatLevel"]),
                resizeX = num(o["resizeX"]),
                resizeY = num(o["resizeY"]),
                renderAnim = num(o["renderAnim"]),
                ambient = num(o["ambient"]),
                contrast = num(o["contrast"]),
            )
        }
    }

    /** The folder the files live in. Set before [load] to use another one (the editor and tests do). */
    var folder: File? = null

    val npcs = LinkedHashMap<Int, NpcOverride>()
    val units = LinkedHashMap<String, MutableMap<God, Int>>()
    val looks = LinkedHashMap<String, Look>()
    val footprints = LinkedHashMap<String, Pair<Int, Int>>()

    private var loaded = false

    fun dir(): File = folder ?: File(ServerConstants.DATA_PATH ?: "data", "rts")

    fun lookKey(kind: String, god: God, age: Int): String = "$kind/${god.name}/$age"

    /** The edited look of [kind] for [god] at [age], or null to use the built-in design. */
    fun look(kind: BuildingKind, god: God, age: Int): Look? {
        ensureLoaded()
        return looks[lookKey(kind.name, god, age)]
    }

    fun footprint(kind: BuildingKind): Pair<Int, Int>? {
        ensureLoaded()
        return footprints[kind.name]
    }

    /** The NPC [kind] uses for [god] if it was changed in the editor. */
    fun unitNpc(kind: UnitKind, god: God): Int? {
        ensureLoaded()
        return units[kind.name]?.get(god)
    }

    fun npcOverrides(): Map<Int, NpcOverride> {
        ensureLoaded()
        return npcs
    }

    private fun ensureLoaded() {
        if (!loaded) load()
    }

    /** (Re)reads every file. */
    @Synchronized
    fun load() {
        loaded = true
        npcs.clear(); units.clear(); looks.clear(); footprints.clear()
        read("npcs.json")?.let { o ->
            for ((k, v) in o) npcs[(k as String).toInt()] = NpcOverride.fromJson(v as JSONObject)
        }
        read("units.json")?.let { o ->
            for ((k, v) in o) {
                val m = HashMap<God, Int>()
                for ((g, id) in v as JSONObject) {
                    val god = God.values().firstOrNull { it.name == g } ?: continue
                    m[god] = (id as Number).toInt()
                }
                units[k as String] = m
            }
        }
        read("buildings.json")?.let { o ->
            (o["looks"] as? JSONObject)?.forEach { (k, v) -> looks[k as String] = lookFromJson(v as JSONObject) }
            (o["footprints"] as? JSONObject)?.forEach { (k, v) ->
                val a = toInts(v as List<*>)
                footprints[k as String] = a[0] to a[1]
            }
        }
    }

    @Synchronized
    fun save() {
        val n = JSONObject()
        for ((id, o) in npcs.toSortedMap()) if (!o.isEmpty()) n[id.toString()] = o.toJson()
        write("npcs.json", n)
        val u = JSONObject()
        for ((k, m) in units) {
            val o = JSONObject()
            for ((g, id) in m) o[g.name] = id
            u[k] = o
        }
        write("units.json", u)
        val b = JSONObject()
        val l = JSONObject()
        for ((k, look) in looks) l[k] = lookToJson(look)
        b["looks"] = l
        val f = JSONObject()
        for ((k, p) in footprints) f[k] = ints(intArrayOf(p.first, p.second))
        b["footprints"] = f
        write("buildings.json", b)
    }

    fun lookToJson(look: Look): JSONObject {
        val o = JSONObject()
        o["width"] = look.width
        o["height"] = look.height
        val parts = JSONArray()
        for (p in look.parts) {
            val a = JSONArray()
            a.addAll(listOf(p.id, p.dx, p.dy, p.z, p.type, p.rotation, p.role.name))
            parts.add(a)
        }
        o["parts"] = parts
        return o
    }

    fun lookFromJson(o: JSONObject): Look {
        val parts = (o["parts"] as List<*>).map { e ->
            val a = e as List<*>
            LookPart(
                num(a[0])!!, num(a[1])!!, num(a[2])!!, num(a[3])!!, num(a[4])!!, num(a[5])!!,
                Role.values().firstOrNull { it.name == a.getOrNull(6) } ?: Role.YARD,
            )
        }
        return Look(num(o["width"])!!, num(o["height"])!!, parts)
    }

    private fun read(name: String): JSONObject? {
        val f = File(dir(), name)
        if (!f.isFile) return null
        return JSONParser().parse(f.readText()) as? JSONObject
    }

    private fun write(name: String, o: JSONObject) {
        val d = dir()
        d.mkdirs()
        File(d, name).writeText(pretty(o) + "\n")
    }

    /** JSON with one entry per line at the top two levels, so diffs of edits stay readable. */
    private fun pretty(o: JSONObject, indent: String = ""): String {
        if (o.isEmpty()) return "{}"
        val sb = StringBuilder("{\n")
        @Suppress("UNCHECKED_CAST")
        val entries = (o as Map<Any?, Any?>).entries.toList()
        for ((i, e) in entries.withIndex()) {
            sb.append(indent).append("  ").append(org.json.simple.JSONValue.toJSONString(e.key as String).replace("\\/", "/")).append(": ")
            val v = e.value
            when {
                v is JSONObject && indent.length < 4 -> sb.append(pretty(v, "$indent  "))
                v is JSONArray && v.isNotEmpty() && v.first() is List<*> && indent.length < 6 -> {
                    sb.append("[\n")
                    for ((j, item) in v.withIndex()) {
                        sb.append(indent).append("    ").append(JSONArray.toJSONString(item as List<*>))
                        sb.append(if (j < v.size - 1) ",\n" else "\n")
                    }
                    sb.append(indent).append("  ]")
                }
                else -> sb.append(org.json.simple.JSONValue.toJSONString(v))
            }
            sb.append(if (i < entries.size - 1) ",\n" else "\n")
        }
        return sb.append(indent).append("}").toString()
    }

    private fun ints(a: IntArray): JSONArray = JSONArray().also { j -> a.forEach { j.add(it) } }

    private fun pairs(l: List<IntArray>): JSONArray = JSONArray().also { j -> l.forEach { j.add(ints(it)) } }

    private fun toInts(l: List<*>): IntArray = IntArray(l.size) { (l[it] as Number).toInt() }

    private fun num(v: Any?): Int? = (v as? Number)?.toInt()
}
