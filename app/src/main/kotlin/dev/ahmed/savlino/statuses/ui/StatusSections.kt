package dev.ahmed.savlino.statuses.ui

import dev.ahmed.savlino.statuses.StatusItem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** When a section's statuses arrived: one hour of today, one earlier day, or no time on the file. Time only, never a person. */
sealed interface SectionTime {
    data class TodayHour(val hour: Int) : SectionTime
    data class Day(val date: LocalDate, val yesterday: Boolean) : SectionTime
    data object Unknown : SectionTime
}

data class StatusSection(val key: String, val time: SectionTime, val items: List<StatusItem>)

/**
 * Splits [items] (newest first, unknown times last) into sections in the phone's time zone: today by the hour, older
 * by day. A time ahead of the phone's clock counts as today. Order inside a section is kept.
 */
fun statusSections(items: List<StatusItem>, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<StatusSection> {
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val sections = ArrayList<StatusSection>()
    var key: String? = null
    var time: SectionTime = SectionTime.Unknown
    var bucket = ArrayList<StatusItem>()
    for (item in items) {
        val itemTime = item.lastModifiedMillis?.let { millis ->
            val at = Instant.ofEpochMilli(millis).atZone(zone)
            val day = at.toLocalDate()
            when {
                // A time ahead of the phone's clock joins today's last hour rather than a day that hasn't come.
                day.isAfter(today) -> SectionTime.TodayHour(23)
                day == today -> SectionTime.TodayHour(at.hour)
                else -> SectionTime.Day(day, day == today.minusDays(1))
            }
        } ?: SectionTime.Unknown
        val itemKey = when (itemTime) {
            is SectionTime.TodayHour -> "h${itemTime.hour}"
            is SectionTime.Day -> "d${itemTime.date}"
            SectionTime.Unknown -> "unknown"
        }
        if (itemKey != key) {
            key?.let { sections += StatusSection(it, time, bucket) }
            key = itemKey; time = itemTime; bucket = ArrayList()
        }
        bucket += item
    }
    key?.let { sections += StatusSection(it, time, bucket) }
    // Statuses come sorted, so a key only repeats when the clock moved under them: merge rather than show it twice.
    return sections.groupBy { it.key }.map { (k, same) -> StatusSection(k, same.first().time, same.flatMap { it.items }) }
}

/** Index of the first status at or under the [mark] (seen on an earlier visit), only when new ones sit above it; else null. */
fun newBoundary(items: List<StatusItem>, mark: Long?): Int? {
    if (mark == null) return null
    val first = items.indexOfFirst { (it.lastModifiedMillis ?: Long.MIN_VALUE) <= mark }
    return first.takeIf { it > 0 }
}

/** One row of the grid: a section header, the line under the new statuses, or a status. */
sealed interface GridEntry {
    val key: String
    data class Header(val section: StatusSection) : GridEntry { override val key get() = "section:${section.key}" }
    data object SeenBefore : GridEntry { override val key get() = "seen-before" }
    data class Status(val item: StatusItem, val section: StatusSection) : GridEntry { override val key get() = item.uri.toString() }
}

/** The grid's rows in order: each section under its header, with the seen-before line where the new statuses end. */
fun gridEntries(sections: List<StatusSection>, mark: Long?): List<GridEntry> {
    val boundary = newBoundary(sections.flatMap { it.items }, mark)
    val entries = ArrayList<GridEntry>()
    var index = 0
    for (section in sections) {
        // A section that starts exactly where the new ones end gets the line above its header.
        if (index == boundary) entries += GridEntry.SeenBefore
        entries += GridEntry.Header(section)
        for (item in section.items) {
            if (index == boundary && item !== section.items.first()) entries += GridEntry.SeenBefore
            entries += GridEntry.Status(item, section)
            index++
        }
    }
    return entries
}

/** The newest known time among [items], for the seen mark. */
fun newestTime(items: List<StatusItem>): Long? = items.mapNotNull { it.lastModifiedMillis }.maxOrNull()
