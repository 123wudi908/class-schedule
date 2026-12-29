package com.local.coursetable.preview

import java.time.LocalDate
import java.time.LocalDateTime

internal data class Lesson(val index: Int, val week: Int, val course: Course,
    val date: LocalDate, val slots: List<SectionTime>) {
    val begin = date.atTime(slots.first().start)
    val end = date.atTime(slots.last().end)
    val room = course.room.ifBlank { "地点待定" }
    val range = "${begin.toLocalTime()}–${end.toLocalTime()}"
    val key = "$date/${course.hashCode()}"
    fun boundary(now: LocalDateTime) = slots.asSequence()
        .flatMap { sequenceOf(date.atTime(it.start), date.atTime(it.end)) }.firstOrNull { it > now }
}

internal fun Lesson.boundaryLabel(now: LocalDateTime): String? {
    if (date != now.toLocalDate()) return null
    val at = boundary(now)?.toLocalTime() ?: return null
    val action = if (slots.any { it.start == at }) "上课" else "下课"
    return "$at $action"
}

internal fun Lesson.pinnedCountdownMillis(snapshot: LocalDateTime, postedAt: Long): Long? {
    if (date != snapshot.toLocalDate()) return null
    val target = boundary(snapshot)?.epoch() ?: return null
    return (target - postedAt).takeIf { it > 0 }
}

internal fun Timetable.lessons(day: LocalDate): List<Lesson> {
    val week = weekOf(day) ?: return emptyList()
    return courses.mapIndexedNotNull { i, c ->
        if (week in c.weeks && c.dayOfWeek == day.dayOfWeek.value)
            Lesson(i, week, c, day, slots(c)) else null
    }.sortedBy { it.begin }
}

internal data class LessonPlan(val today: List<Lesson>, val focus: Lesson?,
    val label: String, val boundary: LocalDateTime?, val due: List<Lesson>,
    val nextReminder: LocalDateTime?)

internal fun Timetable.plan(lead: Int): LessonPlan {
    val day = now.toLocalDate()
    val today = lessons(day)
    val (status, focus) = dayStatus(today)
    val label = if (focus == null) status.content else status.label
    val boundary = today.mapNotNull { it.boundary(now) }.minOrNull()
    if (lead <= 0) return LessonPlan(today, focus, label, boundary, emptyList(), null)
    // One alert per contiguous course, even when its periods have short breaks.
    val due = (today + lessons(day.plusDays(1))).filter {
        it.begin > now && it.begin.minusMinutes(lead.toLong()) <= now
    }
    val next = copy(now = now.plusMinutes(lead.toLong())).nextCourse()?.at?.minusMinutes(lead.toLong())
    return LessonPlan(today, focus, label, boundary, due, next)
}

// Register independent wakeups. A delayed broadcast always rechecks the current database.
internal fun Timetable.reminderTimes(lead: Int, includeExams: Boolean): List<LocalDateTime> {
    val times = sortedSetOf<LocalDateTime>()
    if (lead > 0) for (course in courses) {
        val startTime = slots(course).first().start
        for (week in course.weeks) {
            val date = date(week, course.dayOfWeek) ?: continue
            val at = date.atTime(startTime).minusMinutes(lead.toLong())
            if (at > now) times.add(at)
        }
    }
    if (includeExams) exams.mapNotNull { it.at?.minusHours(1) }.filterTo(times) { it > now }
    return times.take(32)
}

internal fun Timetable.displayStatus(): Pair<CourseStatus, Lesson?> {
    val (status, focus) = dayStatus(lessons(now.toLocalDate()))
    if (focus != null) return status to focus
    val next = nextCourse() ?: return status to null
    val date = next.at.toLocalDate()
    val item = lessons(date).firstOrNull { it.course == next.course } ?: return status to null
    val label = if (date == now.toLocalDate().plusDays(1)) "明天首节" else date.shortDate() + " " + weekday(item.course.dayOfWeek)
    return CourseStatus(label, item.course.name + " · " + item.room, next.at.toLocalTime().toString()) to item
}
