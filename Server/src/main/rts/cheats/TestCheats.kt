package rts.cheats

import core.api.sendInputDialogue
import core.api.sendMessage
import core.cache.Cache
import core.cache.def.impl.ItemDefinition
import core.game.node.entity.player.Player
import core.game.node.entity.skill.Skills
import core.game.node.item.Item

/**
 * Testing cheats for the RTS fork.
 *
 * - `::bank` fills your bank with every item at a practically unlimited amount (2,147,483,647 each).
 *   The bank interface holds 496 slots, so the catalogue is split into pages and can be searched:
 *   `::bank` (page 1), `::bank 3` (page 3), `::bank rune` (every item whose name contains "rune").
 *   This replaces whatever was in your bank.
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
        val bankSize = player.bank.capacity()
        val query = args.drop(1).joinToString(" ").trim()
        val page = if (query.isEmpty()) 1 else query.toIntOrNull()
        val ids: List<Int>
        val label: String
        if (page != null) {
            val pages = (browseCatalogue.size + bankSize - 1) / bankSize
            val p = page.coerceIn(1, pages)
            ids = browseCatalogue.drop((p - 1) * bankSize).take(bankSize)
            label = "page $p of $pages (::bank <page> or ::bank <name> to search)"
        } else {
            val matches = allItems().filter { ItemDefinition.forId(it).name.contains(query, ignoreCase = true) }
            ids = matches.take(bankSize)
            label = "${matches.size} items matching \"$query\"" + if (matches.size > bankSize) ", showing the first $bankSize" else ""
        }
        fill(player, ids)
        sendMessage(player, "Bank: $label.")
    }

    private fun fill(player: Player, ids: List<Int>) {
        val bank = player.bank
        if (bank.isOpen) bank.close()
        bank.clear()
        bank.tabStartSlot.fill(0)
        for (id in ids) {
            bank.add(Item(id, AMOUNT), false)
        }
        bank.update()
        bank.open()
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
