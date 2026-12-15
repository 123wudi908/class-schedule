package com.local.coursetable.preview

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DemoDatabaseTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "test-" + UUID.randomUUID() + ".db"
    private fun open() = Room.databaseBuilder(context, DemoDatabase::class.java, name).build()
    private var db = open()

    @After fun cleanup() {
        db.close()
        context.deleteDatabase(name)
    }

    private fun asset() = context.assets.open("demo.json").bufferedReader().use { JSONObject(it.readText()) }
    private fun empty() = asset().put("raw", JSONObject().put("kbList", JSONArray()))
    private fun reload() = db.openDemo(false) { error("Unexpected asset access") }

    @Test fun reopenAndRollback() {
        val table = db.openDemo(false, ::asset)
        assertTrue(table.courses.isNotEmpty())
        db.close()
        db = open()
        assertEquals(table, reload())
        assertEquals(table, db.openDemo(true, ::asset))
        assertEquals(table.courses.size, db.dao().courses().size)
        assertEquals(table.courses.sumOf { it.weeks.size }, db.dao().weeks().size)
        assertThrows(IllegalArgumentException::class.java) { db.openDemo(true, ::empty) }
        assertThrows(IllegalArgumentException::class.java) { db.openDemo(true) { JSONObject() } }
        assertEquals(table, reload())

        // Fail after config and course inserts to exercise SQLite transaction rollback.
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_week BEFORE INSERT ON DemoWeek BEGIN SELECT RAISE(ABORT, 'test'); END"
        )
        val updated = asset().put("now", "2027-01-04T07:00")
        assertThrows(android.database.sqlite.SQLiteException::class.java) { db.openDemo(true) { updated } }
        assertEquals(table, reload())
    }

    @Test fun failedFirstImportCanRetryAndEmptyIsPersisted() {
        assertThrows(IllegalArgumentException::class.java) { db.openDemo(false) { JSONObject().put("raw", true).put("now", "2027-01-04T07:00") } }
        assertNull(db.dao().config())
        val table = db.openDemo(false, ::empty)
        assertTrue(table.courses.isEmpty())
        assertEquals(table, reload())
        assertFalse(db.openDemo(true, ::asset).courses.isEmpty())
    }
}
