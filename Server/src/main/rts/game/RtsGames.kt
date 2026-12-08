package rts.game

import core.ServerConstants
import core.game.world.map.Location
import core.game.world.GameWorld
import core.game.system.task.Pulse
import core.api.LoginListener
import core.game.node.entity.player.Player
import core.game.world.repository.Repository
import rts.map.GeneratedMaps

/**
 * The game lobby and the one running game.
 *
 * `/rts newgame` (later also the New game button in the team menu, key B) resets [settings] to Saradomin
 * against Zamorak. Players pick a team with `/rts join`, the settings are changed with `/rts team ...`
 * and `/rts set ...`, and `/rts start` begins the game. `/rts quickgame` does all of that in one go.
 */
object RtsGames {
    var settings = GameSettings()
        private set

    var current: RtsGame? = null
        private set

    var lobbyOpen = false
        private set

    /** Where a player who died comes back: their team's main town center while a game runs, else null. */
    @JvmStatic
    fun respawnSpot(player: Player): Location? = current?.takeIf { it.state == RtsGame.State.RUNNING }?.respawnSpot(player)

    fun newLobby(): GameSettings {
        settings = GameSettings()
        lobbyOpen = true
        return settings
    }

    /**
     * Starts a game with [settings]. Players who picked a team join it; every other online (real, not bot) player joins the
     * team with the fewest players. A team nobody joined is played by the computer (unless [fillWithAi] is
     * false, which leaves it idle, for tests).
     */
    fun start(online: List<Player> = Repository.players.filterNotNull().filter { !it.isArtificial }, fillWithAi: Boolean = true): RtsGame {
        current?.end()
        current = null
        val s = settings
        require(s.teams.isNotEmpty()) { "A game needs at least one team." }
        val sizeRegions = ((s.mapSize + 32) / 64).coerceIn(2, GeneratedMaps.MAX_REGIONS)
        val sizeTiles = sizeRegions * 64
        val bases = RtsGame.basePositions(s.teams.size, sizeTiles)
        val seed = s.seed ?: System.nanoTime()
        val map = GeneratedMaps.generateForest(seed, sizeRegions, bases)

        val godCount = HashMap<God, Int>()
        val teams = s.teams.mapIndexed { i, setup ->
            Team(i, setup.god).also {
                // A second Zamorak team is called "Zamorak 2", and so on.
                it.sameGodIndex = godCount.merge(setup.god, 1, Int::plus)!! - 1
                it.ai = setup.ai
                it.start = map.toWorld(bases[i][0], bases[i][1])
            }
        }
        for (p in online) {
            val name = p.username.lowercase()
            val pick = s.picks[name]
            val team = if (pick != null && pick in teams.indices) teams[pick]
            else teams.filter { !it.ai }.minByOrNull { it.players.size } ?: teams.minBy { it.players.size }
            team.players += name
            team.ai = false
        }
        if (fillWithAi) for (t in teams) if (t.players.isEmpty()) t.ai = true

        val game = RtsGame(s, map, teams)
        current = game
        lobbyOpen = false
        game.begin()
        for (p in online) game.bringIn(p)
        return game
    }

    fun end() {
        current?.end()
        current = null
    }
}

/** Puts players who log in during a game back next to their team's town center. */
class RtsGameLogin : LoginListener {
    override fun login(player: Player) {
        // Login hooks run while the player is still on the welcome screen, where the client ignores game packets,
        // so wait until they are in the world. Someone who is then inside the map had their scene built without
        // its map data: they step out of the map, and coming back in rebuilds the scene with the data.
        GameWorld.Pulser.submit(object : Pulse(1) {
            var wait = 0
            var steppedOut = false
            override fun pulse(): Boolean {
                if (!player.isActive) return true
                if (!player.isPlaying || ++wait < 3) return false
                val game = RtsGames.current
                if (!steppedOut && game != null && game.inMap(player.location)) {
                    steppedOut = true
                    wait = 0
                    player.properties.teleportLocation = ServerConstants.HOME_LOCATION ?: Location.create(3222, 3218, 0)
                    return false
                }
                RtsNet.sendLobby(player)
                if (game != null && (steppedOut || game.teamOf(player) != null)) game.bringIn(player)
                return true
            }
        })
    }
}
