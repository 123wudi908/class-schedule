package com.local.coursetable.preview

import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime

private const val ENTRY = "$JW/sso/jziotlogin"
private const val INDEX = "$JW/xtgl/index_initMenu.html"
internal const val PAGE = "$JW/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N253508&layout=default"
internal const val WEEK_PAGE = "$JW/kbcx/xskbcxZccx_cxXskbcxIndex.html?gnmkdm=N2154&layout=default"
private const val TABLE = "$JW/kbcx/xskbcx_cxXsgrkb.html"
private val ssoEndpoints = setOf(ENTRY, INDEX, "$JW/ticketlogin", "$JW/xtgl/login_slogin.html", "$CAS/login")
private val loginForm = Regex("""(?i)统一身份认证登录|login_slogin|(?:type|id)\s*=\s*['"]?(?:password|casLoginForm|loginForm)\b""")

internal data class Term(val year: Int, val code: Int) {
    fun isBefore(other: Term) = year < other.year || (year == other.year && code < other.code)
    val yearLabel get() = "$year–" + (year + 1)
    val label get() = yearLabel + if (code == 3) " 第一学期" else " 第二学期"
}

internal data class TermOptions(val years: List<Int>, val codes: List<Int>, val marked: Term?) {
    fun contains(term: Term) = term.year in years && term.code in codes
}

private fun checkPage(html: String) {
    if ("正在维护" in html || "系统维护" in html) throw SchoolError("教务系统正在维护")
    if (loginForm.containsMatchIn(html)) expired()
}

private suspend fun Transport.enter() {
    var url = ENTRY
    repeat(10) {
        val response = request(url)
        val next = response.redirect
        if (next == null) {
            if (url.substringBefore('?') == INDEX) return
            checkPage(response.text())
            throw SchoolError("未能进入教务系统，请重试")
        }
        if (next.endpoint() !in ssoEndpoints) throw SchoolError("教务跳转地址不受支持")
        url = next.toString()
    }
    throw SchoolError("教务登录跳转次数过多")
}

private val tags = Regex("""(?i)<(/?select|option)\b([^>]*)>""")
private val attribute = Regex("""(?i)\s+([\w:-]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+)))?""")

internal fun parseTerms(html: String): TermOptions {
    val years = linkedSetOf<Int>()
    val codes = linkedSetOf<Int>()
    val selected = mutableMapOf<String, MutableList<Int>>()
    var field: String? = null
    for (tag in tags.findAll(html)) {
        val attrs = attribute.findAll(tag.groupValues[2]).associate {
            it.groupValues[1].lowercase() to it.groupValues.drop(2).joinToString("").trim()
        }
        when (tag.groupValues[1].lowercase()) {
            "/select" -> field = null
            "select" -> field = listOf(attrs["id"], attrs["name"]).firstOrNull { it.equals("xnm",true) || it.equals("xqm",true) }?.lowercase()
            "option" -> {
                val key = field ?: continue
                val value = attrs["value"]?.toIntOrNull() ?: continue
                if ("disabled" in attrs) continue
                when {
                    key == "xnm" && value in 1900..2199 -> years.add(value)
                    key == "xqm" && value in setOf(3, 12) -> codes.add(value)
                    else -> continue
                }
                if ("selected" in attrs) selected.getOrPut(key) { mutableListOf() }.add(value)
            }
        }
    }
    if (years.isEmpty() || codes.isEmpty()) {
        checkPage(html)
        throw SchoolError("教务系统未提供可用学期")
    }
    val year = selected["xnm"]?.distinct()?.singleOrNull()
    val code = selected["xqm"]?.distinct()?.singleOrNull()
    return TermOptions(years.toList(), codes.toList(), if (year != null && code != null) Term(year, code) else null)
}

internal fun Reply.academicBody(): String {
    if (redirect?.endpoint() in setOf("$CAS/login", "$JW/xtgl/login_slogin.html")) expired()
    return text().trimStart('\uFEFF').trim()
}

internal suspend fun Transport.terms(): TermOptions {
    enter()
    val ref = "$INDEX?jsdm=xs"
    val primary = try {
        parseTerms(request(PAGE, ref).academicBody())
    } catch (e: SchoolError) {
        if (e.expired || e.hint != "教务系统未提供可用学期") throw e
        return parseTerms(request(WEEK_PAGE, ref).academicBody())
    }
    if (primary.marked != null) return primary
    val secondary = optional { parseTerms(request(WEEK_PAGE, ref).academicBody()) }
    return primary.copy(marked = secondary?.marked?.takeIf(primary::contains))
}

internal class PersonalSchedule(val owner: String, val term: Term, val table: Timetable)

internal fun parsePersonal(text: String, term: Term, start: LocalDate?, owner: String?): PersonalSchedule {
    if (text.startsWith("<")) {
        checkPage(text)
        throw SchoolError("教务系统返回了网页，未收到课表")
    }
    val raw = try {
        JSONObject(text)
    } catch (_: org.json.JSONException) {
        throw SchoolError(if (text.isBlank()) "教务返回空响应，请重试" else "教务返回的课表不是有效 JSON")
    }
    if (raw.has("error") || raw.opt("success")?.toString() == "false")
        throw SchoolError("教务系统拒绝了查询，请核对学期")
    val rows = raw.optJSONArray("kbList") ?: throw SchoolError("教务响应缺少课程列表 kbList")
    val id = raw.optJSONObject("xsxx")?.opt("XH")
    val account = when (id) {
        is String, is Long, is Int -> id.toString().trim()
        else -> ""
    }
    if (account == "0" || !account.matches(Regex("[a-zA-Z0-9_-]{1,64}")))
        throw SchoolError("无法确认教务账号")
    val key = java.security.MessageDigest.getInstance("SHA-256")
        .digest("jw.unn.edu.cn:$account".toByteArray()).joinToString("") { "%02x".format(it) }
    if (owner != null && key != owner) throw SchoolError("教务账号已变更，请退出后重新扫码", true)
    fun checkTerm(row: JSONObject) {
        fun matches(key: String, expected: Int) =
            row.isNull(key) || row.opt(key) == "" || row.opt(key)?.toString()?.trim()?.toIntOrNull() == expected
        if (!matches("xnm", term.year) || !matches("xqm", term.code))
            throw SchoolError("返回课表与所选学期不符")
    }
    checkTerm(raw)
    raw.optJSONObject("xsxx")?.let { info ->
        checkTerm(JSONObject().put("xnm", info.opt("XNM")).put("xqm", info.opt("XQM")))
    }
    for (i in 0 until rows.length()) {
        checkTerm(rows.optJSONObject(i) ?: throw SchoolError("第 ${i + 1} 条课程记录格式异常"))
    }
    val table = try {
        parseSchedule(raw, start, schoolNow())
    } catch (e: IllegalArgumentException) {
        throw SchoolError(e.message?.takeIf { it.startsWith("第 ") && it.endsWith("异常") }
            ?: "课表作息格式异常")
    }
    return PersonalSchedule(key, term, table)
}

internal suspend fun Transport.fetch(term: Term, start: LocalDate?, owner: String?): PersonalSchedule {
    val year = term.year
    val code = term.code
    val form = "xnm=$year&xqm=$code&kzlx=ck&xsdm=&kclbdm=&kclxdm="
    suspend fun query(): PersonalSchedule {
        val body = request(TABLE, PAGE, form).academicBody()
        return parsePersonal(body, term, start, owner)
    }
    return try {
        query()
    } catch (failure: SchoolError) {
        // The academic session can expire while the school sign-in is still valid.
        if (!failure.expired || !authenticated()) throw failure
        enter()
        query()
    }
}
