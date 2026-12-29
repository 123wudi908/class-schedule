package com.local.coursetable.preview

import android.app.*
import android.app.job.*
import android.appwidget.AppWidgetManager
import android.content.*
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDateTime
import java.time.ZoneId

internal val schoolZone = ZoneId.of("Asia/Shanghai")
internal fun LocalDateTime.epoch() = atZone(schoolZone).toInstant().toEpochMilli()
internal fun Context.options() = getSharedPreferences("appearance", 0)
internal fun Context.exactAllowed() = Build.VERSION.SDK_INT < 31 ||
    getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

// Local-only safety net for devices without an installed widget. Never contacts school servers.
class ReminderRepairJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        LessonReceiver.refresh(application) { jobFinished(params, false) }
        return true
    }
    override fun onStopJob(params: JobParameters) = false
}

private fun Context.repairSchedule(enabled: Boolean) {
    val jobs = getSystemService(JobScheduler::class.java)
    val id = 260
    if (enabled && jobs.getPendingJob(id) == null) {
        check(jobs.schedule(JobInfo.Builder(id, ComponentName(this, ReminderRepairJob::class.java))
            .setPeriodic(3600000L).setPersisted(true).build()) == JobScheduler.RESULT_SUCCESS)
    } else if (!enabled && jobs.getPendingJob(id) != null) jobs.cancel(id)
}

class NextWidget : LessonReceiver()
class TodayWidget : LessonReceiver()
open class LessonReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        refresh(context, intent.getIntExtra("test", 0)) { result.finish() }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val mutex = Mutex()
        fun refresh(context: Context, test: Int = 0, rebuildCalendar: Boolean = false, finish: () -> Unit = {}) {
            val app = context.applicationContext as Application
            scope.launch {
                try { mutex.withLock {
                    if (test != 0) safely("测试") { app.testNotice(test) }
                    app.render(rebuildCalendar)
                } }
                catch (_: Exception) { android.util.Log.w("Schedule", "本地提醒更新失败") }
                finally { finish() }
            }
        }
    }
}

private fun Context.openLesson(lesson: Lesson? = null): PendingIntent {
    val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
    lesson?.let { intent.putExtra("lesson", it.key) }
    return PendingIntent.getActivity(this, lesson?.key?.hashCode() ?: 0, intent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

private fun Context.widget(plan: LessonPlan?, table: Timetable?, limit: Int): RemoteViews {
    val display = table?.displayStatus()
    val item = display?.second
    val day = table?.now?.toLocalDate()
    val title = if (day == null) "课表查询" else
        if (item != null && item.date != day) display.first.label else "${day.shortDate()}  ${weekday(day.dayOfWeek.value)}   ·   ${display?.first?.label.orEmpty()}"
    return RemoteViews(packageName, R.layout.schedule_widget).apply {
        setTextViewText(R.id.headline, title)
        // A launcher may retain RemoteViews after the deadline. Show an absolute time.
        val label = table?.let { item?.boundaryLabel(it.now) }
        setViewVisibility(R.id.remaining, if (label == null) View.GONE else View.VISIBLE)
        setTextViewText(R.id.remaining, label.orEmpty())
        setTextViewText(R.id.subject, item?.course?.name ?: if (table == null) "打开课表" else plan?.label)
        if (item == null && day != null) setTextViewText(R.id.headline, "${day.shortDate()}  ${weekday(day.dayOfWeek.value)}")
        setTextViewText(R.id.location, item?.let { "${it.range}   ${it.room}" }
            ?: table?.nextCourse()?.let { "下次  ${it.at.toLocalDate().shortDate()} ${it.at.toLocalTime()}  ${it.course.name}" }
            ?: "点击查看整周课表")
        setOnClickPendingIntent(R.id.panel, openLesson(item))
        setOnClickPendingIntent(R.id.refresh, PendingIntent.getBroadcast(this@widget, 98,
            Intent(this@widget, LessonReceiver::class.java), PendingIntent.FLAG_IMMUTABLE))
        removeAllViews(R.id.day_list)
        setViewVisibility(R.id.day_list, if (limit > 0) View.VISIBLE else View.GONE)
        val rows = plan?.today.orEmpty()
        val offset = (rows.indexOf(item) - 1).coerceIn(0, (rows.size - limit).coerceAtLeast(0))
        for (lesson in rows.drop(offset).take(limit)) {
            addView(R.id.day_list, RemoteViews(packageName, R.layout.lesson_row).apply {
                setTextViewText(R.id.lesson_row, "${lesson.begin.toLocalTime()}   ${lesson.course.name}  ·  ${lesson.room}")
                if (lesson == item) setTextColor(R.id.lesson_row, 0xff345ee8.toInt())
                setOnClickPendingIntent(R.id.lesson_row, openLesson(lesson))
            })
        }
    }
}

private const val TEST_ID = 99

private fun Context.schedule(id: Int, time: LocalDateTime?, wake: Boolean = false): Boolean {
    val alarms = getSystemService(AlarmManager::class.java)
    val intent = Intent(this, LessonReceiver::class.java)
    if (id == TEST_ID) intent.putExtra("test", 2)
    val operation = PendingIntent.getBroadcast(this, id, intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    if (time == null) { alarms.cancel(operation); return false }
    val at = time.epoch()
    if (id == 0 && !wake) {
        // Refresh the visible timetable on wake, without waking the phone for display alone.
        if (exactAllowed()) try {
            alarms.setExact(AlarmManager.RTC, at, operation)
            return true
        } catch (_: SecurityException) { }
        alarms.set(AlarmManager.RTC, at, operation)
        return false
    }
    if (exactAllowed()) try {
        alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
        return true
    } catch (_: SecurityException) { }
    alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
    return false
}

internal fun Context.testNotice(mode: Int) {
    if (mode == 0) {
        schedule(TEST_ID, LocalDateTime.now(schoolZone).plusMinutes(2))
        return
    }
    val manager = getSystemService(NotificationManager::class.java)
    if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
        NotificationChannel("alert", "上课提醒", NotificationManager.IMPORTANCE_HIGH))
    manager.notify(104, notice("alert", if (mode == 2) "后台测试已送达" else "测试通知",
        "课表查询 · 本地提醒测试").build())
}

private inline fun safely(part: String, block: () -> Unit) {
    try { block() } catch (e: Exception) {
        android.util.Log.w("Schedule", "$part 更新失败：${e.javaClass.simpleName}")
    }
}

internal fun Context.notice(channel: String, title: String, text: String, lesson: Lesson? = null) =
    NotificationCompat.Builder(this, channel).setSmallIcon(R.drawable.ic_notice)
        .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setContentIntent(openLesson(lesson))
        .setAutoCancel(true).setColor(0xff345ee8.toInt())

private fun Application.render(rebuildCalendar: Boolean) {
    val db = PersonalStore.get(this)
    val dao = db.dao()
    val manager = getSystemService(NotificationManager::class.java)
    val widgetManager = AppWidgetManager.getInstance(this)
    val small = widgetManager.getAppWidgetIds(ComponentName(this, NextWidget::class.java))
    val large = widgetManager.getAppWidgetIds(ComponentName(this, TodayWidget::class.java))
    val prefs = options()
    val allowed = manager.areNotificationsEnabled()
    val pinned = allowed && prefs.getBoolean("pinned", false)
    val lead = if (allowed && prefs.getBoolean("alerts", false)) prefs.getInt("lead", 10) else 0
    val row = db.runInTransaction(java.util.concurrent.Callable {
        dao.active()?.let { dao.find(it.owner, it.year, it.code) }
    })
    val table = row?.read()
    val plan = table?.plan(lead)
    val visible = small.isNotEmpty() || large.isNotEmpty() || pinned
    val nextDay = table?.now?.toLocalDate()?.plusDays(1)?.atStartOfDay()
    val examTimes = if (allowed && prefs.getBoolean("exams", false) && table != null)
        table.exams.filter { (it.at ?: table.now) > table.now }.sortedBy { it.at } else emptyList()
    val upcoming = examTimes.filter { it.at!! <= table!!.now.plusHours(1) }
    val displayEdge = if (visible) plan?.boundary ?: nextDay else null
    val refreshAt = listOfNotNull(displayEdge, upcoming.firstOrNull()?.at, plan?.due?.firstOrNull()?.begin).minOrNull()
    val precise = pinned && Build.VERSION.SDK_INT >= 26 && plan?.boundary != null && exactAllowed()
    var countdown = false
    safely("状态刷新") {
        countdown = schedule(0, refreshAt, wake = precise) && precise
    }
    val times = table?.reminderTimes(lead, allowed && prefs.getBoolean("exams", false)).orEmpty()
    safely("本地检查") {
        repairSchedule(table != null && small.isEmpty() && large.isEmpty() &&
            (pinned || lead > 0 || (allowed && prefs.getBoolean("exams", false))))
    }
    val oldCount = prefs.getInt("alarmCount", 1).coerceIn(0, 32)
    var failed = false
    for (i in 0 until maxOf(oldCount, times.size)) {
        try { schedule(i + 1, times.getOrNull(i)) }
        catch (_: RuntimeException) { failed = true }
    }
    prefs.edit().putInt("alarmCount", if (failed) maxOf(oldCount, times.size) else times.size)
        .putBoolean("alarmFailed", failed).putString("alarmNext", times.firstOrNull()?.toString())
        .putString("alarmChecked", schoolNow().toString()).commit()
    if (small.isNotEmpty()) safely("下一节组件") {
        widgetManager.updateAppWidget(small, widget(plan, table, 0))
    }
    for (id in large) safely("今日组件") {
        val height = widgetManager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 260)
        widgetManager.updateAppWidget(id, widget(plan, table, ((height - 100) / 30).coerceIn(0, 12)))
    }
    if (Build.VERSION.SDK_INT >= 26 && allowed) {
        manager.createNotificationChannel(NotificationChannel("today", "通知栏课表", NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel("alert", "上课提醒", NotificationManager.IMPORTANCE_HIGH))
    }
    if (table == null || plan == null) {
        for (id in 100..103) manager.cancel(id)
        syncCalendar(null,null)
        prefs.edit().remove("delivered").remove("notifiedExams").remove("visibleLessons").apply()
        return
    }
    if (!prefs.getBoolean("changes",false) || table.changes.isEmpty()) manager.cancel(103)
    safely("考试提醒") {
        val futureExams = upcoming.filter { it.at!!.epoch() > System.currentTimeMillis() }
        if (futureExams.isEmpty()) {
            manager.cancel(102)
            if (prefs.contains("notifiedExams")) prefs.edit().remove("notifiedExams").apply()
        } else {
            val keys = futureExams.map { "${row.owner.hashCode()}:${row.year}:${row.code}:${it.hashCode()}" }.toSet()
            val notified = prefs.getStringSet("notifiedExams", emptySet()).orEmpty()
            if (keys != notified) {
                manager.notify(102, notice("alert", "考试即将开始", futureExams.joinToString("\n") {
                    "${it.at!!.toLocalTime()}  ${it.name} · ${it.room}"
                }).setSilent(notified.containsAll(keys)).setTimeoutAfter((futureExams.first().at!!.epoch() - System.currentTimeMillis()).coerceAtLeast(1)).build())
                prefs.edit().putStringSet("notifiedExams", keys).apply()
            }
        }
    }
    safely("通知栏") {
        if (pinned) {
            val (status, lesson) = table.displayStatus()
            val title = lesson?.let { "${status.label} · ${it.course.name}" } ?: plan.label
            val text = lesson?.let {
                val label = if (countdown) null else it.boundaryLabel(table.now)
                val timing = if (label == null) it.range else "$label · ${it.range}"
                "$timing   ${it.room}"
            } ?: "今日 ${plan.today.size} 门课 · 点击查看课表"
            val builder = notice("today", title, text, lesson).setOngoing(true).setAutoCancel(false)
                .setOnlyAlertOnce(true).setSilent(true).setShowWhen(false)
            // A delayed refresh must not leave System UI counting past zero.
            // Android 7 lacks notification timeouts, so keep the printed time range only.
            val postedAt = System.currentTimeMillis()
            val remaining = lesson?.pinnedCountdownMillis(table.now, postedAt)
            if (countdown && remaining != null) {
                builder.setWhen(postedAt + remaining).setUsesChronometer(true)
                    .setChronometerCountDown(true).setShowWhen(true).setTimeoutAfter(remaining)
            }
            manager.notify(100, builder.build())
        } else manager.cancel(100)
    }
    safely("上课提醒") {
        val due = plan.due.filter { it.begin.epoch() > System.currentTimeMillis() }
        if (due.isEmpty()) {
            manager.cancel(101)
            if (prefs.contains("visibleLessons")) prefs.edit().remove("visibleLessons").apply()
        } else {
            val delivered = prefs.getStringSet("delivered", emptySet()).orEmpty()
            fun key(item: Lesson) = "${row.owner.hashCode()}:${row.year}:${row.code}/${item.key}/${item.begin}"
            val fresh = due.filterNot { key(it) in delivered }
            val visibleKeys = due.map(::key).toSet()
            if (visibleKeys != prefs.getStringSet("visibleLessons", emptySet())) {
                val text = due.joinToString("\n") { "${it.begin.toLocalTime()}  ${it.course.name} · ${it.room}" }
                manager.notify(101, notice("alert", "即将上课", text, due.first())
                    .setPriority(NotificationCompat.PRIORITY_HIGH).setSilent(fresh.isEmpty())
                    .setTimeoutAfter((due.first().begin.epoch() - System.currentTimeMillis()).coerceAtLeast(1)).build())
                val dates = setOf(table.now.toLocalDate().toString(), table.now.toLocalDate().plusDays(1).toString())
                val recent = delivered.filter { it.substringAfter('/').substringBefore('/') in dates }
                prefs.edit().putStringSet("delivered", recent.toSet() + visibleKeys)
                    .putStringSet("visibleLessons", visibleKeys).apply()
            }
        }
    }
    syncCalendar(row,table,rebuildCalendar)
}
