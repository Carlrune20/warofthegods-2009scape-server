package rts.map

import core.game.system.command.Privilege
import core.game.system.command.sets.CommandSet
import core.plugin.Initializable

/**
 * Developer commands for generated maps.
 *
 * ::genmap [seed] [size]   generates a hilly forest map (default 512x512 tiles, size is rounded to
 *                          whole 64-tile regions, 64..512), streams it to you and teleports you onto it.
 * ::genisland [seed]       the first prototype: one 64x64 island region.
 */
@Initializable
class RtsMapCommandSet : CommandSet(Privilege.STANDARD) {
    override fun defineCommands() {
        define("genmap", Privilege.STANDARD, "::genmap [seed] [size]", "Generates a forest map (default 512x512) and teleports you onto it.") { player, args ->
            val seed = args.getOrNull(1)?.toLongOrNull() ?: System.nanoTime()
            val sizeTiles = args.getOrNull(2)?.toIntOrNull() ?: (GeneratedMaps.MAX_REGIONS * 64)
            val sizeRegions = ((sizeTiles + 32) / 64).coerceIn(1, GeneratedMaps.MAX_REGIONS)
            val start = System.currentTimeMillis()
            val map = GeneratedMaps.generateForest(seed, sizeRegions)
            GeneratedMaps.sendPlayer(player, map)
            notify(player, "Generated ${map.widthTiles}x${map.heightTiles} forest from seed $seed with ${map.npcs.size} NPCs " +
                "(${System.currentTimeMillis() - start} ms).")
        }

        define("genisland", Privilege.STANDARD, "::genisland [seed]", "Generates a single 64x64 island region and teleports you onto it.") { player, args ->
            val seed = args.getOrNull(1)?.toLongOrNull() ?: System.nanoTime()
            val region = GeneratedMaps.generateIsland(seed)
            GeneratedMaps.sendPlayer(player, region)
            notify(player, "Generated island ${region.regionX}_${region.regionY} from seed $seed.")
        }
    }
}
