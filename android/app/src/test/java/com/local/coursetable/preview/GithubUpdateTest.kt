package com.local.coursetable.preview

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GithubUpdateTest {
    @Test fun progressUsesReceivedBytesAndOnlyFinishesAtFullSize() {
        val size = 7_045_020L
        assertEquals(0, DownloadStage.Receiving(0, size).percent)
        assertEquals(50, DownloadStage.Receiving(size / 2, size).percent)
        assertEquals(99, DownloadStage.Receiving(size - 1, size).percent)
        assertEquals(100, DownloadStage.Receiving(size, size).percent)
    }

    private val name = "course-table-2.6.1-1024209.apk"
    private fun manifest() = JSONObject().put("versionName", "2.6.1").put("versionCode", 1024209)
        .put("size", 120).put("sha256", "ab".repeat(32)).put("notes", "更新")
        .put("url", "https://update.livien.cn/android/$name")

    @Test fun mirrorFirst() = kotlinx.coroutines.runBlocking {
        val release = withGithubFallback({ mirrorRelease(manifest()) }, { error("unexpected fallback") })
        assertEquals("更新", release.notes)
        assertTrue(release.newerThan("2.6.0", 1024208))
    }

    @Test fun invalidMirrorUsesGithub() = kotlinx.coroutines.runBlocking {
        for (json in listOf(manifest().put("url", "https://example.com/$name"),
            manifest().put("sha256", "bad"), manifest().put("size", 0),
            manifest().put("versionCode", 1024208), JSONObject())) {
            val release = withGithubFallback({ mirrorRelease(json) }, { androidRelease(JSONArray().put(item(name))) })
            assertTrue(release!!.url.startsWith("https://github.com/"))
        }
    }

    @Test fun retryPinsOriginalBuildAndDigest() = kotlinx.coroutines.runBlocking {
        val expected = mirrorRelease(manifest())
        val list = JSONArray().put(item("course-table-2.6.2-1024210.apk"))
            .put(item("course-table-2.6.1-1024208.apk"))
        assertNull(androidRelease(list, expected))
        val retry = withGithubFallback({ throw java.io.IOException() }, {
            androidRelease(list.put(item(name)), expected)
        })
        assertEquals(expected.copy(url = "https://github.com/123wudi908/class-schedule/releases/download/v3/$name"), retry)
    }

    @Test(expected = java.util.concurrent.CancellationException::class)
    fun cancellationDoesNotRetry() {
        kotlinx.coroutines.runBlocking {
            withGithubFallback<Unit>({ throw java.util.concurrent.CancellationException() }, { error("retried") })
        }
    }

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
