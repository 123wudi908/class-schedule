package com.local.coursetable.preview

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

private val digits = Regex("[0-9]+")
private val clockTime = Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")


private fun JSONObject.text(key: String, numeric: Boolean = false): String {
    if (isNull(key)) return ""
    val value = opt(key)
    if (value is String) return value.trim()
    if (numeric && value is Number) {
        val integer = value.toLong()
        if (value.toDouble() == integer.toDouble()) return integer.toString()
    }
    throw IllegalArgumentException(key)
}

private fun String.number(field: String, max: Int, min: Int = 1): Int {
    val value = toIntOrNull()
    require(value != null && digits.matches(this) && value in min..max) { field }
    return value
}

// Match the desktop parser's Unicode whitespace handling, including non-breaking spaces.
private fun normalized(text: String) = text.filterNot { it.isWhitespace() || it == '\u0085' }
    .replace('，', ',').replace('（', '(').replace('）', ')')
    .replace('－', '-').replace('–', '-').replace('—', '-').replace('、', ',')

private fun bits(mask: Int, count: Int) = (1..count).filter { mask and (1 shl (it - 1)) != 0 }

private fun String.interval(field: String, max: Int): IntRange {
    val first = substringBefore('-').number(field, max)
    val last = substringAfter('-').number(field, max, first)
    return first..last
}

private fun JSONObject.weeks(): List<Int> {
    val text = normalized(text("zcd")).replace("(单周)", "(单)").replace("(双周)", "(双)")
    if (text.isEmpty()) return bits(text("oldzc", true).number("oldzc", (1 shl 30) - 1), 30)
    return text.split(',').flatMap { part ->
        val parity = when {
            part.endsWith("(单)") -> 1
            part.endsWith("(双)") -> 0
            else -> null
        }
        val range = if (parity == null) part else part.dropLast(3)
        range.removePrefix("第").removeSuffix("周").interval("zcd", 30)
            .filter { parity == null || it % 2 == parity }
            .also { require(it.isNotEmpty()) { "zcd" } }
    }.distinct().sorted()
}

private fun parseSections(text: String, field: String) = normalized(text).split(',').flatMap {
    it.removePrefix("第").removeSuffix("节").interval(field, 15)
}.distinct().sorted()

private fun JSONObject.sections(warn: () -> Unit): List<IntRange> {
    val mask = text("oldjc", true).ifEmpty { "0" }.number("oldjc", 32767, 0)
    val numbers = if (mask > 0) {
        val exact = bits(mask, 15)
        // jcs is a cross-check only when the authoritative mask is present.
        try {
            val jcs = text("jcs", true)
            if (jcs.isNotEmpty() && parseSections(jcs, "jcs") != exact) warn()
        } catch (_: IllegalArgumentException) {
            warn()
        }
        exact
    } else {
        val jcs = text("jcs", true)
        if (jcs.isNotEmpty()) parseSections(jcs, "jcs") else parseSections(text("jcor", true), "jcor")
    }
    val ranges = mutableListOf<IntRange>()
    for (section in numbers) {
        val previous = ranges.lastOrNull()
        if (previous != null && previous.last + 1 == section) {
            ranges[ranges.lastIndex] = previous.first..section
        } else ranges.add(section..section)
    }
    return ranges
}

internal const val defaultTimes = """[[1,2,"08:20","10:00"],[3,4,"10:20","12:00"],[5,6,"14:30","16:10"],[7,8,"16:20","18:00"],[9,10,"19:00","20:40"],[11,12,"21:00","22:40"]]"""

internal fun parseTimes(times: JSONArray): List<SectionTime> {
    require(times.length() > 0) { "sectionTimes" }
    var next = 1
    var previousEnd = LocalTime.MIN
    return List(times.length()) { index ->
        val row = requireNotNull(times.optJSONArray(index)) { "sectionTimes" }
        require(row.length() == 4 && row.opt(0) == next && row.opt(1) is Int) { "sectionTimes" }
        val last = row.getInt(1)
        fun time(i: Int): LocalTime {
            val value = row.opt(i) as? String
            require(value != null && clockTime.matches(value)) { "sectionTimes" }
            return LocalTime.parse(value)
        }
        val start = time(2)
        val end = time(3)
        require(last in next..15 && start >= previousEnd && end > start) { "sectionTimes" }
        val block = SectionTime(next, last, start, end)
        next = last + 1
        previousEnd = end
        block
    }
}

// Class identifiers are only needed during merging. Retain the adjustment lookup ID on adjusted courses.
private data class MergeKey(val course: Course, val teachingClass: String, val code: String)

internal fun Timetable.needsEmptyConfirmation(hasCachedCourses: Boolean) =
    courses.isEmpty() && hasCachedCourses

internal fun importDemo(
    previous: Timetable?,
    reset: Boolean,
    source: () -> JSONObject,
    save: (Timetable) -> Unit
): Timetable {
    if (previous != null && !reset) return previous
    val table = parseDemo(source())
    val hasCachedCourses = !previous?.courses.isNullOrEmpty()
    require(!table.needsEmptyConfirmation(hasCachedCourses)) { "演示课表为空，保留原课表" }
    if (table != previous) save(table)
    return table
}

fun parseDemo(source: JSONObject): Timetable {
    val start = source.text("start").takeIf { it.isNotEmpty() }?.let { LocalDate.parse(it) }
    require(start == null || start.dayOfWeek == DayOfWeek.MONDAY) { "start" }
    val now = LocalDateTime.parse(source.text("now").also { require(it.isNotEmpty()) { "now" } })
    val blocks = parseTimes(if (!source.has("sectionTimes")) JSONArray(defaultTimes)
        else requireNotNull(source.optJSONArray("sectionTimes")) { "sectionTimes" })
    val raw = requireNotNull(source.optJSONObject("raw")) { "raw" }
    return parseSchedule(raw, start, now, blocks)
}

internal fun parseSchedule(
    raw: JSONObject, start: LocalDate?, now: LocalDateTime,
    blocks: List<SectionTime> = parseTimes(JSONArray(defaultTimes))
): Timetable {
    require(!raw.has("error") && raw.opt("success")?.toString() != "false") { "raw" }
    val rows = requireNotNull(raw.optJSONArray("kbList")) { "kbList" }
    val merged = linkedMapOf<MergeKey, MutableSet<Int>>()
    val warnings = mutableListOf<String>()
    for (i in 0 until rows.length()) {
        try {
            val row = requireNotNull(rows.optJSONObject(i)) { "kbList[$i]" }
            val name = row.text("kcmc").also { require(it.isNotEmpty()) { "kcmc" } }
            val day = row.text("xqj", true).number("xqj", 7)
            val weeks = row.weeks()
            val sections = row.sections { warnings.add("第 " + (i + 1) + " 行节次不一致，已采用 oldjc") }
            for (range in sections) {
                require(range.last <= blocks.last().endSection) { "节次超出作息范围" }
                val course = Course(name, row.text("xm"), row.text("cdmc"), day, range.first, range.last,
                    emptyList(), row.text("xqh_id", true), row.text("xqmc"), row.optString("jxbsftkbj") == "1",
                    if (row.optString("jxbsftkbj") == "1") row.text("jxb_id", true) else "")
                val key = MergeKey(course, row.text("jxbmc"), row.text("kch", true))
                merged.getOrPut(key) { sortedSetOf() }.addAll(weeks)
            }
        } catch (e: IllegalArgumentException) {
            // Report only the row index and a known field, never response values.
            val field = when (e.message) {
                "kcmc", "xm", "cdmc", "xqj", "zcd", "oldzc", "jcs", "jcor", "oldjc", "jxbmc", "kch",
                "节次超出作息范围" -> e.message
                else -> "课程记录"
            }
            throw IllegalArgumentException("第 ${i + 1} 条课程的 $field 异常")
        }
    }
    val courses = merged.map { (key, weeks) -> key.course.copy(weeks = weeks.toList()) }
    return Timetable(start, now, blocks, courses, warnings)
}
