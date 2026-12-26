package com.meuplayer

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.MediaStore
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.util.LruCache
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.widget.Toast
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Pasta visível no gerenciador de arquivos: Android/media/com.meuplayer/
        val root = (externalMediaDirs.firstOrNull() ?: filesDir).apply { mkdirs() }
        framedDir = File(cacheDir, "framed")
        appRoot = root
        setContent { App(root) }
    }
}

var appRoot: File? = null

private val AUDIO = setOf("mp3", "m4a", "ogg", "wav", "flac", "aac", "opus")
private val IMG = setOf("jpg", "jpeg", "png", "webp")

private fun songs(d: File): List<File> =
    d.listFiles()?.filter { it.isFile && it.extension.lowercase() in AUDIO }
        ?.sortedBy { it.name.lowercase() } ?: emptyList()

private fun folders(r: File): List<File> =
    r.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name.lowercase() } ?: emptyList()

private val artMemo = ConcurrentHashMap<String, Pair<Long, File?>>()

fun folderArt(d: File): File? {
    val m = d.lastModified()
    val c = artMemo[d.path]
    if (c != null && c.first == m) return c.second
    val r = d.listFiles()?.filter { it.isFile && it.extension.lowercase() in IMG }
        ?.minByOrNull { it.name.lowercase() }
    artMemo[d.path] = Pair(m, r)
    return r
}

private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}

private fun cachedBitmap(f: File, px: Int): Bitmap? = cache.get("${f.path}$px")

private fun bitmap(f: File, px: Int): Bitmap? {
    val k = "${f.path}$px"
    cache.get(k)?.let { return it }
    return try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1
        while (o.outWidth / (s * 2) >= px && o.outHeight / (s * 2) >= px) s *= 2
        BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })?.also { cache.put(k, it) }
    } catch (e: Exception) { null }
}

private fun fmt(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

private val Gold = Color(0xFFE3B93C)
private val DarkC = darkColorScheme(
    primary = Gold, onPrimary = Color(0xFF10230F),
    background = Color(0xFF06180F), onBackground = Color(0xFFEDEFE4),
    surface = Color(0xFF0C2418), onSurface = Color(0xFFEDEFE4),
    surfaceVariant = Color(0xFF163A27), onSurfaceVariant = Color(0xFF9DB5A5)
)
private val LightC = lightColorScheme(
    primary = Color(0xFFB8901F), onPrimary = Color(0xFF0C2A18),
    background = Color(0xFFF2F6EF), onBackground = Color(0xFF0C2A18),
    surface = Color.White, onSurface = Color(0xFF0C2A18),
    surfaceVariant = Color(0xFFDDEBDD), onSurfaceVariant = Color(0xFF4B6455)
)

private fun buildItems(list: List<File>, withArt: Boolean = true): List<MediaItem> {
    val arts = HashMap<File, Pair<Uri?, String?>>()
    return list.map { f ->
        val d = f.parentFile!!
        val a = arts.getOrPut(d) {
            val inApp = appRoot?.let { d.absolutePath.startsWith(it.absolutePath) } == true
            val img = if (withArt || inApp) folderArt(d) else null
            val framed = img?.let { i -> framedDir?.let { fd -> framedArt(i, fd) } }
            Pair(framed?.let { Uri.fromFile(it) } ?: img?.let { Uri.fromFile(it) }, img?.path)
        }
        val raw = a.second
        MediaItem.Builder().setMediaId(f.absolutePath).setUri(Uri.fromFile(f)).setMediaMetadata(
            MediaMetadata.Builder().setTitle(f.nameWithoutExtension).setArtist(d.name).setArtworkUri(a.first)
                .setExtras(Bundle().apply { if (raw != null) putString("raw", raw) }).build()
        ).build()
    }
}

private fun audioPermName() =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

private fun hasAudioPerm(ctx: Context) =
    ContextCompat.checkSelfPermission(ctx, audioPermName()) == PackageManager.PERMISSION_GRANTED

/** Todas as músicas do celular (MediaStore). */
private fun queryDevice(ctx: Context): List<File> {
    val out = ArrayList<File>()
    val proj = arrayOf(MediaStore.Audio.Media.DATA)
    try {
        ctx.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, proj,
            MediaStore.Audio.Media.IS_MUSIC + " != 0", null, null
        )?.use { c ->
            val i = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            while (c.moveToNext()) {
                val p = c.getString(i)
                if (!p.isNullOrBlank()) {
                    val f = File(p)
                    if (!p.lowercase().contains("whatsapp") && f.nameWithoutExtension.any { ch -> ch.isLetter() } && f.exists()) out.add(f)
                }
            }
        }
    } catch (e: Exception) { }
    return out.sortedBy { it.name.lowercase() }
}

@Composable
fun Heart(on: Boolean, color: Color, sz: Dp = 24.dp) {
    Canvas(Modifier.size(sz)) {
        val w = size.width
        val h = size.height
        val p = Path().apply {
            moveTo(w / 2, h * 0.9f)
            cubicTo(-w * 0.15f, h * 0.45f, w * 0.15f, -h * 0.05f, w / 2, h * 0.28f)
            cubicTo(w * 0.85f, -h * 0.05f, w * 1.15f, h * 0.45f, w / 2, h * 0.9f)
            close()
        }
        drawPath(p, color, style = if (on) Fill else Stroke(width = w * 0.09f))
    }
}

// 0 anterior, 1 próxima, 2 play, 3 pause, 4 aleatório, 5 sequencial
@Composable
fun Ico(kind: Int, color: Color, sz: Dp = 24.dp) {
    Canvas(Modifier.size(sz)) {
        val w = size.width
        val h = size.height
        val soft = Stroke(width = w * 0.07f, join = StrokeJoin.Round)
        val line = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun solid(p: Path) { drawPath(p, color); drawPath(p, color, style = soft) }
        when (kind) {
            0 -> {
                solid(Path().apply { moveTo(w * .78f, h * .22f); lineTo(w * .34f, h * .5f); lineTo(w * .78f, h * .78f); close() })
                drawRect(color, Offset(w * .17f, h * .22f), Size(w * .09f, h * .56f))
            }
            1 -> {
                solid(Path().apply { moveTo(w * .22f, h * .22f); lineTo(w * .66f, h * .5f); lineTo(w * .22f, h * .78f); close() })
                drawRect(color, Offset(w * .74f, h * .22f), Size(w * .09f, h * .56f))
            }
            2 -> solid(Path().apply { moveTo(w * .3f, h * .16f); lineTo(w * .84f, h * .5f); lineTo(w * .3f, h * .84f); close() })
            3 -> {
                drawRect(color, Offset(w * .24f, h * .18f), Size(w * .18f, h * .64f))
                drawRect(color, Offset(w * .58f, h * .18f), Size(w * .18f, h * .64f))
            }
            4 -> {
                drawPath(Path().apply { moveTo(w * .1f, h * .3f); lineTo(w * .33f, h * .3f); lineTo(w * .62f, h * .7f); lineTo(w * .85f, h * .7f) }, color, style = line)
                drawPath(Path().apply { moveTo(w * .1f, h * .7f); lineTo(w * .33f, h * .7f); lineTo(w * .62f, h * .3f); lineTo(w * .85f, h * .3f) }, color, style = line)
                drawPath(Path().apply { moveTo(w * .74f, h * .58f); lineTo(w * .88f, h * .7f); lineTo(w * .74f, h * .82f) }, color, style = line)
                drawPath(Path().apply { moveTo(w * .74f, h * .18f); lineTo(w * .88f, h * .3f); lineTo(w * .74f, h * .42f) }, color, style = line)
            }
            12 -> {
                drawCircle(color, radius = w * .38f, style = line)
                drawPath(Path().apply { moveTo(w * .5f, h * .28f); lineTo(w * .5f, h * .5f); lineTo(w * .66f, h * .6f) }, color, style = line)
            }
            9 -> {
                drawCircle(color, radius = w * .38f, style = line)
                drawCircle(color, radius = w * .16f, style = line)
                drawCircle(color, radius = w * .04f)
            }
            10 -> drawPath(Path().apply {
                moveTo(w * .30f, h * .74f)
                cubicTo(w * .12f, h * .74f, w * .08f, h * .46f, w * .28f, h * .44f)
                cubicTo(w * .30f, h * .20f, w * .68f, h * .18f, w * .72f, h * .44f)
                cubicTo(w * .94f, h * .40f, w * .96f, h * .74f, w * .74f, h * .74f)
                close()
            }, color, style = line)
            11 -> {
                drawPath(Path().apply {
                    moveTo(w * .12f, h * .30f); lineTo(w * .38f, h * .30f); lineTo(w * .46f, h * .40f)
                    lineTo(w * .88f, h * .40f); lineTo(w * .88f, h * .78f); lineTo(w * .12f, h * .78f); close()
                }, color, style = line)
                drawPath(Path().apply { moveTo(w * .12f, h * .52f); lineTo(w * .88f, h * .52f) }, color, style = line)
            }
            8 -> drawPath(Path().apply { moveTo(w * .66f, h * .2f); lineTo(w * .34f, h * .5f); lineTo(w * .66f, h * .8f) }, color, style = line)
            6 -> {
                drawPath(Path().apply { moveTo(w * .5f, h * .14f); lineTo(w * .5f, h * .64f) }, color, style = line)
                drawPath(Path().apply { moveTo(w * .3f, h * .46f); lineTo(w * .5f, h * .66f); lineTo(w * .7f, h * .46f) }, color, style = line)
                drawPath(Path().apply { moveTo(w * .2f, h * .86f); lineTo(w * .8f, h * .86f) }, color, style = line)
            }
            7 -> drawPath(Path().apply { moveTo(w * .2f, h * .54f); lineTo(w * .42f, h * .76f); lineTo(w * .8f, h * .28f) }, color, style = line)
            else -> {
                drawPath(Path().apply { moveTo(w * .1f, h * .5f); lineTo(w * .88f, h * .5f) }, color, style = line)
                drawPath(Path().apply { moveTo(w * .7f, h * .3f); lineTo(w * .88f, h * .5f); lineTo(w * .7f, h * .7f) }, color, style = line)
            }
        }
    }
}

@Composable
fun OriginCard(label: String, kind: Int, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val fg = if (on) Color(0xFF10230F) else Color(0xFFDCE8DF)
    Column(
        modifier.clip(RoundedCornerShape(18.dp))
            .background(if (on) Gold else Color(0x2EFFFFFF))
            .clickable(onClick = onClick).padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Ico(kind, fg, 26.dp)
        Spacer(Modifier.height(4.dp))
        Text(label, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = fg)
    }
}

@Composable
fun ScaleBar(scale: Float, show: Boolean, onToggle: () -> Unit, onScale: (Float) -> Unit, trailing: @Composable () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.clip(RoundedCornerShape(12.dp))
                .background(if (show) cs.surfaceVariant else Color.Transparent)
                .clickable(onClick = onToggle).padding(12.dp, 6.dp)
        ) { Text("Aa", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = cs.primary) }
        if (show) Slider(
            value = scale, onValueChange = onScale, valueRange = 0.6f..1.2f,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
        ) else Spacer(Modifier.weight(1f))
        trailing()
    }
}

@Composable
fun Art(file: File?, size: Dp) {
    val px = with(LocalDensity.current) { size.roundToPx() }
    val bmpState = produceState<Bitmap?>(file?.let { cachedBitmap(it, px) }, file?.path, px) {
        if (file != null && value == null) value = withContext(Dispatchers.IO) { bitmap(file, px) }
    }
    val bmp = bmpState.value
    Box(
        Modifier.size(size).clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Ico(9, MaterialTheme.colorScheme.primary, size * 0.5f)
    }
}

class DItem(val id: String, val name: String, val folder: Boolean, val mime: String) {
    val img: Boolean get() = mime.startsWith("image/")
}

fun safe(s: String) = s.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()

private fun extFor(m: String) = when (m) {
    "audio/mp4", "audio/x-m4a", "audio/m4a" -> "m4a"
    "audio/ogg" -> "ogg"
    "audio/wav", "audio/x-wav" -> "wav"
    "audio/flac" -> "flac"
    "audio/aac" -> "aac"
    else -> "mp3"
}

fun localName(d: DItem): String {
    val ext = d.name.substringAfterLast('.', "").lowercase()
    return safe(if (ext in AUDIO) d.name else d.name + "." + extFor(d.mime))
}

fun photoName(p: DItem): String {
    val ext = p.name.substringAfterLast('.', "").lowercase()
    return safe(if (ext in IMG) p.name else p.name + ".jpg")
}

private fun parseId(s: String): String {
    val t = s.trim()
    Regex("/folders/([A-Za-z0-9_-]+)").find(t)?.let { return it.groupValues[1] }
    Regex("[?&]id=([A-Za-z0-9_-]+)").find(t)?.let { return it.groupValues[1] }
    return t.substringBefore('?')
}

private fun http(url: String): HttpURLConnection {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = 15000
    c.readTimeout = 30000
    return c
}

private fun driveError(c: HttpURLConnection): String {
    val code = c.responseCode
    val body = try { c.errorStream?.bufferedReader()?.readText() ?: "" } catch (e: Exception) { "" }
    var msg = ""
    var reason = ""
    try {
        val e = JSONObject(body).getJSONObject("error")
        msg = e.optString("message")
        reason = e.optJSONArray("errors")?.optJSONObject(0)?.optString("reason") ?: ""
        if (reason.isEmpty()) reason = e.optString("status")
    } catch (e: Exception) { }
    val hint = when {
        reason == "downloadQuotaExceeded" || msg.contains("quota", true) ->
            "limite de downloads do Google atingido para esse arquivo (tente mais tarde)"
        reason == "cannotDownloadFile" || (msg.contains("download", true) && code == 403) ->
            "o Drive não permite baixar esse arquivo (ative 'leitores podem fazer download' na pasta)"
        reason == "keyInvalid" || msg.contains("API key not valid", true) -> "chave de API inválida"
        reason == "accessNotConfigured" || msg.contains("has not been used", true) -> "Drive API não está ativada no projeto"
        reason == "notFound" || code == 404 -> "arquivo não encontrado ou pasta não está pública"
        reason == "rateLimitExceeded" || reason == "userRateLimitExceeded" -> "muitas requisições, aguarde um pouco"
        msg.contains("blocked", true) || msg.contains("referer", true) -> "chave de API com restrição de aplicativo (remova a restrição)"
        code == 403 -> "acesso negado pelo Google (confira o compartilhamento da pasta e a chave de API)"
        else -> ""
    }
    return buildString {
        append("Erro $code")
        if (hint.isNotEmpty()) append(": $hint")
        else if (msg.isNotEmpty()) append(": " + msg.take(90))
        if (reason.isNotEmpty()) append(" [$reason]")
    }
}

private fun driveName(id: String, key: String): String {
    val c = http("https://www.googleapis.com/drive/v3/files/$id?fields=name&key=$key")
    if (c.responseCode != 200) throw Exception(driveError(c))
    return JSONObject(c.inputStream.bufferedReader().readText()).getString("name")
}

private fun driveList(id: String, key: String): List<DItem> {
    val out = ArrayList<DItem>()
    var token: String? = null
    do {
        val q = URLEncoder.encode("'$id' in parents and trashed=false", "UTF-8")
        val f = URLEncoder.encode("nextPageToken,files(id,name,mimeType)", "UTF-8")
        var u = "https://www.googleapis.com/drive/v3/files?q=$q&fields=$f&pageSize=1000&orderBy=name&key=$key"
        if (token != null) u += "&pageToken=" + URLEncoder.encode(token, "UTF-8")
        val c = http(u)
        if (c.responseCode != 200) throw Exception(driveError(c))
        val j = JSONObject(c.inputStream.bufferedReader().readText())
        val a = j.getJSONArray("files")
        for (n in 0 until a.length()) {
            val o = a.getJSONObject(n)
            val m = o.getString("mimeType")
            val name = o.getString("name")
            val folder = m == "application/vnd.google-apps.folder"
            if (folder || m.startsWith("audio/") || m.startsWith("image/") ||
                name.substringAfterLast('.', "").lowercase() in AUDIO
            ) out.add(DItem(o.getString("id"), name, folder, m))
        }
        token = if (j.has("nextPageToken")) j.getString("nextPageToken") else null
    } while (token != null)
    return out.sortedWith(compareBy({ !it.folder }, { it.name.lowercase() }))
}

private val listCache = ConcurrentHashMap<String, List<DItem>>()

private fun driveFirstImage(folderId: String, key: String): DItem? {
    val q = URLEncoder.encode("'$folderId' in parents and mimeType contains 'image/' and trashed=false", "UTF-8")
    val f = URLEncoder.encode("files(id,name,mimeType)", "UTF-8")
    val c = http("https://www.googleapis.com/drive/v3/files?q=$q&fields=$f&pageSize=1&orderBy=name&key=$key")
    if (c.responseCode != 200) return null
    val a = JSONObject(c.inputStream.bufferedReader().readText()).getJSONArray("files")
    if (a.length() == 0) return null
    val o = a.getJSONObject(0)
    return DItem(o.getString("id"), o.getString("name"), false, o.getString("mimeType"))
}

fun driveFetch(id: String, key: String, dest: File, onProgress: (Int) -> Unit = {}) {
    dest.parentFile?.mkdirs()
    val tmp = File(dest.path + ".part")
    val c = http("https://www.googleapis.com/drive/v3/files/$id?alt=media&key=$key")
    if (c.responseCode != 200) throw Exception(driveError(c))
    val total = c.contentLengthLong
    c.inputStream.use { input ->
        tmp.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            var done = 0L
            var n = 0
            while (input.read(buf).also { n = it } >= 0) {
                out.write(buf, 0, n)
                done += n
                if (total > 0) onProgress((done * 100 / total).toInt())
            }
        }
    }
    if (dest.exists()) dest.delete()
    tmp.renameTo(dest)
}

fun driveDownload(d: DItem, key: String, dir: File, onProgress: (Int) -> Unit) =
    driveFetch(d.id, key, File(dir, localName(d)), onProgress)

private var lastThumbErr = ""

private fun driveCheck(id: String, key: String): String? {
    val c = http("https://www.googleapis.com/drive/v3/files/$id?alt=media&key=$key")
    c.setRequestProperty("Range", "bytes=0-0")
    val code = c.responseCode
    if (code == 200 || code == 206) { c.disconnect(); return null }
    return driveError(c)
}

/** Foto da pasta do artista, guardada no cache do app (miniaturas e capa do streaming). */
private fun ensureThumb(dir: File, folderId: String, key: String, known: DItem? = null): File? {
    val f = File(dir, "$folderId.img")
    if (f.exists()) return f
    val none = File(dir, "$folderId.none")
    if (none.exists() && known == null) return null
    val img = known ?: try { driveFirstImage(folderId, key) } catch (e: Exception) { return null }
    if (img == null) { none.createNewFile(); return null }
    return try { driveFetch(img.id, key, f); f } catch (e: Exception) { lastThumbErr = e.message ?: "erro"; null }
}

private fun driveMediaItems(
    list: List<DItem>, folderId: String, folderName: String, key: String,
    root: File, artDir: File, photo: DItem?
): List<MediaItem> {
    val localDir = File(root, safe(folderName))
    val cached = File(artDir, "$folderId.img").takeIf { it.exists() }
    val framed = cached?.let { c -> framedDir?.let { fd -> framedArt(c, fd) } }
    return list.map { d ->
        val local = File(localDir, localName(d))
        if (local.exists()) buildItems(listOf(local))[0]
        else MediaItem.Builder()
            .setMediaId("drive:" + d.id)
            .setUri(Uri.parse("https://www.googleapis.com/drive/v3/files/${d.id}?alt=media&key=$key"))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(d.name.substringBeforeLast('.'))
                    .setArtist(folderName)
                    .setArtworkUri((framed ?: cached)?.let { Uri.fromFile(it) })
                    .setExtras(Bundle().apply {
                        putString("name", d.name); putString("mime", d.mime); putString("folder", folderName)
                        if (cached != null) putString("raw", cached.path)
                        if (photo != null) { putString("pid", photo.id); putString("pname", photo.name); putString("pmime", photo.mime) }
                    }).build()
            ).build()
    }
}

private fun restoreItems(prefs: SharedPreferences): Pair<List<MediaItem>, Int> {
    val key = prefs.getString("dkey", "")!!
    val savedIdx = prefs.getInt("idx", 0)
    val out = ArrayList<MediaItem>()
    var before = 0
    try {
        val arr = JSONArray(prefs.getString("queueJson", "[]"))
        for (n in 0 until arr.length()) {
            val o = arr.getJSONObject(n)
            val id = o.getString("id")
            val art = o.optString("u").takeIf { it.isNotEmpty() }?.let { Uri.parse(it) }
            val extras = Bundle().apply {
                for (k in listOf("name", "mime", "folder", "pid", "pname", "pmime", "raw")) if (o.has(k)) putString(k, o.getString(k))
            }
            val md = MediaMetadata.Builder().setTitle(o.optString("t")).setArtist(o.optString("a"))
                .setArtworkUri(art).setExtras(extras).build()
            var item: MediaItem? = null
            if (id.startsWith("drive:")) {
                if (key.isNotEmpty()) item = MediaItem.Builder().setMediaId(id)
                    .setUri(Uri.parse("https://www.googleapis.com/drive/v3/files/${id.removePrefix("drive:")}?alt=media&key=$key"))
                    .setMediaMetadata(md).build()
            } else {
                val f = File(id)
                if (f.exists()) item = MediaItem.Builder().setMediaId(id).setUri(Uri.fromFile(f)).setMediaMetadata(md).build()
            }
            if (item != null) { out.add(item); if (n < savedIdx) before++ }
        }
    } catch (e: Exception) { }
    return Pair(out, before)
}

@Composable
fun DriveScreen(
    prefs: SharedPreferences, root: File, busy: Map<String, Int>, doneTick: Int, folderBusy: String, folderProg: String,
    queued: List<String>, listScale: Float, onScale: (Float) -> Unit,
    onDownload: (DItem, String, DItem?) -> Unit,
    onDownloadAll: (String, List<DItem>, String, DItem?) -> Unit,
    onDownloadFolder: (DItem) -> Unit,
    onDownloadEvery: (List<DItem>) -> Unit,
    onPlay: (List<DItem>, Int, String, String, DItem?) -> Unit,
    onClose: () -> Unit
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var link by remember { mutableStateOf(prefs.getString("dfolder", "")!!) }
    var key by remember { mutableStateOf(prefs.getString("dkey", "")!!) }
    var editing by remember { mutableStateOf(link.isEmpty() || key.isEmpty()) }
    var inLink by remember { mutableStateOf(link) }
    var inKey by remember { mutableStateOf(key) }
    val stack = remember { mutableStateListOf<Pair<String, String>>() }
    var listing by remember { mutableStateOf<List<DItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val thumbs = remember { mutableStateMapOf<String, File>() }
    var thumbErr by remember { mutableStateOf("") }
    var showScale by remember { mutableStateOf(false) }

    fun up() { if (!editing && stack.size > 1) stack.removeAt(stack.lastIndex) else onClose() }
    BackHandler { up() }

    LaunchedEffect(link, key, editing) {
        stack.clear(); listing = emptyList(); error = ""
        if (editing || link.isEmpty() || key.isEmpty()) return@LaunchedEffect
        val id = parseId(link)
        stack.add(id to "Drive")
        val n = withContext(Dispatchers.IO) { try { driveName(id, key) } catch (e: Exception) { "Drive" } }
        if (stack.isNotEmpty() && stack[0].first == id) stack[0] = id to n
    }
    val cur = stack.lastOrNull()
    LaunchedEffect(cur?.first, key) {
        val c = cur ?: return@LaunchedEffect
        val cached = listCache[c.first]
        if (cached != null) { listing = cached; loading = false; error = "" } else { loading = true; error = "" }
        try {
            val fresh = withContext(Dispatchers.IO) { driveList(c.first, key) }
            listCache[c.first] = fresh
            listing = fresh
        } catch (e: Exception) {
            if (cached == null) { listing = emptyList(); error = e.message ?: "Erro" }
        }
        loading = false
    }
    LaunchedEffect(listing) {
        val here = cur?.first
        withContext(Dispatchers.IO) {
            val dir = File(ctx.cacheDir, "drive_art").apply { mkdirs() }
            val first = listing.firstOrNull { it.img }
            if (here != null && first != null) ensureThumb(dir, here, key, first)?.let { thumbs[here] = it }
            for (d in listing) if (d.folder) {
                try {
                    val l = listCache[d.id] ?: driveList(d.id, key).also { listCache[d.id] = it }
                    val img = l.firstOrNull { it.img }
                    if (img != null) ensureThumb(dir, d.id, key, img)?.let { thumbs[d.id] = it }
                    else File(dir, "${d.id}.none").createNewFile()
                } catch (e: Exception) { lastThumbErr = e.message ?: "erro" }
            }
        }
        thumbErr = lastThumbErr
    }
    val folderName = cur?.second ?: "Drive"
    val shown = listing.filter { !it.img }
    val songsOnly = shown.filter { !it.folder }
    val photo = listing.firstOrNull { it.img }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp, 4.dp, 8.dp, 0.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable { up() }.padding(12.dp, 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Ico(8, cs.primary, 22.dp)
                if (stack.size > 1) {
                    Spacer(Modifier.width(10.dp))
                    Text(folderName, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = cs.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            TextButton(onClick = { inLink = link; inKey = key; editing = true }) { Text("⚙", fontSize = 18.sp) }
        }
        if (editing) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    "Cole o link da sua pasta do Drive (compartilhada como “Qualquer pessoa com o link”) e a sua chave de API do Google.",
                    fontSize = 13.sp, color = cs.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(inLink, { inLink = it }, label = { Text("Link da pasta") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(inKey, { inKey = it }, label = { Text("Chave de API") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                Button(onClick = {
                    link = inLink.trim(); key = inKey.trim()
                    prefs.edit().putString("dfolder", link).putString("dkey", key).apply()
                    editing = link.isEmpty() || key.isEmpty()
                }) { Text("Salvar") }
            }
        } else {
            if (error.isNotEmpty()) Text(error, color = cs.error, fontSize = 13.sp, modifier = Modifier.padding(16.dp, 8.dp))
            if (thumbErr.isNotEmpty()) Text("Fotos: $thumbErr", color = cs.error, fontSize = 12.sp, modifier = Modifier.padding(16.dp, 0.dp))
            val foldersShown = shown.filter { it.folder }
            if (!loading && foldersShown.isNotEmpty()) {
                ScaleBar(listScale, showScale, { showScale = !showScale }, onScale) {
                    OutlinedButton(
                        onClick = { onDownloadEvery(foldersShown) },
                        border = BorderStroke(1.dp, cs.primary),
                        modifier = Modifier.height(36.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                    ) {
                        Ico(6, cs.primary, 18.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("${foldersShown.size}", fontSize = 14.sp, color = cs.primary)
                    }
                }
            }
            if (!loading && songsOnly.isNotEmpty()) {
                val curId = cur?.first ?: ""
                val isBusy = folderBusy == curId
                val isQueued = curId in queued
                Row(Modifier.fillMaxWidth().padding(16.dp, 4.dp), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(
                        onClick = { onDownloadAll(curId, songsOnly, folderName, photo) },
                        enabled = !isBusy && !isQueued,
                        border = BorderStroke(1.dp, cs.primary),
                        modifier = Modifier.height(36.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                    ) {
                        Ico(if (isQueued) 12 else 6, cs.primary, 18.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(if (isBusy) folderProg else "${songsOnly.size}", fontSize = 14.sp, color = cs.primary)
                    }
                }
            }
            if (loading) Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = cs.primary)
            } else LazyColumn {
                items(shown, key = { it.id }) { d ->
                    if (d.folder) {
                        Row(
                            Modifier.fillMaxWidth().clickable { stack.add(d.id to d.name) }.padding(16.dp, (8f * listScale).dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Art(thumbs[d.id], (64f * listScale).dp)
                            Spacer(Modifier.width(14.dp))
                            Text(d.name, fontSize = (17f * listScale).sp, fontWeight = FontWeight.Bold, color = cs.onBackground, modifier = Modifier.weight(1f))
                            Box(
                                Modifier.size(48.dp).clip(CircleShape)
                                    .clickable(enabled = folderBusy != d.id && d.id !in queued) { onDownloadFolder(d) },
                                contentAlignment = Alignment.Center
                            ) {
                                if (folderBusy == d.id) Text(folderProg, fontSize = 11.sp, color = cs.primary)
                                else if (d.id in queued) Ico(12, cs.onSurfaceVariant, 22.dp)
                                else Ico(6, cs.onSurfaceVariant, 22.dp)
                            }
                        }
                    } else {
                        val exists = remember(d.id, doneTick, folderName) { File(File(root, safe(folderName)), localName(d)).exists() }
                        val p = busy[d.id]
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable { onPlay(songsOnly, songsOnly.indexOf(d), cur?.first ?: "", folderName, photo) }
                                .padding(start = 16.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                d.name.substringBeforeLast('.'), fontSize = 15.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, color = cs.onBackground, modifier = Modifier.weight(1f)
                            )
                            Box(
                                Modifier.size(48.dp).clip(CircleShape).clickable(enabled = p == null && !exists) { onDownload(d, folderName, photo) },
                                contentAlignment = Alignment.Center
                            ) {
                                if (p != null) Text("$p%", fontSize = 11.sp, color = cs.primary)
                                else if (exists) Ico(7, cs.primary, 22.dp)
                                else Ico(6, cs.onSurfaceVariant, 22.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun App(root: File) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("player", 0) }
    val sysDark = isSystemInDarkTheme()
    var dark by remember { mutableStateOf(prefs.getBoolean("dark", sysDark)) }
    val view = LocalView.current
    SideEffect {
        WindowCompat.getInsetsController((view.context as Activity).window, view).run {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = !dark
        }
    }
    MaterialTheme(colorScheme = if (dark) DarkC else LightC) {
        Body(root, prefs, dark) { dark = !dark; prefs.edit().putBoolean("dark", dark).apply() }
    }
}

@Composable
fun Body(root: File, prefs: SharedPreferences, dark: Boolean, onTheme: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val favs = remember { mutableStateListOf<String>().also { it.addAll(prefs.getStringSet("favs", emptySet())!!) } }
    fun toggleFav(f: File) {
        val p = f.absolutePath
        if (favs.contains(p)) favs.remove(p) else favs.add(p)
        prefs.edit().putStringSet("favs", favs.toSet()).apply()
    }
    DisposableEffect(Unit) {
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "favs") {
                val n = prefs.getStringSet("favs", emptySet())!!.toList()
                if (n.toSet() != favs.toSet()) { favs.clear(); favs.addAll(n) }
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(l)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(l) }
    }

    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) perm.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    var devGranted by remember { mutableStateOf(hasAudioPerm(ctx)) }
    val audioPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { devGranted = it }
    var musicList by remember { mutableStateOf<List<File>>(emptyList()) }

    var c by remember { mutableStateOf<MediaController?>(null) }
    var title by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf("") }
    var art by remember { mutableStateOf<File?>(null) }
    var playing by remember { mutableStateOf(false) }
    var curPath by remember { mutableStateOf("") }
    var curDrive by remember { mutableStateOf<DItem?>(null) }
    var curFolder by remember { mutableStateOf("") }
    var curPhoto by remember { mutableStateOf<DItem?>(null) }
    var dur by remember { mutableStateOf(0L) }
    var shuffle by remember { mutableStateOf(prefs.getBoolean("shuffle", false)) }

    DisposableEffect(Unit) {
        val f = MediaController.Builder(
            ctx, SessionToken(ctx, ComponentName(ctx, PlaybackService::class.java))
        ).buildAsync()
        f.addListener({ c = f.get() }, ContextCompat.getMainExecutor(ctx))
        onDispose { MediaController.releaseFuture(f) }
    }
    DisposableEffect(c) {
        val p = c ?: return@DisposableEffect onDispose {}
        p.shuffleModeEnabled = shuffle
        if (p.mediaItemCount == 0) {
            scope.launch {
                val (items, idx) = withContext(Dispatchers.IO) { restoreItems(prefs) }
                if (items.isNotEmpty() && p.mediaItemCount == 0) {
                    p.setMediaItems(items, idx.coerceIn(0, items.size - 1), prefs.getLong("pos", 0L))
                    p.prepare()
                }
            }
        }
        fun sync() {
            curPath = p.currentMediaItem?.mediaId ?: ""
            val m = p.currentMediaItem?.mediaMetadata
            val mi = p.currentMediaItem
            val ex = m?.extras
            if (mi != null && mi.mediaId.startsWith("drive:") && ex != null) {
                curDrive = DItem(mi.mediaId.removePrefix("drive:"), ex.getString("name") ?: "", false, ex.getString("mime") ?: "")
                curFolder = ex.getString("folder") ?: ""
                curPhoto = ex.getString("pid")?.let { DItem(it, ex.getString("pname") ?: "foto.jpg", false, ex.getString("pmime") ?: "image/jpeg") }
            } else { curDrive = null; curPhoto = null }
            title = m?.title?.toString() ?: ""
            folder = m?.artist?.toString() ?: ""
            art = m?.extras?.getString("raw")?.let { File(it) } ?: m?.artworkUri?.path?.let { File(it) }
            shuffle = p.shuffleModeEnabled
            playing = p.isPlaying
            dur = p.duration.coerceAtLeast(0L)
        }
        val l = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = sync()
            override fun onPlayerError(error: PlaybackException) {
                val net = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                Toast.makeText(
                    ctx,
                    if (net) "Sem conexão com a internet. Tentando de novo…" else "Erro ao reproduzir: " + error.errorCodeName,
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        p.addListener(l); sync()
        onDispose { p.removeListener(l) }
    }

    fun play(list: List<File>, idx: Int, withArt: Boolean = true) {
        val p = c ?: return
        val from = (idx - 100).coerceAtLeast(0)
        val to = (from + 300).coerceAtMost(list.size)
        val part = list.subList(from, to).toList()
        scope.launch {
            val items = withContext(Dispatchers.IO) { buildItems(part, withArt) }
            p.shuffleModeEnabled = shuffle
            p.setMediaItems(items, idx - from, 0L)
            p.prepare(); p.play()
        }
    }

    var tab by remember { mutableStateOf(0) }
    var openFolder by remember { mutableStateOf<File?>(null) }
    var refresh by remember { mutableStateOf(0) }
    var showDrive by remember { mutableStateOf(false) }
    val busy = remember { mutableStateMapOf<String, Int>() }
    var doneTick by remember { mutableStateOf(0) }
    DisposableEffect(Unit) {
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
            if (k == "dltick") { doneTick++; refresh++ }
        }
        prefs.registerOnSharedPreferenceChangeListener(l)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(l) }
    }

    var folderProg by remember { mutableStateOf("") }
    var folderBusy by remember { mutableStateOf("") }
    val dlQueue = remember { mutableStateListOf<DItem>() }
    var dlRunner by remember { mutableStateOf(false) }
    var listScale by remember { mutableStateOf(prefs.getFloat("listScale", 1f)) }
    var showScale by remember { mutableStateOf(false) }

    suspend fun downloadOne(d: DItem, folderName: String, photo: DItem?, key: String): String? {
        if (busy.containsKey(d.id) || !Downloads.active.add(d.id)) return null
        val dir = File(root, safe(folderName))
        busy[d.id] = 0
        var err: String? = null
        try {
            withContext(Dispatchers.IO) {
                dir.mkdirs()
                try { File(dir, ".drive").createNewFile() } catch (e: Exception) { }
                val hadPhoto = folderArt(dir) != null
                driveDownload(d, key, dir) { busy[d.id] = it }
                if (!hadPhoto && photo != null) {
                    try { driveFetch(photo.id, key, File(dir, photoName(photo))) } catch (e: Exception) { }
                }
            }
            doneTick++
            refresh++
        } catch (e: Exception) { err = e.message ?: "erro" }
        busy.remove(d.id)
        Downloads.active.remove(d.id)
        prefs.edit().putInt("dltick", prefs.getInt("dltick", 0) + 1).apply()
        return err
    }

    fun startDownload(d: DItem, folderName: String, photo: DItem?) {
        val key = prefs.getString("dkey", "")!!
        if (key.isEmpty()) return
        scope.launch {
            val err = downloadOne(d, folderName, photo, key)
            if (err == null) Toast.makeText(ctx, "Baixada: " + d.name.substringBeforeLast('.'), Toast.LENGTH_SHORT).show()
            else Toast.makeText(ctx, "Falha ao baixar: $err", Toast.LENGTH_LONG).show()
        }
    }

    suspend fun runFolder(folderId: String, songs: List<DItem>, folderName: String, photo: DItem?, key: String): Triple<Int, Int, String?> {
        val dir = File(root, safe(folderName))
        val todo = songs.filter { !File(dir, localName(it)).exists() }
        if (todo.isEmpty()) return Triple(0, 0, null)
        var ok = 0
        var err: String? = null
        for ((n, d) in todo.withIndex()) {
            folderProg = "${n + 1}/${todo.size}"
            val e = downloadOne(d, folderName, photo, key)
            if (e != null) { err = d.name.substringBeforeLast('.') + ": " + e; break }
            ok++
        }
        return Triple(ok, todo.size, err)
    }

    fun pump() {
        if (dlRunner) return
        val key = prefs.getString("dkey", "")!!
        if (key.isEmpty()) { dlQueue.clear(); return }
        dlRunner = true
        scope.launch {
            var total = 0
            while (dlQueue.isNotEmpty()) {
                val f = dlQueue.removeAt(0)
                folderBusy = f.id; folderProg = "…"
                val list = try {
                    listCache[f.id] ?: withContext(Dispatchers.IO) { driveList(f.id, key) }.also { listCache[f.id] = it }
                } catch (e: Exception) {
                    Toast.makeText(ctx, "Drive recusou (" + f.name + "): " + (e.message ?: "erro"), Toast.LENGTH_LONG).show()
                    folderBusy = ""; folderProg = ""
                    continue
                }
                val r = runFolder(f.id, list.filter { !it.folder && !it.img }, f.name, list.firstOrNull { it.img }, key)
                total += r.first
                if (r.third != null) Toast.makeText(ctx, "Parou em " + r.third, Toast.LENGTH_LONG).show()
                folderBusy = ""; folderProg = ""
            }
            dlRunner = false
            Toast.makeText(ctx, if (total > 0) "Downloads concluídos: $total músicas" else "Nada novo para baixar", Toast.LENGTH_LONG).show()
        }
    }

    fun enqueueFolder(f: DItem) {
        if (dlQueue.any { it.id == f.id } || folderBusy == f.id) return
        dlQueue.add(f)
        pump()
    }

    fun playDrive(list: List<DItem>, idx: Int, folderId: String, folderName: String, photo: DItem?) {
        val p = c ?: return
        val key = prefs.getString("dkey", "")!!
        val sel = list[idx]
        val isLocal = File(File(root, safe(folderName)), localName(sel)).exists()
        scope.launch {
            val err = if (isLocal) null else withContext(Dispatchers.IO) {
                try { driveCheck(sel.id, key) } catch (e: java.io.IOException) { null } catch (e: Exception) { e.message ?: "erro" }
            }
            if (err != null) {
                Toast.makeText(ctx, "Drive recusou: $err", Toast.LENGTH_LONG).show()
                return@launch
            }
            val items = withContext(Dispatchers.IO) {
                driveMediaItems(list, folderId, folderName, key, root, File(ctx.cacheDir, "drive_art"), photo)
            }
            p.shuffleModeEnabled = shuffle
            p.setMediaItems(items, idx, 0L)
            p.prepare(); p.play()
        }
    }
    BackHandler(openFolder != null) { openFolder = null }
    val of = openFolder
    var dnamesTick by remember { mutableStateOf(0) }
    val dnames = remember(dnamesTick) { HashSet<String>(prefs.getStringSet("dnames", emptySet())!!) }
    LaunchedEffect(Unit) {
        val key = prefs.getString("dkey", "")!!
        val link = prefs.getString("dfolder", "")!!
        if (key.isEmpty() || link.isEmpty()) return@LaunchedEffect
        val names = withContext(Dispatchers.IO) {
            try {
                val id = parseId(link)
                val set = HashSet<String>()
                set.add(safe(driveName(id, key)))
                driveList(id, key).filter { it.folder }.forEach { set.add(safe(it.name)) }
                set
            } catch (e: Exception) { null }
        }
        if (names != null) { prefs.edit().putStringSet("dnames", names).apply(); dnamesTick++ }
    }
    val folderList = remember(refresh, dnames) {
        folders(root).filter { File(it, ".drive").exists() || it.name in dnames }
            .map { Triple(it, folderArt(it), songs(it).size) }
    }
    LaunchedEffect(devGranted, tab, refresh) {
        if (tab == 1) {
            musicList = withContext(Dispatchers.IO) {
                val dev = if (devGranted) queryDevice(ctx) else emptyList()
                val app = folders(root).flatMap { songs(it) } + songs(root)
                (dev + app).distinctBy { it.absolutePath }.sortedBy { it.name.lowercase() }
            }
        }
    }
    LaunchedEffect(tab) {
        if (tab == 1 && !devGranted) audioPerm.launch(audioPermName())
    }
    val songList = remember(refresh, tab, of, favs.size, musicList) {
        val raw = when (tab) {
            2 -> favs.map { File(it) }.filter { it.exists() }
            1 -> musicList
            else -> if (of != null) songs(of) else emptyList()
        }
        raw.distinctBy { it.absolutePath }
    }

    val tabOrder = listOf(0, 2, 1)
    val tabNames = listOf("Baixadas", "Músicas", "Favoritas")
    fun go(dir: Int) {
        val k = tabOrder.indexOf(tab) + dir
        if (k in tabOrder.indices) tab = tabOrder[k]
    }
    Column(Modifier.fillMaxSize().background(cs.background)) {
        Column(
            Modifier.fillMaxWidth().background(if (dark) Color(0xFF0A3D22) else Color(0xFF0B5D2E))
                .statusBarsPadding().padding(20.dp, 12.dp, 16.dp, 0.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Músicas", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Gold, modifier = Modifier.weight(1f))
                val gb = ButtonDefaults.textButtonColors(contentColor = Gold)
                TextButton(onClick = { refresh++ }, colors = gb) { Text("↻", fontSize = 22.sp) }
                TextButton(onClick = onTheme, colors = gb) { Text(if (dark) "☀" else "🌙", fontSize = 20.sp) }
            }
            Text("ORIGEM DAS MÚSICAS", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Color(0xFFB7C9BC))
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OriginCard("Drive", 10, showDrive, Modifier.weight(1f)) { showDrive = true }
                OriginCard("Arquivos", 11, !showDrive, Modifier.weight(1f)) { showDrive = false }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                if (showDrive) "Músicas armazenadas no Google Drive" else "Músicas armazenadas nos arquivos do celular",
                fontSize = 13.sp, color = Color(0xFFB7C9BC), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(10.dp))
            if (!showDrive) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x26FFFFFF)))
                Text(
                    "Biblioteca", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color(0xFFEDEFE4),
                    modifier = Modifier.padding(top = 12.dp, bottom = 2.dp)
                )
                TabRow(selectedTabIndex = tabOrder.indexOf(tab), containerColor = Color.Transparent, contentColor = Gold) {
                    tabOrder.forEach { t ->
                        Tab(
                            selected = tab == t,
                            onClick = { tab = t; if (t == 0) openFolder = null },
                            selectedContentColor = Gold, unselectedContentColor = Color(0xFFC9D8CC),
                            text = { Text(tabNames[t], fontSize = 16.sp, fontWeight = FontWeight.Bold) }
                        )
                    }
                }
            } else Spacer(Modifier.height(8.dp))
        }
        if (showDrive) {
            Box(Modifier.weight(1f)) {
                DriveScreen(
                    prefs, root, busy, doneTick, folderBusy, folderProg,
                    dlQueue.map { it.id }, listScale, { listScale = it; prefs.edit().putFloat("listScale", it).apply() },
                    { d, f, ph -> startDownload(d, f, ph) },
                    { fid, _, fname, _ -> enqueueFolder(DItem(fid, fname, true, "")) },
                    { d -> enqueueFolder(d) },
                    { list -> list.forEach { enqueueFolder(it) } },
                    { l, i, fid, fn, ph -> playDrive(l, i, fid, fn, ph) }
                ) { showDrive = false }
            }
        } else {
        Box(Modifier.weight(1f).pointerInput(tab) {
            var dx = 0f
            detectHorizontalDragGestures(
                onDragStart = { dx = 0f },
                onDragEnd = { if (dx < -150f) go(1) else if (dx > 150f) go(-1) },
                onHorizontalDrag = { _, d -> dx += d }
            )
        }) {
            if (tab == 0 && of == null) {
                if (folderList.isEmpty()) Text(
                    "Nenhuma pasta baixada do Drive ainda.\nToque em Drive e baixe uma pasta.",
                    modifier = Modifier.padding(24.dp), color = cs.onSurfaceVariant
                )
                Column {
                    if (folderList.isNotEmpty()) ScaleBar(
                        listScale, showScale, { showScale = !showScale },
                        { listScale = it; prefs.edit().putFloat("listScale", it).apply() }
                    ) { }
                    LazyColumn {
                        items(folderList, key = { it.first.absolutePath }) { (f, img, n) ->
                            Row(
                                Modifier.fillMaxWidth().clickable { openFolder = f }.padding(16.dp, (8f * listScale).dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Art(img, (64f * listScale).dp)
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(f.name, fontSize = (17f * listScale).sp, fontWeight = FontWeight.Bold, color = cs.onBackground)
                                    Text("$n músicas", fontSize = (13f * listScale).sp, color = cs.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            } else {
                Column {
                    if (tab == 0 && of != null) Text(
                        "◀  ${of.name}", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = cs.primary,
                        modifier = Modifier.fillMaxWidth().clickable { openFolder = null }.padding(16.dp, 12.dp)
                    )
                    if (tab == 1 && !devGranted) {
                        Column(Modifier.padding(24.dp)) {
                            Text("Permita o acesso aos arquivos de áudio para ver todas as músicas do celular.", color = cs.onSurfaceVariant)
                            Spacer(Modifier.height(12.dp))
                            Button(onClick = { audioPerm.launch(audioPermName()) }) { Text("Permitir acesso") }
                        }
                    } else if (songList.isEmpty()) Text(
                        if (tab == 2) "Nenhuma favorita ainda. Toque no ♡ de uma música."
                        else if (tab == 1) "Nenhuma música encontrada." else "Pasta vazia.",
                        modifier = Modifier.padding(24.dp), color = cs.onSurfaceVariant
                    )
                    LazyColumn {
                        itemsIndexed(songList, key = { _, f -> f.absolutePath }) { i, f ->
                            val img = remember(f, tab) { if (tab == 1 && !f.absolutePath.startsWith(root.absolutePath)) null else f.parentFile?.let { folderArt(it) } }
                            val fav = favs.contains(f.absolutePath)
                            Row(Modifier.fillMaxWidth().clickable { play(songList, i, tab != 1) }.padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Art(img, 60.dp)
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(f.nameWithoutExtension, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, color = cs.onBackground)
                                    Text(f.parentFile?.name ?: "", fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = cs.onSurfaceVariant)
                                }
                                TextButton(onClick = { toggleFav(f) }) {
                                    Heart(fav, if (fav) cs.primary else cs.onSurfaceVariant, 22.dp)
                                }
                            }
                        }
                    }
                }
            }
        }

        }

        val favOn = curPath.isNotEmpty() && !curPath.startsWith("drive:")
        val dlPct = curDrive?.let { busy[it.id] }
        val dlDone = remember(curDrive?.id, doneTick, curFolder, curPath) {
            val d = curDrive
            if (d != null) File(File(root, safe(curFolder)), localName(d)).exists() else curPath.isNotEmpty()
        }
        val dlState = if (title.isEmpty()) -1 else if (dlPct != null) 2 else if (dlDone) 1 else 0
        MiniPlayer(
            c, title, folder, art, playing, dur, shuffle, favOn && favs.contains(curPath), favOn,
            { if (favOn) toggleFav(File(curPath)) }, dlState, dlPct ?: 0,
            { curDrive?.let { startDownload(it, curFolder, curPhoto) } }
        ) {
            shuffle = !shuffle
            prefs.edit().putBoolean("shuffle", shuffle).apply()
            c?.shuffleModeEnabled = shuffle
        }
    }
}

@Composable
fun MiniPlayer(
    c: MediaController?, title: String, folder: String, art: File?,
    playing: Boolean, dur: Long, shuffle: Boolean,
    curFav: Boolean, favOn: Boolean, onFav: () -> Unit,
    dlState: Int, dlPct: Int, onDownload: () -> Unit, onShuffle: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    var pos by remember { mutableStateOf(0L) }
    var drag by remember { mutableStateOf<Float?>(null) }
    var hold by remember { mutableStateOf(0L) }
    var pending by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(c) {
        while (true) {
            if (drag == null && System.currentTimeMillis() > hold) c?.let { pos = it.currentPosition }
            delay(400)
        }
    }
    LaunchedEffect(dur) {
        val f = pending
        if (f != null && dur > 0) {
            val t = (f * dur).toLong()
            c?.seekTo(t); pos = t; hold = System.currentTimeMillis() + 800; pending = null
        }
    }
    val frac = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
    val dragNow = drag
    val shownPos = if (dragNow != null && dur > 0) (dragNow * dur).toLong() else pos
    Surface(
        color = cs.surface, tonalElevation = 6.dp, shadowElevation = 12.dp,
        shape = RoundedCornerShape(20.dp, 20.dp, 0.dp, 0.dp)
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(14.dp, 8.dp, 14.dp, 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Art(art, 42.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (title.isEmpty()) "Nada tocando" else title, fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, color = cs.onSurface
                    )
                    if (folder.isNotEmpty()) Text(folder, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = cs.onSurfaceVariant)
                }
                Box(Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onFav), contentAlignment = Alignment.Center) {
                    Heart(curFav, (if (curFav) cs.primary else cs.onSurfaceVariant).copy(alpha = if (favOn) 1f else 0.35f), 20.dp)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(fmt(shownPos), fontSize = 10.sp, color = cs.onSurfaceVariant)
                Slider(
                    value = drag ?: pending ?: frac,
                    onValueChange = { drag = it },
                    onValueChangeFinished = {
                        val f = drag
                        if (f != null) {
                            val d = c?.duration ?: -1L
                            if (d > 0) {
                                val t = (f * d).toLong()
                                c?.seekTo(t); pos = t; hold = System.currentTimeMillis() + 800
                            } else pending = f
                        }
                        drag = null
                    },
                    modifier = Modifier.weight(1f).height(30.dp).padding(horizontal = 6.dp)
                )
                Text(fmt(dur), fontSize = 10.sp, color = cs.onSurfaceVariant)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    Box(Modifier.size(38.dp).clip(CircleShape).clickable(onClick = onShuffle), contentAlignment = Alignment.Center) {
                        Ico(if (shuffle) 4 else 5, if (shuffle) cs.primary else cs.onSurfaceVariant, 20.dp)
                    }
                }
                Box(Modifier.size(42.dp).clip(CircleShape).clickable { c?.seekToPreviousMediaItem() }, contentAlignment = Alignment.Center) {
                    Ico(0, cs.onSurface, 20.dp)
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier.size(46.dp).border(1.5.dp, cs.primary, CircleShape).clip(CircleShape)
                        .clickable {
                            c?.let { p ->
                                if (p.isPlaying) p.pause()
                                else if (p.mediaItemCount > 0) {
                                    if (p.playbackState == Player.STATE_IDLE) p.prepare()
                                    else if (p.playbackState == Player.STATE_ENDED) p.seekToDefaultPosition()
                                    p.play()
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) { Ico(if (playing) 3 else 2, cs.primary, 22.dp) }
                Spacer(Modifier.width(8.dp))
                Box(Modifier.size(42.dp).clip(CircleShape).clickable { c?.seekToNextMediaItem() }, contentAlignment = Alignment.Center) {
                    Ico(1, cs.onSurface, 20.dp)
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    Box(
                        Modifier.size(38.dp).clip(CircleShape).clickable(enabled = dlState == 0, onClick = onDownload),
                        contentAlignment = Alignment.Center
                    ) {
                        when (dlState) {
                            0 -> Ico(6, cs.onSurface, 20.dp)
                            1 -> Ico(7, cs.primary, 20.dp)
                            2 -> Text("$dlPct%", fontSize = 10.sp, color = cs.primary)
                            else -> {}
                        }
                    }
                }
            }
        }
    }
}
