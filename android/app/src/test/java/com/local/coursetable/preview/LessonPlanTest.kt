package com.local.coursetable.preview

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class LessonPlanTest {
    private val day = LocalDate.parse("2026-08-31")
    private val a = Course("数学", "", "101", 1, 1, 2, listOf(1,3))
    private val table = Timetable(day, day.atTime(8,10), fallbackTimes, listOf(a, a.copy(name="语文")), emptyList())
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
