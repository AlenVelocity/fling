package dev.fling.app.library

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** "Today", "Yesterday", "Tuesday", "12 December", "12 December 2024". */
fun dayTitle(day: LocalDate, today: LocalDate, locale: Locale = Locale.getDefault()): String {
    val ago = ChronoUnit.DAYS.between(day, today)
    val pattern = when {
        ago == 0L -> return "Today"
        ago == 1L -> return "Yesterday"
        // A week ago has the same name as today, so names stop at six days.
        ago in 2..6 -> "EEEE"
        day.year == today.year -> "d MMMM"
        else -> "d MMMM yyyy"
    }
    return DateTimeFormatter.ofPattern(pattern, locale).format(day)
}

/** Newest first, with a heading above each day. */
fun byDay(
    prints: List<Item>,
    today: LocalDate = LocalDate.now(),
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): List<Shelf.Row> {
    val rows = ArrayList<Shelf.Row>(prints.size + 64)
    var last: LocalDate? = null
    for (print in newestFirst(prints)) {
        val day = Instant.ofEpochMilli(print.time).atZone(zone).toLocalDate()
        if (day != last) rows += Shelf.Day(dayTitle(day, today, locale), "day $day")
        last = day
        rows += Shelf.Cell(print)
    }
    return rows
}

/** Newest first in one run, for files. */
fun inOneRun(prints: List<Item>): List<Shelf.Row> = newestFirst(prints).map { Shelf.Cell(it) }

// The name settles a tie, so a burst of photos never changes places.
internal fun newestFirst(prints: List<Item>) =
    prints.distinctBy { it.key }.sortedWith(compareByDescending<Item> { it.time }.thenByDescending { it.name })

/** "0:07", "12:40", "1:02:05". */
fun clockLength(ms: Long): String {
    val seconds = (ms + 500) / 1000
    val h = seconds / 3600
    val m = seconds / 60 % 60
    val s = (seconds % 60).toString().padStart(2, '0')
    return if (h > 0) "$h:${m.toString().padStart(2, '0')}:$s" else "$m:$s"
}

/** What is printed huge on a file: "PDF". "FILE" when its name does not say. */
fun extensionOf(name: String): String {
    val end = name.substringAfterLast('.', "")
    val usable = end.length in 1..5 && end.all { it.isLetterOrDigit() } && name.length > end.length + 1
    return if (usable) end.uppercase(Locale.ROOT) else "File"
}

/** What TalkBack reads for a print, without whether it is picked. */
fun spoken(print: Item, sizeText: String, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
    val taken = DateTimeFormatter.ofPattern("d MMMM yyyy, HH:mm", locale).format(Instant.ofEpochMilli(print.time).atZone(zone))
    return when (print.tab) {
        Tab.Photos -> "Photo, $taken"
        Tab.Videos -> "Video, ${clockLength(print.length)} long, $taken"
        Tab.Files -> listOf("File", print.name, sizeText).filter { it.isNotEmpty() }.joinToString(", ")
    }
}
