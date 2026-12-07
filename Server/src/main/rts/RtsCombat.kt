package rts

import core.api.LoginListener
import core.game.node.entity.player.Player
import core.net.packet.PacketRepository
import core.net.packet.context.InterfaceContext
import core.net.packet.out.Interface

/**
 * Combat rules for the RTS fork.
 */
object RtsCombat {
    /**
     * The whole world is a multi-combat zone: on generated maps and everywhere else, any number of
     * players and NPCs can attack the same target. [core.game.node.entity.impl.Properties.isMultiZone]
     * reads this flag, so every single-combat check (attacking, aggression, multi-target spells and
     * special attacks, familiars) sees multi-combat.
     */
    const val MULTI_COMBAT_EVERYWHERE = true

    /** Interface 745 is the crossed-swords multi-combat icon above the minimap. */
    private const val MULTI_ICON = 745

    @JvmStatic
    fun showMultiIcon(player: Player) {
        val resizable = player.interfaceManager.isResizable
        PacketRepository.send(Interface::class.java, InterfaceContext(player, player.interfaceManager.windowPaneId, if (resizable) 17 else 7, MULTI_ICON, true))
        player.packetDispatch.sendInterfaceConfig(MULTI_ICON, 1, false)
    }
}

/** Shows the multi-combat icon on login when the whole world is multi-combat. */
class RtsCombatLogin : LoginListener {
    override fun login(player: Player) {
        if (RtsCombat.MULTI_COMBAT_EVERYWHERE) {
            RtsCombat.showMultiIcon(player)
        }
    }
}
