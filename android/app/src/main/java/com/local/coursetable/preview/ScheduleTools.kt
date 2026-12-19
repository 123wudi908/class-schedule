package com.local.coursetable.preview

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Duration

internal fun Exam.countdown(table: Timetable): String {
    val start = at ?: return "时间待确认"
    val minutes = Duration.between(table.now, start).toMinutes()
    return when {
        minutes < 0 -> "已开始"
        minutes == 0L -> "现在开考"
        minutes < 60 -> "还有 $minutes 分钟"
        minutes < 1440 -> "还有 ${minutes/60} 小时 ${minutes%60} 分钟"
        else -> "还有 ${minutes/1440} 天 ${minutes%1440/60} 小时"
    }
}

internal fun Timetable.freeTimes(week: Int, day: Int): String {
    val busy = courses.filter { week in it.weeks && it.dayOfWeek == day }
    val free = (1..12).filter { n -> busy.none { n in it.startSection..it.endSection } }
    if (free.isEmpty()) return "全天有课"
    if (free.size == 12) return "全天无课"
    val groups = mutableListOf<IntRange>()
    for (n in free) {
        if (groups.lastOrNull()?.last == n-1) groups.add(groups.removeAt(groups.lastIndex).first..n)
        else groups.add(n..n)
    }
    return groups.joinToString("、") { if (it.first == it.last) "${it.first}" else "${it.first}–${it.last}" } + " 节"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ToolsSheet(title: String, state: ScheduleState, model: ScheduleViewModel, close: () -> Unit) {
    val table = state.table ?: return
    val week = state.week
    ModalBottomSheet(onDismissRequest = close, containerColor = paper,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, fontSize = 22.sp)
            when (title) {
                "考试安排" -> {
                    if (table.examsUpdated.isNotEmpty()) Text("更新于 ${table.examsUpdated}", color = muted)
                    if (state.signedIn) Button(onClick = { close(); model.queryExams() }) { Text("查询本学期考试") }
                    else Text("登录后可更新考试安排", color = muted)
                    if (table.exams.isEmpty() && table.examsUpdated.isNotBlank()) Text("暂无考试")
                    for (exam in table.exams.sortedBy { it.at ?: java.time.LocalDateTime.MAX }) {
                        HorizontalDivider(color=hairline)
                        Text(exam.name, fontSize=18.sp)
                        Text(exam.countdown(table), color=accent)
                        Text(exam.time + "  " + exam.room)
                        if (exam.note.isNotEmpty()) Text(exam.note, color=muted)
                    }
                }
                "课表变更" -> {
                    Text("最近一次同步 · ${state.updated}", color=muted)
                    if (table.changes.isEmpty()) Text("本次没有检测到变更")
                    table.changes.forEach { Text(it, color=if (it.startsWith("新")) accent else muted) }
                }
                "空闲时间" -> {
                    Text("第 $week 周 · 未排课节次", color=muted)
                    for (day in 1..7) {
                        val date = table.date(week, day)
                        Row(Modifier.fillMaxWidth()) {
                            Text(weekday(day) + "  " + date?.shortDate().orEmpty(), Modifier.width(110.dp),
                                color=if (date == table.now.toLocalDate()) accent else muted)
                            Text(table.freeTimes(week, day))
                        }
                    }
                }
                "自定义课程" -> EditCourse(table, week, model, close)
            }
            TextButton(onClick = close) { Text("关闭") }
        }
    }
}

@Composable
private fun EditCourse(table: Timetable, week: Int, model: ScheduleViewModel, close: () -> Unit) {
    var index by rememberSaveable { mutableIntStateOf(-1) }
    if (table.courses.any { it.personal }) Text("可在下方选择已有课程进行编辑或删除", color=muted, fontSize=13.sp)
    val original = table.courses.getOrNull(index)?.takeIf { it.personal }
    var name by rememberSaveable(index) { mutableStateOf(original?.name.orEmpty()) }
    var room by rememberSaveable(index) { mutableStateOf(original?.room.orEmpty()) }
    var teacher by rememberSaveable(index) { mutableStateOf(original?.teacher.orEmpty()) }
    var day by rememberSaveable(index) { mutableIntStateOf(original?.dayOfWeek ?: table.now.dayOfWeek.value) }
    var first by rememberSaveable(index) { mutableStateOf((original?.startSection ?: 1).toString()) }
    var last by rememberSaveable(index) { mutableStateOf((original?.endSection ?: 2).toString()) }
    var weeks by rememberSaveable(index) { mutableStateOf(original?.weeks?.joinToString(",") ?: week.toString()) }
    var campus by rememberSaveable(index) { mutableStateOf(original?.campusId ?: table.campuses.firstOrNull().orEmpty()) }
    val a = first.toIntOrNull() ?: 0
    val b = last.toIntOrNull() ?: 0
    val chosen = parseWeekInput(weeks, table.lastWeek)
    val valid = name.isNotBlank() && chosen.isNotEmpty() && a in 1..12 && b in a..12
    OutlinedTextField(name, { name=it.take(80) }, label={ Text("名称") }, singleLine=true)
    OutlinedTextField(room, { room=it.take(80) }, label={ Text("地点") }, singleLine=true)
    OutlinedTextField(teacher, { teacher=it.take(40) }, label={ Text("教师（可选）") }, singleLine=true)
    if (table.campuses.size > 1) for (id in table.campuses) {
        FilterChip(campus == id, { campus=id }, { Text(table.courses.first { it.campusId==id }.campus.ifBlank { id.ifBlank { "默认" } }) })
    }
    Row {
        for (n in 1..7) TextButton(onClick={ day=n }, modifier=Modifier.weight(1f), contentPadding=PaddingValues(0.dp)) {
            Text(weekday(n).last().toString(), color=if (day==n) accent else muted, fontSize=if (day==n) 22.sp else 15.sp)
        }
    }
    Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(first, { first=it.take(2) }, Modifier.weight(1f), label={ Text("开始节") }, singleLine=true)
        OutlinedTextField(last, { last=it.take(2) }, Modifier.weight(1f), label={ Text("结束节") }, singleLine=true)
    }
    OutlinedTextField(weeks, { weeks=it.take(100) }, label={ Text("周次，如 1-5,7,9") }, isError=chosen.isEmpty())
    if (valid && table.courses.withIndex().any { (i,c) -> i != index && day==c.dayOfWeek &&
            a<=c.endSection && b>=c.startSection && chosen.any { it in c.weeks } }) Text("与已有课程冲突，保存后将并列显示", color=danger)
    Button(enabled=valid, onClick={
        val c = Course(name.trim(), teacher.trim(), room.trim(), day, a, b, chosen, campus,
            table.courses.firstOrNull { it.campusId==campus }?.campus.orEmpty(), personal=true)
        model.editPersonal(index, c)
        close()
    }) { Text(if (original == null) "添加" else "保存修改") }
    var deleting by remember { mutableIntStateOf(-1) }
    table.courses.forEachIndexed { i, course ->
        if (course.personal) Row {
            TextButton(onClick={ index=i }, modifier=Modifier.weight(1f)) { Text("编辑 · " + course.name) }
            TextButton(onClick={ if (deleting==i) { model.editPersonal(i, null); close() } else deleting=i }) {
                Text(if (deleting==i) "确认删除" else "删除", color=danger)
            }
        }
    }
}

internal fun parseWeekInput(text: String, max: Int): List<Int> = runCatching {
    text.replace('，',',').split(',').flatMap {
        val pair = it.trim().split('-')
        require(pair.size in 1..2)
        val a = pair.first().toInt()
        val b = pair.last().toInt()
        require(a in 1..max && b in a..max)
        (a..b).toList()
    }.distinct().sorted()
}.getOrDefault(emptyList())
