package com.local.coursetable.preview

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.CookieManager
import java.net.URI
import javax.net.ssl.HttpsURLConnection

internal const val CAS = "https://authserver.unn.edu.cn/authserver"
internal const val JW = "https://jw.unn.edu.cn"
internal const val WECHAT = "https://open.weixin.qq.com/connect"
internal const val POLL = "https://long.open.weixin.qq.com/connect/l/qrconnect"

internal class SchoolError(val hint: String, val expired: Boolean = false) : Exception(hint)
internal fun expired(): Nothing = throw SchoolError("登录已失效，请重新扫码", true)

internal class Reply(val bytes: ByteArray = byteArrayOf(), val redirect: URI? = null) {
    fun text(): String {
        if (redirect != null) throw SchoolError("服务发生意外跳转，请重试")
        return bytes.toString(Charsets.UTF_8)
    }
}

internal interface Transport {
    suspend fun request(url: String, referer: String? = null, form: String? = null): Reply
    fun authenticated(): Boolean
}

// Each sign-in owns its cookies. Never install a process-wide CookieHandler.
internal class SchoolHttp : Transport {
    private val cas = CookieManager()
    private val jw = CookieManager()
    private val wechat = CookieManager()

    private var deadline = Long.MAX_VALUE
    private fun ticket() = cas.cookieStore.get(URI("$CAS/login")).firstOrNull {
        it.name == "CASTGC" && !it.hasExpired() && it.value.isNotEmpty()
    }

    fun snapshot(): String? = ticket()?.let { deadline.toString() + "\n" + it.value }

    fun restore(value: String): Boolean {
        deadline = value.substringBefore('\n').toLong()
        if (deadline <= System.currentTimeMillis()) return false
        val cookie = java.net.HttpCookie("CASTGC", value.substringAfter('\n')).apply {
            path = "/authserver"
            secure = true
            version = 0
            domain = "authserver.unn.edu.cn"
            if (deadline != Long.MAX_VALUE) maxAge = (deadline - System.currentTimeMillis()) / 1000
        }
        cas.cookieStore.add(URI("$CAS/login"), cookie)
        return authenticated()
    }

    override fun authenticated() = ticket() != null && System.currentTimeMillis() < deadline

    override suspend fun request(url: String, referer: String?, form: String?): Reply =
        withContext(Dispatchers.IO) {
            val uri = URI(url)
            val jar = when (uri.scheme + "://" + uri.rawAuthority) {
                "https://authserver.unn.edu.cn" -> cas
                JW -> jw
                "https://open.weixin.qq.com", "https://long.open.weixin.qq.com" -> wechat
                else -> throw SchoolError("不支持的认证地址")
            }
            val conn = uri.toURL().openConnection() as HttpsURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.connectTimeout = 8000
                conn.readTimeout = if (url.startsWith("$POLL?")) 35000 else 15000
                // Request the same academic page and JSON variant as the desktop client.
                val platform = if (jar === jw) "Windows NT 10.0; Win64; x64" else "Linux; Android 13"
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 ($platform) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36")
                conn.setRequestProperty("Cache-Control", "no-store")
                referer?.let { conn.setRequestProperty("Referer", it) }
                jar.get(uri, emptyMap()).forEach { (name, values) ->
                    if (values.isNotEmpty()) conn.setRequestProperty(name, values.joinToString("; "))
                }
                if (form != null) {
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.setRequestProperty("X-Requested-With", "XMLHttpRequest")
                    conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    val bytes = form.toByteArray(Charsets.UTF_8)
                    conn.setFixedLengthStreamingMode(bytes.size)
                    conn.outputStream.use { it.write(bytes) }
                }
                val status = conn.responseCode
                ensureActive()
                jar.put(uri, conn.headerFields)
                if (jar === cas && conn.headerFields.any { (name, values) ->
                    name.equals("Set-Cookie", true) && values.any { it.trimStart().startsWith("CASTGC=") }
                }) {
                    val age = ticket()?.maxAge ?: 0L
                    deadline = if (age < 0 || age > Long.MAX_VALUE / 2000) Long.MAX_VALUE
                        else System.currentTimeMillis() + age * 1000
                }
                when (status) {
                    301, 302, 303, 307, 308 -> {
                        val target = conn.getHeaderField("Location") ?: throw SchoolError("认证跳转缺少地址")
                        return@withContext Reply(redirect = uri.resolve(target))
                    }
                    401 -> if (jar === cas) expired() else throw SchoolError("教务授权失败，请重试")
                    403 -> throw SchoolError("当前请求未获授权")
                    200 -> Unit
                    else -> throw SchoolError("服务暂不可用，请稍后重试")
                }
                val limit = if (jar === jw) 4 * 1024 * 1024 else 1024 * 1024
                val body = ByteArrayOutputStream()
                conn.inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        ensureActive()
                        val size = input.read(buffer)
                        if (size < 0) break
                        if (body.size() + size > limit) throw SchoolError("服务器响应过大")
                        body.write(buffer, 0, size)
                    }
                }
                Reply(body.toByteArray())
            } finally {
                conn.disconnect()
            }
        }
}
