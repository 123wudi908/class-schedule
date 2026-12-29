package com.local.coursetable.preview

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit

data class Course(
    val name: String,
    val teacher: String,
    val room: String,
    val dayOfWeek: Int,
    val startSection: Int,
    val endSection: Int,
    val weeks: List<Int>,
    val campusId: String = "", val campus: String = "", val adjusted: Boolean = false,
    val classId: String = "", val personal: Boolean = false
)

data class SectionTime(val startSection: Int, val endSection: Int, val start: LocalTime, val end: LocalTime)
data class Upcoming(val course: Course, val at: LocalDateTime)
data class Entry(
    val index: Int,
    val course: Course,
    val startRow: Int,
    val endRow: Int,
    val conflict: Boolean,
    val ongoing: Boolean,
    val column: Int = 0,
    val columnCount: Int = 1
)

data class Timetable(
    val start: LocalDate?,
    val now: LocalDateTime,
    val sectionTimes: List<SectionTime>,
    val courses: List<Course>,
    val warnings: List<String>,
    val mondays: Map<Int, LocalDate> = emptyMap(),
    val official: Map<String, List<SectionTime>> = emptyMap(),
    val customStart: Boolean = false,
    val customTimes: List<SectionTime>? = null,
    val syncedAt: String = "",
    val syncNote: String = "",
    val changes: List<String> = emptyList(), val exams: List<Exam> = emptyList(),
    val examsUpdated: String = "", val changesAt: String = ""
) {
    val currentWeek: Int? get() = weekOf(now.toLocalDate())

    val lastWeek: Int get() = mondays.keys.maxOrNull()?.let { last ->
        maxOf(last, courses.maxOfOrNull { it.weeks.maxOrNull() ?: 0 } ?: 0)
    } ?: 30
    val campuses get() = courses.map { it.campusId }.distinct()
    private fun timesFor(id: String?): List<SectionTime> {
        customTimes?.let { return it }
        official[id]?.let { return it }
        // Preserve nonstandard grid data from imported timetables.
        if (official.isEmpty() && sectionTimes != fallbackTimes &&
            sectionTimes != offlineTimes(courses.firstOrNull()?.campusId).gridRows()) return sectionTimes
        return offlineTimes(id)
    }
    val primaryTimes get() = timesFor(courses.firstOrNull()?.campusId).let {
        if (customTimes == null && it == fallbackTimes) it.individualPeriods() else it
    }
    val calendarWarning: String? get() = when {
        courses.isEmpty() -> null
        start == null -> "未设置开学日，课程提醒和日历同步暂停"
        !customStart && mondays.isNotEmpty() -> courses.flatMap { it.weeks }.distinct().sorted()
            .filterNot { it in mondays }.takeIf { it.isNotEmpty() }
            ?.let { "第${weekText(it)}缺少校历，暂不提醒或写入日历" }
        else -> null
    }
    val timingWarning: String? get() = when {
        customTimes != null -> null
        campuses.any { it !in official && it != "3" } -> "部分作息按默认时段估算，请核对上课时间"
        "3" in campuses && "3" !in official -> "五象校区暂用历史作息，请联网刷新核对"
        else -> null
    }
    val canRestore get() = (customStart && mondays.isNotEmpty()) ||
        (customTimes != null && campuses.isNotEmpty() && campuses.all { it in official })
    fun slots(course: Course): List<SectionTime> {
        val selected = timesFor(course.campusId).filter {
            it.endSection >= course.startSection && it.startSection <= course.endSection
        }
        if (selected.none { it.startSection < course.startSection || it.endSection > course.endSection }) return selected
        return selected.individualPeriods().filter { it.endSection >= course.startSection && it.startSection <= course.endSection }
    }
    fun weekOf(date: LocalDate): Int? {
        if (mondays.isNotEmpty() && !customStart) return mondays.entries.firstOrNull {
            date >= it.value && date < it.value.plusDays(7)
        }?.key
        if (start == null || date < start) return null
        return ((ChronoUnit.DAYS.between(start, date) / 7).toInt() + 1).takeIf { it <= lastWeek }
    }

    fun date(week: Int, dayOfWeek: Int): LocalDate? =
        if (!customStart && mondays.isNotEmpty()) mondays[week]?.plusDays(dayOfWeek - 1L)
        else start?.plusWeeks(week - 1L)?.plusDays(dayOfWeek - 1L)

    private fun row(section: Int) = sectionTimes.indexOfFirst { section in it.startSection..it.endSection }
        .also { require(it >= 0) { "节次超出作息范围" } }

    fun nextCourse(): Upcoming? {
        if (start == null) return null
        var best: Upcoming? = null
        for (course in courses) {
            val time = slots(course).first().start
            for (week in course.weeks) {
                val at = date(week, course.dayOfWeek)?.atTime(time) ?: continue
                if (at > now && (best == null || at < best.at)) best = Upcoming(course, at)
            }
        }
        return best
    }

    fun entries(week: Int): List<Entry> {
        val time = now.toLocalTime()
        return courses.withIndex().filter { week in it.value.weeks }
            .groupBy { it.value.dayOfWeek }.flatMap { (day, classes) ->
                val today = date(week, day) == now.toLocalDate()
                val entries = classes.map { (index, course) ->
                    val first = row(course.startSection)
                    val last = row(course.endSection)
                    val conflict = classes.any { (otherIndex, other) ->
                        index != otherIndex && course.startSection <= other.endSection &&
                            course.endSection >= other.startSection
                    }
                    val ongoing = today && slots(course).any { block ->
                        time >= block.start && time < block.end
                    }
                    Entry(index, course, first, last, conflict, ongoing)
                }
                assignColumns(entries)
            }.sortedBy { it.index }
    }
}

// Display rows can overlap even when the actual sections are disjoint.
private fun assignColumns(entries: List<Entry>): List<Entry> = buildList {
    val ends = mutableListOf<Int>()
    val group = mutableListOf<Entry>()
    fun flush() {
        for (entry in group) add(entry.copy(columnCount = ends.size))
        group.clear()
        ends.clear()
    }
    for (entry in entries.sortedWith(compareBy<Entry> { it.startRow }.thenByDescending { it.endRow })) {
        if (ends.all { it < entry.startRow }) flush()
        val available = ends.indexOfFirst { it < entry.startRow }
        val column = if (available < 0) ends.size else available
        if (available < 0) ends.add(entry.endRow) else ends[column] = entry.endRow
        group.add(entry.copy(column = column))
    }
    flush()
}
