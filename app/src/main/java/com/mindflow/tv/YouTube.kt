package com.mindflow.tv

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

const val YOUTUBE_CLIENT_ID = "671923998453-p0sdejojsa0b8talq58ahqispi9shlcv.apps.googleusercontent.com"

private const val SCOPE = "https://www.googleapis.com/auth/youtube.readonly"

data class YtAuth(val accessToken: String, val refreshToken: String?, val expiresAt: Long)

data class DeviceStart(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val interval: Int,
    val expiresIn: Int,
)

sealed class TokenPoll {
    data object Pending : TokenPoll()
    data object Slow : TokenPoll()
    data class Ready(val auth: YtAuth) : TokenPoll()
    data class Failed(val message: String, val expired: Boolean = false, val denied: Boolean = false) : TokenPoll()
}

class YouTubeAuthExpired : Exception()

fun startDevice(): DeviceStart {
    val json = postForm(
        "https://oauth2.googleapis.com/device/code",
        mapOf("client_id" to YOUTUBE_CLIENT_ID, "scope" to SCOPE),
    )
    val code = json.optString("device_code")
    val user = json.optString("user_code")
    if (code.isBlank() || user.isBlank()) error(json.optString("error", "failed"))
    val url = json.optString("verification_uri_complete").ifBlank {
        json.optString("verification_url").ifBlank { json.optString("verification_uri", "https://www.google.com/device") }
    }
    return DeviceStart(code, user, url, json.optInt("interval", 5).coerceAtLeast(5), json.optInt("expires_in", 1800).coerceAtLeast(300))
}

fun pollDevice(deviceCode: String, refreshFallback: String? = null): TokenPoll {
    val json = postForm(
        "https://oauth2.googleapis.com/token",
        mapOf(
            "client_id" to YOUTUBE_CLIENT_ID,
            "client_secret" to BuildConfig.YOUTUBE_CLIENT_SECRET,
            "device_code" to deviceCode,
            "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
        ),
    )
    return readToken(json, refreshFallback)
}

fun refreshAuth(auth: YtAuth): YtAuth {
    val refresh = auth.refreshToken ?: throw YouTubeAuthExpired()
    val json = postForm(
        "https://oauth2.googleapis.com/token",
        mapOf(
            "client_id" to YOUTUBE_CLIENT_ID,
            "client_secret" to BuildConfig.YOUTUBE_CLIENT_SECRET,
            "refresh_token" to refresh,
            "grant_type" to "refresh_token",
        ),
    )
    val next = readToken(json, refresh)
    if (next is TokenPoll.Ready) return next.auth
    throw YouTubeAuthExpired()
}

fun loadPlaylists(auth: YtAuth): Pair<YtAuth, List<Playlist>> {
    var current = if (auth.expiresAt <= System.currentTimeMillis() + 30_000) refreshAuth(auth) else auth
    return try {
        current to fetchPlaylists(current.accessToken)
    } catch (_: YouTubeAuthExpired) {
        current = refreshAuth(current)
        current to fetchPlaylists(current.accessToken)
    }
}

fun loadPlaylistVideos(auth: YtAuth, playlistId: String): Pair<YtAuth, List<VideoItem>> {
    var current = if (auth.expiresAt <= System.currentTimeMillis() + 30_000) refreshAuth(auth) else auth
    return try {
        current to fetchVideos(current.accessToken, playlistId)
    } catch (_: YouTubeAuthExpired) {
        current = refreshAuth(current)
        current to fetchVideos(current.accessToken, playlistId)
    }
}

internal const val AUDIO_UA =
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"

private var visitorCache: Pair<String, Long>? = null

fun audioStreamUrl(videoId: String): String {
    val visitor = youtubeVisitor()
    val client = JSONObject()
        .put("clientName", "VISIONOS")
        .put("clientVersion", "1.02")
        .put("deviceMake", "Apple")
        .put("deviceModel", "RealityDevice17,1")
        .put("userAgent", AUDIO_UA)
        .put("osName", "visionOS")
        .put("osVersion", "26.5.23O471")
        .put("hl", "en")
        .put("gl", "US")
        .put("visitorData", visitor)
    val body = JSONObject()
        .put("context", JSONObject().put("client", client))
        .put("videoId", videoId)
        .put("contentCheckOk", true)
        .put("racyCheckOk", true)
        .put(
            "playbackContext",
            JSONObject().put("contentPlaybackContext", JSONObject().put("html5Preference", "HTML5_PREF_WANTS")),
        )
    val connection = URL("https://www.youtube.com/youtubei/v1/player?prettyPrint=false").openConnection() as HttpURLConnection
    connection.requestMethod = "POST"
    connection.doOutput = true
    connection.connectTimeout = 20000
    connection.readTimeout = 20000
    connection.setRequestProperty("Content-Type", "application/json")
    connection.setRequestProperty("User-Agent", AUDIO_UA)
    connection.setRequestProperty("X-YouTube-Client-Name", "101")
    connection.setRequestProperty("X-YouTube-Client-Version", "1.02")
    connection.setRequestProperty("X-Goog-Visitor-Id", visitor)
    connection.setRequestProperty("Origin", "https://www.youtube.com")
    connection.outputStream.use { it.write(body.toString().toByteArray()) }
    val code = connection.responseCode
    val text = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.readText().orEmpty()
    connection.disconnect()
    if (code !in 200..299) error("audio")
    val formats = JSONObject(text).optJSONObject("streamingData")?.optJSONArray("adaptiveFormats")
    var fallback: String? = null
    var fallbackBitrate = -1
    if (formats != null) {
        for (index in 0 until formats.length()) {
            val item = formats.optJSONObject(index) ?: continue
            val mime = item.optString("mimeType")
            val url = item.optString("url")
            if (!mime.startsWith("audio/") || url.isBlank()) continue
            val itag = item.optInt("itag")
            if (itag == 140 || itag == 141) return url
            val bitrate = item.optInt("bitrate")
            if (mime.startsWith("audio/mp4") && bitrate >= fallbackBitrate) {
                fallback = url
                fallbackBitrate = bitrate
            } else if (fallback == null) {
                fallback = url
                fallbackBitrate = bitrate
            }
        }
    }
    return fallback ?: error("audio")
}

private fun youtubeVisitor(): String {
    val cached = visitorCache
    if (cached != null && cached.second > System.currentTimeMillis()) return cached.first
    val connection = URL("https://www.youtube.com/").openConnection() as HttpURLConnection
    connection.setRequestProperty("User-Agent", AUDIO_UA)
    connection.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
    connection.connectTimeout = 20000
    connection.readTimeout = 20000
    val html = connection.inputStream.bufferedReader().readText()
    connection.disconnect()
    val match = Regex("\"visitorData\":\"([^\"]+)\"").find(html) ?: error("visitor")
    val value = match.groupValues[1]
    visitorCache = value to System.currentTimeMillis() + 30 * 60 * 1000
    return value
}

fun readAuth(prefs: SharedPreferences): YtAuth? {
    val access = prefs.getString("ytAccess", null) ?: return null
    val expires = prefs.getLong("ytExpires", 0L)
    if (access.isBlank()) return null
    return YtAuth(access, prefs.getString("ytRefresh", null), expires)
}

fun writeAuth(prefs: SharedPreferences, auth: YtAuth) {
    prefs.edit()
        .putString("ytAccess", auth.accessToken)
        .putString("ytRefresh", auth.refreshToken)
        .putLong("ytExpires", auth.expiresAt)
        .apply()
}

fun clearAuth(prefs: SharedPreferences) {
    prefs.edit().remove("ytAccess").remove("ytRefresh").remove("ytExpires").remove("library").apply()
}

fun readLibrary(prefs: SharedPreferences): List<Playlist> {
    val raw = prefs.getString("library", null) ?: return emptyList()
    return try {
        val array = JSONArray(raw)
        buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val id = item.optString("id")
                val title = item.optString("title")
                if (id.isBlank() || title.isBlank()) continue
                add(Playlist(id, title, item.optString("author"), item.optString("thumb")))
            }
        }
    } catch (_: Exception) {
        emptyList()
    }
}

fun writeLibrary(prefs: SharedPreferences, playlists: List<Playlist>) {
    val array = JSONArray()
    playlists.forEach { playlist ->
        array.put(
            JSONObject()
                .put("id", playlist.id)
                .put("title", playlist.title)
                .put("author", playlist.author)
                .put("thumb", playlist.thumb),
        )
    }
    prefs.edit().putString("library", array.toString()).apply()
}

private fun fetchPlaylists(accessToken: String): List<Playlist> {
    val collected = mutableListOf<Playlist>()
    var page: String? = null
    repeat(4) {
        val url = buildString {
            append("https://www.googleapis.com/youtube/v3/playlists?part=snippet&mine=true&maxResults=50")
            if (!page.isNullOrBlank()) append("&pageToken=").append(URLEncoder.encode(page, "UTF-8"))
        }
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.setRequestProperty("Authorization", "Bearer $accessToken")
        connection.setRequestProperty("Accept", "application/json")
        connection.connectTimeout = 20000
        connection.readTimeout = 20000
        val code = connection.responseCode
        val text = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.readText().orEmpty()
        connection.disconnect()
        if (code == 401) throw YouTubeAuthExpired()
        if (code !in 200..299) error("playlists")
        val json = JSONObject(text)
        val items = json.optJSONArray("items")
        if (items != null) {
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                val id = item.optString("id")
                val snippet = item.optJSONObject("snippet") ?: continue
                val title = snippet.optString("title")
                if (id.isBlank() || title.isBlank()) continue
                collected.add(Playlist(id, title, snippet.optString("channelTitle"), thumbUrl(snippet)))
            }
        }
        page = json.optString("nextPageToken").ifBlank { null }
        if (page == null) return collected
    }
    return collected
}

private fun fetchVideos(accessToken: String, playlistId: String): List<VideoItem> {
    val collected = mutableListOf<VideoItem>()
    var page: String? = null
    repeat(4) {
        val url = buildString {
            append("https://www.googleapis.com/youtube/v3/playlistItems?part=snippet&maxResults=50&playlistId=")
            append(URLEncoder.encode(playlistId, "UTF-8"))
            if (!page.isNullOrBlank()) append("&pageToken=").append(URLEncoder.encode(page, "UTF-8"))
        }
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.setRequestProperty("Authorization", "Bearer $accessToken")
        connection.setRequestProperty("Accept", "application/json")
        connection.connectTimeout = 20000
        connection.readTimeout = 20000
        val code = connection.responseCode
        val text = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.readText().orEmpty()
        connection.disconnect()
        if (code == 401) throw YouTubeAuthExpired()
        if (code !in 200..299) error("videos")
        val json = JSONObject(text)
        val items = json.optJSONArray("items")
        if (items != null) {
            for (index in 0 until items.length()) {
                val snippet = items.optJSONObject(index)?.optJSONObject("snippet") ?: continue
                val videoId = snippet.optJSONObject("resourceId")?.optString("videoId").orEmpty()
                val title = snippet.optString("title")
                if (videoId.isBlank() || title.isBlank() || title == "Deleted video" || title == "Private video") continue
                val author = snippet.optString("videoOwnerChannelTitle").ifBlank { snippet.optString("channelTitle") }
                val thumb = thumbUrl(snippet).ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" }
                collected.add(VideoItem(videoId, title, author, thumb))
            }
        }
        page = json.optString("nextPageToken").ifBlank { null }
        if (page == null) return collected
    }
    return collected
}

private fun thumbUrl(snippet: JSONObject): String {
    val thumbs = snippet.optJSONObject("thumbnails") ?: return ""
    for (name in listOf("medium", "high", "standard", "default")) {
        val url = thumbs.optJSONObject(name)?.optString("url").orEmpty()
        if (url.isNotBlank()) return url
    }
    return ""
}

private fun readToken(json: JSONObject, refreshFallback: String?): TokenPoll {
    val error = json.optString("error")
    if (error == "authorization_pending") return TokenPoll.Pending
    if (error == "slow_down") return TokenPoll.Slow
    if (error == "access_denied") return TokenPoll.Failed("Sign-in was cancelled.", denied = true)
    if (error == "expired_token") return TokenPoll.Failed("That code expired. Try again.", expired = true)
    val access = json.optString("access_token")
    val expires = json.optInt("expires_in")
    if (access.isBlank() || expires <= 0) {
        return TokenPoll.Failed("Couldn't sign in to YouTube.")
    }
    val refresh = json.optString("refresh_token").ifBlank { refreshFallback }
    return TokenPoll.Ready(YtAuth(access, refresh, System.currentTimeMillis() + expires * 1000L))
}

private fun postForm(url: String, fields: Map<String, String>): JSONObject {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.requestMethod = "POST"
    connection.doOutput = true
    connection.connectTimeout = 20000
    connection.readTimeout = 20000
    connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
    val body = fields.entries.joinToString("&") { (key, value) ->
        "${URLEncoder.encode(key, "UTF-8")}=${URLEncoder.encode(value, "UTF-8")}"
    }
    connection.outputStream.use { it.write(body.toByteArray()) }
    val code = connection.responseCode
    val text = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.readText().orEmpty()
    connection.disconnect()
    if (text.isBlank()) return JSONObject().put("error", "failed")
    return JSONObject(text)
}
