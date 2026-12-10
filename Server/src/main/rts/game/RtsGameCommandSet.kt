package rts.game

import core.game.node.entity.player.Player
import core.game.system.command.Privilege
import core.game.system.command.sets.CommandSet
import core.game.world.map.Location
import core.game.world.repository.Repository
import core.plugin.Initializable

/**
 * `/rts ...`: the game's text commands. Until the client's team menu (B) and RTS orders exist, these are
 * also how a game is set up and played; the client will send the same actions.
 */
@Initializable
class RtsGameCommandSet : CommandSet(Privilege.STANDARD) {
    override fun defineCommands() {
        define("rts", Privilege.STANDARD, "/rts help", "War of the Gods: set up and play a game.") { player, args ->
            val sub = args.getOrNull(1)?.lowercase() ?: "help"
            val rest = args.drop(2)
            val error = try {
                RtsCommands.run(player, sub, rest)
            } catch (e: IllegalArgumentException) {
                e.message
            }
            if (error != null) reject(player, error)
        }
    }
}

/** The `/rts` subcommands. Each returns null on success or an error message. */
object RtsCommands {
    val HELP = listOf(
        "Setting up: /rts newgame, /rts lobby, /rts join <team>, /rts team add|remove|god|ai ..., /rts set size|seed|cap <n>,",
        "/rts deathmatch on|off, /rts start. Or /rts quickgame [size] [seed] for Saradomin vs Zamorak straight away.",
        "Playing: /rts status, /rts build <building> (centred where you stand), /rts train <unit> [count],",
        "/rts sel all|army|workers|<unit> [radius], /rts move, /rts attack (attack-move to where you stand), /rts stop,",
        "/rts gather (selected or idle workers: the nearest tree, rock or animal), /rts age (advance at your town center),",
        "/rts rally, /rts surrender, /rts end. Buildings: town center, house, barracks, archery range, wizard tower, fortress, tower,",
        "storehouse, farm, wall. Units: worker, warrior, archer, mage, knight. /rts research watch towers. Coordinates (x y) are map tiles from the south-west corner.",
        "Looks: /rts looks <building>|all|clear [god] [age] [rotation] lays out a building's looks; /rts setage <1-3>.",
        "Editor: /rts content reload reads the editor's files (data/rts) again and sends the NPC changes to everyone.",
    )

    private val LOBBY_CHANGES = setOf("newgame", "join", "team", "set", "deathmatch", "start", "quickgame", "quick", "end", "ai", "surrender")

    fun run(player: Player, sub: String, args: List<String>): String? {
        val result = dispatch(player, sub, args)
        if (result == null && sub in LOBBY_CHANGES) RtsNet.broadcastLobby()
        return result
    }

    private fun dispatch(player: Player, sub: String, args: List<String>): String? {
        return when (sub) {
            "menu" -> { RtsNet.sendLobby(player); null }
            "help" -> { HELP.forEach { player.sendMessage(it) }; null }
            "newgame" -> newGame(player)
            "lobby" -> { showLobby(player); null }
            "join" -> join(player, args)
            "team" -> team(player, args)
            "set" -> set(player, args)
            "deathmatch" -> deathmatch(player, args)
            "start" -> start(player)
            "quickgame", "quick" -> quickGame(player, args)
            "end" -> { RtsGames.end(); player.sendMessage("Game ended."); null }
            "status" -> status(player)
            "build" -> build(player, args)
            "train" -> train(player, args)
            "research" -> research(player, args)
            "sel", "select" -> select(player, args)
            "move" -> order(player, args, attack = false)
            "attack" -> order(player, args, attack = true)
            "stop" -> stop(player)
            "gather", "work" -> gather(player)
            "age" -> ageUp(player)
            "rally" -> rally(player, args)
            "surrender" -> surrender(player)
            "ai" -> ai(player, args)
            "looks" -> LookGallery.command(player, args)
            "setage" -> setAge(player, args)
            "content" -> reloadContent(player, args)
            else -> "Unknown command '$sub'. Type /rts help."
        }
    }

    // ---- lobby ----

    private fun newGame(player: Player): String? {
        val s = RtsGames.newLobby()
        s.picks[player.username.lowercase()] = 0
        showLobby(player)
        player.sendMessage("New game set up: you are on team 1. /rts join 2 to switch, /rts start to begin.")
        return null
    }

    private fun showLobby(player: Player) {
        val s = RtsGames.settings
        player.sendMessage("Lobby: map ${s.mapSize}x${s.mapSize}, seed ${s.seed ?: "random"}, unit cap ${s.unitCap}, " +
            (if (s.deathmatch) "deathmatch (free units and buildings)" else "normal resources") + ".")
        for ((i, t) in s.teams.withIndex()) {
            val members = s.picks.filterValues { it == i }.keys
            player.sendMessage("Team ${i + 1}: <col=${t.god.chatColour}>${t.god.displayName}</col>" +
                (if (t.ai) " (computer)" else "") + if (members.isNotEmpty()) " - ${members.joinToString()}" else "")
        }
    }

    private fun teamIndex(text: String?, count: Int): Int {
        val n = text?.toIntOrNull() ?: throw IllegalArgumentException("Give a team number, 1 to $count.")
        if (n !in 1..count) throw IllegalArgumentException("There is no team $n (1 to $count).")
        return n - 1
    }

    private fun join(player: Player, args: List<String>): String? {
        val s = RtsGames.settings
        val arg = args.firstOrNull() ?: return "Usage: /rts join <team number or god>"
        val index = arg.toIntOrNull()?.let { teamIndex(arg, s.teams.size) }
            ?: God.parse(arg)?.let { g -> s.teams.indexOfFirst { it.god == g }.takeIf { it >= 0 } }
            ?: return "No team '$arg'."
        s.picks[player.username.lowercase()] = index
        s.teams[index].ai = false
        player.sendMessage("You will fight for team ${index + 1} (${s.teams[index].god.displayName}).")
        return null
    }

    private fun team(player: Player, args: List<String>): String? {
        val s = RtsGames.settings
        when (args.firstOrNull()?.lowercase()) {
            "add" -> {
                val god = God.parse(args.getOrNull(1) ?: "") ?: return "Usage: /rts team add saradomin|zamorak"
                if (s.teams.size >= 8) return "At most 8 teams."
                s.teams += GameSettings.TeamSetup(god)
            }
            "remove" -> {
                if (s.teams.size <= 1) return "A game needs at least one team."
                val i = teamIndex(args.getOrNull(1), s.teams.size)
                s.teams.removeAt(i)
                s.picks.entries.removeIf { it.value == i }
                for (e in s.picks.entries) if (e.value > i) e.setValue(e.value - 1)
            }
            "god" -> {
                val i = teamIndex(args.getOrNull(1), s.teams.size)
                s.teams[i].god = God.parse(args.getOrNull(2) ?: "") ?: return "Usage: /rts team god <n> saradomin|zamorak"
            }
            "ai" -> {
                val i = teamIndex(args.getOrNull(1), s.teams.size)
                s.teams[i].ai = args.getOrNull(2)?.lowercase() != "off"
            }
            else -> return "Usage: /rts team add <god> | remove <n> | god <n> <god> | ai <n> on|off"
        }
        showLobby(player)
        return null
    }

    private fun set(player: Player, args: List<String>): String? {
        val s = RtsGames.settings
        val value = args.getOrNull(1)
        when (args.firstOrNull()?.lowercase()) {
            "size" -> s.mapSize = value?.toIntOrNull()?.coerceIn(128, 512) ?: return "Usage: /rts set size <128-512>"
            "seed" -> s.seed = if (value == null || value == "random") null else value.toLongOrNull() ?: return "Usage: /rts set seed <number|random>"
            "cap" -> s.unitCap = value?.toIntOrNull()?.coerceIn(5, 500) ?: return "Usage: /rts set cap <number>"
            else -> return "Usage: /rts set size|seed|cap <value>"
        }
        showLobby(player)
        return null
    }

    private fun deathmatch(player: Player, args: List<String>): String? {
        val on = args.firstOrNull()?.lowercase() != "off"
        RtsGames.settings.deathmatch = on
        // While a new game is being set up this is a setting for that game; otherwise it also changes the running game.
        if (!RtsGames.lobbyOpen) RtsGames.current?.let { if (it.settings !== RtsGames.settings) it.settings.deathmatch = on }
        player.sendMessage("Deathmatch ${if (on) "on: units and buildings are free" else "off: units and buildings cost resources"}.")
        return null
    }

    private fun start(player: Player): String? {
        val game = RtsGames.start()
        player.sendMessage("Game started on a ${game.map.widthTiles}x${game.map.heightTiles} map (seed ${game.map.seed}).")
        return null
    }

    private fun quickGame(player: Player, args: List<String>): String? {
        val s = RtsGames.newLobby()
        args.getOrNull(0)?.toIntOrNull()?.let { s.mapSize = it.coerceIn(128, 512) }
        args.getOrNull(1)?.toLongOrNull()?.let { s.seed = it }
        return start(player)
    }

    // ---- in game ----

    private fun game(): RtsGame = RtsGames.current ?: throw IllegalArgumentException("No game is running. /rts quickgame starts one.")

    private fun myTeam(player: Player, game: RtsGame): Team {
        val team = game.teamOf(player) ?: throw IllegalArgumentException("You are not on a team in this game.")
        if (team.defeated) throw IllegalArgumentException("Your team has been defeated.")
        if (game.state != RtsGame.State.RUNNING) throw IllegalArgumentException("The game is over.")
        return team
    }

    private fun status(player: Player): String? {
        val game = game()
        player.sendMessage("Tick ${game.tick}, ${if (game.state == RtsGame.State.OVER) "over, won by ${game.winner?.name ?: "nobody"}" else "running"}.")
        for (t in game.teams) {
            val counts = t.units.filter { it.alive }.groupingBy { it.kind.displayName.lowercase() }.eachCount()
            val buildings = t.buildings.filter { it.alive }.joinToString { it.kind.displayName.lowercase() + if (it.complete) "" else " (${it.progress * 100 / it.kind.buildTicks}%)" }
            player.sendMessage("${t.coloured}${if (t.ai) " (computer)" else ""}${if (t.defeated) " - defeated" else ""}: " +
                "${t.population()}/${t.populationCap(game.settings.unitCap)} units ${counts.entries.joinToString { "${it.value} ${it.key}" }}; " +
                "$buildings; ${t.resourcesText(game.settings.deathmatch)}.")
        }
        return null
    }

    private fun localOrHere(player: Player, game: RtsGame, args: List<String>, from: Int): Location {
        val x = args.getOrNull(from)?.toIntOrNull()
        val y = args.getOrNull(from + 1)?.toIntOrNull()
        return if (x != null && y != null) game.map.toWorld(x, y) else player.location
    }

    /** Testing: puts your team in an age at once, so every building takes on that age's look. */
    /** `/rts content reload`: the editor's saved content again, for the server and every client. */
    private fun reloadContent(player: Player, args: List<String>): String? {
        if (args.firstOrNull()?.lowercase() != "reload") return "Usage: /rts content reload"
        RtsContent.load()
        RtsContentStartup.applyNpcDefinitions()
        BuildingLooks.clearCaches()
        for (p in Repository.players) if (p != null && p.isActive) RtsNet.sendNpcTypes(p)
        player.sendMessage("Editor content reloaded: ${RtsContent.npcs.size} NPCs, ${RtsContent.units.size} units, ${RtsContent.looks.size} building looks.")
        player.sendMessage("Standing buildings change look at their next build stage, damage stage or age.")
        return null
    }

    private fun setAge(player: Player, args: List<String>): String? {
        val game = game()
        val team = myTeam(player, game)
        val age = args.firstOrNull()?.toIntOrNull()?.takeIf { it in 1..Designs.AGES } ?: return "Usage: /rts setage <1-${Designs.AGES}>"
        team.age = age
        player.sendMessage("${team.coloured} is now in age $age.")
        return null
    }

    private fun build(player: Player, args: List<String>): String? {
        val game = game()
        val team = myTeam(player, game)
        val words = args.takeWhile { it.toIntOrNull() == null }
        val kind = BuildingKind.parse(words.joinToString(" ")) ?: return "Usage: /rts build <town center|house|barracks|archery range|wizard tower|fortress|tower|storehouse|farm|wall> [x y]"
        val centre = localOrHere(player, game, args, words.size)
        val (tw, th) = BuildingLooks.size(kind)
        val origin = Location.create(centre.x - tw / 2, centre.y - th / 2, centre.z)
        game.placementProblem(team, kind, origin)?.let { return it }
        if (!team.pay(kind.cost, game.settings.deathmatch)) return "Not enough resources: ${kind.displayName.lowercase()} costs ${kind.cost}."
        val b = game.placeBuilding(team, kind, origin) ?: return "Could not place it there."
        val chosen = game.selection(player).filter { it.kind.worker }.ifEmpty {
            team.units.filter { it.alive && it.kind.worker && it.order !is RtsUnit.Order.Build }.sortedBy { RtsGame.maxDist(it.location, origin) }.take(3)
        }
        for (w in chosen) w.order(RtsUnit.Order.Build(b))
        player.sendMessage("${kind.displayName} placed (${tw}x$th); ${chosen.size} worker${if (chosen.size == 1) "" else "s"} on the way.")
        return null
    }

    private fun train(player: Player, args: List<String>): String? {
        val game = game()
        val team = myTeam(player, game)
        val kind = UnitKind.parse(args.firstOrNull() ?: "") ?: return "Usage: /rts train worker|warrior|archer|mage|knight [count]"
        val count = (args.getOrNull(1)?.toIntOrNull() ?: 1).coerceIn(1, Building.MAX_QUEUE)
        val trainer = BuildingKind.trainerOf(kind) ?: return "Nothing trains ${kind.displayName.lowercase()}s."
        val buildings = team.buildings.filter { it.alive && it.complete && it.kind == trainer }
        if (buildings.isEmpty()) return "You need a finished ${trainer.displayName.lowercase()} to train ${kind.displayName.lowercase()}s."
        var queued = 0
        var problem: String? = null
        repeat(count) {
            // Share new units out to the shortest queue.
            val b = buildings.minBy { it.queue.size + if (it.training != null) 1 else 0 }
            val err = b.enqueue(kind)
            if (err == null) queued++ else problem = err
        }
        if (queued == 0) return problem
        player.sendMessage("Queued $queued ${kind.displayName.lowercase()}${if (queued == 1) "" else "s"}." + (problem?.let { " $it" } ?: ""))
        return null
    }

    private fun research(player: Player, args: List<String>): String? {
        val game = game()
        val team = myTeam(player, game)
        val research = Research.parse(args.joinToString(" ")) ?: return "Usage: /rts research <${Research.values().joinToString("|") { it.displayName.lowercase() }}>"
        val at = team.buildings.filter { it.alive && it.complete && it.kind == research.at }
        if (at.isEmpty()) return "You need a finished ${research.at.displayName.lowercase()} to research ${research.displayName}."
        val b = at.firstOrNull { it.research == null && it.training == null } ?: at.first()
        b.startResearch(research)?.let { return it }
        player.sendMessage("Researching ${research.displayName} (${research.ticks * 3 / 5} seconds).")
        return null
    }

    private fun select(player: Player, args: List<String>): String? {
        val game = game()
        val team = myTeam(player, game)
        val what = args.firstOrNull()?.lowercase() ?: "army"
        val radius = args.getOrNull(1)?.toIntOrNull()
        val pool = team.units.filter { it.alive }.filter { u ->
            when (what) {
                "all" -> true
                "army" -> !u.kind.worker
                "workers", "worker" -> u.kind.worker
                else -> UnitKind.parse(what)?.let { u.kind == it } ?: throw IllegalArgumentException("Select all, army, workers or a unit kind.")
            }
        }.filter { radius == null || it.location.withinMaxnormDistance(player.location, radius) }
        val sel = game.selection(player)
        sel.clear()
        sel += pool
        player.sendMessage("Selected ${sel.size} unit${if (sel.size == 1) "" else "s"}.")
        return null
    }

    private fun order(player: Player, args: List<String>, attack: Boolean): String? {
        val game = game()
        myTeam(player, game)
        val sel = game.selection(player)
        if (sel.isEmpty()) return "Select units first: /rts sel army"
        val dest = localOrHere(player, game, args, 0)
        game.orderGroup(sel, dest, attack)
        player.sendMessage("${if (attack) "Attack-moving" else "Moving"} ${sel.size} unit${if (sel.size == 1) "" else "s"} to ${dest.x - game.map.baseX}, ${dest.y - game.map.baseY}.")
        return null
    }

    private fun stop(player: Player): String? {
        val game = game()
        myTeam(player, game)
        for (u in game.selection(player)) u.order(RtsUnit.Order.Idle)
        return null
    }

    private fun gather(player: Player): String? {
        val game = game()
        val team = myTeam(player, game)
        val workers = game.selection(player).filter { it.kind.worker }.ifEmpty {
            team.units.filter { it.alive && it.kind.worker && it.order is RtsUnit.Order.Idle }
        }
        if (workers.isEmpty()) return "No workers selected and none idle."
        val here = player.location
        // What's nearest to where you stand: an animal or carcass within 3 tiles, else a tree or rock within 8.
        val food = game.economy.nearestFood(here, 3)
        val node = game.economy.nearestNode(Resource.WOOD, here, 8) { true }.let { wood ->
            val gold = game.economy.nearestNode(Resource.GOLD, here, 8)
            listOfNotNull(wood, gold).minByOrNull { RtsGame.maxDist(it.location, here) }
        }
        val job = when {
            food is core.game.node.entity.npc.NPC -> game.workAt(workers, food.location, food)
            food is Carcass -> game.workAt(workers, food.location)
            node != null -> game.workAt(workers, node.location)
            else -> game.workAt(workers, here)
        }
        player.sendMessage("${workers.size} worker${if (workers.size == 1) "" else "s"}: $job.")
        return null
    }

    private fun ageUp(player: Player): String? {
        val game = game()
        val team = myTeam(player, game)
        val tc = team.townCenters().filter { it.complete }.minByOrNull { it.distanceTo(player.location) } ?: return "You need a finished town center."
        return tc.startAgeUp()
    }

    private fun rally(player: Player, args: List<String>): String? {
        val game = game()
        val team = myTeam(player, game)
        val dest = localOrHere(player, game, args, 0)
        val trainers = team.buildings.filter { it.alive && it.kind != BuildingKind.TOWN_CENTER }
        for (b in trainers) b.rally = dest
        player.sendMessage("Rally point set for ${trainers.size} building${if (trainers.size == 1) "" else "s"}.")
        return null
    }

    private fun surrender(player: Player): String? {
        val game = game()
        val team = myTeam(player, game)
        game.defeat(team, "surrendered")
        return null
    }

    private fun ai(player: Player, args: List<String>): String? {
        val s = RtsGames.settings
        val i = teamIndex(args.firstOrNull(), s.teams.size)
        s.teams[i].ai = args.getOrNull(1)?.lowercase() != "off"
        player.sendMessage("Team ${i + 1} will be played by ${if (s.teams[i].ai) "the computer" else "people"} in the next game.")
        return null
    }
}
