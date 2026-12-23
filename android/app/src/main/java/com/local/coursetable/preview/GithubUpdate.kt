package com.local.coursetable.preview

import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

private const val repo = "123wudi908/class-schedule"
private const val releases = "https://github.com/$repo/releases/download/"
private val apkName = Regex("""course-table-(\d+\.\d+\.\d+)(?:-(\d+))?\.apk""")
private val hosts = setOf("github.com", "api.github.com", "release-assets.githubusercontent.com",
    "objects.githubusercontent.com", "github-releases.githubusercontent.com")

internal data class ApkRelease(val version: String, val code: Int?, val url: String,
    val size: Long, val digest: String, val notes: String = "") {
    fun newerThan(installed: String, installedCode: Int): Boolean {
        if (code != null) return code > installedCode
        val old = installed.split(".").map { it.toIntOrNull() ?: 0 }
        version.split(".").forEachIndexed { i, part ->
            val diff = part.toInt() - (old.getOrNull(i) ?: 0)
            if (diff != 0) return diff > 0
        }
        return false
    }
}

internal fun androidRelease(list: JSONArray): ApkRelease? {
    var best: ApkRelease? = null
    for (i in 0 until list.length()) {
        val release = list.getJSONObject(i)
        if (release.optBoolean("draft") || release.optBoolean("prerelease")) continue
        val assets = release.optJSONArray("assets") ?: continue
        for (j in 0 until assets.length()) {
            val asset = assets.getJSONObject(j)
            val name = asset.optString("name")
            val match = apkName.matchEntire(name) ?: continue
            val url = asset.optString("browser_download_url")
            val tag = release.optString("tag_name")
            if (!tag.matches(Regex("[A-Za-z0-9_.-]+")) || url != "$releases$tag/$name") continue
            val size = asset.optLong("size")
            if (size !in 1..100_000_000L) continue
            val version = match.groupValues[1]
            if (version.split('.').any { it.toIntOrNull() == null }) continue
            val candidate = ApkRelease(version, match.groupValues[2].toIntOrNull(), url, size,
                asset.optString("digest").removePrefix("sha256:"),
                if (release.isNull("body")) "" else release.optString("body").trim())
            val current = best
            if (current == null || if (candidate.code != null && current.code != null)
                    candidate.code > current.code else candidate.copy(code = null).newerThan(current.version, 0))
                best = candidate
        }
    }
    return best
}

private suspend fun transfer(source: String, sink: OutputStream, limit: Long): String {
    var url = URL(source)
    repeat(5) {
        currentCoroutineContext().ensureActive()
        require(url.protocol == "https" && url.host in hosts && url.userInfo == null && url.port == -1)
        val connection = url.openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10000
            connection.readTimeout = 20000
            connection.setRequestProperty("User-Agent", "CourseTable-Android")
            when (connection.responseCode) {
                301, 302, 303, 307, 308 -> url = URL(url, connection.getHeaderField("Location"))
                200 -> {
                    val digest = MessageDigest.getInstance("SHA-256")
                    var total = 0L
                    connection.inputStream.use { input ->
                        val buffer = ByteArray(32768)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            require(total <= limit)
                            sink.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                        }
                    }
                    return digest.digest().joinToString("") { "%02x".format(it) }
                }
                else -> error("HTTP")
            }
        } finally { connection.disconnect() }
    }
    error("redirect")
}

internal suspend fun checkGithub() = withContext(Dispatchers.IO) {
    val out = ByteArrayOutputStream()
    transfer("https://api.github.com/repos/$repo/releases?per_page=100", out, 5_000_000)
    androidRelease(JSONArray(out.toString("UTF-8")))
}

internal class InvalidApk : Exception()

@Suppress("DEPRECATION")
internal suspend fun downloadUpdate(context: Context, release: ApkRelease) = withContext(Dispatchers.IO) {
    val dir = File(context.cacheDir, "updates").apply { mkdirs() }
    val file = File.createTempFile("update-", ".apk", dir)
    try {
        val hash = file.outputStream().use { transfer(release.url, it, release.size) }
        if (file.length() != release.size || (release.digest.isNotBlank() && release.digest != "null" &&
                !hash.equals(release.digest, true))) throw InvalidApk()
        val pm = context.packageManager
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        val apk = pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES) ?: throw InvalidApk()
        val signatures = apk.signatures
        if (apk.packageName != context.packageName || apk.versionName != release.version ||
            apk.versionCode <= installed.versionCode || (release.code != null && apk.versionCode != release.code) ||
            signatures.isNullOrEmpty() || signatures.toSet() != installed.signatures?.toSet()) throw InvalidApk()
        file
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}
