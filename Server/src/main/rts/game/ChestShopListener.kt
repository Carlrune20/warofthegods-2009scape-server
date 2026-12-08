package rts.game

import core.game.interaction.IntType
import core.game.interaction.InteractionListener
import core.game.node.Node
import core.game.node.entity.player.Player

/**
 * The sell chests by town centers and storehouses: "Open" sells every log and ore you carry to your team, and using
 * an item on the chest sells just that item. Logs become wood and ores become gold (see [Yields]).
 */
class ChestShopListener : InteractionListener {
    override fun defineListeners() {
        on(Economy.CHEST_ID, IntType.SCENERY, "open") { player, node ->
            sellAt(player, node, null)
            true
        }
        onUseWith(IntType.SCENERY, Yields.sellable, Economy.CHEST_ID) { player, used, with ->
            sellAt(player, with, used.id)
            true
        }
    }

    private fun sellAt(player: Player, chest: Node, item: Int?) {
        val economy = Economy.at(chest.location)
        val building = economy?.chestOwner(chest.location)
        if (economy == null || building == null) {
            player.sendMessage("The chest is locked.")
            return
        }
        val team = economy.game.teamOf(player)
        if (team == null || team.defeated) {
            player.sendMessage("Only players fighting in the war can sell here.")
            return
        }
        if (building.team !== team) {
            player.sendMessage("That's ${building.team.coloured}'s chest.")
            return
        }
        economy.sell(player, team, item)
    }
}
