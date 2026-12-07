package rts.cheats

import core.api.sendInputDialogue
import core.api.sendMessage
import core.cache.Cache
import core.cache.def.impl.ItemDefinition
import core.game.node.entity.player.Player
import core.game.node.entity.skill.Skills
import core.game.node.item.Item
import rts.RtsBank

/**
 * Testing cheats for the RTS fork.
 *
 * - `::bank` fills your bank with every item at a practically unlimited amount (2,147,483,647 each),
 *   all on one page and sorted into tabs (weapons, armour, accessories, runes and ammo, potions, food,
 *   tools, skilling resources; everything else in the main tab). `::bank rune` fills it with every
 *   item whose name contains "rune" instead. This replaces whatever was in your bank.
 * - Right-click a skill in the skills tab and pick "Change" to type a new level (1-99); the
 *   experience is set to match. The menu option comes from the RTS client.
 */
object TestCheats {
    private const val AMOUNT = Int.MAX_VALUE

    /** Every real, unnoted item id, deduplicated by name for browsing. */
    private val browseCatalogue: List<Int> by lazy {
        val seen = HashSet<String>()
        allItems().filter { seen.add(ItemDefinition.forId(it).name.lowercase()) }
    }

    private fun allItems(): List<Int> {
        val ids = ArrayList<Int>()
        for (id in 0 until Cache.getItemDefinitionsSize()) {
            val def = ItemDefinition.forId(id) ?: continue
            val name = def.name ?: continue
            if (name.isBlank() || name.equals("null", true)) continue
            if (def.noteTemplateId != -1) continue // noted variant
            ids += id
        }
        return ids
    }

    @JvmStatic
    fun bankCommand(player: Player, args: Array<String>) {
        val query = args.drop(1).joinToString(" ").trim()
        val ids: List<Int>
        val label: String
        if (query.isEmpty()) {
            ids = browseCatalogue
            label = "every item"
        } else {
            ids = allItems().filter { ItemDefinition.forId(it).name.contains(query, ignoreCase = true) }
            label = "items matching \"$query\""
        }
        val placed = RtsBank.fillSorted(player.bank, ids.map { Item(it, AMOUNT) })
        player.bank.open()
        val dropped = ids.size - placed
        sendMessage(player, "Bank: $placed $label" + if (dropped > 0) " ($dropped did not fit)." else ".")
    }

    /** Asks for a new level for [skill] and sets it, with matching experience. */
    @JvmStatic
    fun promptSetLevel(player: Player, skill: Int) {
        val name = Skills.SKILL_NAME[skill]
        sendInputDialogue(player, true, "Enter new $name level (1-99):") { value ->
            val level = (value as? Int) ?: value.toString().toIntOrNull()
            if (level == null || level !in 1..99) {
                sendMessage(player, "Level must be between 1 and 99.")
                return@sendInputDialogue
            }
            player.skills.setStaticLevel(skill, level) // also sets the experience for that level
            player.skills.setLevel(skill, level)
            player.skills.updateCombatLevel()
            player.appearance.sync()
            sendMessage(player, "$name set to level $level (${player.skills.getExperience(skill).toInt()} xp).")
        }
    }
}
