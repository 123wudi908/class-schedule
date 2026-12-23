package com.local.coursetable.preview

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class ExtrasTest {
    private val monday = LocalDate.parse("2026-08-31")
    private val c = Course("数学", "", "101",1,1,2,listOf(1,3), adjusted=true, classId="a")
    private val table = Timetable(monday, monday.atTime(8,0), fallbackTimes, listOf(c), emptyList())
    @Test fun examsAndCache() {
        val json = JSONObject("""{"items":[{"kcmc":"数学","kssj":"2026-08-31(09:00-11:00)","cdmc":"101","xnm":"2026"}]}""")
        val exams = parseExamPage(json, Term(2026,3))
        assertEquals("还有 1 小时 0 分钟",exams.single().countdown(table))
        assertTrue(runCatching { parseExamPage(json,Term(2025,3)) }.isFailure)
        val combined = table.copy(exams=exams, courses=listOf(c,c.copy(personal=true)))
        val restored = SavedTerm("fake",2026,3,combined.encode(),"",0).read()
        assertEquals(combined,restored.copy(now=combined.now))
    }
    @Test fun changesAndFreeTime() {
        assertTrue(table.compareWith(table.copy(courses=listOf(c,c.copy(personal=true)))).isEmpty())
        assertEquals(2,table.copy(courses=listOf(c.copy(room="102"))).compareWith(table).size)
        assertEquals("3–12 节",table.freeTimes(1,1))
        assertEquals("全天无课",table.freeTimes(2,1))
        assertEquals(listOf(1,2,4),parseWeekInput("1-2,4",4))
        assertTrue(parseWeekInput("1-31",30).isEmpty())
    }
    @Test fun roomChangeAndAvailableHours() {
        val changed=table.copy(courses=listOf(c.copy(room="102")))
        assertTrue(changed.changeDetails(table).single().contains("101 → 102"))
        assertTrue(changed.changeDetails(changed).isEmpty())
        assertTrue(table.freeTimeDetails(1,1).contains("第 3–12 节"))
        val cached=changed.copy(changes=changed.changeDetails(table),changesAt="2026-12-23 09:00")
        assertEquals(cached.changesAt,SavedTerm("fake",2026,3,cached.encode(),"",0).read().changesAt)
    }

    @Test fun adjustments() {
        val model = adjustmentRows("""<script>var modelList = eval([{"yjc":"1","yxqj":"2","ycdmc":"甲","xjc":"5-6","xxqj":"3","xcdmc":"乙","tkyy":"场地调整"}]);</script>""")
        assertTrue(model.single().contains("周三  5-6节  乙"))
        assertTrue(model.single().contains("场地调整"))
        val rows = adjustmentRows("<script>secret</script><table><tr><th>原节次</th><th>现节次</th></tr><tr><td>1</td><td>2</td></tr></table>")
        assertEquals(listOf("原节次  ·  现节次","1  ·  2"),rows)
        assertTrue(runCatching { adjustmentRows("<html>登录</html>") }.isFailure)
    }
}
