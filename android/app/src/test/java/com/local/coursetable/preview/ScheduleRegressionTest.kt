package com.local.coursetable.preview

import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.*
import org.junit.Test

class ScheduleRegressionTest {
    private val day = LocalDate.parse("2026-08-31")
    private val single = Course("A", "", "101", 1, 2, 2, listOf(1), "3")
    private val double = single.copy(name = "B", startSection = 1)
    private val table = Timetable(day, day.atTime(9,15), fallbackTimes, listOf(single, double), emptyList())

    @Test fun overlappingClassesUseSameCourseForTextAndTap() {
        val times = listOf(SectionTime(1,1,LocalTime.of(8,20),LocalTime.of(9,0)),
            SectionTime(2,2,LocalTime.of(9,10),LocalTime.of(9,50)))
        for (now in listOf(day.atTime(9,5), day.atTime(9,15))) {
            val view = table.copy(now=now, customTimes=times)
            val (status, lesson) = view.displayStatus()
            assertTrue(status.content.startsWith("A ·"))
            assertEquals(single, lesson?.course)
            assertEquals(single, view.plan(10).focus?.course)
        }
    }

    @Test fun widgetTargetsTheNextBoundaryWithoutARunningClock() {
        val lesson = table.lessons(day).first { it.course == double }
        assertEquals("09:00 下课", lesson.boundaryLabel(day.atTime(8,55)))
        assertEquals("09:10 上课", lesson.boundaryLabel(day.atTime(9,0)))
        assertEquals("09:50 下课", lesson.boundaryLabel(day.atTime(9,10)))
        assertNull(lesson.boundaryLabel(day.atTime(9,50)))
        assertNull(lesson.boundaryLabel(day.minusDays(1).atTime(22,0)))
    }

    @Test fun calendarCanBeRebuiltWithoutChangingTheSchedule() {
        assertFalse(calendarNeedsWrite("a","a",false))
        assertTrue(calendarNeedsWrite("a","a",true))
        assertTrue(calendarNeedsWrite("a",null,false))
        assertFalse(calendarNeedsWrite(null,null,true))
    }

    @Test fun missingCalendarDoesNotInventDates() {
        val incomplete = table.copy(mondays = mapOf(1 to day), courses = listOf(single.copy(weeks=listOf(2))))
        assertTrue(incomplete.calendarWarning!!.contains("第2 周"))
        assertTrue(incomplete.reminderTimes(10, false).isEmpty())
        assertNull(incomplete.date(2, 1))
        val manual = incomplete.withSettings(true, day, null)
        assertNull(manual.calendarWarning)
        assertEquals(listOf(day.plusWeeks(1).atTime(9,0)), manual.reminderTimes(10, false))
    }

    @Test fun missingCampusTimesStillUseIndividualPeriods() {
        val view = table.copy(now=day.atTime(7,0), courses=listOf(single))
        assertEquals(day.atTime(9,10), view.nextCourse()?.at)
        assertEquals(listOf(day.atTime(9,0)), view.reminderTimes(10,false))
        assertEquals("09:10–09:50", view.lessons(day).single().range)
        assertFalse(view.copy(now=day.atTime(8,30)).entries(1).single().ongoing)
        val unknown = single.copy(campusId="other")
        assertTrue(view.slots(unknown).first().start > LocalTime.of(8,20))
        val manual = listOf(SectionTime(2,2,LocalTime.of(9,30),LocalTime.of(10,0)))
        assertEquals(manual, view.copy(customTimes=manual).slots(single))
        assertEquals(manual, view.copy(official=mapOf("3" to manual)).slots(single))
    }
}
