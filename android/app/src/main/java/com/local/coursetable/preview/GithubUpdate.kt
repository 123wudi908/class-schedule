package com.local.coursetable.preview

import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

private const val mirror = "https://update.livien.cn/android/"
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

internal fun mirrorRelease(json: JSONObject): ApkRelease {
    val version = json.getString("versionName")
    val code = json.get("versionCode").toString().toInt()
    val size = json.get("size").toString().toLong()
    val digest = json.getString("sha256")
    val url = json.getString("url")
    val name = "course-table-$version-$code.apk"
    require(code > 0 && size in 1..100_000_000L && digest.matches(Regex("[a-fA-F0-9]{64}")))
    require(apkName.matches(name) && version.split('.').all { it.toIntOrNull() != null })
    require(url == mirror + name)
    return ApkRelease(version, code, url, size, digest, json.optString("notes").trim())
}

internal fun androidRelease(list: JSONArray, target: ApkRelease? = null): ApkRelease? {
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
            if (target != null) {
                if (candidate.version != target.version || candidate.code != target.code ||
                    candidate.size != target.size) continue
                return target.copy(url = candidate.url)
            }
            val current = best
            if (current == null || if (candidate.code != null && current.code != null)
                    candidate.code > current.code else candidate.copy(code = null).newerThan(current.version, 0))
                best = candidate
        }
    }
    return best
}

internal sealed interface DownloadStage {
    data object Connecting : DownloadStage
    data object Switching : DownloadStage
    data class Receiving(val bytes: Long, val total: Long) : DownloadStage {
        val percent get() = (bytes * 100 / total).toInt()
    }
    data object Verifying : DownloadStage
}

private suspend fun transfer(
    source: String, sink: OutputStream, limit: Long,
    progress: (suspend (DownloadStage) -> Unit)? = null
): String {
    var url = URL(source)
    val allowedHosts = if (source.startsWith(mirror)) setOf("update.livien.cn") else hosts
    repeat(5) {
        currentCoroutineContext().ensureActive()
        require(url.protocol == "https" && url.host in allowedHosts && url.userInfo == null && url.port == -1)
        val connection = url.openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 10000
            connection.readTimeout = 20000
            connection.setRequestProperty("User-Agent", "CourseTable-Android")
            when (connection.responseCode) {
                301, 302, 303, 307, 308 -> url = URL(url, connection.getHeaderField("Location"))
                200 -> {
                    val digest = MessageDigest.getInstance("SHA-256")
                    var total = 0L
                    var lastPercent = -1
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
                            if (progress != null && n > 0) {
                                val stage = DownloadStage.Receiving(total, limit)
                                if (stage.percent != lastPercent) {
                                    progress(stage)
                                    lastPercent = stage.percent
                                }
                            }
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

internal suspend fun <T> withGithubFallback(primary: suspend () -> T, fallback: suspend () -> T): T =
    try {
        primary()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        fallback()
    }

internal suspend fun checkUpdate(): ApkRelease? = withContext(Dispatchers.IO) {
    withGithubFallback({
        val out = ByteArrayOutputStream()
        transfer(mirror + "latest.json", out, 64_000)
        mirrorRelease(JSONObject(out.toString("UTF-8")))
    }, { checkGithub() })
}

private suspend fun checkGithub(target: ApkRelease? = null): ApkRelease? {
    val out = ByteArrayOutputStream()
    transfer("https://api.github.com/repos/$repo/releases?per_page=100", out, 5_000_000)
    return androidRelease(JSONArray(out.toString("UTF-8")), target)
}

internal class InvalidApk : Exception()

internal suspend fun downloadUpdate(
    context: Context, release: ApkRelease, onProgress: (DownloadStage) -> Unit
) = withContext(Dispatchers.IO) {
    val report: suspend (DownloadStage) -> Unit = { stage ->
        withContext(Dispatchers.Main) { onProgress(stage) }
    }
    if (release.url.startsWith(mirror)) {
        withGithubFallback({ downloadVerified(context, release, report) }, {
            report(DownloadStage.Switching)
            val alternative = checkGithub(release) ?: throw InvalidApk()
            downloadVerified(context, alternative, report)
        })
    } else downloadVerified(context, release, report)
}

@Suppress("DEPRECATION")
private suspend fun downloadVerified(
    context: Context, release: ApkRelease, report: suspend (DownloadStage) -> Unit
): File {
    report(DownloadStage.Connecting)
    val dir = File(context.cacheDir, "updates").apply { mkdirs() }
    val file = File.createTempFile("update-", ".apk", dir)
    try {
        val hash = file.outputStream().use { transfer(release.url, it, release.size, report) }
        report(DownloadStage.Verifying)
        if (file.length() != release.size || (release.digest.isNotBlank() && release.digest != "null" &&
                !hash.equals(release.digest, true))) throw InvalidApk()
        val pm = context.packageManager
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        val apk = pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES) ?: throw InvalidApk()
        val signatures = apk.signatures
        if (apk.packageName != context.packageName || apk.versionName != release.version ||
            apk.versionCode <= installed.versionCode || (release.code != null && apk.versionCode != release.code) ||
            signatures.isNullOrEmpty() || signatures.toSet() != installed.signatures?.toSet()) throw InvalidApk()
        return file
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}
