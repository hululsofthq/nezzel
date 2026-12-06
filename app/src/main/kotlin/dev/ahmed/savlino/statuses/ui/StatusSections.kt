package dev.ahmed.savlino.statuses.ui

import dev.ahmed.savlino.statuses.StatusItem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * When a section's statuses arrived: a run of today's hours ([from] until [until], whole hours, [until] up to 24), one
 * earlier day, or no time on the file. Time only, never a person.
 */
sealed interface SectionTime {
    data class TodayHours(val from: Int, val until: Int) : SectionTime
    data class Day(val date: LocalDate, val yesterday: Boolean) : SectionTime
    data object Unknown : SectionTime
}

data class StatusSection(val key: String, val time: SectionTime, val items: List<StatusItem>)

/** A block of today's hours closes once it holds this many statuses... */
private const val BLOCK_ITEMS = 9
/** ...or spans this many hours. */
private const val BLOCK_HOURS = 3
/** An hour busier than this keeps a section of its own. */
private const val BUSY_HOUR = 30

/**
 * Splits [items] (newest first, unknown times last) into sections in the phone's time zone: today in blocks of
 * neighbouring hours, older by day. A time ahead of the phone's clock counts as today. Order inside a section is kept.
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
                day.isAfter(today) -> SectionTime.TodayHours(23, 24)
                day == today -> SectionTime.TodayHours(at.hour, at.hour + 1)
                else -> SectionTime.Day(day, day == today.minusDays(1))
            }
        } ?: SectionTime.Unknown
        val itemKey = when (itemTime) {
            is SectionTime.TodayHours -> "h${itemTime.from}"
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
    val hours = sections.groupBy { it.key }.map { (k, same) -> StatusSection(k, same.first().time, same.flatMap { it.items }) }
    return mergeHours(hours)
}

/**
 * Joins neighbouring hours of today (newest first) so a header stands over a screenful, not a handful: a block grows
 * until it holds [BLOCK_ITEMS] statuses or spans [BLOCK_HOURS] hours. A busy hour (over [BUSY_HOUR]) stands alone.
 */
private fun mergeHours(sections: List<StatusSection>): List<StatusSection> {
    val merged = ArrayList<StatusSection>()
    for (section in sections) {
        val time = section.time as? SectionTime.TodayHours
        val last = merged.lastOrNull()
        val open = last?.time as? SectionTime.TodayHours
        if (time != null && open != null && last.items.size < BLOCK_ITEMS &&
            section.items.size <= BUSY_HOUR && (open.until - time.from) in 1..BLOCK_HOURS) {
            val span = SectionTime.TodayHours(time.from, open.until)
            merged[merged.lastIndex] = StatusSection("h${span.from}-${span.until}", span, last.items + section.items)
        } else merged += section
    }
    return merged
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
    /** [section] is null in a flat grid (sorted by length or size, where time sections mean nothing). */
    data class Status(val item: StatusItem, val section: StatusSection?) : GridEntry { override val key get() = item.uri.toString() }
}

/** A flat grid's rows: statuses only, no headers and no seen-before line. */
fun flatEntries(items: List<StatusItem>): List<GridEntry> = items.map { GridEntry.Status(it, null) }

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

/**
 * The fast scroller's one mapping between the thumb (0 at the top, 1 at the bottom) and the grid's first visible row:
 * dragging uses [fastScrollIndex], the thumb follows [fastScrollFraction], so letting go never makes it jump.
 */
fun fastScrollIndex(fraction: Float, total: Int, visible: Int): Int {
    val scrollable = total - visible
    if (scrollable <= 0) return 0
    // The thumb at the bottom is the last row, so it always reaches the end whatever the headers do to [visible].
    if (fraction >= 1f) return total - 1
    return Math.round(fraction.coerceIn(0f, 1f) * scrollable).coerceIn(0, scrollable)
}

fun fastScrollFraction(firstVisible: Int, total: Int, visible: Int): Float {
    val scrollable = total - visible
    return if (scrollable <= 0) 0f else (firstVisible.toFloat() / scrollable).coerceIn(0f, 1f)
}

/** The section a grid row belongs to, for the fast scroller's bubble: a line takes the section under it. */
fun entrySection(entries: List<GridEntry>, index: Int): StatusSection? {
    for (i in index.coerceAtLeast(0) until entries.size) when (val entry = entries[i]) {
        is GridEntry.Status -> return entry.section
        is GridEntry.Header -> return entry.section
        GridEntry.SeenBefore -> continue
    }
    return null
}
