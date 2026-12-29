package com.local.coursetable.preview

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.net.URLEncoder
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

internal fun schoolNow(): LocalDateTime = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).withSecond(0).withNano(0)

internal fun teachingWeeks(body: String): Map<Int, LocalDate> {
    val rows = JSONArray(body)
    require(rows.length() in 1..30)
    val result = sortedMapOf<Int, LocalDate>()
    for (i in 0 until rows.length()) {
        val row = rows.getJSONObject(i)
        val week = row.get("zs").toString().trim().toInt()
        val range = row.getString("rq").split('/').map { it.trim() }
        val start = LocalDate.parse(range.first())
        require(range.size == 2 && start.dayOfWeek == DayOfWeek.MONDAY &&
            LocalDate.parse(range.last()) == start.plusDays(6))
        require(week in 1..rows.length() && result.put(week, start) == null)
    }
    require(result.values.zipWithNext().all { (a, b) -> b >= a.plusDays(7) })
    return result
}

internal fun schoolSlots(body: String): List<SectionTime> {
    val rows = JSONArray(body)
    require(rows.length() == 12)
    val ordered = JSONArray()
    for (i in 0 until rows.length()) {
        val row = rows.getJSONObject(i)
        val n = row.get("jcmc").toString().toInt()
        require(n in 1..12 && ordered.isNull(n - 1))
        ordered.put(n - 1, JSONArray().put(n).put(n).put(row.getString("qssj")).put(row.getString("jssj")))
    }
    return parseTimes(ordered)
}

internal fun List<SectionTime>.gridRows(): List<SectionTime> =
    if (size != 12) this else chunked(2).map { (a,b) -> SectionTime(a.startSection,b.endSection,a.start,b.end) }

internal val fallbackTimes by lazy { parseTimes(JSONArray(defaultTimes)) }

// Offline reference for campus 3 only. Never store this as a successful school response.
private val wuxiangFallback by lazy {
    "08:20 09:00 09:10 09:50 10:10 10:50 11:00 11:40 14:30 15:10 15:20 16:00 16:20 17:00 17:10 17:50 18:40 19:20 19:25 20:05 20:15 20:55 21:00 21:40"
        .split(" ").chunked(2).mapIndexed { i, pair ->
            SectionTime(i+1, i+1, java.time.LocalTime.parse(pair[0]), java.time.LocalTime.parse(pair[1]))
        }
}

internal fun List<SectionTime>.individualPeriods() = flatMap { block ->
    val minutes = Duration.between(block.start, block.end).toMinutes()
    if (block.endSection != block.startSection + 1 || minutes < 2) listOf(block)
    else {
        val duration = (minutes - if (minutes >= 60) 10 else 0) / 2
        listOf(block.copy(endSection = block.startSection, end = block.start.plusMinutes(duration)),
            block.copy(startSection = block.endSection, start = block.end.minusMinutes(duration)))
    }
}

internal fun offlineTimes(campus: String?) = if (campus == "3") wuxiangFallback else fallbackTimes

internal fun Timetable.withSettings(manual: Boolean, date: LocalDate?, times: List<SectionTime>?): Timetable {
    val campus = courses.firstOrNull()?.campusId
    val primary = times ?: official[campus] ?: offlineTimes(campus)
    return copy(start = if (manual) date else mondays[1], customStart = manual, customTimes = times,
        sectionTimes = primary.gridRows())
}

private fun weeklyPageDates(html: String, term: Term): Map<Int, LocalDate> {
    require(parseTerms(html).marked == term)
    val select = Regex("""(?is)<select\b[^>]*\s(?:id|name)\s*=\s*["']?zs\b[^>]*>(.*?)</select>""")
        .find(html)?.groupValues?.get(1) ?: error("未找到教学周")
    val option = Regex("""(?is)<option\b[^>]*>([^<]*)""")
    val range = Regex("""(?:第\s*)?(\d{1,2})\s*周?\s*[（(]\s*(\d{4}-\d{2}-\d{2})\s*至\s*(\d{4}-\d{2}-\d{2})\s*[）)]""")
    val rows = JSONArray()
    for (match in option.findAll(select)) {
        val text = match.groupValues[1].trim()
        if (text.isEmpty() || "请选择" in text) continue
        val (week, start, end) = requireNotNull(range.matchEntire(text)).destructured
        rows.put(org.json.JSONObject().put("zs",week).put("rq","$start/$end"))
    }
    return teachingWeeks(rows.toString())
}

internal suspend fun <T> optional(block: suspend () -> T): T? = try {
    withTimeoutOrNull(16000) { block() }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

// Auxiliary failures never replace a valid per-term calendar with another term's settings.
internal suspend fun Transport.enrich(result: PersonalSchedule, prior: Timetable?,
    requestedStart: LocalDate? = null): PersonalSchedule {
    val term = result.term
    val table = result.table
    val params = "xnm=${term.year}&xqm=${term.code}"
    val notes = mutableListOf<String>()
    val extras = prior?.courses.orEmpty().filter { it.personal }
    val latest = optional {
        teachingWeeks(request("$JW/kbcx/xskbcxZccx_cxZcByXnxq.html", WEEK_PAGE, params).academicBody())
    } ?: optional {
        weeklyPageDates(request(WEEK_PAGE, PAGE).academicBody(), term)
    }
    val calendar = latest ?: prior?.mondays.orEmpty()
    if (latest == null) notes.add(if (calendar.isEmpty()) "未获取到校历，请联网刷新课表" else "沿用已存周次")
    val official = prior?.official.orEmpty().toMutableMap()
    for (id in table.campuses.filter { it.isNotBlank() }) {
        val slots = optional {
            val campus = URLEncoder.encode(id, "UTF-8")
            schoolSlots(request("$JW/kbcx/xskbcx_cxRjc.html", PAGE, "$params&xqh_id=$campus").academicBody())
        }
        if (slots != null) official[id] = slots
        else if (id in official) notes.add("沿用已存作息")
    }
    if (table.campuses.isEmpty() || table.campuses.any { it !in official }) notes.add("部分作息未同步")
    val custom = requestedStart != null || prior?.customStart == true
    val differences = table.changeDetails(prior)
    val stamp = schoolNow().toString().replace('T',' ')
    val enriched = table.copy(mondays = calendar, official = official,
        courses = table.courses + extras, changes = differences.ifEmpty { prior?.changes.orEmpty() },
        changesAt = if (differences.isNotEmpty()) stamp else prior?.changesAt.orEmpty(),
        exams = prior?.exams.orEmpty(), examsUpdated = prior?.examsUpdated.orEmpty(),
        syncedAt = stamp, syncNote = notes.distinct().joinToString(" · "))
        .withSettings(custom, requestedStart ?: prior?.start, prior?.customTimes)
    return PersonalSchedule(result.owner, term, enriched)
}

internal data class CourseStatus(val label: String, val content: String, val time: String = "")

internal fun Timetable.status(): CourseStatus = dayStatus(lessons(now.toLocalDate())).first

internal fun Timetable.dayStatus(today: List<Lesson>): Pair<CourseStatus, Lesson?> {
    val day = now.toLocalDate()
    if (currentWeek == null) return CourseStatus("课表", when {
        start == null -> "开学日未设置"
        day < start -> "尚未开学"
        else -> "当前不在教学周"
    }) to null
    fun minutes(at: java.time.LocalTime) = (Duration.between(now.toLocalTime(), at).seconds + 59) / 60
    fun Lesson.info() = course.name + " · " + room
    val time = now.toLocalTime()
    val periods = today.sortedBy { it.index }.flatMap { c -> c.slots.map { c to it } }
    periods.firstOrNull { (_, p) -> time >= p.start && time < p.end }?.let { (course, p) ->
        return CourseStatus("进行中", course.info(), "${minutes(p.end)} 分钟下课") to course
    }
    val next = periods.filter { it.second.start > time }.minByOrNull { it.second.start }
        ?: return CourseStatus("今天", if (today.isEmpty()) "今日无课" else "今日课程已结束") to null
    val at = next.second.start
    val rest = periods.any { it.second.end <= time && Duration.between(it.second.end, at).toMinutes() in 1..30 }
    return CourseStatus(if (rest) "课间休息" else "下一节", next.first.info(), "$at · ${minutes(at)} 分钟后") to next.first
}
