package com.local.coursetable.preview

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class CalendarTest {
    private val start = LocalDate.parse("2026-08-31")
    private val weeks = (1..21).joinToString(",", "[", "]") {
        val monday = start.plusWeeks(it - 1L)
        """{"zs":"$it","rq":"$monday/${monday.plusDays(6)}"}"""
    }
    private val times = "08:20 09:00 09:10 09:50 10:10 10:50 11:00 11:40 14:30 15:10 15:20 16:00 16:20 17:00 17:10 17:50 18:40 19:20 19:25 20:05 20:15 20:55 21:00 21:40"
        .split(" ").chunked(2).mapIndexed { i, pair ->
            """{"jcmc":"${i+1}","qssj":"${pair.first()}","jssj":"${pair.last()}"}"""
        }.reversed().joinToString(",", "[", "]")
    private val raw = """{"xsxx":{"XH":"demo","XNM":"2026","XQM":"3"},"kbList":[{"kcmc":"数学","xqj":"1","oldjc":"3","zcd":"1-18周","xqh_id":"3","xqmc":"校区","jxbsftkbj":"1"}]}"""
    private val data = parsePersonal(raw, Term(2026,3), null, null)
    private fun server(offline: Boolean = false) = object : Transport {
        override fun authenticated() = true
        override suspend fun request(url: String, referer: String?, form: String?): Reply {
            if (offline) error("offline")
            val body = if (url.endsWith("cxRjc.html")) {
                assertEquals("xnm=2026&xqm=3&xqh_id=3", form)
                times
            } else {
                assertTrue(url.endsWith("cxZcByXnxq.html"))
                weeks
            }
            return Reply(body.toByteArray())
        }
    }

    @Test fun syncAndRestore() = runBlocking {
        val t = server().enrich(data, null).table
        val saved = SavedTerm(data.owner, 2026, 3, t.encode(), "", 0).read()
        assertEquals(t, saved.copy(now = t.now))
        assertEquals(21, saved.lastWeek)
        assertEquals(16, saved.weekOf(LocalDate.parse("2026-12-19")))
        assertNull(saved.weekOf(LocalDate.parse("2027-01-25")))
        assertTrue(saved.courses.single().adjusted)
        assertEquals(6, saved.sectionTimes.size)
        assertEquals(12, saved.primaryTimes.size)
        assertEquals("进行中", saved.copy(now = start.atTime(8,59)).status().label)
        assertEquals("课间休息", saved.copy(now = start.atTime(9,0)).status().label)
        assertEquals("今日课程已结束", saved.copy(now = start.atTime(9,50)).status().content)
        assertEquals(fallbackTimes.first(), saved.slots(saved.courses.single().copy(campusId = "4")).first())
    }

    @Test fun failedSyncAndOverrides() = runBlocking {
        val t = server().enrich(data, null).table
        val manual = t.withSettings(true, start.plusWeeks(1), fallbackTimes)
        val fresh = server(true).enrich(data, manual).table
        assertEquals(manual.start, fresh.start)
        assertEquals(manual.official, fresh.official)
        assertEquals(fallbackTimes, fresh.primaryTimes)
        assertEquals(start, fresh.withSettings(false, null, null).start)
        assertNull(server(true).enrich(data, null).table.start)
    }

    @Test fun extraWeeksDoNotEraseCalendar() = runBlocking {
        val extra = data.table.courses.first().copy(personal=true, weeks=listOf(22))
        val saved = server().enrich(data, data.table.copy(courses=listOf(extra))).table
        assertEquals(start, saved.start)
        assertEquals(17, saved.weekOf(LocalDate.parse("2026-12-23")))
        assertNull(saved.date(22,1))
        assertTrue(saved.entries(22).isNotEmpty())
        assertNull(saved.copy(now=start.plusWeeks(21).atStartOfDay()).nextCourse())
    }

    @Test fun weeklyHtmlRequiresSameTerm() = runBlocking {
        val net = object : Transport {
            override fun authenticated() = true
            override suspend fun request(url:String, referer:String?, form:String?):Reply {
                val body = if (url.contains("Index.html")) """
                    <select id=xnm><option selected value=2026>2026</select>
                    <select id=xqm><option selected value=3>1</select>
                    <select id=zs><option value="1">1(2026-08-31至2026-09-06)</option></select>
                """ else "[]"
                return Reply(body.toByteArray())
            }
        }
        assertEquals(start,net.enrich(data,null).table.start)
        val other = PersonalSchedule(data.owner,Term(2025,12),data.table)
        assertNull(net.enrich(other,null).table.start)
    }

    @Test fun rejectInvalidResponses() {
        assertTrue(runCatching { teachingWeeks(weeks.replace("08-31", "09-01")) }.isFailure)
        assertTrue(runCatching { schoolSlots(times.replace("09:10", "08:55")) }.isFailure)
        assertTrue(runCatching { parsePersonal(raw, Term(2025,3), null, null) }.isFailure)
    }
}
