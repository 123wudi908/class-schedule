package com.local.coursetable.preview

import android.content.Intent
import android.graphics.BitmapFactory
import androidx.core.content.FileProvider
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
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
    var image by remember { mutableStateOf<File?>(null) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(week) {
        try {
            val (file,thumb) = withContext(Dispatchers.IO) {
                val dir = File(context.cacheDir,"shared-weeks").apply { mkdirs() }
                dir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis()-86400000 }?.forEach { it.delete() }
                val file=File.createTempFile("week-$week-", ".png", dir)
                file.outputStream().use { table.drawWeek(week,it) }
                file to BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply { inSampleSize=4 })
            }
            image=file
            preview=thumb
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) { failed=true }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        if (uri != null) scope.launch {
            val message = try {
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openOutputStream(uri)).use { out ->
                        requireNotNull(image).inputStream().use { it.copyTo(out) }
                    }
                }
                "已保存第 $week 周课表"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { "图片保存失败" }
            Toast.makeText(context,message,Toast.LENGTH_SHORT).show()
            close()
        }
    }
    AlertDialog(onDismissRequest=close,containerColor=paper,title={Text("导出第 $week 周")},
        text={
            preview?.let { Image(it.asImageBitmap(),"课表预览", Modifier.fillMaxWidth().heightIn(max=320.dp)) }
                ?: Text(if(failed) "图片生成失败，请重试" else "正在生成预览…")
        },
        confirmButton={TextButton(enabled=image!=null,onClick={ save.launch("课表-第${week}周.png") }) {Text("保存图片")}},
        dismissButton={
            Row {
                TextButton(onClick=close) { Text("取消") }
                TextButton(enabled=image!=null,onClick={
                    runCatching {
                        val uri=FileProvider.getUriForFile(context,context.packageName+".updates",requireNotNull(image))
                        val intent=Intent(Intent.ACTION_SEND).setType("image/png")
                            .putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        context.startActivity(Intent.createChooser(intent,"分享课表"))
                        close()
                    }.onFailure { Toast.makeText(context,"暂时无法分享",Toast.LENGTH_SHORT).show() }
                }) {Text("分享图片")}
            }
        })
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
