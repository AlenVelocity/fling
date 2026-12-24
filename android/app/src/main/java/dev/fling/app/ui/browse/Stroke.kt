package dev.fling.app.ui.browse

import dev.fling.app.library.Recent

/**
 * A finger drawing over [tiles], from the one with the key [first] on. The
 * phone may be read again under it: a place in the list would then be another
 * photo, and its key is still the same one.
 */
internal class Stroke(private val tiles: List<Recent>, private val first: String) {
    private val places = HashMap<String, Int>(tiles.size * 2).apply { tiles.forEachIndexed { at, one -> put(one.key, at) } }

    /** All that it has gone over, in that order, once it is at [last]. Null when one of the two is not there. */
    fun upTo(last: String): List<Recent>? {
        val from = places[first] ?: return null
        val to = places[last] ?: return null
        return if (to >= from) tiles.subList(from, to + 1) else tiles.subList(to, from + 1).asReversed()
    }

    /** Something came or went. What is under the finger is not what it was going for. */
    fun isOver(now: List<Recent>): Boolean =
        now !== tiles && (now.size != tiles.size || now.indices.any { now[it].key != tiles[it].key })
}
