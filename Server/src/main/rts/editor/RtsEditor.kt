package rts.editor

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import core.ServerConstants
import core.cache.Cache
import core.game.system.config.ServerConfigParser
import core.game.system.config.XteaParser
import org.json.simple.JSONArray
import org.json.simple.JSONObject
import org.json.simple.JSONValue
import org.json.simple.parser.JSONParser
import rts.game.BuildingKind
import rts.game.BuildingLooks
import rts.game.BuildingLooks.Look
import rts.game.BuildingLooks.LookPart
import rts.game.BuildingLooks.Role
import rts.game.BuildingTemplates
import rts.game.Designs
import rts.game.God
import rts.game.RtsContent
import rts.game.TemplateSource
import rts.game.UnitKind
import java.io.File
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.Executors

/**
 * The War of the Gods content editor: a small local web app for editing NPC looks, which NPC each unit is, and
 * building looks (with their build stages, damage and ruin worked out live), with 3D previews read straight from the
 * game cache. Edits are saved to `data/rts/` ([RtsContent]), which the server reads on start (or on `/rts content reload`).
 *
 * Run from `Server/` after `./mvnw -DskipTests package`:
 * `java -cp target/server-1.0.0-jar-with-dependencies.jar rts.editor.RtsEditorKt [port] [worldprops file]`
 * and open http://localhost:7070 (the default port).
 */
fun main(args: Array<String>) {
    val port = args.getOrNull(0)?.toIntOrNull() ?: 7070
    val conf = args.getOrNull(1) ?: "worldprops/default.conf"
    RtsEditor.start(port, conf)
    println("War of the Gods editor: http://localhost:$port")
    try {
        if (java.awt.Desktop.isDesktopSupported()) java.awt.Desktop.getDesktop().browse(java.net.URI("http://localhost:$port"))
    } catch (_: Throwable) {
    }
}

object RtsEditor {
    private lateinit var server: HttpServer

    fun start(port: Int, conf: String) {
        ServerConfigParser.parse(conf)
        Cache.init(ServerConstants.CACHE_PATH)
        XteaParser().load()
        RtsContent.load()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0)
        server.executor = Executors.newFixedThreadPool(4)
        server.createContext("/") { ex -> handle(ex) }
        server.start()
    }

    fun stop() = server.stop(0)

    private fun handle(ex: HttpExchange) {
        try {
            val path = ex.requestURI.path
            if (path.startsWith("/api/")) api(ex, path.removePrefix("/api/")) else static(ex, path)
        } catch (e: Throwable) {
            e.printStackTrace()
            send(ex, 500, "text/plain", (e.toString()).toByteArray())
        } finally {
            ex.close()
        }
    }

    // ---- static files ----

    private fun static(ex: HttpExchange, path: String) {
        val name = if (path == "/" || path.isEmpty()) "index.html" else path.removePrefix("/")
        if (name.contains("..")) return send(ex, 404, "text/plain", "Not found".toByteArray())
        // The files in the source tree win when the editor runs from Server/, so page changes need no rebuild.
        val bytes = File("src/main/resources/editor/$name").takeIf { it.isFile }?.readBytes()
            ?: javaClass.getResourceAsStream("/editor/$name")?.readBytes()
            ?: return send(ex, 404, "text/plain", "Not found".toByteArray())
        val type = when (name.substringAfterLast('.')) {
            "html" -> "text/html; charset=utf-8"
            "js" -> "text/javascript; charset=utf-8"
            "css" -> "text/css; charset=utf-8"
            else -> "application/octet-stream"
        }
        send(ex, 200, type, bytes)
    }

    // ---- API ----

    private fun api(ex: HttpExchange, route: String) {
        val q = query(ex)
        val method = ex.requestMethod
        val body: Any? = if (method == "POST" || method == "PUT") ex.requestBody.readBytes().toString(Charsets.UTF_8).let { if (it.isBlank()) null else JSONParser().parse(it) } else null
        when (route) {
            "info" -> json(ex, info())
            "textures" -> json(ex, textures())
            "npcs" -> json(ex, searchNpcs(q["q"] ?: ""))
            "npc" -> when (method) {
                "GET" -> json(ex, npc(q.int("id")))
                "PUT" -> {
                    val id = q.int("id")
                    val o = RtsContent.NpcOverride.fromJson(body as JSONObject)
                    if (o.isEmpty()) RtsContent.npcs.remove(id) else RtsContent.npcs[id] = o
                    RtsContent.save()
                    json(ex, npc(id))
                }
                "DELETE" -> {
                    val id = q.int("id")
                    RtsContent.npcs.remove(id)
                    RtsContent.save()
                    json(ex, npc(id))
                }
                else -> send(ex, 405, "text/plain", ByteArray(0))
            }
            "npc/mesh" -> {
                // The body is the NPC as edited: models, recolors, retextures, resizeX, resizeY.
                val def = NpcDef(-1)
                applyNpcJson(def, body as JSONObject)
                val mesh = EditorMesh()
                def.bodyModel()?.let { mesh.add(it, 0, 0, 0, 0) }
                send(ex, 200, "application/octet-stream", mesh.toBytes())
            }
            "model/mesh" -> {
                val mesh = EditorMesh()
                EditorModel.load(q.int("id"))?.let { mesh.add(it, 0, 0, 0, 0) }
                send(ex, 200, "application/octet-stream", mesh.toBytes())
            }
            "model/palette" -> {
                val ids = (q["ids"] ?: "").split(',').mapNotNull { it.trim().toIntOrNull() }
                val models = ids.mapNotNull { EditorModel.load(it) }
                val o = JSONObject()
                if (models.isNotEmpty()) {
                    val m = EditorModel.merge(models)
                    o["colors"] = JSONArray().also { a -> m.palette().forEach { (c, n) -> a.add(jarr(c, n)) } }
                    o["textures"] = JSONArray().also { a -> m.textureIds().forEach { (c, n) -> a.add(jarr(c, n)) } }
                } else {
                    o["colors"] = JSONArray(); o["textures"] = JSONArray()
                }
                json(ex, o)
            }
            "units" -> when (method) {
                "GET" -> json(ex, units())
                "PUT" -> {
                    RtsContent.units.clear()
                    for ((k, v) in body as JSONObject) {
                        val kind = UnitKind.values().firstOrNull { it.name == k } ?: continue
                        val m = HashMap<God, Int>()
                        for ((g, id) in v as JSONObject) {
                            val god = God.values().firstOrNull { it.name == g } ?: continue
                            val n = (id as Number).toInt()
                            if (n != kind.npcIds[god]) m[god] = n
                        }
                        if (m.isNotEmpty()) RtsContent.units[kind.name] = m
                    }
                    RtsContent.save()
                    json(ex, units())
                }
                else -> send(ex, 405, "text/plain", ByteArray(0))
            }
            "locs" -> json(ex, searchLocs(q["q"] ?: ""))
            "loc" -> json(ex, locInfo(q.int("id")))
            "loc/mesh" -> {
                val mesh = EditorMesh()
                EditorMesh.addLoc(mesh, q.int("id"), q.int("type"), q.int("rot"), 0, 0, 0, q["wo"]?.toIntOrNull() ?: 16, 0)
                send(ex, 200, "application/octet-stream", mesh.toBytes())
            }
            "buildings" -> json(ex, buildings())
            "look" -> {
                val kind = BuildingKind.valueOf(q["kind"]!!)
                val god = God.valueOf(q["god"]!!)
                val age = q.int("age")
                when (method) {
                    "GET" -> json(ex, look(kind, god, age))
                    "PUT" -> {
                        val o = body as JSONObject
                        RtsContent.looks[RtsContent.lookKey(kind.name, god, age)] = RtsContent.lookFromJson(o)
                        RtsContent.save()
                        BuildingLooks.clearCaches()
                        json(ex, look(kind, god, age))
                    }
                    "DELETE" -> {
                        RtsContent.looks.remove(RtsContent.lookKey(kind.name, god, age))
                        RtsContent.save()
                        BuildingLooks.clearCaches()
                        json(ex, look(kind, god, age))
                    }
                    else -> send(ex, 405, "text/plain", ByteArray(0))
                }
            }
            "footprint" -> {
                val kind = BuildingKind.valueOf(q["kind"]!!)
                val w = q.int("w")
                val h = q.int("h")
                if (Designs.builtInFootprint(kind) == (w to h)) RtsContent.footprints.remove(kind.name) else RtsContent.footprints[kind.name] = w to h
                RtsContent.save()
                BuildingLooks.clearCaches()
                json(ex, buildings())
            }
            "look/variant" -> {
                // The body is a look; the query names the state. Returns the parts the game would show.
                val look = RtsContent.lookFromJson(body as JSONObject)
                val state = when (val s = q["state"] ?: "finished") {
                    "ruin" -> BuildingLooks.State(0, 0, true)
                    "finished" -> BuildingLooks.State.FINISHED
                    else -> if (s.startsWith("stage")) BuildingLooks.State(s.removePrefix("stage").toInt(), 0) else BuildingLooks.State(0, s.removePrefix("damage").toInt())
                }
                val parts = BuildingLooks.variantParts(look, 0, state, q["variant"]?.toIntOrNull() ?: 0)
                json(ex, RtsContent.lookToJson(Look(look.width, look.height, parts)))
            }
            "template" -> {
                val src = TemplateSource(q.int("x"), q.int("y"), q.int("w"), q.int("h"))
                json(ex, RtsContent.lookToJson(template(src)))
            }
            else -> send(ex, 404, "text/plain", "No such API".toByteArray())
        }
    }

    // ---- NPCs ----

    private var npcNames: List<Pair<Int, NpcDef>>? = null

    private fun allNpcs(): List<Pair<Int, NpcDef>> = npcNames ?: (0 until NpcDef.count()).mapNotNull { id ->
        try {
            NpcDef.load(id)?.let { id to it }
        } catch (e: Exception) {
            null
        }
    }.also { npcNames = it }

    private fun searchNpcs(text: String): JSONArray {
        val t = text.trim().lowercase()
        val out = JSONArray()
        val id = t.toIntOrNull()
        val edited = RtsContent.npcs.keys
        for ((i, d) in allNpcs()) {
            val name = RtsContent.npcs[i]?.name ?: d.name
            val match = when {
                t.isEmpty() -> i in edited
                id != null -> i == id
                t == "edited" -> i in edited
                else -> name.lowercase().contains(t)
            }
            if (!match || name == "null" && id == null) continue
            val o = JSONObject()
            o["id"] = i
            o["name"] = name
            o["combat"] = d.combatLevel
            o["edited"] = i in edited
            out.add(o)
            if (out.size >= 300) break
        }
        return out
    }

    private fun npcJson(d: NpcDef): JSONObject {
        val o = JSONObject()
        o["id"] = d.id
        o["name"] = d.name
        o["models"] = jarr(*d.models)
        o["headModels"] = jarr(*d.headModels)
        o["size"] = d.size
        o["recolors"] = JSONArray().also { a -> d.recolorFrom.indices.forEach { a.add(jarr(d.recolorFrom[it], d.recolorTo[it])) } }
        o["retextures"] = JSONArray().also { a -> d.retextureFrom.indices.forEach { a.add(jarr(d.retextureFrom[it], d.retextureTo[it])) } }
        o["combatLevel"] = d.combatLevel
        o["resizeX"] = d.resizeX
        o["resizeY"] = d.resizeY
        o["renderAnim"] = d.renderAnim
        o["ambient"] = d.ambient
        o["contrast"] = d.contrast
        o["ops"] = JSONArray().also { a -> d.ops.forEach { a.add(it) } }
        o["multi"] = d.multiNpcs != null
        return o
    }

    private fun npc(id: Int): JSONObject {
        val cache = NpcDef.load(id) ?: throw IllegalArgumentException("No NPC $id")
        val o = JSONObject()
        o["cache"] = npcJson(cache)
        val override = RtsContent.npcs[id]
        o["override"] = override?.toJson()
        val effective = NpcDef.load(id)!!
        override?.let { effective.decode(DefBuf(it.encode())) }
        o["effective"] = npcJson(effective)
        o["usedBy"] = JSONArray().also { a ->
            for (k in UnitKind.values()) for (g in God.values()) if (k.npcId(g) == id) a.add("${k.displayName} (${g.displayName()})")
        }
        return o
    }

    private fun applyNpcJson(d: NpcDef, o: JSONObject) {
        fun ints(k: String) = (o[k] as? List<*>)?.map { (it as Number).toInt() }?.toIntArray()
        ints("models")?.let { d.models = it }
        (o["recolors"] as? List<*>)?.let { l ->
            d.recolorFrom = l.map { ((it as List<*>)[0] as Number).toInt() }.toIntArray()
            d.recolorTo = l.map { ((it as List<*>)[1] as Number).toInt() }.toIntArray()
        }
        (o["retextures"] as? List<*>)?.let { l ->
            d.retextureFrom = l.map { ((it as List<*>)[0] as Number).toInt() }.toIntArray()
            d.retextureTo = l.map { ((it as List<*>)[1] as Number).toInt() }.toIntArray()
        }
        (o["resizeX"] as? Number)?.let { d.resizeX = it.toInt() }
        (o["resizeY"] as? Number)?.let { d.resizeY = it.toInt() }
    }

    private fun units(): JSONArray {
        val out = JSONArray()
        for (k in UnitKind.values()) {
            val o = JSONObject()
            o["kind"] = k.name
            o["name"] = k.displayName
            val gods = JSONObject()
            for (g in God.values()) {
                val id = k.npcId(g)
                val e = JSONObject()
                e["npc"] = id
                e["builtIn"] = k.npcIds[g]
                e["name"] = (RtsContent.npcs[id]?.name ?: NpcDef.load(id)?.name) ?: "?"
                gods[g.name] = e
            }
            o["gods"] = gods
            out.add(o)
        }
        return out
    }

    // ---- locs and buildings ----

    private var locNames: List<Pair<Int, String>>? = null

    private fun allLocs(): List<Pair<Int, String>> = locNames ?: (0 until LocDef.count()).mapNotNull { id ->
        LocDef.load(id)?.takeIf { it.models != null || it.multiLocs != null }?.let { id to it.name }
    }.also { locNames = it }

    private fun searchLocs(text: String): JSONArray {
        val t = text.trim().lowercase()
        val id = t.toIntOrNull()
        val out = JSONArray()
        for ((i, name) in allLocs()) {
            val match = if (id != null) i == id else t.isNotEmpty() && name.lowercase().contains(t)
            if (!match) continue
            out.add(locInfo(i))
            if (out.size >= 300) break
        }
        return out
    }

    private fun locInfo(id: Int): JSONObject {
        val o = JSONObject()
        o["id"] = id
        val d = LocDef.load(id)
        val r = d?.resolved()
        o["name"] = d?.name ?: "?"
        o["width"] = r?.width ?: 1
        o["length"] = r?.length ?: 1
        o["walloff"] = r?.walloff ?: 16
        // The object types the loc has a model for, so the page can offer only those.
        val shapes = r?.shapes
        o["shapes"] = if (shapes == null) jarr(10) else jarr(*shapes.distinct().toIntArray())
        return o
    }

    private fun buildings(): JSONObject {
        val o = JSONObject()
        val kinds = JSONArray()
        for (k in BuildingKind.values()) {
            val e = JSONObject()
            e["name"] = k.name
            val (w, h) = Designs.footprint(k)
            e["footprint"] = jarr(w, h)
            val (bw, bh) = Designs.builtInFootprint(k)
            e["builtInFootprint"] = jarr(bw, bh)
            e["designed"] = Designs.designed(k)
            kinds.add(e)
        }
        o["kinds"] = kinds
        o["gods"] = JSONArray().also { a -> God.values().forEach { a.add(it.name) } }
        o["ages"] = Designs.AGES
        o["roles"] = JSONArray().also { a -> Role.values().forEach { a.add(it.name) } }
        o["edited"] = JSONArray().also { a -> a.addAll(RtsContent.looks.keys) }
        return o
    }

    private fun look(kind: BuildingKind, god: God, age: Int): JSONObject {
        val edited = RtsContent.look(kind, god, age)
        val look = BuildingLooks.fit(edited ?: Designs.compose(kind, god, age), Designs.footprint(kind))
        val o = RtsContent.lookToJson(look)
        o["edited"] = edited != null
        return o
    }

    /** A real building copied from the map, with roles assigned the way the built-in designs do it. */
    private fun template(src: TemplateSource): Look {
        val t = BuildingTemplates.get(src)
        val parts = t.parts.map { p ->
            val role = when {
                p.type in 12..21 -> Role.ROOF
                p.z > 0 -> Role.UPPER
                p.type in 0..3 || p.type == 9 -> Role.WALL
                else -> Role.INSIDE
            }
            LookPart(p.id, p.dx, p.dy, p.z, p.type, p.rotation, role)
        }.filter { it.dx >= 0 && it.dy >= 0 }
        return Look(t.width, t.height, parts)
    }

    private fun info(): JSONObject {
        val o = JSONObject()
        o["contentFolder"] = RtsContent.dir().absolutePath
        o["npcCount"] = NpcDef.count()
        o["locCount"] = LocDef.count()
        return o
    }

    /** Average colour (HSL16) of every texture, from the texture table the client also reads (cache index 26). */
    private fun textures(): JSONArray {
        val out = JSONArray()
        val data = try {
            Cache.getIndexes()[26].getFileData(0, 0)
        } catch (e: Exception) {
            null
        } ?: return out
        val b = DefBuf(data)
        val n = b.g2()
        val defined = BooleanArray(n) { b.g1() == 1 }
        // repeating, opaque, low detail, flipped (bytes), scroll speed, brightness, material, animation (signed bytes)
        repeat(8) { for (i in 0 until n) if (defined[i]) b.g1() }
        for (i in 0 until n) out.add(if (defined[i]) b.g2() else -1)
        return out
    }

    // ---- helpers ----

    private fun God.displayName(): String = name.lowercase().replaceFirstChar { it.uppercase() }

    private fun jarr(vararg v: Int): JSONArray = JSONArray().also { a -> v.forEach { a.add(it) } }

    private fun query(ex: HttpExchange): Map<String, String> {
        val raw = ex.requestURI.rawQuery ?: return emptyMap()
        return raw.split('&').filter { it.isNotEmpty() }.associate {
            val k = it.substringBefore('=')
            val v = it.substringAfter('=', "")
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }
    }

    private fun Map<String, String>.int(k: String): Int = this[k]?.toIntOrNull() ?: throw IllegalArgumentException("Missing $k")

    private fun json(ex: HttpExchange, v: Any?) = send(ex, 200, "application/json; charset=utf-8", JSONValue.toJSONString(v).toByteArray())

    private fun send(ex: HttpExchange, code: Int, type: String, bytes: ByteArray) {
        ex.responseHeaders.set("Content-Type", type)
        ex.responseHeaders.set("Cache-Control", "no-store")
        ex.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) }
    }
}
