package com.mindflow.tv

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseOffer(val version: String, val url: String)

sealed class CheckResult {
    data class Update(val offer: ReleaseOffer) : CheckResult()
    data object Current : CheckResult()
    data object Failed : CheckResult()
}

private fun versionParts(value: String): List<Int> =
    value.trim().removePrefix("v").removePrefix("V").split(".").map { part ->
        part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
    }

fun isNewer(latest: String, current: String): Boolean {
    val next = versionParts(latest)
    val now = versionParts(current)
    val length = maxOf(next.size, now.size)
    for (index in 0 until length) {
        val delta = next.getOrElse(index) { 0 } - now.getOrElse(index) { 0 }
        if (delta > 0) return true
        if (delta < 0) return false
    }
    return false
}

fun checkRelease(current: String): CheckResult {
    val connection = URL("https://api.github.com/repos/freak69ize/mindflow/releases/latest")
        .openConnection() as HttpURLConnection
    connection.setRequestProperty("Accept", "application/vnd.github+json")
    connection.setRequestProperty("User-Agent", "MindFlow")
    connection.connectTimeout = 20000
    connection.readTimeout = 20000
    return try {
        if (connection.responseCode != 200) return CheckResult.Failed
        val json = JSONObject(connection.inputStream.bufferedReader().readText())
        val version = json.optString("tag_name").removePrefix("v").removePrefix("V")
        val assets = json.optJSONArray("assets")
        var download: String? = null
        if (assets != null) {
            for (index in 0 until assets.length()) {
                val asset = assets.getJSONObject(index)
                if (asset.optString("name") == "MindFlow.apk") download = asset.optString("browser_download_url")
            }
        }
        if (version.isBlank() || download.isNullOrBlank()) CheckResult.Failed
        else if (!isNewer(version, current)) CheckResult.Current
        else CheckResult.Update(ReleaseOffer(version, download))
    } catch (_: Exception) {
        CheckResult.Failed
    } finally {
        connection.disconnect()
    }
}

fun downloadApk(
    context: android.content.Context,
    url: String,
    onProgress: (Int) -> Unit,
    cancelled: () -> Boolean = { false },
): File? {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.instanceFollowRedirects = true
    connection.setRequestProperty("User-Agent", "MindFlow")
    connection.setRequestProperty("Accept", "application/octet-stream")
    connection.connectTimeout = 20000
    connection.readTimeout = 60000
    val dir = File(context.getExternalFilesDir(null), "updates")
    dir.mkdirs()
    val file = File(dir, "MindFlow.apk")
    if (file.exists()) file.delete()
    try {
        connection.connect()
        if (connection.responseCode !in 200..299) error("download failed")
        val total = connection.contentLengthLong
        connection.inputStream.use { input ->
            file.outputStream().use { output ->
                val buffer = ByteArray(16 * 1024)
                var received = 0L
                while (true) {
                    if (cancelled()) {
                        file.delete()
                        return null
                    }
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    received += count
                    if (total > 0) onProgress(((received * 100) / total).toInt().coerceIn(0, 99))
                }
            }
        }
        if (cancelled() || !file.exists() || file.length() == 0L) {
            file.delete()
            return null
        }
        onProgress(100)
        return file
    } catch (error: Exception) {
        file.delete()
        if (cancelled()) return null
        throw error
    } finally {
        connection.disconnect()
    }
}

fun openInstaller(activity: Activity, file: File): Boolean {
    if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${activity.packageName}"),
        )
        return try {
            activity.startActivity(intent)
            false
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
    val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "application/vnd.android.package-archive")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return try {
        activity.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}
