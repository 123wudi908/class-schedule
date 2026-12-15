package com.local.coursetable.preview

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class TimetableTest {
    private fun fixture(name: String) =
        checkNotNull(javaClass.getResourceAsStream("/$name.json")).bufferedReader().use { it.readText() }

    private fun load(name: String): Pair<JSONObject, Timetable> {
        val source = JSONObject(fixture(name))
        val table = parseDemo(source.put("now", "2026-12-28T09:50"))
        val expected = source.getJSONArray("expected").objects().map {
            val weeks = it.getJSONArray("weeks")
            Course(
                it.getString("name"), it.getString("teacher"), it.getString("room"),
                it.getInt("day_of_week"), it.getInt("start_section"), it.getInt("end_section"),
                List(weeks.length(), weeks::getInt)
            )
        }
        assertEquals(expected, table.courses)
        return source to table
    }

    private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

    @Test fun bundledDemo() {
        val table = parseDemo(JSONObject(fixture("demo")))
        assertEquals(7, table.currentWeek)
        val entries = table.entries(7)
        assertEquals(21, entries.size)
        assertEquals("数据结构", entries.single { it.ongoing }.course.name)
        assertEquals(listOf("创新实践", "摄影基础"), entries.filter { it.conflict }.map { it.course.name })
        assertEquals("设计基础", table.nextCourse()?.course?.name)
        assertEquals(LocalDateTime.parse("2026-10-14T14:30"), table.nextCourse()?.at)
        assertTrue(table.entries(17).isEmpty())
    }

    @Test fun importOnlyWhenNeeded() {
        var writes = 0
        var reads = 0
        val asset = { reads++; JSONObject(fixture("demo")) }
        val save: (Timetable) -> Unit = { writes++ }
        val first = importDemo(null, false, asset, save)
        assertSame(first, importDemo(first, false, asset, save))
        assertEquals(1, reads)
        assertEquals(first, importDemo(first, true, asset, save))
        assertEquals(2, reads)
        assertThrows(IllegalArgumentException::class.java) { importDemo(first, true, { demo() }, save) }
        assertThrows(IllegalArgumentException::class.java) {
            importDemo(first, true, { demo(row(), row().put("xqj", 8)) }, save)
        }
        assertEquals(1, writes)
        val empty = importDemo(null, false, { demo() }, save)
        assertTrue(empty.courses.isEmpty())
        assertSame(empty, importDemo(empty, false, asset, save))
        assertEquals(2, reads)
        assertEquals(2, writes)
    }

    @Test fun oddFriday() {
        val (source, table) = load("odd-friday")
        for (check in source.getJSONArray("checks").objects()) {
            val date = LocalDate.parse(check.getString("date"))
            val week = check.getInt("week")
            assertEquals(week, table.weekOf(date))
            assertEquals(check.getBoolean("visible"), table.entries(week).any { it.course.dayOfWeek == date.dayOfWeek.value })
        }
    }

    @Test fun calendarAndNext() {
        val (source, table) = load("timetable")
        assertEquals(1, table.warnings.size)
        for (check in source.getJSONArray("checks").objects()) {
            val date = LocalDate.parse(check.getString("date"))
            val week = check.getInt("week")
            assertEquals(week, table.weekOf(date))
            assertEquals(date, table.date(week, date.dayOfWeek.value))
            val entries = table.entries(week).filter { it.course.dayOfWeek == date.dayOfWeek.value }
            assertEquals(check.getJSONArray("visible").toString(), JSONArray(entries.map { it.course.name }).toString())
            val conflicts = entries.filter { it.conflict }
            val pairs = check.getJSONArray("conflicts")
            assertEquals(2 * pairs.length(), conflicts.size)
            if (pairs.length() > 0) {
                assertEquals(pairs.getJSONArray(0).toString(), JSONArray(conflicts.map { it.course.name }).toString())
                assertEquals(listOf(0, 1), conflicts.map { it.column })
            }
        }
        for (check in source.getJSONArray("nextChecks").objects()) {
            val next = table.copy(now = LocalDateTime.parse(check.getString("now"))).nextCourse()
            val expected = check.optJSONObject("expected")
            assertEquals(expected?.getString("name"), next?.course?.name)
            assertEquals(expected?.getString("at"), next?.at?.toString())
        }
        assertEquals(1, table.entries(2).first().endRow)
        for (time in listOf("08:00", "09:40", "09:50", "10:00", "11:40")) {
            val at = table.copy(now = LocalDateTime.parse("2026-12-28T$time"))
            assertEquals(time in listOf("08:00", "10:00"), at.entries(2).first().ongoing)
            assertFalse(at.entries(1).any { it.ongoing })
        }
        assertTrue(table.entries(6).isEmpty())
        assertNull(table.weekOf(table.start!!.minusDays(1)))
        val manual = parseDemo(source.put("start", JSONObject.NULL))
        assertNull(manual.currentWeek)
        assertNull(manual.nextCourse())
        assertFalse(manual.entries(1).isEmpty())
    }

    private fun demo(vararg rows: JSONObject) = JSONObject(fixture("odd-friday"))
        .put("now", "2026-09-04T10:20").put("raw", JSONObject().put("kbList", JSONArray(rows.toList())))

    private fun row() = JSONObject("""{"kcmc":" A ","xqj":5,"jcs":"1","zcd":" 1-6周（单），8周 "}""")

    @Test fun splitMergeAndIdentity() {
        val table = parseDemo(demo(
            row().put("oldjc", 13), row().put("zcd", " ").put("oldzc", 10),
            row().put("jxbmc", "甲"), row().put("kch", "B"), row().put("jcs", "2")
        ))
        val first = Course("A", "", "", 5, 1, 1, listOf(1, 3, 5, 8))
        assertEquals(listOf(
            first.copy(weeks = listOf(1, 2, 3, 4, 5, 8)), first.copy(startSection = 3, endSection = 4),
            first, first, first.copy(startSection = 2, endSection = 2)
        ), table.courses)
        assertFalse(table.entries(1).last().conflict)
        assertEquals(4, table.entries(1).last().columnCount)
    }

    @Test fun rejectEntireImport() {
        for ((key, value) in listOf(
            "kcmc" to " ", "oldjc" to 32768, "oldjc" to -1, "oldjc" to 4096,
            "jcs" to "4-1", "xqj" to 0, "zcd" to "1周,坏", "zcd" to "1-31周",
            "zcd" to "3-2周", "zcd" to "2周(单)", "zcd" to "", "xm" to true
        )) {
            assertThrows(IllegalArgumentException::class.java) { parseDemo(demo(row(), row().put(key, value))) }
        }
        val malformed = JSONArray("""[[1,2,"08:20","10:00"],[3,4,"09:50","12:00"]]""")
        assertThrows(IllegalArgumentException::class.java) { parseDemo(demo().put("sectionTimes", malformed)) }
    }

    @Test fun touchingBlocksAndReusableLanes() {
        val blocks = JSONArray("""[[1,2,"08:20","10:00"],[3,4,"10:00","12:00"],[5,6,"14:00","16:00"]]""")
        val table = parseDemo(demo(
            row().put("jcs", "1-2"), row().put("jcs", "1-6"), row().put("jcs", "3-4"),
            row().put("jcs", "5-6").put("zcd", "2-7周(单)")
        ).put("sectionTimes", blocks).put("now", "2026-09-04T10:00"))
        val entries = table.entries(1)
        assertEquals(listOf(1, 0, 1), entries.map { it.column })
        assertTrue(entries.all { it.columnCount == 2 && it.conflict })
        assertEquals(listOf(false, true, true), entries.map { it.ongoing })
        assertEquals(listOf(3, 5, 7), table.courses.last().weeks)
        assertEquals(table.courses.first(), table.nextCourse()?.course)
    }

    @Test fun optionalFieldsAndFallbacks() {
        val source = demo(row().put("xm", JSONObject.NULL).put("oldjc", 0)
            .put("jcs", "").put("jcor", "1,3-4").put("zcd", "").put("oldzc", 1 shl 29))
        val table = parseDemo(source)
        assertEquals(listOf(1, 3), table.courses.map { it.startSection })
        assertTrue(table.courses.all { it.teacher.isEmpty() && it.weeks == listOf(30) })
        assertThrows(IllegalArgumentException::class.java) {
            parseDemo(demo(row().put("zcd", "").put("oldzc", 1 shl 30)))
        }
    }

    @Test fun responseProtection() {
        for (case in JSONArray(fixture("responses")).objects().filter { it.has("raw") }) {
            val result = try {
                val table = parseDemo(demo().put("raw", case.get("raw")))
                when {
                    table.courses.isNotEmpty() -> "preview"
                    table.needsEmptyConfirmation(case.getBoolean("cached")) -> "confirmEmpty"
                    else -> "empty"
                }
            } catch (_: IllegalArgumentException) { "invalid" }
            assertEquals(case.getJSONObject("expected").getString("result"), result)
        }
    }
}
