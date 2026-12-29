package com.local.coursetable.preview

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class LessonPlanTest {
    @Test fun delayedNotificationCannotStartAnExpiredCountdown() {
        val lesson = table.lessons(day).first()
        val start = day.atTime(8,20).epoch()
        assertEquals(30_000L, lesson.pinnedCountdownMillis(table.now, start - 30_000))
        assertNull(lesson.pinnedCountdownMillis(table.now, start))
        assertNull(lesson.pinnedCountdownMillis(table.now, start + 120_000))
    }

    @Test fun pinnedTimerExpiresAtEachPeriodAndSkipsOtherDays() {
        val slots = listOf(SectionTime(1,1, LocalTime.of(8,20),LocalTime.of(9,0)),
            SectionTime(2,2, LocalTime.of(9,10),LocalTime.of(9,50)))
        val lesson = table.copy(customTimes=slots).lessons(day).first()
        fun remaining(at: java.time.LocalDateTime) = lesson.pinnedCountdownMillis(at, at.epoch())
        assertNull(remaining(day.minusDays(1).atTime(23,59)))
        assertEquals(2_400_000L, remaining(day.atTime(8,20)))
        assertEquals(600_000L, remaining(day.atTime(9,0)))
        assertEquals(2_400_000L, remaining(day.atTime(9,10)))
        assertNull(remaining(day.atTime(9,50)))
    }

    private val day = LocalDate.parse("2026-08-31")
    private val a = Course("数学", "", "101", 1, 1, 2, listOf(1,3))
    private val table = Timetable(day, day.atTime(8,10), fallbackTimes, listOf(a, a.copy(name="语文")), emptyList())
    @Test fun futureAlarmsAreUniqueAndExcludeDue() {
        val exams = listOf(Exam("期末", "2026-09-01 09:00", "101", ""))
        val saved = table.copy(exams=exams)
        assertEquals(listOf(day.plusDays(1).atTime(8,0), day.plusWeeks(2).atTime(8,10)), saved.reminderTimes(10,true))
        assertEquals(emptyList<Any>(), saved.reminderTimes(0,false))
        assertEquals(1,saved.reminderTimes(0,true).size)
        assertTrue(saved.copy(now=day.plusWeeks(3).atStartOfDay()).reminderTimes(10,true).isEmpty())
    }

    @Test fun reminderWindowRollsAndRespectsChanges() {
        val many = table.copy(courses=(1..7).map { a.copy(dayOfWeek=it,weeks=(1..20).toList()) })
        val times = many.reminderTimes(10,false)
        assertEquals(32,times.size)
        assertEquals(day.plusDays(1).atTime(8,10),times.first())
        assertEquals(times[1],many.copy(now=times.first()).reminderTimes(10,false).first())
        assertTrue(many.copy(courses=emptyList()).reminderTimes(10,false).isEmpty())
    }

    @Test fun nextDayAndStableWidgetTarget() {
        val tomorrow = table.copy(now=day.plusDays(13).atTime(19,0))
        val (status, lesson) = tomorrow.displayStatus()
        assertEquals("明天首节",status.label)
        assertEquals(3,lesson!!.week)
        val reordered = tomorrow.copy(courses=tomorrow.courses.reversed())
        assertEquals(lesson.key,reordered.lessons(day.plusWeeks(2)).last().key)
    }

    @Test fun simultaneous() {
        val plan = table.plan(10)
        assertEquals(2, plan.due.size)
        assertEquals(day.plusWeeks(2).atTime(8,10), plan.nextReminder)
        assertEquals(day.atTime(8,20), plan.boundary)
        assertTrue(table.plan(5).due.isEmpty())
        assertNull(table.plan(0).nextReminder)
    }
    @Test fun noRepeatedBreakAlert() {
        val slots = listOf(SectionTime(1,1, LocalTime.of(8,20),LocalTime.of(9,0)),
            SectionTime(2,2, LocalTime.of(9,10),LocalTime.of(9,50)))
        val plan = table.copy(now=day.atTime(9,0),customTimes=slots).plan(15)
        assertTrue(plan.due.isEmpty())
        assertEquals("课间休息", plan.label)
        assertEquals(day.atTime(9,10), plan.boundary)
        assertTrue(table.lessons(day.plusWeeks(1)).isEmpty())
    }
}
