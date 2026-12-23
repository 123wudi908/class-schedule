package com.local.coursetable.preview

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.net.URI
import java.time.LocalDate

class SchoolTest {
    private val term = Term(2026, 3)
    @Test fun responseErrorsDoNotContainPersonalData() {
        fun hint(body: String) = assertThrows(SchoolError::class.java) {
            parsePersonal(body, term, null, null)
        }.hint
        assertTrue(hint("{}").contains("kbList"))
        assertTrue(hint("invalid").contains("JSON"))
        val error = hint("""{"xsxx":{"XH":"private"},"kbList":[{"kcmc":"secret","xqj":3,"oldjc":3,"zcd":"bad"}]}""")
        assertTrue(error.contains("第 1 条") && error.contains("zcd"))
        assertFalse(error.contains("private") || error.contains("secret") || error.contains("bad"))
    }

    @Test fun exactSectionsOverrideUnusableDisplayText() {
        val raw = """{"xsxx":{"XH":"test"},"kbList":[{"kcmc":"数学","xqj":3,"zcd":"1-18周","oldjc":3072,"jcs":"晚间"}]}"""
        val table = parsePersonal(raw, term, null, null).table
        assertEquals(12, table.entries(18).single().course.endSection)
        assertEquals(1, table.warnings.size)
    }
    @Test fun desktopCompatibleWhitespace() {
        val body = """{"xsxx":{"XH":"test"},"kbList":[{"kcmc":"数学","xqj":"3","zcd":"1-8周（单周），@9周","oldjc":5,"jcs":"1，@3"}]}""".replace('@', '\u00a0')
        val table = parsePersonal(body, term, null, null).table
        assertEquals(listOf(1, 3), table.entries(9).map { it.course.startSection })
        assertTrue(table.entries(2).isEmpty())
    }

    @Test fun usableMaskWithDecoratedSections() {
        val body = """{"xsxx":{"XH":"test"},"kbList":[{"kcmc":"数学","xqj":3,"zcd":"1-8周","oldjc":"12","jcs":"第3-4节"}]}"""
        val course = parsePersonal(body, term, null, null).table.courses.single()
        assertEquals(3, course.startSection)
        assertEquals(4, course.endSection)
    }

    private val options = """
        <select id=xnm><option value=2025><option selected="selected" value="2026">2026</select>
        <select name='xqm'><option value=3 selected><option value=12><option value=16></select>
    """
    private val page = "$WECHAT/qrconnect?redirect_uri=https%3A%2F%2Fauthserver.unn.edu.cn%2Fauthserver%2Fcallback&state=test%2Babc"
    private val authorized = "window.wx_errcode=405;window.wx_code='fake';"
    private class Fake(val responses: MutableList<String>) : Transport {
        var validated = false
        var lastForm: String? = null
        val calls = mutableListOf<String>()
        override fun authenticated() = validated
        override suspend fun request(url: String, referer: String?, form: String?): Reply {
            calls.add(url)
            lastForm = form
            if (url.startsWith("$CAS/callback?")) validated = true
            val response = responses.removeAt(0)
            return if (response.startsWith("https:")) Reply(redirect = URI(response))
            else Reply(response.toByteArray())
        }
    }

    private fun login(vararg results: String) =
        Fake(mutableListOf("login", page, """<img src="/connect/qrcode/fake">""", "image", *results))

    @Test fun weeklyPageCanConfirmMissingSelection() = runBlocking {
        val unmarked = options.replace(" selected", " ignored")
        val net = Fake(mutableListOf("$JW/xtgl/index_initMenu.html", "index", unmarked, options))
        assertEquals(term, net.terms().marked)
        val conflict = Fake(mutableListOf("$JW/xtgl/index_initMenu.html", "index",
            unmarked.replace("2026","2024"), options))
        assertNull(conflict.terms().marked)
    }

    @Test fun loginAndQuery() = runBlocking {
        val net = login("wx_errcode=408", "wx_errcode=404", authorized, "success",
            "https://ehall.unn.edu.cn/login?ticket=fake", "$CAS/login", "$JW/xtgl/index_initMenu.html", "index", options,
            "$CAS/login", "$JW/xtgl/index_initMenu.html", "index",
            """{"xsxx":{"XH":"test"},"kbList":[{"kcmc":"数学","xqj":1,"oldjc":5,"zcd":"1-6周(单)"}]}""")
        val steps = mutableListOf<LoginStep>()
        net.login { steps.add(it) }
        assertEquals(listOf(true, false, false), steps.map { it.qr != null })
        assertTrue(net.calls.contains("$CAS/callback?code=fake&state=test%2Babc"))
        val terms = net.terms()
        assertEquals(term, terms.marked)
        assertEquals(listOf(3, 12), terms.codes)
        val result = net.fetch(term, LocalDate.parse("2026-08-31"), null)
        assertEquals(listOf(1, 3), result.table.entries(1).map { it.course.startSection })
        assertTrue(result.table.entries(2).isEmpty())
        assertEquals("xnm=2026&xqm=3&kzlx=ck&xsdm=&kclbdm=&kclxdm=", net.lastForm)
    }

    @Test fun rejectInvalidLoginAndRedirects() = runBlocking {
        for (net in listOf(login("wx_errcode=402"), login("wx_errcode=403"), login("wx_errcode=405"),
            Fake(mutableListOf("login", "$page&state=other")),
            Fake(mutableListOf("login", page.replace("authserver.unn.edu.cn", "invalid.example"))))) {
            assertTrue(runCatching { net.login {} }.exceptionOrNull() is SchoolError)
            assertFalse(net.validated)
        }
        val net = Fake(mutableListOf("https://jw.unn.edu.cn.invalid.example/ticketlogin"))
        assertTrue(runCatching { net.terms() }.exceptionOrNull() is SchoolError)
        assertEquals(1, net.calls.size)
    }

    @Test fun cancelledPollingCannotComplete() = runBlocking {
        val net = login("wx_errcode=404", authorized)
        val task = launch(start = CoroutineStart.UNDISPATCHED) { net.login {} }
        task.cancelAndJoin()
        assertFalse(net.validated)
        assertEquals(listOf(authorized), net.responses)
    }

    @Test fun noGuessedTermOrInvalidReplacement() {
        assertNull(parseTerms(options.replace(" selected", " ignored")).marked)
        for (html in listOf("<input type=password>", "系统维护")) {
            val error = runCatching { parseTerms(html) }.exceptionOrNull() as SchoolError
            assertEquals(html.startsWith("<"), error.expired)
        }
        val empty = """{"xsxx":{"XH":"test"},"kbList":[]}"""
        val key = parsePersonal(empty, term, null, null).owner
        assertTrue(parsePersonal(empty, term, null, key).table.needsEmptyConfirmation(true))
        for (bad in listOf("{}", empty.replace("kbList", "missing"), empty.replace("test", "other"),
            empty.replace("[]", """[{"xnm":2025}]"""), empty.replace("\"kbList\"", "\"success\":\"false\",\"kbList\""))) {
            assertTrue(runCatching { parsePersonal(bad, term, null, key) }.isFailure)
        }
    }

    @Test fun cacheRoundTripAndTimes() {
        val start = LocalDate.parse("2026-08-31")
        val personal = parsePersonal("""{"xsxx":{"XH":"synthetic"},"kbList":[{"kcmc":"数学","xqj":1,"oldjc":5,"zcd":"1-6周(单)"}]}""", term, start, null)
        val table = personal.table
        val fields = table.sectionTimes.flatMap { listOf(it.start.toString(), it.end.toString()) }.toMutableList()
        fields[0] = "08:00"
        val custom = table.copy(sectionTimes = editedTimes(table.sectionTimes, fields))
        val row = SavedTerm(personal.owner, term.year, term.code, custom.encode(), "2026-08-31", 0)
        assertEquals(custom, row.read().copy(now = custom.now))
        assertFalse(row.payload.contains("synthetic"))
        fields[1] = "12:00"
        assertTrue(runCatching { editedTimes(table.sectionTimes, fields) }.isFailure)
    }

    @Test fun ticketKeepsOriginalExpiry() {
        val http = SchoolHttp()
        val expiry = System.currentTimeMillis() + 60000
        assertTrue(http.restore("$expiry\nsynthetic"))
        assertEquals("$expiry\nsynthetic", http.snapshot())
        assertFalse(SchoolHttp().restore("1\nsynthetic"))
    }

    @Test fun dailyRefresh() {
        val day = LocalDate.parse("2026-09-01")
        assertFalse(shouldRefresh(day.toString(), 0, day, 500000))
        assertFalse(shouldRefresh("2026-08-31", 200001, day, 500000))
        assertTrue(shouldRefresh("2026-08-31", 200000, day, 500000))
    }
}
