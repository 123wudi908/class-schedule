package com.local.coursetable.preview

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

private const val CONNECT = "$WECHAT/qrconnect"
private const val CALLBACK = "$CAS/callback"
private const val SERVICE = "https://ehall.unn.edu.cn/login"
private val qrId = Regex("""connect/qrcode/([A-Za-z0-9_=-]{1,256})["'?<\s]""")
private val status = Regex("""\bwx_errcode\s*=\s*(\d+)\b""")
private val authCode = Regex("""\bwx_code\s*=\s*['"]([A-Za-z0-9_-]+)['"]""")

internal fun URI.endpoint() = scheme + "://" + rawAuthority + rawPath
private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
private fun URI.parameter(name: String): String {
    val pairs = rawQuery.orEmpty().split('&').filter {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") == name
    }
    val value = pairs.singleOrNull()?.substringAfter('=', "").orEmpty()
    return URLDecoder.decode(value, "UTF-8").takeIf { it.isNotBlank() }
        ?: throw SchoolError("认证参数不完整，请重新扫码")
}

internal class LoginStep(val hint: String, val qr: ByteArray? = null)

internal suspend fun Transport.login(publish: (LoginStep) -> Unit) {
    val (state, uuid, image) = withTimeoutOrNull(55000) {
        request("$CAS/login").text()
        val page = request("$CAS/combinedLogin.do?type=weixin").redirect
        if (page?.endpoint() != CONNECT || URI(page.parameter("redirect_uri")).endpoint() != CALLBACK)
            throw SchoolError("微信登录跳转地址异常")
        val state = page.parameter("state")
        val html = request(page.toString(), "$CAS/login").text()
        val uuid = qrId.find(html)?.groupValues?.get(1) ?: throw SchoolError("未获取到微信二维码")
        val qr = request("$WECHAT/qrcode/$uuid")
        if (qr.redirect != null || qr.bytes.isEmpty()) throw SchoolError("二维码加载失败")
        Triple(state, uuid, qr.bytes)
    } ?: throw SchoolError("获取二维码超时")
    publish(LoginStep("请使用微信扫码", image))
    val code = withTimeoutOrNull(180000) { poll(uuid, publish) }
        ?: throw SchoolError("二维码已过期，请重新获取")
    publish(LoginStep("正在完成学校认证"))
    withTimeoutOrNull(45000) { finishLogin(state, code) }
        ?: throw SchoolError("学校认证超时，请重新登录")
}

private suspend fun Transport.poll(uuid: String, publish: (LoginStep) -> Unit): String {
    val id = encode(uuid)
    var scanned = false
    while (true) {
        val timestamp = System.currentTimeMillis()
        val text = request("$POLL?uuid=$id&_=$timestamp", CONNECT).text()
        when (status.find(text)?.groupValues?.get(1)) {
            "408" -> Unit
            "404" -> if (!scanned) {
                scanned = true
                publish(LoginStep("已扫码，请在微信中确认"))
            }
            "402" -> throw SchoolError("二维码已过期，请重新获取")
            "403" -> throw SchoolError("已在微信中取消登录")
            "405" -> return authCode.find(text)?.groupValues?.get(1)
                ?: throw SchoolError("微信未返回授权码，请重新扫码")
            else -> throw SchoolError("微信登录状态异常，请重试")
        }
        delay(600)
    }
}

private suspend fun Transport.finishLogin(state: String, code: String) {
    val nonce = encode(state)
    var url = "$CALLBACK?code=$code&state=$nonce"
    repeat(10) {
        // Never replay the single-use callback or forward a ticket to an arbitrary host.
        val next = request(url).redirect
        if (authenticated()) {
            val service = encode(SERVICE)
            val target = request("$CAS/login?service=$service").redirect
            if (target?.endpoint() != SERVICE) throw SchoolError("学校未确认登录")
            target.parameter("ticket")
            return
        }
        if (next == null || !next.endpoint().startsWith("$CAS/") || next.endpoint() == CALLBACK ||
            next.normalize() != next || '%' in next.rawPath || '\\' in next.rawPath)
            throw SchoolError("学校认证未完成，请重新扫码")
        url = next.toString()
    }
    throw SchoolError("学校认证跳转次数过多")
}
