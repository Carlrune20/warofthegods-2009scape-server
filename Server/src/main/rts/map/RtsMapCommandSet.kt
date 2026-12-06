package rts.map

import core.game.system.command.Privilege
import core.game.system.command.sets.CommandSet
import core.plugin.Initializable

/**
 * Developer commands for the generated-map prototype.
 *
 * ::genmap [seed]  generates a random 64x64 island, streams it to you and teleports you onto it.
 */
@Initializable
class RtsMapCommandSet : CommandSet(Privilege.STANDARD) {
    override fun defineCommands() {
        define("genmap", Privilege.STANDARD, "::genmap [seed]", "Generates a random map region and teleports you onto it.") { player, args ->
            val seed = args.getOrNull(1)?.toLongOrNull() ?: System.nanoTime()
            val start = System.currentTimeMillis()
            val region = GeneratedMaps.generate(seed)
            GeneratedMaps.sendPlayer(player, region)
            notify(player, "Generated region ${region.regionX}_${region.regionY} from seed $seed " +
                "(${region.terrain.size + region.locs.size} bytes, ${System.currentTimeMillis() - start} ms).")
        }
    }
}
