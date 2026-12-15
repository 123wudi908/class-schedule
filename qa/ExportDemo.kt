// 仅供双端离线复验。由 JVM 单独编译，不进入应用。
package com.local.coursetable.preview

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

fun main() {
    val table = parseDemo(JSONObject(File("shared/demo/demo.json").readText()))
    val next = table.nextCourse()
    val weeks = JSONArray()
    for (week in 1..30) {
        val rows = table.entries(week).map { entry ->
            val c = entry.course
            listOf(c.name, c.teacher, c.room, c.dayOfWeek, c.startSection, c.endSection,
                c.weeks, entry.ongoing, entry.conflict, entry.startRow, entry.endRow,
                entry.column, entry.columnCount)
        }
        weeks.put(JSONArray(listOf(week, (1..7).map { table.date(week, it).toString() }, rows,
            next?.course?.name, next?.at?.toString())))
    }
    print(weeks)
}
