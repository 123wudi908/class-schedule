package com.local.coursetable.preview

import android.app.*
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

class NextWidget : LessonReceiver()
class TodayWidget : LessonReceiver()
open class LessonReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        refresh(context) { result.finish() }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val mutex = Mutex()
        fun refresh(context: Context, finish: () -> Unit = {}) {
            val app = context.applicationContext as Application
            scope.launch {
                try { mutex.withLock { app.render() } }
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
    val item = plan?.focus
    val day = table?.now?.toLocalDate()
    val title = if (day == null) "课表查询" else
        "${day.shortDate()}  ${weekday(day.dayOfWeek.value)}   ·   ${plan?.label.orEmpty()}"
    return RemoteViews(packageName, R.layout.schedule_widget).apply {
        setTextViewText(R.id.headline, title)
        val until = if (table != null) item?.boundary(table.now)?.epoch() else null
        setViewVisibility(R.id.remaining, if (until == null) View.GONE else View.VISIBLE)
        if (until != null) {
            setChronometerCountDown(R.id.remaining, true)
            setChronometer(R.id.remaining, android.os.SystemClock.elapsedRealtime() + until - System.currentTimeMillis(), null, true)
        }
        setTextViewText(R.id.subject, item?.course?.name ?: if (table == null) "打开课表" else plan?.label)
        if (item == null && day != null) setTextViewText(R.id.headline, "${day.shortDate()}  ${weekday(day.dayOfWeek.value)}")
        setTextViewText(R.id.location, item?.let { "${it.range}   ${it.room}" }
            ?: table?.nextCourse()?.let { "下次  ${it.at.toLocalDate().shortDate()} ${it.at.toLocalTime()}  ${it.course.name}" }
            ?: "点击查看整周课表")
        setOnClickPendingIntent(R.id.panel, openLesson(item))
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

private fun Context.schedule(id: Int, time: LocalDateTime?) {
    val alarms = getSystemService(AlarmManager::class.java)
    val operation = PendingIntent.getBroadcast(this, id, Intent(this, LessonReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    if (time == null) return alarms.cancel(operation)
    val at = time.epoch()
    if (exactAllowed()) try {
        if (id == 1) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
        else alarms.setExact(AlarmManager.RTC, at, operation)
        return
    } catch (_: SecurityException) { /* Access may have just been revoked. */ }
    if (id == 1) alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
    else alarms.set(AlarmManager.RTC, at, operation)
}

internal fun Context.notice(channel: String, title: String, text: String, lesson: Lesson? = null) =
    NotificationCompat.Builder(this, channel).setSmallIcon(R.drawable.ic_notice)
        .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setContentIntent(openLesson(lesson))
        .setAutoCancel(true).setColor(0xff345ee8.toInt())

private fun Application.render() {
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
    val table = runCatching { row?.read() }.getOrNull()
    val plan = table?.plan(lead)
    val visible = small.isNotEmpty() || large.isNotEmpty() || pinned
    val nextDay = table?.now?.toLocalDate()?.plusDays(1)?.atStartOfDay()
    schedule(0, if (visible) plan?.boundary ?: nextDay else null)
    val examTimes = if (allowed && prefs.getBoolean("exams", false) && table != null)
        table.exams.filter { (it.at ?: table.now) > table.now }.sortedBy { it.at } else emptyList()
    val upcoming = examTimes.filter { it.at!! <= table!!.now.plusHours(1) }
    val nextExam = examTimes.drop(upcoming.size).firstOrNull()?.at?.minusHours(1)
    schedule(1, listOfNotNull(plan?.nextReminder, nextExam).minOrNull())
    if (small.isNotEmpty()) widgetManager.updateAppWidget(small, widget(plan, table, 0))
    for (id in large) {
        val height = widgetManager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 260)
        widgetManager.updateAppWidget(id, widget(plan, table, ((height - 100) / 30).coerceIn(0, 12)))
    }
    if (Build.VERSION.SDK_INT >= 26 && allowed) {
        manager.createNotificationChannel(NotificationChannel("today", "通知栏课表", NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel("alert", "上课提醒", NotificationManager.IMPORTANCE_HIGH))
    }
    if (table == null || plan == null || row == null) {
        manager.cancelAll()
        syncCalendar(null,null)
        prefs.edit().remove("delivered").remove("examAlert").apply()
        return
    }
    if (!prefs.getBoolean("changes",false)) manager.cancel(103)
    if (upcoming.isEmpty()) manager.cancel(102)
    else {
        val token = "${row.owner.hashCode()}/${upcoming.hashCode()}"
        if (prefs.getString("examAlert", null) != token) {
            manager.notify(102, notice("alert", "考试即将开始", upcoming.joinToString("\\n") {
                "${it.at!!.toLocalTime()}  ${it.name} · ${it.room}"
            }).setTimeoutAfter((upcoming.last().at!!.epoch() - System.currentTimeMillis()).coerceAtLeast(1)).build())
            prefs.edit().putString("examAlert", token).apply()
        }
    }
    if (pinned) {
        val lesson = plan.focus
        val title = lesson?.let { "${plan.label} · ${it.course.name}" } ?: plan.label
        val text = lesson?.let { "${it.range}   ${it.room}" } ?: "今日 ${plan.today.size} 门课 · 点击查看课表"
        val builder = notice("today", title, text, lesson).setOngoing(true).setAutoCancel(false)
            .setOnlyAlertOnce(true).setSilent(true).setShowWhen(false)
        lesson?.boundary(table.now)?.let {
            builder.setWhen(it.epoch()).setUsesChronometer(true).setChronometerCountDown(true).setShowWhen(true)
        }
        manager.notify(100, builder.build())
    } else manager.cancel(100)
    syncCalendar(row,table)
    val due = plan.due
    if (due.isEmpty()) {
        manager.cancel(101)
        return
    }
    val keys = due.map { "${row.owner.hashCode()}/${it.key}/${it.begin}" }.toSet()
    val delivered = prefs.getStringSet("delivered", emptySet()).orEmpty()
    if (!delivered.containsAll(keys)) {
        val text = due.joinToString("\n") { "${it.begin.toLocalTime()}  ${it.course.name} · ${it.room}" }
        manager.notify(101, notice("alert", "即将上课", text, due.first())
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setTimeoutAfter((due.last().begin.epoch() - System.currentTimeMillis()).coerceAtLeast(1)).build())
        prefs.edit().putStringSet("delivered", keys + delivered.filter { it.substringAfter('/').startsWith(table.now.toLocalDate().toString()) }).apply()
    }
}
