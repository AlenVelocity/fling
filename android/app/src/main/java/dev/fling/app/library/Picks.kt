package dev.fling.app.library

/**
 * What is picked, in the order it was picked. A pocket that is taken whole is
 * one thing, however much is in it, and can have some of it left out.
 *
 * It changes only by being replaced, so the screen can hold it as a value and
 * a run that is being drawn can always start again from where it began.
 */
data class Picks(val list: List<Pick> = emptyList()) {

    sealed interface Pick {
        val key: String
        val count: Int
        val size: Long
    }

    data class One(val item: Item) : Pick {
        override val key: String get() = item.key
        override val count: Int get() = 1
        override val size: Long get() = item.size.coerceAtLeast(0)
    }

    /** All of [place], but for the items whose keys are in [without]. */
    data class Whole(val place: Place, val without: Set<String> = emptySet()) : Pick {
        override val key: String get() = place.key
        override val count: Int get() = place.count - without.size
        override val size: Long by lazy {
            if (without.isEmpty()) place.size
            else place.everything().filter { it.key !in without }.sumOf { it.size.coerceAtLeast(0) }
        }
    }

    val isEmpty: Boolean get() = list.isEmpty()

    /** "5 things, 915 MB": a whole folder is one of the five. */
    val things: Int get() = list.size
    val size: Long get() = list.sumOf { it.size }

    /** The number it wears, from 1. 0 when it was not picked by itself. */
    fun number(item: Item): Int = list.indexOfFirst { it is One && it.item.key == item.key } + 1
    fun number(place: Place): Int = list.indexOfFirst { it is Whole && it.place.key == place.key } + 1

    fun whole(place: Place): Whole? = list.firstNotNullOfOrNull { pick -> (pick as? Whole)?.takeIf { it.place.key == place.key } }

    /** Whether it would be thrown: by itself, or in a pocket that is taken. */
    fun has(item: Item): Boolean = list.any {
        when (it) {
            is One -> it.item.key == item.key
            is Whole -> it.place.holds(item) && item.key !in it.without
        }
    }

    /** Whether all of it would be thrown, by itself or in a bigger pocket. */
    fun has(place: Place): Boolean {
        if (place.count == 0) return whole(place) != null
        val outer = around(place) ?: return whole(place) != null
        return outer.without.isEmpty() || place.everything().none { it.key in outer.without }
    }

    /** How many things in [place] are picked, for its ring. All of them once it is taken. */
    fun within(place: Place): Int {
        whole(place)?.let { return it.count }
        if (list.isEmpty()) return 0
        around(place)?.let { outer ->
            return if (outer.without.isEmpty()) place.count else place.count - place.everything().count { it.key in outer.without }
        }
        return list.sumOf { pick ->
            when (pick) {
                is One -> if (place.holds(pick.item)) 1 else 0
                is Whole -> if (place.holds(pick.place)) pick.count else 0
            }
        }
    }

    /** The taken pocket [place] is somewhere inside of. */
    private fun around(place: Place): Whole? =
        list.firstNotNullOfOrNull { pick -> (pick as? Whole)?.takeIf { it.place.key != place.key && it.place.holds(place) } }

    /** A tap on a photo or a file. In a pocket taken whole it is left out, or let back in. */
    fun toggle(item: Item): Picks {
        if (number(item) > 0) return Picks(list.filterNot { it is One && it.item.key == item.key })
        val outer = list.firstNotNullOfOrNull { pick -> (pick as? Whole)?.takeIf { it.place.holds(item) } }
            ?: return Picks(list + One(item))
        return leave(outer, setOf(item.key), out = item.key !in outer.without)
    }

    /** The ring, a long press, or "take all 214". */
    fun toggle(place: Place): Picks {
        if (whole(place) != null) return Picks(list.filterNot { it is Whole && it.place.key == place.key })
        if (place.kind.isPage || place.count == 0) return this
        val outer = around(place) ?: return Picks(list.filterNot { isInside(it, place) } + Whole(place))
        return leave(outer, place.everything().mapTo(HashSet()) { it.key }, out = has(place))
    }

    private fun isInside(pick: Pick, place: Place) = when (pick) {
        is One -> place.holds(pick.item)
        is Whole -> place.holds(pick.place)
    }

    /** With all of it left out a pocket is no longer picked. */
    private fun leave(from: Whole, keys: Set<String>, out: Boolean): Picks {
        val without = if (out) from.without + keys else from.without - keys
        return Picks(list.mapNotNull { if (it !== from) it else from.copy(without = without).takeIf { left -> left.count > 0 } })
    }

    /**
     * A finger drawn over [items] from [from] to [to], starting at these
     * picks. All of them go the way the first one went. Drawing back lets go
     * again, since each step starts from the same picks.
     */
    fun run(items: List<Item>, from: Int, to: Int): Picks {
        val first = items.getOrNull(from) ?: return this
        val on = !has(first)
        val last = to.coerceIn(items.indices)
        // All in one go: a run can be thousands long, and is worked out again at every step.
        val ones = list.mapNotNullTo(HashSet()) { (it as? One)?.key }
        val pockets = list.filterIsInstance<Whole>()
        val without = HashMap<String, HashSet<String>>()
        val more = LinkedHashMap<String, Item>()
        val less = HashSet<String>()
        for (i in if (last < from) from downTo last else from..last) {
            val item = items[i]
            if (has(item, ones, pockets) == on) continue
            val outer = pockets.firstOrNull { it.place.holds(item) }
            when {
                item.key in ones -> less += item.key
                outer != null -> without.getOrPut(outer.key) { HashSet(outer.without) }.let { if (on) it -= item.key else it += item.key }
                else -> more[item.key] = item
            }
        }
        return Picks(
            list.mapNotNull { pick ->
                when (pick) {
                    is One -> pick.takeIf { it.key !in less }
                    is Whole -> without[pick.key]?.let { pick.copy(without = it) }?.takeIf { it.count > 0 } ?: pick.takeIf { it.key !in without }
                }
            } + more.values.map(::One),
        )
    }

    private fun has(item: Item, ones: Set<String>, pockets: List<Whole>) =
        item.key in ones || pockets.any { it.place.holds(item) && item.key !in it.without }

    /**
     * The phone was read again and has [pages] now. What is gone is let go,
     * and a pocket that was taken whole has in it what is in it now. [also]
     * are things that are in none of the pages.
     */
    fun refreshed(pages: List<Place>, also: List<Item> = emptyList()): Picks {
        if (list.isEmpty()) return this
        val items = also.associateByTo(HashMap()) { it.key }
        val places = HashMap<String, Place>()
        for (page in pages) for (place in page.places()) {
            places[place.key] = place
            for (item in place.items) items[item.key] = item
        }
        return Picks(
            list.mapNotNull { pick ->
                when (pick) {
                    is One -> items[pick.item.key]?.let(::One)
                    is Whole -> places[pick.place.key]?.let { place ->
                        val without = if (pick.without.isEmpty()) emptySet() else place.everything().map { it.key }.filterTo(HashSet()) { it in pick.without }
                        Whole(place, without).takeIf { it.count > 0 }
                    }
                }
            },
        )
    }
}
