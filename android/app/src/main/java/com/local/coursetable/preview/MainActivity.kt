package com.local.coursetable.preview

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.format.DateTimeFormatter

internal val teal = Color(0xFF0F6B5C)
internal val muted = Color(0xFF5F6159)
internal val paper = Color(0xFFFDFCFA)
internal val danger = Color(0xFFA8402F)
internal fun LocalDate.shortDate() = "${monthValue}/$dayOfMonth"
internal fun weekday(day: Int) = "周" + "一二三四五六日"[day - 1]

class MainActivity : ComponentActivity() {
    private val model by viewModels<ScheduleViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(0, 0),
            navigationBarStyle = SystemBarStyle.light(0, 0x66000000)
        )
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(
                primary = teal, background = Color(0xFFF7F6F3), surface = paper,
                onSurface = Color(0xFF1A1B18), error = danger
            )) {
                val state by model.state.collectAsStateWithLifecycle()
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.safeDrawingPadding(), contentAlignment = Alignment.Center) {
                        when {
                            state.busy -> CircularProgressIndicator()
                            state.table == null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(state.error.orEmpty(), color = danger)
                                Button(onClick = { model.load() }) { Text("重试") }
                                TextButton(onClick = { model.load(true) }) { Text("重置演示数据") }
                            }
                            else -> Schedule(state.table!!, state.week, state.error, model::selectWeek) {
                                model.load(true)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Schedule(
    table: Timetable, week: Int, error: String?, select: (Int) -> Unit, reset: () -> Unit
) {
    var picker by rememberSaveable { mutableStateOf(false) }
    var chosen by rememberSaveable(week) { mutableStateOf<Int?>(null) }
    val entries = remember(table, week) { table.entries(week) }
    val current = table.currentWeek
    val enlarged = LocalDensity.current.fontScale > 1.25f
    val last = maxOf(30, current ?: 1)
    val firstDate = table.date(week, 1)
    val range = if (firstDate == null) "开学日未设置"
        else "${firstDate.shortDate()} – ${firstDate.plusDays(6).shortDate()}"
    Column(
        Modifier.widthIn(max = 1100.dp).fillMaxSize().padding(horizontal = 6.dp)
            .pointerInput(week) {
                var drag = 0f
                detectHorizontalDragGestures(
                    onDragStart = { drag = 0f },
                    onDragEnd = {
                        val threshold = 52.dp.toPx()
                        if (drag > threshold) select(week - 1)
                        if (drag < -threshold) select(week + 1)
                    }
                ) { _, delta -> drag += delta }
            }
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(onClickLabel = "选择周次") { picker = true }
                .padding(horizontal = 8.dp, vertical = 5.dp)) {
                Text("第${week}周 ▾", fontWeight = FontWeight.Bold,
                    fontSize = if (enlarged) 15.sp else 20.sp, maxLines = 1)
                Text(range, color = muted, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1)
            }
            WeekArrow("‹", "上一周", week > 1) { select(week - 1) }
            TextButton(
                onClick = { current?.let(select) }, enabled = current != null,
                contentPadding = PaddingValues(horizontal = 6.dp)
            ) {
                Text(when (current) {
                    null -> if (table.start == null) "未设置" else "未开学"
                    week -> "本周"
                    else -> if (enlarged) "回本周" else "回第 ${current} 周"
                }, maxLines = 1)
            }
            WeekArrow("›", "下一周", week < last) { select(week + 1) }
        }
        if (error != null) {
            Text("$error · 重试", color = danger, modifier = Modifier.clickable(onClick = reset).padding(6.dp))
        }
        NextLine(table)
        WeekGrid(table, week, entries) { chosen = it.index }
    }
    if (picker) {
        AlertDialog(
            onDismissRequest = { picker = false },
            containerColor = paper,
            title = { Text("选择周次") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("离线演示  ·  ${table.now.toLocalDate()} ${table.now.toLocalTime()}", color = muted)
                    table.warnings.forEach { Text(it, color = danger) }
                    (1..30).chunked(5).forEach { weeks ->
                        Row {
                            weeks.forEach { number ->
                                TextButton(
                                    modifier = Modifier.weight(1f)
                                        .background(if (number == week) teal else Color.Transparent, RoundedCornerShape(14.dp)),
                                    contentPadding = PaddingValues(0.dp),
                                    onClick = { picker = false; select(number) }
                                ) {
                                    Text("$number", color = if (number == week) Color.White else teal)
                                }
                            }
                        }
                    }
                }
            },
            dismissButton = { TextButton(onClick = { picker = false; reset() }) { Text("重置演示数据") } },
            confirmButton = { TextButton(onClick = { picker = false }) { Text("关闭") } }
        )
    }
    entries.firstOrNull { it.index == chosen }?.let {
        CourseDialog(table, week, it) { chosen = null }
    }
}

@Composable
private fun WeekArrow(glyph: String, label: String, enabled: Boolean, action: () -> Unit) {
    IconButton(onClick = action, enabled = enabled, modifier = Modifier.semantics { contentDescription = label }) {
        Text(glyph, fontSize = 28.sp, lineHeight = 32.sp)
    }
}

@Composable
private fun NextLine(table: Timetable) {
    val next = remember(table) { table.nextCourse() }
    Row(
        Modifier.fillMaxWidth().background(Color(0xFFE4EAE7), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("演示 · 下一节", color = teal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        if (next == null) {
            Text(if (table.start == null) "开学日未设置" else "暂无后续课程", fontSize = 12.sp)
        } else {
            val date = next.at.toLocalDate()
            val day = if (date == table.now.toLocalDate()) "今天" else date.shortDate()
            Text("${next.course.name}  ${next.course.room.ifBlank { "待定" }}", Modifier.weight(1f),
                fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("$day ${next.at.format(DateTimeFormatter.ofPattern("HH:mm"))}", color = muted, fontSize = 12.sp)
        }
    }
}
