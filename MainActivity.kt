package com.meuplayer

import android.Manifest
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import kotlinx.coroutines.delay
import java.io.File

/* ---------- Serviço de reprodução (notificação + tela de bloqueio) ---------- */

class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(), true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.repeatMode = Player.REPEAT_MODE_ALL
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        session = MediaSession.Builder(this, player).setSessionActivity(open).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        session?.let { it.player.release(); it.release() }
        session = null
        super.onDestroy()
    }
}

/* ---------- Tela principal ---------- */

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        // Pasta visível no gerenciador de arquivos: Android/media/com.meuplayer/
        val root = (externalMediaDirs.firstOrNull() ?: filesDir).apply { mkdirs() }
        val prefs = getSharedPreferences("player", 0)
        setContent {
            var mode by remember { mutableStateOf(prefs.getInt("theme", 0)) }
            val dark = when (mode) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }
            MaterialTheme(colorScheme = if (dark) DarkColors else LightColors) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    App(root, mode) { mode = it; prefs.edit().putInt("theme", it).apply() }
                }
            }
        }
    }
}

private val LightColors = lightColorScheme(
    primary = Color(0xFF6750A4), onPrimary = Color.White,
    primaryContainer = Color(0xFFEADDFF), onPrimaryContainer = Color(0xFF21005D),
    secondaryContainer = Color(0xFFE8DEF8), onSecondaryContainer = Color(0xFF1D192B),
    background = Color(0xFFFFFBFE), onBackground = Color(0xFF1C1B1F),
    surface = Color(0xFFFFFBFE), onSurface = Color(0xFF1C1B1F),
    surfaceVariant = Color(0xFFF1EAF7), onSurfaceVariant = Color(0xFF49454F)
)
private val DarkColors = darkColorScheme(
    primary = Color(0xFFD0BCFF), onPrimary = Color(0xFF381E72),
    primaryContainer = Color(0xFF4F378B), onPrimaryContainer = Color(0xFFEADDFF),
    secondaryContainer = Color(0xFF4A4458), onSecondaryContainer = Color(0xFFE8DEF8),
    background = Color(0xFF121016), onBackground = Color(0xFFE6E1E5),
    surface = Color(0xFF121016), onSurface = Color(0xFFE6E1E5),
    surfaceVariant = Color(0xFF26232C), onSurfaceVariant = Color(0xFFCAC4D0)
)

private val EXTS = setOf("mp3", "m4a", "ogg", "wav", "flac", "aac", "opus")
private val IMGS = setOf("jpg", "jpeg", "png", "webp")

private fun listSongs(dir: File): List<File> =
    dir.listFiles()?.filter { it.isFile && it.extension.lowercase() in EXTS }
        ?.sortedBy { it.name.lowercase() } ?: emptyList()

private fun listFolders(root: File): List<File> =
    root.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name.lowercase() } ?: emptyList()

// Foto da pasta: a primeira imagem (jpg, png, webp) encontrada dentro dela
private fun folderImage(dir: File?): File? =
    dir?.listFiles()?.filter { it.isFile && it.extension.lowercase() in IMGS }
        ?.minByOrNull { it.name.lowercase() }

private val thumbCache = HashMap<String, Bitmap?>()

private fun loadThumb(path: String): Bitmap? = thumbCache.getOrPut(path) {
    try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        var s = 1
        while (o.outWidth / (s * 2) >= 256 && o.outHeight / (s * 2) >= 256) s *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s })
    } catch (e: Exception) {
        null
    }
}

private fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

@Composable
private fun Thumb(path: String?, size: Dp, fallback: String) {
    val bmp = remember(path) { path?.let { loadThumb(it) } }
    val shape = RoundedCornerShape(size / 4)
    if (bmp != null) {
        Image(
            bmp.asImageBitmap(), null,
            Modifier.size(size).clip(shape),
            contentScale = ContentScale.Crop
        )
    } else {
        Box(
            Modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) { Text(fallback, fontSize = (size.value * 0.45f).sp) }
    }
}

@Composable
private fun Pill(text: String, onClick: () -> Unit) {
    Text(
        text, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    )
}

@Composable
fun App(root: File, themeMode: Int, onTheme: (Int) -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("player", 0) }
    val favs = remember {
        mutableStateListOf<String>().also { it.addAll(prefs.getStringSet("favs", emptySet())!!) }
    }
    fun toggleFav(f: File) {
        val p = f.absolutePath
        if (favs.contains(p)) favs.remove(p) else favs.add(p)
        prefs.edit().putStringSet("favs", favs.toSet()).apply()
    }

    var controller by remember { mutableStateOf<MediaController?>(null) }
    var shuffle by remember { mutableStateOf(prefs.getBoolean("shuffle", false)) }
    var title by remember { mutableStateOf("") }
    var folderName by remember { mutableStateOf("") }
    var art by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf(false) }
    var pos by remember { mutableStateOf(0L) }
    var dur by remember { mutableStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    var dragPos by remember { mutableStateOf(0f) }

    fun show(m: MediaMetadata) {
        title = m.title?.toString() ?: ""
        folderName = m.artist?.toString() ?: ""
        art = m.artworkUri?.path
    }

    DisposableEffect(Unit) {
        val token = SessionToken(ctx, ComponentName(ctx, PlaybackService::class.java))
        val future = MediaController.Builder(ctx, token).buildAsync()
        var mc: MediaController? = null
        val listener = object : Player.Listener {
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) { show(mediaMetadata) }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        }
        future.addListener({
            try {
                val c = future.get()
                mc = c
                c.addListener(listener)
                show(c.mediaMetadata)
                playing = c.isPlaying
                controller = c
            } catch (e: Exception) {
            }
        }, ContextCompat.getMainExecutor(ctx))
        onDispose {
            mc?.removeListener(listener)
            controller = null
            MediaController.releaseFuture(future)
        }
    }

    LaunchedEffect(controller) {
        while (true) {
            controller?.let {
                if (!dragging) pos = it.currentPosition
                dur = it.duration.coerceAtLeast(0L)
            }
            delay(500)
        }
    }

    fun play(list: List<File>, index: Int) {
        val c = controller ?: return
        val imgs = HashMap<File?, File?>()
        c.shuffleModeEnabled = shuffle
        c.setMediaItems(
            list.map { f ->
                val dir = f.parentFile
                val img = imgs.getOrPut(dir) { folderImage(dir) }
                MediaItem.Builder()
                    .setMediaId(f.absolutePath)
                    .setUri(Uri.fromFile(f))
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(f.nameWithoutExtension)
                            .setArtist(dir?.name ?: "")
                            .setArtworkUri(img?.let { Uri.fromFile(it) })
                            .build()
                    ).build()
            }, index, 0L
        )
        c.prepare()
        c.play()
    }

    var tab by remember { mutableStateOf(0) }
    var openFolder by remember { mutableStateOf<File?>(null) }
    var refresh by remember { mutableStateOf(0) }
    BackHandler(openFolder != null) { openFolder = null }
    val colors = MaterialTheme.colorScheme

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        val of = openFolder
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (of != null && tab == 0) {
                Text("←", fontSize = 26.sp, modifier = Modifier.clickable { openFolder = null }.padding(end = 12.dp))
            }
            Text(
                if (tab == 0 && of != null) of.name else "Meu Player",
                fontSize = 26.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
            )
            Pill(
                when (themeMode) { 1 -> "☀️ Claro"; 2 -> "🌙 Escuro"; else -> "🌓 Auto" }
            ) { onTheme((themeMode + 1) % 3) }
            Text("↻", fontSize = 22.sp, modifier = Modifier.clickable { refresh++ }.padding(12.dp))
        }
        TabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
            Tab(selected = tab == 0, onClick = { tab = 0; openFolder = null }, text = { Text("Pastas") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("♥ Favoritas") })
        }

        Box(Modifier.weight(1f)) {
            key(refresh) {
                if (tab == 0 && of == null) {
                    val folders = listFolders(root)
                    if (folders.isEmpty()) {
                        Text(
                            "Nenhuma pasta ainda.\n\nCrie pastas com músicas dentro de:\nAndroid/media/com.meuplayer/\n\nDepois toque em ↻ para atualizar.",
                            modifier = Modifier.padding(24.dp), color = colors.onSurfaceVariant
                        )
                    }
                    LazyColumn {
                        itemsIndexed(folders) { _, f ->
                            val img = remember(f, refresh) { folderImage(f)?.absolutePath }
                            val n = remember(f, refresh) { listSongs(f).size }
                            Row(
                                Modifier.fillMaxWidth().clickable { openFolder = f }
                                    .padding(horizontal = 20.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Thumb(img, 56.dp, "📁")
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(f.name, fontSize = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        if (n == 1) "1 música" else "$n músicas",
                                        fontSize = 13.sp, color = colors.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                } else {
                    val songs = if (tab == 1) favs.map { File(it) }.filter { it.exists() }
                    else listSongs(of!!)
                    if (songs.isEmpty()) {
                        Text(
                            if (tab == 1) "Nenhuma favorita ainda.\nToque no ♡ de uma música." else "Pasta vazia.",
                            modifier = Modifier.padding(24.dp), color = colors.onSurfaceVariant
                        )
                    }
                    LazyColumn {
                        itemsIndexed(songs) { i, f ->
                            val img = remember(f, refresh) { folderImage(f.parentFile)?.absolutePath }
                            val isCur = f.nameWithoutExtension == title && (f.parentFile?.name ?: "") == folderName
                            Row(
                                Modifier.fillMaxWidth().clickable { play(songs, i) }
                                    .padding(start = 20.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Thumb(img, 48.dp, "🎵")
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        f.nameWithoutExtension, fontSize = 16.sp, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = if (isCur) colors.primary else colors.onSurface,
                                        fontWeight = if (isCur) FontWeight.Bold else FontWeight.Normal
                                    )
                                    Text(
                                        f.parentFile?.name ?: "", fontSize = 12.sp, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant
                                    )
                                }
                                TextButton(onClick = { toggleFav(f) }) {
                                    Text(
                                        if (favs.contains(f.absolutePath)) "♥" else "♡", fontSize = 24.sp,
                                        color = colors.primary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (title.isNotEmpty()) {
            Card(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant)
            ) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Thumb(art, 56.dp, "🎵")
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                folderName, fontSize = 12.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant
                            )
                        }
                        Pill(if (shuffle) "🔀 Aleatório" else "➡ Sequencial") {
                            shuffle = !shuffle
                            prefs.edit().putBoolean("shuffle", shuffle).apply()
                            controller?.shuffleModeEnabled = shuffle
                        }
                    }
                    val maxV = dur.toFloat().coerceAtLeast(1f)
                    Slider(
                        value = (if (dragging) dragPos else pos.toFloat()).coerceIn(0f, maxV),
                        onValueChange = { dragging = true; dragPos = it },
                        onValueChangeFinished = {
                            controller?.seekTo(dragPos.toLong())
                            pos = dragPos.toLong()
                            dragging = false
                        },
                        valueRange = 0f..maxV
                    )
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(fmt(if (dragging) dragPos.toLong() else pos), fontSize = 12.sp, color = colors.onSurfaceVariant)
                        Text(fmt(dur), fontSize = 12.sp, color = colors.onSurfaceVariant)
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "⏮", fontSize = 28.sp,
                            modifier = Modifier.clip(CircleShape).clickable { controller?.seekToPrevious() }.padding(14.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Box(
                            Modifier.size(64.dp).clip(CircleShape).background(colors.primary)
                                .clickable { controller?.let { if (playing) it.pause() else it.play() } },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(if (playing) "⏸" else "▶", fontSize = 28.sp, color = colors.onPrimary)
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "⏭", fontSize = 28.sp,
                            modifier = Modifier.clip(CircleShape).clickable { controller?.seekToNext() }.padding(14.dp)
                        )
                    }
                }
            }
        }
    }
}
