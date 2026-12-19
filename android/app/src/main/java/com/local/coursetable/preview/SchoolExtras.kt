package com.local.coursetable.preview

import java.net.URLEncoder
import org.json.JSONObject

private const val EXAMS = "$JW/kwgl/kscx_cxXsksxxIndex.html"

internal fun parseExamPage(json: JSONObject, term: Term): List<Exam> {
    val rows = json.optJSONArray("items") ?: throw SchoolError("未收到考试列表")
    if (json.has("error") || json.optString("success")=="false") throw SchoolError("考试信息暂不可用")
    return List(rows.length()) { i ->
        val row = rows.getJSONObject(i)
        fun field(vararg keys: String) = keys.firstNotNullOfOrNull { k ->
            (row.opt(k) as? String)?.trim()?.takeIf { it.isNotEmpty() }
        }.orEmpty()
        if (listOf("xnm" to term.year,"xqm" to term.code).any { (k,v) ->
            !row.isNull(k) && row.optString(k).isNotBlank() && row.optString(k).toIntOrNull()!=v
        }) throw SchoolError("考试学期不匹配，保留原记录")
        val name = field("kcmc","ksmc")
        val time = field("kssj","kssjms","kssjStr")
        if (name.isBlank() || time.isBlank()) throw SchoolError("考试信息不完整，保留原记录")
        Exam(name,time,field("cdmc","ksdd","kscdmc","cdbh").ifBlank { "地点待定" },
            listOf(field("cdxqmc","ksxqmc","xqmc"),field("ksmc"),field("bz")).filter { it.isNotBlank() }.joinToString(" · "))
    }
}

internal suspend fun Transport.exams(term: Term): List<Exam> {
    val page = "$EXAMS?gnmkdm=N358105&layout=default"
    val html = request(page, "$JW/xtgl/index_initMenu.html?jsdm=xs").academicBody()
    if ("考试" !in html) throw SchoolError("考试页面不可用，请重新登录")
    val items = mutableListOf<Exam>()
    for (p in 1..10) {
        val params = "xnm=${term.year}&xqm=${term.code}&queryModel.showCount=100&queryModel.currentPage=$p" +
            "&queryModel.sortName=&queryModel.sortOrder=asc"
        val body = request("$EXAMS?doType=query&gnmkdm=N358105",page,params).academicBody()
        val json = runCatching { JSONObject(body) }.getOrNull() ?: throw SchoolError("考试列表格式异常，保留原记录")
        val rows = parseExamPage(json,term)
        items.addAll(rows)
        val total = json.optInt("totalResult",-1)
        if (total >= 0 && items.size==total) return items
        if (total < 0 && p >= json.optInt("totalPage",1)) return items
        if (rows.isEmpty()) break
    }
    throw SchoolError("考试列表不完整，保留原记录")
}

internal fun adjustmentRows(html: String): List<String> {
    // School embeds jqGrid rows directly in modelList. Read data only, never execute scripts.
    val marker = Regex("""\b(?:var|let|const)\s+modelList\s*=\s*(?:eval\s*\(\s*)?(?=\[)""").find(html)
    if (marker != null) {
        val data = runCatching {
            org.json.JSONTokener(html.substring(marker.range.last+1)).nextValue() as org.json.JSONArray
        }.getOrNull() ?: throw SchoolError("调课记录格式异常")
        if (data.length()==0) throw SchoolError("暂无调课记录")
        return List(data.length()) { i ->
            val r = data.getJSONObject(i)
            fun value(k: String) = if (r.isNull(k)) "" else r.optString(k).trim()
            fun detail(prefix: String): String {
                val day = value(prefix+"xqj")
                val weekday = day.toIntOrNull()?.takeIf { it in 1..7 }?.let(::weekday) ?: day
                val section = value(prefix+"jc").let { if (it.isEmpty() || "节" in it) it else it+"节" }
                return listOf(value(prefix+"zcd"),weekday,section,value(prefix+"cdmc"),value(prefix+"jsxm"))
                    .filter { it.isNotEmpty() }.joinToString("  ")
            }
            val before = detail("y")
            val after = detail("x")
            if (before.isBlank() && after.isBlank()) throw SchoolError("调课记录不完整")
            listOf(value("tklxmc"),"原  "+before.ifEmpty { "无" },"现  "+after.ifEmpty { "无" },
                value("tkyy"),value("tksm")).filter { it.isNotBlank() }.joinToString("\n")
        }
    }
    val safe = html.replace(Regex("""(?is)<(script|style)\b.*?</\1>"""),"")
    val tr = Regex("""(?is)<tr\b[^>]*>(.*?)</tr>""")
    val td = Regex("""(?is)<t[dh]\b[^>]*>(.*?)</t[dh]>""")
    val result = tr.findAll(safe).map { row ->
        td.findAll(row.groupValues[1]).map { cell ->
            cell.groupValues[1].replace(Regex("<[^>]*>")," ").replace("&nbsp;"," ")
                .replace("&amp;","&").replace(Regex("""\s+""")," ").trim()
        }.filter { it.isNotBlank() }.joinToString("  ·  ")
    }.filter { it.isNotBlank() }.toList()
    if (result.size<2 || result.none { "调课" in it || "周次" in it || "节次" in it })
        throw SchoolError("暂未获取到调课记录")
    return result
}

internal suspend fun Transport.adjustment(id: String): List<String> {
    val form = "jxb_id=" + URLEncoder.encode(id, "UTF-8")
    return adjustmentRows(request("$JW/kbdy/xskbdy_cxJxbtkjlView.html?gnmkdm=N253508", PAGE, form).academicBody())
}
