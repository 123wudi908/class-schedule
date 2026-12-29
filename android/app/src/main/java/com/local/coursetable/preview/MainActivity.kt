package com.local.coursetable.preview

import android.os.Bundle
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate

internal val accent @Composable get() = MaterialTheme.colorScheme.primary
internal val ink @Composable get() = MaterialTheme.colorScheme.onSurface
internal val paper @Composable get() = MaterialTheme.colorScheme.surface
internal val muted @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
internal val soft @Composable get() = MaterialTheme.colorScheme.surfaceContainer
internal val hairline @Composable get() = MaterialTheme.colorScheme.outlineVariant
internal val danger @Composable get() = MaterialTheme.colorScheme.error
internal fun LocalDate.shortDate() = "${monthValue}/$dayOfMonth"
internal fun weekday(day: Int) = "周" + "一二三四五六日"[day - 1]

class MainActivity : ComponentActivity() {
    private val model by viewModels<ScheduleViewModel>()

    private var target by mutableStateOf<String?>(null)
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        target = intent.getStringExtra("lesson")
    }

    override fun onStart() {
        SyncJob.foreground = true
        super.onStart()
        model.updates.foreground()
        model.readBackgroundChanges()
        LessonReceiver.refresh(application)
    }
    override fun onStop() {
        super.onStop()
        SyncJob.foreground = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) target = intent.getStringExtra("lesson")
        setContent {
            val appearance by model.appearance.collectAsStateWithLifecycle()
            val dark = appearance.theme == 2 || (appearance.theme == 0 && androidx.compose.foundation.isSystemInDarkTheme())
            LaunchedEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(0) else SystemBarStyle.light(0, 0x66000000)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            val palette = if (dark) darkColorScheme(primary = Color(0xffa8bdff), onPrimary = Color.Black,
                surface = Color(0xff101521), background = Color(0xff101521))
            else lightColorScheme(primary = Color(0xff345ee8), onPrimary = Color.White, surface = Color.White,
                background = Color.White, onSurface = Color(0xff15223d), onSurfaceVariant = Color(0xff64728a),
                surfaceContainer = Color(0xfff3f6fc), outlineVariant = Color(0xffe8edf5), error = Color(0xffc4372b))
            CompositionLocalProvider(LocalTeachers provides appearance.teachers, LocalDark provides dark) {
            MaterialTheme(colorScheme = palette) {
                val state by model.state.collectAsStateWithLifecycle()
                val update by model.updates.latest.collectAsStateWithLifecycle()
                LaunchedEffect(state.term, state.signedIn, state.busy) {
                    if (state.term != null) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        while (true) {
                            model.tick()
                            model.autoRefresh()
                            delay(60_000L - System.currentTimeMillis() % 60_000L)
                        }
                    }
                }
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.safeDrawingPadding(), contentAlignment = Alignment.Center) {
                        when {
                            state.busy && state.table == null -> CircularProgressIndicator()
                            state.table == null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("课表查询", fontSize = 30.sp, fontWeight = FontWeight.Bold)
                                Text(state.error ?: if (state.signedIn) "请选择学期查询课表" else "登录后同步课表，之后可离线查看",
                                    Modifier.padding(vertical = 16.dp), color = muted)
                                Button(onClick = model::openSchool) {
                                    Text(if (state.signedIn) "查询课表" else "微信登录")
                                }
                                if (state.signedIn) TextButton(onClick = { model.logout() }) { Text("退出登录") }
                                TextButton(onClick = model::preferences) { Text("设置"); UpdateBadge(update != null) }
                            }
                            else -> key(state.term) {
                                Schedule(state.table!!, state, model, target) { target = null }
                            }
                        }
                        SchoolPanel(state, model)
                        UpdateNotices(model.updates, ready = !state.busy && state.dialog == null)
                    }
                    }
                }
            }
        }
    }
}

@Composable
private fun Schedule(table: Timetable, state: ScheduleState, model: ScheduleViewModel, target: String?, consumed: () -> Unit) {
    val select = model::selectWeek
    val week = state.week
    val error = state.error
    var picker by rememberSaveable { mutableStateOf(false) }
    var chosen by remember(week) { mutableStateOf<Course?>(null) }
    var preview by remember { mutableStateOf<Lesson?>(null) }
    LaunchedEffect(target, week, state.busy) {
        if (target != null && !state.busy) {
            val day = runCatching { LocalDate.parse(target.substringBefore('/')) }.getOrNull()
            val item = day?.let { table.lessons(it).firstOrNull { l -> l.key == target } }
            if (item != null && item.week != week) select(item.week)
            else {
                chosen = item?.course
                consumed()
            }
        }
    }
    val update by model.updates.latest.collectAsStateWithLifecycle()
    val entries = remember(table, week) { table.entries(week) }
    val current = table.currentWeek
    var menu by remember { mutableStateOf(false) }
    var tool by rememberSaveable { mutableStateOf("") }
    if (tool == "导出课表") ExportWeek(table, week) { tool="" }
    else if (tool.isNotBlank()) ToolsSheet(tool, state, model) { tool = "" }
    val last = table.lastWeek
    val firstDate = table.date(week, 1)
    val range = if (firstDate == null && table.start != null) "本周缺少校历，未安排提醒"
        else if (firstDate == null) "开学日未设置"
        else "${firstDate.shortDate()} – ${firstDate.plusDays(6).shortDate()}"
    Column(
        Modifier.widthIn(max = 1100.dp).fillMaxSize().padding(horizontal = 6.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 9.dp, top = 6.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(onClickLabel = "选择周次") { picker = true }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("第 $week 周", fontWeight = FontWeight.Bold, fontSize = 24.sp, maxLines = 1)
                    Text(" ▾", color = accent, fontSize = 16.sp)
                }
                Text(range, color = muted, fontSize = 12.sp, maxLines = 1)
            }
            WeekArrow("‹", "上一周", week > 1) { select(week - 1) }
            TextButton(onClick = { if (current == null) picker = true else select(current) },
                contentPadding = PaddingValues(horizontal = 10.dp),
                colors = ButtonDefaults.textButtonColors(containerColor = accent.copy(.10f))) {
                Text(if (current == null) "选周" else "本周", fontWeight = FontWeight.SemiBold)
            }
            WeekArrow("›", "下一周", week < last) { select(week + 1) }
            Box {
                IconButton(onClick = { menu = true },
                    modifier = Modifier.semantics { contentDescription = "课表菜单" }) {
                    val color = ink
                    BadgedBox(badge = { UpdateBadge(update != null) }) {
                    Canvas(Modifier.size(24.dp)) {
                        for (i in -1..1) drawCircle(color, 2.dp.toPx(), center + Offset(i * 7.dp.toPx(), 0f))
                    }
                    }
                }
                DropdownMenu(menu, { menu = false }, containerColor = paper, shape = RoundedCornerShape(16.dp),
                    shadowElevation = 4.dp) {
                    Column(Modifier.padding(horizontal=16.dp, vertical=8.dp)) {
                        Text(state.term?.label.orEmpty(), fontSize=14.sp, fontWeight=FontWeight.Medium)
                        Text((if (state.signedIn) "已登录" else "离线查看") +
                            state.updated.takeIf { it.isNotBlank() }?.let { " · " + it.drop(5) + " 更新" }.orEmpty(),
                            color=muted, fontSize=12.sp)
                    }
                    HorizontalDivider(color=hairline)
                    @Composable fun item(label: String, icon: ImageVector, action: () -> Unit = { tool=label }) {
                        DropdownMenuItem(text={ Text(label, fontSize=15.sp) },
                            leadingIcon={Icon(icon,null,Modifier.size(20.dp),tint=muted)},
                            trailingIcon={if (label=="课表变更" && model.unread(table)) Text("新", color=accent)
                                else if (label == "设置") UpdateBadge(update != null)},
                            onClick={menu=false; action()})
                    }
                    if (state.signedIn) item("刷新课表", Icons.Default.Refresh) { state.term?.let { model.query(it,null) } }
                    else item("微信登录", Icons.Default.Person) { model.openSchool() }
                    item("学期管理", Icons.Default.DateRange)
                    HorizontalDivider(color=hairline)
                    item("考试安排", Icons.AutoMirrored.Filled.List)
                    item("课表变更", Icons.Default.Notifications) { model.markChangesRead(); tool="课表变更" }
                    item("自定义课程", Icons.Default.Add)
                    HorizontalDivider(color=hairline)
                    item("导出课表", Icons.Default.Share)
                    item("设置", Icons.Default.Settings) { model.preferences() }
                }
            }
        }
        if (error != null) Text(error, color = danger, fontSize = 13.sp, modifier = Modifier.padding(6.dp))
        table.calendarWarning?.let { Text(it, color = danger, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 6.dp)) }
        state.suggested?.takeIf { state.signedIn }?.let { term ->
            TextButton(onClick = { model.query(term, null) }) { Text("切换到教务当前学期 · " + term.label) }
        }
        NextLine(table) { preview = it }
        val pager = rememberPagerState(initialPage = week - 1) { last }
        // External jumps (today, date selector, notification) and swipes share one week.
        LaunchedEffect(week, last, state.busy) {
            if (state.busy) return@LaunchedEffect
            val page = (week - 1).coerceIn(0, last - 1)
            if (pager.currentPage != page) {
                // A touch can interrupt the animation without cancelling the page observer.
                launch {
                    if (kotlin.math.abs(page - pager.currentPage) == 1)
                        pager.animateScrollToPage(page, animationSpec = tween(230))
                    else pager.scrollToPage(page)
                }.join()
            }
            snapshotFlow { if (pager.isScrollInProgress) null else pager.settledPage }.collect { settled ->
                if (settled != null && settled + 1 != week) select(settled + 1)
            }
        }
        HorizontalPager(
            state = pager, modifier = Modifier.fillMaxWidth().weight(1f),
            pageSpacing = 8.dp, userScrollEnabled = !state.busy
        ) { page ->
            val pageWeek = page + 1
            val items = remember(table, pageWeek) { table.entries(pageWeek) }
            WeekGrid(table, pageWeek, items) {
                if (pageWeek == week && !pager.isScrollInProgress) chosen = it.course
            }
        }
    }
    if (picker) {
        AlertDialog(
            onDismissRequest = { picker = false },
            containerColor = paper,
            shape = RoundedCornerShape(14.dp),
            title = { Text("选择周次", fontSize = 18.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text((state.term?.label ?: "课表") + "  ·  ${table.now.toLocalDate()}",
                        color = muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 6.dp))
                    table.warnings.forEach { Text(it, color = danger) }
                    (1..last).chunked(5).forEach { weeks ->
                        Row {
                            weeks.forEach { number ->
                                TextButton(
                                    modifier = Modifier.weight(1f)
                                        .background(if (number == week) ink else Color.Transparent, RoundedCornerShape(8.dp)),
                                    contentPadding = PaddingValues(0.dp),
                                    onClick = { picker = false; select(number) }
                                ) {
                                    Text("$number", color = if (number == week) paper else ink)
                                }
                            }
                        }
                    }
                }
            },
            dismissButton = {
                Text("更新于 " + state.updated, color = muted, fontSize = 12.sp)
            },
            confirmButton = {
                TextButton(onClick = { picker = false },
                    colors = ButtonDefaults.textButtonColors(contentColor = ink)) { Text("关闭") }
            }
        )
    }
    preview?.let { lesson ->
        table.entries(lesson.week).firstOrNull { it.course == lesson.course }?.let {
            CourseDialog(table, lesson.week, it, state.signedIn, { c -> preview=null; model.adjustments(c) }) { preview=null }
        }
    }
    entries.firstOrNull { it.course == chosen }?.let {
        CourseDialog(table, week, it, state.signedIn, { c -> chosen = null; model.adjustments(c) }) { chosen = null }
    }
}

@Composable
private fun WeekArrow(glyph: String, label: String, enabled: Boolean, action: () -> Unit) {
    IconButton(onClick = action, enabled = enabled, modifier = Modifier.semantics { contentDescription = label }) {
        Text(glyph, fontSize = 28.sp, lineHeight = 32.sp, color = if (enabled) ink else muted.copy(alpha = .4f))
    }
}

@Composable
private fun NextLine(table: Timetable, onClick: (Lesson) -> Unit) {
    val (next, lesson) = remember(table) { table.displayStatus() }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp)
            .background(soft, RoundedCornerShape(14.dp))
            .clickable(enabled=lesson!=null) { lesson?.let(onClick) }
            .padding(horizontal = 12.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val blue = accent
        Canvas(Modifier.size(17.dp)) {
            val w = 1.6.dp.toPx()
            drawCircle(blue, size.width / 2 - w, style = Stroke(w))
            drawLine(blue, center, center - Offset(0f, 4.dp.toPx()), w)
            drawLine(blue, center, center + Offset(3.dp.toPx(), 2.dp.toPx()), w)
        }
        Text(next.label, color = accent, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
        Text(next.content, Modifier.weight(1f), fontSize = 13.sp, fontWeight = FontWeight.Medium,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (next.time.isNotEmpty()) Text(next.time, color = accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}
