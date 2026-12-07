package rts

import core.cache.def.impl.ItemDefinition
import core.game.container.impl.BankContainer
import core.game.node.item.Item
import core.game.system.config.ItemConfigParser

/**
 * Bank rules for the RTS fork.
 *
 * The bank holds [SIZE] slots instead of 496, so every item in the game fits on one page. The
 * size must match `RtsBank.SIZE` in the RTS client, which patches the bank inventory size and the
 * bank scripts to the same number.
 *
 * A bank tab can hold at most [TAB_LIMIT] items, because the client stores each tab's size in a
 * 10-bit varbit. Anything past that stays in the main tab.
 */
object RtsBank {
    const val SIZE = 10000

    /** Largest item count one bank tab can show (10-bit varbits 4885-4892). */
    const val TAB_LIMIT = 1023

    /** Bank tabs in display order; the client has varbits for 8 tabs. */
    enum class Category(val label: String) {
        WEAPONS("Weapons"),
        ARMOUR("Armour"),
        ACCESSORIES("Shields, capes, jewellery, gloves and boots"),
        RUNES_AMMO("Runes and ammo"),
        POTIONS("Potions"),
        FOOD("Food"),
        TOOLS("Tools"),
        RESOURCES("Skilling resources"),
    }

    /** Whole-word tool names, so "warhammer" or "hammerstone seed" are not tools. */
    private val TOOL_NAMES = Regex(
        "\\b(" + listOf(
            "hatchet", "pickaxe", "hammer", "chisel", "knife", "tinderbox", "needle", "saw",
            "harpoon", "fishing rod", "fly fishing rod", "fishing net", "small fishing net", "big fishing net",
            "lobster pot", "fishing bait", "shears", "spade", "rake", "seed dibber", "secateurs", "trowel",
            "watering can", "pestle and mortar", "glassblowing pipe", "mould", "rope", "bucket", "jug",
            "vial", "bird snare", "box trap", "butterfly net", "noose wand", "rabbit snare",
            "teasing stick", "magnifying glass", "crayfish cage", "barbarian rod", "lantern", "candle",
            "torch", "lamp", "toolkit",
        ).joinToString("|") + ")s?\\b"
    )

    /** Potions and other drinks with doses, such as "Attack potion(3)". */
    private val DOSES = Regex(".*\\(\\d\\)$")

    private val RESOURCE_WORDS = listOf(
        " ore", " bar", "logs", "grimy ", " seed", "uncut ", "raw ", " hide", "leather", "essence",
        "plank", "bones", " feather", "flax", "bow string", "unstrung", "unfinished", "clay",
        "coal", "wool", "ashes", " shards", "egg", "flour", " leaf", " root", "herb", "nest",
        "silk", "dragonstone", "sapphire", "emerald", "ruby", "diamond", "onyx", "opal", "jade",
        "topaz", "charm", "scale", "bark",
    )

    private val ARMOUR_SLOTS = setOf(0, 4, 7) // head, body, legs
    private val ACCESSORY_SLOTS = setOf(1, 2, 5, 9, 10, 12) // cape, neck, shield, hands, feet, ring

    /** The bank tab [itemId] belongs in, or null for the main tab. */
    @JvmStatic
    fun categorize(itemId: Int): Category? {
        val def = ItemDefinition.forId(itemId) ?: return null
        val name = def.name?.lowercase() ?: return null
        val slot = def.getConfiguration(ItemConfigParser.EQUIP_SLOT, -1)
        return when {
            // Pickaxes and hatchets can be wielded, other tools cannot (thrown knives are weapons).
            TOOL_NAMES.containsMatchIn(name) && (slot == -1 || name.contains("pickaxe") || name.contains("hatchet")) ->
                Category.TOOLS
            def.hasAction("drink") || (slot == -1 && DOSES.matches(name)) -> Category.POTIONS
            def.hasAction("eat") -> Category.FOOD
            slot == 13 || (name.endsWith(" rune") && def.isStackable) -> Category.RUNES_AMMO
            slot == 3 -> Category.WEAPONS
            slot in ARMOUR_SLOTS -> Category.ARMOUR
            slot in ACCESSORY_SLOTS -> Category.ACCESSORIES
            RESOURCE_WORDS.any { name.contains(it) } -> Category.RESOURCES
            else -> null
        }
    }

    /**
     * Replaces the bank's contents with [items], sorted into the category tabs. Tab order follows
     * [Category]; items without a tab, and items past a tab's [TAB_LIMIT], go in the main tab.
     * Items past the bank's capacity are dropped. Returns how many items were placed.
     */
    @JvmStatic
    fun fillSorted(bank: BankContainer, items: List<Item>): Int {
        val tabs = Category.values().associateWith { ArrayList<Item>() }
        val main = ArrayList<Item>()
        for (item in items) {
            val tab = categorize(item.id)?.let { tabs.getValue(it) }
            if (tab != null && tab.size < TAB_LIMIT) tab += item else main += item
        }

        if (bank.isOpen) bank.close()
        bank.clear(false)
        val start = bank.tabStartSlot
        start.fill(0)
        var slot = 0
        val capacity = bank.capacity()
        // Bank tab 0 is unused; tabs 1-8 come first in the container, then tab 9 (left empty) and
        // the main tab, which starts at tabStartSlot[10].
        for ((index, category) in Category.values().withIndex()) {
            start[index + 1] = slot
            for (item in tabs.getValue(category)) {
                if (slot >= capacity) break
                bank.replace(item, slot++, false)
            }
        }
        start[9] = slot
        start[10] = slot
        for (item in main) {
            if (slot >= capacity) break
            bank.replace(item, slot++, false)
        }
        bank.refresh()
        return slot
    }
}
