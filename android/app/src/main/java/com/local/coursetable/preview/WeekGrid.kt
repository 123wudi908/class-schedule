package com.local.coursetable.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.graphics.lerp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// A group consisting only of single-row lessons can use the full day width.
private fun Entry.stackSize(entries: List<Entry>): Int {
    if (columnCount == 1 || startRow != endRow) return 1
    return if (entries.any {
        it.course.dayOfWeek == course.dayOfWeek && it.startRow != it.endRow &&
            startRow in it.startRow..it.endRow
    }) 1 else columnCount
}

@Composable
internal fun WeekGrid(table: Timetable, week: Int, entries: List<Entry>, show: (Entry) -> Unit) {
    var day by rememberSaveable(week) { mutableStateOf<Int?>(null) }
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val times = table.primaryTimes.gridRows()
    val today = table.now.toLocalDate()
    val stacks = entries.associateWith { it.stackSize(entries) }
    val lanes = (1..7).map { day ->
        entries.filter { it.course.dayOfWeek == day && stacks[it] == 1 }
            .maxOfOrNull { it.columnCount } ?: 1
    }
    val rail = 43.dp * scale.coerceAtMost(1.4f)
    val line = hairline
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val unit = (maxWidth - rail) / lanes.sum().toFloat()
        val heading = 61.dp * scale
        val minimums = times.indices.map { row ->
            val count = entries.filter { it.startRow == row }.maxOfOrNull { stacks.getValue(it) } ?: 1
            if (count > 1) 76.dp * scale * count.toFloat() else 94.dp * scale
        }
        // Reserve space for stacked lessons before sharing the rest across ordinary rows.
        var remaining = maxHeight - heading
        var rows = minimums.size
        for (height in minimums.sortedDescending()) {
            if (rows == 1 || height <= remaining / rows.toFloat()) break
            remaining -= height
            rows--
        }
        val heights = minimums.map { maxOf(it, remaining / rows.toFloat()) }
        val offsets = heights.runningFold(0.dp) { y, height -> y + height }
        Row(Modifier.height(heading), verticalAlignment = Alignment.CenterVertically) {
            Text("节次", Modifier.width(rail), textAlign = TextAlign.Center, color = muted, fontSize = 11.sp)
            lanes.forEachIndexed { index, count ->
                val date = table.date(week, index + 1)
                val active = today == date
                val dayWidth = unit * count.toFloat()
                val label = weekday(index + 1)
                Column(
                    Modifier.width(dayWidth).fillMaxHeight()
                        .clickable(onClickLabel = "查看${label}课程") { day = index + 1 }
                        .padding(horizontal = 1.dp, vertical = 3.dp)
                        .background(if (active) accent.copy(.12f) else Color.Transparent, RoundedCornerShape(13.dp)),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(if (dayWidth < 24.dp * scale) label.last().toString() else label,
                        color = if (active) accent else muted,
                        fontSize = 11.sp, lineHeight = 17.sp, maxLines = 1)
                    Text(date?.dayOfMonth?.toString() ?: "–", color = if (active) accent else ink,
                        fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Box(Modifier.padding(top = heading).fillMaxSize().verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth().height(offsets.last()).background(paper)) {
                Column(Modifier.width(rail)) {
                    times.forEachIndexed { index, block ->
                        Column(
                            Modifier.height(heights[index]).fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text("${block.startSection}–${block.endSection}", color = ink,
                                fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(if (table.campuses.size > 1 && table.customTimes == null) "分校区" else "${block.start}\n${block.end}", color = muted,
                                lineHeight = 14.sp, fontSize = 10.sp, textAlign = TextAlign.Center)
                        }
                    }
                }
                lanes.forEachIndexed { dayIndex, count ->
                    val width = unit * count.toFloat()
                    val tint = if (table.date(week, dayIndex + 1) == today) accent.copy(.035f) else paper
                    Box(Modifier.width(width).fillMaxHeight().background(tint)) {
                        Spacer(Modifier.width(0.5.dp).fillMaxHeight().background(line))
                        entries.filter { it.course.dayOfWeek == dayIndex + 1 }.forEach { entry ->
                            val stack = stacks.getValue(entry)
                            val columns = if (stack > 1) 1 else entry.columnCount
                            val cellWidth = width / columns.toFloat()
                            val cellHeight = (offsets[entry.endRow + 1] - offsets[entry.startRow]) / stack.toFloat()
                            val x = if (stack > 1) 0.dp else cellWidth * entry.column.toFloat()
                            val y = offsets[entry.startRow] + (if (stack > 1) cellHeight * entry.column.toFloat() else 0.dp)
                            Lesson(entry, cellWidth, cellHeight, Modifier.offset(x, y).size(cellWidth, cellHeight)) {
                                show(entry)
                            }
                        }
                    }
                }
            }
            offsets.dropLast(1).forEach {
                Spacer(Modifier.offset(y = it).fillMaxWidth().height(0.5.dp).background(line))
            }
        }
        if (entries.isEmpty()) {
            Text("第 $week 周暂无课程", modifier = Modifier.align(Alignment.Center)
                .padding(top = heading).background(paper, RoundedCornerShape(12.dp)).padding(12.dp), color = muted)
        }
    }
    day?.let { selected ->
        val lessons = entries.filter { it.course.dayOfWeek == selected }.sortedBy { it.course.startSection }
        AlertDialog(
            onDismissRequest = { day = null }, containerColor = paper, shape = RoundedCornerShape(14.dp),
            title = { Text("${weekday(selected)}  ${table.date(week, selected) ?: ""}", fontSize = 18.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (lessons.isEmpty()) Text("当天暂无课程")
                    lessons.forEach { lesson ->
                        val course = lesson.course
                        Column(Modifier.fillMaxWidth().clickable {
                            day = null
                            show(lesson)
                        }.padding(vertical = 9.dp)) {
                            Text(course.name, fontWeight = FontWeight.SemiBold)
                            val schedule = table.slots(course)
                            Text("${schedule.first().start}–${schedule.last().end}  " +
                                "${course.room.ifBlank { "待定" }}  ${course.teacher.ifBlank { "待定" }}",
                                color = muted, fontSize = 13.sp)
                            if (lesson.conflict) Text("节次冲突", color = danger)
                            if (lesson.ongoing) Text("正在上课", fontSize = 13.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { day = null },
                    colors = ButtonDefaults.textButtonColors(contentColor = ink)) { Text("关闭") }
            }
        )
    }
}

private val swatches = listOf(
    Color(0xFFE1ECFF) to Color(0xFF224D97),
    Color(0xFFFFEADD) to Color(0xFF924C24),
    Color(0xFFEDE7FE) to Color(0xFF6042A3),
    Color(0xFFFFE5EB) to Color(0xFF963D5D),
    Color(0xFFDDF5ED) to Color(0xFF136852),
    Color(0xFFDFF1FD) to Color(0xFF1A5E83),
    Color(0xFFE3ECFF) to Color(0xFF395399),
    Color(0xFFE4F2EF) to Color(0xFF206458)
)

@Composable
private fun Lesson(entry: Entry, width: Dp, height: Dp, modifier: Modifier, onTap: () -> Unit) {
    val course = entry.course
    val (light, deep) = swatches[(course.name.hashCode() and Int.MAX_VALUE) % swatches.size]
    val (bg, fg) = if (LocalDark.current) lerp(paper, deep, .38f) to light else light to deep
    val text = if (entry.ongoing) Color.White else fg
    val room = course.room.ifBlank { "待定" }
    val teacher = course.teacher.ifBlank { "待定" }
    val status = listOfNotNull(if (course.adjusted) "调" else null, if (entry.ongoing) "进行中" else null, if (entry.conflict) "冲突" else null)
        .joinToString(" ")
    val shape = RoundedCornerShape(10.dp)
    val scale = LocalDensity.current.fontScale
    val spacious = height >= 98.dp * scale || width >= 70.dp * scale
    val narrow = width < 56.dp * scale
    val name = if (narrow && course.name.length == 4) {
        course.name.take(2) + "\n" + course.name.drop(2)
    } else course.name
    val shortCard = height < 80.dp * scale
    val location = if (shortCard && narrow) room.substringAfterLast(' ') else room.replace(" ", "\n")
    Column(
        modifier.padding(horizontal = 1.dp, vertical = 2.dp).clip(shape)
            .background(if (entry.ongoing) Color(0xFF345EE8) else bg)
            .then(if (entry.conflict) Modifier.border(1.5.dp, danger, shape) else Modifier)
            .clickable(onClickLabel = "查看课程详情", onClick = onTap)
            .semantics { contentDescription = "${course.name}，$room，$teacher，$status" }
            .padding(horizontal = 2.dp, vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (status.isNotEmpty()) {
            Text(status, color = if (entry.ongoing) Color.White else danger,
                fontWeight = FontWeight.Bold, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1)
        }
        Text(name, color = text, fontWeight = FontWeight.SemiBold,
            fontSize = if (width > 60.dp) 14.sp else 12.sp, lineHeight = 16.sp,
            textAlign = TextAlign.Center, maxLines = if (spacious) 4 else 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(if (shortCard) 1.dp else 5.dp))
        Text(location, color = text.copy(alpha = .88f), fontSize = if (shortCard) 10.sp else 11.sp, lineHeight = 14.sp, textAlign = TextAlign.Center,
            maxLines = if (shortCard) 1 else 2, overflow = TextOverflow.Ellipsis)
        if (LocalTeachers.current && height >= (if (status.isEmpty()) 94.dp else 109.dp) * scale) {
            Text(teacher, color = text.copy(alpha = .78f), fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
}

internal fun weekText(weeks: List<Int>): String {
    val step = weeks.getOrNull(1)?.minus(weeks.first()) ?: 0
    if (step in 1..2 && weeks.zipWithNext().all { (a, b) -> b - a == step }) {
        val parity = if (step == 1) "" else if (weeks.first() % 2 == 0) "（双周）" else "（单周）"
        return "${weeks.first()}–${weeks.last()} 周$parity"
    }
    return weeks.joinToString("、") + " 周"
}

@Composable
private fun Field(label: String, value: String) {
    Row {
        Text(label, Modifier.width(48.dp), color = muted, fontSize = 14.sp)
        Text(value, Modifier.weight(1f), fontSize = 14.sp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CourseDialog(table: Timetable, week: Int, entry: Entry, signedIn: Boolean, adjustments: (Course) -> Unit, dismiss: () -> Unit) {
    val course = entry.course
    val date = table.date(week, course.dayOfWeek)
    val blocks = table.slots(course)
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = paper,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)
            .padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(15.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(course.name, Modifier.weight(1f), fontSize = 24.sp, fontWeight = FontWeight.Bold)
                TextButton(onClick = dismiss) { Text("关闭") }
            }
            if (entry.conflict) Text("与其他课程节次冲突", color = danger)
            Column(Modifier.fillMaxWidth().background(accent.copy(.09f), RoundedCornerShape(18.dp)).padding(17.dp)) {
                Text((if (entry.ongoing) "正在上课  ·  " else "") + "第 $week 周  ${weekday(course.dayOfWeek)}  " +
                    (date?.shortDate() ?: ""), color = accent, fontSize = 13.sp)
                Spacer(Modifier.height(5.dp))
                Text(blocks.joinToString("、") { "${it.start} – ${it.end}" }, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
            }
            if (course.personal) Text("自定义课程", color=accent)
            if (course.adjusted) {
                if (course.classId.isBlank()) Text("有调课 · 刷新课表后查看记录", color=accent)
                else if (!signedIn) Text("有调课 · 登录后查看记录", color=accent)
                else TextButton(onClick={ adjustments(course) }) { Text("查看调课详情") }
            }
            if (course.campus.isNotBlank()) Field("校区", course.campus)
            androidx.compose.foundation.text.selection.SelectionContainer {
                Field("教室", course.room.ifBlank { "待定" })
            }
            Field("教师", course.teacher.ifBlank { "待定" })
            HorizontalDivider(color = hairline)
            Field("节次", "第 ${course.startSection}–${course.endSection} 节")
            Field("周次", weekText(course.weeks))
        }
    }
}
