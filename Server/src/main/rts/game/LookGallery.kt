package rts.game

import core.api.utils.PlayerCamera
import core.game.node.entity.player.Player
import core.game.node.scenery.Scenery
import core.game.node.scenery.SceneryBuilder
import core.game.world.map.Location

/**
 * `/rts looks`: lays out every look of a building in a row east of where you stand, for checking how they look:
 * build stages 1-3, finished, damage 1-3 and the ruin. The objects are only for show (they don't block).
 *
 * `/rts looks <building> [god] [age 1-3] [rotation 0-3] [look 0-7]` (one look only: 0-2 stages, 3 finished, 4-6 damage, 7 ruin), `/rts looks all [god] [rotation]` (every building, one row
 * per age), `/rts looks clear`.
 */
object LookGallery {
    private val placed = ArrayList<UpperLocs.Placed>()

    private val STATES = listOf(
        BuildingLooks.State(1, 0), BuildingLooks.State(2, 0), BuildingLooks.State(3, 0), BuildingLooks.State.FINISHED,
        BuildingLooks.State(0, 1), BuildingLooks.State(0, 2), BuildingLooks.State(0, 3), BuildingLooks.State(0, 0, ruin = true),
    )

    fun command(player: Player, args: List<String>): String? {
        val what = args.firstOrNull()?.lowercase() ?: return "Usage: /rts looks <building>|all|clear|cam [god] [age] [rotation]"
        if (what == "cam") return camera(player, args.drop(1))
        clear()
        if (what == "src") {
            // Testing: copies of real map rectangles (x,y,w,h each) in a 2x2 grid round you, to compare houses.
            val cell = 13
            for ((i, a) in args.drop(1).take(4).withIndex()) {
                val (sx, sy, sw, sh) = a.split(",").map { it.toInt() }
                val t = BuildingTemplates.get(TemplateSource(sx, sy, sw, sh))
                val at = player.location.transform((i % 2) * cell - cell + 1, (i / 2) * cell - cell + 1, 0)
                for (x in -1..cell) for (y in -1..cell) {
                    val o = core.game.world.map.RegionManager.getObject(at.x + x, at.y + y, at.z) ?: continue
                    if (o.type == 10) SceneryBuilder.remove(o)
                }
                for (p in t.parts) placed += UpperLocs.add(p.id, at.transform(p.dx, p.dy, p.z), p.type, p.rotation)
            }
            return null
        }
        if (what == "clear") return null
        val god = args.drop(1).firstNotNullOfOrNull { God.parse(it) } ?: RtsGames.current?.teamOf(player)?.god ?: God.SARADOMIN
        val numbers = args.drop(1).mapNotNull { it.toIntOrNull() }
        val start = player.location
        if (what == "all") {
            val rotation = numbers.getOrNull(0) ?: 0
            var y = start.y
            for (kind in BuildingKind.values()) {
                var x = start.x
                var rowHeight = 0
                for (age in 1..Designs.AGES) {
                    val (w, h) = BuildingLooks.size(kind, rotation)
                    lay(kind, god, age, rotation, BuildingLooks.State.FINISHED, Location.create(x, y, start.z))
                    x += w + GAP
                    rowHeight = maxOf(rowHeight, h)
                }
                y += rowHeight + GAP
            }
            player.sendMessage("Every building of ${god.displayName}, Ages I-III left to right, finished.")
            return null
        }
        val kind = BuildingKind.parse(what) ?: return "No building called '$what'."
        val age = numbers.getOrNull(0) ?: 1
        val rotation = numbers.getOrNull(1) ?: 0
        val (w, h) = BuildingLooks.size(kind, rotation)
        val only = numbers.getOrNull(2)?.let { STATES.getOrNull(it) }
        if (only != null) {
            // Just one look, centred where you stand, on ground cleared of trees and rocks.
            val at = start.transform(-w / 2, -h / 2, 0)
            for (x in -1..w) for (y in -1..h) {
                val o = core.game.world.map.RegionManager.getObject(at.x + x, at.y + y, at.z) ?: continue
                if (o.type == 10) SceneryBuilder.remove(o)
            }
            lay(kind, god, age, rotation, only, at)
            player.sendMessage("${god.displayName} ${kind.displayName.lowercase()} ($w x $h), age $age, rotation $rotation: $only")
            return null
        }
        var x = start.x
        for (s in STATES) {
            lay(kind, god, age, rotation, s, Location.create(x, start.y, start.z))
            x += w + GAP
        }
        player.sendMessage("${god.displayName} ${kind.displayName.lowercase()}, age $age, rotation $rotation, from the west: " + STATES.joinToString())
        return null
    }

    /**
     * `/rts looks cam <x> <y> <height> <look x> <look y> <look height>`: puts your camera at a spot and points it at
     * another (tiles from where you stand, heights in client units; 600 is about two storeys up). `/rts looks cam`
     * alone gives the camera back.
     */
    private fun camera(player: Player, args: List<String>): String? {
        val camera = PlayerCamera(player)
        val n = args.mapNotNull { it.toIntOrNull() }
        if (n.size < 6) {
            camera.reset()
            return null
        }
        val at = player.location
        camera.panTo(at.x + n[0], at.y + n[1], n[2], 100)
        camera.rotateTo(at.x + n[3], at.y + n[4], n[5], 100)
        return null
    }

    private fun lay(kind: BuildingKind, god: God, age: Int, rotation: Int, state: BuildingLooks.State, at: Location) {
        for (p in BuildingLooks.parts(kind, god, age, rotation, state)) {
            placed += UpperLocs.add(p.id, at.transform(p.dx, p.dy, p.z), p.type, p.rotation)
        }
    }

    fun clear() {
        for (s in placed) UpperLocs.remove(s)
        placed.clear()
    }

    private const val GAP = 3
}
