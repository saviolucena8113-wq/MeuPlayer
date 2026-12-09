package com.meuplayer

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Pasta visível no gerenciador de arquivos: Android/media/com.meuplayer/
        val root = (externalMediaDirs.firstOrNull() ?: filesDir).apply { mkdirs() }
        setContent { MaterialTheme { App(root) } }
    }
}

private val EXTS = setOf("mp3", "m4a", "ogg", "wav", "flac", "aac", "opus")

private fun listSongs(dir: File): List<File> =
    dir.listFiles()?.filter { it.isFile && it.extension.lowercase() in EXTS }
        ?.sortedBy { it.name.lowercase() } ?: emptyList()

private fun listFolders(root: File): List<File> =
    root.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name.lowercase() } ?: emptyList()

@Composable
fun App(root: File) {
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

    val player = remember {
        ExoPlayer.Builder(ctx).build().apply {
            setWakeMode(C.WAKE_MODE_LOCAL)
            repeatMode = Player.REPEAT_MODE_ALL
        }
    }
    var shuffle by remember { mutableStateOf(false) }
    var current by remember { mutableStateOf("") }
    var playing by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        val l = object : Player.Listener {
            override fun onMediaItemTransition(m: MediaItem?, reason: Int) {
                current = m?.mediaMetadata?.title?.toString() ?: ""
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        }
        player.addListener(l)
        onDispose { player.removeListener(l); player.release() }
    }

    fun play(list: List<File>, index: Int) {
        player.shuffleModeEnabled = shuffle
        player.setMediaItems(
            list.map {
                MediaItem.Builder().setUri(Uri.fromFile(it))
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(it.nameWithoutExtension).build())
                    .build()
            }, index, 0L
        )
        player.prepare()
        player.play()
    }

    var tab by remember { mutableStateOf(0) }
    var openFolder by remember { mutableStateOf<File?>(null) }
    var refresh by remember { mutableStateOf(0) }
    BackHandler(openFolder != null) { openFolder = null }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp, 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Meu Player", fontSize = 22.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { refresh++ }) { Text("Atualizar") }
        }
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0; openFolder = null }, text = { Text("Pastas") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("♥ Favoritas") })
        }

        Box(Modifier.weight(1f)) {
            key(refresh) {
                if (tab == 0 && openFolder == null) {
                    val folders = listFolders(root)
                    if (folders.isEmpty()) {
                        Text(
                            "Nenhuma pasta ainda.\nCrie pastas com músicas dentro de:\nAndroid/media/com.meuplayer/\ne toque em Atualizar.",
                            modifier = Modifier.padding(24.dp)
                        )
                    }
                    LazyColumn {
                        itemsIndexed(folders) { _, f ->
                            Text(
                                "📁  ${f.name}",
                                fontSize = 18.sp,
                                modifier = Modifier.fillMaxWidth().clickable { openFolder = f }.padding(16.dp)
                            )
                        }
                    }
                } else {
                    val songs = if (tab == 0) listSongs(openFolder!!)
                    else favs.map { File(it) }.filter { it.exists() }
                    if (songs.isEmpty()) {
                        Text(
                            if (tab == 1) "Nenhuma favorita ainda. Toque no ♡ de uma música." else "Pasta vazia.",
                            modifier = Modifier.padding(24.dp)
                        )
                    }
                    LazyColumn {
                        itemsIndexed(songs) { i, f ->
                            Row(
                                Modifier.fillMaxWidth().clickable { play(songs, i) }.padding(start = 16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    f.nameWithoutExtension, fontSize = 16.sp, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { toggleFav(f) }) {
                                    Text(if (favs.contains(f.absolutePath)) "♥" else "♡", fontSize = 24.sp)
                                }
                            }
                        }
                    }
                }
            }
        }

        Surface(tonalElevation = 6.dp) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp)) {
                Text(
                    if (current.isEmpty()) "Nada tocando" else current,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { player.seekToPrevious() }) { Text("⏮", fontSize = 26.sp) }
                    TextButton(onClick = { if (playing) player.pause() else player.play() }) {
                        Text(if (playing) "⏸" else "▶", fontSize = 30.sp)
                    }
                    TextButton(onClick = { player.seekToNext() }) { Text("⏭", fontSize = 26.sp) }
                    FilledTonalButton(onClick = {
                        shuffle = !shuffle
                        player.shuffleModeEnabled = shuffle
                    }) { Text(if (shuffle) "🔀 Aleatório" else "➡ Sequencial") }
                }
            }
        }
    }
}
