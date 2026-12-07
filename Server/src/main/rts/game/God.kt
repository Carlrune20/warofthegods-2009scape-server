package rts.game

/**
 * The gods a team can fight for. Saradomin and Zamorak are the first two; Bandos and Armadyl come later.
 *
 * [colour] is the team colour (RGB) used by the client for selection rings and name tags, and
 * [chatColour] the `<col=...>` hex used in chat messages.
 */
enum class God(val displayName: String, val colour: Int, val chatColour: String) {
    SARADOMIN("Saradomin", 0x3A6FE0, "3a6fe0"),
    ZAMORAK("Zamorak", 0xD02020, "d02020");

    companion object {
        fun parse(text: String): God? = values().firstOrNull { it.name.startsWith(text.uppercase()) }
    }
}
