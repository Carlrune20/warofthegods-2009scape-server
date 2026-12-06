package rts

import core.api.setAttribute
import core.api.teleport
import core.game.node.entity.player.Player
import core.game.world.map.Location

/**
 * Account rules for the RTS fork.
 */
object RtsAccounts {
    /** New accounts skip tutorial island and start in Lumbridge. */
    const val SKIP_TUTORIAL = true

    private val START = Location.create(3222, 3218, 0)

    /** Marks the tutorial as finished and moves the player off tutorial island. */
    @JvmStatic
    fun skipTutorial(player: Player) {
        setAttribute(player, "/save:tutorial:complete", true)
        setAttribute(player, "/save:tutorial:stage", 71)
        teleport(player, START)
    }
}
