package rts.game

import core.game.node.entity.player.Player
import core.game.node.scenery.Scenery
import core.game.node.scenery.SceneryBuilder
import core.game.world.map.Location

/**
 * `/rts looks`: lays out every look of a building in a row east of where you stand, for checking how they look:
 * build stages 1-3, finished, damage 1-3 and the ruin. The objects are only for show (they don't block).
 *
 * `/rts looks <building> [god] [age 1-3] [rotation 0-3]`, `/rts looks all [god] [rotation]` (every building, one row
 * per age), `/rts looks clear`.
 */
object LookGallery {
    private val placed = ArrayList<Scenery>()

    private val STATES = listOf(
        BuildingLooks.State(1, 0), BuildingLooks.State(2, 0), BuildingLooks.State(3, 0), BuildingLooks.State.FINISHED,
        BuildingLooks.State(0, 1), BuildingLooks.State(0, 2), BuildingLooks.State(0, 3), BuildingLooks.State(0, 0, ruin = true),
    )

    fun command(player: Player, args: List<String>): String? {
        clear()
        val what = args.firstOrNull()?.lowercase() ?: return "Usage: /rts looks <building>|all|clear [god] [age] [rotation]"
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
        val (w, _) = BuildingLooks.size(kind, rotation)
        var x = start.x
        for (s in STATES) {
            lay(kind, god, age, rotation, s, Location.create(x, start.y, start.z))
            x += w + GAP
        }
        player.sendMessage("${god.displayName} ${kind.displayName.lowercase()}, age $age, rotation $rotation, from the west: " + STATES.joinToString())
        return null
    }

    private fun lay(kind: BuildingKind, god: God, age: Int, rotation: Int, state: BuildingLooks.State, at: Location) {
        for (p in BuildingLooks.parts(kind, god, age, rotation, state)) {
            placed += SceneryBuilder.add(Scenery(p.id, at.transform(p.dx, p.dy, p.z), p.type, p.rotation))
        }
    }

    fun clear() {
        for (s in placed) SceneryBuilder.remove(s)
        placed.clear()
    }

    private const val GAP = 3
}
