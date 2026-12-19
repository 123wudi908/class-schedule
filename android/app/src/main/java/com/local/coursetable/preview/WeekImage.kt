package com.local.coursetable.preview

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import java.io.OutputStream

@Composable
internal fun ExportWeek(table: Timetable, week: Int, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        if (uri != null) scope.launch {
            val message = try {
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openOutputStream(uri)).use { table.drawWeek(week,it) }
                }
                "已保存第 $week 周课表"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { "图片保存失败" }
            Toast.makeText(context,message,Toast.LENGTH_SHORT).show()
            close()
        }
    }
    AlertDialog(onDismissRequest=close,containerColor=paper,title={Text("导出第 $week 周")},
        text={Text("图片包含课程名称、时间和教室。")},
        confirmButton={TextButton(onClick={ save.launch("课表-第${week}周.png") }) {Text("保存 PNG")}},
        dismissButton={TextButton(onClick=close) {Text("取消")}})
}

private fun Timetable.drawWeek(week: Int, out: OutputStream) {
    // One row per starting section. Stack conflicts instead of drawing cards over each other.
    val items = entries(week).map { it.course }
    val rows = items.groupBy { it.startSection }.toSortedMap()
    val card = 164
    val heights = rows.mapValues { (_,list) -> card * (list.groupingBy { it.dayOfWeek }.eachCount().values.maxOrNull() ?: 1) }
    val height = 260 + heights.values.sum().coerceAtLeast(160)
    require(height<=6800)
    val image = Bitmap.createBitmap(1820,height,Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(image)
        canvas.drawColor(0xfff8faff.toInt())
        val pen = Paint(Paint.ANTI_ALIAS_FLAG)
        fun text(s:String, x:Int, y:Int, size:Int, color:Int=0xff172849.toInt(),bold:Boolean=false,max:Int=210) {
            pen.color=color
            pen.textSize=size.toFloat()
            pen.isFakeBoldText=bold
            val shown = if (pen.measureText(s)<=max) s else s.take(pen.breakText(s,true,max-pen.measureText("…"),null))+"…"
            canvas.drawText(shown,x.toFloat(),y.toFloat(),pen)
        }
        text("第 $week 周",46,83,52,bold=true,max=400)
        date(week,1)?.let { text("$it  —  ${it.plusDays(6)}",1040,80,36,0xff345ee8.toInt(),max=740) }
        for (day in 1..7) {
            val x=145+(day-1)*235
            text(weekday(day)+"  "+date(week,day)?.shortDate().orEmpty(),x+8,174,30,bold=true)
        }
        var y=210
        if (rows.isEmpty()) text("本周无课",46,280,36)
        for ((section,list) in rows) {
            text("第${section}节",23,y+52,29,max=120)
            for ((day,courses) in list.groupBy { it.dayOfWeek }) {
                val x=145+(day-1)*235
                courses.forEachIndexed { i,c ->
                    val top=y+i*card
                    pen.color=listOf(0xffe3edff,0xffd9f3ee,0xffffecd6,0xffefe7ff,0xfffce4eb)[Math.floorMod(c.name.hashCode(),5)].toInt()
                    canvas.drawRoundRect(RectF(x.toFloat(),top.toFloat(),x+226f,top+155f),18f,18f,pen)
                    val blocks=slots(c)
                    text(c.name,x+12,top+43,29,bold=true,max=202)
                    text("${blocks.first().start}–${blocks.last().end}",x+12,top+86,26)
                    text(c.room.ifBlank { "地点待定" },x+12,top+128,25,max=202)
                }
            }
            y+=heights.getValue(section)
        }
        check(image.compress(Bitmap.CompressFormat.PNG,100,out))
    } finally { image.recycle() }
}
