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
    val primaryTimes get() = customTimes ?: official[courses.firstOrNull()?.campusId] ?: sectionTimes
    val canRestore get() = (customStart && mondays.isNotEmpty()) ||
        (customTimes != null && campuses.isNotEmpty() && campuses.all { it in official })
    fun slots(course: Course) = (customTimes ?: official[course.campusId]
        ?: if (official.isEmpty()) sectionTimes else fallbackTimes)
        .filter { it.endSection >= course.startSection && it.startSection <= course.endSection }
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
