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
    var week by rememberSaveable(state.week) { mutableIntStateOf(state.week) }
    ModalBottomSheet(onDismissRequest = close, containerColor = paper,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, fontSize = 22.sp)
            when (title) {
                "学期管理" -> {
                    for (term in state.saved) SettingLine(term.label, if (term==state.term) "当前" else "切换",
                        enabled=term!=state.term) { close(); model.switchTo(term) }
                    TextButton(onClick={close(); model.openSchool()}) {
                        Text(if (state.signedIn) "查询教务学期" else "微信登录并查询学期")
                    }
                }
                "考试安排" -> {
                    if (table.examsUpdated.isNotEmpty()) Text("更新于 ${table.examsUpdated}", color = muted)
                    if (state.signedIn) Button(onClick = { close(); model.queryExams() }) { Text("查询本学期考试") }
                    else Text("登录后可更新考试安排", color = muted)
                    if (table.exams.isEmpty() && table.examsUpdated.isNotBlank()) Text("暂无考试")
                    var expanded by rememberSaveable { mutableStateOf(false) }
                    val exams = table.exams.sortedBy { it.at ?: java.time.LocalDateTime.MAX }
                    val (past, remaining) = exams.partition { it.at?.isBefore(table.now) == true }
                    if (past.isNotEmpty()) TextButton(onClick={expanded=!expanded}) {
                        Text("已开考（${past.size}）" + if (expanded) "收起" else "展开")
                    }
                    for (exam in remaining + if (expanded) past else emptyList()) {
                        HorizontalDivider(color=hairline)
                        Text(exam.name, fontSize=18.sp)
                        Text(exam.countdown(table), color=accent)
                        Text(exam.time + "  " + exam.room)
                        if (exam.note.isNotEmpty()) Text(exam.note, color=muted)
                    }
                }
                "课表变更" -> {
                    Text("最近变更 · ${table.changesAt.ifBlank { state.updated }}", color=muted)
                    if (table.changes.isEmpty()) Text("暂无课表变更")
                    table.changes.forEach { Text(it, color=if (it.startsWith("新")) accent else muted) }
                }
                "空闲时间" -> {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                        TextButton(enabled=week>1,onClick={week--}) { Text("上一周") }
                        TextButton(onClick={week=state.week}) { Text("第 $week 周") }
                        TextButton(enabled=week<table.lastWeek,onClick={week++}) { Text("下一周") }
                    }
                    for (day in 1..7) {
                        val date = table.date(week, day)
                        Row(Modifier.fillMaxWidth()) {
                            Text(weekday(day) + "  " + date?.shortDate().orEmpty(), Modifier.width(110.dp),
                                color=if (date == table.now.toLocalDate()) accent else muted)
                            Text(table.freeTimeDetails(week, day))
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
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    if (editing == null) {
        Button(onClick={editing=""}) { Text("添加课程") }
        for (course in table.courses.filter { it.personal }) {
            SettingLine(course.name, weekday(course.dayOfWeek)+"  ${course.startSection}–${course.endSection} 节") {
                editing = course.toString()
            }
        }
        return
    }
    val index = table.courses.indexOfFirst { it.personal && it.toString() == editing }
    TextButton(onClick={editing=null}) { Text("返回课程列表") }
    if (index < 0 && editing != "") { Text("课程已变化，请重新选择"); return }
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
        @Composable fun RowScope.section(title:String, value:Int, min:Int, select:(Int)->Unit) {
            var open by remember { mutableStateOf(false) }
            Box(Modifier.weight(1f)) {
                OutlinedButton(onClick={open=true}) { Text("$title · $value") }
                DropdownMenu(open, {open=false}) {
                    for (n in min..12) DropdownMenuItem(text={Text("第 $n 节")}, onClick={select(n); open=false})
                }
            }
        }
        section("开始节",a,1) { first=it.toString(); last=maxOf(it,b).toString() }
        section("结束节",b,a) { last=it.toString() }
    }
    Row {
        listOf("全选","单周","双周").forEachIndexed { i,label ->
            TextButton(onClick={ weeks=(1..table.lastWeek).filter { i==0 || it%2==i%2 }.joinToString(",") }) { Text(label) }
        }
    }
    for (group in (1..table.lastWeek).chunked(6)) Row {
        for (n in group) {
            TextButton(modifier=Modifier.weight(1f), contentPadding=PaddingValues(0.dp), onClick={
                weeks=(if (n in chosen) chosen-n else chosen+n).sorted().joinToString(",")
            }, colors=ButtonDefaults.textButtonColors(containerColor=if(n in chosen) soft else paper)) { Text("$n",color=if(n in chosen) accent else muted) }
        }
    }
    if (chosen.isEmpty()) Text("请至少选择一周",color=danger)
    if (valid && table.courses.withIndex().any { (i,c) -> i != index && day==c.dayOfWeek &&
            a<=c.endSection && b>=c.startSection && chosen.any { it in c.weeks } }) Text("与已有课程冲突，保存后将并列显示", color=danger)
    Button(enabled=valid, onClick={
        val c = Course(name.trim(), teacher.trim(), room.trim(), day, a, b, chosen, campus,
            table.courses.firstOrNull { it.campusId==campus }?.campus.orEmpty(), personal=true)
        model.editPersonal(index, c)
        close()
    }) { Text(if (original == null) "添加" else "保存修改") }
    var deleting by remember { mutableStateOf(false) }
    if (original!=null) TextButton(onClick={ if (deleting) { model.editPersonal(index,null); close() } else deleting=true }) {
        Text(if(deleting) "确认删除" else "删除课程",color=danger)
    }
}

internal fun Timetable.freeTimeDetails(week:Int, day:Int):String {
    val summary=freeTimes(week,day)
    if (!summary.endsWith(" 节")) return summary
    return summary.removeSuffix(" 节").split("、").joinToString("\n") { range ->
        val parts=range.split("–")
        val start=primaryTimes.firstOrNull { it.startSection==parts.first().toInt() }
        val end=primaryTimes.firstOrNull { it.endSection==parts.last().toInt() }
        if (start==null || end==null) "第 $range 节" else "${start.start}–${end.end}  ·  第 $range 节"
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
