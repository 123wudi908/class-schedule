package com.local.coursetable.preview

import android.content.Context
import android.os.SystemClock
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal const val DAY_MS = 86_400_000L

internal fun checkDue(last: Long?, now: Long) =
    last == null || now < last || now - last >= 6 * 60 * 60 * 1000L

internal val ApkRelease.identity get() = "$version/${code ?: 0}"

internal fun ApkRelease.snoozed(key: String?, at: Long, now: Long) =
    identity == key && now >= at && now - at < DAY_MS

internal fun cleanOldUpdates(directory: File, now: Long) {
    directory.listFiles()?.forEach { file ->
        if (file.name.startsWith("update-") && file.extension == "apk" &&
            file.isFile && file.lastModified() in 1..(now - DAY_MS)) file.delete()
    }
}

internal class UpdateMonitor(context: Context, private val scope: CoroutineScope) {
    private val prefs = context.options()
    private val available = MutableStateFlow<ApkRelease?>(null)
    val latest = available.asStateFlow()
    private val pending = MutableStateFlow<ApkRelease?>(null)
    val prompt = pending.asStateFlow()
    private var last: Long? = null
    private var automatic: Job? = null

    init {
        val dir = File(context.cacheDir, "updates")
        scope.launch(Dispatchers.IO) { cleanOldUpdates(dir, System.currentTimeMillis()) }
    }

    fun foreground() {
        val now = SystemClock.elapsedRealtime()
        if (BuildConfig.PHONE_TRIAL || !prefs.getBoolean("autoUpdate", true) ||
            !checkDue(last, now) || automatic?.isActive == true || pending.value != null) return
        last = now
        automatic = scope.launch {
            try {
                val candidate = checkUpdate() ?: return@launch
                ensureActive()
                record(candidate)
                pending.value = available.value?.takeUnless {
                    it.snoozed(prefs.getString("laterVersion", null), prefs.getLong("laterAt", 0), System.currentTimeMillis())
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // Offline startup must not block the timetable or clear a known update.
            }
        }
    }

    private fun record(release: ApkRelease?) {
        available.value = release?.takeIf { it.newerThan(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE) }
    }

    suspend fun manual(): ApkRelease? {
        automatic?.cancel()
        pending.value = null
        return checkUpdate().also {
            last = SystemClock.elapsedRealtime()
            record(it)
        }
    }

    fun later(release: ApkRelease) {
        prefs.edit().putString("laterVersion", release.identity)
            .putLong("laterAt", System.currentTimeMillis()).apply()
        pending.value = null
    }

    fun setAutomatic(enabled: Boolean) {
        prefs.edit().putBoolean("autoUpdate", enabled).apply()
        if (!enabled) {
            automatic?.cancel()
            pending.value = null
        }
    }
}
