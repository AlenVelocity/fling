package dev.fling.app.ui

import dev.fling.app.Standing

/** How a throw arrives on the computer's screen. The ids are PROTOCOL.md's. */
enum class Landing(val id: String, val title: String) {
    Silk("silk", "Silk"),
    Flock("flock", "Flock"),
    Glass("glass", "Glass"),
    Slam("slam", "Slam"),
    Surface("surface", "Surface");

    companion object {
        fun of(id: String?): Landing? = entries.firstOrNull { it.id == id }
    }
}

/** What is said under a computer's name. */
val Standing.note: String
    get() = when (this) {
        Standing.Ready -> "Ready"
        Standing.Asleep -> "Asleep"
        Standing.Looking -> "Looking"
        Standing.Unpaired -> "Pair"
        Standing.Outdated -> "Update"
    }
