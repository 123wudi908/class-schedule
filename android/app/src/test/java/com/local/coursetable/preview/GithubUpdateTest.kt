package com.local.coursetable.preview

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GithubUpdateTest {
    private fun item(name: String) = JSONObject().put("tag_name", "v3").put("assets",
        JSONArray().put(JSONObject().put("name", name).put("size", 120)
            .put("browser_download_url", "https://github.com/123wudi908/class-schedule/releases/download/v3/$name")))

    @Test fun stableAndroidOnly() {
        val list = JSONArray().put(item("course-table-3.0.0.exe"))
            .put(item("course-table-3.0.0.apk").put("prerelease", true))
        assertNull(androidRelease(list))
        val apk = checkNotNull(androidRelease(list.put(item("course-table-2.10.0.apk")).put(item("course-table-2.9.0.apk"))))
        assertTrue(apk.newerThan("2.9.0", 1))
        assertFalse(apk.newerThan("2.10.0", 1))
    }

    @Test fun notesBelongToSelectedAndroidVersion() {
        val body = "新增\n支持滑动切周\n\n修复\n校历识别"
        val list = JSONArray().put(item("course-table-2.6.1-1024209.apk").put("body",body))
            .put(item("course-table-2.6.2-1024210.apk").put("body","测试").put("prerelease",true))
            .put(item("course-table-2.5.0-1024207.apk").put("body","旧版"))
        assertEquals(body, androidRelease(list)?.notes)
        assertEquals("", androidRelease(JSONArray().put(item("course-table-3.0.0.apk")))?.notes)
    }

    @Test fun compareBuildNumber() {
        val apk = checkNotNull(androidRelease(JSONArray().put(item("course-table-2.1.0-1024205.apk"))))
        assertTrue(apk.newerThan("2.1.0", 1024204))
        assertFalse(apk.newerThan("2.1.0", 1024205))
    }
}
