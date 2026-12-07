package rts

import core.api.LoginListener
import core.api.getVarp
import core.api.setAttribute
import core.api.setVarp
import core.api.teleport
import core.game.node.entity.player.Player
import core.game.node.entity.player.link.quest.QuestRepository
import core.game.world.map.Location

/**
 * Account rules for the RTS fork.
 */
object RtsAccounts {
    /** New accounts skip tutorial island and start in Lumbridge. */
    const val SKIP_TUTORIAL = true

    /**
     * Every quest counts as completed: quest requirement checks always pass (including quests
     * the server does not implement, such as King's Ransom for Chivalry and Piety), and every
     * implemented quest is marked complete on login, for new and existing accounts.
     */
    const val NO_QUEST_REQUIREMENTS = true

    private val START = Location.create(3222, 3218, 0)

    private const val TUTORIAL_VARP = 281
    private const val TUTORIAL_DONE = 1000

    /** Marks the tutorial as finished and moves the player off tutorial island. */
    @JvmStatic
    fun skipTutorial(player: Player) {
        setAttribute(player, "/save:tutorial:complete", true)
        setAttribute(player, "/save:tutorial:stage", 71)
        setVarp(player, TUTORIAL_VARP, TUTORIAL_DONE, true) // "Learning the Ropes" shows as done
        teleport(player, START)
    }

    /** Marks every implemented quest (and the tutorial) as completed and refreshes the quest tab. */
    @JvmStatic
    fun completeAllQuests(player: Player) {
        if (getVarp(player, TUTORIAL_VARP) != TUTORIAL_DONE) {
            setVarp(player, TUTORIAL_VARP, TUTORIAL_DONE, true)
        }
        val repository = player.questRepository
        var changed = false
        for (quest in QuestRepository.getQuests().values) {
            if (repository.getStage(quest) < 100) {
                repository.setStageNonmonotonic(quest, 100)
                changed = true
            }
        }
        if (changed) {
            repository.syncPoints()
            repository.syncronizeTab(player)
        }
    }
}

/** Applies [RtsAccounts] rules on every login. */
class RtsAccountsLogin : LoginListener {
    override fun login(player: Player) {
        if (RtsAccounts.NO_QUEST_REQUIREMENTS) {
            RtsAccounts.completeAllQuests(player)
        }
    }
}
