package rts.game

import core.api.LoginListener
import core.api.StartupListener
import core.cache.def.impl.NPCDefinition
import core.game.node.entity.player.Player

/** Puts the editor's NPC changes into the server's own NPC definitions (name, size, combat level) at startup. */
class RtsContentStartup : StartupListener {
    override fun startup() {
        RtsContent.load()
        applyNpcDefinitions()
    }

    companion object {
        fun applyNpcDefinitions() {
            for ((id, o) in RtsContent.npcOverrides()) {
                val def = NPCDefinition.forId(id) ?: continue
                o.name?.let { def.setName(it) }
                o.size?.let { def.size = it }
                o.combatLevel?.let { def.setCombatLevel(it) }
            }
        }
    }
}

/** Sends the editor's NPC changes to each client on login, so edited units look right ([RtsNet.MSG_NPC_TYPES]). */
class RtsContentLogin : LoginListener {
    override fun login(player: Player) {
        if (RtsContent.npcOverrides().isNotEmpty()) RtsNet.sendNpcTypes(player)
    }
}
