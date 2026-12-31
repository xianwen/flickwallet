package app.flickwallet.model

import app.flickwallet.R
import androidx.compose.runtime.Immutable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import app.flickwallet.data.format.HomeFormat

@Immutable
sealed interface ActivityItem {
    val key: Any

    data class Header(override val key: String, val label: String, val said: String? = null) : ActivityItem

    data class Tx(val row: RowUi) : ActivityItem {
        override val key: Any get() = row.id
    }

    data class HiddenLine(override val key: String, val rows: List<RowUi>, val ranged: Boolean) : ActivityItem {
        val count: Int get() = rows.size
    }
}

@Immutable
data class ActivityList(val rows: List<RowUi>, val hidden: List<RowUi>, val items: List<ActivityItem>) {
    val isEmpty: Boolean get() = rows.isEmpty() && hidden.isEmpty()

    companion object {
        val EMPTY = ActivityList(emptyList(), emptyList(), emptyList())
    }
}

object ActivityItems {
    val LIKELY_SPAM: String get() = AppText(R.string.activity_likely_spam)

    fun label(count: Int) = if (count == 1) AppText(R.string.activity_hidden_one) else AppText(R.string.activity_hidden_count, count)
    fun said(count: Int) = if (count == 1) AppText(R.string.activity_hidden_one_said) else AppText(R.string.activity_hidden_many_said, count)

    fun hiddenRow(r: RowUi, spam: Boolean = true): RowUi =
        if (!spam) r else r.copy(who = LIKELY_SPAM, whoSaid = LIKELY_SPAM, address = null, ownName = null, received = false, spam = true)

    private val MONTH = DateTimeFormatter.ofPattern("MMM")
    private val MONTH_FULL = DateTimeFormatter.ofPattern("MMMM")

    private fun date(ms: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

    fun range(old: LocalDate, new: LocalDate, today: LocalDate, full: Boolean = false): String {
        val m = if (full) MONTH_FULL else MONTH
        fun year(d: LocalDate) = if (d.year != today.year) " ${d.year}" else ""
        fun day(d: LocalDate) = "${d.dayOfMonth} ${d.format(m)}${year(d)}"
        return if (old.year == new.year && old.month == new.month) AppText(R.string.date_range, old.dayOfMonth.toString(), day(new)) else AppText(R.string.date_range, day(old), day(new))
    }

    fun build(rows: List<RowUi>, hidden: List<RowUi>, now: Long, zone: ZoneId = ZoneId.systemDefault(), search: Boolean = false): List<ActivityItem> {
        if (search) return grouped(merge(rows, hidden))
        if (hidden.isEmpty()) return grouped(rows)
        val today = date(now, zone)
        val out = ArrayList<ActivityItem>()
        val pending = rows.takeWhile { it.group == RowUi.PENDING }
        out += grouped(pending)
        val days = ArrayList<Triple<LocalDate, String, List<RowUi>>>()
        for (r in rows.drop(pending.size)) {
            val last = days.lastOrNull()
            if (last != null && last.second == r.group) days[days.size - 1] = last.copy(third = last.third + r)
            else days += Triple((r.groupMs ?: r.atMs)?.let { date(it, zone) } ?: today, r.group, listOf(r))
        }
        val hiddenByDay = hidden.groupBy { r -> r.atMs?.let { date(it, zone) } ?: today }
        val shownDays = days.groupBy { it.first }
        val all = (shownDays.keys + hiddenByDay.keys).sortedDescending()
        var run = ArrayList<LocalDate>()
        fun closeRun() {
            if (run.isEmpty()) return
            val newest = run.first()
            val lineRows = run.flatMap { hiddenByDay.getValue(it) }
            val ranged = run.size > 1
            val label = if (ranged) range(run.last(), newest, today) else HomeFormat.group(newest.atStartOfDay(zone).toInstant().toEpochMilli(), now, zone)
            out += ActivityItem.Header("g:$label:h:$newest", label, if (ranged) range(run.last(), newest, today, full = true) else null)
            out += ActivityItem.HiddenLine("h:$newest", if (ranged) lineRows.map { it.copy(time = dayLabel(it, zone, today)) } else lineRows, ranged)
            run = ArrayList()
        }
        for (d in all) {
            val shown = shownDays[d]
            if (shown == null) {
                run += d
                continue
            }
            closeRun()
            shown.forEach { out += grouped(it.third) }
            hiddenByDay[d]?.let { out += ActivityItem.HiddenLine("h:$d", it, false) }
        }
        closeRun()
        return out
    }

    private fun dayLabel(r: RowUi, zone: ZoneId, today: LocalDate): String {
        val d = r.atMs?.let { date(it, zone) } ?: today
        return "${d.dayOfMonth} ${d.format(MONTH)}" + if (d.year != today.year) " ${d.year}" else ""
    }

    private fun grouped(rows: List<RowUi>): List<ActivityItem> {
        val out = ArrayList<ActivityItem>(rows.size + 8)
        rows.forEachIndexed { i, r ->
            if (i == 0 || rows[i - 1].group != r.group) out += ActivityItem.Header("g:${r.group}:${r.id}", r.group)
            out += ActivityItem.Tx(r)
        }
        return out
    }

    private fun merge(rows: List<RowUi>, hidden: List<RowUi>): List<RowUi> {
        if (hidden.isEmpty()) return rows
        val out = ArrayList<RowUi>(rows.size + hidden.size)
        var h = 0
        for (r in rows) {
            if (r.group != RowUi.PENDING) {
                val at = r.atMs ?: Long.MIN_VALUE
                while (h < hidden.size && (hidden[h].atMs ?: Long.MAX_VALUE) > at) out += hidden[h++]
            }
            out += r
        }
        while (h < hidden.size) out += hidden[h++]
        return out
    }

    fun flatten(items: List<ActivityItem>, expanded: Set<String>): List<ActivityItem> {
        if (expanded.isEmpty() || items.none { it is ActivityItem.HiddenLine && it.key in expanded }) return items
        val out = ArrayList<ActivityItem>(items.size + 16)
        for (it in items) {
            out += it
            if (it is ActivityItem.HiddenLine && it.key in expanded) it.rows.mapTo(out) { r -> ActivityItem.Tx(r) }
        }
        return out
    }

    fun filtered(rows: List<RowUi>, hidden: List<RowUi>, filter: ActivityFilter, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<ActivityItem> {
        if (filter.searching) {
            val q = ActivityFilters.normalize(filter.query)
            if (q.isEmpty()) return build(rows, hidden, now, zone)
            return build(ActivityFilters.apply(rows, filter, now, zone), hidden.filter { ActivityFilters.matchesHidden(it, q) }, now, zone, search = true)
        }
        return build(ActivityFilters.apply(rows, filter, now, zone), ActivityFilters.apply(hidden, filter, now, zone), now, zone)
    }
}
