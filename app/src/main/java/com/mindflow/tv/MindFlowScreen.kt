package com.mindflow.tv

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import kotlin.text.Charsets

private val Bg = Color(0xFF0E1110)
private val Surface = Color(0xFF171C19)
private val Surface2 = Color(0xFF222A25)
private val Fg = Color(0xFFE8EEE9)
private val Muted = Color(0xFF93A099)
private val Accent = Color(0xFFD5E2D8)
private val AccentFg = Color(0xFF121614)
private val Border = Color(0xFF2A332E)
private val ShapeLg = RoundedCornerShape(20.dp)
private val ShapeMd = RoundedCornerShape(12.dp)

private sealed interface Screen {
    data object Login : Screen
    data object Playlists : Screen
    data object Main : Screen
    data class Videos(val playlist: Playlist) : Screen
    data object Settings : Screen
    data class Playing(val playlist: Playlist, val video: VideoItem, val hours: Int) : Screen
}

private data class Session(val signedIn: Boolean, val confirmed: Boolean, val enabledIds: List<String>)

private data class LocalVideo(val uri: Uri, val name: String)

@Composable
fun MindFlowRoot() {
    val context = LocalContext.current
    val activity = context as Activity
    val prefs = remember { context.getSharedPreferences("mindflow", Context.MODE_PRIVATE) }
    val savedAuth = remember { readAuth(prefs) }
    var session by remember {
        mutableStateOf(readSession(prefs).let { if (savedAuth == null) it.copy(signedIn = false) else it })
    }
    var draft by remember { mutableStateOf(session.enabledIds) }
    var screen by remember {
        mutableStateOf<Screen>(
            when {
                savedAuth == null || !session.signedIn -> Screen.Login
                !session.confirmed -> Screen.Playlists
                else -> Screen.Main
            },
        )
    }
    var pending by remember { mutableStateOf<VideoItem?>(null) }
    var library by remember { mutableStateOf(if (savedAuth == null) emptyList() else readLibrary(prefs)) }
    var libraryLoading by remember { mutableStateOf(false) }
    var libraryError by remember { mutableStateOf<String?>(null) }
    var clips by remember { mutableStateOf<List<VideoItem>>(emptyList()) }
    var clipsFor by remember { mutableStateOf<String?>(null) }
    var clipsLoading by remember { mutableStateOf(false) }
    var clipsError by remember { mutableStateOf<String?>(null) }
    var videoUri by remember { mutableStateOf(prefs.getString("videoUri", null)?.let(Uri::parse)) }
    var videoName by remember { mutableStateOf(videoUri?.let { displayName(context, it) }) }

    fun rememberVideo(uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
        }
        prefs.edit().putString("videoUri", uri.toString()).apply()
        videoUri = uri
        videoName = displayName(context, uri)
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) rememberVideo(uri)
    }

    LaunchedEffect(screen) {
        if (screen != Screen.Main && screen != Screen.Playlists) return@LaunchedEffect
        val auth = readAuth(prefs) ?: return@LaunchedEffect
        if (library.isEmpty()) libraryLoading = true
        try {
            val result = withContext(Dispatchers.IO) { loadPlaylists(auth) }
            writeAuth(prefs, result.first)
            writeLibrary(prefs, result.second)
            library = result.second
            libraryError = null
        } catch (_: YouTubeAuthExpired) {
            clearAuth(prefs)
            session = Session(signedIn = false, confirmed = false, enabledIds = emptyList())
            writeSession(prefs, session)
            draft = emptyList()
            library = emptyList()
            screen = Screen.Login
        } catch (_: Exception) {
            libraryError = "Couldn't load your playlists."
        } finally {
            libraryLoading = false
        }
    }

    LaunchedEffect(screen) {
        val current = screen
        if (current !is Screen.Videos) return@LaunchedEffect
        if (clipsFor == current.playlist.id && clips.isNotEmpty()) return@LaunchedEffect
        val auth = readAuth(prefs) ?: return@LaunchedEffect
        clipsLoading = true
        clipsError = null
        try {
            val result = withContext(Dispatchers.IO) { loadPlaylistVideos(auth, current.playlist.id) }
            writeAuth(prefs, result.first)
            clips = result.second
            clipsFor = current.playlist.id
            clipsError = null
        } catch (_: YouTubeAuthExpired) {
            clearAuth(prefs)
            session = Session(signedIn = false, confirmed = false, enabledIds = emptyList())
            writeSession(prefs, session)
            draft = emptyList()
            library = emptyList()
            clips = emptyList()
            screen = Screen.Login
        } catch (_: Exception) {
            clipsError = "Couldn't load the videos in this playlist."
        } finally {
            clipsLoading = false
        }
    }

    val consumeBack = pending != null || screen !is Screen.Main
    BackHandler(enabled = consumeBack) {
        val current = screen
        when {
            pending != null -> pending = null
            current is Screen.Playing -> screen = Screen.Videos(current.playlist)
            current is Screen.Videos -> screen = Screen.Main
            current is Screen.Settings -> screen = Screen.Main
            current is Screen.Playlists && session.confirmed -> {
                draft = session.enabledIds
                screen = Screen.Main
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Bg)) {
        when (val current = screen) {
            Screen.Login -> LoginScreen(onSignedIn = { auth ->
                writeAuth(prefs, auth)
                session = Session(signedIn = true, confirmed = false, enabledIds = emptyList())
                writeSession(prefs, session)
                draft = emptyList()
                library = emptyList()
                libraryError = null
                screen = Screen.Playlists
            })
            Screen.Playlists -> PlaylistScreen(
                playlists = library,
                draft = draft,
                canBack = session.confirmed && pending == null,
                enabled = pending == null,
                loading = libraryLoading,
                error = libraryError,
                onToggle = { id ->
                    draft = if (draft.contains(id)) draft.filterNot { it == id } else draft + id
                },
                onOk = {
                    if (!(libraryLoading && library.isEmpty())) {
                        val known = library.map { it.id }.toSet()
                        val enabled = draft.filter { known.contains(it) }
                        session = Session(signedIn = true, confirmed = true, enabledIds = enabled)
                        writeSession(prefs, session)
                        draft = enabled
                        screen = Screen.Main
                    }
                },
                onBack = {
                    draft = session.enabledIds
                    screen = Screen.Main
                },
            )
            Screen.Main -> MainScreen(
                playlists = library.filter { session.enabledIds.contains(it.id) },
                enabled = pending == null,
                onOpen = {
                    clips = emptyList()
                    clipsFor = null
                    clipsError = null
                    screen = Screen.Videos(it)
                },
                onPlaylists = {
                    draft = session.enabledIds
                    screen = Screen.Playlists
                },
                onSettings = { screen = Screen.Settings },
            )
            is Screen.Videos -> VideosScreen(
                playlist = current.playlist,
                videos = if (clipsFor == current.playlist.id) clips else emptyList(),
                loading = clipsLoading && clipsFor != current.playlist.id || (clipsLoading && clips.isEmpty()),
                error = clipsError,
                enabled = pending == null,
                onOpen = { pending = it },
                onBack = { screen = Screen.Main },
            )
            Screen.Settings -> SettingsScreen(
                activity = activity,
                videoName = videoName,
                onChooseFile = { picker.launch(arrayOf("video/*")) },
                onVideo = ::rememberVideo,
                onBack = { screen = Screen.Main },
            )
            is Screen.Playing -> PlayingScreen(
                title = current.video.title,
                videoId = current.video.id,
                hours = current.hours,
                videoUri = videoUri,
                onStop = { screen = Screen.Videos(current.playlist) },
            )
        }
        val chosen = pending
        if (chosen != null) {
            DurationDialog(
                title = chosen.title,
                onPick = { hours ->
                    val current = screen
                    if (current is Screen.Videos) {
                        pending = null
                        screen = Screen.Playing(current.playlist, chosen, hours)
                    }
                },
                onBack = { pending = null },
            )
        }
    }
}

@Composable
private fun LoginScreen(onSignedIn: (YtAuth) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var phase by remember { mutableStateOf("idle") }
    var userCode by remember { mutableStateOf("") }
    var verifyUrl by remember { mutableStateOf("https://www.google.com/device") }
    var message by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(phase) { runCatching { focus.requestFocus() } }
    BackHandler(enabled = phase == "starting" || phase == "waiting") {
        job?.cancel()
        phase = "idle"
        message = null
    }
    Box(Modifier.fillMaxSize().padding(48.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(520.dp).clip(RoundedCornerShape(36.dp)).background(Surface).border(1.dp, Border, RoundedCornerShape(36.dp)).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("MindFlow", color = Fg, fontFamily = FontFamily.Serif, fontSize = 56.sp, fontWeight = FontWeight.Medium)
            if (phase == "waiting") {
                Text("On your phone or computer, open Google and enter this code.", color = Muted, fontSize = 18.sp)
                Text(userCode, color = Fg, fontSize = 40.sp, fontWeight = FontWeight.Medium)
                Text("google.com/device", color = Muted, fontSize = 18.sp)
                TvButton(
                    "Open Google sign-in",
                    {
                        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(verifyUrl))
                        runCatching { context.startActivity(intent) }
                    },
                    primary = true,
                    modifier = Modifier.focusRequester(focus),
                )
                TvButton("Cancel", {
                    job?.cancel()
                    phase = "idle"
                    message = null
                })
            } else {
                Text("Sign in with YouTube to choose the playlists on this screen.", color = Muted, fontSize = 18.sp)
                if (message != null) Text(message.orEmpty(), color = Muted, fontSize = 18.sp)
                TvButton(
                    if (phase == "starting") "Contacting Google…" else "Sign in with YouTube",
                    {
                        if (phase == "starting" || phase == "waiting") return@TvButton
                        message = null
                        phase = "starting"
                        job = scope.launch {
                            try {
                                val started = withContext(Dispatchers.IO) { startDevice() }
                                userCode = started.userCode
                                verifyUrl = started.verificationUrl
                                phase = "waiting"
                                var interval = started.interval
                                var deviceCode = started.deviceCode
                                val deadline = System.currentTimeMillis() + started.expiresIn.coerceAtLeast(300) * 1000L
                                while (isActive && System.currentTimeMillis() < deadline) {
                                    delay(interval * 1000L)
                                    if (!isActive || System.currentTimeMillis() >= deadline) break
                                    val result = try {
                                        withContext(Dispatchers.IO) { pollDevice(deviceCode) }
                                    } catch (_: Exception) {
                                        if (!isActive) return@launch
                                        continue
                                    }
                                    when (result) {
                                        TokenPoll.Pending -> Unit
                                        TokenPoll.Slow -> interval += 5
                                        is TokenPoll.Ready -> {
                                            onSignedIn(result.auth)
                                            return@launch
                                        }
                                        is TokenPoll.Failed -> {
                                            if (result.denied) {
                                                message = result.message
                                                phase = "error"
                                                return@launch
                                            }
                                            if (result.expired && System.currentTimeMillis() + 60_000 < deadline) {
                                                val next = try {
                                                    withContext(Dispatchers.IO) { startDevice() }
                                                } catch (_: Exception) {
                                                    null
                                                }
                                                if (next != null) {
                                                    deviceCode = next.deviceCode
                                                    interval = next.interval
                                                    userCode = next.userCode
                                                    verifyUrl = next.verificationUrl
                                                }
                                            } else if (result.expired) {
                                                break
                                            }
                                        }
                                    }
                                }
                                if (!isActive) return@launch
                                message = "That code expired. Try again."
                                phase = "error"
                            } catch (_: Exception) {
                                if (!isActive) return@launch
                                message = "Couldn't sign in to YouTube."
                                phase = "error"
                            }
                        }
                    },
                    primary = true,
                    modifier = Modifier.focusRequester(focus),
                )
            }
        }
    }
}

@Composable
private fun PlaylistScreen(
    playlists: List<Playlist>,
    draft: List<String>,
    canBack: Boolean,
    enabled: Boolean,
    loading: Boolean,
    error: String?,
    onToggle: (String) -> Unit,
    onOk: () -> Unit,
    onBack: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 28.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Playlists", color = Fg, fontFamily = FontFamily.Serif, fontSize = 40.sp, fontWeight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (canBack) TvButton("Back", onBack, enabled = enabled)
                TvButton("OK", onOk, primary = true, enabled = enabled)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text("Turn on the playlists that should appear on the main screen.", color = Muted, fontSize = 18.sp)
        if (loading && playlists.isEmpty()) Text("Loading your playlists…", color = Muted, fontSize = 18.sp)
        if (error != null) Text(error, color = Muted, fontSize = 18.sp)
        if (!loading && error == null && playlists.isEmpty()) Text("This YouTube account has no playlists.", color = Muted, fontSize = 18.sp)
        Spacer(Modifier.height(16.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize()) {
            itemsIndexed(playlists, key = { _, item -> item.id }) { index, playlist ->
                val on = draft.contains(playlist.id)
                val interaction = remember(playlist.id) { MutableInteractionSource() }
                val focused by interaction.collectIsFocusedAsState()
                Row(
                    Modifier
                        .fillMaxWidth()
                        .then(if (index == 0) Modifier.focusRequester(focus) else Modifier)
                        .clip(ShapeLg)
                        .background(Surface)
                        .border(2.dp, if (focused) Accent else Border, ShapeLg)
                        .clickable(interactionSource = interaction, indication = null, enabled = enabled) { onToggle(playlist.id) }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    AsyncImage(
                        model = playlist.thumb,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(width = 128.dp, height = 72.dp).clip(ShapeMd).background(Surface2),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(playlist.title, color = Fg, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                        Text(playlist.author, color = Muted, fontSize = 16.sp)
                    }
                    SwitchMark(on)
                }
            }
        }
    }
}

@Composable
private fun SwitchMark(on: Boolean) {
    Box(
        Modifier
            .size(width = 52.dp, height = 32.dp)
            .clip(CircleShape)
            .background(if (on) Accent else Surface2)
            .padding(4.dp),
    ) {
        Box(
            Modifier
                .size(24.dp)
                .align(if (on) Alignment.CenterEnd else Alignment.CenterStart)
                .clip(CircleShape)
                .background(if (on) AccentFg else Muted),
        )
    }
}

@Composable
private fun MainScreen(
    playlists: List<Playlist>,
    enabled: Boolean,
    onOpen: (Playlist) -> Unit,
    onPlaylists: () -> Unit,
    onSettings: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(playlists.size) { runCatching { focus.requestFocus() } }
    Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 28.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("MindFlow", color = Fg, fontFamily = FontFamily.Serif, fontSize = 40.sp, fontWeight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvButton(
                    "Playlists",
                    onPlaylists,
                    enabled = enabled,
                    modifier = if (playlists.isEmpty()) Modifier.focusRequester(focus) else Modifier,
                )
                TvButton("Settings", onSettings, enabled = enabled)
            }
        }
        Spacer(Modifier.height(20.dp))
        if (playlists.isEmpty()) {
            Text("No playlists selected.", color = Muted, fontSize = 20.sp)
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(240.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                gridItems(playlists, key = { it.id }) { playlist ->
                    val interaction = remember(playlist.id) { MutableInteractionSource() }
                    val focused by interaction.collectIsFocusedAsState()
                    val first = playlist.id == playlists.first().id
                    Column(
                        Modifier
                            .then(if (first) Modifier.focusRequester(focus) else Modifier)
                            .clip(ShapeLg)
                            .background(Surface)
                            .border(2.dp, if (focused) Accent else Border, ShapeLg)
                            .clickable(interactionSource = interaction, indication = null, enabled = enabled) { onOpen(playlist) }
                            .padding(10.dp),
                    ) {
                        AsyncImage(
                            model = playlist.thumb,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxWidth().height(124.dp).clip(ShapeMd).background(Surface2),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(playlist.title, color = Fg, fontSize = 18.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun VideosScreen(
    playlist: Playlist,
    videos: List<VideoItem>,
    loading: Boolean,
    error: String?,
    enabled: Boolean,
    onOpen: (VideoItem) -> Unit,
    onBack: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(playlist.id, videos.size, loading) { runCatching { focus.requestFocus() } }
    Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 28.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(playlist.title, color = Fg, fontFamily = FontFamily.Serif, fontSize = 40.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            TvButton("Back", onBack, enabled = enabled, modifier = if (videos.isEmpty()) Modifier.focusRequester(focus) else Modifier)
        }
        Spacer(Modifier.height(12.dp))
        if (loading && videos.isEmpty()) Text("Loading videos…", color = Muted, fontSize = 18.sp)
        if (error != null) Text(error, color = Muted, fontSize = 18.sp)
        if (!loading && error == null && videos.isEmpty()) Text("This playlist has no videos.", color = Muted, fontSize = 18.sp)
        if (videos.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            LazyVerticalGrid(
                columns = GridCells.Adaptive(240.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                gridItems(videos, key = { it.id }) { video ->
                    val interaction = remember(video.id) { MutableInteractionSource() }
                    val focused by interaction.collectIsFocusedAsState()
                    val first = video.id == videos.first().id
                    Column(
                        Modifier
                            .then(if (first) Modifier.focusRequester(focus) else Modifier)
                            .clip(ShapeLg)
                            .background(Surface)
                            .border(2.dp, if (focused) Accent else Border, ShapeLg)
                            .clickable(interactionSource = interaction, indication = null, enabled = enabled) { onOpen(video) }
                            .padding(10.dp),
                    ) {
                        AsyncImage(
                            model = video.thumb,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxWidth().height(124.dp).clip(ShapeMd).background(Surface2),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(video.title, color = Fg, fontSize = 18.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun DurationDialog(title: String, onPick: (Int) -> Unit, onBack: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xCC0E1110)).padding(48.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(420.dp).clip(RoundedCornerShape(28.dp)).background(Surface).border(1.dp, Border, RoundedCornerShape(28.dp)).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, color = Fg, fontFamily = FontFamily.Serif, fontSize = 32.sp, fontWeight = FontWeight.Medium)
            Text("Play audio for", color = Muted, fontSize = 18.sp)
            listOf(1, 2, 3).forEach { hours ->
                TvButton(
                    if (hours == 1) "1 hour" else "$hours hours",
                    { onPick(hours) },
                    modifier = if (hours == 1) Modifier.fillMaxWidth().focusRequester(focus) else Modifier.fillMaxWidth(),
                )
            }
            TvButton("Back", onBack, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun SettingsScreen(
    activity: Activity,
    videoName: String?,
    onChooseFile: () -> Unit,
    onVideo: (Uri) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    var status by remember { mutableStateOf<String?>(null) }
    var phase by remember { mutableStateOf("idle") }
    var offer by remember { mutableStateOf<ReleaseOffer?>(null) }
    var percent by remember { mutableIntStateOf(0) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var library by remember { mutableStateOf<List<LocalVideo>?>(null) }
    val dialogOpen = phase == "available" || phase == "downloading" || library != null
    val permission = if (Build.VERSION.SDK_INT >= 33) {
        android.Manifest.permission.READ_MEDIA_VIDEO
    } else {
        android.Manifest.permission.READ_EXTERNAL_STORAGE
    }
    val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) library = listVideos(activity)
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    fun closeUpgrade() {
        downloadJob?.cancel()
        downloadJob = null
        phase = "idle"
        percent = 0
    }

    BackHandler(enabled = dialogOpen) {
        if (library != null && phase != "available" && phase != "downloading") library = null
        else closeUpgrade()
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Settings", color = Fg, fontFamily = FontFamily.Serif, fontSize = 40.sp, fontWeight = FontWeight.Medium)
                TvButton("Back", onBack, modifier = Modifier.focusRequester(focus), enabled = !dialogOpen)
            }
            Text("Background video", color = Fg, fontSize = 22.sp, fontWeight = FontWeight.Medium)
            Text("Loops while YouTube audio is playing. Stops when you press Back.", color = Muted, fontSize = 18.sp)
            Text(if (videoName == null) "No video set" else videoName, color = Muted, fontSize = 18.sp)
            TvButton("Choose video on SD card", {
                val granted = ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED
                if (granted) library = listVideos(activity) else requestPermission.launch(permission)
            }, primary = true, enabled = !dialogOpen)
            UpgradeCard(
                status = status,
                checking = phase == "checking",
                enabled = !dialogOpen && phase != "checking",
                onCheck = {
                    status = null
                    phase = "checking"
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { checkRelease(BuildConfig.VERSION_NAME) }
                        when (result) {
                            is CheckResult.Update -> {
                                offer = result.offer
                                phase = "available"
                            }
                            CheckResult.Current -> {
                                status = "You're up to date"
                                phase = "idle"
                            }
                            CheckResult.Failed -> {
                                status = "Couldn't check for an update."
                                phase = "idle"
                            }
                        }
                    }
                },
            )
        }
        val videos = library
        if (videos != null && phase != "available" && phase != "downloading") {
            VideoLibraryDialog(
                videos = videos,
                onPick = { video ->
                    onVideo(video.uri)
                    library = null
                },
                onBrowse = {
                    library = null
                    onChooseFile()
                },
                onBack = { library = null },
            )
        }
        if (phase == "available" || phase == "downloading") {
            UpgradeDialog(
                version = offer?.version.orEmpty(),
                downloading = phase == "downloading",
                percent = percent,
                onLater = { closeUpgrade() },
                onUpgrade = {
                    val url = offer?.url ?: return@UpgradeDialog
                    percent = 0
                    phase = "downloading"
                    downloadJob = scope.launch {
                        val running = this
                        try {
                            val file = withContext(Dispatchers.IO) {
                                downloadApk(activity, url, { value ->
                                    scope.launch { percent = value }
                                }) { !running.isActive }
                            }
                            if (!running.isActive || file == null) return@launch
                            val opened = openInstaller(activity, file)
                            phase = "idle"
                            percent = 0
                            if (!opened) status = "Allow MindFlow to install updates, then tap Upgrade again."
                        } catch (_: Exception) {
                            if (!running.isActive) return@launch
                            status = "Couldn't download the update."
                            phase = "idle"
                            percent = 0
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun VideoLibraryDialog(
    videos: List<LocalVideo>,
    onPick: (LocalVideo) -> Unit,
    onBrowse: () -> Unit,
    onBack: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xCC0E1110)).padding(48.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(520.dp).height(420.dp).clip(RoundedCornerShape(28.dp)).background(Surface).border(1.dp, Border, RoundedCornerShape(28.dp)).padding(24.dp),
        ) {
            Text("SD card videos", color = Fg, fontFamily = FontFamily.Serif, fontSize = 32.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(12.dp))
            if (videos.isEmpty()) {
                Text("No videos found on the SD card.", color = Muted, fontSize = 18.sp)
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(videos, key = { it.uri.toString() }) { video ->
                    val first = video.uri == videos.first().uri
                    TvButton(video.name, { onPick(video) }, modifier = Modifier.fillMaxWidth().then(if (first) Modifier.focusRequester(focus) else Modifier))
                }
            }
            Spacer(Modifier.height(12.dp))
            TvButton("Browse files", onBrowse, modifier = Modifier.fillMaxWidth().then(if (videos.isEmpty()) Modifier.focusRequester(focus) else Modifier))
            Spacer(Modifier.height(8.dp))
            TvButton("Back", onBack, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun UpgradeCard(status: String?, checking: Boolean, enabled: Boolean, onCheck: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Column(
        Modifier
            .width(420.dp)
            .clip(ShapeLg)
            .background(Surface)
            .border(2.dp, if (focused) Accent else Border, ShapeLg)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onCheck)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("Check for Upgrade", color = Fg, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        if (checking) Text("Checking…", color = Muted, fontSize = 16.sp)
        if (status != null) Text(status, color = Muted, fontSize = 16.sp)
    }
}

@Composable
private fun UpgradeDialog(
    version: String,
    downloading: Boolean,
    percent: Int,
    onUpgrade: () -> Unit,
    onLater: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(downloading) {
        if (!downloading) runCatching { focus.requestFocus() }
    }
    Box(Modifier.fillMaxSize().background(Color(0xCC0E1110)).padding(48.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(420.dp).clip(RoundedCornerShape(28.dp)).background(Surface).border(1.dp, Border, RoundedCornerShape(28.dp)).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Update available", color = Fg, fontFamily = FontFamily.Serif, fontSize = 32.sp, fontWeight = FontWeight.Medium)
            Text(version, color = Muted, fontSize = 18.sp)
            if (downloading) {
                Text("$percent%", color = Fg, fontSize = 48.sp, fontWeight = FontWeight.Medium)
            } else {
                TvButton("Upgrade", onUpgrade, primary = true, modifier = Modifier.fillMaxWidth().focusRequester(focus))
                TvButton("Later", onLater, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PlayingScreen(title: String, videoId: String, hours: Int, videoUri: Uri?, onStop: () -> Unit) {
    val focus = remember { FocusRequester() }
    var left by remember(hours) { mutableStateOf(hours * 3_600_000L) }
    LaunchedEffect(hours) {
        val end = System.currentTimeMillis() + hours * 3_600_000L
        while (true) {
            val remain = end - System.currentTimeMillis()
            if (remain <= 0) {
                left = 0
                onStop()
                break
            }
            left = remain
            kotlinx.coroutines.delay(250)
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val activity = LocalContext.current as Activity
    DisposableEffect(Unit) {
        activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val audio = activity.getSystemService(AudioManager::class.java)
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .build()
        audio.requestAudioFocus(request)
        onDispose {
            audio.abandonAudioFocusRequest(request)
            activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    Box(Modifier.fillMaxSize().background(Bg)) {
        if (videoUri != null) {
            LoopVideo(videoUri)
        } else {
            Box(Modifier.fillMaxSize().background(Bg))
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 28.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                TvButton("Back", onStop, modifier = Modifier.focusRequester(focus))
                Column(
                    Modifier.clip(ShapeMd).background(Color(0xC70E1110)).border(1.dp, Color(0x2EE8EEE9), ShapeMd).padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.End,
                ) {
                    Text(formatClock(left), color = Fg, fontSize = 40.sp, fontWeight = FontWeight.Medium)
                    Text("remaining", color = Muted, fontSize = 16.sp)
                }
            }
            Column(
                Modifier.clip(ShapeMd).background(Color(0xC70E1110)).border(1.dp, Color(0x2EE8EEE9), ShapeMd).padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(title, color = Fg, fontFamily = FontFamily.Serif, fontSize = 28.sp, fontWeight = FontWeight.Medium)
            }
        }
        YoutubeAudio(videoId)
    }
}

@Composable
private fun YoutubeAudio(videoId: String) {
    val scope = rememberCoroutineScope()
    DisposableEffect(videoId) {
        val player = MediaPlayer()
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
        )
        val relay = arrayOfNulls<LoopbackAudio>(1)
        val job = scope.launch(Dispatchers.IO) {
            val url = runCatching { audioStreamUrl(videoId) }.getOrNull() ?: return@launch
            if (!isActive) return@launch
            val loop = LoopbackAudio(url)
            relay[0] = loop
            withContext(Dispatchers.Main) {
                if (!isActive) return@withContext
                player.setDataSource("http://127.0.0.1:${loop.port}/a")
                player.setOnPreparedListener { ready ->
                    try {
                        ready.start()
                    } catch (_: Exception) {
                    }
                }
                player.setOnErrorListener { _, _, _ -> true }
                player.prepareAsync()
            }
        }
        onDispose {
            job.cancel()
            relay[0]?.close()
            try {
                player.setOnPreparedListener(null)
                player.setOnErrorListener(null)
                player.release()
            } catch (_: Exception) {
            }
        }
    }
}

private class LoopbackAudio(private val streamUrl: String) : Thread("mindflow-audio") {
    private val server = ServerSocket(0)
    val port: Int = server.localPort

    @Volatile
    private var open = true

    init {
        isDaemon = true
        start()
    }

    fun close() {
        open = false
        try {
            server.close()
        } catch (_: Exception) {
        }
    }

    override fun run() {
        while (open) {
            val client = try {
                server.accept()
            } catch (_: Exception) {
                break
            }
            try {
                client.soTimeout = 2000
                val request = readHeader(client.getInputStream())
                val range = request.lineSequence().firstOrNull { it.startsWith("Range:", ignoreCase = true) }?.substringAfter(":")?.trim()
                val source = URL(streamUrl).openConnection() as HttpURLConnection
                source.instanceFollowRedirects = true
                source.setRequestProperty("User-Agent", AUDIO_UA)
                if (!range.isNullOrBlank()) source.setRequestProperty("Range", range)
                source.connectTimeout = 20000
                source.readTimeout = 20000
                val code = source.responseCode
                val out = client.getOutputStream()
                if (code != 200 && code != 206) {
                    out.write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    source.disconnect()
                    continue
                }
                val type = source.contentType ?: "audio/mp4"
                val status = if (code == 206) "206 Partial Content" else "200 OK"
                val head = buildString {
                    append("HTTP/1.1 ").append(status).append("\r\n")
                    append("Content-Type: ").append(type).append("\r\n")
                    append("Accept-Ranges: bytes\r\n")
                    val length = source.getHeaderField("Content-Length")
                    if (!length.isNullOrBlank()) append("Content-Length: ").append(length).append("\r\n")
                    val contentRange = source.getHeaderField("Content-Range")
                    if (!contentRange.isNullOrBlank()) append("Content-Range: ").append(contentRange).append("\r\n")
                    append("Connection: close\r\n\r\n")
                }
                out.write(head.toByteArray())
                source.inputStream.use { it.copyTo(out) }
                out.flush()
                source.disconnect()
            } catch (_: Exception) {
            } finally {
                try {
                    client.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun readHeader(input: java.io.InputStream): String {
        val raw = java.io.ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (raw.size() < 8192) {
            val count = try {
                input.read(buf)
            } catch (_: Exception) {
                break
            }
            if (count <= 0) break
            raw.write(buf, 0, count)
            if (raw.toString(Charsets.ISO_8859_1.name()).contains("\r\n\r\n")) break
        }
        return raw.toString(Charsets.ISO_8859_1.name())
    }
}

@Composable
private fun LoopVideo(uri: Uri) {
    AndroidView(
        factory = { context ->
            LoopVideoView(context, uri).apply {
                isFocusable = false
                isFocusableInTouchMode = false
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
        },
        modifier = Modifier.fillMaxSize(),
        onRelease = { it.releasePlayer() },
    )
}

@SuppressLint("ViewConstructor")
private class LoopVideoView(context: Context, private val uri: Uri) : TextureView(context), TextureView.SurfaceTextureListener {
    private var player: MediaPlayer? = null

    init {
        surfaceTextureListener = this
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        val mp = MediaPlayer()
        player = mp
        mp.setSurface(Surface(surface))
        try {
            mp.setDataSource(context, uri)
            mp.isLooping = true
            mp.setVolume(0f, 0f)
            mp.setOnVideoSizeChangedListener { _, videoWidth, videoHeight ->
                cover(width, height, videoWidth, videoHeight)
            }
            mp.setOnPreparedListener { prepared ->
                cover(width, height, prepared.videoWidth, prepared.videoHeight)
                prepared.start()
            }
            mp.prepareAsync()
        } catch (_: Exception) {
            mp.release()
            player = null
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        val mp = player ?: return
        if (mp.videoWidth > 0) cover(width, height, mp.videoWidth, mp.videoHeight)
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        releasePlayer()
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    fun releasePlayer() {
        player?.run {
            setOnPreparedListener(null)
            setOnVideoSizeChangedListener(null)
            try {
                stop()
            } catch (_: Exception) {
            }
            release()
        }
        player = null
    }

    private fun cover(viewW: Int, viewH: Int, videoW: Int, videoH: Int) {
        if (viewW == 0 || viewH == 0 || videoW == 0 || videoH == 0) return
        val viewRatio = viewW.toFloat() / viewH
        val videoRatio = videoW.toFloat() / videoH
        val scaleX: Float
        val scaleY: Float
        if (videoRatio > viewRatio) {
            scaleX = videoRatio / viewRatio
            scaleY = 1f
        } else {
            scaleX = 1f
            scaleY = viewRatio / videoRatio
        }
        val matrix = Matrix()
        matrix.setScale(scaleX, scaleY, viewW / 2f, viewH / 2f)
        setTransform(matrix)
    }
}

@Composable
private fun TvButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Box(
        modifier
            .clip(ShapeMd)
            .background(if (primary) Accent else Color.Transparent)
            .border(2.dp, if (focused) Accent else if (primary) Accent else Border, ShapeMd)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (primary) AccentFg else Fg, fontSize = 18.sp, fontWeight = FontWeight.Medium)
    }
}

private fun formatClock(ms: Long): String {
    val total = (ms.coerceAtLeast(0) + 999) / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return "%02d:%02d:%02d".format(h, m, s)
}

private fun readSession(prefs: android.content.SharedPreferences): Session {
    val ids = prefs.getString("enabledIds", "").orEmpty().split(",").filter { it.isNotBlank() }
    return Session(
        signedIn = prefs.getBoolean("signedIn", false),
        confirmed = prefs.getBoolean("confirmed", false),
        enabledIds = ids,
    )
}

private fun writeSession(prefs: android.content.SharedPreferences, session: Session) {
    prefs.edit()
        .putBoolean("signedIn", session.signedIn)
        .putBoolean("confirmed", session.confirmed)
        .putString("enabledIds", session.enabledIds.joinToString(","))
        .apply()
}

private fun displayName(context: Context, uri: Uri): String {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val name = cursor.getString(0)
            if (!name.isNullOrBlank()) return name
        }
    }
    return "Video"
}

private fun listVideos(context: Context): List<LocalVideo> {
    val videos = mutableListOf<LocalVideo>()
    val collection = if (Build.VERSION.SDK_INT >= 29) {
        MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
    } else {
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    }
    val projection = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME)
    context.contentResolver.query(
        collection,
        projection,
        null,
        null,
        "${MediaStore.Video.Media.DATE_ADDED} DESC",
    )?.use { cursor ->
        val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
        val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
        while (cursor.moveToNext()) {
            val id = cursor.getLong(idColumn)
            val name = cursor.getString(nameColumn) ?: "Video"
            videos.add(LocalVideo(android.content.ContentUris.withAppendedId(collection, id), name))
        }
    }
    return videos
}
