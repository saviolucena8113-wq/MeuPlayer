package com.meuplayer

import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

private val CMD_FAV = SessionCommand("FAV", Bundle.EMPTY)
private val CMD_SHUF = SessionCommand("SHUF", Bundle.EMPTY)
private val CMD_DL = SessionCommand("DL", Bundle.EMPTY)

/** Downloads em andamento (evita baixar a mesma música duas vezes). */
object Downloads {
    val active: MutableSet<String> = ConcurrentHashMap.newKeySet<String>()
}

var framedDir: File? = null

/** Capa em verde imperial com a foto do artista num círculo e anel dourado. */
fun framedArt(src: File, dir: File): File? {
    try {
        dir.mkdirs()
        val out = File(dir, "f_" + src.path.hashCode() + "_" + src.lastModified() + ".jpg")
        if (out.exists()) return out
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.path, o)
        var s = 1
        while (o.outWidth / (s * 2) >= 400 && o.outHeight / (s * 2) >= 400) s *= 2
        val photo = BitmapFactory.decodeFile(src.path, BitmapFactory.Options().apply { inSampleSize = s }) ?: return null
        val f = 512f
        val bmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = RadialGradient(f / 2, f / 2, f * 0.75f, 0xFF106B38.toInt(), 0xFF04200F.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, f, f, paint)
        paint.shader = null
        val r = f * 0.30f
        val side = minOf(photo.width, photo.height)
        val sr = Rect((photo.width - side) / 2, (photo.height - side) / 2, (photo.width + side) / 2, (photo.height + side) / 2)
        val clip = Path().apply { addCircle(f / 2, f / 2, r, Path.Direction.CW) }
        c.save()
        c.clipPath(clip)
        c.drawBitmap(photo, sr, RectF(f / 2 - r, f / 2 - r, f / 2 + r, f / 2 + r), paint)
        c.restore()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = f * 0.02f
        paint.color = 0xFFE3B93C.toInt()
        c.drawCircle(f / 2, f / 2, r + f * 0.03f, paint)
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        return out
    } catch (e: Exception) {
        return null
    }
}

/** Deixa os detalhes da notificação em dourado. */
class GoldProvider(private val d: MediaNotification.Provider) : MediaNotification.Provider {
    override fun createNotification(
        mediaSession: MediaSession,
        customLayout: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback
    ): MediaNotification {
        val n = d.createNotification(mediaSession, customLayout, actionFactory, onNotificationChangedCallback)
        n.notification.color = 0xFFE3B93C.toInt()
        return n
    }

    override fun handleCustomCommand(session: MediaSession, action: String, extras: Bundle) =
        d.handleCustomCommand(session, action, extras)
}

class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var exo: ExoPlayer? = null
    private var retries = 0
    private var queueSig = ""
    private val handler = Handler(Looper.getMainLooper())
    private val saver = object : Runnable {
        override fun run() { save(); handler.postDelayed(this, 3000) }
    }
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "favs" || key == "dltick") updateLayout()
    }
    private val cb = object : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession, controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val cmds = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                .add(CMD_FAV).add(CMD_SHUF).add(CMD_DL).build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(cmds).build()
        }

        override fun onCustomCommand(
            session: MediaSession, controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand, args: Bundle
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                "FAV" -> toggleFav()
                "SHUF" -> toggleShuffle()
                "DL" -> downloadCurrent()
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    private fun save() {
        val p = exo ?: return
        if (p.mediaItemCount == 0) return
        val ed = getSharedPreferences("player", 0).edit()
        val ids = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).mediaId }
        val sig = ids.size.toString() + ":" + ids.hashCode()
        if (sig != queueSig) {
            queueSig = sig
            val arr = JSONArray()
            for (n in 0 until p.mediaItemCount) {
                val mi = p.getMediaItemAt(n)
                val md = mi.mediaMetadata
                val o = JSONObject()
                o.put("id", mi.mediaId)
                o.put("t", md.title?.toString() ?: "")
                o.put("a", md.artist?.toString() ?: "")
                o.put("u", md.artworkUri?.toString() ?: "")
                val ex = md.extras
                if (ex != null) for (k in listOf("name", "mime", "folder", "pid", "pname", "pmime", "raw")) {
                    ex.getString(k)?.let { o.put(k, it) }
                }
                arr.put(o)
            }
            ed.putString("queueJson", arr.toString())
        }
        ed.putInt("idx", p.currentMediaItemIndex).putLong("pos", p.currentPosition).apply()
    }

    private fun toggleFav() {
        val id = exo?.currentMediaItem?.mediaId ?: return
        if (id.isEmpty() || id.startsWith("drive:")) return
        val prefs = getSharedPreferences("player", 0)
        val set = HashSet<String>(prefs.getStringSet("favs", emptySet())!!)
        if (!set.add(id)) set.remove(id)
        prefs.edit().putStringSet("favs", set).apply()
        updateLayout()
    }

    private fun toggleShuffle() {
        val p = exo ?: return
        p.shuffleModeEnabled = !p.shuffleModeEnabled
        getSharedPreferences("player", 0).edit().putBoolean("shuffle", p.shuffleModeEnabled).apply()
        updateLayout()
    }

    private fun isDownloaded(mi: MediaItem?): Boolean {
        val ex = mi?.mediaMetadata?.extras ?: return false
        val root = externalMediaDirs.firstOrNull() ?: filesDir
        val folder = ex.getString("folder") ?: return false
        val d = DItem("", ex.getString("name") ?: return false, false, ex.getString("mime") ?: "")
        return File(File(root, safe(folder)), localName(d)).exists()
    }

    private fun downloadCurrent() {
        val mi = exo?.currentMediaItem ?: return
        if (!mi.mediaId.startsWith("drive:") || isDownloaded(mi)) return
        val ex = mi.mediaMetadata.extras ?: return
        val prefs = getSharedPreferences("player", 0)
        val key = prefs.getString("dkey", "")!!
        val d = DItem(mi.mediaId.removePrefix("drive:"), ex.getString("name") ?: "", false, ex.getString("mime") ?: "")
        val folder = ex.getString("folder") ?: return
        val photo = ex.getString("pid")?.let { pid ->
            DItem(pid, ex.getString("pname") ?: "foto.jpg", false, ex.getString("pmime") ?: "image/jpeg")
        }
        val root = externalMediaDirs.firstOrNull() ?: filesDir
        if (key.isEmpty() || !Downloads.active.add(d.id)) return
        Toast.makeText(this, "Baixando…", Toast.LENGTH_SHORT).show()
        Thread {
            var ok = false
            try {
                val dir = File(root, safe(folder))
                dir.mkdirs()
                try { File(dir, ".drive").createNewFile() } catch (e: Exception) { }
                val had = folderArt(dir) != null
                driveDownload(d, key, dir) { }
                if (!had && photo != null) {
                    try { driveFetch(photo.id, key, File(dir, photoName(photo))) } catch (e: Exception) { }
                }
                ok = true
            } catch (e: Exception) { }
            Downloads.active.remove(d.id)
            handler.post {
                prefs.edit().putInt("dltick", prefs.getInt("dltick", 0) + 1).apply()
                Toast.makeText(this, if (ok) "Baixada: " + d.name.substringBeforeLast('.') else "Falha ao baixar", Toast.LENGTH_SHORT).show()
                updateLayout()
            }
        }.start()
    }

    /** Botões extras do cartão: esquerda = aleatório/sequencial; direita = baixar (Drive) ou favoritar. */
    private fun updateLayout() {
        val p = exo
        val mi = p?.currentMediaItem
        val id = mi?.mediaId ?: ""
        val shuf = p?.shuffleModeEnabled ?: false
        val left = CommandButton.Builder()
            .setDisplayName(if (shuf) "Aleatório" else "Sequencial")
            .setIconResId(if (shuf) R.drawable.ic_shuffle else R.drawable.ic_seq)
            .setSessionCommand(CMD_SHUF).build()
        val right = if (id.startsWith("drive:")) {
            val done = isDownloaded(mi)
            CommandButton.Builder()
                .setDisplayName(if (done) "Baixada" else "Baixar")
                .setIconResId(if (done) R.drawable.ic_ok else R.drawable.ic_dl)
                .setSessionCommand(CMD_DL).build()
        } else {
            val fav = id.isNotEmpty() &&
                getSharedPreferences("player", 0).getStringSet("favs", emptySet())!!.contains(id)
            CommandButton.Builder()
                .setDisplayName(if (fav) "Desfavoritar" else "Favoritar")
                .setIconResId(if (fav) R.drawable.ic_fav_on else R.drawable.ic_fav_off)
                .setSessionCommand(CMD_FAV).build()
        }
        session?.setCustomLayout(ImmutableList.of(left, right))
    }

    override fun onCreate() {
        super.onCreate()
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(30_000, 120_000, 2_500, 5_000).build()
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(this).setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(8))
            )
            .setLoadControl(loadControl)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA).build(), true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.repeatMode = Player.REPEAT_MODE_ALL
        exo = player
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = updateLayout()
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = updateLayout()
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) retries = 0 }
            override fun onPlayerError(error: PlaybackException) {
                val net = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                if (net && retries < 6) {
                    retries++
                    handler.postDelayed({ player.prepare() }, 3000L * retries)
                }
            }
        })
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        session = MediaSession.Builder(this, player).setCallback(cb).setSessionActivity(open).build()
        val np = DefaultMediaNotificationProvider.Builder(this).build()
        np.setSmallIcon(R.drawable.ic_notif)
        setMediaNotificationProvider(GoldProvider(np))
        getSharedPreferences("player", 0).registerOnSharedPreferenceChangeListener(prefListener)
        updateLayout()
        handler.postDelayed(saver, 3000)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        handler.removeCallbacks(saver)
        save()
        getSharedPreferences("player", 0).unregisterOnSharedPreferenceChangeListener(prefListener)
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }
}
