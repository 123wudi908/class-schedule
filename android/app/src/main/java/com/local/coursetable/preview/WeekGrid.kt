package com.local.coursetable.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
    val times = table.sectionTimes
    val today = table.now.toLocalDate()
    val stacks = entries.associateWith { it.stackSize(entries) }
    val lanes = (1..7).map { day ->
        entries.filter { it.course.dayOfWeek == day && stacks[it] == 1 }
            .maxOfOrNull { it.columnCount } ?: 1
    }
    val rail = 43.dp * scale.coerceAtMost(1.4f)
    val line = Color(0xFFE6E3DA)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val unit = (maxWidth - rail) / lanes.sum().toFloat()
        val heading = 48.dp * scale
        val base = maxOf(86.dp * scale, (maxHeight - heading) / times.size.toFloat())
        val heights = times.indices.map { row ->
            val count = entries.filter { it.startRow == row }.maxOfOrNull { stacks.getValue(it) } ?: 1
            maxOf(base, 67.dp * scale * count.toFloat())
        }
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
                        .background(if (active) teal else Color.Transparent, RoundedCornerShape(9.dp)),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(if (dayWidth < 24.dp * scale) label.last().toString() else label,
                        color = if (active) Color.White else muted,
                        fontSize = 11.sp, lineHeight = 17.sp, maxLines = 1)
                    Text(date?.dayOfMonth?.toString() ?: "–", color = if (active) Color.White else teal,
                        fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold)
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
                            Text("${block.startSection}–${block.endSection}", color = teal,
                                fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            Text("${block.start}\n${block.end}", color = muted,
                                lineHeight = 14.sp, fontSize = 10.sp, textAlign = TextAlign.Center)
                        }
                    }
                }
                lanes.forEachIndexed { dayIndex, count ->
                    val width = unit * count.toFloat()
                    val tint = if (table.date(week, dayIndex + 1) == today) Color(0xFFF0F5F0) else paper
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
            onDismissRequest = { day = null }, containerColor = paper,
            title = { Text("${weekday(selected)}  ${table.date(week, selected) ?: ""}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (lessons.isEmpty()) Text("当天暂无课程")
                    lessons.forEach { lesson ->
                        val course = lesson.course
                        Column(Modifier.fillMaxWidth().clickable {
                            day = null
                            show(lesson)
                        }.padding(vertical = 9.dp)) {
                            Text(course.name, color = teal, fontWeight = FontWeight.Bold)
                            Text("${times[lesson.startRow].start}–${times[lesson.endRow].end}  " +
                                "${course.room.ifBlank { "待定" }}  ${course.teacher.ifBlank { "待定" }}")
                            if (lesson.conflict) Text("节次冲突", color = danger)
                            if (lesson.ongoing) Text("正在上课", color = teal)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { day = null }) { Text("关闭") } }
        )
    }
}

private val swatches = listOf(
    Color(0xFFE4EAE7) to Color(0xFF25443C),
    Color(0xFFE8E7EF) to Color(0xFF3A3853),
    Color(0xFFF0E8E5) to Color(0xFF573029),
    Color(0xFFEDEAE1) to Color(0xFF4C4530),
    Color(0xFFE3EBEF) to Color(0xFF2B4450),
    Color(0xFFF0E5EA) to Color(0xFF54313F)
)

@Composable
private fun Lesson(entry: Entry, width: Dp, height: Dp, modifier: Modifier, onTap: () -> Unit) {
    val course = entry.course
    val (bg, fg) = swatches[(course.name.hashCode() and Int.MAX_VALUE) % swatches.size]
    val ink = if (entry.ongoing) Color.White else fg
    val room = course.room.ifBlank { "待定" }
    val teacher = course.teacher.ifBlank { "待定" }
    val status = listOfNotNull(if (entry.ongoing) "进行中" else null, if (entry.conflict) "冲突" else null)
        .joinToString(" ")
    val shape = RoundedCornerShape(7.dp)
    val scale = LocalDensity.current.fontScale
    val spacious = height >= 98.dp * scale || width >= 70.dp * scale
    val narrow = width < 53.dp * scale
    val name = if (narrow && course.name.length == 4) {
        course.name.take(2) + "\n" + course.name.drop(2)
    } else course.name
    val shortCard = height < 80.dp * scale
    val location = if (shortCard && narrow) room.substringAfterLast(' ') else room
    Column(
        modifier.padding(horizontal = 1.dp, vertical = 2.dp).clip(shape)
            .background(if (entry.ongoing) teal else bg)
            .then(if (entry.conflict) Modifier.border(1.dp, danger, shape) else Modifier)
            .clickable(onClickLabel = "查看课程详情", onClick = onTap)
            .semantics { contentDescription = "${course.name}，$room，$teacher，$status" }
            .padding(horizontal = 2.dp, vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (status.isNotEmpty()) {
            Text(status, color = if (entry.ongoing) ink else danger,
                fontWeight = FontWeight.Bold, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1)
        }
        Text(name, color = ink, fontWeight = FontWeight.Bold,
            fontSize = if (width > 60.dp) 13.sp else 11.sp, lineHeight = 15.sp,
            textAlign = TextAlign.Center, maxLines = if (spacious) 4 else 2, overflow = TextOverflow.Ellipsis)
        Text(location, color = ink, fontSize = 10.sp, lineHeight = 13.sp, textAlign = TextAlign.Center,
            maxLines = if (shortCard) 1 else 2, overflow = TextOverflow.Ellipsis)
        if (spacious || (status.isEmpty() && height > 80.dp * scale)) {
            Text(teacher, color = ink, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun weekText(weeks: List<Int>): String {
    val step = weeks.getOrNull(1)?.minus(weeks.first()) ?: 0
    if (step in 1..2 && weeks.zipWithNext().all { (a, b) -> b - a == step }) {
        val parity = if (step == 1) "" else if (weeks.first() % 2 == 0) "（双周）" else "（单周）"
        return "${weeks.first()}–${weeks.last()} 周$parity"
    }
    return weeks.joinToString("、") + " 周"
}

@Composable
internal fun CourseDialog(table: Timetable, week: Int, entry: Entry, dismiss: () -> Unit) {
    val course = entry.course
    val date = table.date(week, course.dayOfWeek)
    val blocks = table.sectionTimes.subList(entry.startRow, entry.endRow + 1)
    AlertDialog(
        onDismissRequest = dismiss, containerColor = paper,
        title = { Text(course.name, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (entry.ongoing) Text("正在上课", color = teal)
                if (entry.conflict) Text("与其他课程节次冲突", color = danger)
                Text("${date ?: "日期待定"}  ${weekday(course.dayOfWeek)}  ·  第 $week 周")
                Text("节次    第 ${course.startSection}–${course.endSection} 节")
                Text("作息    " + blocks.joinToString("、") { "${it.start}–${it.end}" })
                Text("教室    ${course.room.ifBlank { "待定" }}")
                Text("教师    ${course.teacher.ifBlank { "待定" }}")
                Text("周次    ${weekText(course.weeks)}")
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("关闭") } }
    )
}
