package com.local.coursetable.preview

import java.time.LocalDate
import java.time.LocalDateTime

internal data class Lesson(val index: Int, val week: Int, val course: Course,
    val date: LocalDate, val slots: List<SectionTime>) {
    val begin = date.atTime(slots.first().start)
    val end = date.atTime(slots.last().end)
    val room = course.room.ifBlank { "地点待定" }
    val range = "${begin.toLocalTime()}–${end.toLocalTime()}"
    val key = "$date/$index/${course.hashCode()}"
    fun boundary(now: LocalDateTime) = slots.asSequence()
        .flatMap { sequenceOf(date.atTime(it.start), date.atTime(it.end)) }.firstOrNull { it > now }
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
    val active = today.firstOrNull { item -> item.slots.any { now.toLocalTime() >= it.start && now.toLocalTime() < it.end } }
    val focus = active ?: today.filter { it.end > now }.minByOrNull { it.boundary(now)!! }
    val label = when {
        active != null -> "进行中"
        focus == null -> status().content
        focus.begin <= now -> "课间休息"
        else -> "下一节"
    }
    val boundary = today.mapNotNull { it.boundary(now) }.minOrNull()
    if (lead <= 0) return LessonPlan(today, focus, label, boundary, emptyList(), null)
    // One alert per contiguous course, even when its periods have short breaks.
    val due = (today + lessons(day.plusDays(1))).filter {
        it.begin > now && it.begin.minusMinutes(lead.toLong()) <= now
    }
    val next = copy(now = now.plusMinutes(lead.toLong())).nextCourse()?.at?.minusMinutes(lead.toLong())
    return LessonPlan(today, focus, label, boundary, due, next)
}
